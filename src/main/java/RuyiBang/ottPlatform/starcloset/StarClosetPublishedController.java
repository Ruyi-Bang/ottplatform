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
 * Explicit publication snapshots. Draft notes, media rights and match evidence stay private.
 * Published items expose saved ordinary retailer links.
 */
@RestController
@Tag(name="StarCloset publication")
public class StarClosetPublishedController {
    private final JdbcTemplate jdbc;
    private final StarClosetImageStorage storage;
    private final TransactionTemplate transaction;

    public StarClosetPublishedController(JdbcTemplate jdbc, PlatformTransactionManager manager, StarClosetImageStorage storage) {
        this.storage=storage;
        this.jdbc=jdbc;
        this.transaction=new TransactionTemplate(manager);
    }

    public record PublishRequest(
        @AssertTrue(message="Confirm permission to publicly display the cropped photograph") boolean publicationRightsConfirmed,
        @AssertTrue(message="Confirm that the item and event details have been reviewed") boolean editorialReviewConfirmed,
        @NotBlank @Size(max=1000) String description,
        @Valid RetailerMatch retailerMatch,
        boolean coverPublicationRightsConfirmed
    ) {
        // Older clients may publish an item without granting full-photo rights.
        public PublishRequest(boolean publicationRightsConfirmed,boolean editorialReviewConfirmed,String description,RetailerMatch retailerMatch){
            this(publicationRightsConfirmed,editorialReviewConfirmed,description,retailerMatch,false);
        }
    }

    public record RetailerMatch(@NotBlank @Size(max=2048) String retailerUrl,
        @NotNull MatchType matchType,@Size(max=1000) String evidence) {}

    public record PublishedItem(UUID id, UUID eventId, String celebrity, String event,
        LocalDate eventDate, String sourceUrl, Category category,
        String itemName, String brand, String color, String description, int imageWidth,
        int imageHeight, String imagePath, String thumbnailPath, String retailerUrl, String matchType, String slug, boolean metadataOnly,
        String displayThumbnailPath,String displayThumbnailKind) {
        public PublishedItem(UUID id,UUID eventId,String celebrity,String event,LocalDate eventDate,String sourceUrl,Category category,
            String itemName,String brand,String color,String description,int imageWidth,int imageHeight,String imagePath,String thumbnailPath,
            String retailerUrl,String matchType,String slug,boolean metadataOnly){
            this(id,eventId,celebrity,event,eventDate,sourceUrl,category,itemName,brand,color,description,imageWidth,imageHeight,
                imagePath,thumbnailPath,retailerUrl,matchType,slug,metadataOnly,null,null);
        }
    }
    public record CelebrityGroup(String key,String celebrity,long eventCount,long itemCount,UUID coverId,UUID coverEventId,UUID celebrityId,String slug) {}
    public record EventGroup(UUID id,String event,LocalDate eventDate,long itemCount,UUID coverId,UUID coverEventId,String slug) {}

    @PutMapping("/api/starcloset/manual/drafts/items/{itemId}/publish")
    @PreAuthorize("hasAuthority('ROLE_ADMIN')")
    @SecurityRequirement(name="bearerAuth")
    public PublishedItem publish(@PathVariable UUID itemId,@Valid @RequestBody PublishRequest request) {
        return transaction.execute(status -> {
            // Serialize publication with image replacement so the published snapshot cannot race a crop update.
            var locked=jdbc.query("SELECT id FROM starcloset_item_draft WHERE id=? FOR UPDATE",
                (rs,n)->rs.getObject(1,UUID.class),itemId);
            if(locked.isEmpty())throw notFound();
            if(request.retailerMatch()!=null) {
                RetailerMatch match=request.retailerMatch();
                String evidence=match.evidence()==null?"":match.evidence().strip();
                if(match.matchType()==MatchType.EXACT&&evidence.isBlank())
                    throw new ResponseStatusException(HttpStatus.BAD_REQUEST,"Provide evidence for an exact retailer match");
                String url=validateHttps(match.retailerUrl().strip().split("#",2)[0]).toASCIIString();
                int saved=jdbc.update("""
                    UPDATE starcloset_item_draft SET retailer_url=?,match_type=?,match_evidence=? WHERE id=?
                    """,url,match.matchType().name(),evidence,itemId);
                if(saved==0)throw notFound();
            }
            int changed=jdbc.update("""
                INSERT INTO starcloset_published_item(id,event_id,celebrity,event_name,event_date,
                  source_url,category,item_name,brand,color,description,image_width,image_height)
                SELECT i.id,e.id,e.celebrity,e.event_name,e.event_date,coalesce(s.source_url,e.source_url),
                  i.category,i.item_name,i.brand,i.color,?,i.image_width,i.image_height
                FROM starcloset_item_draft i JOIN starcloset_event_draft e ON e.id=i.event_id
                LEFT JOIN starcloset_source_photo s ON s.id=i.source_photo_id WHERE i.id=?
                ON CONFLICT(id) DO UPDATE SET celebrity=EXCLUDED.celebrity,event_name=EXCLUDED.event_name,
                  event_date=EXCLUDED.event_date,source_url=EXCLUDED.source_url,
                  category=EXCLUDED.category,item_name=EXCLUDED.item_name,brand=EXCLUDED.brand,
                  color=EXCLUDED.color,description=EXCLUDED.description,image_width=EXCLUDED.image_width,
                  image_height=EXCLUDED.image_height,published_at=now()
                """,request.description().strip(),itemId);
            if(changed==0) throw notFound();
            jdbc.update("UPDATE starcloset_item_draft SET public_description=? WHERE id=?",request.description().strip(),itemId);
            // Approve the event cover atomically with the reviewed item when full-photo rights are confirmed.
            // No cover is created automatically; other items remain drafts.
            if(request.coverPublicationRightsConfirmed()){
                jdbc.update("""
                    UPDATE starcloset_event_cover c SET public_approved=true,updated_at=now()
                    FROM starcloset_item_draft i WHERE i.id=? AND i.event_id=c.event_id
                    AND c.public_approved IS NOT TRUE
                    """,itemId);
            }
            return load(itemId);
        });
    }

