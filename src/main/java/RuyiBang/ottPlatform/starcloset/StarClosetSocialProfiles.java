package RuyiBang.ottPlatform.starcloset;

import java.net.URI;
import java.util.Locale;
import java.util.Set;
import org.springframework.http.HttpStatus;
import org.springframework.web.server.ResponseStatusException;

/** Public profile references only; no authentication, scraping or ingestion permissions. */
final class StarClosetSocialProfiles {
    private StarClosetSocialProfiles() {}
    record Profile(String platform,String handle,String url) {}
    static final Set<String> PLATFORMS=Set.of("instagram","x","facebook","tiktok","youtube","threads","snapchat");
    static Profile parse(String platform,String input) {
        if(platform==null||input==null)throw invalid();
        platform=platform.trim().toLowerCase(Locale.ROOT);
        if(!PLATFORMS.contains(platform))throw invalid();
        // Mobile share/copy commonly omits the scheme or adds whitespace and tracking parameters.
        String handle=input.strip().replaceAll("^[\\u00a0\\u200b\\ufeff]+|[\\u00a0\\u200b\\ufeff]+$","").strip();
        if(handle.startsWith("//"))handle="https:"+handle;
        if(handle.matches("(?i)^[a-z0-9.-]+\\.[a-z]{2,}/.*"))handle="https://"+handle;
        if(handle.regionMatches(true,0,"https://",0,8)||handle.regionMatches(true,0,"http://",0,7)){
            URI uri;
            try{uri=URI.create(handle);}catch(IllegalArgumentException ex){throw invalid();}
            if(!"https".equalsIgnoreCase(uri.getScheme())||uri.getHost()==null||uri.getUserInfo()!=null||uri.getPort()!=-1)throw invalid();
            String host=uri.getHost().toLowerCase(Locale.ROOT);
            String path=uri.getPath();
            if(!allowedHost(platform,host))throw new ResponseStatusException(HttpStatus.BAD_REQUEST,"The link does not match the selected social media platform. Choose the correct platform or enter the @username.");
            if(path==null)throw invalid();
            // Accept public account paths, not posts, videos or arbitrary redirects.
            path=path.replaceFirst("/+$","");
            if(platform.equals("snapchat")){
                if(!path.startsWith("/add/"))throw invalid();
                handle=path.substring(5);
            }else{
                if(!path.startsWith("/"))throw invalid();
                handle=path.substring(1);
                if(Set.of("youtube","tiktok","threads").contains(platform)&&!handle.startsWith("@"))throw invalid();
            }
        }
        if(handle.startsWith("@"))handle=handle.substring(1);
        handle=handle.replaceFirst("/+$","");
        if(!valid(platform,handle))throw invalid();
        return new Profile(platform,handle,url(platform,handle));
    }
    static boolean valid(String platform,String handle){
        if(platform==null||handle==null||!PLATFORMS.contains(platform)||handle.equals(".")||handle.equals(".."))return false;
        if(Set.of("home","explore","search","login","signup","settings","intent","share","watch","reels","reel","stories","p","tv","accounts","privacy","terms","about","help","discover","channel","user","add","profile.php").contains(handle.toLowerCase(Locale.ROOT)))return false;
        return switch(platform){
            case "instagram" -> handle.matches("[A-Za-z0-9_.]{1,30}");
            case "x" -> handle.matches("[A-Za-z0-9_]{1,15}");
            case "facebook" -> handle.matches("[A-Za-z0-9.]{1,80}");
            case "tiktok","threads" -> handle.matches("[A-Za-z0-9_.]{1,30}");
            case "youtube" -> handle.matches("[A-Za-z0-9_.-]{1,30}");
            case "snapchat" -> handle.matches("[A-Za-z0-9_.-]{1,30}");
            default -> false;
        };
    }
    private static boolean allowedHost(String platform,String host){
        return switch(platform){
            case "instagram" -> Set.of("instagram.com","www.instagram.com").contains(host);
            case "x" -> Set.of("x.com","www.x.com","twitter.com","www.twitter.com").contains(host);
            case "facebook" -> Set.of("facebook.com","www.facebook.com","m.facebook.com").contains(host);
            case "tiktok" -> Set.of("tiktok.com","www.tiktok.com").contains(host);
            case "youtube" -> Set.of("youtube.com","www.youtube.com","m.youtube.com").contains(host);
            case "threads" -> Set.of("threads.net","www.threads.net","threads.com","www.threads.com").contains(host);
            case "snapchat" -> Set.of("snapchat.com","www.snapchat.com").contains(host);
            default -> false;
        };
    }
    static String url(String platform,String handle){
        if(!valid(platform,handle))throw invalid();
        return switch(platform){
            case "instagram" -> "https://www.instagram.com/"+handle+"/";
            case "x" -> "https://x.com/"+handle;
            case "facebook" -> "https://www.facebook.com/"+handle;
            case "tiktok" -> "https://www.tiktok.com/@"+handle;
            case "youtube" -> "https://www.youtube.com/@"+handle;
            case "threads" -> "https://www.threads.com/@"+handle;
            case "snapchat" -> "https://www.snapchat.com/add/"+handle;
            default -> throw invalid();
        };
    }
    private static ResponseStatusException invalid(){return new ResponseStatusException(HttpStatus.BAD_REQUEST,"Enter the public @username or a profile URL (for example, instagram.com/username). Post, reel and share links are not account profiles.");}
}
