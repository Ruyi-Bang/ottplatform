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

/** Private per-item generation accounting; does not retain generated image previews. */
@Service
public class StarClosetThumbnailGenerationState {
    private final JdbcTemplate jdbc;
    private static final org.slf4j.Logger log=org.slf4j.LoggerFactory.getLogger(StarClosetThumbnailGenerationState.class);
    public StarClosetThumbnailGenerationState(JdbcTemplate jdbc){this.jdbc=jdbc;}
    public record Status(boolean available,int attempts,String state,OffsetDateTime nextAllowedAt,boolean canRetry){}
    static String revision(String prompt){
        try{return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(("thumbnail-v1\n"+prompt).getBytes(StandardCharsets.UTF_8)));}
        catch(java.security.NoSuchAlgorithmException ex){throw new IllegalStateException("SHA-256 unavailable",ex);}
    }
    public Status status(UUID itemId,String revision){
        try{
            var rows=jdbc.query("""
                SELECT attempts,state,next_allowed_at,attempts<3 AND next_allowed_at<=CURRENT_TIMESTAMP
                FROM public.starcloset_thumbnail_generation_state WHERE item_id=? AND descriptor_revision=?
                """,(rs,n)->new Status(true,rs.getInt(1),rs.getString(2),rs.getObject(3,OffsetDateTime.class),rs.getBoolean(4)),itemId,revision);
            return rows.isEmpty()?new Status(true,0,"NOT_STARTED",null,false):rows.getFirst();
        }catch(DataAccessException ex){return new Status(false,0,"UNAVAILABLE",null,false);}
    }
    public UUID claim(UUID itemId,String signature,String revision,boolean retry){
        UUID id=UUID.randomUUID();
        try{
            var rows=jdbc.query("""
                INSERT INTO public.starcloset_thumbnail_generation_state AS existing
                    (item_id,descriptor_revision,attempt_id,attempts,state,started_at,next_allowed_at)
                SELECT i.id,?,?,1,'RUNNING',CURRENT_TIMESTAMP,CURRENT_TIMESTAMP+interval '30 minutes'
                FROM public.starcloset_item_draft i WHERE i.id=? AND
                """+StarClosetDisplayThumbnailController.SIGNATURE+"""
                =? AND NOT EXISTS (SELECT 1 FROM public.starcloset_published_item p WHERE p.id=i.id)
                AND (NOT ? OR EXISTS (SELECT 1 FROM public.starcloset_thumbnail_generation_state
                    WHERE item_id=? AND descriptor_revision=?))
                ON CONFLICT(item_id,descriptor_revision) DO UPDATE SET attempt_id=excluded.attempt_id,
                    attempts=existing.attempts+1,state='RUNNING',started_at=excluded.started_at,
                    next_allowed_at=excluded.next_allowed_at,finished_at=NULL
                WHERE ? AND existing.attempts<3 AND existing.next_allowed_at<=CURRENT_TIMESTAMP
                RETURNING attempt_id
                """,(rs,n)->rs.getObject(1,UUID.class),revision,id,itemId,signature,retry,itemId,revision,retry);
            return rows.isEmpty()?null:rows.getFirst();
        }catch(DataAccessException ex){throw new ResponseStatusException(HttpStatus.SERVICE_UNAVAILABLE,"Thumbnail generation tracking unavailable. No external request was made.");}
    }
    public void finish(UUID itemId,String revision,UUID id,boolean completed){
        try{
            jdbc.update("""
                UPDATE public.starcloset_thumbnail_generation_state SET state=?,finished_at=CURRENT_TIMESTAMP,
                    next_allowed_at=greatest(next_allowed_at,CURRENT_TIMESTAMP+interval '30 minutes')
                WHERE item_id=? AND descriptor_revision=? AND attempt_id=? AND state='RUNNING'
                """,completed?"COMPLETED":"FAILED",itemId,revision,id);
        }catch(DataAccessException ex){log.warn("Thumbnail generation completion unavailable: {}",ex.getClass().getSimpleName());}
    }
}
