package RuyiBang.ottPlatform.starcloset;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;
import java.time.LocalDate;
import java.util.List;
import java.util.Map;
import static org.junit.jupiter.api.Assertions.*;
import static RuyiBang.ottPlatform.starcloset.StarClosetIngestionEnrichmentController.Enrichment;

class StarClosetEventResearchServiceTest {
    private final ObjectMapper mapper=new ObjectMapper();
    private static Enrichment original(String event,LocalDate date){
        return new Enrichment("key","Example Person",event,date,"UNCLASSIFIED","https://example.org/event",
            "Example Person attends an event","","","","","","EDITORIAL_REVIEW_REQUIRED",List.of());
    }
    @Test void acceptsOnlyQuotesFromSuppliedEvidence()throws Exception{
        var evidence=List.of(new StarClosetEventResearchService.Evidence(1,"Report","https://example.org/report",
            "Example Person attended the Example Awards on March 10, 2025."));
        String raw="""
            {"suggestions":[
                {"field":"eventName","value":"Example Awards","sourceId":1,"quote":"attended the Example Awards"},
                {"field":"eventDate","value":"2025-03-10","sourceId":1,"quote":"on March 10, 2025"},
                {"field":"location","value":"Paris","sourceId":1,"quote":"in Paris"},
                {"field":"seoTitle","value":"Example Awards","sourceId":9,"quote":"Example Awards"},
                {"field":"licenseHint","value":"free","sourceId":1,"quote":"Example Awards"}
            ]}
            """;
        var accepted=StarClosetEventResearchService.parseSuggestions(mapper,raw,evidence,original("",null));
        assertEquals(List.of("eventName","eventDate"),accepted.stream().map(StarClosetEventResearchService.Suggestion::field).toList());
        assertTrue(StarClosetEventResearchService.parseSuggestions(mapper,raw,evidence,original("Known event",LocalDate.of(2025,3,10))).isEmpty());
    }
    @Test void rejectsInvalidDatesAndUnrecognizedTypes()throws Exception{
        var evidence=List.of(new StarClosetEventResearchService.Evidence(1,"Report","https://example.org/report","Example Awards event report."));
        String raw="""
            {"suggestions":[{"field":"eventDate","value":"2025-02-30","sourceId":1,"quote":"Example Awards"},
            {"field":"eventType","value":"UNKNOWN","sourceId":1,"quote":"Example Awards"}]}
            """;
        assertTrue(StarClosetEventResearchService.parseSuggestions(mapper,raw,evidence,original("",null)).isEmpty());
    }
    @Test void deduplicatesAndRejectsUnsafeSourceLinks(){
        var results=List.of(Map.of("title","Report","url","https://example.org/story","description","Event report"),
            Map.of("title","Duplicate","url","https://example.org/story","description","Event report"),
            Map.of("title","Unsafe","url","javascript:alert(1)","description","Event report"));
        assertEquals(1,StarClosetEventResearchService.parseSearch(Map.of("web",Map.of("results",results)),null).size());
    }
}
