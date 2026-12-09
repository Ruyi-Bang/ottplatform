package RuyiBang.ottPlatform.starcloset;

import org.junit.jupiter.api.Test;
import java.awt.Color;
import java.awt.image.BufferedImage;
import java.io.ByteArrayInputStream;
import javax.imageio.ImageIO;
import static org.junit.jupiter.api.Assertions.*;

class StarClosetDisplayThumbnailControllerTest {
    @Test void normalizesStandaloneArtWithoutStretching() throws Exception {
        BufferedImage input=new BufferedImage(200,400,BufferedImage.TYPE_INT_RGB);
        var graphics=input.createGraphics();
        try {graphics.setColor(Color.BLUE);graphics.fillRect(0,0,200,400);}
        finally {graphics.dispose();}
        try {
            var output=StarClosetDisplayThumbnailController.normalize(input);
            assertEquals(800,output.width());
            assertEquals(600,output.height());
            assertTrue(output.bytes().length<=100*1024);
            BufferedImage decoded=ImageIO.read(new ByteArrayInputStream(output.bytes()));
            assertNotNull(decoded);
            try{
                Color center=new Color(decoded.getRGB(400,300));
                Color margin=new Color(decoded.getRGB(20,20));
                assertTrue(center.getBlue()>200&&center.getRed()<40);
                assertTrue(margin.getRed()>220&&margin.getGreen()>220);
            }finally{decoded.flush();}
        }finally{input.flush();}
    }
}
