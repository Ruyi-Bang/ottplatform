package RuyiBang.ottPlatform.starcloset;

import org.springframework.http.CacheControl;
import org.springframework.http.ResponseEntity;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.AbstractDataSource;
import org.ruyibang.configuration.ConfigurationDatabase;
import java.sql.Connection;
import java.sql.SQLException;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.*;
import javax.crypto.Cipher;
import javax.crypto.spec.GCMParameterSpec;
import javax.crypto.spec.SecretKeySpec;
import java.nio.charset.StandardCharsets;
import java.security.SecureRandom;
import java.time.OffsetDateTime;
import java.util.*;

@RestController
@RequestMapping("/api/starcloset/manual/configuration")
@PreAuthorize("hasAuthority('ROLE_ADMIN')")
public class StarClosetConfigurationController {
    private static final String SCOPE="OTTPLATFORM";
    private static final String WRITE_VIEW="ruyibang_config.ottplatform_environment_write";
    private static final Set<String> WRITABLE=Set.of(
        "AI_BRAVE_LOCAL_DAILY_LIMIT",
        "AI_BRAVE_LOCAL_MONTHLY_LIMIT",
        "AI_GEMINI_LOCAL_DAILY_LIMIT",
        "AI_GEMINI_LOCAL_MONTHLY_LIMIT",
        "AI_GROQ_LOCAL_DAILY_LIMIT",
        "AI_GROQ_LOCAL_MONTHLY_LIMIT",
        "AI_OPENROUTER_LOCAL_DAILY_LIMIT",
        "AI_OPENROUTER_LOCAL_MONTHLY_LIMIT",
        "AI_CLOUDFLARE_LOCAL_DAILY_LIMIT",
        "AI_CLOUDFLARE_LOCAL_MONTHLY_LIMIT",
        "AI_OPENAI_LOCAL_DAILY_LIMIT","AI_OPENAI_LOCAL_MONTHLY_LIMIT",
        "AI_ANTHROPIC_LOCAL_DAILY_LIMIT","AI_ANTHROPIC_LOCAL_MONTHLY_LIMIT",
        "AI_LOCAL_TEST_BUDGET_CENTS",
        "CONTENT_COUNTRY","OPENAI_API_KEY","GEMINI_API_KEY","GROQ_API_KEY",
        "OPENROUTER_API_KEY","ANTHROPIC_API_KEY","BRAVE_SEARCH_API_KEY","CLOUDFLARE_API_TOKEN","CLOUDFLARE_ACCOUNT_ID",
        "TMDB_AUTH_TOKEN","STAR_CLOSET_SEARCH_CONSOLE_CLIENT_ID","STAR_CLOSET_SEARCH_CONSOLE_CLIENT_SECRET",
        "STAR_CLOSET_SEARCH_CONSOLE_REFRESH_TOKEN",
        "SPRING_AI_OPENAI_CHAT_OPTIONS_MODEL","SPRING_AI_OPENAI_CHAT_OPTIONS_MAX_TOKENS",
        "SPRING_AI_OPENAI_CHAT_OPTIONS_TEMPERATURE","SPRING_AI_OPENAI_CHAT_OPTIONS_STREAM",
        "TMDB_URL","STARCLOSET_STORAGE_ACCESS_KEY","STARCLOSET_STORAGE_SECRET_KEY",
        "STARCLOSET_STORAGE_BUCKET","STARCLOSET_STORAGE_REGION");
    private static final Set<String> OTT_KEYS=Set.of(
        "AI_BRAVE_LOCAL_DAILY_LIMIT",
        "AI_BRAVE_LOCAL_MONTHLY_LIMIT",
        "AI_GEMINI_LOCAL_DAILY_LIMIT",
        "AI_GEMINI_LOCAL_MONTHLY_LIMIT",
        "AI_GROQ_LOCAL_DAILY_LIMIT",
        "AI_GROQ_LOCAL_MONTHLY_LIMIT",
        "AI_OPENROUTER_LOCAL_DAILY_LIMIT",
        "AI_OPENROUTER_LOCAL_MONTHLY_LIMIT",
        "AI_CLOUDFLARE_LOCAL_DAILY_LIMIT",
        "AI_CLOUDFLARE_LOCAL_MONTHLY_LIMIT",
        "AI_OPENAI_LOCAL_DAILY_LIMIT","AI_OPENAI_LOCAL_MONTHLY_LIMIT",
        "AI_ANTHROPIC_LOCAL_DAILY_LIMIT","AI_ANTHROPIC_LOCAL_MONTHLY_LIMIT",
        "AI_LOCAL_TEST_BUDGET_CENTS",
        "CONTENT_COUNTRY","TMDB_URL","TMDB_AUTH_TOKEN","SECURITY_TOKEN_SECRET",
        "OPENAI_API_KEY","GEMINI_API_KEY","GROQ_API_KEY","OPENROUTER_API_KEY","ANTHROPIC_API_KEY","BRAVE_SEARCH_API_KEY",
        "CLOUDFLARE_API_TOKEN","CLOUDFLARE_ACCOUNT_ID","SPRING_AI_OPENAI_CHAT_OPTIONS_MAX_TOKENS",
        "SPRING_AI_OPENAI_CHAT_OPTIONS_MODEL","SPRING_AI_OPENAI_CHAT_OPTIONS_STREAM","SPRING_AI_OPENAI_CHAT_OPTIONS_TEMPERATURE",
        "STAR_CLOSET_SEARCH_CONSOLE_ENABLED","STAR_CLOSET_SEARCH_CONSOLE_CLIENT_ID","STAR_CLOSET_SEARCH_CONSOLE_CLIENT_SECRET",
        "STAR_CLOSET_SEARCH_CONSOLE_REFRESH_TOKEN","AI_SERVICE_ENABLED","STAR_CLOSET_STATIC_DEPLOY_HOOK_URL",
        "STAR_CLOSET_BACKEND_HEALTH_MONITOR_ENABLED","SPRINGDOC_API_DOCS_ENABLED","SPRINGDOC_SWAGGER_UI_ENABLED",
        "STARCLOSET_STORAGE_ACCESS_KEY","STARCLOSET_STORAGE_SECRET_KEY","STARCLOSET_STORAGE_BUCKET",
        "STARCLOSET_STORAGE_REGION","STARCLOSET_STORAGE_ENDPOINT","STARCLOSET_STORAGE_ENABLED","STARCLOSET_STORAGE_BACKFILL");
    private static final Set<String> BOOTSTRAP=Set.of("SPRING_DATASOURCE_URL","SPRING_DATASOURCE_USERNAME",
        "SPRING_DATASOURCE_PASSWORD","PORT","GPR_USER","GPR_TOKEN","RUYIBANG_CONFIG_ENABLED","RUYIBANG_CONFIG_KEY",
        "RUYIBANG_CONFIG_MANAGEMENT_ENABLED","RUYIBANG_CONFIG_DB_URL","RUYIBANG_CONFIG_DB_USER","RUYIBANG_CONFIG_DB_PASSWORD");
    private final JdbcTemplate jdbc;
    private final SecureRandom random=new SecureRandom();
    public StarClosetConfigurationController(){
        this.jdbc=new JdbcTemplate(new AbstractDataSource(){
            @Override public Connection getConnection() throws SQLException{return ConfigurationDatabase.open();}
            @Override public Connection getConnection(String username,String password) throws SQLException{
                throw new SQLException("Explicit connection credentials are not accepted");
            }
        });
        this.jdbc.setQueryTimeout(10);
    }
    public record Entry(String service,String name,String source,String updatedAt,boolean editable){}
    public record Status(String status,boolean databaseReaderEnabled,boolean writesEnabled,String writeStatus,List<Entry> entries,boolean localAllowanceWritesEnabled){}
    public record Change(String name,String value,String expectedUpdatedAt,boolean confirmed){
        @Override public String toString(){return "ConfigurationChange[redacted]";}
    }
    public record Result(String status,String message){}
    private static boolean flag(String name){return "true".equalsIgnoreCase(System.getenv(name));}
    private static boolean keyPresent(){byte[] key=null;try{
        key=Base64.getDecoder().decode(Objects.toString(System.getenv("RUYIBANG_CONFIG_KEY"),""));return key.length==32;
    }catch(Exception e){return false;}finally{if(key!=null)Arrays.fill(key,(byte)0);}}
    private String writeStatus(){
        if(!flag("RUYIBANG_CONFIG_MANAGEMENT_ENABLED"))return "MANAGEMENT_FLAG_DISABLED";
        if(!keyPresent())return "ENCRYPTION_KEY_INVALID";
        String bootstrap=ConfigurationDatabase.bootstrapStatus();if(!"READY".equals(bootstrap))return bootstrap;
        try{return Boolean.TRUE.equals(jdbc.queryForObject("""
            SELECT has_schema_privilege(current_user,'ruyibang_config','USAGE')
                AND NOT EXISTS (
                    SELECT 1 FROM unnest(ARRAY['service_name','variable_name','encryption_version','nonce','encrypted_value','updated_at']) AS col(name)
                    WHERE NOT has_column_privilege(current_user,'ruyibang_config.ottplatform_environment_write',col.name,'INSERT')
                )
                AND NOT EXISTS (
                    SELECT 1 FROM unnest(ARRAY['nonce','encrypted_value','encryption_version','updated_at']) AS col(name)
                    WHERE NOT has_column_privilege(current_user,'ruyibang_config.ottplatform_environment_write',col.name,'UPDATE')
                )
                AND has_column_privilege(current_user,'ruyibang_config.ottplatform_environment_write','service_name','SELECT')
                AND has_column_privilege(current_user,'ruyibang_config.ottplatform_environment_write','variable_name','SELECT')
                AND has_column_privilege(current_user,'ruyibang_config.ottplatform_environment_write','updated_at','SELECT')
                AND NOT has_any_column_privilege(current_user,'ruyibang_config.environment_variable','SELECT,INSERT,UPDATE')
                AND NOT has_table_privilege(current_user,'ruyibang_config.environment_variable','INSERT,UPDATE,DELETE,TRUNCATE')
                AND NOT has_any_column_privilege(current_user,'ruyibang_config.token_service_environment','SELECT')
            """,Boolean.class))?"READY":"WRITE_PERMISSIONS_INSUFFICIENT";}catch(Exception e){return ConfigurationDatabase.failureCode(e);}
    }
    private boolean canWrite(){return "READY".equals(writeStatus());}
    static boolean localAllowanceKey(String name){
        return name!=null&&(name.equals("AI_LOCAL_TEST_BUDGET_CENTS")||name.matches("AI_(BRAVE|GEMINI|GROQ|OPENROUTER|CLOUDFLARE|OPENAI|ANTHROPIC)_LOCAL_(DAILY|MONTHLY)_LIMIT"));
    }
    // Readiness hint only; the view's actual CHECK OPTION enforces its write boundary.
    private boolean allowanceViewReady(){
        try{
            String definition=jdbc.queryForObject("SELECT pg_get_viewdef('ruyibang_config.ottplatform_environment_write'::regclass,true)",String.class);
            return definition!=null&&WRITABLE.stream().filter(StarClosetConfigurationController::localAllowanceKey)
                .allMatch(name->definition.contains("'"+name+"'"));
        }catch(Exception ex){return false;}
    }
    @GetMapping
    public ResponseEntity<Status> status(){
        boolean enabled=flag("RUYIBANG_CONFIG_ENABLED");String writeStatus=writeStatus();boolean writable="READY".equals(writeStatus);
        Map<String,Entry> entries=new TreeMap<>();
        for(String name:OTT_KEYS)entries.put(SCOPE+"/"+name,new Entry(SCOPE,name,
            System.getenv(name)!=null?"RENDER_ENVIRONMENT":"NOT_CONFIGURED",null,false));
        for(String name:BOOTSTRAP)entries.put(SCOPE+"/"+name,new Entry(SCOPE,name,
            System.getenv(name)!=null?"BOOTSTRAP_ENVIRONMENT":"BOOTSTRAP_NOT_SET",null,false));
        for(String name:System.getenv().keySet()){
            if(name.matches("[A-Z][A-Z0-9_]{0,127}")&&(name.startsWith("AI_")||name.startsWith("STAR_CLOSET_")||name.startsWith("STARCLOSET_STORAGE_")))
                entries.putIfAbsent(SCOPE+"/"+name,new Entry(SCOPE,name,"RENDER_ENVIRONMENT",null,false));
        }
        for(String name:List.of("SECURITY_TOKEN","SWAGGER_UI_ENABLED"))
            entries.put("TOKEN_SERVICE/"+name,new Entry("TOKEN_SERVICE",name,"REMOTE_STATUS_UNKNOWN",null,false));
        try{
            var stored=jdbc.query("""
                SELECT service_name,variable_name,updated_at FROM ruyibang_config.environment_metadata
                ORDER BY service_name,variable_name LIMIT 769
                """,(rs,i)->new Entry(rs.getString(1),rs.getString(2),"DATABASE_STORED",
                    rs.getObject(3,OffsetDateTime.class).toString(),false));
            if(stored.size()>768)throw new IllegalStateException("Too many entries");
            for(Entry row:stored)entries.put(row.service()+"/"+row.name(),row);
        }catch(Exception e){return response(new Status("METADATA_UNAVAILABLE",enabled,false,writable?"METADATA_UNAVAILABLE":writeStatus,List.copyOf(entries.values()),false));}
        boolean allowanceReady=writable&&allowanceViewReady();
        if(writable)entries.replaceAll((k,v)->new Entry(v.service(),v.name(),v.source(),v.updatedAt(),SCOPE.equals(v.service())&&WRITABLE.contains(v.name())&&(!localAllowanceKey(v.name())||allowanceReady)));
        return response(new Status("AVAILABLE",enabled,writable,writeStatus,List.copyOf(entries.values()),allowanceReady));
    }
    @PutMapping
    public ResponseEntity<Result> save(@RequestBody Change change){
        if(!canWrite())return result(409,"WRITES_LOCKED");
        if(change==null||change.name()==null||!WRITABLE.contains(change.name())||!change.confirmed()||change.value()==null)
            return result(400,"INVALID_CHANGE");
        if(localAllowanceKey(change.name())&&!allowanceViewReady())return result(409,"ALLOWANCE_VIEW_NOT_READY");
        byte[] clear=change.value().getBytes(StandardCharsets.UTF_8),key=null;
        try{
            if(clear.length<1||clear.length>16384||change.value().isBlank()||change.value().indexOf(0)>=0)
                return result(400,"INVALID_CHANGE");
            if(!validValue(change.name(),change.value()))
                return result(400,"INVALID_CHANGE");
            key=Base64.getDecoder().decode(System.getenv("RUYIBANG_CONFIG_KEY"));
            byte[] nonce=new byte[12];random.nextBytes(nonce);
            byte[] encrypted=encrypt(key,change.name(),nonce,clear);
            int changed;
            if(change.expectedUpdatedAt()==null){
                changed=jdbc.update("INSERT INTO "+WRITE_VIEW+" (service_name,variable_name,encryption_version,nonce,encrypted_value,updated_at) VALUES (?,?,1,?,?,now())",
                    SCOPE,change.name(),nonce,encrypted);
            }else{
                var expected=OffsetDateTime.parse(change.expectedUpdatedAt());
                changed=jdbc.update("UPDATE "+WRITE_VIEW+" SET nonce=?,encrypted_value=?,encryption_version=1,updated_at=now() WHERE service_name=? AND variable_name=? AND updated_at=?",
                    nonce,encrypted,SCOPE,change.name(),expected);
            }
            return changed==1?result(200,"SAVED_RESTART_REQUIRED"):result(409,"STALE_CONFIGURATION");
        }catch(org.springframework.dao.DuplicateKeyException e){return result(409,"STALE_CONFIGURATION");}
        catch(Exception e){return result(503,"SAVE_UNAVAILABLE");}
        finally{Arrays.fill(clear,(byte)0);if(key!=null)Arrays.fill(key,(byte)0);}
    }
    static boolean validValue(String name,String value){
        if(name==null||!WRITABLE.contains(name)||value==null||value.isBlank()||value.indexOf(0)>=0)return false;
        if("AI_LOCAL_TEST_BUDGET_CENTS".equals(name))return value.matches("0|[1-9][0-9]{0,2}")&&Integer.parseInt(value)<=500;
        if(localAllowanceKey(name))return value.matches("0|[1-9][0-9]{0,8}");
        try{return switch(name){
            case "CONTENT_COUNTRY" -> value.matches("[A-Z]{2}");
            case "TMDB_URL" -> "https://api.themoviedb.org/3/".equals(value);
            case "SPRING_AI_OPENAI_CHAT_OPTIONS_MODEL" -> value.matches("[A-Za-z0-9][A-Za-z0-9_.:-]{0,127}");
            case "SPRING_AI_OPENAI_CHAT_OPTIONS_MAX_TOKENS" -> value.matches("[1-9][0-9]{0,4}")&&Integer.parseInt(value)<=16384;
            case "SPRING_AI_OPENAI_CHAT_OPTIONS_TEMPERATURE" -> value.matches("[0-2](\\.[0-9]{1,6})?")&&new java.math.BigDecimal(value).compareTo(java.math.BigDecimal.valueOf(2))<=0;
            case "SPRING_AI_OPENAI_CHAT_OPTIONS_STREAM" -> "true".equals(value)||"false".equals(value);
            case "STARCLOSET_STORAGE_ACCESS_KEY","STARCLOSET_STORAGE_SECRET_KEY" -> value.matches("[!-~]{1,1024}");
            case "STARCLOSET_STORAGE_BUCKET" -> value.matches("[a-z0-9][a-z0-9.-]{1,61}[a-z0-9]")&&!value.contains("..")&&!value.matches("[0-9]+\\.[0-9]+\\.[0-9]+\\.[0-9]+");
            case "STARCLOSET_STORAGE_REGION" -> value.matches("[a-z0-9][a-z0-9-]{0,63}");
            default -> true;
        };}catch(RuntimeException e){return false;}
    }
    static byte[] encrypt(byte[] key,String name,byte[] nonce,byte[] clear)throws Exception{
        if(key.length!=32||!WRITABLE.contains(name)||nonce.length!=12)throw new IllegalArgumentException();
        Cipher cipher=Cipher.getInstance("AES/GCM/NoPadding");
        cipher.init(Cipher.ENCRYPT_MODE,new SecretKeySpec(key,"AES"),new GCMParameterSpec(128,nonce));
        cipher.updateAAD(("ruyibang-config-v1\n"+SCOPE+"\n"+name).getBytes(StandardCharsets.UTF_8));
        return cipher.doFinal(clear);
    }
    private static ResponseEntity<Status> response(Status s){return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(s);}
    private static ResponseEntity<Result> result(int http,String s){return ResponseEntity.status(http).cacheControl(CacheControl.noStore()).body(new Result(s,switch(s){
        case "WRITES_LOCKED" -> "Configuration writes are locked until the restricted database role and encryption key are verified.";
        case "ALLOWANCE_VIEW_NOT_READY" -> "The restricted database write view must be updated before local allowance changes can be saved.";
        case "STALE_CONFIGURATION" -> "Configuration changed. Reload the inventory before replacing it.";
        case "INVALID_CHANGE" -> "Invalid or unconfirmed configuration change.";
        case "SAVED_RESTART_REQUIRED" -> "Encrypted value saved. Restart required.";
        default -> "Configuration could not be saved securely.";
    }));}
}
