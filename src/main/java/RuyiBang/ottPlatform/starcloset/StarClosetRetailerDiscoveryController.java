package RuyiBang.ottPlatform.starcloset;

import RuyiBang.ottPlatform.ai.AiOrchestrationService;
import RuyiBang.ottPlatform.ai.AiProviderClient;

import io.swagger.v3.oas.annotations.security.SecurityRequirement;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.*;
import org.springframework.http.client.SimpleClientHttpRequestFactory;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.client.RestClientException;
import org.springframework.web.client.RestTemplate;
import org.springframework.web.server.ResponseStatusException;
import org.springframework.web.util.UriComponentsBuilder;

import java.net.URI;
import org.springframework.jdbc.core.JdbcTemplate;
import java.util.*;
import java.util.concurrent.Semaphore;

/** Opt-in text lookup for reviewed fashion detection results. Does not send photographs or publish matches. */
@RestController
@RequestMapping("/api/starcloset/manual/retailer-discovery")
@PreAuthorize("hasAuthority('ROLE_ADMIN')")
@SecurityRequirement(name = "bearerAuth")
public class StarClosetRetailerDiscoveryController {
    private final JdbcTemplate jdbc;
    private final AiOrchestrationService orchestration;
    private final Set<String> domains;
    private final AiProviderClient client;
    private final Semaphore slots = new Semaphore(1);

    public StarClosetRetailerDiscoveryController(
            JdbcTemplate jdbc,
            AiOrchestrationService orchestration,
            AiProviderClient client,
            @Value("${STAR_CLOSET_RETAILER_DOMAINS:net-a-porter.com,mrporter.com,farfetch.com,mytheresa.com,nordstrom.com,ssense.com,saksfifthavenue.com}") String allowedDomains) {
        this.jdbc = jdbc;
        this.orchestration = orchestration;
        this.domains = new LinkedHashSet<>();
        for (String domain : allowedDomains.split(",")) {
            String host = domain.strip().toLowerCase(Locale.ROOT);
            if (host.matches("[a-z0-9-]+(\\.[a-z0-9-]+)+")) domains.add(host);
        }
        this.client = client;
    }

    public record Lookup(@NotBlank @Size(max=150) String itemName,
                         @Size(max=100) String brand,
                         @Size(max=100) String color) {}
    public record Candidate(String title, String url, String retailer, String source, List<String> matchSignals) {
        public Candidate(String title,String url,String retailer){this(title,url,retailer,"SEARCH_RESULT",List.of());}
    }
    public record Result(List<Candidate> candidates) {}

    /** Preserve expected retailer availability/validation errors before the shared
     * catch-all advice can translate them to an unrelated HTTP 500. */
    @org.springframework.web.bind.annotation.ExceptionHandler(ResponseStatusException.class)
    public ResponseEntity<Map<String, String>> handleRetailerStatus(ResponseStatusException ex) {
        String message = ex.getReason() == null ? "Retailer discovery is unavailable." : ex.getReason();
        return ResponseEntity.status(ex.getStatusCode()).cacheControl(CacheControl.noStore())
                .body(Map.of("message", message));
    }

    @PostMapping(consumes = MediaType.APPLICATION_JSON_VALUE)
    public Result discover(@Valid @RequestBody Lookup lookup) {
        if (domains.isEmpty()) throw new ResponseStatusException(HttpStatus.SERVICE_UNAVAILABLE, "No approved retailer domains are configured.");
        if (!slots.tryAcquire()) throw new ResponseStatusException(HttpStatus.TOO_MANY_REQUESTS, "Retailer discovery is busy.");
        try {
            String terms = String.join(" ", clean(known(lookup.brand())), clean(known(lookup.color())), clean(lookup.itemName())).strip().replaceAll("\\s+", " ");
            if (terms.isBlank()) throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Enter a fashion item name.");
            // Reuse reviewed catalog data first; do not retain raw external
            // search results until provider storage rights have been confirmed.
            List<Candidate> local = catalogCandidates(lookup);
            if (!local.isEmpty()) return new Result(local);
            var routes = orchestration.routes(AiOrchestrationService.Capability.SEARCH);
            if (routes.isEmpty())
                throw new ResponseStatusException(HttpStatus.SERVICE_UNAVAILABLE, "No verified zero-cost search provider. Enter a retailer link manually.");
            String sites = String.join(" OR ", domains.stream().limit(8).map(host -> "site:" + host).toList());
            String query = terms.substring(0, Math.min(terms.length(), 170)) + " shop (" + sites + ")";
            Map<?,?> body = client.search(routes.getFirst(),query).orElseThrow(() ->
                new ResponseStatusException(HttpStatus.TOO_MANY_REQUESTS, "Free search allowance unavailable. Enter a retailer link manually."));
            return new Result(rankCandidates(body,domains,lookup,false));
        } catch (RestClientException ex) {
            throw new ResponseStatusException(HttpStatus.BAD_GATEWAY, "Retailer search provider is unavailable.");
        } finally {
            slots.release();
        }
    }

