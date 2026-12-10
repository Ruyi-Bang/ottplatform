package RuyiBang.ottPlatform.ai;

import com.fasterxml.jackson.databind.JsonNode;
import org.springframework.http.*;
import org.springframework.http.client.SimpleClientHttpRequestFactory;
import org.springframework.stereotype.Service;
import org.springframework.web.client.RestTemplate;
import org.springframework.web.util.UriComponentsBuilder;
import java.io.IOException;
import java.util.*;
import static RuyiBang.ottPlatform.ai.AiOrchestrationService.*;

/** Shared, bounded provider transport. The cost gate is called immediately before every outbound request. */
@Service
public class AiProviderClient {
    private final AiOrchestrationService orchestration;
    private final RestTemplate client;
    public AiProviderClient(AiOrchestrationService orchestration) {
        this.orchestration = orchestration;
        var factory = new SimpleClientHttpRequestFactory() {
            @Override protected void prepareConnection(java.net.HttpURLConnection connection, String method) throws IOException {
                super.prepareConnection(connection, method);
                connection.setInstanceFollowRedirects(false);
            }
        };
        factory.setConnectTimeout(4000);
        factory.setReadTimeout(20000);
        this.client = new RestTemplate(factory);
    }

    static Long tokenCount(JsonNode value){
        return value.isIntegralNumber()&&value.canConvertToLong()&&value.longValue()>=0&&value.longValue()<=100000000L?value.longValue():null;
    }
    private static final class Observation{
        Long input,output;Integer images;
        void usage(JsonNode response){
            if(response==null)return;
            JsonNode usage=response.path("usage");
            input=tokenCount(usage.path("prompt_tokens"));output=tokenCount(usage.path("completion_tokens"));
        }
    }
    private <T> Optional<T> tracked(Route route,java.util.function.Function<Observation,Optional<T>> request){
        return tracked(route,false,request);
    }
    private <T> Optional<T> tracked(Route route,boolean paidTest,java.util.function.Function<Observation,Optional<T>> request){
        var reservation=paidTest?orchestration.reservePaidTextTest(route):orchestration.reserveTracked(route);
        if(reservation.isEmpty())return Optional.empty();
        long start=System.nanoTime();Observation observation=new Observation();
        String outcome="INVALID_RESPONSE";Integer status=null;
        try{
            Optional<T> result=request.apply(observation);
            if(result.isPresent())outcome="RESPONSE_RECEIVED";
            return result;
        }catch(org.springframework.web.client.RestClientResponseException ex){
            outcome="HTTP_ERROR";status=ex.getStatusCode().value();throw ex;
        }catch(org.springframework.web.client.ResourceAccessException ex){
            outcome="TRANSPORT_ERROR";throw ex;
        }catch(RuntimeException ex){
            outcome="CLIENT_ERROR";throw ex;
        }finally{
            orchestration.finishTracked(reservation.get(),outcome,(System.nanoTime()-start)/1000000L,
                observation.input,observation.output,observation.images,status);
        }
    }

    /** OpenAI is wired but remains ineligible under strict zero-additional-spend policy. */
    public Optional<JsonNode> vision(Route route, String instruction, byte[] jpeg) {
        if (route.capability()!=Capability.VISION || jpeg==null || jpeg.length==0 || jpeg.length>300*1024 ||
            instruction==null || instruction.length()>8000) return Optional.empty();
        String endpoint = switch(route.provider()) {
            case OPENAI -> "https://api.openai.com/v1/chat/completions";
            case GEMINI -> "https://generativelanguage.googleapis.com/v1beta/openai/chat/completions";
            case GROQ -> "https://api.groq.com/openai/v1/chat/completions";
            case OPENROUTER -> "https://openrouter.ai/api/v1/chat/completions";
            default -> null;
        };
        if (endpoint==null) return Optional.empty();
        return tracked(route,observation->{
        String dataUrl="data:image/jpeg;base64,"+Base64.getEncoder().encodeToString(jpeg);
        List<Map<String,Object>> parts=List.of(Map.of("type","text","text",instruction),
            Map.of("type","image_url","image_url",Map.of("url",dataUrl)));
        Map<String,Object> body=new LinkedHashMap<>();
        body.put("model",route.model());
        body.put("messages",List.of(Map.of("role","user","content",parts)));
        body.put(route.provider()==Provider.OPENAI?"max_completion_tokens":"max_tokens",1200);
        body.put("stream",false);
        HttpHeaders headers=new HttpHeaders();
        headers.setBearerAuth(orchestration.credential(route.provider()));
        headers.setContentType(MediaType.APPLICATION_JSON);
        headers.setAccept(List.of(MediaType.APPLICATION_JSON));
        JsonNode json=client.postForObject(endpoint,new HttpEntity<>(body,headers),JsonNode.class);
        observation.usage(json);
        return Optional.ofNullable(json);
        });
    }

