package RuyiBang.ottPlatform.starcloset;

import org.junit.jupiter.api.Test;
import java.io.IOException;
import static org.junit.jupiter.api.Assertions.*;

class StarClosetThumbnailGenerationControllerTest {
    @Test void promptUsesItemDescriptorsAndRequiresIllustration(){
        String prompt=StarClosetThumbnailGenerationController.prompt("BAGS","structured handbag","black");
        assertTrue(prompt.contains("structured handbag"));
        assertTrue(prompt.contains("black"));
        assertTrue(prompt.contains("no logos"));
        assertTrue(prompt.contains("not a photograph of a real person"));
        assertTrue(prompt.length()<2048);
    }
    @Test void rejectInvalidProviderImage(){
        assertThrows(IOException.class,()->StarClosetThumbnailGenerationController.decode(new byte[]{1,2,3}));
        assertThrows(IOException.class,()->StarClosetThumbnailGenerationController.decode(new byte[0]));
    }
}
