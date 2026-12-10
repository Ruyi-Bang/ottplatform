package RuyiBang.ottPlatform.starcloset;

import org.junit.jupiter.api.Test;
import java.time.LocalDate;
import java.util.List;
import static org.junit.jupiter.api.Assertions.*;
import static RuyiBang.ottPlatform.starcloset.StarClosetIngestionEnrichmentController.Enrichment;

class StarClosetEventResearchStateTest {
    private Enrichment source(String event, String title){
        return new Enrichment("a".repeat(64),"Subject",event,LocalDate.of(2025,1,1),"AWARDS",
            "https://example.com/source",title,"https://example.com/photo.jpg","Credit","License hint",
            "https://example.com/license","UNVERIFIED","EDITORIAL_REVIEW_REQUIRED",List.of());
    }
    @Test void unchangedSourceHasStableRevision(){
        var first=StarClosetEventResearchState.revision(source("Event","Title"));
        assertTrue(first.matches("[a-f0-9]{64}"));
        assertEquals(first,StarClosetEventResearchState.revision(source("Event","Title")));
    }
    @Test void sourceChangesProduceDistinctRevisions(){
        assertNotEquals(StarClosetEventResearchState.revision(source("Event","Title")),
            StarClosetEventResearchState.revision(source("Updated Event","Title")));
        assertNotEquals(StarClosetEventResearchState.revision(source("Event","Title")),
            StarClosetEventResearchState.revision(source("Event","Updated Title")));
    }
}
