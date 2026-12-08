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
        this.bucket=cleanEnv(bucket);
        if(!enabled){client=null;return;}
        endpoint=cleanEnv(endpoint);
        region=cleanEnv(region);
        accessKey=cleanEnv(accessKey);
        secretKey=cleanEnv(secretKey);
        if(endpoint.isBlank()||accessKey.isBlank()||secretKey.isBlank()||this.bucket.isBlank())
            throw new IllegalStateException("StarCloset storage configuration is incomplete");
        URI uri=URI.create(endpoint);
        if(!"https".equals(uri.getScheme())||uri.getHost()==null||uri.getUserInfo()!=null)
            throw new IllegalStateException("Storage endpoint must use HTTPS");
        final String configuredKey=accessKey;
        final String fingerprint=digest(configuredKey.getBytes(java.nio.charset.StandardCharsets.UTF_8)).substring(0,12);
        log.info("StarCloset S3 configuration: endpointHost={}, region={}, bucket={}, keyFingerprint={}, keyFormatValid={}, secretFormatValid={}",
            uri.getHost(),region,this.bucket,fingerprint,configuredKey.matches("nak_live_[0-9a-fA-F]{32}"),secretKey.startsWith("nsk_live_"));
        client=S3Client.builder().endpointOverride(uri).region(Region.of(region))
            .credentialsProvider(StaticCredentialsProvider.create(AwsBasicCredentials.create(configuredKey,secretKey)))
            .serviceConfiguration(S3Configuration.builder().pathStyleAccessEnabled(true).build())
            .httpClientBuilder(UrlConnectionHttpClient.builder()
                .connectionTimeout(Duration.ofSeconds(5)).socketTimeout(Duration.ofSeconds(12)))
            .overrideConfiguration(ClientOverrideConfiguration.builder()
                .apiCallTimeout(Duration.ofSeconds(20)).apiCallAttemptTimeout(Duration.ofSeconds(14))
                .addExecutionInterceptor(new software.amazon.awssdk.core.interceptor.ExecutionInterceptor(){
                    @Override public void beforeTransmission(
                        software.amazon.awssdk.core.interceptor.Context.BeforeTransmission context,
                        software.amazon.awssdk.core.interceptor.ExecutionAttributes attributes){
                        var request=context.httpRequest();
                        String authorization=request.firstMatchingHeader("Authorization").orElse("");
                        int start=authorization.indexOf("Credential=");
                        int end=start<0?-1:authorization.indexOf('/',start+11);
                        boolean correctKey=end>start+11&&configuredKey.equals(authorization.substring(start+11,end));
                        log.debug("StarCloset S3 request: host={}, configuredKeyUsed={}",request.host(),correctKey);
                        if(!correctKey||!uri.getHost().equalsIgnoreCase(request.host()))
                            log.warn("StarCloset S3 signing check: host={}, expectedHost={}, configuredKeyUsed={}",
                                request.host(),uri.getHost(),correctKey);
                    }
                }).build())
            .build();
    }
    private static String cleanEnv(String value){
        String cleaned=value==null?"":value.strip();
        if(cleaned.length()>=2&&((cleaned.startsWith("\"")&&cleaned.endsWith("\""))||
            (cleaned.startsWith("'")&&cleaned.endsWith("'"))))
            cleaned=cleaned.substring(1,cleaned.length()-1).strip();
        return cleaned;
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
        long start=System.nanoTime();
        try {
            client.putObject(PutObjectRequest.builder().bucket(bucket).key(key).contentType("image/jpeg").build(),
                RequestBody.fromBytes(bytes));
            long putMs=java.util.concurrent.TimeUnit.NANOSECONDS.toMillis(System.nanoTime()-start);
            if(!Arrays.equals(bytes,download(key)))throw new IllegalStateException("Stored image verification failed");
            log.info("StarCloset storage verified: family={}, variant={}, bytes={}, putMs={}, totalMs={}",family,variant,bytes.length,putMs,java.util.concurrent.TimeUnit.NANOSECONDS.toMillis(System.nanoTime()-start));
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
    // Draft thumbnails already have a SQL rollback copy. If it matches the verified S3 key,
    // use that identical content rather than performing another remote GET for the admin grid.
    public byte[] readThumbnail(String key,byte[] legacy){
        if(legacy!=null&&legacy.length>0&&legacy.length<=1024*1024&&
            (key==null||key.endsWith("-"+digest(legacy)+".jpg")))return legacy;
        return read(key,legacy);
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
