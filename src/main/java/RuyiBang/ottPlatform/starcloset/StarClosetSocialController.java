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
    public record CaptionOption(String style,String caption) {}
    public record CaptionSuggestions(UUID eventId,String catalogUrl,long publishedItems,List<String> hashtags,
                                     List<String> photoCredits,List<CaptionOption> options) {}
    record CaptionItem(String celebrity,String event,String category,String name,String credit,String code,long total) {}

    /** Read-only, deterministic templates. Never send content to a provider or post to a social account. */
    @GetMapping("/events/{eventId}/caption-suggestions")
    public ResponseEntity<CaptionSuggestions> suggestions(@PathVariable UUID eventId){
        var items=jdbc.query("""
            SELECT p.celebrity,p.event_name,p.category,p.item_name,p.photo_credit,e.look_code,count(*) OVER() AS total
            FROM starcloset_published_item p JOIN starcloset_event_draft e ON e.id=p.event_id
            WHERE p.event_id=? ORDER BY p.published_at DESC,p.id LIMIT 50
            """,(rs,n)->new CaptionItem(rs.getString(1),rs.getString(2),rs.getString(3),
                rs.getString(4),rs.getString(5),rs.getString(6),rs.getLong(7)),eventId);
        if(items.isEmpty())throw missing();
        var first=items.getFirst();
        String code=first.code();
        String url=code!=null&&code.matches("[a-f0-9]{6}")?"https://starcloset.online/l/"+code:
            "https://starcloset.online/catalog?celebrity="+encode(first.celebrity())+"&eventId="+eventId+"&event="+encode(first.event());
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(buildSuggestions(eventId,url,items));
    }

    static CaptionSuggestions buildSuggestions(UUID eventId,String url,List<CaptionItem> items){
        CaptionItem first=items.getFirst();
        String heading=clean(first.celebrity(),150)+" | "+clean(first.event(),200);
        Set<String> tags=new LinkedHashSet<>(List.of("#StarCloset","#CelebrityStyle","#FashionArchive"));
        String personTag=hashtag(first.celebrity());if(!personTag.isEmpty())tags.add(personTag);
        Map<String,String> categoryTags=Map.of("APPAREL","#FashionDetails","FOOTWEAR","#FootwearStyle","BAGS","#BagStyle",
            "JEWELRY","#JewelryStyle","ACCESSORIES","#AccessoryStyle");
        for(var item:items){String tag=categoryTags.get(item.category()==null?"":item.category());if(tag!=null)tags.add(tag);if(tags.size()>=5)break;}
        List<String> hashtags=tags.stream().limit(5).toList();
        String tail="\n\nExplore the documented look: "+url+"\n\n"+String.join(" ",hashtags);
        List<String> names=items.stream().map(i->clean(i.name(),100)).filter(n->!n.isBlank()).distinct().limit(4).toList();
        List<String> credits=items.stream().map(i->clean(i.credit(),300)).filter(c->!c.isBlank()).distinct().toList();
        String pieces=names.isEmpty()?"Explore the published fashion details.":"Featured pieces: "+String.join(" · ",names)+".";
        String creditLine=credits.isEmpty()?"":"\nPhoto credits (featured records): "+String.join(" · ",credits.stream().limit(3).toList())+(credits.size()>3?" · additional credits on the catalog":"");
        var options=List.of(
            new CaptionOption("EDITORIAL",heading+"\n\nCelebrity style, decoded. "+pieces+tail),
            new CaptionOption("QUICK",heading+"\n"+first.total()+" documented fashion "+(first.total()==1?"piece":"pieces")+" in the archive."+tail),
            new CaptionOption("CREDIT_FOCUSED",heading+"\n\n"+pieces+creditLine+tail));
        return new CaptionSuggestions(eventId,url,first.total(),hashtags,credits,options);
    }

    private static String clean(String value,int max){
        if(value==null)return "";
        String v=value.replaceAll("[\\p{Cntrl}]"," ").replaceAll("\\s+"," ").strip();
        return v.substring(0,Math.min(v.length(),max));
    }
    private static String hashtag(String value){
        String v=clean(value,150).replaceAll("[^\\p{L}\\p{N}]","");
        return v.isEmpty()||v.length()>60?"":"#"+v;
    }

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
