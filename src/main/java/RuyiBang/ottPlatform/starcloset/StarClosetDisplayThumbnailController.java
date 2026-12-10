package RuyiBang.ottPlatform.starcloset;

import io.swagger.v3.oas.annotations.security.SecurityRequirement;
import org.springframework.http.*;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.multipart.MultipartFile;
import org.springframework.web.server.ResponseStatusException;

import java.awt.*;
import java.awt.image.BufferedImage;
import java.time.OffsetDateTime;
import java.util.List;
import java.util.UUID;
import static RuyiBang.ottPlatform.starcloset.StarClosetManualController.*;

/** Independent approved product artwork. Original media is never replaced. */
@RestController
public class StarClosetDisplayThumbnailController {
    private final JdbcTemplate jdbc;
    private final TransactionTemplate transaction;
    public StarClosetDisplayThumbnailController(JdbcTemplate jdbc,PlatformTransactionManager manager){
        this.jdbc=jdbc;this.transaction=new TransactionTemplate(manager);
    }
    public enum Kind { AI_ILLUSTRATION, RETAILER_IMAGE, LOCAL_PRODUCT_VISUAL }
    public record Status(boolean storageAvailable,boolean approved,String kind,String provenance,
                         Integer width,Integer height,OffsetDateTime approvedAt) {}
    record PublicAsset(UUID id,String kind,OffsetDateTime approvedAt) {}

    // Bind the approval to the reviewed item and source; changing either hides stale artwork.
    static final String SIGNATURE="md5(jsonb_build_array(i.category,i.item_name,i.brand,i.color,i.source_photo_id,i.retailer_url,i.match_type)::text)";
    static final String PUBLIC_JOIN="""
        FROM public.starcloset_display_thumbnail a
        JOIN public.starcloset_item_draft i ON i.id=a.item_id
        JOIN public.starcloset_published_item p ON p.id=i.id
        WHERE a.item_signature=
        """+SIGNATURE+"""
         AND p.category=i.category AND p.item_name=i.item_name
         AND p.brand IS NOT DISTINCT FROM i.brand AND p.color IS NOT DISTINCT FROM i.color
        """;

    static boolean available(JdbcTemplate jdbc){
        return Boolean.TRUE.equals(jdbc.queryForObject(
            "SELECT to_regclass('public.starcloset_display_thumbnail') IS NOT NULL",Boolean.class));
    }
    static List<PublicAsset> publicAssets(JdbcTemplate jdbc,List<UUID> ids){
        if(ids.isEmpty()||!available(jdbc))return List.of();
        String placeholders=String.join(",",java.util.Collections.nCopies(ids.size(),"?"));
        return jdbc.query("SELECT a.item_id,a.kind,a.approved_at "+PUBLIC_JOIN+" AND a.item_id IN ("+placeholders+")",
            (rs,n)->new PublicAsset(rs.getObject(1,UUID.class),rs.getString(2),rs.getObject(3,OffsetDateTime.class)),ids.toArray());
    }
    private void requireStorage(){
        if(!available(jdbc))throw new ResponseStatusException(HttpStatus.SERVICE_UNAVAILABLE,"Product thumbnail storage has not been provisioned. Existing catalog media is unchanged.");
    }

    @GetMapping("/api/starcloset/manual/drafts/items/{id}/display-thumbnail")
    @PreAuthorize("hasAuthority('ROLE_ADMIN')")
    @SecurityRequirement(name="bearerAuth")
    public ResponseEntity<Status> status(@PathVariable UUID id){
        if(!available(jdbc))return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(new Status(false,false,null,null,null,null,null));
        var rows=jdbc.query("SELECT a.kind,a.provenance,a.width,a.height,a.approved_at FROM public.starcloset_display_thumbnail a JOIN public.starcloset_item_draft i ON i.id=a.item_id WHERE a.item_id=? AND a.item_signature="+SIGNATURE,
            (rs,n)->new Status(true,true,rs.getString(1),rs.getString(2),rs.getInt(3),rs.getInt(4),rs.getObject(5,OffsetDateTime.class)),id);
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(rows.isEmpty()?new Status(true,false,null,null,null,null,null):rows.getFirst());
    }

