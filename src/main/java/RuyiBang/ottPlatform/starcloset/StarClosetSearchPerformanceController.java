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
    private static final URI INSPECT=URI.create("https://searchconsole.googleapis.com/v1/urlInspection/index:inspect");
    private static final String PUBLIC_ORIGIN="https://starcloset.online";
    private static final java.util.regex.Pattern PUBLIC_PATH=java.util.regex.Pattern.compile(
        "/(?:catalog|brands|brand/[a-z0-9-]+|about|contact|privacy|terms|affiliate-disclosure|celebrity/[a-z0-9-]+(?:/event/[a-z0-9-]+(?:/brand/[a-z0-9-]+)?(?:/item/[a-z0-9-]+)?)?)");
    private final ReentrantLock inspectionLock=new ReentrantLock();
    private final LinkedHashMap<String,Inspection> inspectionCache=new LinkedHashMap<>();
    private Instant nextInspection=Instant.EPOCH;
    private final ObjectMapper json;
    private final boolean enabled;
    private final String clientId,clientSecret,refreshToken;
    private final ReentrantLock lock=new ReentrantLock();
    private final Map<Integer,Report> reportCache=new HashMap<>();
    private final Map<Integer,Instant> reportNext=new HashMap<>();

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
    public ResponseEntity<Report> report(@RequestParam(name="days",defaultValue="28") int days){
        LocalDate end=LocalDate.now(PACIFIC).minusDays(3);
        if(!validDays(days))return ResponseEntity.badRequest().cacheControl(CacheControl.noStore()).body(empty("INVALID_RANGE",end.minusDays(27),end));
        Report result=load(days,end.minusDays(days-1L),end);
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(result);
    }
    public record Inspection(String status,String property,String path,String checkedAt,String verdict,String coverageState,
                             String robotsTxtState,String indexingState,String pageFetchState,String lastCrawlTime,
                             String googleCanonical,String userCanonical,String crawledAs){}
    @GetMapping("/indexing")
    public ResponseEntity<Inspection> inspect(@RequestParam String path){
        if(!validInspectionPath(path))return ResponseEntity.badRequest().cacheControl(CacheControl.noStore()).body(emptyInspection("INVALID_PATH",null,Instant.now()));
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(loadInspection(path));
    }
    static boolean validInspectionPath(String path){
        return path!=null&&path.length()<=512&&PUBLIC_PATH.matcher(path).matches();
    }
    private Inspection loadInspection(String path){
        Instant now=Instant.now();
        if(!enabled||clientId.isBlank()||clientSecret.isBlank()||refreshToken.isBlank())return emptyInspection("NOT_CONFIGURED",path,now);
        if(!inspectionLock.tryLock())return emptyInspection("BUSY",path,now);
        try{
            now=Instant.now();
            Inspection current=inspectionCache.get(path);
            if(current!=null&&now.isBefore(Instant.parse(current.checkedAt()).plusSeconds(900)))return current;
            if(now.isBefore(nextInspection))return emptyInspection("COOLDOWN",path,now);
            nextInspection=now.plusSeconds(60);
            String access=readOnlyAccessToken();
            String body=json.writeValueAsString(Map.of("inspectionUrl",PUBLIC_ORIGIN+path,"siteUrl",PROPERTY,"languageCode","en-US"));
            Inspection result=parseInspection(post(INSPECT,"application/json",body,access),path,Instant.now());
            inspectionCache.remove(path);
            if(inspectionCache.size()>=128)inspectionCache.remove(inspectionCache.keySet().iterator().next());
            inspectionCache.put(path,result);
            return result;
        }catch(Exception ex){
            return emptyInspection("UNAVAILABLE",path,Instant.now());
        }finally{inspectionLock.unlock();}
    }
    static Inspection parseInspection(JsonNode response,String path,Instant checked){
        if(!validInspectionPath(path))throw new IllegalArgumentException("Invalid public path");
        JsonNode result=response.path("inspectionResult");
        if(!result.isObject())throw new IllegalArgumentException("Invalid inspection result");
        JsonNode index=result.path("indexStatusResult");
        if(index.isMissingNode()||index.isNull())return emptyInspection("NO_DATA",path,checked);
        if(!index.isObject())throw new IllegalArgumentException("Invalid index status");
        if(index.isEmpty())return emptyInspection("NO_DATA",path,checked);
        return new Inspection("AVAILABLE",PROPERTY,path,checked.toString(),inspectionText(index,"verdict",64),
            inspectionText(index,"coverageState",512),inspectionText(index,"robotsTxtState",64),inspectionText(index,"indexingState",64),
            inspectionText(index,"pageFetchState",64),inspectionText(index,"lastCrawlTime",64),inspectionText(index,"googleCanonical",2048),
            inspectionText(index,"userCanonical",2048),inspectionText(index,"crawledAs",64));
    }
    private static String inspectionText(JsonNode index,String field,int max){
        JsonNode node=index.path(field);
        if(node.isMissingNode()||node.isNull())return null;
        if(!node.isTextual()||node.textValue().length()>max)throw new IllegalArgumentException("Invalid inspection field");
        return node.textValue();
    }
    private static Inspection emptyInspection(String status,String path,Instant checked){
        return new Inspection(status,PROPERTY,path,checked.toString(),null,null,null,null,null,null,null,null,null);
    }
    private String readOnlyAccessToken()throws Exception{
        String form="grant_type=refresh_token&client_id="+encode(clientId)+"&client_secret="+encode(clientSecret)
            +"&refresh_token="+encode(refreshToken)+"&scope="+encode(SCOPE);
        JsonNode token=post(TOKEN,"application/x-www-form-urlencoded",form,null);
        String access=token.path("access_token").asText("");
        String scope=token.path("scope").asText("");
        if(access.isBlank()||access.length()>8192||(!scope.isBlank()&&!scope.equals(SCOPE)))throw new IllegalStateException("Read-only authorization unavailable");
        return access;
    }
    private static final int BREAKDOWN_LIMIT=25;
    private final ReentrantLock breakdownLock=new ReentrantLock();
    private final Map<String,Breakdown> breakdownCache=new HashMap<>();
    private final Map<String,Instant> breakdownNext=new HashMap<>();
    public record BreakdownRow(String key,long clicks,long impressions,Double ctr,Double position){}
    public record Breakdown(String status,String property,String dimension,String startDate,String endDate,String checkedAt,List<BreakdownRow> rows){}
    @GetMapping("/breakdown")
    public ResponseEntity<Breakdown> breakdown(@RequestParam String dimension,@RequestParam(name="days",defaultValue="28") int days){
        LocalDate end=LocalDate.now(PACIFIC).minusDays(3);
        if(!validDays(days))return ResponseEntity.badRequest().cacheControl(CacheControl.noStore()).body(emptyBreakdown("INVALID_RANGE",null,end.minusDays(27),end,Instant.now()));
        LocalDate start=end.minusDays(days-1L);
        if(!validDimension(dimension))return ResponseEntity.badRequest().cacheControl(CacheControl.noStore()).body(emptyBreakdown("INVALID_DIMENSION",null,start,end,Instant.now()));
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(loadBreakdown(dimension,start,end));
    }
    static boolean validDays(int days){return days==7||days==28||days==90;}
    static boolean validDimension(String dimension){return "page".equals(dimension)||"query".equals(dimension);}
    private Breakdown loadBreakdown(String dimension,LocalDate start,LocalDate end){
        if(!enabled||clientId.isBlank()||clientSecret.isBlank()||refreshToken.isBlank())return emptyBreakdown("NOT_CONFIGURED",dimension,start,end,Instant.now());
        if(!breakdownLock.tryLock())return emptyBreakdown("BUSY",dimension,start,end,Instant.now());
        try{
            Instant now=Instant.now();
            String cacheKey=dimension+":"+start.until(end,java.time.temporal.ChronoUnit.DAYS);
            Breakdown current=breakdownCache.get(cacheKey);
            if(now.isBefore(breakdownNext.getOrDefault(cacheKey,Instant.EPOCH))){
                if(current!=null&&current.startDate().equals(start.toString())&&current.endDate().equals(end.toString()))return current;
                return emptyBreakdown("COOLDOWN",dimension,start,end,now);
            }
            breakdownNext.put(cacheKey,now.plusSeconds(900));
            String access=readOnlyAccessToken();
            String body=json.writeValueAsString(Map.of("startDate",start.toString(),"endDate",end.toString(),
                "dimensions",List.of(dimension),"type","web","aggregationType","page".equals(dimension)?"auto":"byProperty","dataState","final","rowLimit",BREAKDOWN_LIMIT));
            Breakdown result=parseBreakdown(post(QUERY,"application/json",body,access),dimension,start,end,Instant.now());
            breakdownCache.put(cacheKey,result);
            return result;
        }catch(Exception ex){
            Breakdown result=emptyBreakdown("UNAVAILABLE",dimension,start,end,Instant.now());
            breakdownCache.put(dimension+":"+start.until(end,java.time.temporal.ChronoUnit.DAYS),result);
            return result;
        }finally{breakdownLock.unlock();}
    }
    static Breakdown parseBreakdown(JsonNode response,String dimension,LocalDate start,LocalDate end,Instant checked){
        if(!validDimension(dimension)||!response.isObject())throw new IllegalArgumentException("Invalid breakdown");
        JsonNode rows=response.path("rows");
        if(rows.isMissingNode()||rows.isArray()&&rows.isEmpty())return emptyBreakdown("NO_DATA",dimension,start,end,checked);
        if(!rows.isArray()||rows.size()>BREAKDOWN_LIMIT)throw new IllegalArgumentException("Invalid breakdown rows");
        List<BreakdownRow> parsed=new ArrayList<>();
        Set<String> seen=new HashSet<>();
        for(JsonNode row:rows){
            JsonNode keys=row.path("keys");
            if(!keys.isArray()||keys.size()!=1||!keys.get(0).isTextual())throw new IllegalArgumentException("Invalid row key");
            String key=keys.get(0).textValue();
            if(key.isBlank()||key.length()>4096||!seen.add(key))throw new IllegalArgumentException("Invalid or duplicate row key");
            long c=count(row,"clicks"),i=count(row,"impressions");
            double pos=row.path("position").asDouble(Double.NaN);
            if(c>i||(i>0&&(!Double.isFinite(pos)||pos<1)))throw new IllegalArgumentException("Invalid row metrics");
            parsed.add(new BreakdownRow(key,c,i,i==0?null:(double)c/i,i==0?null:pos));
        }
        return new Breakdown("AVAILABLE",PROPERTY,dimension,start.toString(),end.toString(),checked.toString(),List.copyOf(parsed));
    }
    private static Breakdown emptyBreakdown(String status,String dimension,LocalDate start,LocalDate end,Instant checked){
        return new Breakdown(status,PROPERTY,dimension,start.toString(),end.toString(),checked.toString(),List.of());
    }
    private Report load(int days,LocalDate start,LocalDate end){
        if(!enabled||clientId.isBlank()||clientSecret.isBlank()||refreshToken.isBlank())return empty("NOT_CONFIGURED",start,end);
        if(!lock.tryLock())return empty("BUSY",start,end);
        try{
            Instant now=Instant.now();
            Report current=reportCache.get(days);
            if(now.isBefore(reportNext.getOrDefault(days,Instant.EPOCH))){
                if(current!=null&&current.startDate().equals(start.toString())&&current.endDate().equals(end.toString()))return current;
                return empty("COOLDOWN",start,end);
            }
            reportNext.put(days,now.plusSeconds(900));
            String access=readOnlyAccessToken();
            String body=json.writeValueAsString(Map.of("startDate",start.toString(),"endDate",end.toString(),
                "dimensions",List.of("date"),"type","web","aggregationType","byProperty","dataState","final","rowLimit",days));
            Report result=parse(post(QUERY,"application/json",body,access),start,end,Instant.now());
            reportCache.put(days,result);
            return result;
        }catch(Exception ex){
            // Never log provider response bodies, credentials, tokens or exception messages.
            Report result=empty("UNAVAILABLE",start,end);
            reportCache.put(days,result);
            return result;
        }finally{lock.unlock();}
    }
    static Report parse(JsonNode response,LocalDate start,LocalDate end,Instant checked){
        long window=start.until(end,java.time.temporal.ChronoUnit.DAYS)+1;
        if(window<1||window>90)throw new IllegalArgumentException("Invalid report window");
        JsonNode rows=response.path("rows");
        if(rows.isMissingNode()||rows.isArray()&&rows.isEmpty())return new Report("NO_DATA",PROPERTY,start.toString(),end.toString(),checked.toString(),null,null,null,null,List.of());
        if(!rows.isArray()||rows.size()>window)throw new IllegalArgumentException("Invalid rows");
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
