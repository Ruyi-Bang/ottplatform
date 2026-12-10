package RuyiBang.ottPlatform.starcloset;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;
import java.time.*;
import static org.junit.jupiter.api.Assertions.*;

class StarClosetSearchPerformanceTest {
    private final ObjectMapper json=new ObjectMapper();
    private final LocalDate end=LocalDate.of(2026,12,6),start=end.minusDays(27);
    private final Instant checked=Instant.parse("2026-12-10T02:00:00Z");
    @Test void aggregatesCountsAndWeightsPositionByImpressions() throws Exception{
        var report=StarClosetSearchPerformanceController.parse(json.readTree("""
            {"rows":[{"keys":["2026-12-05"],"clicks":2,"impressions":10,"position":5},
            {"keys":["2026-12-04"],"clicks":9,"impressions":90,"position":10}]}
            """),start,end,checked);
        assertEquals("AVAILABLE",report.status());
        assertEquals(11L,report.clicks());
        assertEquals(100L,report.impressions());
        assertEquals(.11,report.ctr(),.00001);
        assertEquals(9.5,report.position(),.00001);
        assertEquals("2026-12-04",report.days().getFirst().date());
    }
    @Test void absentRowsAreNotFabricatedZeros() throws Exception{
        var report=StarClosetSearchPerformanceController.parse(json.readTree("{}"),start,end,checked);
        assertEquals("NO_DATA",report.status());
        assertNull(report.clicks());
        assertTrue(report.days().isEmpty());
    }
    @Test void rejectsInvalidDatesAndCounts() throws Exception{
        var invalid=json.readTree("""
            {"rows":[{"keys":["2026-12-07"],"clicks":1,"impressions":10,"position":2}]}
            """);
        assertThrows(IllegalArgumentException.class,()->StarClosetSearchPerformanceController.parse(invalid,start,end,checked));
        var badCount=json.readTree("""
            {"rows":[{"keys":["2026-12-05"],"clicks":11,"impressions":10,"position":2}]}
            """);
        assertThrows(IllegalArgumentException.class,()->StarClosetSearchPerformanceController.parse(badCount,start,end,checked));
    }
}
