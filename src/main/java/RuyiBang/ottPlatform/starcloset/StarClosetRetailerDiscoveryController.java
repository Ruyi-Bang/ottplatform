package RuyiBang.ottPlatform.starcloset;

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
import java.time.*;
import org.springframework.jdbc.core.JdbcTemplate;
import java.util.*;
import java.util.concurrent.Semaphore;

/** Opt-in text lookup for reviewed fashion detection results. Does not send photographs or publish matches. */
@RestController
@RequestMapping("/api/starcloset/manual/retailer-discovery")
@PreAuthorize("hasAuthority('ROLE_ADMIN')")
@SecurityRequirement(name = "bearerAuth")
public class StarClosetRetailerDiscoveryController {
    private final String apiKey;
    private final String googleKey, googleCx;
    private final JdbcTemplate jdbc;
    private final int dailyLimit;
    private LocalDate quotaDay = LocalDate.now(ZoneOffset.UTC);
    private int callsToday;
    private record Cached(Result result, Instant expires) {}
    // Access is serialized by slots. Bounded, short-lived, process-local cache.
    private final Map<String,Cached> cache = new LinkedHashMap<>(64, .75f, true);
    private final Set<String> domains;
    private final RestTemplate client;
    private final Semaphore slots = new Semaphore(1);

    public StarClosetRetailerDiscoveryController(
            JdbcTemplate jdbc,
            @Value("${STAR_CLOSET_BRAVE_SEARCH_API_KEY:}") String apiKey,
            @Value("${STAR_CLOSET_GOOGLE_SEARCH_API_KEY:}") String googleKey,
            @Value("${STAR_CLOSET_GOOGLE_SEARCH_ENGINE_ID:}") String googleCx,
            @Value("${STAR_CLOSET_RETAILER_DAILY_REQUEST_LIMIT:30}") int dailyLimit,
            @Value("${STAR_CLOSET_RETAILER_DOMAINS:net-a-porter.com,mrporter.com,farfetch.com,mytheresa.com,nordstrom.com,ssense.com,saksfifthavenue.com}") String allowedDomains) {
        this.apiKey = apiKey.strip();
        this.googleKey = googleKey.strip();
        this.googleCx = googleCx.strip();
        this.jdbc = jdbc;
        this.dailyLimit = Math.max(0, dailyLimit);
        this.domains = new LinkedHashSet<>();
        for (String domain : allowedDomains.split(",")) {
            String host = domain.strip().toLowerCase(Locale.ROOT);
            if (host.matches("[a-z0-9-]+(\\.[a-z0-9-]+)+")) domains.add(host);
        }
        var factory = new SimpleClientHttpRequestFactory();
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
            String key = terms.toLowerCase(Locale.ROOT);
            Cached prior = cache.get(key);
            if (prior != null && prior.expires().isAfter(Instant.now())) return prior.result();
            // A previously reviewed, currently published link is a suggestion only.
            // Require brand and item-name equality; never reuse generic detections as exact matches.
            List<Candidate> local = catalogCandidates(lookup);
            if (!local.isEmpty()) return remember(key, local);
            if (apiKey.isBlank() && (googleKey.isBlank() || googleCx.isBlank()))
                throw new ResponseStatusException(HttpStatus.SERVICE_UNAVAILABLE, "External retailer search is not configured.");
            String sites = String.join(" OR ", domains.stream().limit(8).map(host -> "site:" + host).toList());
            String query = terms.substring(0, Math.min(terms.length(), 170)) + " shop (" + sites + ")";
            boolean completed = false;
            // Existing eligible Google Custom Search account, if configured, is tried first.
            // A paid fallback is called only when the first provider yields no eligible URLs or fails.
            if (!googleKey.isBlank() && !googleCx.isBlank() && remaining()) {
                reserve();
                try {
                    URI uri = UriComponentsBuilder.fromUriString("https://www.googleapis.com/customsearch/v1")
                        .queryParam("key", "{key}").queryParam("cx", "{cx}").queryParam("q", "{query}")
                        .queryParam("num", 10).queryParam("safe", "active").encode()
                        .buildAndExpand(googleKey, googleCx, query).toUri();
                    Map<?,?> body = client.getForObject(uri, Map.class);
                    List<Candidate> results = parseGoogle(body, domains);
                    completed = true;
                    if (!results.isEmpty()) return remember(key, results);
                } catch (RestClientException ignored) { /* do not log credential-bearing URI */ }
            }
            if (!apiKey.isBlank() && remaining()) {
                reserve();
                try {
                    URI uri = UriComponentsBuilder.fromUriString("https://api.search.brave.com/res/v1/web/search")
                            .queryParam("q", "{query}").queryParam("count", 15).queryParam("safesearch", "strict")
                            .encode().buildAndExpand(query).toUri();
                    HttpHeaders headers = new HttpHeaders();
                    headers.setAccept(List.of(MediaType.APPLICATION_JSON));
                    headers.set("X-Subscription-Token", apiKey);
                    Map<?,?> body = client.exchange(uri, HttpMethod.GET, new HttpEntity<Void>(headers), Map.class).getBody();
                    return remember(key, parseCandidates(body, domains));
                } catch (RestClientException ignored) { /* no credential-bearing diagnostics */ }
            }
            if (completed) return remember(key, List.of());
            if (!remaining()) throw new ResponseStatusException(HttpStatus.TOO_MANY_REQUESTS, "Retailer search daily request limit reached.");
            throw new ResponseStatusException(HttpStatus.BAD_GATEWAY, "Retailer search provider is unavailable.");
        } finally {
            slots.release();
        }
    }

    private boolean remaining() {
        LocalDate today = LocalDate.now(ZoneOffset.UTC);
        if (!today.equals(quotaDay)) { quotaDay = today; callsToday = 0; }
        return callsToday < dailyLimit;
    }
    private void reserve() { callsToday++; }

    private Result remember(String key, List<Candidate> results) {
        Result result = new Result(List.copyOf(results));
        cache.put(key, new Cached(result, Instant.now().plus(results.isEmpty() ? Duration.ofMinutes(10) : Duration.ofHours(6))));
        while (cache.size() > 256) cache.remove(cache.keySet().iterator().next());
        return result;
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

    static List<Candidate> parseGoogle(Map<?,?> body, Set<String> allowed) {
        if (body == null || !(body.get("items") instanceof List<?> items)) return List.of();
        List<Map<String,Object>> normalized = new ArrayList<>();
        for (Object raw : items) {
            if (raw instanceof Map<?,?> item && item.get("title") instanceof String title && item.get("link") instanceof String url)
                normalized.add(Map.of("title", title, "url", url));
        }
        return parseCandidates(Map.of("web", Map.of("results", normalized)), allowed);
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
