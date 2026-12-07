package RuyiBang.ottPlatform.starcloset;

import io.swagger.v3.oas.annotations.security.SecurityRequirement;
import jakarta.validation.Valid;
import jakarta.validation.constraints.*;
import org.springframework.http.*;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.server.ResponseStatusException;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.util.*;

@RestController
@RequestMapping("/api/starcloset/manual/social")
@PreAuthorize("hasAuthority('ROLE_ADMIN')")
@SecurityRequirement(name="bearerAuth")
public class StarClosetSocialController {
    private final JdbcTemplate jdbc;
    private final TransactionTemplate transaction;
    public StarClosetSocialController(JdbcTemplate jdbc,PlatformTransactionManager manager){
        this.jdbc=jdbc;this.transaction=new TransactionTemplate(manager);
    }
    public record SocialDraft(UUID id,UUID eventId,String platform,String status,String caption,
        String catalogUrl,String celebrity,String event,long publishedItems,boolean coverApproved) {}
    public record Edit(@NotBlank @Size(max=2200) String caption) {}

    @GetMapping("/events/{eventId}")
    public SocialDraft draft(@PathVariable UUID eventId){
        requireSchema();
        return load(eventId);
    }
    @PutMapping("/events/{eventId}/caption")
    public SocialDraft edit(@PathVariable UUID eventId,@Valid @RequestBody Edit edit){
        requireSchema();
        return transaction.execute(s->{
            int changed=jdbc.update("""
                UPDATE starcloset_social_post SET caption=?,status='DRAFT',updated_at=now()
                WHERE event_id=? AND platform='INSTAGRAM'
                """,edit.caption().strip(),eventId);
            if(changed==0)throw missing();
            return load(eventId);
        });
    }
    private void requireSchema(){
        Boolean available=jdbc.queryForObject("SELECT to_regclass('starcloset_social_post') IS NOT NULL",Boolean.class);
        if(!Boolean.TRUE.equals(available))throw new ResponseStatusException(HttpStatus.SERVICE_UNAVAILABLE,
            "Apply the social draft database migration before using Social Media Studio.");
    }
    private SocialDraft load(UUID id){
        var rows=jdbc.query("""
            SELECT s.id,s.event_id,s.platform,s.status,s.caption,e.celebrity,e.event_name,
              (SELECT count(*) FROM starcloset_published_item p WHERE p.event_id=e.id) AS items,
              coalesce(c.public_approved,false) AS cover_approved
            FROM starcloset_social_post s JOIN starcloset_event_draft e ON e.id=s.event_id
            LEFT JOIN starcloset_event_cover c ON c.event_id=e.id
            WHERE s.event_id=? AND s.platform='INSTAGRAM'
            """,(rs,n)->{
                String celebrity=rs.getString("celebrity"),event=rs.getString("event_name");
                String url="https://starcloset.online/catalog?celebrity="+encode(celebrity)
                    +"&eventId="+id+"&event="+encode(event);
                String caption=rs.getString("caption");
                if(caption==null)caption=celebrity+" | "+event
                    +"\nCelebrity style, decoded. Explore the documented look and product matches at StarCloset.online.\n"
                    +"#StarCloset #CelebrityStyle #FashionArchive";
                return new SocialDraft(rs.getObject("id",UUID.class),id,rs.getString("platform"),
                    rs.getString("status"),caption,url,celebrity,event,rs.getLong("items"),rs.getBoolean("cover_approved"));
            },id);
        if(rows.isEmpty())throw missing();
        return rows.getFirst();
    }
    private static String encode(String value){return URLEncoder.encode(value,StandardCharsets.UTF_8);}
    private static ResponseStatusException missing(){
        return new ResponseStatusException(HttpStatus.NOT_FOUND,"Publish a fashion item before preparing its event's social draft.");
    }
    @ExceptionHandler(ResponseStatusException.class)
    public ResponseEntity<Map<String,String>> status(ResponseStatusException ex){
        return ResponseEntity.status(ex.getStatusCode()).body(Map.of("message",ex.getReason()==null?"Request failed":ex.getReason()));
    }
}
