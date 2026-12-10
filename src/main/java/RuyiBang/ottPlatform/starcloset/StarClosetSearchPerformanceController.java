package RuyiBang.ottPlatform.starcloset;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.CacheControl;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.*;
import java.net.HttpURLConnection;
import java.net.URI;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.time.*;
import java.util.*;
import java.util.concurrent.locks.ReentrantLock;

/** Explicit admin-only, read-only Google Search Console reporting. No external calls on startup. */
@RestController
@RequestMapping("/api/starcloset/manual/seo/search-performance")
@PreAuthorize("hasAuthority('ROLE_ADMIN')")
public class StarClosetSearchPerformanceController {
    private static final String SCOPE="https://www.googleapis.com/auth/webmasters.readonly";
    private static final String PROPERTY="sc-domain:starcloset.online";
    private static final ZoneId PACIFIC=ZoneId.of("America/Los_Angeles");
    private static final URI TOKEN=URI.create("https://oauth2.googleapis.com/token");
    private static final URI QUERY=URI.create("https://www.googleapis.com/webmasters/v3/sites/sc-domain%3Astarcloset.online/searchAnalytics/query");
    private final ObjectMapper json;
    private final boolean enabled;
    private final String clientId,clientSecret,refreshToken;
    private final ReentrantLock lock=new ReentrantLock();
    private volatile Report cached;
    private volatile Instant nextRequest=Instant.EPOCH;

    public StarClosetSearchPerformanceController(ObjectMapper json,
        @Value("${STAR_CLOSET_SEARCH_CONSOLE_ENABLED:false}") boolean enabled,
        @Value("${STAR_CLOSET_SEARCH_CONSOLE_CLIENT_ID:}") String clientId,
        @Value("${STAR_CLOSET_SEARCH_CONSOLE_CLIENT_SECRET:}") String clientSecret,
        @Value("${STAR_CLOSET_SEARCH_CONSOLE_REFRESH_TOKEN:}") String refreshToken){
        this.json=json;this.enabled=enabled;this.clientId=clientId;this.clientSecret=clientSecret;this.refreshToken=refreshToken;
    }
    public record Day(String date,long clicks,long impressions,Double ctr,Double position){}
    public record Report(String status,String property,String startDate,String endDate,String checkedAt,
                         Long clicks,Long impressions,Double ctr,Double position,List<Day> days){}
    @GetMapping
    public ResponseEntity<Report> report(){
        Report result=load();
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(result);
    }
    private Report load(){
        LocalDate end=LocalDate.now(PACIFIC).minusDays(3),start=end.minusDays(27);
        if(!enabled||clientId.isBlank()||clientSecret.isBlank()||refreshToken.isBlank())return empty("NOT_CONFIGURED",start,end);
        if(Instant.now().isBefore(nextRequest)){Report current=cached;return current==null?empty("COOLDOWN",start,end):current;}
        if(!lock.tryLock())return empty("BUSY",start,end);
        try{
            if(Instant.now().isBefore(nextRequest))return cached==null?empty("COOLDOWN",start,end):cached;
            nextRequest=Instant.now().plusSeconds(900);
            String form="grant_type=refresh_token&client_id="+encode(clientId)+"&client_secret="+encode(clientSecret)
                +"&refresh_token="+encode(refreshToken)+"&scope="+encode(SCOPE);
            JsonNode token=post(TOKEN,"application/x-www-form-urlencoded",form,null);
            String access=token.path("access_token").asText("");
            String scope=token.path("scope").asText("");
            if(access.isBlank()||access.length()>8192||(!scope.isBlank()&&!scope.equals(SCOPE)))throw new IllegalStateException("Read-only authorization unavailable");
            String body=json.writeValueAsString(Map.of("startDate",start.toString(),"endDate",end.toString(),
                "dimensions",List.of("date"),"type","web","aggregationType","byProperty","dataState","final","rowLimit",28));
            cached=parse(post(QUERY,"application/json",body,access),start,end,Instant.now());
        }catch(Exception ex){
            // Never log provider response bodies, credentials, tokens or exception messages.
            cached=empty("UNAVAILABLE",start,end);
        }finally{lock.unlock();}
        return cached;
    }
    static Report parse(JsonNode response,LocalDate start,LocalDate end,Instant checked){
        JsonNode rows=response.path("rows");
        if(rows.isMissingNode()||rows.isArray()&&rows.isEmpty())return new Report("NO_DATA",PROPERTY,start.toString(),end.toString(),checked.toString(),null,null,null,null,List.of());
        if(!rows.isArray()||rows.size()>28)throw new IllegalArgumentException("Invalid rows");
        TreeMap<LocalDate,Day> days=new TreeMap<>();
        long clicks=0,impressions=0;double weightedPosition=0;
        for(JsonNode row:rows){
            if(!row.path("keys").isArray()||row.path("keys").size()!=1)throw new IllegalArgumentException("Invalid date key");
            LocalDate date=LocalDate.parse(row.path("keys").get(0).asText());
            long c=count(row,"clicks"),i=count(row,"impressions");
            double pos=row.path("position").asDouble(Double.NaN);
            if(date.isBefore(start)||date.isAfter(end)||days.containsKey(date)||c>i||(i>0&&(!Double.isFinite(pos)||pos<1)))throw new IllegalArgumentException("Invalid metrics");
            days.put(date,new Day(date.toString(),c,i,i==0?null:(double)c/i,i==0?null:pos));
            clicks=Math.addExact(clicks,c);impressions=Math.addExact(impressions,i);if(i>0)weightedPosition+=pos*i;
        }
        if(!Double.isFinite(weightedPosition))throw new IllegalArgumentException("Invalid position");
        return new Report("AVAILABLE",PROPERTY,start.toString(),end.toString(),checked.toString(),clicks,impressions,
            impressions==0?null:(double)clicks/impressions,impressions==0?null:weightedPosition/impressions,List.copyOf(days.values()));
    }
    private static long count(JsonNode row,String key){
        JsonNode n=row.path(key);double v=n.asDouble(Double.NaN);
        if(!n.isNumber()||!Double.isFinite(v)||v<0||v>9_007_199_254_740_991d||v!=Math.rint(v))throw new IllegalArgumentException("Invalid count");
        return (long)v;
    }
    private static Report empty(String status,LocalDate start,LocalDate end){
        return new Report(status,PROPERTY,start.toString(),end.toString(),Instant.now().toString(),null,null,null,null,List.of());
    }
    private static String encode(String s){return URLEncoder.encode(s,StandardCharsets.UTF_8);}
    private JsonNode post(URI uri,String type,String body,String access) throws Exception{
        HttpURLConnection connection=(HttpURLConnection)uri.toURL().openConnection();
        try{
            connection.setInstanceFollowRedirects(false);connection.setConnectTimeout(5000);connection.setReadTimeout(8000);
            connection.setRequestMethod("POST");connection.setDoOutput(true);connection.setRequestProperty("Content-Type",type);
            if(access!=null)connection.setRequestProperty("Authorization","Bearer "+access);
            byte[] bytes=body.getBytes(StandardCharsets.UTF_8);connection.setFixedLengthStreamingMode(bytes.length);
            try(var out=connection.getOutputStream()){out.write(bytes);}
            if(connection.getResponseCode()!=200)throw new IllegalStateException("Google request failed");
            try(var in=connection.getInputStream()){
                byte[] payload=in.readNBytes(262145);
                if(payload.length>262144)throw new IllegalStateException("Response too large");
                JsonNode result=json.readTree(payload);if(result==null||!result.isObject())throw new IllegalStateException("Invalid response");return result;
            }
        }finally{connection.disconnect();}
    }
}
