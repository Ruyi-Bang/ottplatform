package RuyiBang.ottPlatform.starcloset;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class StarClosetVisionStateTest {
    @Test void exactPreparedPhotoHasStableFingerprint(){
        byte[] a={1,2,3},b={1,2,3},c={1,2,4};
        String revision=StarClosetVisionState.revision(a);
        assertTrue(revision.matches("[a-f0-9]{64}"));
        assertEquals(revision,StarClosetVisionState.revision(b));
        assertNotEquals(revision,StarClosetVisionState.revision(c));
    }
    @Test void reviewReceivesSupportedDistinctFashionHints() throws Exception {
        var service=new StarClosetVisionService(null,new ObjectMapper(),null);
        var hints=service.parseHints("""
            {"items":[
                {"category":"APPAREL","itemName":"Silk shirt","color":"Navy"},
                {"category":"apparel","itemName":"silk  shirt","color":"navy"},
                {"category":"UNKNOWN","itemName":"Invalid"},
                {"category":"FOOTWEAR","itemName":"Shoes"}
            ]}
            """);
        assertEquals(2,hints.size());
        assertEquals("APPAREL",hints.getFirst().category());
        assertEquals("FOOTWEAR",hints.getLast().category());
    }
}
