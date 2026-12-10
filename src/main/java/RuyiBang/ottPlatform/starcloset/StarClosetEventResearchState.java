package RuyiBang.ottPlatform.starcloset;

import org.springframework.dao.DataAccessException;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.web.server.ResponseStatusException;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.time.OffsetDateTime;
import java.util.HexFormat;
import java.util.UUID;
import static RuyiBang.ottPlatform.starcloset.StarClosetIngestionEnrichmentController.Enrichment;

/** Durable per-source revision coordination; never stores research evidence or generated content. */
@Service
public class StarClosetEventResearchState {
    private static final org.slf4j.Logger log=org.slf4j.LoggerFactory.getLogger(StarClosetEventResearchState.class);
    private final JdbcTemplate jdbc;
    public StarClosetEventResearchState(JdbcTemplate jdbc){this.jdbc=jdbc;}

    public record Status(boolean available,boolean providerEligible,String revision,String state,int attempts,
        boolean canStart,boolean canRetry,OffsetDateTime nextAllowedAt,OffsetDateTime finishedAt,Integer suggestionCount) {}

    static String revision(Enrichment e){
        try{
            MessageDigest digest=MessageDigest.getInstance("SHA-256");
            for(String field:new String[]{"research-v1",e.candidateKey(),e.celebrityName(),e.eventName(),
                e.eventDate()==null?"":e.eventDate().toString(),e.eventType(),e.sourceUrl(),e.sourceTitle(),
                e.imageUrl(),e.photoCreditHint(),e.licenseHint(),e.licenseUrl(),e.rightsStatus()}){
                byte[] bytes=(field==null?"":field).getBytes(StandardCharsets.UTF_8);
                digest.update(java.nio.ByteBuffer.allocate(4).putInt(bytes.length).array());
                digest.update(bytes);
            }
            return HexFormat.of().formatHex(digest.digest());
        }catch(java.security.NoSuchAlgorithmException ex){throw new IllegalStateException("SHA-256 unavailable",ex);}
    }

    public Status status(Enrichment e,boolean eligible){
        String version=revision(e);
        try{
            var rows=jdbc.query("""
                SELECT state,attempts,next_allowed_at,finished_at,suggestion_count,
                    next_allowed_at<=CURRENT_TIMESTAMP AND attempts<3 AS retry_allowed
                FROM starcloset_ingestion.event_research_state WHERE candidate_key=? AND source_revision=?
                """,(rs,n)->new Status(true,eligible,version,rs.getString(1),rs.getInt(2),false,
                    eligible&&rs.getBoolean(6),rs.getObject(3,OffsetDateTime.class),rs.getObject(4,OffsetDateTime.class),
                    rs.getObject(5,Integer.class)),e.candidateKey(),version);
            return rows.isEmpty()?new Status(true,eligible,version,"NOT_STARTED",0,eligible,false,null,null,null):rows.getFirst();
        }catch(DataAccessException ex){return new Status(false,eligible,version,"UNAVAILABLE",0,false,false,null,null,null);}
    }

    public UUID claim(Enrichment e,String requestedRevision,boolean retry){
        String version=revision(e);
        if(!version.equals(requestedRevision))throw new ResponseStatusException(HttpStatus.CONFLICT,"Discovery metadata changed. Refresh the research review.");
        UUID id=UUID.randomUUID();
        try{
            var rows=jdbc.query("""
                INSERT INTO starcloset_ingestion.event_research_state AS existing
                    (candidate_key,source_revision,attempt_id,attempts,state,started_at,next_allowed_at)
                SELECT candidate_key,?,?,1,'RUNNING',CURRENT_TIMESTAMP,CURRENT_TIMESTAMP+interval '30 minutes'
                FROM starcloset_ingestion.candidate
                WHERE candidate_key=? AND review_status<>'REJECTED' AND rights_status<>'REJECTED' AND catalog_event_id IS NULL
                    AND (NOT ? OR EXISTS (SELECT 1 FROM starcloset_ingestion.event_research_state
                        WHERE candidate_key=? AND source_revision=?))
                ON CONFLICT(candidate_key,source_revision) DO UPDATE SET attempt_id=excluded.attempt_id,
                    attempts=existing.attempts+1,state='RUNNING',started_at=excluded.started_at,
                    next_allowed_at=excluded.next_allowed_at,finished_at=NULL,suggestion_count=NULL
                WHERE ? AND existing.attempts<3 AND existing.next_allowed_at<=CURRENT_TIMESTAMP
                RETURNING attempt_id
                """,(rs,n)->rs.getObject(1,UUID.class),version,id,e.candidateKey(),retry,e.candidateKey(),version,retry);
            if(rows.isEmpty())throw new ResponseStatusException(HttpStatus.CONFLICT,
                "Research already requested, retry cooldown or limit reached, or candidate no longer eligible. Refresh review status.");
            return rows.getFirst();
        }catch(DataAccessException ex){throw new ResponseStatusException(HttpStatus.SERVICE_UNAVAILABLE,"Research tracking unavailable. No external request was made.");}
    }

    public void finish(Enrichment e,UUID id,Integer suggestionCount){
        try{
            jdbc.update("""
                UPDATE starcloset_ingestion.event_research_state
                SET state=?,finished_at=CURRENT_TIMESTAMP,suggestion_count=?,
                    next_allowed_at=greatest(next_allowed_at,CURRENT_TIMESTAMP+interval '30 minutes')
                WHERE candidate_key=? AND source_revision=? AND attempt_id=? AND state='RUNNING'
                """,suggestionCount==null?"FAILED":"COMPLETED",suggestionCount,e.candidateKey(),revision(e),id);
        }catch(DataAccessException ex){log.warn("Event research state completion unavailable: {}",ex.getClass().getSimpleName());}
    }
}