    public record BatchPublishRequest(
        @AssertTrue boolean publicationRightsConfirmed,
        @AssertTrue boolean editorialReviewConfirmed,
        @NotNull @Size(min=1,max=100) List<@NotNull UUID> itemIds,
        boolean coverPublicationRightsConfirmed
    ) {}
    public record BatchPublishResponse(int publishedCount) {}

    // One transaction: either the entire explicitly reviewed selection is published, or none is.
    @PutMapping("/api/starcloset/manual/drafts/{eventId}/publish-items")
    @PreAuthorize("hasAuthority('ROLE_ADMIN')")
    @SecurityRequirement(name="bearerAuth")
    public BatchPublishResponse publishItems(@PathVariable UUID eventId,@Valid @RequestBody BatchPublishRequest request) {
        return transaction.execute(status -> {
            var ids=request.itemIds().stream().distinct().sorted().toList();
            if(ids.size()!=request.itemIds().size())
                throw new ResponseStatusException(HttpStatus.BAD_REQUEST,"Duplicate item IDs");
            var descriptions=new java.util.LinkedHashMap<UUID,String>();
            for(UUID id:ids){
                var rows=jdbc.query("""
                    SELECT coalesce(nullif(btrim(i.public_description),''),i.item_name) AS description
                    FROM starcloset_item_draft i
                    WHERE i.id=? AND i.event_id=?
                      AND NOT EXISTS (SELECT 1 FROM starcloset_published_item p WHERE p.id=i.id)
                    FOR UPDATE OF i
                    """,(rs,n)->rs.getString("description"),id,eventId);
                if(rows.isEmpty())throw new ResponseStatusException(HttpStatus.CONFLICT,"An item is no longer an unpublished draft for this event. Refresh and review again.");
                if(rows.getFirst()==null||rows.getFirst().isBlank())
                    throw new ResponseStatusException(HttpStatus.BAD_REQUEST,"Each item requires a name or description");
                descriptions.put(id,rows.getFirst());
            }
            for(var entry:descriptions.entrySet()){
                // The existing single-item publication joins the enclosing REQUIRED transaction.
                publish(entry.getKey(),new PublishRequest(true,true,entry.getValue(),null,request.coverPublicationRightsConfirmed()));
            }
            return new BatchPublishResponse(ids.size());
        });
    }

    @DeleteMapping("/api/starcloset/manual/drafts/items/{itemId}/publish")
    @PreAuthorize("hasAuthority('ROLE_ADMIN')")
    @SecurityRequirement(name="bearerAuth")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void unpublish(@PathVariable UUID itemId) {
        jdbc.update("DELETE FROM starcloset_published_item WHERE id=?",itemId);
    }

