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
import java.util.*;
import java.util.concurrent.Semaphore;

/** Opt-in text lookup for reviewed fashion detection results. Does not send photographs or publish matches. */
@RestController
@RequestMapping("/api/starcloset/manual/retailer-discovery")
@PreAuthorize("hasAuthority('ROLE_ADMIN')")
@SecurityRequirement(name = "bearerAuth")
public class StarClosetRetailerDiscoveryController {
    private final String apiKey;
    private final Set<String> domains;
    private final RestTemplate client;
    private final Semaphore slots = new Semaphore(1);

    public StarClosetRetailerDiscoveryController(
            @Value("${STAR_CLOSET_BRAVE_SEARCH_API_KEY:}") String apiKey,
            @Value("${STAR_CLOSET_RETAILER_DOMAINS:net-a-porter.com,mrporter.com,farfetch.com,mytheresa.com,nordstrom.com,ssense.com,saksfifthavenue.com}") String allowedDomains) {
        this.apiKey = apiKey.strip();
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
        if (apiKey.isBlank() || domains.isEmpty())
            throw new ResponseStatusException(HttpStatus.SERVICE_UNAVAILABLE, "Retailer discovery is not configured.");
        if (!slots.tryAcquire())
            throw new ResponseStatusException(HttpStatus.TOO_MANY_REQUESTS, "Retailer discovery is busy.");
        try {
            String terms = String.join(" ", clean(lookup.brand()), clean(lookup.color()), clean(lookup.itemName())).strip();
            if (terms.isBlank()) throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Enter a fashion item name.");
            // Only approved retailer hosts are eligible; provider results remain unverified suggestions.
            String sites = String.join(" OR ", domains.stream().limit(8).map(host -> "site:" + host).toList());
            String query = terms.substring(0, Math.min(terms.length(), 170)) + " shop (" + sites + ")";
            URI uri = UriComponentsBuilder.fromUriString("https://api.search.brave.com/res/v1/web/search")
                    .queryParam("q", "{query}").queryParam("count", 15).queryParam("safesearch", "strict")
                    .encode().buildAndExpand(query).toUri();
            HttpHeaders headers = new HttpHeaders();
            headers.setAccept(List.of(MediaType.APPLICATION_JSON));
            headers.set("X-Subscription-Token", apiKey);
            Map<?,?> body = client.exchange(uri, HttpMethod.GET, new HttpEntity<Void>(headers), Map.class).getBody();
            return new Result(parseCandidates(body, domains));
        } catch (RestClientException ex) {
            // Do not surface provider errors, credentials, or request headers.
            throw new ResponseStatusException(HttpStatus.BAD_GATEWAY, "Retailer search provider is unavailable.");
        } finally {
            slots.release();
        }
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
