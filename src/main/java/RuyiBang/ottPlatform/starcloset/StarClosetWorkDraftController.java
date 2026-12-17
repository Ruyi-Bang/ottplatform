package RuyiBang.ottPlatform.starcloset;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.http.*;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.multipart.MultipartFile;
import org.springframework.web.server.ResponseStatusException;
import java.security.Principal;
import java.io.IOException;
import java.util.*;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import static org.springframework.http.HttpStatus.*;

/** Private recovery snapshots: no catalog writes, image processing or publication. */
@RestController
@RequestMapping("/api/starcloset/manual/work-drafts")
@PreAuthorize("hasAuthority('ROLE_ADMIN')")
public class StarClosetWorkDraftController {
    private final JdbcTemplate jdbc;
    private final ObjectMapper mapper;
    public StarClosetWorkDraftController(JdbcTemplate jdbc,ObjectMapper mapper){this.jdbc=jdbc;this.mapper=mapper;}
    // Older browsers may still send retired metadata. Do not persist or return it.
    static void removeRetiredMetadata(JsonNode node){
        if(node instanceof ObjectNode object)object.remove(List.of("photoCredit","mediaRights","photoCreditHint","licenseHint","licenseUrl","photoCredits"));
        if(node!=null&&node.isContainerNode())node.elements().forEachRemaining(StarClosetWorkDraftController::removeRetiredMetadata);
    }
    private String cleanPayload(String payload){
        try{JsonNode node=mapper.readTree(payload);if(node==null||!node.isObject())throw new ResponseStatusException(BAD_REQUEST,"Invalid draft snapshot");removeRetiredMetadata(node);return mapper.writeValueAsString(node);}
        catch(com.fasterxml.jackson.core.JsonProcessingException ex){throw new ResponseStatusException(BAD_REQUEST,"Invalid draft snapshot");}
    }
    record Entry(UUID id,long revision,String kind,String label,String updatedAt){}
    record Snapshot(UUID id,long revision,String kind,String label,String updatedAt,String payload){}
    record Initialize(String kind,String label){}
    record Update(long revision,String label,String payload,List<UUID> assets){}
    record Asset(String mediaType,byte[] bytes){}
    private String owner(Principal p){
        if(p==null||p.getName()==null||p.getName().isBlank()||p.getName().length()>255)throw new ResponseStatusException(UNAUTHORIZED);
        return p.getName();
    }
    private static String label(String s){return s==null||s.isBlank()?"Untitled draft":s.strip().substring(0,Math.min(s.strip().length(),300));}
    private static ResponseStatusException missing(){return new ResponseStatusException(NOT_FOUND,"Recovery draft not found");}
    private static ResponseStatusException conflict(){return new ResponseStatusException(CONFLICT,"This draft changed on another device. Open the latest draft before editing it.");}
    @GetMapping
    public List<Entry> list(Principal p){
        return jdbc.query("SELECT id,revision,kind,label,updated_at FROM starcloset_work_draft WHERE owner=? ORDER BY updated_at DESC LIMIT 30",
            (r,n)->new Entry(r.getObject(1,UUID.class),r.getLong(2),r.getString(3),r.getString(4),r.getTimestamp(5).toInstant().toString()),owner(p));
    }
    @GetMapping("/{id}")
    public Snapshot get(Principal p,@PathVariable UUID id){
        var rows=jdbc.query("SELECT revision,kind,label,updated_at,payload FROM starcloset_work_draft WHERE owner=? AND id=?",
            (r,n)->new Snapshot(id,r.getLong(1),r.getString(2),r.getString(3),r.getTimestamp(4).toInstant().toString(),cleanPayload(r.getString(5))),owner(p),id);
        if(rows.isEmpty())throw missing(); return rows.getFirst();
    }
    @PutMapping("/{id}/initialize")
    @Transactional
    public Entry initialize(Principal p,@PathVariable UUID id,@RequestBody Initialize req){
        String owner=owner(p);
        if(req.kind()==null||!Set.of("intake","event-edit","item-edit").contains(req.kind()))throw new ResponseStatusException(BAD_REQUEST,"Invalid draft type");
        // Serialize quota checks for this account, even across separate backend instances.
        jdbc.query("SELECT pg_advisory_xact_lock(hashtext(?))",r->{},owner);
        var current=jdbc.query("SELECT revision,kind,label,updated_at FROM starcloset_work_draft WHERE owner=? AND id=?",
            (r,n)->new Entry(id,r.getLong(1),r.getString(2),r.getString(3),r.getTimestamp(4).toInstant().toString()),owner,id);
        if(!current.isEmpty())return current.getFirst();
        if(jdbc.queryForObject("SELECT count(*) FROM starcloset_work_draft WHERE owner=?",Long.class,owner)>=30)
            throw new ResponseStatusException(CONFLICT,"Recovery draft limit reached. Resume or discard an older draft.");
        jdbc.update("INSERT INTO starcloset_work_draft(owner,id,kind,label,payload) VALUES (?,?,?,?,?)",owner,id,req.kind(),label(req.label()),"{}");
        return new Entry(id,0,req.kind(),label(req.label()),java.time.Instant.now().toString());
    }
    private long lock(String owner,UUID id){
        var rows=jdbc.query("SELECT revision FROM starcloset_work_draft WHERE owner=? AND id=? FOR UPDATE",(r,n)->r.getLong(1),owner,id);
        if(rows.isEmpty())throw missing();return rows.getFirst();
    }
    @PutMapping(value="/{id}/assets/{assetId}",consumes=MediaType.MULTIPART_FORM_DATA_VALUE)
    @Transactional
    @ResponseStatus(NO_CONTENT)
    public void upload(Principal p,@PathVariable UUID id,@PathVariable UUID assetId,@RequestPart("image") MultipartFile image) throws IOException{
        String owner=owner(p);lock(owner,id);
        if(image.isEmpty()||image.getSize()>5*1024*1024||!Set.of("image/jpeg","image/png").contains(Objects.toString(image.getContentType(),"")))
            throw new ResponseStatusException(BAD_REQUEST,"Choose JPEG or PNG under 5 MB");
        if(jdbc.queryForObject("SELECT count(*) FROM starcloset_work_draft_asset WHERE owner=? AND draft_id=? AND id=?",Long.class,owner,id,assetId)>0)return;
        if(jdbc.queryForObject("SELECT count(*) FROM starcloset_work_draft_asset WHERE owner=? AND draft_id=?",Long.class,owner,id)>=9)
            throw new ResponseStatusException(CONFLICT,"Too many pending draft photographs; resume the saved draft and try again.");
        byte[] bytes=image.getBytes();
        boolean jpeg=bytes.length>=3&&(bytes[0]&255)==255&&(bytes[1]&255)==216&&(bytes[2]&255)==255;
        boolean png=bytes.length>=8&&Arrays.equals(Arrays.copyOf(bytes,8),new byte[]{(byte)137,80,78,71,13,10,26,10});
        if(("image/jpeg".equals(image.getContentType())&&!jpeg)||("image/png".equals(image.getContentType())&&!png))throw new ResponseStatusException(BAD_REQUEST,"Invalid image format");
        jdbc.update("INSERT INTO starcloset_work_draft_asset(owner,draft_id,id,media_type,content) VALUES (?,?,?,?,?)",owner,id,assetId,image.getContentType(),bytes);
    }
    @GetMapping("/{id}/assets/{assetId}")
    public ResponseEntity<byte[]> asset(Principal p,@PathVariable UUID id,@PathVariable UUID assetId){
        var rows=jdbc.query("SELECT media_type,content FROM starcloset_work_draft_asset WHERE owner=? AND draft_id=? AND id=?",
            (r,n)->new Asset(r.getString(1),r.getBytes(2)),owner(p),id,assetId);
        if(rows.isEmpty())throw missing();var a=rows.getFirst();
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).contentType(MediaType.parseMediaType(a.mediaType())).header("X-Content-Type-Options","nosniff").body(a.bytes());
    }
    @PutMapping("/{id}")
    @Transactional
    public Entry save(Principal p,@PathVariable UUID id,@RequestBody Update req){
        String owner=owner(p);long current=lock(owner,id);
        if(current!=req.revision())throw conflict();
        if(req.payload()==null||req.payload().getBytes(java.nio.charset.StandardCharsets.UTF_8).length>4000000||req.assets()==null||req.assets().size()>3||req.assets().stream().anyMatch(Objects::isNull))
            throw new ResponseStatusException(BAD_REQUEST,"Draft exceeds recovery storage limits");
        var ids=new HashSet<>(req.assets());
        var present=jdbc.query("SELECT id FROM starcloset_work_draft_asset WHERE owner=? AND draft_id=?",(r,n)->r.getObject(1,UUID.class),owner,id);
        if(!present.containsAll(ids))throw new ResponseStatusException(CONFLICT,"Draft photograph upload is incomplete; retry autosave.");
        jdbc.update("UPDATE starcloset_work_draft SET revision=revision+1,label=?,payload=?,updated_at=now() WHERE owner=? AND id=?",label(req.label()),cleanPayload(req.payload()),owner,id);
        for(UUID asset:present)if(!ids.contains(asset))jdbc.update("DELETE FROM starcloset_work_draft_asset WHERE owner=? AND draft_id=? AND id=?",owner,id,asset);
        return jdbc.queryForObject("SELECT revision,kind,label,updated_at FROM starcloset_work_draft WHERE owner=? AND id=?",
            (r,n)->new Entry(id,r.getLong(1),r.getString(2),r.getString(3),r.getTimestamp(4).toInstant().toString()),owner,id);
    }
    @DeleteMapping("/{id}")
    @Transactional
    @ResponseStatus(NO_CONTENT)
    public void discard(Principal p,@PathVariable UUID id,@RequestParam long revision){
        String owner=owner(p);
        if(lock(owner,id)!=revision)throw conflict();
        jdbc.update("DELETE FROM starcloset_work_draft WHERE owner=? AND id=?",owner,id);
    }
}