    public record LocalLookup(@NotBlank @Size(max=150) String itemName,
        @jakarta.validation.constraints.NotNull StarClosetManualController.Category category,
        @Size(max=100) String brand,@Size(max=100) String color) {}

    /** Reuse published catalog references only. No search route or provider is called. */
    @PostMapping(value="/catalog-only",consumes=MediaType.APPLICATION_JSON_VALUE)
    public ResponseEntity<Result> discoverLocal(@Valid @RequestBody LocalLookup lookup) {
        if(!slots.tryAcquire())throw new ResponseStatusException(HttpStatus.TOO_MANY_REQUESTS,"Retailer discovery is busy.");
        try{
            String brand=known(lookup.brand()),color=known(lookup.color());
            List<Map<String,Object>> rows=jdbc.queryForList("""
                SELECT DISTINCT i.item_name AS title,i.retailer_url AS url
                FROM starcloset_item_draft i JOIN starcloset_published_item p ON p.id=i.id
                WHERE lower(trim(i.item_name))=lower(trim(?)) AND i.category=?
                  AND (?='' OR lower(trim(i.brand))=lower(trim(?)))
                  AND (?='' OR lower(trim(i.color))=lower(trim(?)))
                  AND i.retailer_url IS NOT NULL AND i.match_type IN ('EXACT','SIMILAR')
                ORDER BY title,url LIMIT 15
                """,lookup.itemName(),lookup.category().name(),brand,brand,color,color);
            return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(
                new Result(localCandidates(rows,domains,brand,color)));
        }finally{slots.release();}
    }

    static List<Candidate> localCandidates(List<Map<String,Object>> rows,Set<String> allowed,String brand,String color){
        List<String> signals=new ArrayList<>(List.of("Previously published catalog reference","Saved item name and category match"));
        if(!known(brand).isBlank())signals.add("Saved brand matches");
        if(!known(color).isBlank())signals.add("Saved color matches");
        return collectCandidates(Map.of("web",Map.of("results",rows)),allowed).stream().limit(5)
            .map(c->new Candidate(c.title(),c.url(),c.retailer(),"REVIEWED_CATALOG",List.copyOf(signals))).toList();
    }

    private List<Candidate> catalogCandidates(Lookup lookup) {
        if (known(lookup.brand()).isBlank()) return List.of();
        String color = known(lookup.color());
        List<Map<String,Object>> rows = jdbc.queryForList("""
            SELECT DISTINCT i.item_name AS title, i.retailer_url AS url
            FROM starcloset_item_draft i JOIN starcloset_published_item p ON p.id=i.id
            WHERE lower(trim(i.item_name))=lower(trim(?)) AND lower(trim(i.brand))=lower(trim(?))
              AND (?='' OR lower(trim(i.color))=lower(trim(?)))
              AND i.retailer_url IS NOT NULL AND i.match_type IS NOT NULL
            ORDER BY title,url LIMIT 15
            """, lookup.itemName(), lookup.brand(), color, color);
        return rankCandidates(Map.of("web", Map.of("results", rows)), domains,lookup,true);
    }

    private static String clean(String value) {
        return value == null ? "" : value.replaceAll("[^\\p{L}\\p{N} .,'-]", " ").replaceAll("\\s+", " ").strip();
    }

    private static String known(String value){
        String trimmed=value==null?"":value.strip();
        return Set.of("","unknown","n/a","na","none","unbranded","not known","unspecified").contains(trimmed.toLowerCase(Locale.ROOT))?"":trimmed;
    }
    private static String normalizedWords(String value){
        return java.text.Normalizer.normalize(known(value),java.text.Normalizer.Form.NFKD)
            .replaceAll("\\p{M}+","").toLowerCase(Locale.ROOT).replaceAll("[^\\p{L}\\p{N}]+"," ").strip();
    }
    private static Set<String> words(String value){
        String normalized=normalizedWords(value);
        if(normalized.isBlank())return Set.of();
        Set<String> result=new LinkedHashSet<>(Arrays.asList(normalized.split(" +")));
        result.removeAll(Set.of("the","a","an","and","of","in","for","with","by","shop","women","men","womens","mens"));
        return result;
    }
    private static boolean phrase(String title,String expected){
        String value=normalizedWords(expected);
        return !value.isBlank()&&(" "+title+" ").contains(" "+value+" ");
    }
    private record Ranked(Candidate candidate,int score,int ordinal){}

