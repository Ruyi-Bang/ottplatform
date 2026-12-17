package RuyiBang.ottPlatform.starcloset;

import java.awt.Color;
import java.awt.Graphics2D;
import java.awt.image.BufferedImage;
import java.io.ByteArrayOutputStream;
import javax.imageio.ImageIO;

final class StarClosetPhotoFingerprintFixtures {
    private static void assertEquals(Object expected,Object actual){
        if(!java.util.Objects.equals(expected,actual))
            throw new AssertionError("Expected "+expected+", got "+actual);
    }
    public static void main(String[] args) throws Exception {
        var fixture=new StarClosetPhotoFingerprintFixtures();
        fixture.identicalBytesAreExact();
        fixture.resizedOrReencodedPhotographsAreOnlyPossibleMatches();
        fixture.differentColorsOrAspectRatiosDoNotMatch();
        fixture.uniformImagesAreNotFlaggedByPerceptualHash();
        fixture.reusableReferencePreservesEveryMatchResult();
        System.out.println("5 photo fingerprint fixtures passed");
    }
    private BufferedImage fixture(int width,int height,boolean different){
        BufferedImage image=new BufferedImage(width,height,BufferedImage.TYPE_INT_RGB);
        Graphics2D g=image.createGraphics();
        try{
            g.setColor(different?Color.BLUE:Color.ORANGE);g.fillRect(0,0,width,height);
            g.setColor(Color.BLACK);g.fillRect(width/4,0,width/4,height);
            g.setColor(Color.WHITE);g.fillRect(width/2,height/2,width/2,height/2);
        }finally{g.dispose();}
        return image;
    }
    void identicalBytesAreExact(){
        assertEquals(StarClosetPhotoFingerprint.Match.EXACT_BYTES,StarClosetPhotoFingerprint.compare(new byte[]{1,2,3},null,new byte[]{1,2,3},null));
        assertEquals(StarClosetPhotoFingerprint.Match.UNAVAILABLE,StarClosetPhotoFingerprint.compare(null,null,null,null));
    }
    void resizedOrReencodedPhotographsAreOnlyPossibleMatches() throws Exception {
        var original=fixture(128,192,false);
        var resized=fixture(256,384,false);
        var out=new ByteArrayOutputStream();ImageIO.write(resized,"jpg",out);
        var jpeg=ImageIO.read(new java.io.ByteArrayInputStream(out.toByteArray()));
        assertEquals(StarClosetPhotoFingerprint.Match.POSSIBLE_DUPLICATE,StarClosetPhotoFingerprint.compare(null,original,out.toByteArray(),jpeg));
    }
    void differentColorsOrAspectRatiosDoNotMatch(){
        var original=fixture(128,192,false);
        assertEquals(StarClosetPhotoFingerprint.Match.DIFFERENT,StarClosetPhotoFingerprint.compare(null,original,null,fixture(128,192,true)));
        assertEquals(StarClosetPhotoFingerprint.Match.DIFFERENT,StarClosetPhotoFingerprint.compare(null,original,null,fixture(192,128,false)));
    }
    void uniformImagesAreNotFlaggedByPerceptualHash(){
        var x=new BufferedImage(128,192,BufferedImage.TYPE_INT_RGB);
        var y=new BufferedImage(256,384,BufferedImage.TYPE_INT_RGB);
        assertEquals(StarClosetPhotoFingerprint.Match.DIFFERENT,StarClosetPhotoFingerprint.compare(null,x,null,y));
    }
    void reusableReferencePreservesEveryMatchResult(){
        var image=fixture(128,192,false);
        var same=fixture(256,384,false);
        var other=fixture(128,192,true);
        byte[] bytes={1,2,3};
        var reference=StarClosetPhotoFingerprint.reference(bytes,image);
        assertEquals(StarClosetPhotoFingerprint.Match.EXACT_BYTES,reference.compare(bytes,null));
        assertEquals(StarClosetPhotoFingerprint.Match.POSSIBLE_DUPLICATE,reference.compare(new byte[]{4},same));
        assertEquals(StarClosetPhotoFingerprint.Match.DIFFERENT,reference.compare(null,other));
        assertEquals(StarClosetPhotoFingerprint.Match.UNAVAILABLE,reference.compare(null,null));
    }
}
