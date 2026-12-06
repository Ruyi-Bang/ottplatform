package RuyiBang.ottPlatform.starcloset;

import io.swagger.v3.oas.annotations.security.SecurityRequirement;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import jakarta.validation.constraints.*;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.http.*;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.multipart.MultipartFile;
import org.springframework.web.server.ResponseStatusException;
import javax.imageio.ImageIO;
import java.awt.*;
import java.awt.image.BufferedImage;
import java.io.*;
import java.time.LocalDate;
import java.util.Base64;
import java.util.List;
import java.util.ArrayList;
import java.util.UUID;
import java.util.concurrent.Semaphore;
import static RuyiBang.ottPlatform.starcloset.StarClosetManualController.*;

/**
 * PostgreSQL-backed pilot catalog. Stores reviewed photo crops, not original uploads.
 * All routes are private to administrators. Public publishing is a separate future step.
 */
@RestController
@RequestMapping("/api/starcloset/manual/drafts")
@PreAuthorize("hasAuthority('ROLE_ADMIN')")
@SecurityRequirement(name = "bearerAuth")
@Tag(name = "StarCloset catalog drafts")
public class StarClosetDraftController {
    private final JdbcTemplate jdbc;
    private final TransactionTemplate transaction;
    private final Semaphore slots = new Semaphore(1);
    private volatile boolean schemaReady;

    public StarClosetDraftController(JdbcTemplate jdbc, PlatformTransactionManager manager) {
        this.jdbc = jdbc;
        this.transaction = new TransactionTemplate(manager);
    }

    // Additive PostgreSQL schema, initialized on first authorized use, never during OTT startup.
    private synchronized void ensureSchema() {
        if (schemaReady) return;
        transaction.executeWithoutResult(status -> {
            jdbc.execute("""
                CREATE TABLE IF NOT EXISTS starcloset_event_draft (
                  id uuid PRIMARY KEY, celebrity varchar(150) NOT NULL, event_name varchar(200) NOT NULL,
                  event_date date NOT NULL, source_url varchar(2048) NOT NULL,
                  photo_credit varchar(300) NOT NULL, media_rights varchar(1000) NOT NULL,
                  created_at timestamptz NOT NULL DEFAULT now()
                )
                """);
            jdbc.execute("""
                CREATE TABLE IF NOT EXISTS starcloset_item_draft (
                  id uuid PRIMARY KEY, event_id uuid NOT NULL REFERENCES starcloset_event_draft(id) ON DELETE CASCADE,
                  category varchar(30) NOT NULL, item_name varchar(150) NOT NULL,
                  brand varchar(100), color varchar(100), notes varchar(500),
                  crop_x integer NOT NULL, crop_y integer NOT NULL, crop_width integer NOT NULL, crop_height integer NOT NULL,
                  image_width integer NOT NULL, image_height integer NOT NULL,
                  image_bytes bytea NOT NULL, thumbnail_bytes bytea NOT NULL,
                  retailer_url varchar(2048), match_type varchar(10), match_evidence varchar(1000),
                  created_at timestamptz NOT NULL DEFAULT now()
                )
                """);
            jdbc.execute("CREATE INDEX IF NOT EXISTS starcloset_draft_event_idx ON starcloset_item_draft(event_id)");
        });
        schemaReady = true;
    }

    public record DraftSummary(UUID id, String celebrity, String event, LocalDate eventDate,
        String sourceUrl, String photoCredit, String mediaRights, long itemCount) {}
    public record DraftItem(UUID id, Category category, String itemName, String brand, String color,
        String notes, CropRegion crop, int imageWidth, int imageHeight, String retailerUrl,
        MatchType matchType, String matchEvidence, String imagePath, String thumbnailPath) {}
    public record DraftDetail(DraftSummary event, List<DraftItem> items, String status) {}
    public record ProductMatch(@NotBlank @Size(max=2048) String retailerUrl,
        @NotNull MatchType matchType, @NotBlank @Size(max=1000) String evidence) {}
    public record ItemEdit(@NotNull Category category, @NotBlank @Size(max=150) String itemName,
        @Size(max=100) String brand, @Size(max=100) String color, @Size(max=500) String notes) {}

