package RuyiBang.ottPlatform.starcloset;

import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class StarClosetAiAllowanceTest {
    @Test void localAllowancesCannotIncreaseVerifiedProviderCeilings(){
        assertEquals(100,RuyiBang.ottPlatform.ai.AiOrchestrationService.cappedAllowance(100,null));
        assertEquals(40,RuyiBang.ottPlatform.ai.AiOrchestrationService.cappedAllowance(100,"40"));
        assertEquals(100,RuyiBang.ottPlatform.ai.AiOrchestrationService.cappedAllowance(100,"200"));
        assertEquals(0,RuyiBang.ottPlatform.ai.AiOrchestrationService.cappedAllowance(0,"100"));
        assertEquals(0,RuyiBang.ottPlatform.ai.AiOrchestrationService.cappedAllowance(100,"0"));
        assertEquals(0,RuyiBang.ottPlatform.ai.AiOrchestrationService.cappedAllowance(100,"invalid"));
        assertTrue(RuyiBang.ottPlatform.ai.AiOrchestrationService.editableAllowance(RuyiBang.ottPlatform.ai.AiOrchestrationService.Provider.OPENAI));
    }
}
