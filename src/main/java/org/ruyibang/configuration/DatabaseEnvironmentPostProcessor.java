package org.ruyibang.configuration;

import org.springframework.boot.SpringApplication;
import org.springframework.boot.env.EnvironmentPostProcessor;
import org.springframework.core.Ordered;
import org.springframework.core.env.ConfigurableEnvironment;
import org.springframework.core.env.SystemEnvironmentPropertySource;
import javax.crypto.Cipher;
import javax.crypto.spec.GCMParameterSpec;
import javax.crypto.spec.SecretKeySpec;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.sql.DriverManager;
import java.util.*;

/** Opt-in, startup-only runtime configuration. No migration, network provider calls, or secret logging. */
public final class DatabaseEnvironmentPostProcessor implements EnvironmentPostProcessor, Ordered {
    static final String SERVICE="OTTPLATFORM";
    private static final Set<String> EXACT=Set.of(
        "CONTENT_COUNTRY","TMDB_URL","TMDB_AUTH_TOKEN","SECURITY_TOKEN_SECRET","OPENAI_API_KEY",
        "GEMINI_API_KEY","GROQ_API_KEY","OPENROUTER_API_KEY","ANTHROPIC_API_KEY","BRAVE_SEARCH_API_KEY",
        "CLOUDFLARE_API_TOKEN","CLOUDFLARE_ACCOUNT_ID",
        "SPRING_AI_OPENAI_CHAT_OPTIONS_MAX_TOKENS","SPRING_AI_OPENAI_CHAT_OPTIONS_MODEL",
        "SPRING_AI_OPENAI_CHAT_OPTIONS_STREAM","SPRING_AI_OPENAI_CHAT_OPTIONS_TEMPERATURE",
        "SPRINGDOC_API_DOCS_ENABLED","SPRINGDOC_SWAGGER_UI_ENABLED");
    static boolean permitted(String key) {
        return key!=null&&key.matches("[A-Z][A-Z0-9_]{0,127}")&&
            (EXACT.contains(key)||key.startsWith("AI_")||key.startsWith("STAR_CLOSET_")||key.startsWith("STARCLOSET_STORAGE_"));
    }
    @Override public int getOrder(){return Ordered.LOWEST_PRECEDENCE-100;}
    @Override public void postProcessEnvironment(ConfigurableEnvironment environment,SpringApplication application){
        // Bootstrap must come from the process environment, not from the database itself.
        if(!"true".equalsIgnoreCase(System.getenv("RUYIBANG_CONFIG_ENABLED")))return;
        byte[] key=null;
        try{
            key=Base64.getDecoder().decode(required("RUYIBANG_CONFIG_KEY"));
            if(key.length!=32)throw new IllegalArgumentException("Invalid configuration key");
            String url=required("SPRING_DATASOURCE_URL");
            if(!url.startsWith("jdbc:postgresql:"))throw new IllegalArgumentException("Invalid database bootstrap");
            Properties props=new Properties();
            props.setProperty("user",required("SPRING_DATASOURCE_USERNAME"));
            props.setProperty("password",required("SPRING_DATASOURCE_PASSWORD"));
            props.setProperty("connectTimeout","5");props.setProperty("socketTimeout","10");
            props.setProperty("sslmode","require");
            // Require TLS even if a URL parameter overrides the driver properties.
            if(url.matches("(?is).*([?&])sslmode=(?!require(?:&|$)|verify-ca(?:&|$)|verify-full(?:&|$))[^&]*.*"))
                throw new IllegalArgumentException("TLS is required");
            Map<String,Object> values=new LinkedHashMap<>();
            try(var connection=DriverManager.getConnection(url,props)){
                connection.setReadOnly(true);
                try(var statement=connection.prepareStatement("""
                    SELECT variable_name,encryption_version,nonce,encrypted_value
                    FROM ruyibang_config.environment_variable
                    WHERE service_name=? ORDER BY variable_name LIMIT 257
                    """)){
                    statement.setQueryTimeout(10);statement.setString(1,SERVICE);
                    try(var rows=statement.executeQuery()){
                        while(rows.next()){
                            String name=rows.getString(1);
                            if(values.size()>=256||!permitted(name)||rows.getInt(2)!=1||values.containsKey(name))
                                throw new IllegalStateException("Invalid configuration metadata");
                            values.put(name,decrypt(key,SERVICE,name,rows.getBytes(3),rows.getBytes(4)));
                        }
                    }
                }
            }
            if(values.isEmpty())throw new IllegalStateException("Configuration scope is empty");
            // A database value takes precedence over the same runtime environment variable.
            // Missing keys keep their previous environment/property defaults during migration.
            environment.getPropertySources().addFirst(new SystemEnvironmentPropertySource(
                "ruyibang-database-systemEnvironment",Collections.unmodifiableMap(values)));
        }catch(Exception ex){
            // Avoid including JDBC errors, decrypted configuration, or credentials in logs.
            throw new IllegalStateException("Central configuration is enabled but could not be loaded securely");
        }finally{if(key!=null)Arrays.fill(key,(byte)0);}
    }
    private static String required(String name){
        String value=System.getenv(name);
        if(value==null||value.isBlank())throw new IllegalStateException("Missing bootstrap setting");
        return value;
    }
    static String decrypt(byte[] key,String service,String name,byte[] nonce,byte[] ciphertext) throws Exception{
        if(key.length!=32||nonce==null||nonce.length!=12||ciphertext==null||ciphertext.length<17||ciphertext.length>16400)
            throw new IllegalArgumentException("Invalid encrypted configuration");
        Cipher cipher=Cipher.getInstance("AES/GCM/NoPadding");
        cipher.init(Cipher.DECRYPT_MODE,new SecretKeySpec(key,"AES"),new GCMParameterSpec(128,nonce));
        cipher.updateAAD(("ruyibang-config-v1\n"+service+"\n"+name).getBytes(StandardCharsets.UTF_8));
        byte[] clear=cipher.doFinal(ciphertext);
        try{return StandardCharsets.UTF_8.newDecoder().decode(ByteBuffer.wrap(clear)).toString();}
        finally{Arrays.fill(clear,(byte)0);}
    }
}
