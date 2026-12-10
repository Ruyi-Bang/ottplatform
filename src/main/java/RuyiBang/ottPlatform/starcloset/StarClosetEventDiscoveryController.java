package RuyiBang.ottPlatform.starcloset;

import RuyiBang.ottPlatform.ai.AiOrchestrationService;
import RuyiBang.ottPlatform.ai.AiProviderClient;
import com.fasterxml.jackson.databind.JsonNode;
import org.springframework.http.*;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.*;
import java.util.*;
import java.util.concurrent.Semaphore;
import static RuyiBang.ottPlatform.ai.AiOrchestrationService.Capability;
import static RuyiBang.ottPlatform.starcloset.StarClosetManualController.validateHttps;

/** Bounded discovery, not photo licensing, identity recognition or automatic publication. */
@RestController
@RequestMapping("/api/starcloset/manual/event-discovery")
@PreAuthorize("hasAuthority('ROLE_ADMIN')")
public class StarClosetEventDiscoveryController {
    private final AiOrchestrationService orchestration;
    private final AiProviderClient client;
    private final Semaphore slots=new Semaphore(1);
    public StarClosetEventDiscoveryController(AiOrchestrationService orchestration,AiProviderClient client){
        this.orchestration=orchestration;this.client=client;
    }
    public record Query(String celebrity) {}
    public record Source(String title,String url,String imageUrl,String thumbnailUrl) {}
    public record Result(String status,List<Source> sources) {}
    @PostMapping(consumes=MediaType.APPLICATION_JSON_VALUE)
    public ResponseEntity<Result> discover(@RequestBody Query request){
        String name=request==null||request.celebrity()==null?"":request.celebrity().strip();
        if(name.isBlank()||name.length()>150||name.codePoints().anyMatch(Character::isISOControl))return result("NAME_REQUIRED",List.of());
        var routes=orchestration.routes(Capability.SEARCH);
        if(routes.isEmpty())return result("NO_ELIGIBLE_PROVIDER",List.of());
        if(!slots.tryAcquire())return result("BUSY",List.of());
        try{
            // Image search has no reliable event-date freshness filter. Never label results recent without evidence.
            var response=client.eventImages(routes.getFirst(),name+" latest public appearance event fashion");
            if(response.isEmpty())return result("QUOTA_OR_RESPONSE_UNAVAILABLE",List.of());
            var sources=parse(response.get());
            return result(sources.isEmpty()?"NO_MATCHING_PAGES":"REVIEW_REQUIRED",sources);
        }catch(RuntimeException ex){return result("PROVIDER_UNAVAILABLE",List.of());}
        finally{slots.release();}
    }
    static List<Source> parse(JsonNode root){
        List<Source> out=new ArrayList<>();Set<String> seen=new HashSet<>();
        if(root==null||root.path("extra").path("might_be_offensive").asBoolean(false))return List.of();
        for(var row:root.path("results")){
            String page=safe(row.path("url").asText("")),image=safe(row.path("properties").path("url").asText(""));
            String thumb=safe(row.path("thumbnail").path("src").asText(""));
            String title=row.path("title").asText("").replaceAll("<[^>]*>"," ").replaceAll("[\\p{Cntrl}]"," ").strip();
            if(page.isEmpty()||image.isEmpty()||title.isEmpty()||!seen.add(page+"\n"+image))continue;
            out.add(new Source(title.substring(0,Math.min(500,title.length())),page,image,thumb));
            if(out.size()==12)break;
        }
        return List.copyOf(out);
    }
    static String safe(String value){
        try{return validateHttps(value).toASCIIString();}catch(RuntimeException ex){return "";}
    }
    private static ResponseEntity<Result> result(String status,List<Source> sources){
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(new Result(status,sources));
    }
}
