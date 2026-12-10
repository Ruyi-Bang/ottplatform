package RuyiBang.ottPlatform.starcloset;

import org.junit.jupiter.api.Test;
import java.util.*;
import static org.junit.jupiter.api.Assertions.*;

class StarClosetRetailerRankingTest {
    private static final Set<String> ALLOWED=Set.of("example.com");
    private static Map<String,String> row(String title,String path){return Map.of("title",title,"url","https://example.com/"+path);}
    private static Map<String,Object> body(List<Map<String,String>> rows){return Map.of("web",Map.of("results",rows));}
    @Test void expectedRetailerAvailabilityErrorsKeepTheirHttpStatusAndMessage(){
        var controller=new StarClosetRetailerDiscoveryController(null,null,null,"example.com");
        for(var status:List.of(org.springframework.http.HttpStatus.SERVICE_UNAVAILABLE,
                org.springframework.http.HttpStatus.TOO_MANY_REQUESTS,
                org.springframework.http.HttpStatus.BAD_GATEWAY,
                org.springframework.http.HttpStatus.BAD_REQUEST)){
            var response=controller.handleRetailerStatus(new org.springframework.web.server.ResponseStatusException(
                    status,"Retailer lookup unavailable."));
            assertEquals(status,response.getStatusCode());
            assertEquals(Map.of("message","Retailer lookup unavailable."),response.getBody());
            assertEquals("no-store",response.getHeaders().getCacheControl());
        }
    }
    @Test void ranksAllFifteenBeforeSelectingFive(){
        List<Map<String,String>> results=new ArrayList<>();
        for(int i=0;i<10;i++)results.add(row("Generic accessories","product-"+i));
        results.add(row("Acme Navy Silk Shirt","shirt"));
        var ranked=StarClosetRetailerDiscoveryController.rankCandidates(body(results),ALLOWED,
            new StarClosetRetailerDiscoveryController.Lookup("Silk Shirt","Acme","Navy"),false);
        assertEquals(5,ranked.size());
        assertEquals("https://example.com/shirt",ranked.getFirst().url());
        assertEquals("SEARCH_RESULT",ranked.getFirst().source());
        assertTrue(ranked.getFirst().matchSignals().contains("Title includes brand"));
        assertTrue(ranked.getFirst().matchSignals().contains("Title includes color"));
    }
    @Test void wholeWordAndUnknownBrandAreNotFalseMatchSignals(){
        var ranked=StarClosetRetailerDiscoveryController.rankCandidates(body(List.of(row("Blackbird shirt Unknown","shirt"))),ALLOWED,
            new StarClosetRetailerDiscoveryController.Lookup("shirt","Unknown","Black"),false);
        assertEquals(List.of("Title includes item name"),ranked.getFirst().matchSignals());
    }
    @Test void excludesInvalidHostsAndDuplicates(){
        var ranked=StarClosetRetailerDiscoveryController.rankCandidates(body(List.of(
            row("Shirt","shirt"),row("Duplicate","shirt"),Map.of("title","Acme Navy Silk Shirt","url","https://example.com.evil.org/shirt"),
            Map.of("title","Insecure","url","http://example.com/shirt"))),ALLOWED,
            new StarClosetRetailerDiscoveryController.Lookup("shirt","Acme","Navy"),false);
        assertEquals(1,ranked.size());
    }
    @Test void reusedCatalogSignalsAreDistinguishedFromTitleMatches(){
        var ranked=StarClosetRetailerDiscoveryController.rankCandidates(body(List.of(row("shirt","shirt"))),ALLOWED,
            new StarClosetRetailerDiscoveryController.Lookup("shirt","Acme","Navy"),true);
        assertEquals("REVIEWED_CATALOG",ranked.getFirst().source());
        assertTrue(ranked.getFirst().matchSignals().contains("Saved item name and brand match"));
        assertTrue(ranked.getFirst().matchSignals().contains("Saved color matches"));
    }
    @Test void localReferencesNeverClaimUnknownBrandOrExactMatch(){
        List<Map<String,Object>> rows=List.of(Map.of("title","Dress","url","https://example.com/dress"),
            Map.of("title","Dress","url","https://unapproved.example/dress"));
        var candidates=StarClosetRetailerDiscoveryController.localCandidates(rows,ALLOWED,"Unknown","");
        assertEquals(1,candidates.size());
        assertEquals("REVIEWED_CATALOG",candidates.getFirst().source());
        assertEquals(List.of("Previously published catalog reference","Saved item name and category match"),candidates.getFirst().matchSignals());
        assertTrue(StarClosetRetailerDiscoveryController.localCandidates(rows,ALLOWED,"Acme","Red").getFirst().matchSignals().contains("Saved brand matches"));
    }
}
