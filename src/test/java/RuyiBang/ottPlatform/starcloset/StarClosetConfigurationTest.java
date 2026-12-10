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
}
