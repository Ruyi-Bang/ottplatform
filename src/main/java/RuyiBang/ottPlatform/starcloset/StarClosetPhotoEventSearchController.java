package RuyiBang.ottPlatform.starcloset;

import com.fasterxml.jackson.databind.JsonNode;
import org.springframework.core.env.Environment;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.http.*;
import org.springframework.http.client.SimpleClientHttpRequestFactory;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.client.RestTemplate;
import org.springframework.web.multipart.MultipartFile;
import org.springframework.web.server.ResponseStatusException;
import java.io.IOException;
import java.net.URI;
import java.time.*;
import java.util.*;
import java.util.concurrent.Semaphore;
import static RuyiBang.ottPlatform.starcloset.StarClosetManualController.*;

/** Exact whole-photo source discovery, not face recognition. No catalog or image writes. */
@RestController
@RequestMapping("/api/starcloset/manual/event-photo-search")
@PreAuthorize("hasAuthority('ROLE_ADMIN')")
public class StarClosetPhotoEventSearchController {
    private final Environment env;
    private final JdbcTemplate jdbc;
    private final TransactionTemplate quota;
    private final RestTemplate client;
    private final Semaphore slots=new Semaphore(1);
    public StarClosetPhotoEventSearchController(Environment env,JdbcTemplate jdbc,PlatformTransactionManager manager){
        this.env=env;this.jdbc=jdbc;this.quota=new TransactionTemplate(manager);
        var factory=new SimpleClientHttpRequestFactory(){
            @Override protected void prepareConnection(java.net.HttpURLConnection connection,String method)throws IOException{
                super.prepareConnection(connection,method);connection.setInstanceFollowRedirects(false);
            }
        };
        factory.setConnectTimeout(4000);factory.setReadTimeout(15000);
        client=new RestTemplate(factory);
    }
    public record Evidence(String url,String title) {}
    public record Result(String status,List<Evidence> sources) {}
    private String setting(String key){return env.getProperty("STAR_CLOSET_IMAGE_SEARCH_"+key,"").strip();}
    private int limit(String key,int ceiling){try{return Math.min(ceiling,Math.max(0,Integer.parseInt(setting(key))));}catch(NumberFormatException ex){return 0;}}
    private boolean enabled(){
        try{return Boolean.parseBoolean(env.getProperty("AI_SERVICE_ENABLED","false"))
            &&Boolean.parseBoolean(setting("ENABLED"))&&Boolean.parseBoolean(setting("NO_OVERAGE_VERIFIED"))
            &&Boolean.parseBoolean(setting("COMMERCIAL_USE_VERIFIED"))
            &&!LocalDate.parse(setting("VERIFIED_UNTIL")).isBefore(LocalDate.now(ZoneOffset.UTC))
            &&!setting("API_KEY").isBlank()&&limit("DAILY_LIMIT",100)>0&&limit("MONTHLY_LIMIT",1000)>0;}
        catch(DateTimeException ex){return false;}
    }
    @GetMapping("/status")
    public ResponseEntity<Map<String,Boolean>> status(){
        boolean eligible=enabled();
        if(eligible){try{eligible=Boolean.TRUE.equals(jdbc.queryForObject("SELECT to_regclass('public.starcloset_photo_event_search_usage') IS NOT NULL",Boolean.class));}catch(RuntimeException ex){eligible=false;}}
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(Map.of("providerEligible",eligible));
    }
    private boolean increment(String period,LocalDate start,int max){
        return jdbc.update("""
            INSERT INTO public.starcloset_photo_event_search_usage(period,period_start,attempts)
            VALUES (?,?,1) ON CONFLICT(period,period_start) DO UPDATE
            SET attempts=starcloset_photo_event_search_usage.attempts+1
            WHERE starcloset_photo_event_search_usage.attempts<?
            """,period,start,max)==1;
    }
    private boolean reserve(){
        if(!enabled())return false;
        LocalDate today=LocalDate.now(ZoneOffset.UTC);
        try{return Boolean.TRUE.equals(quota.execute(s->{
            if(!increment("MONTH",today.withDayOfMonth(1),limit("MONTHLY_LIMIT",1000))||
                !increment("DAY",today,limit("DAILY_LIMIT",100))){s.setRollbackOnly();return false;}
            return true;
        }));}catch(RuntimeException ex){return false;}
    }
    @PostMapping(consumes=MediaType.MULTIPART_FORM_DATA_VALUE)
    public ResponseEntity<Result> search(@RequestPart("image") MultipartFile photo,@RequestParam boolean externalSearchConfirmed){
        if(!externalSearchConfirmed)return result("PERMISSION_REQUIRED",List.of());
        if(!enabled())return result("NO_ELIGIBLE_PROVIDER",List.of());
        if(!slots.tryAcquire())return result("BUSY",List.of());
        try{
            byte[] jpeg;
            var image=decodeImage(photo);
            try{jpeg=compressJpeg(image,1600,300*1024).bytes();}finally{image.flush();}
            if(!reserve())return result("QUOTA_OR_STORAGE_UNAVAILABLE",List.of());
            HttpHeaders headers=new HttpHeaders();
            headers.setContentType(MediaType.APPLICATION_JSON);
            headers.set("X-Goog-Api-Key",setting("API_KEY"));
            var body=Map.of("requests",List.of(Map.of("image",Map.of("content",Base64.getEncoder().encodeToString(jpeg)),
                "features",List.of(Map.of("type","WEB_DETECTION","maxResults",10)))));
            try{
                JsonNode response=client.postForObject("https://vision.googleapis.com/v1/images:annotate",new HttpEntity<>(body,headers),JsonNode.class);
                if(response==null||response.path("responses").path(0).has("error"))return result("PROVIDER_UNAVAILABLE",List.of());
                var sources=parseMatchingPages(response.path("responses").path(0).path("webDetection"));
                return result(sources.isEmpty()?"NO_MATCHING_PAGES":"REVIEW_REQUIRED",sources);
            }catch(RuntimeException ex){return result("PROVIDER_UNAVAILABLE",List.of());}
        }finally{slots.release();}
    }
    @ExceptionHandler(ResponseStatusException.class)
    public ResponseEntity<Map<String,String>> invalid(ResponseStatusException ex){
        return ResponseEntity.status(ex.getStatusCode()).cacheControl(CacheControl.noStore()).body(Map.of("message",ex.getReason()==null?"Photograph search failed.":ex.getReason()));
    }
    private static ResponseEntity<Result> result(String status,List<Evidence> sources){
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(new Result(status,sources));
    }
    static List<Evidence> parseMatchingPages(JsonNode detection){
        var out=new ArrayList<Evidence>();var seen=new HashSet<String>();
        // A related face, similar image or best guess label is not event evidence.
        for(JsonNode page:detection.path("pagesWithMatchingImages")){
            if(!page.path("fullMatchingImages").isArray()||page.path("fullMatchingImages").isEmpty())continue;
            String url=page.path("url").asText(""),title=page.path("pageTitle").asText("").replaceAll("<[^>]*>"," ").replaceAll("\\s+"," ").strip();
            if(url.length()>2048||title.isBlank())continue;
            try{
                URI u=validateHttps(url);
                if(u.getUserInfo()!=null||u.getPort()!=-1||!seen.add(u.toString()))continue;
                out.add(new Evidence(u.toString(),title.substring(0,Math.min(title.length(),500))));
                if(out.size()==5)break;
            }catch(RuntimeException ex){/* discard invalid source */}
        }
        return List.copyOf(out);
    }
}
