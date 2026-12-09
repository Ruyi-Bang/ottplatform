package RuyiBang.ottPlatform.starcloset;

import com.fasterxml.jackson.databind.JsonNode;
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
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;

/** Session-independent monitoring while this application instance is running. */
@Service
public class StarClosetServiceHealthMonitor {
    private static final Logger log=LoggerFactory.getLogger(StarClosetServiceHealthMonitor.class);
    private static final URI AUTH_HEALTH=URI.create("https://ottplatform-tokenservice.onrender.com/public/health");
    private static final long INTERVAL_SECONDS=120;
    private final Environment environment;
    private final ObjectMapper mapper;
    private final HttpClient client=HttpClient.newBuilder()
        .connectTimeout(Duration.ofSeconds(5)).followRedirects(HttpClient.Redirect.NEVER).build();
    private final AtomicBoolean started=new AtomicBoolean();
    private final ScheduledExecutorService executor=Executors.newSingleThreadScheduledExecutor(r->{
        Thread thread=new Thread(r,"starcloset-service-health");
        thread.setDaemon(true);
        return thread;
    });
    private String previousAuth="UNKNOWN";
    private String previousCatalog="UNKNOWN";

    public StarClosetServiceHealthMonitor(Environment environment,ObjectMapper mapper){
        this.environment=environment;this.mapper=mapper;
    }

    @EventListener(ApplicationReadyEvent.class)
    public void start(){
        // Render deployments monitor by default; local development does not.
        boolean enabled=environment.getProperty("STAR_CLOSET_BACKEND_HEALTH_MONITOR_ENABLED",Boolean.class,
            "true".equalsIgnoreCase(environment.getProperty("RENDER","false")));
        if(!enabled||!started.compareAndSet(false,true))return;
        log.info("StarCloset backend health monitoring enabled (120-second interval)");
        executor.scheduleAtFixedRate(this::checkServices,5,INTERVAL_SECONDS,TimeUnit.SECONDS);
    }

    private void checkServices(){
        try{
            // Loopback checks actual HTTP responsiveness without generating public self-keepalive traffic.
            int port=environment.getProperty("local.server.port",Integer.class,
                environment.getProperty("server.port",Integer.class,8081));
            if(port>0&&port<=65535){
                String catalog=probe(URI.create("http://127.0.0.1:"+port+"/public/starcloset/health"),"ottplatform");
                if(!catalog.equals(previousCatalog)){log.info("StarCloset catalog health: {}",catalog);previousCatalog=catalog;}
            }
            String auth=probe(AUTH_HEALTH,"token-service");
            if(!auth.equals(previousAuth)){log.info("StarCloset authentication health: {}",auth);previousAuth=auth;}
        }catch(RuntimeException ex){
            // A transient error must not cancel the repeating scheduled task.
            log.warn("StarCloset backend health check could not complete: {}",ex.getClass().getSimpleName());
        }
    }

    private String probe(URI uri,String expectedService){
        try{
            var request=HttpRequest.newBuilder(uri).timeout(Duration.ofSeconds(50))
                .header("Accept","application/json").header("Cache-Control","no-cache").GET().build();
            var response=client.send(request,HttpResponse.BodyHandlers.ofInputStream());
            try(var stream=response.body()){
                if(response.statusCode()!=200)return "UNAVAILABLE";
                // Bound response size; do not store or log response bodies.
                byte[] bytes=stream.readNBytes(4097);
                if(bytes.length>4096)return "UNAVAILABLE";
                JsonNode result=mapper.readTree(bytes);
                return result!=null&&"UP".equals(result.path("status").asText())
                    &&expectedService.equals(result.path("service").asText())?"UP":"UNAVAILABLE";
            }
        }catch(InterruptedException ex){Thread.currentThread().interrupt();return "UNAVAILABLE";}
        catch(java.io.IOException|RuntimeException ex){return "UNAVAILABLE";}
    }

    @PreDestroy
    public void stop(){executor.shutdownNow();}
}
