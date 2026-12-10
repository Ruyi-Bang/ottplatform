package RuyiBang.ottPlatform.starcloset;

import org.junit.jupiter.api.Test;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.util.List;
import static org.junit.jupiter.api.Assertions.*;

class StarClosetIngestionQualityTest {
    @Test void identifiesMissingSourceMetadata(){
        var quality=StarClosetIngestionController.quality(" ",null,"UNCLASSIFIED",null,"",null);
        assertEquals(0,quality.presentFields());
        assertEquals(6,quality.totalFields());
        assertEquals(List.of("Event name","Event date","Event type","Photo source","Photo credit","License hint"),quality.missingFields());
    }
    @Test void completeMetadataIsOnlyFieldPresence(){
        var quality=StarClosetIngestionController.quality("Event",LocalDate.of(2025,1,1),"AWARDS","https://example.com/photo.jpg","Photographer","License requires review");
        assertEquals(6,quality.presentFields());
        assertTrue(quality.missingFields().isEmpty());
    }
    @Test void futureDatesAndInvalidTypesRequireReview(){
        var quality=StarClosetIngestionController.quality("Event",LocalDate.now(ZoneOffset.UTC).plusDays(1),"INVALID","https://example.com/photo.jpg","Credit","License");
        assertEquals(4,quality.presentFields());
        assertEquals(List.of("Event date","Event type"),quality.missingFields());
    }
}