    @PutMapping(value="/api/starcloset/manual/drafts/items/{id}/display-thumbnail",consumes=MediaType.MULTIPART_FORM_DATA_VALUE)
    @PreAuthorize("hasAuthority('ROLE_ADMIN')")
    @SecurityRequirement(name="bearerAuth")
    public ResponseEntity<Status> approve(@PathVariable UUID id,@RequestPart("image") MultipartFile image,
            @RequestParam Kind kind,@RequestParam String provenance,
            @RequestParam(defaultValue="false") boolean rightsConfirmed,
            @RequestParam(defaultValue="false") boolean editorialReviewConfirmed,
            @RequestParam(required=false) String expectedSignature){
        requireStorage();
        if(!rightsConfirmed||!editorialReviewConfirmed||provenance.isBlank()||provenance.length()>1000)
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST,"Confirm image rights, provenance and editorial review.");
        if(!IMAGE_SLOTS.tryAcquire())throw new ResponseStatusException(HttpStatus.TOO_MANY_REQUESTS,"Image processing is busy.");
        EncodedJpeg normalized;
        try {
            BufferedImage source=decodeImage(image);
            try {normalized=normalize(source);}finally{source.flush();}
        }finally{IMAGE_SLOTS.release();}
        transaction.executeWithoutResult(tx->{
            var locked=jdbc.query("SELECT "+SIGNATURE+" FROM public.starcloset_item_draft i WHERE i.id=? FOR UPDATE",
                (rs,n)->rs.getString(1),id);
            if(locked.isEmpty())throw missing();
            if(expectedSignature!=null&&!locked.getFirst().equals(expectedSignature))
                throw new ResponseStatusException(HttpStatus.CONFLICT,"Item details changed since artwork review. Regenerate or reselect artwork.");
            Boolean published=jdbc.queryForObject("SELECT EXISTS(SELECT 1 FROM public.starcloset_published_item WHERE id=?)",Boolean.class,id);
            if(Boolean.TRUE.equals(published))throw new ResponseStatusException(HttpStatus.CONFLICT,"Unpublish this item before changing its display artwork.");
            jdbc.update("""
                INSERT INTO public.starcloset_display_thumbnail(item_id,item_signature,kind,provenance,image_bytes,width,height)
                VALUES(?,?,?,?,?,?,?)
                ON CONFLICT(item_id) DO UPDATE SET item_signature=EXCLUDED.item_signature,kind=EXCLUDED.kind,
                  provenance=EXCLUDED.provenance,image_bytes=EXCLUDED.image_bytes,width=EXCLUDED.width,
                  height=EXCLUDED.height,approved_at=now()
                """,id,locked.getFirst(),kind.name(),provenance.strip(),normalized.bytes(),normalized.width(),normalized.height());
        });
        return status(id);
    }

    @DeleteMapping("/api/starcloset/manual/drafts/items/{id}/display-thumbnail")
    @PreAuthorize("hasAuthority('ROLE_ADMIN')")
    @SecurityRequirement(name="bearerAuth")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void remove(@PathVariable UUID id){
        requireStorage();
        transaction.executeWithoutResult(tx->{
            var locked=jdbc.query("SELECT id FROM public.starcloset_item_draft WHERE id=? FOR UPDATE",(rs,n)->rs.getObject(1,UUID.class),id);
            if(locked.isEmpty())throw missing();
            if(Boolean.TRUE.equals(jdbc.queryForObject("SELECT EXISTS(SELECT 1 FROM public.starcloset_published_item WHERE id=?)",Boolean.class,id)))
                throw new ResponseStatusException(HttpStatus.CONFLICT,"Unpublish this item before changing its display artwork.");
            jdbc.update("DELETE FROM public.starcloset_display_thumbnail WHERE item_id=?",id);
        });
    }

    @GetMapping(value="/api/starcloset/manual/drafts/items/{id}/display-thumbnail/image",produces=MediaType.IMAGE_JPEG_VALUE)
    @PreAuthorize("hasAuthority('ROLE_ADMIN')")
    @SecurityRequirement(name="bearerAuth")
    public ResponseEntity<byte[]> privateImage(@PathVariable UUID id){
        requireStorage();
        var rows=jdbc.query("SELECT a.image_bytes FROM public.starcloset_display_thumbnail a JOIN public.starcloset_item_draft i ON i.id=a.item_id WHERE a.item_id=? AND a.item_signature="+SIGNATURE,(rs,n)->rs.getBytes(1),id);
        return picture(rows);
    }

    @GetMapping(value="/public/starcloset/catalog/{id}/display-thumbnail",produces=MediaType.IMAGE_JPEG_VALUE)
    @CrossOrigin(origins={"https://starcloset.online","https://www.starcloset.online","https://starcloset-gh9p.onrender.com"})
    public ResponseEntity<byte[]> publicImage(@PathVariable UUID id){
        if(!available(jdbc))throw missing();
        return picture(jdbc.query("SELECT a.image_bytes "+PUBLIC_JOIN+" AND a.item_id=?",(rs,n)->rs.getBytes(1),id));
    }

    static EncodedJpeg normalize(BufferedImage source){
        BufferedImage canvas=new BufferedImage(800,600,BufferedImage.TYPE_INT_RGB);
        Graphics2D g=canvas.createGraphics();
        try{
            g.setColor(new Color(245,243,238));g.fillRect(0,0,800,600);
            g.setRenderingHint(RenderingHints.KEY_INTERPOLATION,RenderingHints.VALUE_INTERPOLATION_BICUBIC);
            double scale=Math.min(1,Math.min(760.0/source.getWidth(),560.0/source.getHeight()));
            int w=Math.max(1,(int)Math.round(source.getWidth()*scale)),h=Math.max(1,(int)Math.round(source.getHeight()*scale));
            g.drawImage(source,(800-w)/2,(600-h)/2,w,h,null);
        }finally{g.dispose();}
        try{return compressJpeg(canvas,800,100*1024);}finally{canvas.flush();}
    }
    private static ResponseEntity<byte[]> picture(List<byte[]> rows){
        if(rows.isEmpty())throw missing();
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).contentType(MediaType.IMAGE_JPEG)
            .header("X-Content-Type-Options","nosniff").body(rows.getFirst());
    }
    private static ResponseStatusException missing(){return new ResponseStatusException(HttpStatus.NOT_FOUND,"Display thumbnail not found");}
}
