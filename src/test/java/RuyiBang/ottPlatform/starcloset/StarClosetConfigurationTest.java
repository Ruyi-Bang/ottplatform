package RuyiBang.ottPlatform.starcloset;
import org.junit.jupiter.api.Test;
import javax.crypto.Cipher;
import javax.crypto.spec.GCMParameterSpec;
import javax.crypto.spec.SecretKeySpec;
import java.nio.charset.StandardCharsets;
import static org.junit.jupiter.api.Assertions.*;

class StarClosetConfigurationTest {
    @Test void writerProducesAuthenticatedCiphertextCompatibleWithStartupReader() throws Exception {
        byte[] key=new byte[32],nonce=new byte[12];
        byte[] clear="synthetic-fixture".getBytes(StandardCharsets.UTF_8);
        byte[] encrypted=StarClosetConfigurationController.encrypt(key,"TMDB_AUTH_TOKEN",nonce,clear);
        assertEquals(clear.length+16,encrypted.length);
        Cipher cipher=Cipher.getInstance("AES/GCM/NoPadding");
        cipher.init(Cipher.DECRYPT_MODE,new SecretKeySpec(key,"AES"),new GCMParameterSpec(128,nonce));
        cipher.updateAAD("ruyibang-config-v1\nOTTPLATFORM\nTMDB_AUTH_TOKEN".getBytes(StandardCharsets.UTF_8));
        assertArrayEquals(clear,cipher.doFinal(encrypted));
    }
    @Test void writerRejectsSigningSecretsBootstrapAndProviderEnableFlags(){
        for(String name:new String[]{"SECURITY_TOKEN_SECRET","SPRING_DATASOURCE_PASSWORD","AI_SERVICE_ENABLED","RUYIBANG_CONFIG_KEY","STAR_CLOSET_STATIC_DEPLOY_HOOK_URL"})
            assertThrows(IllegalArgumentException.class,()->StarClosetConfigurationController.encrypt(new byte[32],name,new byte[12],new byte[]{1}));
    }
    @Test void changeObjectDoesNotPrintValue(){
        assertFalse(new StarClosetConfigurationController.Change("TMDB_AUTH_TOKEN","synthetic-secret",null,true).toString().contains("synthetic-secret"));
    }
    @Test void extendedConfigurationValidationRejectsInvalidValuesAndProtectedDestinations(){
        assertTrue(StarClosetConfigurationController.validValue("TMDB_URL","https://api.themoviedb.org/3/"));
        assertFalse(StarClosetConfigurationController.validValue("TMDB_URL","https://example.invalid/"));
        assertTrue(StarClosetConfigurationController.validValue("SPRING_AI_OPENAI_CHAT_OPTIONS_MAX_TOKENS","500"));
        assertFalse(StarClosetConfigurationController.validValue("SPRING_AI_OPENAI_CHAT_OPTIONS_MAX_TOKENS","9999999"));
        assertTrue(StarClosetConfigurationController.validValue("SPRING_AI_OPENAI_CHAT_OPTIONS_TEMPERATURE","0.2"));
        assertFalse(StarClosetConfigurationController.validValue("SPRING_AI_OPENAI_CHAT_OPTIONS_TEMPERATURE","2.1"));
        assertTrue(StarClosetConfigurationController.validValue("SPRING_AI_OPENAI_CHAT_OPTIONS_STREAM","true"));
        assertFalse(StarClosetConfigurationController.validValue("SPRING_AI_OPENAI_CHAT_OPTIONS_STREAM","yes"));
        assertTrue(StarClosetConfigurationController.validValue("SPRING_AI_OPENAI_CHAT_OPTIONS_MODEL","gpt-5-chat-latest"));
        assertFalse(StarClosetConfigurationController.validValue("SPRING_AI_OPENAI_CHAT_OPTIONS_MODEL","bad model"));
        assertTrue(StarClosetConfigurationController.validValue("STARCLOSET_STORAGE_BUCKET","starcloset-media"));
        assertFalse(StarClosetConfigurationController.validValue("STARCLOSET_STORAGE_BUCKET","127.0.0.1"));
        assertTrue(StarClosetConfigurationController.validValue("STARCLOSET_STORAGE_REGION","auto"));
        assertFalse(StarClosetConfigurationController.validValue("STARCLOSET_STORAGE_ACCESS_KEY","bad key"));
        for(String name:new String[]{"STARCLOSET_STORAGE_ENDPOINT","STARCLOSET_STORAGE_ENABLED","STARCLOSET_STORAGE_BACKFILL","STAR_CLOSET_STATIC_DEPLOY_HOOK_URL","SECURITY_TOKEN_SECRET"})
            assertFalse(StarClosetConfigurationController.validValue(name,"synthetic-fixture"));
    }

    @Test void localAllowancesCannotIncreaseVerifiedProviderCeilings(){
        assertEquals(100,RuyiBang.ottPlatform.ai.AiOrchestrationService.cappedAllowance(100,null));
        assertEquals(40,RuyiBang.ottPlatform.ai.AiOrchestrationService.cappedAllowance(100,"40"));
        assertEquals(100,RuyiBang.ottPlatform.ai.AiOrchestrationService.cappedAllowance(100,"200"));
        assertEquals(0,RuyiBang.ottPlatform.ai.AiOrchestrationService.cappedAllowance(0,"100"));
        assertEquals(0,RuyiBang.ottPlatform.ai.AiOrchestrationService.cappedAllowance(100,"0"));
        assertEquals(0,RuyiBang.ottPlatform.ai.AiOrchestrationService.cappedAllowance(100,"invalid"));
        assertTrue(RuyiBang.ottPlatform.ai.AiOrchestrationService.editableAllowance(RuyiBang.ottPlatform.ai.AiOrchestrationService.Provider.OPENAI));
    }
    @Test void testingBudgetCannotExceedFiveDollars(){
        assertTrue(StarClosetConfigurationController.validValue("AI_LOCAL_TEST_BUDGET_CENTS","500"));
        assertTrue(StarClosetConfigurationController.validValue("AI_LOCAL_TEST_BUDGET_CENTS","0"));
        assertFalse(StarClosetConfigurationController.validValue("AI_LOCAL_TEST_BUDGET_CENTS","501"));
        assertFalse(StarClosetConfigurationController.validValue("AI_LOCAL_TEST_BUDGET_CENTS","5.00"));
    }
    @Test void allowanceWritesAreLimitedToLocalNumericCaps(){
        for(String provider:new String[]{"BRAVE","GEMINI","GROQ","OPENROUTER","CLOUDFLARE","OPENAI","ANTHROPIC"}){
            String name="AI_"+provider+"_LOCAL_DAILY_LIMIT";
            assertTrue(StarClosetConfigurationController.validValue(name,"0"));
            assertTrue(StarClosetConfigurationController.validValue(name,"100"));
            for(String invalid:new String[]{"-1","1.5","01","1e4","9999999999","abc"})
                assertFalse(StarClosetConfigurationController.validValue(name,invalid));
        }
        for(String protectedName:new String[]{"AI_BRAVE_DAILY_LIMIT","AI_BRAVE_NO_OVERAGE_VERIFIED","AI_BRAVE_ENABLED","AI_BRAVE_VERIFIED_UNTIL","AI_PAID_TEST_ENABLED","AI_PAID_RESEARCH_ENABLED","AI_OPENAI_TEST_COST_VERIFIED","AI_OPENAI_TEST_MAX_REQUEST_CENTS","AI_SERVICE_ENABLED"})
            assertFalse(StarClosetConfigurationController.validValue(protectedName,"100"));
    }
}
