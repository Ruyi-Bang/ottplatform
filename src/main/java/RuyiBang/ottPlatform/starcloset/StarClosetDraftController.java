package RuyiBang.ottPlatform.starcloset;

import io.swagger.v3.oas.annotations.security.SecurityRequirement;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import jakarta.validation.constraints.*;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.http.*;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.multipart.MultipartFile;
import org.springframework.web.server.ResponseStatusException;
import javax.imageio.ImageIO;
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
 * PostgreSQL-backed pilot catalog. Stores reviewed crops, compressed event covers and private reusable source JPEGs, not original uploads.
 * All routes are private to administrators. The PostgreSQL schema is provisioned externally.
 */
@RestController
@RequestMapping("/api/starcloset/manual/drafts")
@PreAuthorize("hasAuthority('ROLE_ADMIN')")
@SecurityRequirement(name = "bearerAuth")
@Tag(name = "StarCloset catalog drafts")
public class StarClosetDraftController {
    private final JdbcTemplate jdbc;
    private final StarClosetImageStorage storage;
    private final TransactionTemplate transaction;
    private static final org.slf4j.Logger log=org.slf4j.LoggerFactory.getLogger(StarClosetDraftController.class);
    private final Semaphore slots = IMAGE_SLOTS;
    private static long elapsedMs(long start){return java.util.concurrent.TimeUnit.NANOSECONDS.toMillis(System.nanoTime()-start);}

    public StarClosetDraftController(JdbcTemplate jdbc, PlatformTransactionManager manager, StarClosetImageStorage storage) {
        this.storage=storage;
        this.jdbc = jdbc;
        this.transaction = new TransactionTemplate(manager);
    }

    public record DraftSummary(UUID id, String celebrity, String event, LocalDate eventDate,
        String sourceUrl, String photoCredit, String mediaRights, long itemCount, UUID celebrityId, EventType eventType) {}
    public enum EventType { UNCLASSIFIED,MOVIE,SONG,PUBLIC_APPEARANCE,PHOTO_SHOOT,AWARDS,PROMOTION,SOCIAL_MEDIA,TV_SHOW,FESTIVAL,OTHER }
    public record DraftItem(UUID id, Category category, String itemName, String brand, String color,
        String notes, CropRegion crop, int imageWidth, int imageHeight, String retailerUrl,
        MatchType matchType, String matchEvidence, String imagePath, String thumbnailPath, String sourceUrl, String photoCredit, String mediaRights, boolean published, String publicDescription, boolean metadataOnly) {}
    public record DraftDetail(DraftSummary event, List<DraftItem> items, String status, boolean coverAvailable, boolean coverApproved) {}
    public record CoverApproval(boolean approved) {}
    public record ProductMatch(@NotBlank @Size(max=2048) String retailerUrl,
        @NotNull MatchType matchType, @NotBlank @Size(max=1000) String evidence) {}
    public record ItemEdit(@NotNull Category category, @NotBlank @Size(max=150) String itemName,
        @Size(max=100) String brand, @Size(max=100) String color, @Size(max=500) String notes) {}

    @GetMapping("/media-capabilities")
    public java.util.Map<String,Boolean> mediaCapabilities() {
        return java.util.Map.of("metadataOnly",true,"inlineRetailerMatch",true,"mixedItemMedia",true,"duplicatePhotoReview",true,"localRetailerSuggestions",true,"combinedItemEdit",true,"relatedLooks",true,"separateOutfits",separateOutfitsAvailable(),"safeItemDelete",true,"separateIntakeCover",true);
    }

    // Keep this capability false until the additive look column and replacement index are installed.
    private boolean separateOutfitsAvailable() {
        return Boolean.TRUE.equals(jdbc.queryForObject("""
            SELECT EXISTS (SELECT 1 FROM information_schema.columns
              WHERE table_schema='public' AND table_name='starcloset_event_draft' AND column_name='look_variant')
              AND to_regclass('public.starcloset_event_primary_identity_unique') IS NOT NULL
              AND to_regclass('public.starcloset_event_identity_unique') IS NULL
            """,Boolean.class));
    }

    @GetMapping("/{eventId}/related-looks")
    public List<DraftSummary> relatedLooks(@PathVariable UUID eventId,
            @RequestParam(defaultValue="0") int page) {
        if(page<0||page>10000)throw new ResponseStatusException(HttpStatus.BAD_REQUEST,"Invalid page");
        return jdbc.query("""
            SELECT e.*, (SELECT count(*) FROM starcloset_item_draft i WHERE i.event_id=e.id) AS item_count
            FROM starcloset_event_draft e JOIN starcloset_event_draft anchor ON anchor.id=?
            WHERE e.event_date=anchor.event_date
              AND lower(btrim(regexp_replace(e.event_name,'[[:space:]]+',' ','g')))
                =lower(btrim(regexp_replace(anchor.event_name,'[[:space:]]+',' ','g')))
            ORDER BY e.celebrity,e.created_at,e.id LIMIT 20 OFFSET ?
            """,(rs,n)->summary(rs),eventId,(long)page*20);
    }

