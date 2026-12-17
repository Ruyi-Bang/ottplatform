package RuyiBang.ottPlatform.starcloset;

import org.junit.jupiter.api.Test;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.util.List;
import static org.junit.jupiter.api.Assertions.*;

class StarClosetIngestionQualityTest {
    @Test void identifiesMissingSourceMetadata(){
        var quality=StarClosetIngestionController.quality(" ",null,"UNCLASSIFIED",null);
        assertEquals(0,quality.presentFields());
        assertEquals(4,quality.totalFields());
        assertEquals(List.of("Event name","Event date","Event type","Photo source"),quality.missingFields());
    }
    @Test void completeMetadataIsOnlyFieldPresence(){
        var quality=StarClosetIngestionController.quality("Event",LocalDate.of(2025,1,1),"AWARDS","https://example.com/photo.jpg");
        assertEquals(4,quality.presentFields());
        assertTrue(quality.missingFields().isEmpty());
    }
    @Test void futureDatesAndInvalidTypesRequireReview(){
        var quality=StarClosetIngestionController.quality("Event",LocalDate.now(ZoneOffset.UTC).plusDays(1),"INVALID","https://example.com/photo.jpg");
        assertEquals(2,quality.presentFields());
        assertEquals(List.of("Event date","Event type"),quality.missingFields());
    }
}
