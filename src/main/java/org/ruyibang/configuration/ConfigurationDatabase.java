package org.ruyibang.configuration;

import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.SQLException;
import java.util.Properties;

/** Dedicated configuration connection; never falls back to the application's datasource. */
public final class ConfigurationDatabase {
    private static final String ROLE="ruyibang_config_ott_runtime";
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
                try(var rows=statement.executeQuery()){if(!rows.next()||!rows.getBoolean(1))throw new SQLException("Restricted identity verification failed");}
            }
            return connection;
        }catch(Exception e){
            if(connection!=null)try{connection.close();}catch(SQLException ignored){}
            throw new SQLException("Dedicated configuration connection unavailable");
        }
    }
}
