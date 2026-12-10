package org.ruyibang.configuration;

import org.junit.jupiter.api.Test;
import org.springframework.core.env.StandardEnvironment;
import org.springframework.core.env.SystemEnvironmentPropertySource;
import javax.crypto.Cipher;
import javax.crypto.spec.GCMParameterSpec;
import javax.crypto.spec.SecretKeySpec;
import java.nio.charset.StandardCharsets;
import java.util.Map;
import static org.junit.jupiter.api.Assertions.*;

class DatabaseEnvironmentPostProcessorTest {
    @Test void decryptsOnlyAuthenticatedScopeAndName() throws Exception {
        byte[] key=new byte[32], nonce=new byte[12]; // Synthetic test fixture only.
        String scope="OTTPLATFORM",name="TMDB_AUTH_TOKEN",value="fixture-only";
        Cipher cipher=Cipher.getInstance("AES/GCM/NoPadding");
        cipher.init(Cipher.ENCRYPT_MODE,new SecretKeySpec(key,"AES"),new GCMParameterSpec(128,nonce));
        cipher.updateAAD(("ruyibang-config-v1\n"+scope+"\n"+name).getBytes(StandardCharsets.UTF_8));
        byte[] encrypted=cipher.doFinal(value.getBytes(StandardCharsets.UTF_8));
        assertEquals(value,DatabaseEnvironmentPostProcessor.decrypt(key,scope,name,nonce,encrypted));
        assertThrows(Exception.class,()->DatabaseEnvironmentPostProcessor.decrypt(key,"TOKEN_SERVICE",name,nonce,encrypted));
        assertThrows(Exception.class,()->DatabaseEnvironmentPostProcessor.decrypt(key,scope,"OPENAI_API_KEY",nonce,encrypted));
        encrypted[0]^=1;
        assertThrows(Exception.class,()->DatabaseEnvironmentPostProcessor.decrypt(key,scope,name,nonce,encrypted));
    }
    @Test void protectsBootstrapAndResolvesSpringPropertyNames(){
        assertTrue(DatabaseEnvironmentPostProcessor.permitted("OPENAI_API_KEY"));
        assertTrue(DatabaseEnvironmentPostProcessor.permitted("AI_SERVICE_ENABLED"));
        assertFalse(DatabaseEnvironmentPostProcessor.permitted("SPRING_DATASOURCE_URL"));
        assertFalse(DatabaseEnvironmentPostProcessor.permitted("RUYIBANG_CONFIG_KEY"));
        assertFalse(DatabaseEnvironmentPostProcessor.permitted("PORT"));
        var environment=new StandardEnvironment();
        environment.getPropertySources().addFirst(new SystemEnvironmentPropertySource("fixture-systemEnvironment",Map.of("TMDB_URL","https://example.invalid","AI_SERVICE_ENABLED","false")));
        assertEquals("https://example.invalid",environment.getProperty("tmdb.url"));
        assertEquals("false",environment.getProperty("AI_SERVICE_ENABLED"));
    }
    @Test void dedicatedConnectionRejectsEmbeddedCredentialsAndTlsOverrides(){
        assertTrue(ConfigurationDatabase.validUrl("jdbc:postgresql://example.invalid/neondb"));
        assertTrue(ConfigurationDatabase.validUrl("jdbc:postgresql://example.invalid:5432/neondb"));
        assertFalse(ConfigurationDatabase.validUrl("jdbc:postgresql://example.invalid/neondb?sslmode=disable"));
        assertFalse(ConfigurationDatabase.validUrl("jdbc:postgresql://user:password@example.invalid/neondb"));
        assertFalse(ConfigurationDatabase.validUrl("jdbc:postgresql://example.invalid,other.invalid/neondb"));
        assertFalse(ConfigurationDatabase.validUrl("jdbc:mysql://example.invalid/neondb"));
    }
}
