package RuyiBang.ottPlatform.starcloset;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.dao.DataAccessException;
import org.springframework.http.CacheControl;
import org.springframework.http.ResponseEntity;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.*;
import java.time.Instant;
import java.util.List;

/** Read-only preflight using the actual application's database connection. Never makes provider calls. */
@RestController
@RequestMapping("/api/starcloset/manual/ai/operational-readiness")
@PreAuthorize("hasAuthority('ROLE_ADMIN')")
public class StarClosetOperationalReadinessController {
    private final JdbcTemplate jdbc;
    private final boolean analyticsEnabled;
    public StarClosetOperationalReadinessController(JdbcTemplate jdbc,
        @Value("${STAR_CLOSET_RETAILER_ANALYTICS_ENABLED:false}") boolean analyticsEnabled){
        this.jdbc=jdbc;this.analyticsEnabled=analyticsEnabled;
    }
    public record Check(String key,boolean present,boolean schemaAccess,boolean selectAccess,
                        boolean insertAccess,boolean updateAccess,boolean writesRequired,boolean ready){}
    public record Report(String status,String checkedAt,boolean analyticsEnabled,List<Check> checks){}
    static Check check(String key,boolean present,boolean schemaAccess,boolean select,boolean insert,boolean update,boolean writesRequired){
        return new Check(key,present,schemaAccess,select,insert,update,writesRequired,
            present&&schemaAccess&&select&&(!writesRequired||(insert&&update)));
    }
    static final String SQL="""
        WITH targets(key,relation_name,writes_required,ordering) AS (
            VALUES ('candidate','starcloset_ingestion.candidate',false,1),
                   ('research_state','starcloset_ingestion.event_research_state',true,2),
                   ('ai_usage','starcloset_ai_usage',true,3),
                   ('ai_attempt','starcloset_ai_attempt',true,4),
                   ('test_budget','starcloset_ai_test_budget',true,5),
                   ('retailer_clicks','starcloset_retailer_click_daily',true,6),
                   ('published_item','starcloset_published_item',false,7),
                   ('item_draft','starcloset_item_draft',false,8)
        ), resolved AS (
            SELECT key,to_regclass(relation_name) AS relation_oid,writes_required,ordering FROM targets
        )
        SELECT r.key,c.oid IS NOT NULL AS present,
            coalesce(has_schema_privilege(current_user,c.relnamespace,'USAGE'),false) AS schema_access,
            coalesce(has_table_privilege(current_user,c.oid,'SELECT'),false) AS select_access,
            coalesce(has_table_privilege(current_user,c.oid,'INSERT'),false) AS insert_access,
            coalesce(has_table_privilege(current_user,c.oid,'UPDATE'),false) AS update_access,
            r.writes_required
        FROM resolved r LEFT JOIN pg_class c ON c.oid=r.relation_oid
        ORDER BY r.ordering
        """;
    @GetMapping
    public ResponseEntity<Report> readiness(){
        try{
            var checks=jdbc.query(SQL,(rs,n)->check(rs.getString("key"),rs.getBoolean("present"),
                rs.getBoolean("schema_access"),rs.getBoolean("select_access"),rs.getBoolean("insert_access"),
                rs.getBoolean("update_access"),rs.getBoolean("writes_required")));
            return response(new Report(checks.size()==8&&checks.stream().allMatch(Check::ready)?"READY":"NEEDS_REVIEW",
                Instant.now().toString(),analyticsEnabled,List.copyOf(checks)));
        }catch(DataAccessException ex){
            return response(new Report("UNAVAILABLE",Instant.now().toString(),analyticsEnabled,List.of()));
        }
    }
    private static ResponseEntity<Report> response(Report report){
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(report);
    }
}