    // Slugs are computed across the full event before any catalog filters or paging.
    // A short product description is preferred to a generic editorial item title.
    private static final String PUBLIC_ITEM_SLUGS = """
        WITH item_bases AS (
            SELECT p.*,
              coalesce(nullif(trim(both '-' from left(regexp_replace(lower(
                concat_ws(' ',CASE WHEN lower(btrim(coalesce(p.brand,''))) NOT IN ('','unknown','n/a','unbranded') THEN p.brand END,
                CASE WHEN length(btrim(coalesce(p.description,''))) BETWEEN 1 AND 60 AND btrim(p.description) !~ '[.!?]'
                     THEN btrim(p.description) ELSE p.item_name END)), '[^a-z0-9]+','-','g'),120)),''),'item') AS base_slug
            FROM starcloset_published_item p
            WHERE (CAST(? AS uuid) IS NULL OR p.event_id=CAST(? AS uuid))
        ), named_items AS (
            SELECT item_bases.*,base_slug||CASE WHEN count(*) OVER(PARTITION BY event_id,base_slug)>1 THEN '--'||id::text ELSE '' END AS slug
            FROM item_bases
        )
        """;

    public record CatalogRevision(String revision, long celebrityCount) {}

    // Hash public output and public media versions only. No private draft or storage details are returned.
    public ResponseEntity<CatalogRevision> catalogRevision() { return catalogRevision(null); }

    @GetMapping("/public/starcloset/catalog/revision")
    public ResponseEntity<CatalogRevision> catalogRevision(@RequestHeader(value="If-None-Match",required=false) String ifNoneMatch) {
        CatalogRevision summary=jdbc.queryForObject("""
            SELECT md5(coalesce(string_agg(jsonb_build_array(
                p.id,p.event_id,p.celebrity,p.event_name,p.event_date,p.category,p.item_name,p.brand,
                p.color,p.description,p.source_url,p.image_width,p.image_height,p.published_at,
                i.retailer_url,i.match_type,i.image_object_key,i.thumbnail_object_key,i.metadata_only,
                m.id,m.display_name,m.normalized_name,m.preferred_cover_event_id,e.created_at,
                c.public_approved,CASE WHEN c.public_approved THEN c.updated_at END
            )::text,chr(10) ORDER BY p.id),'')) AS revision,count(DISTINCT m.id) AS celebrity_count FROM public.starcloset_published_item p
            JOIN public.starcloset_item_draft i ON i.id=p.id
            JOIN public.starcloset_event_draft e ON e.id=p.event_id
            JOIN public.starcloset_celebrity m ON m.id=e.celebrity_id
            LEFT JOIN public.starcloset_event_cover c ON c.event_id=p.event_id
            """,(rs,n)->new CatalogRevision(rs.getString("revision"),rs.getLong("celebrity_count")));
        if(summary==null)throw new ResponseStatusException(HttpStatus.SERVICE_UNAVAILABLE,"Catalog revision unavailable");
        String revision=summary.revision();
        // Optional additive asset schema. Do not change the legacy revision until public assets exist.
        try{
            if(StarClosetDisplayThumbnailController.available(jdbc)){
                String assetRevision=jdbc.queryForObject("SELECT md5(string_agg(jsonb_build_array(a.item_id,a.kind,a.approved_at)::text,chr(10) ORDER BY a.item_id)) "+StarClosetDisplayThumbnailController.PUBLIC_JOIN,String.class);
                if(assetRevision!=null)revision=jdbc.queryForObject("SELECT md5(?)",String.class,revision+":"+assetRevision);
            }
        }catch(org.springframework.dao.DataAccessException ignored){/* optional asset schema; keep legacy catalog available */}
        // Revalidate against the database on every request. Never allow a CDN to serve a stale revision.
        String etag="W/\""+revision+"\"";
        var policy=CacheControl.noCache().mustRevalidate().cachePrivate();
        if(ifNoneMatch!=null && java.util.Arrays.stream(ifNoneMatch.split(",")).map(String::strip)
            .anyMatch(tag->tag.equals("*")||tag.equals(etag)||("W/"+tag).equals(etag)))
            return ResponseEntity.status(HttpStatus.NOT_MODIFIED).cacheControl(policy).eTag(etag).build();
        return ResponseEntity.ok().cacheControl(policy).eTag(etag).body(new CatalogRevision(revision,summary.celebrityCount()));
    }

