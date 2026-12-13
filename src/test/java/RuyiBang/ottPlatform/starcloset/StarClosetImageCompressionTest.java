package RuyiBang.ottPlatform.starcloset;

import org.junit.jupiter.api.Test;
import org.springframework.web.server.ResponseStatusException;
import javax.imageio.ImageIO;
import java.awt.image.BufferedImage;
import java.io.ByteArrayInputStream;
import java.util.Random;
import static org.junit.jupiter.api.Assertions.*;

class StarClosetImageCompressionTest {
    @Test
    void retriesNoisyImageWithinByteLimitWithoutUpscaling() throws Exception {
        BufferedImage source = new BufferedImage(400, 300, BufferedImage.TYPE_INT_RGB);
        try {
            Random random = new Random(42);
            for (int y = 0; y < source.getHeight(); y++)
                for (int x = 0; x < source.getWidth(); x++)
                    source.setRGB(x, y, random.nextInt(0x1000000));
            var result = StarClosetManualController.compressJpeg(source, 400, 12 * 1024);
            assertTrue(result.bytes().length <= 12 * 1024);
            assertTrue(result.width() <= 400);
            assertTrue(result.height() <= 300);
            BufferedImage decoded = ImageIO.read(new ByteArrayInputStream(result.bytes()));
            assertNotNull(decoded);
            try {
                assertEquals(result.width(), decoded.getWidth());
                assertEquals(result.height(), decoded.getHeight());
            } finally { decoded.flush(); }
        } finally { source.flush(); }
    }

    @Test
    void impossibleLimitDoesNotReturnOversizedJpeg() {
        BufferedImage source = new BufferedImage(1, 1, BufferedImage.TYPE_INT_RGB);
        try {
            var error = assertThrows(ResponseStatusException.class,
                () -> StarClosetManualController.compressJpeg(source, 1, 1));
            assertEquals(413, error.getStatusCode().value());
        } finally { source.flush(); }
    }
}