    /** One bounded text inference, without provider tools or automatic retries. */
    public Optional<String> text(Route route,String instruction,String data){
        return text(route,instruction,data,false);
    }
    public Optional<String> textTest(Route route,String instruction,String data){
        if(route.provider()!=Provider.OPENAI)return Optional.empty();
        return text(route,instruction,data,true);
    }
    private Optional<String> text(Route route,String instruction,String data,boolean paidTest){
        if(route.capability()!=Capability.TEXT||instruction==null||instruction.isBlank()||
            instruction.length()>4000||data==null||data.length()>12000)return Optional.empty();
        String endpoint=switch(route.provider()){
            case GEMINI -> "https://generativelanguage.googleapis.com/v1beta/openai/chat/completions";
            case GROQ -> "https://api.groq.com/openai/v1/chat/completions";
            case OPENROUTER -> "https://openrouter.ai/api/v1/chat/completions";
            case OPENAI -> "https://api.openai.com/v1/chat/completions";
            default -> null;
        };
        if(endpoint==null)return Optional.empty();
        return tracked(route,paidTest,observation->{
        HttpHeaders headers=new HttpHeaders();
        headers.setBearerAuth(orchestration.credential(route.provider()));
        headers.setContentType(MediaType.APPLICATION_JSON);
        headers.setAccept(List.of(MediaType.APPLICATION_JSON));
        Map<String,Object> body=new LinkedHashMap<>();
        body.put("model",route.model());
        body.put("messages",List.of(Map.of("role","system","content",instruction),Map.of("role","user","content",data)));
        body.put(route.provider()==Provider.OPENAI?"max_completion_tokens":"max_tokens",900);
        body.put("stream",false);
        var mapper=new com.fasterxml.jackson.databind.ObjectMapper();
        byte[] response=client.execute(java.net.URI.create(endpoint),HttpMethod.POST,request->{
            request.getHeaders().putAll(headers);
            mapper.writeValue(request.getBody(),body);
        },reply->reply.getBody().readNBytes(256*1024+1));
        if(response==null||response.length>256*1024)return Optional.empty();
        try{
            JsonNode json=mapper.readTree(response);
            if(json==null)return Optional.empty();
            observation.usage(json);
            String content=json.path("choices").path(0).path("message").path("content").asText("");
            return content.isBlank()||content.length()>8000?Optional.empty():Optional.of(content);
        }catch(IOException ex){return Optional.empty();}
        });
    }

    /** Text-to-image only: no source photograph, retailer credentials or personal details leave the service. */
    public Optional<byte[]> generateImage(Route route,String prompt) {
        if(route.provider()!=Provider.CLOUDFLARE || route.capability()!=Capability.IMAGE ||
            !FLUX_MODEL.equals(route.model()) || prompt==null || prompt.isBlank() || prompt.length()>2048)
            return Optional.empty();
        String account=orchestration.cloudflareAccountId();
        if(!account.matches("[a-fA-F0-9]{32}"))return Optional.empty();
        return tracked(route,observation->{
        var uri=java.net.URI.create("https://api.cloudflare.com/client/v4/accounts/"+account+"/ai/run/"+FLUX_MODEL);
        HttpHeaders headers=new HttpHeaders();
        headers.setBearerAuth(orchestration.credential(route.provider()));
        headers.setContentType(MediaType.APPLICATION_JSON);
        headers.setAccept(List.of(MediaType.APPLICATION_JSON));
        // Bound the response before parsing. Never fetch arbitrary returned URLs.
        byte[] response=client.execute(uri,HttpMethod.POST,request->{
            request.getHeaders().putAll(headers);
            var mapper=new com.fasterxml.jackson.databind.ObjectMapper();
            mapper.writeValue(request.getBody(),Map.of("prompt",prompt,"steps",4));
        },reply->reply.getBody().readNBytes(8*1024*1024+1));
        if(response==null||response.length>8*1024*1024)return Optional.empty();
        try{
            JsonNode json=new com.fasterxml.jackson.databind.ObjectMapper().readTree(response);
            if(json==null||!json.path("success").asBoolean(false))return Optional.empty();
            Optional<byte[]> image=decodeGeneratedImage(json.path("result").path("image").asText(""));
            if(image.isPresent())observation.images=1;
            return image;
        }catch(IOException ex){return Optional.empty();}
        });
    }

    static Optional<byte[]> decodeGeneratedImage(String encoded){
        if(encoded==null||encoded.isBlank()||encoded.length()>7*1024*1024)return Optional.empty();
        try{
            byte[] image=Base64.getDecoder().decode(encoded);
            return image.length>0&&image.length<=5*1024*1024?Optional.of(image):Optional.empty();
        }catch(IllegalArgumentException ex){return Optional.empty();}
    }

    /** Image discovery uses the existing verified Brave account and shared quota. */
    public Optional<JsonNode> eventImages(Route route,String query) {
        if(route.provider()!=Provider.BRAVE||route.capability()!=Capability.SEARCH||query==null||query.isBlank()||query.length()>350)return Optional.empty();
        return tracked(route,observation->{
            var uri=UriComponentsBuilder.fromUriString("https://api.search.brave.com/res/v1/images/search")
                .queryParam("q","{query}").queryParam("count",12).queryParam("safesearch","strict")
                .encode().buildAndExpand(query).toUri();
            HttpHeaders headers=new HttpHeaders();
            headers.setAccept(List.of(MediaType.APPLICATION_JSON));
            headers.set("X-Subscription-Token",orchestration.credential(route.provider()));
            return Optional.ofNullable(client.exchange(uri,HttpMethod.GET,new HttpEntity<Void>(headers),JsonNode.class).getBody());
        });
    }

    public Optional<Map<?,?>> search(Route route,String query) {
        if(route.provider()!=Provider.BRAVE || route.capability()!=Capability.SEARCH || query==null ||
            query.isBlank() || query.length()>1500) return Optional.empty();
        return tracked(route,observation->{
        var uri=UriComponentsBuilder.fromUriString("https://api.search.brave.com/res/v1/web/search")
            .queryParam("q","{query}").queryParam("count",15).queryParam("safesearch","strict")
            .encode().buildAndExpand(query).toUri();
        HttpHeaders headers=new HttpHeaders();
        headers.setAccept(List.of(MediaType.APPLICATION_JSON));
        headers.set("X-Subscription-Token",orchestration.credential(route.provider()));
        return Optional.ofNullable(client.exchange(uri,HttpMethod.GET,new HttpEntity<Void>(headers),Map.class).getBody());
        });
    }
}
