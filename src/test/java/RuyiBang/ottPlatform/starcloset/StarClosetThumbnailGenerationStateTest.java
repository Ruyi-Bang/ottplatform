package RuyiBang.ottPlatform.starcloset;

import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class StarClosetThumbnailGenerationStateTest {
    @Test void unchangedDescriptorsProduceStableRevision(){
        String prompt=StarClosetThumbnailGenerationController.prompt("APPAREL","Silk shirt","Navy");
        String revision=StarClosetThumbnailGenerationState.revision(prompt);
        assertTrue(revision.matches("[a-f0-9]{64}"));
        assertEquals(revision,StarClosetThumbnailGenerationState.revision(
            StarClosetThumbnailGenerationController.prompt("APPAREL","Silk shirt","Navy")));
        assertNotEquals(revision,StarClosetThumbnailGenerationState.revision(
            StarClosetThumbnailGenerationController.prompt("APPAREL","Silk shirt","Ivory")));
    }
}
