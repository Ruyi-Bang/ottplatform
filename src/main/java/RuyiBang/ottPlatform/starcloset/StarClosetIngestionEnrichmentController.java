package RuyiBang.ottPlatform.starcloset;

import io.swagger.v3.oas.annotations.security.SecurityRequirement;
import org.springframework.http.CacheControl;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.server.ResponseStatusException;
import java.time.LocalDate;
import java.util.*;

/** Source-grounded enrichment is available even when all external AI providers are disabled. */
@RestController
@RequestMapping("/api/starcloset/manual/ingestion")
@PreAuthorize("hasAuthority('ROLE_ADMIN')")
@SecurityRequirement(name="bearerAuth")
public class StarClosetIngestionEnrichmentController {
    private final JdbcTemplate jdbc;
    private final StarClosetEventResearchService research;
    private final StarClosetEventResearchState researchState;
    private final java.util.concurrent.Semaphore researchSlots=new java.util.concurrent.Semaphore(1);
    public StarClosetIngestionEnrichmentController(JdbcTemplate jdbc,StarClosetEventResearchService research,StarClosetEventResearchState researchState){this.jdbc=jdbc;this.research=research;this.researchState=researchState;}
    public record Enrichment(String candidateKey,String celebrityName,String eventName,LocalDate eventDate,
        String eventType,String sourceUrl,String sourceTitle,String imageUrl,String photoCreditHint,
        String licenseHint,String licenseUrl,String rightsStatus,String status,List<String> missingFields) {}

    @GetMapping("/{key}/enrichment")
    public ResponseEntity<Enrichment> enrich(@PathVariable String key){
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(load(key));
    }
    public record ResearchStatus(boolean available,boolean providerEligible,String revision,String state,int attempts,
        boolean canStart,boolean canRetry,java.time.OffsetDateTime nextAllowedAt,java.time.OffsetDateTime finishedAt,Integer suggestionCount,
        boolean freeProviderEligible,boolean paidTestEligible){}
    @GetMapping("/{key}/research-status")
    public ResponseEntity<ResearchStatus> researchStatus(@PathVariable String key){
        boolean free=research.hasEligibleRoutes(),paid=research.paidTestEligible();
        var state=researchState.status(load(key),free||paid);
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(new ResearchStatus(state.available(),state.providerEligible(),
            state.revision(),state.state(),state.attempts(),state.canStart(),state.canRetry(),state.nextAllowedAt(),state.finishedAt(),state.suggestionCount(),free,paid));
    }
    public record ResearchRequest(boolean externalProcessingPermissionConfirmed,String sourceRevision,boolean retry,boolean paidTextTestConfirmed) {}
    @PostMapping("/{key}/research")
    public ResponseEntity<StarClosetEventResearchService.Research> research(@PathVariable String key,@RequestBody ResearchRequest request){
        if(!request.externalProcessingPermissionConfirmed())throw new ResponseStatusException(HttpStatus.BAD_REQUEST,"Confirm permission to send source metadata to configured research providers.");
        Enrichment original=load(key);
        if(!researchSlots.tryAcquire())throw new ResponseStatusException(HttpStatus.TOO_MANY_REQUESTS,"Event research is busy.");
        try{
            if(request.paidTextTestConfirmed()?!research.paidTestEligible():!research.hasEligibleRoutes())throw new ResponseStatusException(HttpStatus.SERVICE_UNAVAILABLE,"The selected research mode is unavailable. Refresh readiness or continue with source metadata.");
            UUID attempt=researchState.claim(original,request.sourceRevision(),request.retry());
            Integer suggestionCount=null;
            try{
                var result=research.research(original,request.paidTextTestConfirmed());
                suggestionCount=result.suggestions().size();
                return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(result);
            }finally{researchState.finish(original,attempt,suggestionCount);}
        }finally{researchSlots.release();}
    }
    private Enrichment load(String key){
        if(!key.matches("[a-f0-9]{64}"))throw new ResponseStatusException(HttpStatus.BAD_REQUEST,"Invalid candidate");
        var rows=jdbc.query("""
            SELECT candidate_key,celebrity_name,event_name,event_date,event_type,source_url,source_title,
              image_url,photo_credit_hint,license_hint,license_url,rights_status
            FROM starcloset_ingestion.candidate
            WHERE candidate_key=? AND review_status<>'REJECTED'
            """,(rs,n)->{
            String name=clean(rs.getString("celebrity_name"),150),event=clean(rs.getString("event_name"),250);
            LocalDate date=rs.getObject("event_date",LocalDate.class);
            String type=clean(rs.getString("event_type"),50);
            String credit=clean(rs.getString("photo_credit_hint"),300),license=clean(rs.getString("license_hint"),1000);
            String source=clean(rs.getString("source_url"),2048),image=clean(rs.getString("image_url"),2048);
            String licenseUrl=clean(rs.getString("license_url"),2048);
            List<String> missing=new ArrayList<>();
            if(name.isBlank())missing.add("Celebrity");
            if(event.isBlank())missing.add("Verified event name");
            if(date==null)missing.add("Verified event date");
            if(type.isBlank()||type.equals("UNCLASSIFIED"))missing.add("Event type");
            if(image.isBlank())missing.add("Source photograph");
            if(credit.isBlank())missing.add("Photo credit");
            if(license.isBlank()&&licenseUrl.isBlank())missing.add("License evidence");
            // Do not substitute publication date for an event date or grant rights.
            return new Enrichment(key,name,event,date,type,source,clean(rs.getString("source_title"),500),
                image,credit,license,licenseUrl,clean(rs.getString("rights_status"),100),
                "EDITORIAL_REVIEW_REQUIRED",List.copyOf(missing));
            },key);
        if(rows.isEmpty())throw new ResponseStatusException(HttpStatus.NOT_FOUND,"Candidate unavailable");
        return rows.getFirst();
    }

    private static String clean(String value,int max){
        if(value==null)return "";
        String s=value.strip();
        return s.substring(0,Math.min(max,s.length()));
    }
}
