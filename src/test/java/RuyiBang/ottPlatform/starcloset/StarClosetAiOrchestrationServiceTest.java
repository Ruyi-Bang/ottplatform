package RuyiBang.ottPlatform.starcloset;

import org.junit.jupiter.api.Test;
import RuyiBang.ottPlatform.ai.AiOrchestrationService;
import org.springframework.core.env.MapPropertySource;
import org.springframework.core.env.StandardEnvironment;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.util.*;
import static org.junit.jupiter.api.Assertions.*;
import static RuyiBang.ottPlatform.ai.AiOrchestrationService.*;

class StarClosetAiOrchestrationServiceTest {
    private AiOrchestrationService service(Map<String,Object> config) {
        var env = new StandardEnvironment();
        env.getPropertySources().remove(StandardEnvironment.SYSTEM_ENVIRONMENT_PROPERTY_SOURCE_NAME);
        env.getPropertySources().remove(StandardEnvironment.SYSTEM_PROPERTIES_PROPERTY_SOURCE_NAME);
        env.getPropertySources().addFirst(new MapPropertySource("test", config));
        return new AiOrchestrationService(env, new JdbcTemplate(), new DataSourceTransactionManager());
    }
    private Map<String,Object> config(String provider, String model) {
        Map<String,Object> values = new HashMap<>();
        String p = "STAR_CLOSET_" + provider + "_";
        values.put("AI_SERVICE_ENABLED", "true");
        values.put(p+"API_KEY", "test-key");
        values.put(p+"ENABLED", "true");
        values.put(p+"NO_OVERAGE_VERIFIED", "true");
        values.put(p+"VERIFIED_UNTIL", LocalDate.now(ZoneOffset.UTC).plusDays(1).toString());
        values.put(p+"DAILY_LIMIT", "2");
        values.put(p+"MONTHLY_LIMIT", "10");
        values.put(p+"VISION_MODEL", model);
        return values;
    }
    @Test void keyAloneDoesNotAuthorizeRequests() {
        var s = service(Map.of("OPENAI_API_KEY", "test-key", "STAR_CLOSET_BRAVE_API_KEY", "test-key"));
        assertTrue(s.routes(Capability.VISION).isEmpty());
        assertTrue(s.routes(Capability.SEARCH).isEmpty());
    }
    @Test void paidModelsAreBlockedEvenWithAllSettings() {
        assertTrue(service(config("OPENAI", "configured-model")).routes(Capability.VISION).isEmpty());
        assertTrue(service(config("ANTHROPIC", "configured-model")).routes(Capability.VISION).isEmpty());
        assertTrue(service(config("OPENROUTER", "vendor/paid")).routes(Capability.VISION).isEmpty());
    }
    @Test void freeRouteRequiresAttestationAndPositiveLimits() {
        var c = config("OPENROUTER", "vendor/vision:free");
        assertEquals(1, service(c).routes(Capability.VISION).size());
        c.put("STAR_CLOSET_OPENROUTER_MONTHLY_LIMIT", "0");
        assertTrue(service(c).routes(Capability.VISION).isEmpty());
        c.put("STAR_CLOSET_OPENROUTER_MONTHLY_LIMIT", "10");
        c.put("STAR_CLOSET_OPENROUTER_VERIFIED_UNTIL", "2000-01-01");
        assertTrue(service(c).routes(Capability.VISION).isEmpty());
    }
    @Test void noUnpinnedOpenRouterModel() {
        assertFalse(zeroCostModel(Provider.OPENROUTER, "openrouter/free"));
        assertTrue(zeroCostModel(Provider.OPENROUTER, "vendor/vision:free"));
    }
    @Test void imageRouteRequiresPinnedModelAndVerifiedFreeAccount(){
        var c=config("CLOUDFLARE", "");
        c.put("AI_CLOUDFLARE_IMAGE_MODEL",FLUX_MODEL);
        c.put("CLOUDFLARE_ACCOUNT_ID","0123456789abcdef0123456789abcdef");
        assertTrue(service(c).routes(Capability.IMAGE).isEmpty());
        c.put("AI_CLOUDFLARE_ACCOUNT_PLAN","WORKERS_FREE");
        assertEquals(1,service(c).routes(Capability.IMAGE).size());
        assertTrue(service(c).routes(Capability.VISION).isEmpty());
        c.put("AI_CLOUDFLARE_IMAGE_MODEL","unverified-model");
        assertTrue(service(c).routes(Capability.IMAGE).isEmpty());
        c.put("AI_CLOUDFLARE_IMAGE_MODEL",FLUX_MODEL);
        c.put("CLOUDFLARE_ACCOUNT_ID","invalid");
        assertTrue(service(c).routes(Capability.IMAGE).isEmpty());
    }
    @Test void openAiImageGenerationRemainsBlocked(){
        var c=config("OPENAI","configured-model");
        c.put("AI_OPENAI_IMAGE_MODEL","gpt-image-1");
        assertTrue(service(c).routes(Capability.IMAGE).isEmpty());
    }