    @GetMapping("/public/starcloset/catalog")
    @CrossOrigin(origins={"https://starcloset.online","https://www.starcloset.online","https://starcloset-gh9p.onrender.com"})
    public List<PublishedItem> catalog(@RequestParam(defaultValue="0") int page,
            @RequestParam(defaultValue="24") int size,
            @RequestParam(required=false) Category category,
            @RequestParam(required=false) @Size(max=150) String q,
            @RequestParam(required=false) UUID eventId,@RequestParam(required=false) UUID celebrityId) {
        if(page<0 || page>10000 || size<1 || size>50 || (q!=null && q.length()>150))
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST,"Invalid catalog filter or pagination");
        String term=q==null?"":q.strip().toLowerCase(java.util.Locale.ROOT);
        String cat=category==null?"":category.name();
        var items=jdbc.query(PUBLIC_ITEM_SLUGS+"""
            SELECT p.*,i.retailer_url,i.match_type,i.metadata_only FROM named_items p
            JOIN starcloset_item_draft i ON i.id=p.id
            WHERE (?='' OR p.category=?) AND
              (?='' OR strpos(lower(p.celebrity||' '||p.event_name||' '||p.item_name||' '||coalesce(p.brand,'')),?)>0)
              AND (CAST(? AS uuid) IS NULL OR p.event_id=CAST(? AS uuid))
              AND (CAST(? AS uuid) IS NULL OR EXISTS (SELECT 1 FROM starcloset_event_draft e WHERE e.id=p.event_id AND e.celebrity_id=CAST(? AS uuid)))
            ORDER BY p.published_at DESC,p.id DESC LIMIT ? OFFSET ?
            """,(rs,n)->map(rs),eventId,eventId,cat,cat,term,term,eventId,eventId,celebrityId,celebrityId,size,(long)page*size);
        return withDisplayThumbnails(items);
    }

    public record EntitySearchHit(String type,String label,String celebrity,UUID eventId,UUID itemId) {}

    @GetMapping("/public/starcloset/catalog/search")
    @CrossOrigin(origins={"https://starcloset.online","https://www.starcloset.online","https://starcloset-gh9p.onrender.com"})
    public List<EntitySearchHit> entitySearch(@RequestParam String q,
            @RequestParam(defaultValue="celebrity") String type) {
        if(q.length()>150 || !List.of("celebrity","event","item","brand","category","retailer","all").contains(type))
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST,"Invalid search");
        String term=q.strip().toLowerCase(java.util.Locale.ROOT);
        if(term.isEmpty())return List.of();
        return jdbc.query("""
            WITH hits AS (
              SELECT 'celebrity' AS kind,p.celebrity AS label,p.celebrity,NULL::uuid AS event_id,NULL::uuid AS item_id
                FROM starcloset_published_item p
              UNION ALL SELECT 'event',p.event_name,p.celebrity,p.event_id,NULL::uuid FROM starcloset_published_item p
              UNION ALL SELECT 'item',p.item_name,p.celebrity,p.event_id,p.id FROM starcloset_published_item p
              UNION ALL SELECT 'brand',p.brand,NULL,NULL::uuid,NULL::uuid FROM starcloset_published_item p
              UNION ALL SELECT 'category',p.category,p.celebrity,p.event_id,p.id FROM starcloset_published_item p
              UNION ALL SELECT 'retailer',substring(i.retailer_url from '^https://([^/?#:@]+)'),p.celebrity,p.event_id,p.id
                FROM starcloset_published_item p JOIN starcloset_item_draft i ON i.id=p.id
                WHERE i.match_type IN ('EXACT','SIMILAR')
            ), matches AS (
              SELECT DISTINCT kind,label,celebrity,event_id,item_id FROM hits
              WHERE (?='all' OR kind=?) AND label IS NOT NULL AND strpos(lower(label),?)>0
            )
            SELECT * FROM matches ORDER BY CASE WHEN lower(label)=? THEN 0 ELSE 1 END,kind,lower(label),label,celebrity,event_id,item_id LIMIT 30
            """,(rs,n)->new EntitySearchHit(rs.getString("kind"),rs.getString("label"),rs.getString("celebrity"),
                rs.getObject("event_id",UUID.class),rs.getObject("item_id",UUID.class)),type,type,term,term);
    }

    // Compute public URL slugs before filtering/pagination, so collisions are handled consistently.
    // Double hyphens are reserved for UUID disambiguation; ordinary slugs never contain them.
    private static final String PUBLIC_CELEBRITY_GROUPS = """
        WITH groups AS (
            SELECT m.id AS celebrity_id,m.normalized_name AS celebrity_key,m.display_name AS celebrity,
              trim(both '-' from regexp_replace(m.normalized_name,'[^a-z0-9]+','-','g')) AS base_slug,
              count(DISTINCT p.event_id) AS event_count,count(*) AS item_count,max(p.published_at) AS latest,
              (array_agg(p.id ORDER BY p.published_at DESC,p.id DESC))[1] AS cover_id,
              (array_agg(p.event_id ORDER BY (p.event_id=m.preferred_cover_event_id) DESC NULLS LAST,e.event_date DESC,e.created_at DESC,p.published_at DESC,p.id DESC)
                 FILTER (WHERE c.public_approved IS TRUE))[1] AS cover_event_id
            FROM starcloset_published_item p JOIN starcloset_event_draft e ON e.id=p.event_id
            JOIN starcloset_celebrity m ON m.id=e.celebrity_id
            LEFT JOIN starcloset_event_cover c ON c.event_id=p.event_id
            GROUP BY m.id,m.normalized_name,m.display_name,m.preferred_cover_event_id
        ), public_groups AS (
            SELECT groups.*, CASE WHEN base_slug='' OR count(*) OVER (PARTITION BY base_slug)>1
              THEN coalesce(nullif(base_slug,''),'celebrity')||'--'||celebrity_id::text
              ELSE base_slug END AS slug
            FROM groups
        )
        """;

    private static CelebrityGroup celebrityGroup(java.sql.ResultSet rs,int row) throws java.sql.SQLException {
        return new CelebrityGroup(rs.getString("celebrity_key"),rs.getString("celebrity"),
            rs.getLong("event_count"),rs.getLong("item_count"),rs.getObject("cover_id",UUID.class),
            rs.getObject("cover_event_id",UUID.class),rs.getObject("celebrity_id",UUID.class),rs.getString("slug"));
    }

    @GetMapping("/public/starcloset/catalog/celebrities")
    public List<CelebrityGroup> celebrities(@RequestParam(defaultValue="0") int page,
            @RequestParam(defaultValue="24") int size,@RequestParam(defaultValue="") String q) {
        checkPage(page,size);
        if(q.length()>150)throw new ResponseStatusException(HttpStatus.BAD_REQUEST,"Invalid search");
        String term=q.strip().toLowerCase(java.util.Locale.ROOT);
        return jdbc.query(PUBLIC_CELEBRITY_GROUPS+"""
            SELECT * FROM public_groups WHERE (?='' OR strpos(celebrity_key,?)>0)
            ORDER BY latest DESC,celebrity_key LIMIT ? OFFSET ?
            """,StarClosetPublishedController::celebrityGroup,term,term,size,(long)page*size);
    }

    @GetMapping("/public/starcloset/catalog/celebrities/profile")
    public CelebrityGroup celebrityProfile(@RequestParam String name) {
        if(name.isBlank()||name.length()>200)throw new ResponseStatusException(HttpStatus.BAD_REQUEST,"Invalid celebrity");
        var groups=jdbc.query(PUBLIC_CELEBRITY_GROUPS+"""
            SELECT * FROM public_groups WHERE slug=lower(?) OR celebrity_key=lower(btrim(regexp_replace(?, '[[:space:]]+', ' ', 'g')))
            ORDER BY CASE WHEN celebrity_key=lower(btrim(regexp_replace(?, '[[:space:]]+', ' ', 'g'))) THEN 0 ELSE 1 END,celebrity_id LIMIT 1
            """,StarClosetPublishedController::celebrityGroup,name,name,name);
        if(groups.isEmpty())throw notFound();
        return groups.getFirst();
    }

    public record SocialHandle(String platform,String handle,boolean verified,String url) {
        public SocialHandle(String platform,String handle,boolean verified){this(platform,handle,verified,null);}
    }

    @GetMapping("/public/starcloset/catalog/celebrities/social-handles")
    @CrossOrigin(origins={"https://starcloset.online","https://www.starcloset.online","https://starcloset-gh9p.onrender.com"})
    public List<SocialHandle> celebritySocialHandles(@RequestParam String name) {
        // Resolve only publicly visible celebrities; never expose internal ingestion flags.
        CelebrityGroup group=celebrityProfile(name);
        return jdbc.query("""
            SELECT platform,handle,verified FROM public.starcloset_celebrity_social_handle
            WHERE celebrity_id=?
            ORDER BY verified DESC,platform,normalized_handle
            """,(rs,n)->new SocialHandle(rs.getString(1),rs.getString(2),rs.getBoolean(3)),group.celebrityId())
            .stream().filter(p->StarClosetSocialProfiles.valid(p.platform(),p.handle()))
            .map(p->new SocialHandle(p.platform(),p.handle(),p.verified(),StarClosetSocialProfiles.url(p.platform(),p.handle()))).toList();
    }

    // Keep event slugs independent of mutable retailer matches. Include the date to distinguish recurring events.
    private static final String PUBLIC_EVENT_GROUPS = """
        WITH events AS (
            SELECT p.event_id,min(p.event_name) AS event_name,max(p.event_date) AS event_date,
              count(*) AS item_count,bool_or((to_jsonb(e)->>'look_variant') IS NOT NULL) AS is_variant,(array_agg(p.id ORDER BY p.published_at DESC,p.id DESC))[1] AS cover_id,
              CASE WHEN bool_or(c.public_approved) THEN p.event_id ELSE NULL END AS cover_event_id,
              (array_agg(p.brand ORDER BY p.id) FILTER (WHERE p.category='APPAREL' AND p.brand IS NOT NULL
                  AND lower(btrim(p.brand)) NOT IN ('','unknown','unbranded','n/a')))[1] AS primary_brand
            FROM starcloset_published_item p JOIN starcloset_event_draft e ON e.id=p.event_id
            LEFT JOIN starcloset_event_cover c ON c.event_id=p.event_id
            WHERE e.celebrity_id=?
            GROUP BY p.event_id
        ), bases AS (
            SELECT events.*,coalesce(nullif(trim(both '-' from regexp_replace(lower(event_name),'[^a-z0-9]+','-','g')),''),'event')
                ||'-'||event_date::text AS base_slug,
                nullif(trim(both '-' from regexp_replace(lower(coalesce(primary_brand,'')),'[^a-z0-9]+','-','g')),'') AS brand_slug
            FROM events
        ), public_events AS (
            SELECT bases.*, base_slug
                ||CASE WHEN is_variant OR count(*) FILTER (WHERE NOT is_variant) OVER (PARTITION BY base_slug)>1 THEN '--'||event_id::text ELSE '' END AS stable_slug
            FROM bases
        ), named_events AS (
            SELECT public_events.*,stable_slug||coalesce('/brand/'||brand_slug,'') AS slug FROM public_events
        )
        """;

    private static EventGroup eventGroup(java.sql.ResultSet rs,int row) throws java.sql.SQLException {
        return new EventGroup(rs.getObject("event_id",UUID.class),rs.getString("event_name"),
            rs.getObject("event_date",LocalDate.class),rs.getLong("item_count"),rs.getObject("cover_id",UUID.class),
            rs.getObject("cover_event_id",UUID.class),rs.getString("slug"));
    }

    @GetMapping("/public/starcloset/catalog/events")
    public List<EventGroup> events(@RequestParam(defaultValue="") String celebrity,@RequestParam(required=false) UUID celebrityId,
            @RequestParam(defaultValue="0") int page,@RequestParam(defaultValue="24") int size) {
        checkPage(page,size);
        if((celebrityId==null&&celebrity.isBlank())||celebrity.length()>200)throw new ResponseStatusException(HttpStatus.BAD_REQUEST,"Invalid celebrity");
        UUID personId=celebrityId==null?celebrityProfile(celebrity).celebrityId():celebrityId;
        return jdbc.query(PUBLIC_EVENT_GROUPS+"""
            SELECT * FROM named_events ORDER BY event_date DESC,event_id LIMIT ? OFFSET ?
            """,StarClosetPublishedController::eventGroup,personId,size,(long)page*size);
    }

    // Stable, short, first-party look links. Only resolve events with published items.
    public record LookLink(UUID eventId,String path) {}
    @GetMapping("/public/starcloset/catalog/looks/{code}")
    @CrossOrigin(origins={"https://starcloset.online","https://www.starcloset.online","https://starcloset-gh9p.onrender.com"})
    public LookLink resolveLook(@PathVariable String code) {
        if(!code.matches("(?:[a-fA-F0-9]{6}|[a-fA-F0-9]{12,32})"))throw notFound();
        var matches=jdbc.query("""
            SELECT e.id,m.display_name FROM starcloset_event_draft e
            JOIN starcloset_celebrity m ON m.id=e.celebrity_id
            WHERE ((length(?)=6 AND e.look_code=lower(?)) OR
                   (length(?)>=12 AND replace(e.id::text,'-','') LIKE lower(?) || '%'))
              AND EXISTS (SELECT 1 FROM starcloset_published_item p WHERE p.event_id=e.id)
            LIMIT 2
            """,(rs,n)->new LookTarget(rs.getObject(1,UUID.class),rs.getString(2)),code,code,code,code);
        if(matches.size()!=1)throw notFound();
        var target=matches.getFirst();
        var person=celebrityProfile(target.celebrity());
        var event=eventProfile(person.slug(),target.eventId().toString());
        return new LookLink(target.eventId(),"/celebrity/"+person.slug()+"/event/"+event.slug());
    }
    private record LookTarget(UUID eventId,String celebrity) {}
    public record LookCode(UUID eventId,String code) {}
    @GetMapping("/public/starcloset/catalog/events/{eventId}/look-code")
    @CrossOrigin(origins={"https://starcloset.online","https://www.starcloset.online","https://starcloset-gh9p.onrender.com"})
    public LookCode eventLookCode(@PathVariable UUID eventId) {
        var codes=jdbc.query("""
            SELECT e.look_code FROM starcloset_event_draft e WHERE e.id=?
              AND EXISTS (SELECT 1 FROM starcloset_published_item p WHERE p.event_id=e.id)
            """,(rs,n)->rs.getString(1),eventId);
        if(codes.isEmpty())throw notFound();
        return new LookCode(eventId,codes.getFirst());
    }

    @GetMapping("/public/starcloset/catalog/events/profile")
    public EventGroup eventProfile(@RequestParam String celebrity,@RequestParam String event) {
        if(event.isBlank()||event.length()>350)throw new ResponseStatusException(HttpStatus.BAD_REQUEST,"Invalid event");
        UUID personId=celebrityProfile(celebrity).celebrityId();
        var groups=jdbc.query(PUBLIC_EVENT_GROUPS+"""
            SELECT * FROM named_events WHERE stable_slug=lower(?) OR event_id::text=lower(?) LIMIT 1
            """,StarClosetPublishedController::eventGroup,personId,event,event);
        if(groups.isEmpty())throw notFound();
        return groups.getFirst();
    }

    @GetMapping(value="/public/starcloset/catalog/events/{eventId}/cover",produces=MediaType.IMAGE_JPEG_VALUE)
    public ResponseEntity<byte[]> eventCover(@PathVariable UUID eventId) {
        return coverPicture(eventId,false);
    }

    @GetMapping(value="/public/starcloset/catalog/events/{eventId}/cover/thumbnail",produces=MediaType.IMAGE_JPEG_VALUE)
    public ResponseEntity<byte[]> eventCoverThumbnail(@PathVariable UUID eventId) {
        return coverPicture(eventId,true);
    }

    private ResponseEntity<byte[]> coverPicture(UUID eventId,boolean thumbnail) {
        String column=thumbnail?"thumbnail_bytes":"preview_bytes";
        String key=thumbnail?"thumbnail_object_key":"preview_object_key";
        var rows=jdbc.query("SELECT c."+column+",c."+key+" FROM starcloset_event_cover c WHERE c.event_id=? AND c.public_approved IS TRUE "
            +"AND EXISTS (SELECT 1 FROM starcloset_published_item p WHERE p.event_id=c.event_id)",
            (rs,n)->storage.read(rs.getString(2),rs.getBytes(1)),eventId);
        if(rows.isEmpty())throw notFound();
        return ResponseEntity.ok().contentType(MediaType.IMAGE_JPEG)
            .header("X-Content-Type-Options","nosniff").cacheControl(CacheControl.noStore()).body(rows.getFirst());
    }

    private static void checkPage(int page,int size) {
        if(page<0||page>10000||size<1||size>50)
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST,"Invalid pagination");
    }

    @GetMapping("/public/starcloset/catalog/{itemId}")
    @CrossOrigin(origins={"https://starcloset.online","https://www.starcloset.online","https://starcloset-gh9p.onrender.com"})
    public PublishedItem item(@PathVariable UUID itemId) {
        return withDisplayThumbnails(List.of(load(itemId))).getFirst();
    }

    @GetMapping(value="/public/starcloset/catalog/{itemId}/image",produces=MediaType.IMAGE_JPEG_VALUE)
    @CrossOrigin(origins={"https://starcloset.online","https://www.starcloset.online","https://starcloset-gh9p.onrender.com"})
    public ResponseEntity<byte[]> image(@PathVariable UUID itemId) {return picture(itemId,false);}

    @GetMapping(value="/public/starcloset/catalog/{itemId}/thumbnail",produces=MediaType.IMAGE_JPEG_VALUE)
    @CrossOrigin(origins={"https://starcloset.online","https://www.starcloset.online","https://starcloset-gh9p.onrender.com"})
    public ResponseEntity<byte[]> thumbnail(@PathVariable UUID itemId) {return picture(itemId,true);}

    @GetMapping("/public/starcloset/catalog/items/profile")
    @CrossOrigin(origins={"https://starcloset.online","https://www.starcloset.online","https://starcloset-gh9p.onrender.com"})
    public PublishedItem itemProfile(@RequestParam UUID eventId,@RequestParam String item) {
        if(item.isBlank()||item.length()>180)throw new ResponseStatusException(HttpStatus.BAD_REQUEST,"Invalid item");
        var rows=jdbc.query(PUBLIC_ITEM_SLUGS+"""
            SELECT p.*,i.retailer_url,i.match_type,i.metadata_only FROM named_items p JOIN starcloset_item_draft i ON i.id=p.id
            WHERE p.slug=lower(?) OR p.id::text=lower(?) LIMIT 1
            """,(rs,n)->map(rs),eventId,eventId,item,item);
        if(rows.isEmpty())throw notFound();
        return withDisplayThumbnails(rows).getFirst();
    }

    private PublishedItem load(UUID id) {
        UUID eventId=jdbc.query("SELECT event_id FROM starcloset_published_item WHERE id=?",(rs,n)->rs.getObject(1,UUID.class),id).stream().findFirst().orElseThrow(StarClosetPublishedController::notFound);
        var rows=jdbc.query(PUBLIC_ITEM_SLUGS+"SELECT p.*,i.retailer_url,i.match_type,i.metadata_only FROM named_items p JOIN starcloset_item_draft i ON i.id=p.id WHERE p.id=?",(rs,n)->map(rs),eventId,eventId,id);
        if(rows.isEmpty()) throw notFound();
        return rows.getFirst();
    }

    private ResponseEntity<byte[]> picture(UUID id,boolean small) {
        String sql=small?
            "SELECT i.thumbnail_bytes,i.thumbnail_object_key FROM starcloset_published_item p JOIN starcloset_item_draft i ON i.id=p.id WHERE p.id=? AND NOT i.metadata_only":
            "SELECT i.image_bytes,i.image_object_key FROM starcloset_published_item p JOIN starcloset_item_draft i ON i.id=p.id WHERE p.id=? AND NOT i.metadata_only";
        var rows=jdbc.query(sql,(rs,n)->storage.read(rs.getString(2),rs.getBytes(1)),id);
        if(rows.isEmpty()) throw notFound();
        return ResponseEntity.ok().contentType(MediaType.IMAGE_JPEG)
            .header("X-Content-Type-Options","nosniff").cacheControl(CacheControl.noStore()).body(rows.getFirst());
    }

    private List<PublishedItem> withDisplayThumbnails(List<PublishedItem> items){
        // A single optional batched lookup; no new dependency in the publication transaction.
        try{
            var assets=StarClosetDisplayThumbnailController.publicAssets(jdbc,items.stream().map(PublishedItem::id).toList());
            if(assets.isEmpty())return items;
            var byId=new java.util.HashMap<UUID,StarClosetDisplayThumbnailController.PublicAsset>();
            for(var asset:assets)byId.put(asset.id(),asset);
            return items.stream().map(i->{
                var a=byId.get(i.id());
                if(a==null)return i;
                return new PublishedItem(i.id(),i.eventId(),i.celebrity(),i.event(),i.eventDate(),i.sourceUrl(),i.category(),
                    i.itemName(),i.brand(),i.color(),i.description(),i.imageWidth(),i.imageHeight(),i.imagePath(),i.thumbnailPath(),i.retailerUrl(),
                    i.matchType(),i.slug(),i.metadataOnly(),"/public/starcloset/catalog/"+i.id()+"/display-thumbnail",a.kind());
            }).toList();
        }catch(org.springframework.dao.DataAccessException ignored){return items;}
    }

    private static PublishedItem map(java.sql.ResultSet rs) throws java.sql.SQLException {
        UUID id=rs.getObject("id",UUID.class);
        String base="/public/starcloset/catalog/"+id;
        return new PublishedItem(id,rs.getObject("event_id",UUID.class),rs.getString("celebrity"),
            rs.getString("event_name"),rs.getObject("event_date",LocalDate.class),rs.getString("source_url"),
            Category.valueOf(rs.getString("category")),rs.getString("item_name"),
            rs.getString("brand"),rs.getString("color"),rs.getString("description"),rs.getInt("image_width"),
            rs.getInt("image_height"),rs.getBoolean("metadata_only")?null:base+"/image",rs.getBoolean("metadata_only")?null:base+"/thumbnail",safeRetailer(rs.getString("retailer_url")),rs.getString("match_type"),rs.getString("slug"),rs.getBoolean("metadata_only"));
    }

    private static String safeRetailer(String value) {
        if(value==null||value.isBlank())return null;
        try {
            java.net.URI uri=java.net.URI.create(value);
            return "https".equalsIgnoreCase(uri.getScheme())&&uri.getHost()!=null&&uri.getUserInfo()==null?uri.toASCIIString():null;
        }catch(IllegalArgumentException ex){return null;}
    }

    @ExceptionHandler(ResponseStatusException.class)
    public ResponseEntity<java.util.Map<String,String>> publicationStatus(ResponseStatusException ex) {
        return ResponseEntity.status(ex.getStatusCode()).body(java.util.Map.of("message",ex.getReason()==null?"Request failed":ex.getReason()));
    }

    private static ResponseStatusException notFound() {
        return new ResponseStatusException(HttpStatus.NOT_FOUND,"Catalog item not found");
    }
}