    @PostMapping(consumes=MediaType.MULTIPART_FORM_DATA_VALUE)
    @ResponseStatus(HttpStatus.CREATED)
    public DraftDetail create(@Valid @RequestPart("request") ExtractRequest request,
            @RequestPart("image") MultipartFile photo) {
        validateHttps(request.sourceUrl());
        if (!request.mediaPermissionConfirmed()) throw new ResponseStatusException(HttpStatus.BAD_REQUEST,
            "Confirm permission to use the photo");
        if (!slots.tryAcquire()) throw new ResponseStatusException(HttpStatus.TOO_MANY_REQUESTS, "Image processing busy");
        try {
            BufferedImage source = decodeImage(photo);
            ExtractResponse extracted;
            try { extracted = cropItems(request, source); } finally { source.flush(); }
            List<byte[]> pictures = new ArrayList<>();
            List<byte[]> thumbs = new ArrayList<>();
            for (CroppedItem item : extracted.items()) {
                byte[] bytes = Base64.getDecoder().decode(item.imageBase64());
                pictures.add(bytes);
                thumbs.add(thumbnail(bytes));
            }
            ensureSchema();
            UUID eventId = UUID.randomUUID();
            transaction.executeWithoutResult(status -> {
                jdbc.update("""
                    INSERT INTO starcloset_event_draft(id,celebrity,event_name,event_date,source_url,photo_credit,media_rights)
                    VALUES (?,?,?,?,?,?,?)
                    """, eventId, request.celebrity(), request.event(), request.eventDate(), request.sourceUrl(),
                    request.photoCredit(), request.mediaRights());
                for (int i=0;i<extracted.items().size();i++) {
                    CroppedItem item=extracted.items().get(i);
                    CropRegion region=item.crop();
                    jdbc.update("""
                        INSERT INTO starcloset_item_draft(id,event_id,category,item_name,brand,color,notes,
                          crop_x,crop_y,crop_width,crop_height,image_width,image_height,image_bytes,thumbnail_bytes)
                        VALUES (?,?,?,?,?,?,?,?,?,?,?,?,?,?,?)
                        """, UUID.randomUUID(),eventId,item.category().name(),item.itemName(),item.brand(),item.color(),item.notes(),
                        region.x(),region.y(),region.width(),region.height(),item.imageWidth(),item.imageHeight(),pictures.get(i),thumbs.get(i));
                }
            });
            return detail(eventId);
        } finally { slots.release(); }
    }