    /** Compare candidate titles against reviewed metadata; ranking is NOT exact-product verification.
     * No new network calls, model inference, or raw search response storage.
     */
    static List<Candidate> rankCandidates(Map<?,?> body,Set<String> allowed,Lookup lookup,boolean reviewedCatalog){
        var results=collectCandidates(body,allowed);
        var itemWords=words(lookup.itemName());
        String brand=known(lookup.brand()),color=known(lookup.color());
        List<Ranked> ranked=new ArrayList<>();
        for(int i=0;i<results.size();i++){
            Candidate c=results.get(i);
            String title=normalizedWords(c.title());
            Set<String> titleWords=words(c.title());
            long overlap=itemWords.stream().filter(titleWords::contains).count();
            boolean item=phrase(title,lookup.itemName());
            boolean brandMatch=!brand.isBlank()&&(reviewedCatalog||phrase(title,brand));
            boolean colorMatch=!color.isBlank()&&(reviewedCatalog||phrase(title,color));
            int score=(item?40:0)+(itemWords.isEmpty()?0:(int)(30*overlap/itemWords.size()))+(brandMatch?30:0)+(colorMatch?15:0);
            List<String> signals=new ArrayList<>();
            if(reviewedCatalog){
                signals.add("Previously published catalog match");
                signals.add("Saved item name and brand match");
                if(colorMatch)signals.add("Saved color matches");
            }else{
                if(item)signals.add("Title includes item name");
                else if(overlap>0)signals.add("Title includes "+overlap+" of "+itemWords.size()+" item terms");
                if(brandMatch)signals.add("Title includes brand");
                if(colorMatch)signals.add("Title includes color");
                if(signals.isEmpty())signals.add("No reviewed metadata match in title");
            }
            ranked.add(new Ranked(new Candidate(c.title(),c.url(),c.retailer(),reviewedCatalog?"REVIEWED_CATALOG":"SEARCH_RESULT",List.copyOf(signals)),score,i));
        }
        return ranked.stream().sorted(Comparator.comparingInt(Ranked::score).reversed().thenComparingInt(Ranked::ordinal))
            .limit(5).map(Ranked::candidate).toList();
    }

    static List<Candidate> parseCandidates(Map<?,?> body, Set<String> allowed) {
        return collectCandidates(body,allowed).stream().limit(5).toList();
    }

    private static List<Candidate> collectCandidates(Map<?,?> body, Set<String> allowed) {
        if (body == null || !(body.get("web") instanceof Map<?,?> web)
                || !(web.get("results") instanceof List<?> results)) return List.of();
        List<Candidate> output = new ArrayList<>();
        Set<String> seen = new HashSet<>();
        for (Object raw : results) {
            if (!(raw instanceof Map<?,?> result) || !(result.get("url") instanceof String link)
                    || !(result.get("title") instanceof String title) || title.isBlank() || link.length() > 2048) continue;
            try {
                URI url = URI.create(link);
                String host = url.getHost();
                if (host == null || !"https".equalsIgnoreCase(url.getScheme()) || url.getRawUserInfo() != null
                        || url.getFragment() != null || (url.getPort() != -1 && url.getPort() != 443)
                        || url.getPath() == null || url.getPath().length() <= 1) continue;
                String normalized = host.toLowerCase(Locale.ROOT);
                if (allowed.stream().noneMatch(domain -> normalized.equals(domain) || normalized.endsWith("." + domain))) continue;
                String lowerPath = url.getPath().toLowerCase(Locale.ROOT);
                if (lowerPath.matches(".*/(search|login|signin|account|cart|checkout)(/.*)?")) continue;
                String canonical = url.toASCIIString();
                if (canonical.length() > 2048 || !seen.add(canonical)) continue;
                output.add(new Candidate(title.substring(0, Math.min(title.length(), 300)), canonical, normalized));
                if (output.size() == 15) break;
            } catch (IllegalArgumentException ignored) { /* malformed result */ }
        }
        return List.copyOf(output);
    }
}
