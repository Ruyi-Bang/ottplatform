package RuyiBang.ottPlatform.starcloset;

import java.awt.image.BufferedImage;
import java.awt.Graphics2D;
import java.awt.RenderingHints;
import java.awt.Color;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;

/** Local whole-photograph comparison. Never identifies a person or analyzes faces. */
final class StarClosetPhotoFingerprint {
    enum Match { EXACT_BYTES, POSSIBLE_DUPLICATE, DIFFERENT, UNAVAILABLE }
    private static final int SIZE=16;
    private static final int MAX_PIXELS=16_000_000;
    private record Signature(double ratio,int[] rgb,long differenceHash,double texture) {}

    static String exact(byte[] encoded){
        if(encoded==null||encoded.length==0)return null;
        try{return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(encoded));}
        catch(NoSuchAlgorithmException ex){throw new IllegalStateException(ex);}
    }
    static Match compare(byte[] firstBytes,BufferedImage first,byte[] secondBytes,BufferedImage second){
        return reference(firstBytes,first).compare(secondBytes,second);
    }
    /** Compute the uploaded photograph's digest and small signature once per review, not per stored photo. */
    static Reference reference(byte[] encoded,BufferedImage image){
        return new Reference(exact(encoded),signature(image));
    }
    static final class Reference {
        private final String digest;
        private final Signature signature;
        private Reference(String digest,Signature signature){this.digest=digest;this.signature=signature;}
        Match compare(byte[] encoded,BufferedImage image){
            if(digest!=null&&digest.equals(exact(encoded)))return Match.EXACT_BYTES;
            return compareSignatures(signature,signature(image));
        }
    }
    private static Match compareSignatures(Signature x,Signature y){
        if(x==null||y==null)return Match.UNAVAILABLE;
        // Conservative flags: never classify similar scenes as proven duplicates.
        if(Math.min(x.ratio(),y.ratio())/Math.max(x.ratio(),y.ratio())<0.97 ||
           x.texture()<12 || y.texture()<12 ||
           Long.bitCount(x.differenceHash()^y.differenceHash())>5)return Match.DIFFERENT;
        double sum=0;
        for(int i=0;i<x.rgb().length;i++){
            double delta=x.rgb()[i]-y.rgb()[i];sum+=delta*delta;
        }
        return Math.sqrt(sum/x.rgb().length)<=12?Match.POSSIBLE_DUPLICATE:Match.DIFFERENT;
    }
    private static Signature signature(BufferedImage input){
        if(input==null||input.getWidth()<16||input.getHeight()<16||
            (long)input.getWidth()*input.getHeight()>MAX_PIXELS)return null;
        BufferedImage thumb=new BufferedImage(SIZE,SIZE,BufferedImage.TYPE_INT_RGB);
        Graphics2D g=thumb.createGraphics();
        try{
            g.setColor(Color.WHITE);g.fillRect(0,0,SIZE,SIZE);
            g.setRenderingHint(RenderingHints.KEY_INTERPOLATION,RenderingHints.VALUE_INTERPOLATION_BILINEAR);
            g.drawImage(input,0,0,SIZE,SIZE,null);
        }finally{g.dispose();}
        int[] rgb=new int[SIZE*SIZE*3];double total=0,squared=0;long hash=0;
        try{
            for(int y=0;y<SIZE;y++)for(int x=0;x<SIZE;x++){
                int c=thumb.getRGB(x,y),offset=(y*SIZE+x)*3;
                rgb[offset]=(c>>16)&255;rgb[offset+1]=(c>>8)&255;rgb[offset+2]=c&255;
                int v=luma(c);total+=v;squared+=(double)v*v;
            }
            // 64 horizontal comparisons across the whole image, not a facial region.
            for(int y=0;y<8;y++)for(int x=0;x<8;x++){
                hash<<=1;
                if(luma(thumb.getRGB(x*2,y*2))>luma(thumb.getRGB(x*2+1,y*2)))hash|=1;
            }
            double mean=total/(SIZE*SIZE);
            return new Signature((double)input.getWidth()/input.getHeight(),rgb,hash,Math.sqrt(Math.max(0,squared/(SIZE*SIZE)-mean*mean)));
        }finally{thumb.flush();}
    }
    private static int luma(int c){return (299*((c>>16)&255)+587*((c>>8)&255)+114*(c&255))/1000;}
}