    @PostMapping(consumes=MediaType.MULTIPART_FORM_DATA_VALUE)
    @ResponseStatus(HttpStatus.CREATED)
    public DraftDetail create(@Valid @RequestPart("request") ExtractRequest request,
            @RequestPart("image") MultipartFile photo,@RequestParam(required=false) UUID celebrityId,
             @RequestParam(required=false) UUID eventId,@RequestParam(defaultValue="UNCLASSIFIED") EventType eventType,
             @RequestParam(required=false) String ingestionCandidateKey,@RequestParam(defaultValue="false") boolean metadataOnly,
             @RequestParam(defaultValue="false") boolean newOutfit,@RequestParam(required=false) UUID relatedEventId,
             @RequestPart(value="eventCover",required=false) MultipartFile eventCover) {
        if(eventCover!=null&&(eventId!=null||eventCover.isEmpty()||eventCover.getSize()>PREVIEW_MAX_BYTES))
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST,"Invalid separate event cover preview");
        if(newOutfit&&(eventId!=null||relatedEventId==null))throw new ResponseStatusException(HttpStatus.BAD_REQUEST,"Choose an existing occasion for a separate outfit");
        if(newOutfit&&!separateOutfitsAvailable())throw new ResponseStatusException(HttpStatus.CONFLICT,"Separate outfits are awaiting the catalog database upgrade. No changes were saved.");
        if(ingestionCandidateKey!=null&&!ingestionCandidateKey.matches("[a-f0-9]{64}"))
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST,"Invalid ingestion candidate");
        String sourceUrl=normalizeSourceUrl(request.sourceUrl());
        if (!request.mediaPermissionConfirmed()) throw new ResponseStatusException(HttpStatus.BAD_REQUEST,
            "Confirm permission to use the photo");
        if (!slots.tryAcquire()) throw new ResponseStatusException(HttpStatus.TOO_MANY_REQUESTS, "Image processing busy");
        long started=System.nanoTime();
        try {
            BufferedImage source=decodeImage(photo);
            long decodeMs=elapsedMs(started),processingStart=System.nanoTime();
            List<PreparedItem> extracted;
            byte[] coverPreview;
            byte[] coverThumbnail;
            byte[] reusablePhoto;
            try {
                // Additional items for an existing event do not replace its cover.
                reusablePhoto=compressJpeg(source,2400,900*1024).bytes();
                coverPreview=eventId==null&&eventCover==null?reusablePhoto:null;
                coverThumbnail=eventId==null&&eventCover==null?compressJpeg(source,540,COVER_THUMBNAIL_MAX_BYTES).bytes():null;
                extracted=prepareCroppedItems(request,source,metadataOnly);
            }finally{source.flush();}
            // Decode the original cover only after releasing the item source image.
            if(eventCover!=null){
                BufferedImage original=decodeImage(eventCover);
                try{coverPreview=compressJpeg(original,2400,900*1024).bytes();coverThumbnail=compressJpeg(original,540,COVER_THUMBNAIL_MAX_BYTES).bytes();}
                finally{original.flush();}
            }
            final byte[] eventCoverPreview=coverPreview,eventCoverThumbnail=coverThumbnail;
            long processingMs=elapsedMs(processingStart),writeStart=System.nanoTime();
            UUID targetId = eventId==null?UUID.randomUUID():eventId;
             UUID photoId = UUID.randomUUID();
            transaction.executeWithoutResult(status -> {
                if(ingestionCandidateKey!=null){
                    var candidates=jdbc.query("""
                        SELECT source_url,celebrity_name FROM starcloset_ingestion.candidate
                        WHERE candidate_key=? AND review_status='ACCEPTED' AND catalog_event_id IS NULL FOR UPDATE
                        """,(rs,n)->new String[]{rs.getString(1),rs.getString(2)},ingestionCandidateKey);
                    if(candidates.isEmpty())throw new ResponseStatusException(HttpStatus.CONFLICT,"Ingestion candidate is no longer available. Refresh the inbox.");
                    var candidate=candidates.getFirst();
                    if(!sourceUrl.equals(normalizeSourceUrl(candidate[0]))||!request.celebrity().strip().replaceAll("\\s+"," ").equalsIgnoreCase(candidate[1].strip().replaceAll("\\s+"," ")))
                        throw new ResponseStatusException(HttpStatus.BAD_REQUEST,"Ingestion candidate source or celebrity has changed. Return to the inbox.");
                }
                if(eventId==null){
                    CelebrityIdentity celebrity=resolveCelebrity(celebrityId,request.celebrity());
                    if(relatedEventId!=null){
                        var occasion=jdbc.query("SELECT event_name,event_date,event_type FROM starcloset_event_draft WHERE id=? FOR SHARE",
                            (rs,n)->new Object[]{rs.getString(1),rs.getObject(2,LocalDate.class),rs.getString(3)},relatedEventId);
                        if(occasion.isEmpty())throw notFound();
                        var anchor=occasion.getFirst();
                        if(!request.event().strip().equals(anchor[0])||!request.eventDate().equals(anchor[1])||!eventType.name().equals(anchor[2]))
                            throw new ResponseStatusException(HttpStatus.CONFLICT,"The occasion has changed. Reopen it before adding an outfit.");
                    }
                    int inserted=newOutfit?jdbc.update("""
                        INSERT INTO starcloset_event_draft(id,celebrity_id,celebrity,event_name,event_date,source_url,photo_credit,media_rights,event_type,look_variant)
                        VALUES (?,?,?,?,?,?,?,?,?,?) ON CONFLICT DO NOTHING
                        """,targetId,celebrity.id(),celebrity.name(),request.event().strip(),request.eventDate(),sourceUrl,
                        request.photoCredit(),request.mediaRights(),eventType.name(),targetId):jdbc.update("""
                        INSERT INTO starcloset_event_draft(id,celebrity_id,celebrity,event_name,event_date,source_url,photo_credit,media_rights,event_type)
                        VALUES (?,?,?,?,?,?,?,?,?) ON CONFLICT DO NOTHING
                        """, targetId,celebrity.id(),celebrity.name(),request.event().strip(),request.eventDate(),sourceUrl,
                        request.photoCredit(),request.mediaRights(),eventType.name());
                    if(inserted==0)throw new ResponseStatusException(HttpStatus.CONFLICT,"An event with this name and date already exists for this celebrity. Select the existing event.");
                    storeCover(targetId,eventCoverPreview,eventCoverThumbnail);
                    // A new most-recent event restores automatic date-based cover selection.
                    // Historical uploads never displace a more recent event or manual preference.
                    if(!newOutfit)jdbc.update("""
                        UPDATE starcloset_celebrity m SET preferred_cover_event_id=NULL
                        WHERE m.id=? AND m.preferred_cover_event_id IS NOT NULL
                          AND NOT EXISTS (
                            SELECT 1 FROM starcloset_event_draft e
                            WHERE e.celebrity_id=m.id AND e.event_date>?
                          )
                        """,celebrity.id(),request.eventDate());
                }else{
                    var existing=jdbc.query("SELECT celebrity_id,event_name,event_date FROM starcloset_event_draft WHERE id=? FOR UPDATE",
                        (rs,n)->new Object[]{rs.getObject(1,UUID.class),rs.getString(2),rs.getObject(3,LocalDate.class)},targetId);
                    if(existing.isEmpty())throw notFound();
                    var identity=existing.getFirst();
                    if(celebrityId==null||!celebrityId.equals(identity[0])||!request.event().equals(identity[1])||!request.eventDate().equals(identity[2]))
                        throw new ResponseStatusException(HttpStatus.CONFLICT,"Selected event has changed. Reload and select it again.");
                }
                if(ingestionCandidateKey!=null){
                    int linked=jdbc.update("""
                        UPDATE starcloset_ingestion.candidate i SET catalog_event_id=?,reviewed_at=now()
                        FROM starcloset_event_draft e JOIN starcloset_celebrity c ON c.id=e.celebrity_id
                        WHERE i.candidate_key=? AND i.catalog_event_id IS NULL AND i.review_status='ACCEPTED'
                          AND e.id=? AND c.normalized_name=lower(btrim(regexp_replace(i.celebrity_name,'[[:space:]]+',' ','g')))
                        """,targetId,ingestionCandidateKey,targetId);
                    if(linked!=1)throw new ResponseStatusException(HttpStatus.CONFLICT,"Ingestion candidate could not be linked to this celebrity.");
                }
                storeSourcePhoto(photoId,targetId,sourceUrl,request.photoCredit(),request.mediaRights(),reusablePhoto);
                storeMetadataItems(targetId,photoId,request.items().stream().filter(i->metadataMode(i,metadataOnly)).toList());
                for(PreparedItem prepared:extracted){
                    ItemSelection item=prepared.selection();
                    CropRegion region=item.crop();
                    UUID itemId=UUID.randomUUID();
                    byte[] picture=prepared.image().bytes(),thumb=prepared.thumbnail();
                    String imageKey=storage.store("items",itemId,"image",picture);
                    String thumbKey=storage.store("items",itemId,"thumbnail",thumb);
                    jdbc.update("""
                        INSERT INTO starcloset_item_draft(id,event_id,category,item_name,brand,color,notes,
                          crop_x,crop_y,crop_width,crop_height,image_width,image_height,image_bytes,thumbnail_bytes,
                          image_object_key,thumbnail_object_key,source_photo_id)
                        VALUES (?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?)
                        """,itemId,targetId,item.category().name(),item.itemName(),item.brand(),item.color(),item.notes(),
                        region.x(),region.y(),region.width(),region.height(),prepared.image().width(),prepared.image().height(),picture,thumb,imageKey,thumbKey,photoId);
                    saveInlineMatch(itemId,item);
                }
            });
            long writeMs=elapsedMs(writeStart),readStart=System.nanoTime();
            DraftDetail result=detail(targetId);
            log.info("StarCloset save completed: items={}, newEvent={}, decodeMs={}, processingMs={}, storageAndDbMs={}, detailMs={}, totalMs={}",request.items().size(),eventId==null,decodeMs,processingMs,writeMs,elapsedMs(readStart),elapsedMs(started));
            return result;
        } finally { slots.release(); }
    }


    // Preserve the Java overloads used by existing regression fixtures and callers.
    public DraftDetail create(ExtractRequest request,MultipartFile photo,UUID celebrityId,UUID eventId,
            EventType eventType,String ingestionCandidateKey,boolean metadataOnly,boolean newOutfit,UUID relatedEventId){
        return create(request,photo,celebrityId,eventId,eventType,ingestionCandidateKey,metadataOnly,newOutfit,relatedEventId,null);
    }

    // Retain the pre-existing Java call signature for regression fixtures and callers.
    public DraftDetail create(ExtractRequest request,MultipartFile photo,UUID celebrityId,UUID eventId,
            EventType eventType,String ingestionCandidateKey,boolean metadataOnly) {
        return create(request,photo,celebrityId,eventId,eventType,ingestionCandidateKey,metadataOnly,false,null);
    }

    private static boolean metadataMode(ItemSelection item,boolean legacyDefault) {
        return item.metadataOnly()==null?legacyDefault:item.metadataOnly();
    }
    private static List<PreparedItem> prepareCroppedItems(ExtractRequest request,BufferedImage source,boolean legacyDefault) {
        var cropped=request.items().stream().filter(item->!metadataMode(item,legacyDefault)).toList();
        if(cropped.isEmpty())return List.of();
        return prepareItems(new ExtractRequest(request.celebrity(),request.event(),request.eventDate(),request.sourceUrl(),
            request.photoCredit(),request.mediaRights(),request.mediaPermissionConfirmed(),cropped),source,true);
    }
    private void saveInlineMatch(UUID id,ItemSelection item) {
        var match=item.retailerMatch();
        if(match==null)return;
        String url=validateHttps(match.retailerUrl()).toASCIIString();
        String evidence=match.evidence()==null?"":match.evidence().strip();
        jdbc.update("UPDATE starcloset_item_draft SET retailer_url=?,match_type=?,match_evidence=? WHERE id=?",
            url,match.matchType().name(),evidence,id);
    }

    private void storeMetadataItems(UUID eventId,UUID photoId,List<ItemSelection> items) {
        for(ItemSelection item:items){
            DraftRetailerMatch match=item.retailerMatch();
            String url=null,matchType=null,evidence=null;
            if(match!=null){
                url=validateHttps(match.retailerUrl()).toASCIIString();
                matchType=match.matchType().name();
                evidence=match.evidence()==null?"":match.evidence().strip();
            }
            jdbc.update("""
                INSERT INTO starcloset_item_draft(id,event_id,source_photo_id,category,item_name,brand,color,notes,
                  crop_x,crop_y,crop_width,crop_height,image_width,image_height,metadata_only,
                  retailer_url,match_type,match_evidence)
                VALUES (?,?,?,?,?,?,?,?,0,0,0,0,0,0,true,?,?,?)
                """,UUID.randomUUID(),eventId,photoId,item.category().name(),item.itemName().strip(),item.brand(),item.color(),item.notes(),url,matchType,evidence);
        }
    }

    private void storeSourcePhoto(UUID photoId,UUID eventId,String url,String credit,String rights,byte[] jpeg) {
        String key=storage.store("sources",photoId,"preview",jpeg);
        jdbc.update("""
            INSERT INTO starcloset_source_photo(id,event_id,source_url,photo_credit,media_rights,preview_bytes,preview_object_key)
            VALUES (?,?,?,?,?,?,?)
            """,photoId,eventId,url,credit,rights,jpeg,key);
    }

    public record SavedPhoto(String id,String label,String sourceUrl,String photoCredit,String mediaRights) {}
    public record SavedPhotoPreview(int sourceWidth,int sourceHeight,String mediaType,String imageBase64,
        String revision,SavedPhoto photo) {}
    private record SavedImage(SavedPhoto photo,byte[] bytes) {}
    public record AppendItems(@NotBlank @Size(max=64) String revision,@AssertTrue boolean mediaPermissionConfirmed,
        @NotNull @Size(min=1,max=8) List<@NotNull @Valid ItemSelection> items) {}

    private static final int DUPLICATE_SCAN_LIMIT=24;
    private record DuplicatePreview(UUID eventId,String photoId,byte[] bytes) {}
    public record DuplicatePhotoMatch(UUID eventId,String photoId,String match) {}
    public record DuplicatePhotoReview(String status,int checked,int unavailable,boolean truncated,
        List<DuplicatePhotoMatch> matches) {}

    /** Read-only, bounded preflight. The selected celebrity ID is supplied by the editor,
     * not inferred from the photograph. Only existing local SQL preview copies are read. */
    @PostMapping(value="/celebrities/{celebrityId}/duplicate-photo-review",consumes=MediaType.MULTIPART_FORM_DATA_VALUE)
    public ResponseEntity<DuplicatePhotoReview> duplicatePhotoReview(@PathVariable UUID celebrityId,
            @RequestPart("image") MultipartFile photo,@RequestParam boolean mediaPermissionConfirmed) {
        if(!mediaPermissionConfirmed)
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST,"Confirm permission to use the photograph");
        if(!slots.tryAcquire())throw new ResponseStatusException(HttpStatus.TOO_MANY_REQUESTS,"Image processing busy");
        try{
            var identity=jdbc.query("SELECT id FROM starcloset_celebrity WHERE id=?",(rs,n)->rs.getObject(1,UUID.class),celebrityId);
            if(identity.isEmpty())throw notFound();
            BufferedImage incoming=decodeImage(photo);
            try{
                byte[] input;
                try{input=photo.getBytes();}
                catch(IOException ex){throw new ResponseStatusException(HttpStatus.BAD_REQUEST,"Photo is unavailable");}
                // Do not fetch object-storage-only rows. Count those as unavailable,
                // and do not promise complete duplicate prevention for an incomplete scan.
                var previews=jdbc.query("""
                    SELECT event_id,photo_id,preview_bytes FROM (
                        SELECT e.id AS event_id,s.id::text AS photo_id,
                          CASE WHEN octet_length(s.preview_bytes) BETWEEN 1 AND 1048576 THEN s.preview_bytes END AS preview_bytes,
                          e.event_date,s.created_at AS added_at
                        FROM starcloset_event_draft e JOIN starcloset_source_photo s ON s.event_id=e.id
                        WHERE e.celebrity_id=? AND (s.preview_bytes IS NOT NULL OR s.preview_object_key IS NOT NULL)
                        UNION ALL
                        SELECT e.id,'cover',CASE WHEN octet_length(c.preview_bytes) BETWEEN 1 AND 1048576 THEN c.preview_bytes END,
                          e.event_date,e.created_at
                        FROM starcloset_event_draft e JOIN starcloset_event_cover c ON c.event_id=e.id
                        WHERE e.celebrity_id=? AND (c.preview_bytes IS NOT NULL OR c.preview_object_key IS NOT NULL)
                    ) photos ORDER BY event_date DESC,added_at DESC,event_id,photo_id LIMIT ?
                    """,(rs,n)->new DuplicatePreview(rs.getObject(1,UUID.class),rs.getString(2),rs.getBytes(3)),
                    celebrityId,celebrityId,DUPLICATE_SCAN_LIMIT+1);
                boolean truncated=previews.size()>DUPLICATE_SCAN_LIMIT;
                int checked=0,unavailable=0;
                var matches=new ArrayList<DuplicatePhotoMatch>();
                for(var stored:previews.subList(0,Math.min(previews.size(),DUPLICATE_SCAN_LIMIT))){
                    if(stored.bytes()==null){unavailable++;continue;}
                    BufferedImage previous=null;
                    try{
                        // Inspect dimensions before decoding stored preview bytes.
                        try(var stream=ImageIO.createImageInputStream(new ByteArrayInputStream(stored.bytes()))){
                            if(stream==null){unavailable++;continue;}
                            var readers=ImageIO.getImageReaders(stream);
                            if(!readers.hasNext()){unavailable++;continue;}
                            var reader=readers.next();
                            try{
                                reader.setInput(stream,true,true);
                                if(reader.getWidth(0)<16||reader.getHeight(0)<16||
                                    (long)reader.getWidth(0)*reader.getHeight(0)>16_000_000L){unavailable++;continue;}
                                previous=reader.read(0);
                            }finally{reader.dispose();}
                        }
                        var result=StarClosetPhotoFingerprint.compare(input,incoming,stored.bytes(),previous);
                        if(result==StarClosetPhotoFingerprint.Match.UNAVAILABLE){unavailable++;continue;}
                        checked++;
                        if(result!=StarClosetPhotoFingerprint.Match.DIFFERENT)
                            matches.add(new DuplicatePhotoMatch(stored.eventId(),stored.photoId(),result.name()));
                    }catch(IOException|RuntimeException ex){unavailable++;}
                    finally{if(previous!=null)previous.flush();}
                }
                String status=!matches.isEmpty()?"REVIEW_REQUIRED":truncated||unavailable>0?"INCOMPLETE":"NO_MATCH_IN_SCANNED_PHOTOS";
                return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(
                    new DuplicatePhotoReview(status,checked,unavailable,truncated,List.copyOf(matches)));
            }finally{incoming.flush();}
        }finally{slots.release();}
    }

    @GetMapping("/{eventId}/saved-photos")
    public List<SavedPhoto> savedPhotos(@PathVariable UUID eventId) {
        var rows=jdbc.query("""
            SELECT id,source_url,photo_credit,media_rights FROM starcloset_source_photo
            WHERE event_id=? AND (preview_bytes IS NOT NULL OR preview_object_key IS NOT NULL)
            ORDER BY created_at,id
            """,(rs,n)->new SavedPhoto(rs.getString("id"),"Saved photograph "+(n+1),rs.getString("source_url"),
                rs.getString("photo_credit"),rs.getString("media_rights")),eventId);
        var result=new ArrayList<>(rows);
        result.addAll(jdbc.query("""
            SELECT e.source_url,e.photo_credit,e.media_rights FROM starcloset_event_draft e
            JOIN starcloset_event_cover c ON c.event_id=e.id WHERE e.id=?
              AND (c.preview_bytes IS NOT NULL OR c.preview_object_key IS NOT NULL)
            """,(rs,n)->new SavedPhoto("cover","Saved event cover",rs.getString(1),rs.getString(2),rs.getString(3)),eventId));
        return result;
    }

    private SavedImage loadSavedImage(UUID eventId,String photoId,boolean lock) {
        if("cover".equals(photoId)){
            var rows=jdbc.query("""
                SELECT e.source_url,e.photo_credit,e.media_rights,c.preview_object_key,c.preview_bytes
                FROM starcloset_event_draft e JOIN starcloset_event_cover c ON c.event_id=e.id
                WHERE e.id=?
                """+(lock?" FOR UPDATE OF c":""),(rs,n)->new SavedImage(
                    new SavedPhoto("cover","Saved event cover",rs.getString(1),rs.getString(2),rs.getString(3)),
                    storage.read(rs.getString(4),rs.getBytes(5))),eventId);
            if(rows.isEmpty())throw notFound();
            return rows.getFirst();
        }
        UUID id;
        try{id=UUID.fromString(photoId);}catch(IllegalArgumentException ex){throw notFound();}
        var rows=jdbc.query("""
            SELECT source_url,photo_credit,media_rights,preview_object_key,preview_bytes
            FROM starcloset_source_photo WHERE event_id=? AND id=?
              AND (preview_bytes IS NOT NULL OR preview_object_key IS NOT NULL)
            """+(lock?" FOR UPDATE":""),(rs,n)->new SavedImage(
                new SavedPhoto(photoId,"Saved photograph",rs.getString(1),rs.getString(2),rs.getString(3)),
                storage.read(rs.getString(4),rs.getBytes(5))),eventId,id);
        if(rows.isEmpty())throw notFound();
        return rows.getFirst();
    }

    private static String photoRevision(byte[] bytes) {
        try{return java.util.HexFormat.of().formatHex(java.security.MessageDigest.getInstance("SHA-256").digest(bytes));}
        catch(java.security.NoSuchAlgorithmException ex){throw new IllegalStateException(ex);}
    }

    private static BufferedImage decodeSavedPhoto(byte[] bytes) {
        try {
            BufferedImage image=ImageIO.read(new ByteArrayInputStream(bytes));
            if(image==null)throw new IOException("Invalid stored image");
            return image;
        }catch(IOException ex){throw new ResponseStatusException(HttpStatus.SERVICE_UNAVAILABLE,"Saved photograph is unavailable");}
    }

    @GetMapping("/{eventId}/saved-photos/{photoId}/preview")
    public SavedPhotoPreview savedPhotoPreview(@PathVariable UUID eventId,@PathVariable String photoId) {
        if(!slots.tryAcquire())throw new ResponseStatusException(HttpStatus.TOO_MANY_REQUESTS,"Image processing busy");
        try{
            SavedImage saved=loadSavedImage(eventId,photoId,false);
            BufferedImage image=decodeSavedPhoto(saved.bytes());
            try{return new SavedPhotoPreview(image.getWidth(),image.getHeight(),"image/jpeg",
                Base64.getEncoder().encodeToString(saved.bytes()),photoRevision(saved.bytes()),saved.photo());}
            finally{image.flush();}
        }finally{slots.release();}
    }

    @PostMapping("/{eventId}/saved-photos/{photoId}/items")
    @ResponseStatus(HttpStatus.CREATED)
    public DraftDetail appendSavedItems(@PathVariable UUID eventId,@PathVariable String photoId,
            @Valid @RequestBody AppendItems request,@RequestParam(defaultValue="false") boolean metadataOnly) {
        if(!request.mediaPermissionConfirmed())throw new ResponseStatusException(HttpStatus.BAD_REQUEST,"Confirm permission to use the saved photograph");
        if(!slots.tryAcquire())throw new ResponseStatusException(HttpStatus.TOO_MANY_REQUESTS,"Image processing busy");
        long started=System.nanoTime();
        try {
            transaction.executeWithoutResult(status->{
                var events=jdbc.query("SELECT e.*,0 AS item_count FROM starcloset_event_draft e WHERE id=? FOR UPDATE",
                    (rs,n)->summary(rs),eventId);
                if(events.isEmpty())throw notFound();
                DraftSummary event=events.getFirst();
                SavedImage saved=loadSavedImage(eventId,photoId,true);
                if(!photoRevision(saved.bytes()).equals(request.revision()))
                    throw new ResponseStatusException(HttpStatus.CONFLICT,"The saved photo changed. Reopen it before selecting items.");
                SavedPhoto photo=saved.photo();
                normalizeSourceUrl(photo.sourceUrl());
                if(photo.photoCredit()==null||photo.photoCredit().isBlank()||photo.mediaRights()==null||photo.mediaRights().isBlank())
                    throw new ResponseStatusException(HttpStatus.BAD_REQUEST,"Complete the source attribution and rights details before using the saved photo.");
                BufferedImage image=decodeSavedPhoto(saved.bytes());
                List<PreparedItem> extracted;
                long processingStart=System.nanoTime();
                try {
                    extracted=prepareCroppedItems(new ExtractRequest(event.celebrity(),event.event(),event.eventDate(),
                        photo.sourceUrl(),photo.photoCredit(),photo.mediaRights(),true,request.items()),image,metadataOnly);
                }finally{image.flush();}
                log.info("StarCloset saved photo preparation: items={}, processingMs={}",extracted.size(),elapsedMs(processingStart));
                UUID sourceId;
                if("cover".equals(photoId)){
                    // Freeze the cover and its current attribution independently of future cover changes.
                    sourceId=UUID.randomUUID();
                    storeSourcePhoto(sourceId,eventId,photo.sourceUrl(),photo.photoCredit(),photo.mediaRights(),saved.bytes());
                }else sourceId=UUID.fromString(photoId);
                storeMetadataItems(eventId,sourceId,request.items().stream().filter(i->metadataMode(i,metadataOnly)).toList());
                for(PreparedItem prepared:extracted){
                    ItemSelection item=prepared.selection();
                    CropRegion region=item.crop();UUID itemId=UUID.randomUUID();
                    byte[] picture=prepared.image().bytes(),thumb=prepared.thumbnail();
                    String imageKey=storage.store("items",itemId,"image",picture);
                    String thumbKey=storage.store("items",itemId,"thumbnail",thumb);
                    jdbc.update("""
                        INSERT INTO starcloset_item_draft(id,event_id,category,item_name,brand,color,notes,
                          crop_x,crop_y,crop_width,crop_height,image_width,image_height,image_bytes,thumbnail_bytes,
                          image_object_key,thumbnail_object_key,source_photo_id)
                        VALUES (?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?)
                        """,itemId,eventId,item.category().name(),item.itemName(),item.brand(),item.color(),item.notes(),
                        region.x(),region.y(),region.width(),region.height(),prepared.image().width(),prepared.image().height(),picture,thumb,imageKey,thumbKey,sourceId);
                    saveInlineMatch(itemId,item);
                }
            });
            DraftDetail result=detail(eventId);
            log.info("StarCloset saved photo append completed: items={}, totalMs={}",request.items().size(),elapsedMs(started));
            return result;
        }finally{slots.release();}
    }

    public record CelebrityGroup(String key,String celebrity,long eventCount,long itemCount,UUID celebrityId) {}
    private record CelebrityIdentity(UUID id,String name) {}
    private CelebrityIdentity resolveCelebrity(UUID id,String name) {
        if(id!=null) {
            var rows=jdbc.query("SELECT id,display_name FROM starcloset_celebrity WHERE id=?",
                (rs,n)->new CelebrityIdentity(rs.getObject(1,UUID.class),rs.getString(2)),id);
            if(rows.isEmpty())throw new ResponseStatusException(HttpStatus.BAD_REQUEST,"Selected celebrity no longer exists");
            return rows.getFirst();
        }
        return jdbc.queryForObject("""
            INSERT INTO starcloset_celebrity(display_name)
            VALUES (btrim(regexp_replace(?, '[[:space:]]+', ' ', 'g')))
            ON CONFLICT(normalized_name) DO UPDATE SET display_name=starcloset_celebrity.display_name
            RETURNING id,display_name
            """,(rs,n)->new CelebrityIdentity(rs.getObject(1,UUID.class),rs.getString(2)),name);
    }

    @GetMapping("/celebrities")
    public List<CelebrityGroup> celebrities(@RequestParam(defaultValue="0") int page,
            @RequestParam(defaultValue="20") int size,
            @RequestParam(defaultValue="") @Size(max=150) String q,
            @RequestParam(required=false) @org.springframework.format.annotation.DateTimeFormat(iso=org.springframework.format.annotation.DateTimeFormat.ISO.DATE) LocalDate fromDate,
            @RequestParam(required=false) @org.springframework.format.annotation.DateTimeFormat(iso=org.springframework.format.annotation.DateTimeFormat.ISO.DATE) LocalDate toDate) {
        validateEventDateRange(fromDate,toDate);
        if (page<0 || page>10000 || size<1 || size>50 || q.length()>150)
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST,"Invalid pagination or filter");
        return jdbc.query("""
            SELECT c.id,c.normalized_name AS celebrity_key,c.display_name AS celebrity,
              count(DISTINCT e.id) AS event_count,count(i.id) AS item_count
            FROM starcloset_celebrity c LEFT JOIN starcloset_event_draft e ON e.celebrity_id=c.id
              AND (CAST(? AS date) IS NULL OR e.event_date>=CAST(? AS date))
              AND (CAST(? AS date) IS NULL OR e.event_date<=CAST(? AS date))
              LEFT JOIN starcloset_item_draft i ON i.event_id=e.id
            WHERE strpos(c.normalized_name,lower(btrim(regexp_replace(?, '[[:space:]]+', ' ', 'g'))))>0
              AND ((CAST(? AS date) IS NULL AND CAST(? AS date) IS NULL) OR e.id IS NOT NULL)
            GROUP BY c.id,c.normalized_name,c.display_name ORDER BY celebrity_key,c.id
            LIMIT ? OFFSET ?
            """,(rs,n)->new CelebrityGroup(rs.getString("celebrity_key"),rs.getString("celebrity"),
                rs.getLong("event_count"),rs.getLong("item_count"),rs.getObject("id",UUID.class)),fromDate,fromDate,toDate,toDate,q,fromDate,toDate,size,(long)page*size);
    }

    public record CelebrityCoverOption(UUID eventId,String event,LocalDate eventDate,boolean eligible) {}
    public record CelebrityCoverSettings(UUID preferredEventId,UUID effectiveEventId,List<CelebrityCoverOption> covers) {}
    public record CelebrityCoverChoice(UUID eventId) {}

    @GetMapping(value="/celebrities/{celebrityId}/covers/{eventId}/thumbnail",produces=MediaType.IMAGE_JPEG_VALUE)
    public ResponseEntity<byte[]> celebrityCoverThumbnail(@PathVariable UUID celebrityId,@PathVariable UUID eventId) {
        var rows=jdbc.query("""
            SELECT c.thumbnail_object_key,c.thumbnail_bytes FROM starcloset_event_cover c
            JOIN starcloset_event_draft e ON e.id=c.event_id
            WHERE e.celebrity_id=? AND e.id=?
            """,(rs,n)->storage.readThumbnail(rs.getString(1),rs.getBytes(2)),celebrityId,eventId);
        if(rows.isEmpty())throw notFound();
        return ResponseEntity.ok().contentType(MediaType.IMAGE_JPEG)
            .header("X-Content-Type-Options","nosniff").cacheControl(CacheControl.noStore()).body(rows.getFirst());
    }

    @GetMapping("/celebrities/{celebrityId}/covers")
    public CelebrityCoverSettings celebrityCovers(@PathVariable UUID celebrityId) {
        var preferences=jdbc.query("SELECT preferred_cover_event_id FROM starcloset_celebrity WHERE id=?",
            (rs,n)->rs.getObject(1,UUID.class),celebrityId);
        if(preferences.isEmpty())throw notFound();
        UUID preferred=preferences.getFirst();
        var covers=jdbc.query("""
            SELECT e.id,e.event_name,e.event_date,
              c.public_approved AND EXISTS(SELECT 1 FROM starcloset_published_item p WHERE p.event_id=e.id) AS eligible
            FROM starcloset_event_draft e JOIN starcloset_event_cover c ON c.event_id=e.id
            WHERE e.celebrity_id=?
            ORDER BY e.event_date DESC,e.created_at DESC,e.id
            """,(rs,n)->new CelebrityCoverOption(rs.getObject(1,UUID.class),rs.getString(2),rs.getObject(3,LocalDate.class),rs.getBoolean(4)),celebrityId);
        var effective=jdbc.query("""
            SELECT p.event_id FROM starcloset_published_item p
            JOIN starcloset_event_draft e ON e.id=p.event_id
            JOIN starcloset_celebrity m ON m.id=e.celebrity_id
            JOIN starcloset_event_cover c ON c.event_id=e.id AND c.public_approved IS TRUE
            WHERE m.id=?
            ORDER BY (p.event_id=m.preferred_cover_event_id) DESC NULLS LAST,e.event_date DESC,e.created_at DESC,p.published_at DESC,p.id DESC LIMIT 1
            """,(rs,n)->rs.getObject(1,UUID.class),celebrityId);
        return new CelebrityCoverSettings(preferred,effective.isEmpty()?null:effective.getFirst(),covers);
    }

    @PutMapping("/celebrities/{celebrityId}/cover")
    public CelebrityCoverSettings setCelebrityCover(@PathVariable UUID celebrityId,@RequestBody CelebrityCoverChoice choice) {
        return transaction.execute(status->{
            UUID eventId=choice.eventId();
            if(eventId==null){
                changed(jdbc.update("UPDATE starcloset_celebrity SET preferred_cover_event_id=NULL WHERE id=?",celebrityId));
            }else{
                int saved=jdbc.update("""
                    UPDATE starcloset_celebrity m SET preferred_cover_event_id=?
                    WHERE m.id=? AND EXISTS(
                      SELECT 1 FROM starcloset_event_draft e JOIN starcloset_event_cover c ON c.event_id=e.id
                      WHERE e.id=? AND e.celebrity_id=m.id AND c.public_approved IS TRUE
                      AND EXISTS(SELECT 1 FROM starcloset_published_item p WHERE p.event_id=e.id))
                    """,eventId,celebrityId,eventId);
                if(saved==0)throw new ResponseStatusException(HttpStatus.CONFLICT,"Choose an approved cover belonging to this celebrity with at least one published item");
            }
            return celebrityCovers(celebrityId);
        });
    }

    public record CelebrityEdit(@NotBlank @Size(max=150) String displayName) {}
    public record SocialProfileRequest(@NotBlank @Size(max=30) String platform,@NotBlank @Size(max=2048) String profile) {}
    public record CelebritySocialProfile(UUID id,String platform,String handle,String url,boolean verified) {}

    @GetMapping("/celebrities/{celebrityId}/social-profiles")
    public List<CelebritySocialProfile> celebritySocialProfiles(@PathVariable UUID celebrityId){
        celebrity(celebrityId);
        return jdbc.query("""
            SELECT id,platform,handle,verified FROM public.starcloset_celebrity_social_handle
            WHERE celebrity_id=? ORDER BY platform,normalized_handle
            """,(rs,n)->new CelebritySocialProfile(rs.getObject(1,UUID.class),rs.getString(2),rs.getString(3),null,rs.getBoolean(4)),celebrityId)
            .stream().filter(p->StarClosetSocialProfiles.valid(p.platform(),p.handle()))
            .map(p->new CelebritySocialProfile(p.id(),p.platform(),p.handle(),StarClosetSocialProfiles.url(p.platform(),p.handle()),p.verified())).toList();
    }

    @PostMapping("/celebrities/{celebrityId}/social-profiles")
    public List<CelebritySocialProfile> addCelebritySocialProfile(@PathVariable UUID celebrityId,@Valid @RequestBody SocialProfileRequest request){
        var profile=StarClosetSocialProfiles.parse(request.platform(),request.profile());
        return transaction.execute(status->{
            // Serialize additions for the celebrity; never overwrite another person's account or ingestion settings.
            if(jdbc.query("SELECT id FROM starcloset_celebrity WHERE id=? FOR UPDATE",(rs,n)->rs.getObject(1,UUID.class),celebrityId).isEmpty())throw notFound();
            jdbc.update("""
                INSERT INTO public.starcloset_celebrity_social_handle(celebrity_id,platform,handle,verified,ingestion_enabled)
                VALUES (?,?,?,false,false) ON CONFLICT (platform,normalized_handle) DO NOTHING
                """,celebrityId,profile.platform(),profile.handle());
            var owners=jdbc.query("""
                SELECT celebrity_id FROM public.starcloset_celebrity_social_handle
                WHERE platform=? AND normalized_handle=lower(?)
                """,(rs,n)->rs.getObject(1,UUID.class),profile.platform(),profile.handle());
            if(owners.size()!=1||!celebrityId.equals(owners.getFirst()))throw new ResponseStatusException(HttpStatus.CONFLICT,"This social profile is already assigned to another celebrity.");
            return celebritySocialProfiles(celebrityId);
        });
    }

    @PutMapping("/celebrities/{celebrityId}/social-profiles/{profileId}")
    public List<CelebritySocialProfile> updateCelebritySocialProfile(@PathVariable UUID celebrityId,@PathVariable UUID profileId,@Valid @RequestBody SocialProfileRequest request){
        var profile=StarClosetSocialProfiles.parse(request.platform(),request.profile());
        try{
            return transaction.execute(status->{
                if(jdbc.query("SELECT id FROM starcloset_celebrity WHERE id=? FOR UPDATE",(rs,n)->rs.getObject(1,UUID.class),celebrityId).isEmpty())throw notFound();
                // Preserve verification and ingestion only if the account identity has not changed.
                changed(jdbc.update("""
                    UPDATE public.starcloset_celebrity_social_handle
                    SET verified=CASE WHEN platform=? AND normalized_handle=lower(?) THEN verified ELSE false END,
                        ingestion_enabled=CASE WHEN platform=? AND normalized_handle=lower(?) THEN ingestion_enabled ELSE false END,
                        platform=?,handle=?,updated_at=now()
                    WHERE id=? AND celebrity_id=?
                    """,profile.platform(),profile.handle(),profile.platform(),profile.handle(),profile.platform(),profile.handle(),profileId,celebrityId));
                return celebritySocialProfiles(celebrityId);
            });
        }catch(DuplicateKeyException ex){
            throw new ResponseStatusException(HttpStatus.CONFLICT,"That social account is already saved. Choose a different profile; no accounts were merged.");
        }
    }

    @GetMapping("/celebrities/{celebrityId}")
    public CelebrityGroup celebrity(@PathVariable UUID celebrityId) {
        var rows=jdbc.query("""
            SELECT c.id,c.normalized_name AS celebrity_key,c.display_name AS celebrity,
              count(DISTINCT e.id) AS event_count,count(i.id) AS item_count
            FROM starcloset_celebrity c LEFT JOIN starcloset_event_draft e ON e.celebrity_id=c.id
              LEFT JOIN starcloset_item_draft i ON i.event_id=e.id
            WHERE c.id=? GROUP BY c.id,c.normalized_name,c.display_name
            """,(rs,n)->new CelebrityGroup(rs.getString("celebrity_key"),rs.getString("celebrity"),
                rs.getLong("event_count"),rs.getLong("item_count"),rs.getObject("id",UUID.class)),celebrityId);
        if(rows.isEmpty())throw notFound();
        return rows.getFirst();
    }

    @PatchMapping("/celebrities/{celebrityId}")
    public CelebrityGroup editCelebrity(@PathVariable UUID celebrityId,@Valid @RequestBody CelebrityEdit request) {
        try {
            return transaction.execute(status -> {
                // Preserve the master UUID and every linked event and item.
                changed(jdbc.update("""
                    UPDATE starcloset_celebrity
                    SET display_name=btrim(regexp_replace(?, '[[:space:]]+', ' ', 'g'))
                    WHERE id=?
                    """,request.displayName(),celebrityId));
                jdbc.update("""
                    UPDATE starcloset_event_draft e SET celebrity=c.display_name
                    FROM starcloset_celebrity c WHERE e.celebrity_id=c.id AND c.id=?
                      AND e.celebrity IS DISTINCT FROM c.display_name
                    """,celebrityId);
                jdbc.update("""
                    UPDATE starcloset_published_item p SET celebrity=c.display_name
                    FROM starcloset_event_draft e JOIN starcloset_celebrity c ON c.id=e.celebrity_id
                    WHERE p.event_id=e.id AND c.id=? AND p.celebrity IS DISTINCT FROM c.display_name
                    """,celebrityId);
                return celebrity(celebrityId);
            });
        } catch(DuplicateKeyException ex) {
            throw new ResponseStatusException(HttpStatus.CONFLICT,"A celebrity with this name already exists. Choose a different name; records are not merged.");
        }
    }

    @GetMapping
    public List<DraftSummary> list(@RequestParam(defaultValue="0") int page,
            @RequestParam(defaultValue="20") int size,
            @RequestParam(defaultValue="") @Size(max=150) String celebrity,@RequestParam(required=false) UUID celebrityId,
            @RequestParam(required=false) @org.springframework.format.annotation.DateTimeFormat(iso=org.springframework.format.annotation.DateTimeFormat.ISO.DATE) LocalDate fromDate,
            @RequestParam(required=false) @org.springframework.format.annotation.DateTimeFormat(iso=org.springframework.format.annotation.DateTimeFormat.ISO.DATE) LocalDate toDate) {
        validateEventDateRange(fromDate,toDate);
        if (page<0 || page>10000 || size<1 || size>50 || celebrity.length()>150)
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST,"Invalid pagination or filter");
        return jdbc.query("""
            SELECT e.*, (SELECT count(*) FROM starcloset_item_draft i WHERE i.event_id=e.id) AS item_count
            FROM starcloset_event_draft e
            WHERE (CAST(? AS uuid) IS NULL OR e.celebrity_id=CAST(? AS uuid))
              AND (CAST(? AS uuid) IS NOT NULL OR ?='' OR lower(btrim(e.celebrity))=lower(btrim(?)))
              AND (CAST(? AS date) IS NULL OR e.event_date>=CAST(? AS date))
              AND (CAST(? AS date) IS NULL OR e.event_date<=CAST(? AS date))
            ORDER BY event_date DESC,created_at DESC,id DESC LIMIT ? OFFSET ?
            """, (rs,n)->summary(rs),celebrityId,celebrityId,celebrityId,celebrity,celebrity,fromDate,fromDate,toDate,toDate,size,(long)page*size);
    }

    // Retain the original Java signatures for callers and tests.
    public List<DraftSummary> list(int page,int size,String celebrity,UUID celebrityId) {
        return list(page,size,celebrity,celebrityId,null,null);
    }
    public List<CelebrityGroup> celebrities(int page,int size,String q) {
        return celebrities(page,size,q,null,null);
    }
    private static void validateEventDateRange(LocalDate fromDate,LocalDate toDate) {
        if(fromDate!=null&&toDate!=null&&fromDate.isAfter(toDate))
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST,"Start date must not be after end date");
    }

    @GetMapping("/{eventId}")
    public DraftDetail detail(@PathVariable UUID eventId) {
        var events=jdbc.query("""
            SELECT e.*, (SELECT count(*) FROM starcloset_item_draft i WHERE i.event_id=e.id) AS item_count
            FROM starcloset_event_draft e WHERE id=?
            """,(rs,n)->summary(rs),eventId);
        if(events.isEmpty()) throw notFound();
        var items=jdbc.query("""
            SELECT i.id,i.category,i.item_name,i.brand,i.color,i.notes,i.crop_x,i.crop_y,i.crop_width,i.crop_height,
              i.image_width,i.image_height,i.retailer_url,i.match_type,i.match_evidence,i.public_description,i.metadata_only,
              coalesce(s.source_url,e.source_url) AS item_source_url,
              coalesce(s.photo_credit,e.photo_credit) AS item_photo_credit,
              coalesce(s.media_rights,e.media_rights) AS item_media_rights,
              EXISTS (SELECT 1 FROM starcloset_published_item p WHERE p.id=i.id) AS published
            FROM starcloset_item_draft i JOIN starcloset_event_draft e ON e.id=i.event_id
              LEFT JOIN starcloset_source_photo s ON s.id=i.source_photo_id
            WHERE i.event_id=? ORDER BY i.created_at,i.id
            """,(rs,n)->{
                UUID id=rs.getObject("id",UUID.class);
                String match=rs.getString("match_type");
                String base="/api/starcloset/manual/drafts/items/"+id;
                return new DraftItem(id,Category.valueOf(rs.getString("category")),rs.getString("item_name"),
                    rs.getString("brand"),rs.getString("color"),rs.getString("notes"),
                    new CropRegion(rs.getInt("crop_x"),rs.getInt("crop_y"),rs.getInt("crop_width"),rs.getInt("crop_height")),
                    rs.getInt("image_width"),rs.getInt("image_height"),rs.getString("retailer_url"),
                    match==null?null:MatchType.valueOf(match),rs.getString("match_evidence"),base+"/image",base+"/thumbnail",rs.getString("item_source_url"),rs.getString("item_photo_credit"),rs.getString("item_media_rights"),rs.getBoolean("published"),rs.getString("public_description"),rs.getBoolean("metadata_only"));
            },eventId);
        var covers=jdbc.query("SELECT public_approved FROM starcloset_event_cover WHERE event_id=?",
            (rs,n)->rs.getBoolean(1),eventId);
        return new DraftDetail(events.getFirst(),items,"DRAFT",!covers.isEmpty(),!covers.isEmpty()&&covers.getFirst());
    }

    public record EventEdit(
        @NotBlank @Size(max=150) String celebrity,
        @NotBlank @Size(max=200) String event,
        @NotNull @PastOrPresent LocalDate eventDate,
        @NotBlank @Size(max=2048) String sourceUrl,
        @NotBlank @Size(max=300) String photoCredit,
        @NotBlank @Size(max=1000) String mediaRights,
        @AssertTrue boolean mediaPermissionConfirmed,UUID celebrityId,EventType eventType) {}

    @PatchMapping("/{eventId}")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void editEvent(@PathVariable UUID eventId,@Valid @RequestBody EventEdit request) {
        String url=normalizeSourceUrl(request.sourceUrl());
        transaction.executeWithoutResult(status -> {
            CelebrityIdentity celebrity=resolveCelebrity(request.celebrityId(),request.celebrity());
            changed(jdbc.update("""
                UPDATE starcloset_event_draft SET celebrity_id=?,celebrity=?,event_name=?,event_date=?,
                  source_url=?,photo_credit=?,media_rights=?,event_type=coalesce(?,event_type) WHERE id=?
                """,celebrity.id(),celebrity.name(),request.event().strip(),request.eventDate(),
                url,request.photoCredit().strip(),request.mediaRights().strip(),request.eventType()==null?null:request.eventType().name(),eventId));
            // A changed event attribution or rights record requires renewed cover approval.
            jdbc.update("UPDATE starcloset_event_cover SET public_approved=false,updated_at=now() WHERE event_id=?",eventId);
            // Refresh existing published rows only; never publish an unpublished draft.
            jdbc.update("""
                UPDATE starcloset_published_item p SET celebrity=e.celebrity,event_name=e.event_name,
                  event_date=e.event_date,source_url=coalesce(s.source_url,e.source_url),photo_credit=coalesce(s.photo_credit,e.photo_credit)
                FROM starcloset_event_draft e JOIN starcloset_item_draft i ON i.event_id=e.id
                LEFT JOIN starcloset_source_photo s ON s.id=i.source_photo_id
                WHERE p.id=i.id AND p.event_id=e.id AND e.id=?
                """,eventId);
        });
    }

    // Source page fragments are browser navigation hints, not server destinations.
    private static String normalizeSourceUrl(String input) {
        String value=input==null?"":input.strip();
        int fragment=value.indexOf('#');
        if(fragment>=0)value=value.substring(0,fragment);
        return validateHttps(value).toASCIIString();
    }

    @ExceptionHandler(ResponseStatusException.class)
    public ResponseEntity<java.util.Map<String,String>> draftStatus(ResponseStatusException ex) {
        String reason=ex.getReason()==null?"Request failed":ex.getReason();
        return ResponseEntity.status(ex.getStatusCode()).body(java.util.Map.of("message",reason));
    }

    private void storeCover(UUID eventId,byte[] preview,byte[] thumb) {
        String previewKey=storage.store("events",eventId,"cover",preview);
        String thumbnailKey=storage.store("events",eventId,"thumbnail",thumb);
        jdbc.update("""
            INSERT INTO starcloset_event_cover(event_id,preview_bytes,thumbnail_bytes,public_approved,
              preview_object_key,thumbnail_object_key)
            VALUES (?,?,?,false,?,?)
            ON CONFLICT(event_id) DO UPDATE SET preview_bytes=EXCLUDED.preview_bytes,
                thumbnail_bytes=EXCLUDED.thumbnail_bytes,public_approved=false,updated_at=now(),
                preview_object_key=EXCLUDED.preview_object_key,thumbnail_object_key=EXCLUDED.thumbnail_object_key
            """,eventId,preview,thumb,previewKey,thumbnailKey);
    }

    @PutMapping(value="/{eventId}/cover",consumes=MediaType.MULTIPART_FORM_DATA_VALUE)
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void uploadCover(@PathVariable UUID eventId,@RequestPart("image") MultipartFile photo,
            @RequestParam boolean mediaPermissionConfirmed) {
        if(!mediaPermissionConfirmed)throw new ResponseStatusException(HttpStatus.BAD_REQUEST,"Confirm photo permission");
        if(!slots.tryAcquire())throw new ResponseStatusException(HttpStatus.TOO_MANY_REQUESTS,"Image processing busy");
        try {
            BufferedImage source=decodeImage(photo);
            try {
                byte[] preview=compressJpeg(source,1800,PREVIEW_MAX_BYTES).bytes();
                byte[] thumb=compressJpeg(source,540,COVER_THUMBNAIL_MAX_BYTES).bytes();
                transaction.executeWithoutResult(status->{
                    var ids=jdbc.query("SELECT id FROM starcloset_event_draft WHERE id=? FOR UPDATE",(rs,n)->rs.getObject(1,UUID.class),eventId);
                    if(ids.isEmpty())throw notFound();
                    storeCover(eventId,preview,thumb);
                });
            } finally {source.flush();}
        } finally {slots.release();}
    }

    @PutMapping("/{eventId}/cover/approval")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void approveCover(@PathVariable UUID eventId,@RequestBody CoverApproval approval) {
        changed(jdbc.update("UPDATE starcloset_event_cover SET public_approved=?,updated_at=now() WHERE event_id=?",approval.approved(),eventId));
    }

    @GetMapping(value="/{eventId}/cover",produces=MediaType.IMAGE_JPEG_VALUE)
    public ResponseEntity<byte[]> cover(@PathVariable UUID eventId) {
        var rows=jdbc.query("SELECT preview_bytes,preview_object_key FROM starcloset_event_cover WHERE event_id=?",(rs,n)->storage.read(rs.getString(2),rs.getBytes(1)),eventId);
        if(rows.isEmpty())throw notFound();
        return ResponseEntity.ok().contentType(MediaType.IMAGE_JPEG)
            .header("X-Content-Type-Options","nosniff").cacheControl(CacheControl.noStore()).body(rows.getFirst());
    }

    @PatchMapping("/items/{itemId}")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void edit(@PathVariable UUID itemId,@Valid @RequestBody ItemEdit request) {
        transaction.executeWithoutResult(status -> {
            // Notes-only edits preserve the match; identity changes require a new match review.
            var rows=jdbc.query("SELECT category,item_name,brand,color FROM starcloset_item_draft WHERE id=? FOR UPDATE",
                (rs,n)->new String[]{rs.getString(1),rs.getString(2),rs.getString(3),rs.getString(4)},itemId);
            if(rows.isEmpty())throw notFound();
            String[] old=rows.getFirst();
            boolean changedIdentity=!old[0].equals(request.category().name())
                || !normalizedField(old[1]).equals(normalizedField(request.itemName()))
                || !normalizedField(old[2]).equals(normalizedField(request.brand()))
                || !normalizedField(old[3]).equals(normalizedField(request.color()));
            changed(jdbc.update("""
                UPDATE starcloset_item_draft SET category=?,item_name=?,brand=?,color=?,notes=?,
                  retailer_url=CASE WHEN ? THEN NULL ELSE retailer_url END,
                  match_type=CASE WHEN ? THEN NULL ELSE match_type END,
                  match_evidence=CASE WHEN ? THEN NULL ELSE match_evidence END WHERE id=?
                """,request.category().name(),request.itemName().strip(),request.brand(),request.color(),request.notes(),
                changedIdentity,changedIdentity,changedIdentity,itemId));
            // Keep public metadata synchronized without changing visibility or description.
            jdbc.update("""
                UPDATE starcloset_published_item p SET category=i.category,item_name=i.item_name,
                  brand=i.brand,color=i.color
                FROM starcloset_item_draft i WHERE p.id=i.id AND i.id=?
                """,itemId);
        });
    }

    /** One atomic edit for item identity, editorial copy and reviewed retailer link.
     *  Existing publication visibility is preserved; legacy clients remain supported. */
    public record CombinedItemEdit(@NotNull Category category,@NotBlank @Size(max=150) String itemName,
        @Size(max=100) String brand,@Size(max=100) String color,@Size(max=500) String notes,
        @Size(max=2048) String retailerUrl,MatchType matchType,boolean matchConfirmed) {}

    @PatchMapping("/items/{itemId}/details")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void editCombined(@PathVariable UUID itemId,@Valid @RequestBody CombinedItemEdit request) {
        final String link=normalizedField(request.retailerUrl()).isEmpty()?null:validateHttps(request.retailerUrl().strip()).toASCIIString();
        if(link!=null&&request.matchType()==null)
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST,"Choose a retailer match type");
        final String type=link==null?null:request.matchType().name();
        final String notes=normalizedField(request.notes());
        final String description=notes.isEmpty()?request.itemName().strip():notes;
        transaction.executeWithoutResult(status->{
            var rows=jdbc.query("""
                SELECT category,item_name,brand,color,retailer_url,match_type,match_evidence
                FROM starcloset_item_draft WHERE id=? FOR UPDATE
                """,(rs,n)->new String[]{rs.getString(1),rs.getString(2),rs.getString(3),rs.getString(4),rs.getString(5),rs.getString(6),rs.getString(7)},itemId);
            if(rows.isEmpty())throw notFound();
            String[] old=rows.getFirst();
            boolean changedIdentity=!old[0].equals(request.category().name())
                || !normalizedField(old[1]).equals(normalizedField(request.itemName()))
                || !normalizedField(old[2]).equals(normalizedField(request.brand()))
                || !normalizedField(old[3]).equals(normalizedField(request.color()));
            boolean matchChanged=changedIdentity||!java.util.Objects.equals(old[4],link)||!java.util.Objects.equals(old[5],type);
            if(link!=null&&matchChanged&&!request.matchConfirmed())
                throw new ResponseStatusException(HttpStatus.BAD_REQUEST,"Confirm the retailer match for these item details");
            String evidence=link==null?null:matchChanged?"Editor confirmed "+type.toLowerCase(java.util.Locale.ROOT)+" retailer match in the combined item form.":old[6];
            changed(jdbc.update("""
                UPDATE starcloset_item_draft SET category=?,item_name=?,brand=?,color=?,notes=?,
                  retailer_url=?,match_type=?,match_evidence=?,public_description=? WHERE id=?
                """,request.category().name(),request.itemName().strip(),request.brand(),request.color(),notes,
                link,type,evidence,description,itemId));
            jdbc.update("""
                UPDATE starcloset_published_item p SET category=i.category,item_name=i.item_name,
                  brand=i.brand,color=i.color,description=i.public_description
                FROM starcloset_item_draft i WHERE p.id=i.id AND i.id=?
                """,itemId);
        });
    }

    public record ItemPhotoReplacement(
        @NotBlank @Size(max=2048) String sourceUrl,
        @NotBlank @Size(max=300) String photoCredit,
        @NotBlank @Size(max=1000) String mediaRights,
        boolean mediaPermissionConfirmed,
        @NotNull @Valid CropRegion crop,
        boolean publicationRightsConfirmed,
        boolean editorialReviewConfirmed) {}

    public record OriginalPhotoLink(UUID eventId,UUID photoId) {}
    public record ItemRecrop(@NotNull UUID photoId,@NotBlank @Pattern(regexp="[a-f0-9]{64}") String revision,
        @NotNull @Valid CropRegion crop,@AssertTrue boolean mediaPermissionConfirmed,
        boolean publicationRightsConfirmed,boolean editorialReviewConfirmed) {}

    private OriginalPhotoLink originalPhotoLink(UUID itemId,boolean lock){
        var rows=jdbc.query("SELECT event_id,source_photo_id FROM starcloset_item_draft WHERE id=?"+(lock?" FOR UPDATE":""),
            (rs,n)->new OriginalPhotoLink(rs.getObject(1,UUID.class),rs.getObject(2,UUID.class)),itemId);
        if(rows.isEmpty())throw notFound();
        var link=rows.getFirst();
        if(link.photoId()==null)throw new ResponseStatusException(HttpStatus.NOT_FOUND,
            "This older item has no linked source photograph. Open its original source link or upload an authorized copy.");
        return link;
    }

    /** Return the exact private reusable source, never guess from the event cover. */
    @GetMapping("/items/{itemId}/source-photo/preview")
    public ResponseEntity<SavedPhotoPreview> originalPhotoPreview(@PathVariable UUID itemId){
        var link=originalPhotoLink(itemId,false);
        return ResponseEntity.ok().cacheControl(CacheControl.noStore())
            .body(savedPhotoPreview(link.eventId(),link.photoId().toString()));
    }

    /** Recrop the linked source without uploading or creating another source photograph. */
    @PutMapping("/items/{itemId}/recrop")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void recropItem(@PathVariable UUID itemId,@Valid @RequestBody ItemRecrop request){
        if(!request.mediaPermissionConfirmed())throw new ResponseStatusException(HttpStatus.BAD_REQUEST,"Confirm permission to recrop the saved photograph.");
        if(!slots.tryAcquire())throw new ResponseStatusException(HttpStatus.TOO_MANY_REQUESTS,"Image processing busy");
        try{
            transaction.executeWithoutResult(status->{
                var link=originalPhotoLink(itemId,true);
                if(!link.photoId().equals(request.photoId()))
                    throw new ResponseStatusException(HttpStatus.CONFLICT,"The item's source changed. Reload the original photograph.");
                var saved=loadSavedImage(link.eventId(),link.photoId().toString(),true);
                if(!photoRevision(saved.bytes()).equals(request.revision()))
                    throw new ResponseStatusException(HttpStatus.CONFLICT,"The saved photograph changed. Reload it before recropping.");
                var photo=saved.photo();
                String url=normalizeSourceUrl(photo.sourceUrl());
                if(photo.photoCredit()==null||photo.photoCredit().isBlank()||photo.mediaRights()==null||photo.mediaRights().isBlank())
                    throw new ResponseStatusException(HttpStatus.BAD_REQUEST,"The saved photograph needs attribution and rights details.");
                boolean published=Boolean.TRUE.equals(jdbc.queryForObject(
                    "SELECT EXISTS (SELECT 1 FROM starcloset_published_item WHERE id=?)",Boolean.class,itemId));
                if(published&&(!request.publicationRightsConfirmed()||!request.editorialReviewConfirmed()))
                    throw new ResponseStatusException(HttpStatus.CONFLICT,"Confirm public display rights and review the crop against the existing item and retailer match.");
                CropRegion region=request.crop();
                BufferedImage source=decodeSavedPhoto(saved.bytes());
                EncodedJpeg output;byte[] thumb;
                try{
                    if(region.x()<0||region.y()<0||region.width()<1||region.height()<1||
                        (long)region.x()+region.width()>source.getWidth()||(long)region.y()+region.height()>source.getHeight())
                        throw new ResponseStatusException(HttpStatus.BAD_REQUEST,"Crop region lies outside the saved image");
                    BufferedImage selected=extractSelection(source,region);
                    try{output=compressJpeg(selected,1400,CROP_MAX_BYTES);
                        thumb=compressJpeg(selected,Math.min(480,Math.max(output.width(),output.height())),THUMBNAIL_MAX_BYTES).bytes();}
                    finally{selected.flush();}
                }finally{source.flush();}
                byte[] picture=output.bytes();
                String imageKey=storage.store("items",itemId,"image",picture);
                String thumbKey=storage.store("items",itemId,"thumbnail",thumb);
                changed(jdbc.update("""
                    UPDATE starcloset_item_draft SET crop_x=?,crop_y=?,crop_width=?,crop_height=?,
                        image_width=?,image_height=?,image_bytes=?,thumbnail_bytes=?,
                        image_object_key=?,thumbnail_object_key=?,metadata_only=false WHERE id=?
                    """,region.x(),region.y(),region.width(),region.height(),output.width(),output.height(),
                    picture,thumb,imageKey,thumbKey,itemId));
                if(published)jdbc.update("""
                    UPDATE starcloset_published_item SET image_width=?,image_height=?,source_url=?,photo_credit=? WHERE id=?
                    """,output.width(),output.height(),url,photo.photoCredit(),itemId);
            });
        }finally{slots.release();}
    }

    /** Replace the image for an existing item without changing its identity or editorial metadata. */
    @PutMapping(value="/items/{itemId}/photo",consumes=MediaType.MULTIPART_FORM_DATA_VALUE)
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void replaceItemPhoto(@PathVariable UUID itemId,
            @Valid @RequestPart("request") ItemPhotoReplacement request,
            @RequestPart("image") MultipartFile photo) {
        String url=normalizeSourceUrl(request.sourceUrl());
        if(!request.mediaPermissionConfirmed())
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST,"Confirm permission to use the replacement photo");
        if(!slots.tryAcquire())
            throw new ResponseStatusException(HttpStatus.TOO_MANY_REQUESTS,"Image processing busy");
        try {
            BufferedImage source=decodeImage(photo);
            EncodedJpeg output;
            byte[] reusablePhoto,thumb;
            CropRegion region=request.crop();
            try {
                if(region.x()<0||region.y()<0||region.width()<1||region.height()<1||
                    (long)region.x()+region.width()>source.getWidth()||
                    (long)region.y()+region.height()>source.getHeight())
                    throw new ResponseStatusException(HttpStatus.BAD_REQUEST,"Crop region lies outside the original image");
                reusablePhoto=compressJpeg(source,2400,900*1024).bytes();
                BufferedImage selected=extractSelection(source,region);
                try {output=compressJpeg(selected,1400,CROP_MAX_BYTES);thumb=compressJpeg(selected,Math.min(480,Math.max(output.width(),output.height())),THUMBNAIL_MAX_BYTES).bytes();}
                finally {selected.flush();}
            } finally { source.flush(); }
            byte[] picture=output.bytes();
            transaction.executeWithoutResult(status->{
                var rows=jdbc.query("SELECT event_id FROM starcloset_item_draft WHERE id=? FOR UPDATE",
                    (rs,n)->rs.getObject(1,UUID.class),itemId);
                if(rows.isEmpty())throw notFound();
                UUID eventId=rows.getFirst();
                boolean published=Boolean.TRUE.equals(jdbc.queryForObject(
                    "SELECT EXISTS (SELECT 1 FROM starcloset_published_item WHERE id=?)",Boolean.class,itemId));
                if(published&&(!request.publicationRightsConfirmed()||!request.editorialReviewConfirmed()))
                    throw new ResponseStatusException(HttpStatus.CONFLICT,
                        "This item is published. Confirm public display rights and review the replacement against the item details and retailer match, or unpublish it first.");
                String imageKey=storage.store("items",itemId,"image",picture);
                String thumbKey=storage.store("items",itemId,"thumbnail",thumb);
                UUID photoId=UUID.randomUUID();
                storeSourcePhoto(photoId,eventId,url,request.photoCredit().strip(),request.mediaRights().strip(),reusablePhoto);
                changed(jdbc.update("""
                    UPDATE starcloset_item_draft SET crop_x=?,crop_y=?,crop_width=?,crop_height=?,
                        image_width=?,image_height=?,image_bytes=?,thumbnail_bytes=?,
                        image_object_key=?,thumbnail_object_key=?,source_photo_id=?,metadata_only=false WHERE id=?
                    """,region.x(),region.y(),region.width(),region.height(),output.width(),output.height(),
                    picture,thumb,imageKey,thumbKey,photoId,itemId));
                if(published)jdbc.update("""
                    UPDATE starcloset_published_item SET image_width=?,image_height=?,source_url=?,photo_credit=?
                    WHERE id=?
                    """,output.width(),output.height(),url,request.photoCredit().strip(),itemId);
            });
        } finally { slots.release(); }
    }

    @PutMapping("/items/{itemId}/product-match")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void match(@PathVariable UUID itemId,@Valid @RequestBody ProductMatch request) {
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
        // Fixed column selection, not user-controlled SQL.
        String sql=thumbnail?"SELECT thumbnail_bytes,thumbnail_object_key FROM starcloset_item_draft WHERE id=? AND NOT metadata_only":
            "SELECT image_bytes,image_object_key FROM starcloset_item_draft WHERE id=? AND NOT metadata_only";
        List<byte[]> rows=jdbc.query(sql,(rs,n)->thumbnail?storage.readThumbnail(rs.getString(2),rs.getBytes(1)):storage.read(rs.getString(2),rs.getBytes(1)),id);
        if(rows.isEmpty()) throw notFound();
        return ResponseEntity.ok().contentType(MediaType.IMAGE_JPEG)
            .header("X-Content-Type-Options","nosniff").cacheControl(CacheControl.noStore()).body(rows.getFirst());
    }

    @DeleteMapping("/items/{itemId}")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void deleteItem(@PathVariable UUID itemId) {
        List<String> keys=new ArrayList<>();
        transaction.executeWithoutResult(status -> {
            // Publication takes the same item lock. Never silently cascade-delete a public item.
            var rows=jdbc.query(
                "SELECT image_object_key,thumbnail_object_key FROM starcloset_item_draft WHERE id=? FOR UPDATE",
                (rs,n)->java.util.stream.Stream.of(rs.getString(1),rs.getString(2))
                    .filter(java.util.Objects::nonNull).toList(),itemId);
            if(rows.isEmpty())throw notFound();
            boolean published=Boolean.TRUE.equals(jdbc.queryForObject(
                "SELECT EXISTS (SELECT 1 FROM starcloset_published_item WHERE id=?)",Boolean.class,itemId));
            if(published)throw new ResponseStatusException(HttpStatus.CONFLICT,
                "Unpublish this item before deleting its draft.");
            keys.addAll(rows.getFirst());
            changed(jdbc.update("DELETE FROM starcloset_item_draft WHERE id=?",itemId));
        });
        // Keep the event cover and reusable source photograph; only remove item-owned objects.
        keys.addAll(storage.listKeys("items/"+itemId+"/"));
        storage.deleteAll(keys);
    }

    /** Discard a wholly unpublished event, its dependent SQL rows, and its
     *  private object-store images. SQL deletes atomically; bucket objects are
     *  removed after commit (best-effort, failures logged by the storage layer). */
    @DeleteMapping("/{eventId}")
    public ResponseEntity<Void> deleteEvent(@PathVariable UUID eventId,@RequestParam int expectedItemCount) {
        List<String> keys=new ArrayList<>();
        List<UUID> itemIds=new ArrayList<>();
        List<UUID> photoIds=new ArrayList<>();
        transaction.executeWithoutResult(status->{
            var event=jdbc.query("SELECT id FROM starcloset_event_draft WHERE id=? FOR UPDATE",
                (rs,n)->rs.getObject(1,UUID.class),eventId);
            if(event.isEmpty())throw notFound();
            var items=jdbc.query("SELECT id,image_object_key,thumbnail_object_key FROM starcloset_item_draft WHERE event_id=? ORDER BY id FOR UPDATE",
                (rs,n)->{itemIds.add(rs.getObject(1,UUID.class));
                    return java.util.stream.Stream.of(rs.getString(2),rs.getString(3))
                        .filter(java.util.Objects::nonNull).toList();},eventId);
            items.forEach(keys::addAll);
            Long published=jdbc.queryForObject("SELECT count(*) FROM starcloset_published_item WHERE event_id=?",Long.class,eventId);
            requireDiscardable(expectedItemCount,itemIds.size(),published==null?1:published);
            jdbc.query("SELECT preview_object_key,thumbnail_object_key FROM starcloset_event_cover WHERE event_id=? FOR UPDATE",
                (rs,n)->{java.util.stream.Stream.of(rs.getString(1),rs.getString(2))
                    .filter(java.util.Objects::nonNull).forEach(keys::add);return null;},eventId);
            jdbc.query("SELECT id,preview_object_key FROM starcloset_source_photo WHERE event_id=? FOR UPDATE",
                (rs,n)->{photoIds.add(rs.getObject(1,UUID.class));
                    if(rs.getString(2)!=null)keys.add(rs.getString(2));return null;},eventId);
            // Retire linked discoveries through the existing rejection lifecycle.
            jdbc.query("SELECT candidate_key FROM starcloset_ingestion.candidate WHERE catalog_event_id=? ORDER BY candidate_key FOR UPDATE",
                (rs,n)->rs.getString(1),eventId);
            jdbc.update("""
                DELETE FROM starcloset_ingestion.event_research_state r
                USING starcloset_ingestion.candidate c
                WHERE r.candidate_key=c.candidate_key AND c.catalog_event_id=?
                """,eventId);
            jdbc.update("""
                UPDATE starcloset_ingestion.candidate SET catalog_event_id=NULL,review_status='REJECTED',reviewed_at=now()
                WHERE catalog_event_id=?
                """,eventId);
            changed(jdbc.update("DELETE FROM starcloset_event_draft WHERE id=?",eventId));
        });
        // Prefix listing also catches replaced variants no longer referenced in SQL.
        keys.addAll(storage.listKeys("events/"+eventId+"/"));
        itemIds.forEach(id->keys.addAll(storage.listKeys("items/"+id+"/")));
        photoIds.forEach(id->keys.addAll(storage.listKeys("sources/"+id+"/")));
        storage.deleteAll(keys);
        return ResponseEntity.noContent().cacheControl(CacheControl.noStore()).build();
    }

    static void requireDiscardable(int expected,int actual,long published){
        if(expected<0||expected!=actual)
            throw new ResponseStatusException(HttpStatus.CONFLICT,"Event items changed. Refresh the draft and confirm deletion again.");
        if(published!=0)
            throw new ResponseStatusException(HttpStatus.CONFLICT,"This event contains published items. Unpublish them before deleting the event draft.");
    }

    private static String normalizedField(String value) { return value==null?"":value.strip(); }

    private static void changed(int count) { if(count==0) throw notFound(); }
    private static ResponseStatusException notFound() {
        return new ResponseStatusException(HttpStatus.NOT_FOUND,"Draft or item not found");
    }

    private static DraftSummary summary(java.sql.ResultSet rs) throws java.sql.SQLException {
        return new DraftSummary(rs.getObject("id",UUID.class),rs.getString("celebrity"),rs.getString("event_name"),
            rs.getObject("event_date",LocalDate.class),rs.getString("source_url"),rs.getString("photo_credit"),
            rs.getString("media_rights"),rs.getLong("item_count"),rs.getObject("celebrity_id",UUID.class),EventType.valueOf(rs.getString("event_type")));
    }

    static byte[] thumbnail(byte[] jpeg) {
        try {
            BufferedImage input=ImageIO.read(new ByteArrayInputStream(jpeg));
            if(input==null) throw new IOException("Invalid crop");
            try {
                return compressJpeg(input, 480, THUMBNAIL_MAX_BYTES).bytes();
            } finally { input.flush(); }
        } catch(IOException ex) {throw new ResponseStatusException(HttpStatus.INTERNAL_SERVER_ERROR,"Thumbnail generation failed");}
    }
}
