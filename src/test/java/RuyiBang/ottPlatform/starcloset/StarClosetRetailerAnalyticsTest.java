package RuyiBang.ottPlatform.starcloset;

import java.time.Instant;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class StarClosetRetailerAnalyticsTest {
    @Test void rejectsExternalOriginsAndPrivacySignals(){
        assertTrue(StarClosetRetailerAnalyticsController.allowedOrigin("https://starcloset.online"));
        assertFalse(StarClosetRetailerAnalyticsController.allowedOrigin("https://starcloset.online.example.com"));
        assertFalse(StarClosetRetailerAnalyticsController.allowedOrigin(null));
        assertFalse(StarClosetRetailerAnalyticsController.allowsPrivacy("1",null));
        assertFalse(StarClosetRetailerAnalyticsController.allowsPrivacy(null,"1"));
        assertFalse(StarClosetRetailerAnalyticsController.allowsPrivacy(null,"yes"));
        assertTrue(StarClosetRetailerAnalyticsController.allowsPrivacy(null,null));
    }
    @Test void fixedWindowBudgetDoesNotStoreVisitorInformation(){
        var budget=new StarClosetRetailerAnalyticsController.ClickBudget();
        var now=Instant.parse("2026-12-10T07:00:00Z");
        for(int i=0;i<120;i++)assertTrue(budget.allow(now));
        assertFalse(budget.allow(now.plusSeconds(59)));
        assertTrue(budget.allow(now.plusSeconds(60)));
    }
    @Test void onlyKnownPublishedMatchTypesAndHttpsRetailerUrlsAreEligible(){
        assertTrue(StarClosetRetailerAnalyticsController.eligible("https://example.com/item","EXACT"));
        assertTrue(StarClosetRetailerAnalyticsController.eligible("https://example.com/item","SIMILAR"));
        assertFalse(StarClosetRetailerAnalyticsController.eligible("https://example.com/item","UNKNOWN"));
        assertFalse(StarClosetRetailerAnalyticsController.eligible("http://example.com/item","EXACT"));
        assertFalse(StarClosetRetailerAnalyticsController.eligible("https://user@example.com/item","EXACT"));
        assertFalse(StarClosetRetailerAnalyticsController.eligible(null,"EXACT"));
    }
    @Test void normalizesBrandBucketsAndLimitsRange(){
        assertEquals("example label",StarClosetRetailerAnalyticsController.brandBucket(" Example   Label "));
        assertEquals("(unknown)",StarClosetRetailerAnalyticsController.brandBucket("unknown"));
        assertEquals("(unknown)",StarClosetRetailerAnalyticsController.brandBucket("x".repeat(161)));
        assertTrue(StarClosetRetailerAnalyticsController.validDays(90));
        assertFalse(StarClosetRetailerAnalyticsController.validDays(91));
    }
    @Test void retentionKeepsLatestNinetyUtcCalendarDates(){
        var today=java.time.LocalDate.of(2026,12,10);
        var cutoff=StarClosetRetailerAnalyticsController.retentionCutoff(today);
        assertEquals(89,java.time.temporal.ChronoUnit.DAYS.between(cutoff,today));
        assertTrue(today.minusDays(90).isBefore(cutoff));
        assertFalse(today.minusDays(89).isBefore(cutoff));
        assertEquals("EXPIRED_ROWS_PRESENT",StarClosetRetailerAnalyticsController.retentionStatus(1));
        assertEquals("NO_EXPIRED_ROWS",StarClosetRetailerAnalyticsController.retentionStatus(0));
    }
}
