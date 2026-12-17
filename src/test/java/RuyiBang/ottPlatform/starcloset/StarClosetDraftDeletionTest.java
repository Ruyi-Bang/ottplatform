package RuyiBang.ottPlatform.starcloset;

import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class StarClosetDraftDeletionTest {
    @Test void deletionRequiresUnchangedWhollyPrivateDraft(){
        assertDoesNotThrow(()->StarClosetDraftController.requireDiscardable(3,3,0));
        assertDoesNotThrow(()->StarClosetDraftController.requireDiscardable(0,0,0));
        for(int expected:new int[]{-1,2,4}){
            var ex=assertThrows(org.springframework.web.server.ResponseStatusException.class,
                ()->StarClosetDraftController.requireDiscardable(expected,3,0));
            assertEquals(409,ex.getStatusCode().value());
        }
        var published=assertThrows(org.springframework.web.server.ResponseStatusException.class,
            ()->StarClosetDraftController.requireDiscardable(3,3,1));
        assertEquals(409,published.getStatusCode().value());
    }
}
