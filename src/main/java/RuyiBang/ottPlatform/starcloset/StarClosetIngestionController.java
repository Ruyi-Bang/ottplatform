package RuyiBang.ottPlatform.starcloset;

import io.swagger.v3.oas.annotations.security.SecurityRequirement;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotNull;
import org.springframework.http.CacheControl;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.server.ResponseStatusException;
import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.util.List;
import java.util.UUID;

/** Private editorial inbox. Collection never grants publication rights. */
@RestController
@RequestMapping("/api/starcloset/manual/ingestion")
@PreAuthorize("hasAuthority('ROLE_ADMIN')")
@SecurityRequirement(name="bearerAuth")
public class StarClosetIngestionController {
    private final JdbcTemplate jdbc;
    public StarClosetIngestionController(JdbcTemplate jdbc){this.jdbc=jdbc;}

    public record Candidate(String candidateKey,String celebrityName,String sourceKey,String sourceUrl,
        String sourceTitle,OffsetDateTime sourcePublishedAt,String imageUrl,String photoCreditHint,
        String eventName,LocalDate eventDate,String eventType,String rightsStatus,String reviewStatus,
        OffsetDateTime createdAt,String licenseHint,String licenseUrl,String photoDateHint,UUID celebrityId,UUID catalogEventId) {}
    public record Inbox(long pending,long accepted,long rejected,List<Candidate> candidates) {}
    public record BatchRun(long id,OffsetDateTime startedAt,OffsetDateTime finishedAt,int sourceCount,
        int failedSourceCount,int candidateCount,int insertedCount) {}
    public enum ReviewStatus { PENDING, ACCEPTED, REJECTED }
    public record Review(@NotNull ReviewStatus status) {}

    @GetMapping
    public ResponseEntity<Inbox> inbox(@RequestParam(defaultValue="PENDING") ReviewStatus status,
        @RequestParam(defaultValue="0") int page,@RequestParam(defaultValue="20") int size){
        if(page<0||page>10000||size<1||size>50)throw new ResponseStatusException(HttpStatus.BAD_REQUEST,"Invalid pagination");
        var counts=jdbc.queryForMap("""
            SELECT count(*) FILTER(WHERE review_status='PENDING') AS pending,
              count(*) FILTER(WHERE review_status='ACCEPTED') AS accepted,
              count(*) FILTER(WHERE review_status='REJECTED') AS rejected
            FROM starcloset_ingestion.candidate
            """);
        var candidates=jdbc.query("""
            SELECT i.candidate_key,i.celebrity_name,i.source_key,i.source_url,i.source_title,
              i.source_published_at,i.image_url,i.photo_credit_hint,i.event_name,i.event_date,i.event_type,
              i.rights_status,i.review_status,i.created_at,i.license_hint,i.license_url,i.photo_date_hint,
              c.id AS celebrity_id,i.catalog_event_id
            FROM starcloset_ingestion.candidate i LEFT JOIN starcloset_celebrity c
              ON c.normalized_name=lower(btrim(regexp_replace(i.celebrity_name,'[[:space:]]+',' ','g')))
            WHERE i.review_status=?
            ORDER BY i.created_at DESC,i.candidate_key LIMIT ? OFFSET ?
            """,(rs,n)->new Candidate(rs.getString(1),rs.getString(2),rs.getString(3),rs.getString(4),
              rs.getString(5),rs.getObject(6,OffsetDateTime.class),rs.getString(7),rs.getString(8),
              rs.getString(9),rs.getObject(10,LocalDate.class),rs.getString(11),rs.getString(12),
              rs.getString(13),rs.getObject(14,OffsetDateTime.class),rs.getString(15),rs.getString(16),
              rs.getString(17),rs.getObject(18,UUID.class),rs.getObject(19,UUID.class)),status.name(),size,(long)page*size);
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(new Inbox(
          ((Number)counts.get("pending")).longValue(),((Number)counts.get("accepted")).longValue(),
          ((Number)counts.get("rejected")).longValue(),candidates));
    }

    @GetMapping("/runs")
    public ResponseEntity<List<BatchRun>> runs(){
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(jdbc.query("""
            SELECT id,started_at,finished_at,source_count,failed_source_count,candidate_count,inserted_count
            FROM starcloset_ingestion.batch_run ORDER BY id DESC LIMIT 10
            """,(rs,n)->new BatchRun(rs.getLong(1),rs.getObject(2,OffsetDateTime.class),
                rs.getObject(3,OffsetDateTime.class),rs.getInt(4),rs.getInt(5),rs.getInt(6),rs.getInt(7))));
    }

    @PutMapping("/{key}/review")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void review(@PathVariable String key,@Valid @RequestBody Review request){
        if(!key.matches("[a-f0-9]{64}"))throw new ResponseStatusException(HttpStatus.BAD_REQUEST,"Invalid candidate");
        // Accepted means selected for editorial intake, not approved for use or published.
        int changed=jdbc.update("""
            UPDATE starcloset_ingestion.candidate SET review_status=?,
              reviewed_at=CASE WHEN ?='PENDING' THEN NULL ELSE now() END
            WHERE candidate_key=? AND catalog_event_id IS NULL
            """,request.status().name(),request.status().name(),key);
        if(changed==0)throw new ResponseStatusException(HttpStatus.CONFLICT,"Candidate unavailable or already linked to a catalog event");
    }
}
