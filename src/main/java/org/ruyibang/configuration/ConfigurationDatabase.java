package org.ruyibang.configuration;

import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.SQLException;
import java.util.Properties;

/** Dedicated configuration connection; never falls back to the application's datasource. */
public final class ConfigurationDatabase {
    private static final String ROLE="ruyibang_config_ott_runtime";
    private static final java.util.Set<String> SetOfCodes=java.util.Set.of("DATABASE_AUTHENTICATION_FAILED","DATABASE_PERMISSION_DENIED","DATABASE_NAME_INVALID","DATABASE_IDENTITY_REJECTED","DATABASE_SCHEMA_MISSING","DATABASE_TLS_FAILED","DATABASE_HOST_UNRESOLVED","DATABASE_TIMEOUT","DATABASE_CONNECTION_UNAVAILABLE");
    private ConfigurationDatabase(){}
    public static boolean configured(){
        for(String name:new String[]{"RUYIBANG_CONFIG_DB_URL","RUYIBANG_CONFIG_DB_USER","RUYIBANG_CONFIG_DB_PASSWORD"}){
            String value=System.getenv(name);if(value==null||value.isBlank())return false;
        }
        return true;
    }
    static boolean validUrl(String value){
        return value!=null&&value.matches("jdbc:postgresql://[A-Za-z0-9.-]+(?::[0-9]{1,5})?/[A-Za-z0-9_-]+");
    }
    public static String bootstrapStatus(){
        if(!configured())return "DATABASE_BOOTSTRAP_MISSING";
        if(!validUrl(System.getenv("RUYIBANG_CONFIG_DB_URL")))return "DATABASE_URL_INVALID";
        if(!ROLE.equals(System.getenv("RUYIBANG_CONFIG_DB_USER")))return "DATABASE_USER_INVALID";
        return "READY";
    }
    public static String failureCode(Throwable error){
        for(Throwable cause=error;cause!=null;cause=cause.getCause()){
            if(cause instanceof SQLException sql){
                String safe=sql.getMessage();
                if(safe!=null&&SetOfCodes.contains(safe))return safe;
                String state=sql.getSQLState();
                if("28P01".equals(state)||"28000".equals(state))return "DATABASE_AUTHENTICATION_FAILED";
                if("42501".equals(state))return "DATABASE_PERMISSION_DENIED";
                if("3D000".equals(state))return "DATABASE_NAME_INVALID";
                if("RC001".equals(state))return "DATABASE_IDENTITY_REJECTED";
                if("42P01".equals(state)||"3F000".equals(state))return "DATABASE_SCHEMA_MISSING";
            }
            if(cause instanceof javax.net.ssl.SSLException||cause instanceof java.security.cert.CertificateException)return "DATABASE_TLS_FAILED";
            if(cause instanceof java.net.UnknownHostException)return "DATABASE_HOST_UNRESOLVED";
            if(cause instanceof java.net.SocketTimeoutException)return "DATABASE_TIMEOUT";
        }
        return "DATABASE_CONNECTION_UNAVAILABLE";
    }
    public static Connection open() throws SQLException{
        if(!configured())throw new SQLException("Dedicated configuration connection is not configured");
        String url=System.getenv("RUYIBANG_CONFIG_DB_URL"),user=System.getenv("RUYIBANG_CONFIG_DB_USER");
        if(!validUrl(url)||!ROLE.equals(user))throw new SQLException("Invalid dedicated configuration connection");
        Properties props=new Properties();
        props.setProperty("user",user);props.setProperty("password",System.getenv("RUYIBANG_CONFIG_DB_PASSWORD"));
        props.setProperty("connectTimeout","5");props.setProperty("socketTimeout","10");
        props.setProperty("sslmode","verify-full");
        props.setProperty("sslfactory","org.postgresql.ssl.DefaultJavaSSLFactory");
        Connection connection=null;
        try{
            connection=DriverManager.getConnection(url,props);
            try(var statement=connection.prepareStatement("""
                SELECT current_user=? AND NOT r.rolsuper AND NOT r.rolcreaterole AND NOT r.rolcreatedb
                    AND NOT r.rolbypassrls
                    AND NOT has_any_column_privilege(current_user,'ruyibang_config.environment_variable','SELECT,INSERT,UPDATE')
                    AND NOT has_table_privilege(current_user,'ruyibang_config.environment_variable','DELETE,TRUNCATE')
                    AND NOT has_any_column_privilege(current_user,'ruyibang_config.token_service_environment','SELECT')
                    
                FROM pg_roles r WHERE r.rolname=current_user
                """)){
                statement.setString(1,ROLE);statement.setQueryTimeout(5);
                try(var rows=statement.executeQuery()){if(!rows.next()||!rows.getBoolean(1))throw new SQLException("Restricted identity verification failed","RC001");}
            }
            return connection;
        }catch(Exception e){
            if(connection!=null)try{connection.close();}catch(SQLException ignored){}
            String code=failureCode(e);
            // Only fixed, sanitized diagnostic codes cross the boundary, never the raw exception.
            throw new SQLException(code,switch(code){
                case "DATABASE_AUTHENTICATION_FAILED" -> "28P01";
                case "DATABASE_PERMISSION_DENIED" -> "42501";
                case "DATABASE_NAME_INVALID" -> "3D000";
                case "DATABASE_IDENTITY_REJECTED" -> "RC001";
                case "DATABASE_SCHEMA_MISSING" -> "42P01";
                default -> "08001";
            });
        }
    }
}
