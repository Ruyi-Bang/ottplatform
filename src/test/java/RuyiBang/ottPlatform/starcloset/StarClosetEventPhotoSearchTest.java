package RuyiBang.ottPlatform.starcloset;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class StarClosetEventPhotoSearchTest {
    private final ObjectMapper mapper=new ObjectMapper();

    @Test void braveKeepsOriginalPhotoAndPageSeparate() throws Exception {
        var result=StarClosetEventDiscoveryController.parse(mapper.readTree("""
            {"results":[
              {"title":"Event photograph","url":"https://example.org/article","properties":{"url":"https://example.org/photo.jpg"},"thumbnail":{"src":"https://imgs.search.brave.com/example"}},
              {"title":"Invalid","url":"http://example.org/article","properties":{"url":"https://example.org/photo.jpg"}},
              {"title":"Duplicate","url":"https://example.org/article","properties":{"url":"https://example.org/photo.jpg"}}
            ]}
            """));
        assertEquals(1,result.size());
        assertEquals("https://example.org/article",result.getFirst().url());
        assertEquals("https://example.org/photo.jpg",result.getFirst().imageUrl());
        assertEquals("https://imgs.search.brave.com/example",result.getFirst().thumbnailUrl());
    }

    @Test void braveRejectsOffensiveFlagAndNonPublicUrl() throws Exception {
        assertTrue(StarClosetEventDiscoveryController.parse(mapper.readTree("""
            {"extra":{"might_be_offensive":true},"results":[{"title":"Result","url":"https://example.org/article","properties":{"url":"https://example.org/photo.jpg"}}]}
            """)).isEmpty());
        assertTrue(StarClosetEventDiscoveryController.parse(mapper.readTree("""
            {"results":[{"title":"Result","url":"https://example.internal/article","properties":{"url":"https://example.org/photo.jpg"}}]}
            """)).isEmpty());
    }

    @Test void deletionRequiresUnchangedWhollyPrivateDraft(){
        assertDoesNotThrow(()->StarClosetDraftController.requireDiscardable(3,3,0));
        assertDoesNotThrow(()->StarClosetDraftController.requireDiscardable(0,0,0));
        for(int expected:new int[]{-1,2,4}){
            var ex=assertThrows(org.springframework.web.server.ResponseStatusException.class,
                ()->StarClosetDraftController.requireDiscardable(expected,3,0));
            assertEquals(409,ex.getStatusCode().value());
        }
        var published=assertThrows(org.springframework.web.server.ResponseStatusException.class,
            ()->StarClosetDraftController.requireDiscardable(3,3,1));
        assertEquals(409,published.getStatusCode().value());
    }

    @Test void googleUsesOnlyFullyMatchingPhotoPages() throws Exception {
        var result=StarClosetPhotoEventSearchController.parseMatchingPages(mapper.readTree("""
            {"pagesWithMatchingImages":[
              {"url":"https://example.org/event","pageTitle":"Event source","fullMatchingImages":[{"url":"https://example.org/photo.jpg"}]},
              {"url":"https://example.org/similar","pageTitle":"Similar only","partialMatchingImages":[{"url":"https://example.org/other.jpg"}]},
              {"url":"https://example.org/event","pageTitle":"Duplicate","fullMatchingImages":[{"url":"https://example.org/photo.jpg"}]}
            ],"bestGuessLabels":[{"label":"Unverified person"}]}
            """));
        assertEquals(1,result.size());
        assertEquals("Event source",result.getFirst().title());
        assertEquals("https://example.org/event",result.getFirst().url());
    }
}
