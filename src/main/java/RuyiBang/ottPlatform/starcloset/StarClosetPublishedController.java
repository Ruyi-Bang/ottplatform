package RuyiBang.ottPlatform.starcloset;

import io.swagger.v3.oas.annotations.security.SecurityRequirement;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import jakarta.validation.constraints.*;
import org.springframework.http.*;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.server.ResponseStatusException;
import java.time.LocalDate;
import java.util.List;
import java.util.UUID;
import static RuyiBang.ottPlatform.starcloset.StarClosetManualController.*;

/**
 * Explicit publication snapshots. Draft notes, media rights evidence and retailer URLs
 * stay private. No live affiliate links or AI processing.
 */
@RestController
@Tag(name="StarCloset publication")
public class StarClosetPublishedController {
    private final JdbcTemplate jdbc;
    private final TransactionTemplate transaction;

    public StarClosetPublishedController(JdbcTemplate jdbc, PlatformTransactionManager manager) {
        this.jdbc=jdbc;
        this.transaction=new TransactionTemplate(manager);
    }

    public record PublishRequest(
        @AssertTrue(message="Confirm permission to publicly display the cropped photograph") boolean publicationRightsConfirmed,
        @AssertTrue(message="Confirm that the item and event details have been reviewed") boolean editorialReviewConfirmed,
        @NotBlank @Size(max=1000) String description
    ) {}

    public record PublishedItem(UUID id, UUID eventId, String celebrity, String event,
        LocalDate eventDate, String sourceUrl, String photoCredit, Category category,
        String itemName, String brand, String color, String description, int imageWidth,
        int imageHeight, String imagePath, String thumbnailPath) {}

    @PutMapping("/api/starcloset/manual/drafts/items/{itemId}/publish")
    @PreAuthorize("hasAuthority('ROLE_ADMIN')")
    @SecurityRequirement(name="bearerAuth")
    public PublishedItem publish(@PathVariable UUID itemId,@Valid @RequestBody PublishRequest request) {
        return transaction.execute(status -> {
            int changed=jdbc.update("""
                INSERT INTO starcloset_published_item(id,event_id,celebrity,event_name,event_date,
                  source_url,photo_credit,category,item_name,brand,color,description,image_width,image_height)
                SELECT i.id,e.id,e.celebrity,e.event_name,e.event_date,e.source_url,e.photo_credit,
                  i.category,i.item_name,i.brand,i.color,?,i.image_width,i.image_height
                FROM starcloset_item_draft i JOIN starcloset_event_draft e ON e.id=i.event_id WHERE i.id=?
                ON CONFLICT(id) DO UPDATE SET celebrity=EXCLUDED.celebrity,event_name=EXCLUDED.event_name,
                  event_date=EXCLUDED.event_date,source_url=EXCLUDED.source_url,photo_credit=EXCLUDED.photo_credit,
                  category=EXCLUDED.category,item_name=EXCLUDED.item_name,brand=EXCLUDED.brand,
                  color=EXCLUDED.color,description=EXCLUDED.description,image_width=EXCLUDED.image_width,
                  image_height=EXCLUDED.image_height,published_at=now()
                """,request.description().strip(),itemId);
            if(changed==0) throw notFound();
            return load(itemId);
        });
    }

    @DeleteMapping("/api/starcloset/manual/drafts/items/{itemId}/publish")
    @PreAuthorize("hasAuthority('ROLE_ADMIN')")
    @SecurityRequirement(name="bearerAuth")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void unpublish(@PathVariable UUID itemId) {
        jdbc.update("DELETE FROM starcloset_published_item WHERE id=?",itemId);
    }

    @GetMapping("/public/starcloset/catalog")
    @CrossOrigin(origins={"https://starcloset.online","https://www.starcloset.online","https://starcloset-gh9p.onrender.com"})
    public List<PublishedItem> catalog(@RequestParam(defaultValue="0") int page,
            @RequestParam(defaultValue="24") int size,
            @RequestParam(required=false) Category category,
            @RequestParam(required=false) @Size(max=150) String q) {
        if(page<0 || page>10000 || size<1 || size>50 || (q!=null && q.length()>150))
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST,"Invalid catalog filter or pagination");
        String term=q==null?"":q.strip().toLowerCase(java.util.Locale.ROOT);
        String cat=category==null?"":category.name();
        return jdbc.query("""
            SELECT * FROM starcloset_published_item
            WHERE (?='' OR category=?) AND
              (?='' OR strpos(lower(celebrity||' '||event_name||' '||item_name||' '||coalesce(brand,'')),?)>0)
            ORDER BY published_at DESC,id DESC LIMIT ? OFFSET ?
            """,(rs,n)->map(rs),cat,cat,term,term,size,(long)page*size);
    }

    @GetMapping("/public/starcloset/catalog/{itemId}")
    @CrossOrigin(origins={"https://starcloset.online","https://www.starcloset.online","https://starcloset-gh9p.onrender.com"})
    public PublishedItem item(@PathVariable UUID itemId) {
        return load(itemId);
    }

    @GetMapping(value="/public/starcloset/catalog/{itemId}/image",produces=MediaType.IMAGE_JPEG_VALUE)
    @CrossOrigin(origins={"https://starcloset.online","https://www.starcloset.online","https://starcloset-gh9p.onrender.com"})
    public ResponseEntity<byte[]> image(@PathVariable UUID itemId) {return picture(itemId,false);}

    @GetMapping(value="/public/starcloset/catalog/{itemId}/thumbnail",produces=MediaType.IMAGE_JPEG_VALUE)
    @CrossOrigin(origins={"https://starcloset.online","https://www.starcloset.online","https://starcloset-gh9p.onrender.com"})
    public ResponseEntity<byte[]> thumbnail(@PathVariable UUID itemId) {return picture(itemId,true);}

    private PublishedItem load(UUID id) {
        var rows=jdbc.query("SELECT * FROM starcloset_published_item WHERE id=?",(rs,n)->map(rs),id);
        if(rows.isEmpty()) throw notFound();
        return rows.getFirst();
    }

    private ResponseEntity<byte[]> picture(UUID id,boolean small) {
        String sql=small?
            "SELECT i.thumbnail_bytes FROM starcloset_published_item p JOIN starcloset_item_draft i ON i.id=p.id WHERE p.id=?":
            "SELECT i.image_bytes FROM starcloset_published_item p JOIN starcloset_item_draft i ON i.id=p.id WHERE p.id=?";
        var rows=jdbc.query(sql,(rs,n)->rs.getBytes(1),id);
        if(rows.isEmpty()) throw notFound();
        return ResponseEntity.ok().contentType(MediaType.IMAGE_JPEG)
            .header("X-Content-Type-Options","nosniff").cacheControl(CacheControl.noStore()).body(rows.getFirst());
    }

    private static PublishedItem map(java.sql.ResultSet rs) throws java.sql.SQLException {
        UUID id=rs.getObject("id",UUID.class);
        String base="/public/starcloset/catalog/"+id;
        return new PublishedItem(id,rs.getObject("event_id",UUID.class),rs.getString("celebrity"),
            rs.getString("event_name"),rs.getObject("event_date",LocalDate.class),rs.getString("source_url"),
            rs.getString("photo_credit"),Category.valueOf(rs.getString("category")),rs.getString("item_name"),
            rs.getString("brand"),rs.getString("color"),rs.getString("description"),rs.getInt("image_width"),
            rs.getInt("image_height"),base+"/image",base+"/thumbnail");
    }

    private static ResponseStatusException notFound() {
        return new ResponseStatusException(HttpStatus.NOT_FOUND,"Catalog item not found");
    }
}
