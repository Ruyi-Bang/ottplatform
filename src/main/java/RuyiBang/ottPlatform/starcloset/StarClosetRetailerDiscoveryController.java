package RuyiBang.ottPlatform.starcloset;

import RuyiBang.ottPlatform.ai.AiOrchestrationService;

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
    private final RestTemplate client;
    private final Semaphore slots = new Semaphore(1);

    public StarClosetRetailerDiscoveryController(
            JdbcTemplate jdbc,
            AiOrchestrationService orchestration,
            @Value("${STAR_CLOSET_RETAILER_DOMAINS:net-a-porter.com,mrporter.com,farfetch.com,mytheresa.com,nordstrom.com,ssense.com,saksfifthavenue.com}") String allowedDomains) {
        this.jdbc = jdbc;
        this.orchestration = orchestration;
        this.domains = new LinkedHashSet<>();
        for (String domain : allowedDomains.split(",")) {
            String host = domain.strip().toLowerCase(Locale.ROOT);
            if (host.matches("[a-z0-9-]+(\\.[a-z0-9-]+)+")) domains.add(host);
        }
        var factory = new SimpleClientHttpRequestFactory() {
            @Override protected void prepareConnection(java.net.HttpURLConnection connection, String method) throws java.io.IOException {
                super.prepareConnection(connection, method);
                connection.setInstanceFollowRedirects(false);
            }
        };
        factory.setConnectTimeout(4000);
        factory.setReadTimeout(8000);
        this.client = new RestTemplate(factory);
    }

    public record Lookup(@NotBlank @Size(max=150) String itemName,
                         @Size(max=100) String brand,
                         @Size(max=100) String color) {}
    public record Candidate(String title, String url, String retailer) {}
    public record Result(List<Candidate> candidates) {}

    @PostMapping(consumes = MediaType.APPLICATION_JSON_VALUE)
    public Result discover(@Valid @RequestBody Lookup lookup) {
        if (domains.isEmpty()) throw new ResponseStatusException(HttpStatus.SERVICE_UNAVAILABLE, "No approved retailer domains are configured.");
        if (!slots.tryAcquire()) throw new ResponseStatusException(HttpStatus.TOO_MANY_REQUESTS, "Retailer discovery is busy.");
        try {
            String terms = String.join(" ", clean(lookup.brand()), clean(lookup.color()), clean(lookup.itemName())).strip().replaceAll("\\s+", " ");
            if (terms.isBlank()) throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Enter a fashion item name.");
            // Reuse reviewed catalog data first; do not retain raw external
            // search results until provider storage rights have been confirmed.
            List<Candidate> local = catalogCandidates(lookup);
            if (!local.isEmpty()) return new Result(local);
            var routes = orchestration.routes(AiOrchestrationService.Capability.SEARCH);
            if (routes.isEmpty())
                throw new ResponseStatusException(HttpStatus.SERVICE_UNAVAILABLE, "No verified zero-cost search provider. Enter a retailer link manually.");
            if (!orchestration.reserve(routes.getFirst()))
                throw new ResponseStatusException(HttpStatus.TOO_MANY_REQUESTS, "Free search allowance unavailable. Enter a retailer link manually.");
            String sites = String.join(" OR ", domains.stream().limit(8).map(host -> "site:" + host).toList());
            String query = terms.substring(0, Math.min(terms.length(), 170)) + " shop (" + sites + ")";
            URI uri = UriComponentsBuilder.fromUriString("https://api.search.brave.com/res/v1/web/search")
                    .queryParam("q", "{query}").queryParam("count", 15).queryParam("safesearch", "strict")
                    .encode().buildAndExpand(query).toUri();
            HttpHeaders headers = new HttpHeaders();
            headers.setAccept(List.of(MediaType.APPLICATION_JSON));
            headers.set("X-Subscription-Token", orchestration.credential(AiOrchestrationService.Provider.BRAVE));
            Map<?,?> body = client.exchange(uri, HttpMethod.GET, new HttpEntity<Void>(headers), Map.class).getBody();
            return new Result(parseCandidates(body, domains));
        } catch (RestClientException ex) {
            throw new ResponseStatusException(HttpStatus.BAD_GATEWAY, "Retailer search provider is unavailable.");
        } finally {
            slots.release();
        }
    }

    private List<Candidate> catalogCandidates(Lookup lookup) {
        if (lookup.brand() == null || lookup.brand().isBlank()) return List.of();
        String color = lookup.color() == null ? "" : lookup.color().strip();
        List<Map<String,Object>> rows = jdbc.queryForList("""
            SELECT DISTINCT i.item_name AS title, i.retailer_url AS url
            FROM starcloset_item_draft i JOIN starcloset_published_item p ON p.id=i.id
            WHERE lower(trim(i.item_name))=lower(trim(?)) AND lower(trim(i.brand))=lower(trim(?))
              AND (?='' OR lower(trim(i.color))=lower(trim(?)))
              AND i.retailer_url IS NOT NULL AND i.match_type IS NOT NULL
            LIMIT 15
            """, lookup.itemName(), lookup.brand(), color, color);
        return parseCandidates(Map.of("web", Map.of("results", rows)), domains);
    }

    private static String clean(String value) {
        return value == null ? "" : value.replaceAll("[^\\p{L}\\p{N} .,'-]", " ").replaceAll("\\s+", " ").strip();
    }

    static List<Candidate> parseCandidates(Map<?,?> body, Set<String> allowed) {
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
                if (output.size() == 5) break;
            } catch (IllegalArgumentException ignored) { /* malformed result */ }
        }
        return List.copyOf(output);
    }
}
