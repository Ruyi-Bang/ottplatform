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

    @Test void inspectionAcceptsOnlyPublicCanonicalPaths(){
        for(String path:new String[]{"/catalog","/about","/celebrity/example","/celebrity/example/event/awards/brand/example/item/dress"})
            assertTrue(StarClosetSearchPerformanceController.validInspectionPath(path),path);
        for(String path:new String[]{"https://other.example/catalog","//other.example","/admin","/catalog?x=1","/catalog/","/celebrity/../admin","/celebrity/a%2fb","/celebrity/a#x","/celebrity/"+"a".repeat(513)})
            assertFalse(StarClosetSearchPerformanceController.validInspectionPath(path),path);
    }
    @Test void inspectionPreservesGoogleStatusAndMissingFields() throws Exception{
        var report=StarClosetSearchPerformanceController.parseInspection(json.readTree("""
            {"inspectionResult":{"indexStatusResult":{"verdict":"PASS","coverageState":"Submitted and indexed","indexingState":"INDEXING_ALLOWED","googleCanonical":"https://starcloset.online/catalog"}}}
            """),"/catalog",checked);
        assertEquals("AVAILABLE",report.status());
        assertEquals("PASS",report.verdict());
        assertEquals("sc-domain:starcloset.online",report.property());
        assertEquals("https://starcloset.online/catalog",report.googleCanonical());
        assertNull(report.lastCrawlTime());
        var empty=StarClosetSearchPerformanceController.parseInspection(json.readTree("{\"inspectionResult\":{}}"),"/catalog",checked);
        assertEquals("NO_DATA",empty.status());
        assertNull(empty.verdict());
    }
    @Test void inspectionRejectsMalformedProviderData() throws Exception{
        var missing=json.readTree("{}");
        assertThrows(IllegalArgumentException.class,()->StarClosetSearchPerformanceController.parseInspection(missing,"/catalog",checked));
        var bad=json.readTree("{\"inspectionResult\":{\"indexStatusResult\":{\"verdict\":true}}}");
        assertThrows(IllegalArgumentException.class,()->StarClosetSearchPerformanceController.parseInspection(bad,"/catalog",checked));
    }
}
