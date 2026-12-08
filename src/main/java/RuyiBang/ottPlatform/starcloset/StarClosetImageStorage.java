package RuyiBang.ottPlatform.starcloset;

import jakarta.annotation.PreDestroy;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.web.server.ResponseStatusException;
import software.amazon.awssdk.auth.credentials.AwsBasicCredentials;
import software.amazon.awssdk.auth.credentials.StaticCredentialsProvider;
import software.amazon.awssdk.core.client.config.ClientOverrideConfiguration;
import software.amazon.awssdk.core.sync.RequestBody;
import software.amazon.awssdk.http.urlconnection.UrlConnectionHttpClient;
import software.amazon.awssdk.regions.Region;
import software.amazon.awssdk.services.s3.S3Client;
import software.amazon.awssdk.services.s3.S3Configuration;
import software.amazon.awssdk.services.s3.model.GetObjectRequest;
import software.amazon.awssdk.services.s3.model.PutObjectRequest;
import java.net.URI;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Duration;
import java.util.Arrays;
import java.util.HexFormat;
import java.util.UUID;

/** Private S3-compatible image store. SQL is retained as a rollback copy during migration. */
@Service
public class StarClosetImageStorage {
    private static final Logger log=LoggerFactory.getLogger(StarClosetImageStorage.class);
    private final S3Client client;
    private final String bucket;
    public StarClosetImageStorage(
        @Value("${STARCLOSET_STORAGE_ENABLED:false}") boolean enabled,
        @Value("${STARCLOSET_STORAGE_ENDPOINT:}") String endpoint,
        @Value("${STARCLOSET_STORAGE_REGION:us-east-2}") String region,
        @Value("${STARCLOSET_STORAGE_BUCKET:starcloset-images}") String bucket,
        @Value("${STARCLOSET_STORAGE_ACCESS_KEY:}") String accessKey,
        @Value("${STARCLOSET_STORAGE_SECRET_KEY:}") String secretKey) {
        this.bucket=bucket;
        if(!enabled){client=null;return;}
        if(endpoint.isBlank()||accessKey.isBlank()||secretKey.isBlank()||bucket.isBlank())
            throw new IllegalStateException("StarCloset storage configuration is incomplete");
        URI uri=URI.create(endpoint);
        if(!"https".equals(uri.getScheme())||uri.getHost()==null||uri.getUserInfo()!=null)
            throw new IllegalStateException("Storage endpoint must use HTTPS");
        client=S3Client.builder().endpointOverride(uri).region(Region.of(region))
            .credentialsProvider(StaticCredentialsProvider.create(AwsBasicCredentials.create(accessKey,secretKey)))
            .serviceConfiguration(S3Configuration.builder().pathStyleAccessEnabled(true).build())
            .httpClientBuilder(UrlConnectionHttpClient.builder()
                .connectionTimeout(Duration.ofSeconds(5)).socketTimeout(Duration.ofSeconds(12)))
            .overrideConfiguration(ClientOverrideConfiguration.builder()
                .apiCallTimeout(Duration.ofSeconds(20)).apiCallAttemptTimeout(Duration.ofSeconds(14)).build())
            .build();
    }
    public boolean enabled(){return client!=null;}
    private static String digest(byte[] bytes){
        try{return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(bytes));}
        catch(NoSuchAlgorithmException e){throw new IllegalStateException(e);}
    }
    public String store(String family,UUID id,String variant,byte[] bytes){
        if(!enabled())return null;
        if(bytes==null||bytes.length==0||bytes.length>1024*1024)
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST,"Invalid image size");
        String key=family+"/"+id+"/"+variant+"-"+digest(bytes)+".jpg";
        try {
            client.putObject(PutObjectRequest.builder().bucket(bucket).key(key).contentType("image/jpeg").build(),
                RequestBody.fromBytes(bytes));
            if(!Arrays.equals(bytes,download(key)))throw new IllegalStateException("Stored image verification failed");
            return key;
        }catch(RuntimeException ex){
            if(ex instanceof software.amazon.awssdk.services.s3.model.S3Exception s3){
                String code=s3.awsErrorDetails()==null?"unknown":s3.awsErrorDetails().errorCode();
                log.warn("StarCloset image storage failed: HTTP {}, S3 code {}",s3.statusCode(),code);
            }else log.warn("StarCloset image storage write/verification failed: {}",ex.getClass().getSimpleName());
            throw new ResponseStatusException(HttpStatus.SERVICE_UNAVAILABLE,"Image storage unavailable; no catalog image was replaced");
        }
    }
    private byte[] download(String key){
        return client.getObjectAsBytes(GetObjectRequest.builder().bucket(bucket).key(key).build()).asByteArray();
    }
    public byte[] read(String key,byte[] legacy){
        if(enabled()&&key!=null){
            try{
                byte[] bytes=download(key);
                if(bytes.length>0&&bytes.length<=1024*1024&&key.endsWith("-"+digest(bytes)+".jpg"))return bytes;
                log.warn("StarCloset image checksum mismatch; using legacy copy if present");
            }catch(RuntimeException ex){log.warn("StarCloset image storage read failed: {}",ex.getClass().getSimpleName());}
        }
        if(legacy!=null&&legacy.length>0)return legacy;
        throw new ResponseStatusException(HttpStatus.SERVICE_UNAVAILABLE,"Image is temporarily unavailable");
    }
    @PreDestroy public void close(){if(client!=null)client.close();}
}
