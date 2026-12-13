package RuyiBang.ottPlatform.starcloset;
import org.junit.jupiter.api.Test;
import org.springframework.web.server.ResponseStatusException;
import static org.junit.jupiter.api.Assertions.*;
class StarClosetSocialProfilesTest {
    @Test void canonicalProfileLinks(){
        assertEquals("https://www.instagram.com/example/",StarClosetSocialProfiles.parse("instagram","@example").url());
        assertEquals("https://x.com/example",StarClosetSocialProfiles.parse("x","https://twitter.com/example").url());
        assertEquals("https://www.youtube.com/@example",StarClosetSocialProfiles.parse("youtube","https://www.youtube.com/@example").url());
        assertEquals("https://www.tiktok.com/@example",StarClosetSocialProfiles.parse("tiktok","@example").url());
        assertEquals("https://www.snapchat.com/add/example",StarClosetSocialProfiles.parse("snapchat","https://www.snapchat.com/add/example").url());
    }
    @Test void acceptsMobileCopiedProfileFormats(){
        for(String value:new String[]{"instagram.com/example","www.instagram.com/example/?igsh=abc","https://www.instagram.com/example/?igsh=abc","//instagram.com/example/","HTTPS://INSTAGRAM.COM/example/","  @example  ","\\u200b@example\\u00a0","example/"})
            assertEquals("https://www.instagram.com/example/",StarClosetSocialProfiles.parse("instagram",value).url(),value);
    }
    @Test void rejectsNonProfileOrWrongHost(){
        for(String value:new String[]{"https://instagram.com.evil.example/name","https://instagram.com/p/example","https://instagram.com@evil.example/name","https://instagram.com:444/example","https://instagram.com/accounts","../name","http://instagram.com/example"})
            assertThrows(ResponseStatusException.class,()->StarClosetSocialProfiles.parse("instagram",value));
        assertThrows(ResponseStatusException.class,()->StarClosetSocialProfiles.parse("youtube","https://www.youtube.com/watch?v=123"));
        assertThrows(ResponseStatusException.class,()->StarClosetSocialProfiles.parse("unknown","example"));
    }
}
