package RuyiBang.ottPlatform.starcloset;

import com.fasterxml.jackson.databind.ObjectMapper;
import jakarta.annotation.PreDestroy;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.context.event.EventListener;
import org.springframework.core.env.Environment;
import org.springframework.stereotype.Service;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayDeque;
import java.util.Deque;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;

/** Reconcile the published database revision against the last successful static deployment.
 * Disabled unless an administrator configures the narrowly scoped static site's deploy hook.
 * This is not a keep-alive, and never triggers a backend deployment.
 */
@Service
public class StarClosetCatalogCacheRefresh {
    private static final Logger log=LoggerFactory.getLogger(StarClosetCatalogCacheRefresh.class);
    private static final String HOOK_ENV="STAR_CLOSET_STATIC_DEPLOY_HOOK_URL";
    private static final String HOOK_PATH="/deploy/srv-dcac21uk1f9s739flmmg";
    private static final URI STATIC_REVISION=URI.create("https://starcloset.online/catalog-revision.json");
    private static final Duration MIN_INTERVAL=Duration.ofMinutes(10);
    private static final Duration RETRY_SAME_REVISION=Duration.ofMinutes(30);
    private final StarClosetPublishedController catalog;
    private final ObjectMapper mapper;
    private final Environment environment;
    private final HttpClient http=HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(5))
        .followRedirects(HttpClient.Redirect.NEVER).build();
    private final AtomicBoolean started=new AtomicBoolean();
    private final ScheduledExecutorService executor=Executors.newSingleThreadScheduledExecutor(r->{
        Thread thread=new Thread(r,"starcloset-cache-refresh");thread.setDaemon(true);return thread;
    });
    private final Deque<Instant> attempts=new ArrayDeque<>();
    private String lastRequested="";
    private Instant lastAttempt=Instant.EPOCH;
    private String lastStatus="";

    public StarClosetCatalogCacheRefresh(StarClosetPublishedController catalog,ObjectMapper mapper,Environment environment){
        this.catalog=catalog;this.mapper=mapper;this.environment=environment;
    }

    static URI validatedHook(String value){
        if(value==null||value.isBlank())return null;
        try{
            URI u=URI.create(value.strip());
            if(!"https".equals(u.getScheme())||!"api.render.com".equalsIgnoreCase(u.getHost())||
                u.getUserInfo()!=null||u.getPort()!=-1||u.getFragment()!=null||
                !HOOK_PATH.equals(u.getRawPath())||u.getRawQuery()==null||
                !u.getRawQuery().matches("key=[A-Za-z0-9_%-]{8,256}"))return null;
            return u;
        }catch(IllegalArgumentException ex){return null;}
    }

    @EventListener(ApplicationReadyEvent.class)
    public void start(){
        URI hook=validatedHook(environment.getProperty(HOOK_ENV));
        if(hook==null){log.info("StarCloset static cache automatic refresh not configured");return;}
        if(!started.compareAndSet(false,true))return;
        log.info("StarCloset static cache automatic refresh enabled (120-second reconciliation)");
        executor.scheduleWithFixedDelay(()->reconcile(hook),30,120,TimeUnit.SECONDS);
    }

    private void status(String value){
        if(!value.equals(lastStatus)){log.info("StarCloset static cache: {}",value);lastStatus=value;}
    }

    private void reconcile(URI hook){
        try{
            var local=catalog.catalogRevision().getBody();
            if(local==null||!local.revision().matches("[a-f0-9]{32}")){status("database revision unavailable");return;}
            String current=local.revision();
            URI probe=URI.create(STATIC_REVISION+"?check="+System.currentTimeMillis());
            var response=http.send(HttpRequest.newBuilder(probe).timeout(Duration.ofSeconds(10))
                .header("Cache-Control","no-cache").header("Accept","application/json").GET().build(),HttpResponse.BodyHandlers.ofInputStream());
            String deployed;
            try(var stream=response.body()){
                if(response.statusCode()!=200){status("static revision unavailable; no deploy requested");return;}
                byte[] bytes=stream.readNBytes(4097);
                if(bytes.length>4096){status("invalid static revision");return;}
                var json=mapper.readTree(bytes);
                deployed=json==null?"":json.path("revision").asText();
            }
            if(!deployed.matches("[a-f0-9]{32}")){status("invalid static revision");return;}
            if(current.equals(deployed)){status("up to date");return;}
            Instant now=Instant.now();
            while(!attempts.isEmpty()&&attempts.peekFirst().isBefore(now.minus(Duration.ofHours(24))))attempts.removeFirst();
            // Count failures too; in-memory guard, not an account-wide build-minute budget.
            if(attempts.size()>=3){status("refresh deferred by per-instance daily limit");return;}
            if(now.isBefore(lastAttempt.plus(MIN_INTERVAL))||
                (current.equals(lastRequested)&&now.isBefore(lastAttempt.plus(RETRY_SAME_REVISION)))){
                status("refresh pending or cooling down");return;
            }
            attempts.addLast(now);lastAttempt=now;lastRequested=current;
            var result=http.send(HttpRequest.newBuilder(hook).timeout(Duration.ofSeconds(15))
                .POST(HttpRequest.BodyPublishers.noBody()).build(),HttpResponse.BodyHandlers.discarding());
            if(result.statusCode()>=200&&result.statusCode()<300)status("static deployment requested");
            else status("deployment hook returned HTTP "+result.statusCode());
        }catch(InterruptedException ex){Thread.currentThread().interrupt();}
        catch(Exception ex){status("refresh check unavailable ("+ex.getClass().getSimpleName()+")");}
    }

    @PreDestroy public void stop(){executor.shutdownNow();}
}
