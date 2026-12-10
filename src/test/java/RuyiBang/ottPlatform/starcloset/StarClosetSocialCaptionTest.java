package RuyiBang.ottPlatform.starcloset;

import org.junit.jupiter.api.Test;
import java.util.List;
import java.util.UUID;
import static org.junit.jupiter.api.Assertions.*;

class StarClosetSocialCaptionTest {
    @Test void buildsThreeBoundedOptionsFromPublishedMetadata(){
        UUID event=UUID.randomUUID();
        String url="https://starcloset.online/l/abcdef";
        var items=List.of(new StarClosetSocialController.CaptionItem("Example Name","Example Event","APPAREL","Silk shirt","Example credit","abcdef",2),
            new StarClosetSocialController.CaptionItem("Example Name","Example Event","FOOTWEAR","Shoes","Example credit","abcdef",2));
        var result=StarClosetSocialController.buildSuggestions(event,url,items);
        assertEquals(event,result.eventId());
        assertEquals(2,result.publishedItems());
        assertEquals(3,result.options().size());
        assertTrue(result.hashtags().size()<=5);
        assertTrue(result.hashtags().contains("#ExampleName"));
        assertEquals(List.of("Example credit"),result.photoCredits());
        for(var option:result.options()){
            assertTrue(option.caption().length()<=2200);
            assertTrue(option.caption().contains(url));
        }
        assertTrue(result.options().getFirst().caption().contains("Silk shirt"));
        assertTrue(result.options().getLast().caption().contains("Example credit"));
    }

    @Test void longMetadataRemainsWithinCaptionLimit(){
        var items=java.util.stream.IntStream.range(0,4).mapToObj(n->
            new StarClosetSocialController.CaptionItem("A".repeat(150),"B".repeat(200),"APPAREL",
                n+"C".repeat(149),n+"D".repeat(299),"abcdef",4)).toList();
        var result=StarClosetSocialController.buildSuggestions(UUID.randomUUID(),"https://starcloset.online/l/abcdef",items);
        assertTrue(result.options().stream().allMatch(option->option.caption().length()<=2200));
    }
}
