package RuyiBang.ottPlatform.starcloset;

import org.springframework.dao.DataAccessException;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.web.server.ResponseStatusException;
import java.security.MessageDigest;
import java.nio.charset.StandardCharsets;
import java.time.OffsetDateTime;
import java.util.HexFormat;
import java.util.UUID;

/** Coordination for exact normalized JPEG duplicates. No image or model output is retained. */
@Service
public class StarClosetVisionState {
    private static final org.slf4j.Logger log=org.slf4j.LoggerFactory.getLogger(StarClosetVisionState.class);
    private final JdbcTemplate jdbc;
    public StarClosetVisionState(JdbcTemplate jdbc){this.jdbc=jdbc;}
    public record Status(int attempts,String state,OffsetDateTime nextAllowedAt,Integer suggestionCount,boolean canRetry){}
    public record Claim(UUID id,Status status){}

    static String revision(byte[] jpeg){
        try{
            MessageDigest digest=MessageDigest.getInstance("SHA-256");
            digest.update("starcloset-vision-v1\n".getBytes(StandardCharsets.UTF_8));
            return HexFormat.of().formatHex(digest.digest(jpeg));
        }catch(java.security.NoSuchAlgorithmException ex){throw new IllegalStateException("SHA-256 unavailable",ex);}
    }

    public Claim claim(String revision,boolean retry){
        UUID id=UUID.randomUUID();
        try{
            var rows=jdbc.query("""
                INSERT INTO public.starcloset_vision_state AS existing
                    (photo_revision,attempt_id,attempts,state,started_at,next_allowed_at)
                SELECT ?,?,1,'RUNNING',CURRENT_TIMESTAMP,CURRENT_TIMESTAMP+interval '30 minutes'
                WHERE NOT ? OR EXISTS(SELECT 1 FROM public.starcloset_vision_state WHERE photo_revision=?)
                ON CONFLICT(photo_revision) DO UPDATE SET attempt_id=excluded.attempt_id,
                    attempts=existing.attempts+1,state='RUNNING',started_at=excluded.started_at,
                    next_allowed_at=excluded.next_allowed_at,finished_at=NULL,suggestion_count=NULL
                WHERE ? AND existing.attempts<3 AND existing.next_allowed_at<=CURRENT_TIMESTAMP
                RETURNING attempt_id
                """,(rs,n)->rs.getObject(1,UUID.class),revision,id,retry,revision,retry);
            if(!rows.isEmpty())return new Claim(rows.getFirst(),null);
            return new Claim(null,status(revision));
        }catch(DataAccessException ex){
            throw new ResponseStatusException(HttpStatus.SERVICE_UNAVAILABLE,"Photo analysis tracking unavailable. No external request was made.");
        }
    }
    public Status status(String revision){
        try{
            var rows=jdbc.query("""
                SELECT attempts,state,next_allowed_at,suggestion_count,
                    attempts<3 AND next_allowed_at<=CURRENT_TIMESTAMP
                FROM public.starcloset_vision_state WHERE photo_revision=?
                """,(rs,n)->new Status(rs.getInt(1),rs.getString(2),rs.getObject(3,OffsetDateTime.class),
                    rs.getObject(4,Integer.class),rs.getBoolean(5)),revision);
            return rows.isEmpty()?new Status(0,"NOT_STARTED",null,null,false):rows.getFirst();
        }catch(DataAccessException ex){return null;}
    }
    public void finish(String revision,UUID id,Integer count){
        try{
            jdbc.update("""
                UPDATE public.starcloset_vision_state SET state=?,finished_at=CURRENT_TIMESTAMP,suggestion_count=?,
                    next_allowed_at=greatest(next_allowed_at,CURRENT_TIMESTAMP+interval '30 minutes')
                WHERE photo_revision=? AND attempt_id=? AND state='RUNNING'
                """,count==null?"FAILED":"COMPLETED",count,revision,id);
        }catch(DataAccessException ex){log.warn("Photo analysis state completion unavailable: {}",ex.getClass().getSimpleName());}
    }
}
