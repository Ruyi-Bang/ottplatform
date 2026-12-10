package RuyiBang.ottPlatform.starcloset;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.dao.DataAccessException;
import org.springframework.http.*;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.*;
import java.net.URI;
import java.time.*;
import java.util.*;
import java.util.concurrent.Semaphore;

/** Optional aggregate outbound click estimates; no visitor identifiers or event history. */
@RestController
public class StarClosetRetailerAnalyticsController {
    private static final Set<String> ORIGINS=Set.of("https://starcloset.online","https://www.starcloset.online","https://starcloset-gh9p.onrender.com");
    private final JdbcTemplate jdbc;
    private final boolean enabled;
    private final ClickBudget budget=new ClickBudget();
    private final Semaphore slots=new Semaphore(2);
    public StarClosetRetailerAnalyticsController(JdbcTemplate jdbc,@Value("${STAR_CLOSET_RETAILER_ANALYTICS_ENABLED:false}") boolean enabled){
        this.jdbc=jdbc;this.enabled=enabled;
    }
    public record CollectionStatus(boolean enabled){}
    public record RetentionStatus(String status,boolean collectionEnabled,String cutoffDate,String checkedAt,Long expiredAggregateRows,String oldestAggregateDate){}
    public record BrandClicks(String brand,long clicks){}
    public record Report(String status,String startDate,String endDate,String checkedAt,Long clicks,Long exact,Long similar,List<BrandClicks> brands){}
    static final class ClickBudget{
        private long minute=Long.MIN_VALUE;
        private int count;
        synchronized boolean allow(Instant now){
            long current=Math.floorDiv(now.getEpochSecond(),60);
            if(current>minute){minute=current;count=0;}
            if(count>=120)return false;
            count++;return true;
        }
    }
    static boolean allowedOrigin(String origin){return origin!=null&&ORIGINS.contains(origin);}
    static boolean allowsPrivacy(String gpc,String dnt){return !"1".equals(gpc)&&!"1".equals(dnt)&&!"yes".equalsIgnoreCase(dnt);}
    static LocalDate retentionCutoff(LocalDate today){return today.minusDays(89);}
    static String retentionStatus(long expired){return expired>0?"EXPIRED_ROWS_PRESENT":"NO_EXPIRED_ROWS";}
    static String brandBucket(String value){
        if(value==null)return "(unknown)";
        String label=value.strip().replaceAll("\\s+"," ").toLowerCase(Locale.ROOT);
        if(label.isBlank()||label.length()>160||Set.of("unknown","n/a","unbranded","none","not available","not identified").contains(label))return "(unknown)";
        return label;
    }
    static boolean eligible(String url,String match){
        if(url==null||!("EXACT".equals(match)||"SIMILAR".equals(match)))return false;
        try{URI uri=URI.create(url);return "https".equalsIgnoreCase(uri.getScheme())&&uri.getHost()!=null&&uri.getUserInfo()==null;}
        catch(IllegalArgumentException ex){return false;}
    }
    static boolean validDays(int days){return days==7||days==28||days==90;}
    @GetMapping("/public/starcloset/analytics/status")
    public ResponseEntity<CollectionStatus> status(){
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(new CollectionStatus(enabled));
    }
    @PostMapping("/public/starcloset/analytics/click/{itemId}")
    public ResponseEntity<Void> click(@PathVariable UUID itemId,
        @RequestHeader(name="Origin",required=false) String origin,
        @RequestHeader(name="Sec-GPC",required=false) String gpc,
        @RequestHeader(name="DNT",required=false) String dnt){
        // Collection is off by default. CORS/origin and global bounds are abuse mitigation, not proof of a human click.
        if(!enabled||!allowedOrigin(origin)||!allowsPrivacy(gpc,dnt))return ResponseEntity.noContent().cacheControl(CacheControl.noStore()).build();
        if(!budget.allow(Instant.now())||!slots.tryAcquire())return ResponseEntity.status(429).cacheControl(CacheControl.noStore()).build();
        try{
            var matches=jdbc.query("""
                SELECT p.brand,i.match_type,i.retailer_url FROM starcloset_published_item p
                JOIN starcloset_item_draft i ON i.id=p.id WHERE p.id=?
                """,(rs,n)->new String[]{rs.getString("brand"),rs.getString("match_type"),rs.getString("retailer_url")},itemId);
            if(!matches.isEmpty()){
                String[] match=matches.getFirst();
                if(eligible(match[2],match[1]))jdbc.update("""
                    INSERT INTO starcloset_retailer_click_daily(day,brand,match_type,clicks) VALUES (?,?,?,1)
                    ON CONFLICT(day,brand,match_type) DO UPDATE SET clicks=starcloset_retailer_click_daily.clicks+1
                    """,LocalDate.now(ZoneOffset.UTC),brandBucket(match[0]),match[1]);
            }
            return ResponseEntity.noContent().cacheControl(CacheControl.noStore()).build();
        }catch(DataAccessException ex){
            // No URL, visitor attributes, or database exception text is logged by this controller.
            return ResponseEntity.status(503).cacheControl(CacheControl.noStore()).build();
        }finally{slots.release();}
    }
    /** Read-only even when collection is disabled. Empty tables do not prove maintenance is scheduled. */
    @GetMapping("/api/starcloset/manual/analytics/retention-status")
    @PreAuthorize("hasAuthority('ROLE_ADMIN')")
    public ResponseEntity<RetentionStatus> retention(){
        LocalDate cutoff=retentionCutoff(LocalDate.now(ZoneOffset.UTC));
        try{
            var result=jdbc.queryForObject("""
                SELECT count(*) FILTER(WHERE day<?) AS expired_rows,min(day) AS oldest_day
                FROM starcloset_retailer_click_daily
                """,(rs,n)->new RetentionStatus(retentionStatus(rs.getLong("expired_rows")),enabled,cutoff.toString(),
                    Instant.now().toString(),rs.getLong("expired_rows"),rs.getString("oldest_day")),cutoff);
            if(result!=null)return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(result);
        }catch(DataAccessException ex){/* Unavailable is not zero expired rows. */}
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(new RetentionStatus("UNAVAILABLE",enabled,
            cutoff.toString(),Instant.now().toString(),null,null));
    }
    @GetMapping("/api/starcloset/manual/analytics/retailer-clicks")
    @PreAuthorize("hasAuthority('ROLE_ADMIN')")
    public ResponseEntity<Report> report(@RequestParam(name="days",defaultValue="28") int days){
        LocalDate end=LocalDate.now(ZoneOffset.UTC);
        if(!validDays(days))return ResponseEntity.badRequest().cacheControl(CacheControl.noStore()).body(empty("INVALID_RANGE",end,end));
        LocalDate start=end.minusDays(days-1L);
        if(!enabled)return response(empty("DISABLED",start,end));
        try{
            // One query for a consistent snapshot; brand breakdown is limited to 25 rows.
            var rows=jdbc.query("""
                WITH totals AS (
                  SELECT brand,sum(clicks)::bigint AS clicks,
                    coalesce(sum(clicks) FILTER (WHERE match_type='EXACT'),0)::bigint AS exact_count,
                    coalesce(sum(clicks) FILTER (WHERE match_type='SIMILAR'),0)::bigint AS similar_count
                  FROM starcloset_retailer_click_daily WHERE day BETWEEN ? AND ? GROUP BY brand
                )
                SELECT brand,clicks,sum(clicks) OVER () AS total_clicks,
                  sum(exact_count) OVER () AS total_exact,sum(similar_count) OVER () AS total_similar
                FROM totals ORDER BY clicks DESC,brand LIMIT 25
                """,(rs,n)->new CountRow(rs.getString("brand"),rs.getLong("clicks"),rs.getLong("total_clicks"),rs.getLong("total_exact"),rs.getLong("total_similar")),start,end);
            if(rows.isEmpty())return response(new Report("NO_DATA",start.toString(),end.toString(),Instant.now().toString(),0L,0L,0L,List.of()));
            CountRow first=rows.getFirst();
            return response(new Report("AVAILABLE",start.toString(),end.toString(),Instant.now().toString(),first.total(),first.exact(),first.similar(),rows.stream().map(r->new BrandClicks(r.brand(),r.clicks())).toList()));
        }catch(DataAccessException ex){return response(empty("UNAVAILABLE",start,end));}
    }
    private record CountRow(String brand,long clicks,long total,long exact,long similar){}
    private static Report empty(String status,LocalDate start,LocalDate end){return new Report(status,start.toString(),end.toString(),Instant.now().toString(),null,null,null,List.of());}
    private static ResponseEntity<Report> response(Report report){return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(report);}
}