    @GetMapping
    public List<DraftSummary> list(@RequestParam(defaultValue="0") int page,
            @RequestParam(defaultValue="20") int size) {
        ensureSchema();
        if (page<0 || page>10000 || size<1 || size>50)
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST,"Invalid pagination");
        return jdbc.query("""
            SELECT e.*, (SELECT count(*) FROM starcloset_item_draft i WHERE i.event_id=e.id) AS item_count
            FROM starcloset_event_draft e ORDER BY created_at DESC,id DESC LIMIT ? OFFSET ?
            """, (rs,n)->summary(rs),size,(long)page*size);
    }

    @GetMapping("/{eventId}")
    public DraftDetail detail(@PathVariable UUID eventId) {
        ensureSchema();
        var events=jdbc.query("""
            SELECT e.*, (SELECT count(*) FROM starcloset_item_draft i WHERE i.event_id=e.id) AS item_count
            FROM starcloset_event_draft e WHERE id=?
            """,(rs,n)->summary(rs),eventId);
        if(events.isEmpty()) throw notFound();
        var items=jdbc.query("""
            SELECT id,category,item_name,brand,color,notes,crop_x,crop_y,crop_width,crop_height,
              image_width,image_height,retailer_url,match_type,match_evidence
            FROM starcloset_item_draft WHERE event_id=? ORDER BY created_at,id
            """,(rs,n)->{
                UUID id=rs.getObject("id",UUID.class);
                String match=rs.getString("match_type");
                String base="/api/starcloset/manual/drafts/items/"+id;
                return new DraftItem(id,Category.valueOf(rs.getString("category")),rs.getString("item_name"),
                    rs.getString("brand"),rs.getString("color"),rs.getString("notes"),
                    new CropRegion(rs.getInt("crop_x"),rs.getInt("crop_y"),rs.getInt("crop_width"),rs.getInt("crop_height")),
                    rs.getInt("image_width"),rs.getInt("image_height"),rs.getString("retailer_url"),
                    match==null?null:MatchType.valueOf(match),rs.getString("match_evidence"),base+"/image",base+"/thumbnail");
            },eventId);
        return new DraftDetail(events.getFirst(),items,"DRAFT");
    }

    @PatchMapping("/items/{itemId}")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void edit(@PathVariable UUID itemId,@Valid @RequestBody ItemEdit request) {
        ensureSchema();
        // Changing the item clears its previous product match.
        changed(jdbc.update("""
            UPDATE starcloset_item_draft SET category=?,item_name=?,brand=?,color=?,notes=?,
              retailer_url=NULL,match_type=NULL,match_evidence=NULL WHERE id=?
            """,request.category().name(),request.itemName(),request.brand(),request.color(),request.notes(),itemId));
    }

    @PutMapping("/items/{itemId}/product-match")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void match(@PathVariable UUID itemId,@Valid @RequestBody ProductMatch request) {
        ensureSchema();
        String url=validateHttps(request.retailerUrl()).toASCIIString();
        changed(jdbc.update("""
            UPDATE starcloset_item_draft SET retailer_url=?,match_type=?,match_evidence=? WHERE id=?
            """,url,request.matchType().name(),request.evidence(),itemId));
    }

    @GetMapping(value="/items/{itemId}/image",produces=MediaType.IMAGE_JPEG_VALUE)
    public ResponseEntity<byte[]> image(@PathVariable UUID itemId) { return picture(itemId,false); }

    @GetMapping(value="/items/{itemId}/thumbnail",produces=MediaType.IMAGE_JPEG_VALUE)
    public ResponseEntity<byte[]> thumbnail(@PathVariable UUID itemId) { return picture(itemId,true); }

    private ResponseEntity<byte[]> picture(UUID id,boolean thumbnail) {
        ensureSchema();
        // Fixed column selection, not user-controlled SQL.
        String sql=thumbnail?"SELECT thumbnail_bytes FROM starcloset_item_draft WHERE id=?":
            "SELECT image_bytes FROM starcloset_item_draft WHERE id=?";
        List<byte[]> rows=jdbc.query(sql,(rs,n)->rs.getBytes(1),id);
        if(rows.isEmpty()) throw notFound();
        return ResponseEntity.ok().contentType(MediaType.IMAGE_JPEG)
            .header("X-Content-Type-Options","nosniff").cacheControl(CacheControl.noStore()).body(rows.getFirst());
    }

    @DeleteMapping("/items/{itemId}")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void deleteItem(@PathVariable UUID itemId) {
        ensureSchema(); changed(jdbc.update("DELETE FROM starcloset_item_draft WHERE id=?",itemId));
    }

    @DeleteMapping("/{eventId}")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void deleteEvent(@PathVariable UUID eventId) {
        ensureSchema(); changed(jdbc.update("DELETE FROM starcloset_event_draft WHERE id=?",eventId));
    }

    private static void changed(int count) { if(count==0) throw notFound(); }
    private static ResponseStatusException notFound() {
        return new ResponseStatusException(HttpStatus.NOT_FOUND,"Draft or item not found");
    }

    private static DraftSummary summary(java.sql.ResultSet rs) throws java.sql.SQLException {
        return new DraftSummary(rs.getObject("id",UUID.class),rs.getString("celebrity"),rs.getString("event_name"),
            rs.getObject("event_date",LocalDate.class),rs.getString("source_url"),rs.getString("photo_credit"),
            rs.getString("media_rights"),rs.getLong("item_count"));
    }

    static byte[] thumbnail(byte[] jpeg) {
        try {
            BufferedImage input=ImageIO.read(new ByteArrayInputStream(jpeg));
            if(input==null) throw new IOException("Invalid crop");
            double scale=Math.min(1,256.0/Math.max(input.getWidth(),input.getHeight()));
            BufferedImage output=new BufferedImage(Math.max(1,(int)Math.round(input.getWidth()*scale)),
                Math.max(1,(int)Math.round(input.getHeight()*scale)),BufferedImage.TYPE_INT_RGB);
            Graphics2D g=output.createGraphics();
            try {
                g.setRenderingHint(RenderingHints.KEY_INTERPOLATION,RenderingHints.VALUE_INTERPOLATION_BILINEAR);
                g.drawImage(input,0,0,output.getWidth(),output.getHeight(),null);
            } finally {g.dispose();input.flush();}
            try(ByteArrayOutputStream buffer=new ByteArrayOutputStream()) {
                if(!ImageIO.write(output,"jpeg",buffer)) throw new IOException("JPEG encoding unavailable");
                return buffer.toByteArray();
            } finally {output.flush();}
        } catch(IOException ex) {throw new ResponseStatusException(HttpStatus.INTERNAL_SERVER_ERROR,"Thumbnail generation failed");}
    }
}