    @Test void paidTestsDoNotLeakIntoNormalRouting(){
        var c=config("OPENAI","configured-model");
        c.put("AI_OPENAI_TEXT_MODEL","configured-text-model");
        c.put("AI_PAID_TEST_ENABLED","true");
        c.put("AI_OPENAI_TEST_COST_VERIFIED","true");
        c.put("AI_OPENAI_TEST_MAX_REQUEST_CENTS","10");
        assertTrue(service(c).routes(Capability.TEXT).isEmpty());
        assertTrue(service(c).routes(Capability.VISION).isEmpty());
        assertFalse(service(c).reserve(new Route(Provider.OPENAI,"configured-text-model",Capability.TEXT)));
    }
    @Test void localCapCannotUnlockAnUnverifiedOrPaidNormalRoute(){
        var config=config("OPENAI","example-model");
        config.put("AI_OPENAI_LOCAL_DAILY_LIMIT","20");
        config.put("AI_OPENAI_LOCAL_MONTHLY_LIMIT","100");
        config.put("AI_LOCAL_TEST_BUDGET_CENTS","500");
        assertTrue(service(config).routes(Capability.TEXT).isEmpty());
        assertTrue(service(config).routes(Capability.VISION).isEmpty());
    }
    @Test void zeroOrInvalidLocalAllowancePausesEvenVerifiedFreeRoute(){
        var config=config("OPENROUTER","vendor/vision:free");
        assertEquals(1,service(config).routes(Capability.VISION).size());
        config.put("AI_OPENROUTER_LOCAL_DAILY_LIMIT","0");
        assertTrue(service(config).routes(Capability.VISION).isEmpty());
        config.put("AI_OPENROUTER_LOCAL_DAILY_LIMIT","invalid");
        assertTrue(service(config).routes(Capability.VISION).isEmpty());
        config.put("AI_OPENROUTER_LOCAL_DAILY_LIMIT","1");
        assertEquals(1,service(config).routes(Capability.VISION).size());
    }
    @Test void paidResearchPolicyDoesNotAuthorizeUnverifiedOrAutomaticCalls(){
        var c=config("OPENAI","example-model");
        c.put("AI_PAID_RESEARCH_ENABLED","true");
        c.put("AI_OPENAI_TEXT_MODEL","example-model");
        assertTrue(service(c).paidResearchEnabled());
        assertTrue(service(c).routes(Capability.TEXT).isEmpty());
        assertTrue(service(c).routes(Capability.VISION).isEmpty());
        assertFalse(service(c).reserve(new Route(Provider.OPENAI,"example-model",Capability.TEXT)));
        assertTrue(service(c).reservePaidTextTest(new Route(Provider.OPENAI,"example-model",Capability.TEXT)).isEmpty());
    }
}
