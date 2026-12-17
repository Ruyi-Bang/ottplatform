package RuyiBang.ottPlatform.starcloset;

import io.swagger.v3.oas.annotations.security.SecurityRequirement;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import jakarta.validation.constraints.*;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.multipart.MultipartFile;
import org.springframework.web.server.ResponseStatusException;

import javax.imageio.ImageIO;
import javax.imageio.IIOImage;
import javax.imageio.ImageWriteParam;
import javax.imageio.stream.FileImageOutputStream;
import javax.imageio.stream.ImageInputStream;
import java.awt.Graphics2D;
import java.awt.RenderingHints;
import java.awt.image.BufferedImage;
import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.net.URI;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.Base64;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.Semaphore;

/**
 * Manual event editor and deterministic photo cropping. No AI or external image fetches.
 * Only use event photographs that StarCloset has permission to process and publish.
 */
@RestController
@RequestMapping("/api/starcloset/manual")
@PreAuthorize("hasAuthority('ROLE_ADMIN')")
@SecurityRequirement(name = "bearerAuth")
@Tag(name = "StarCloset manual catalog", description = "Manual event and apparel photo editor; no AI")
public class StarClosetManualController {
    static final int CROP_MAX_BYTES = 350 * 1024;
    static final int THUMBNAIL_MAX_BYTES = 80 * 1024;
    static final int COVER_THUMBNAIL_MAX_BYTES = 100 * 1024;
    static final int PREVIEW_MAX_BYTES = 600 * 1024;
    // One shared image-processing slot across preview, extraction and draft operations.
    static final Semaphore IMAGE_SLOTS = new Semaphore(1);
    private final Semaphore slots = IMAGE_SLOTS;
    private final AffiliateLinkProvider affiliateProvider = new AffiliatePreviewService();

    @PostMapping(path = "/extract", consumes = MediaType.MULTIPART_FORM_DATA_VALUE)
    public ExtractResponse extractImage(@Valid @RequestPart("request") ExtractRequest request,
            @RequestPart("image") MultipartFile image) {
        validateHttps(request.sourceUrl());
        if (!request.mediaPermissionConfirmed())
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Confirm permission to use the source photo");
        if (!slots.tryAcquire())
            throw new ResponseStatusException(HttpStatus.TOO_MANY_REQUESTS, "Image processing busy");
        try {
            BufferedImage source = decodeImage(image);
            try { return cropItems(request, source); } finally { source.flush(); }
        } finally {
            slots.release();
        }
    }

    public record PhotoPreview(int sourceWidth, int sourceHeight, String mediaType, String imageBase64) {}

    /** Server-decoded preview shares exactly the same pixel orientation as extraction. */
    @PostMapping(path = "/photo-preview", consumes = MediaType.MULTIPART_FORM_DATA_VALUE)
    public PhotoPreview photoPreview(@RequestPart("image") MultipartFile image) {
        if (!slots.tryAcquire())
            throw new ResponseStatusException(HttpStatus.TOO_MANY_REQUESTS, "Image processing busy");
        try {
            BufferedImage source = decodeImage(image);
            try {
                EncodedJpeg preview = compressJpeg(source, 1800, PREVIEW_MAX_BYTES);
                return new PhotoPreview(source.getWidth(), source.getHeight(), "image/jpeg",
                    Base64.getEncoder().encodeToString(preview.bytes()));
            } finally { source.flush(); }
        } finally { slots.release(); }
    }

    @PostMapping(path = "/affiliate/preview", consumes = MediaType.APPLICATION_JSON_VALUE)
    public LinkResponse previewAffiliateLink(@Valid @RequestBody LinkRequest request) {
        return affiliateProvider.createPreview(request);
    }

    public enum Category { APPAREL, FOOTWEAR, BAGS, JEWELRY, ACCESSORIES }
    public enum MatchType { EXACT, SIMILAR }

    // Empty strings keep the existing NOT NULL database contract without inventing attribution.
    static String optionalPhotoMetadata(String value){return value==null?"":value.strip();}

    public record ExtractRequest(
        @NotBlank @Size(max = 150) String celebrity,
        @NotBlank @Size(max = 200) String event,
        @NotNull @PastOrPresent LocalDate eventDate,
        @NotBlank @Size(max = 2048) String sourceUrl,
        @Size(max = 300) String photoCredit,
        @Size(max = 1000) String mediaRights,
        boolean mediaPermissionConfirmed,
        @NotNull @Size(min = 1, max = 8) List<@NotNull @Valid ItemSelection> items
    ) {
        public ExtractRequest {
            photoCredit=optionalPhotoMetadata(photoCredit);
            mediaRights=optionalPhotoMetadata(mediaRights);
        }
    }

    // Pixel coordinates in the decoded original image, top-left origin.
    // Select coordinates using the server-generated photo-preview (decoded pixel orientation).
    public record ObjectMask(@Min(1) @Max(384) int width,@Min(1) @Max(384) int height,
        @NotBlank @Size(max=24576) String bits) {}

    public record CropRegion(@Min(0) int x, @Min(0) int y,
        @Min(1) int width, @Min(1) int height,@Valid ObjectMask mask) {
        public CropRegion(int x,int y,int width,int height){this(x,y,width,height,null);}
    }

    public record ItemSelection(
        @NotNull Category category,
        @NotBlank @Size(max = 150) String itemName,
        @Size(max = 100) String brand,
        @Size(max = 100) String color,
        @Size(max = 500) String notes,
        @NotNull @Valid CropRegion crop,
        @Valid DraftRetailerMatch retailerMatch,
        Boolean metadataOnly
    ) {
        public ItemSelection(Category category,String itemName,String brand,String color,String notes,CropRegion crop){
            this(category,itemName,brand,color,notes,crop,null,null);
        }
        public ItemSelection(Category category,String itemName,String brand,String color,String notes,CropRegion crop,DraftRetailerMatch retailerMatch){
            this(category,itemName,brand,color,notes,crop,retailerMatch,null);
        }
    }

    public record DraftRetailerMatch(
        @NotBlank @Size(max=2048) String retailerUrl,
        @NotNull MatchType matchType,
        @Size(max=1000) String evidence
    ) {}

    public record CroppedItem(Category category, String itemName, String brand, String color,
        String notes, CropRegion crop, int imageWidth, int imageHeight, String mediaType,
        String imageBase64, String reviewStatus) {}

    public record ExtractResponse(String celebrity, String event, LocalDate eventDate,
        String sourceUrl, String photoCredit, String mediaRights, int sourceWidth, int sourceHeight,
        List<CroppedItem> items, String status) {}

    public record LinkRequest(
        @NotBlank @Size(max = 150) String itemName,
        @NotBlank @Size(max = 2048) String retailerUrl,
        @NotNull MatchType matchType,
        @NotBlank @Size(max = 1000) String reviewEvidence
    ) {}

    public record LinkResponse(String provider, String itemName, String retailerUrl,
        MatchType matchType, String previewUrl, boolean active, String status, String disclosure) {}

    record PreparedItem(ItemSelection selection,EncodedJpeg image,byte[] thumbnail) {}

    // The internal save path keeps binary JPEGs, avoiding base64 round trips and thumbnail re-decoding.
    static List<PreparedItem> prepareItems(ExtractRequest request,BufferedImage source,boolean thumbnails) {
        List<PreparedItem> results=new ArrayList<>();
        long totalBytes=0;
        for(ItemSelection item:request.items()){
            CropRegion region=item.crop();
            if(region.x()<0||region.y()<0||region.width()<1||region.height()<1||
                (long)region.x()+region.width()>source.getWidth()||
                (long)region.y()+region.height()>source.getHeight())
                throw new ResponseStatusException(HttpStatus.BAD_REQUEST,"Crop region lies outside the original image");
            BufferedImage selected=extractSelection(source,region);
            try{
                EncodedJpeg output=compressJpeg(selected,1400,CROP_MAX_BYTES);
                totalBytes+=output.bytes().length;
                if(totalBytes>4L*1024*1024)
                    throw new ResponseStatusException(HttpStatus.PAYLOAD_TOO_LARGE,"Combined cropped images exceed 4 MB");
                byte[] thumb=thumbnails?compressJpeg(selected,Math.min(480,Math.max(output.width(),output.height())),THUMBNAIL_MAX_BYTES).bytes():null;
                results.add(new PreparedItem(item,output,thumb));
            }finally{selected.flush();}
        }
        return List.copyOf(results);
    }

    static ExtractResponse cropItems(ExtractRequest request,BufferedImage source){
        List<CroppedItem> results=new ArrayList<>();
        for(PreparedItem prepared:prepareItems(request,source,false)){
            ItemSelection item=prepared.selection();
            EncodedJpeg output=prepared.image();
            results.add(new CroppedItem(item.category(),item.itemName(),item.brand(),item.color(),item.notes(),item.crop(),
                output.width(),output.height(),"image/jpeg",Base64.getEncoder().encodeToString(output.bytes()),"DRAFT"));
        }
        return new ExtractResponse(request.celebrity(),request.event(),request.eventDate(),request.sourceUrl(),
            request.photoCredit(),request.mediaRights(),source.getWidth(),source.getHeight(),List.copyOf(results),"DRAFT");
    }

    /** Mask is a bounded row-major bitset, MSB first, relative to the exact crop rectangle.
     * Keep source pixels intact and composite excluded pixels onto the warm neutral demo catalog background for JPEG compatibility.
     */
    static BufferedImage extractSelection(BufferedImage source,CropRegion region) {
        BufferedImage selected=source.getSubimage(region.x(),region.y(),region.width(),region.height());
        ObjectMask mask=region.mask();
        if(mask==null)return selected;
        int mw=mask.width(),mh=mask.height();
        if(mw<1||mh<1||mw>384||mh>384||mask.bits()==null||mask.bits().length()>24576)
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST,"Invalid item outline dimensions");
        byte[] bits;
        try{bits=Base64.getDecoder().decode(mask.bits());}
        catch(IllegalArgumentException ex){throw new ResponseStatusException(HttpStatus.BAD_REQUEST,"Invalid item outline encoding");}
        int count=mw*mh;
        if(bits.length!=(count+7)/8)
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST,"Item outline has an incorrect size");
        boolean any=false;
        for(int i=0;i<count;i++)if((bits[i/8]&(128>>(i%8)))!=0){any=true;break;}
        if(!any)throw new ResponseStatusException(HttpStatus.BAD_REQUEST,"The item outline is empty");
        double scale=Math.min(1.0,1400.0/Math.max(region.width(),region.height()));
        int w=Math.max(1,(int)Math.round(region.width()*scale)),h=Math.max(1,(int)Math.round(region.height()*scale));
        BufferedImage output=new BufferedImage(w,h,BufferedImage.TYPE_INT_RGB);
        Graphics2D g=output.createGraphics();
        try{
            g.setRenderingHint(RenderingHints.KEY_INTERPOLATION,RenderingHints.VALUE_INTERPOLATION_BICUBIC);
            g.drawImage(selected,0,0,w,h,null);
        }finally{g.dispose();selected.flush();}
        int[] rgb=((java.awt.image.DataBufferInt)output.getRaster().getDataBuffer()).getData();
        for(int y=0;y<h;y++){
            int my=Math.min(mh-1,(int)((y+0.5)*mh/h));
            for(int x=0;x<w;x++){
                int mx=Math.min(mw-1,(int)((x+0.5)*mw/w)),i=my*mw+mx;
                if((bits[i/8]&(128>>(i%8)))==0)rgb[y*w+x]=0xECE8DF;
            }
        }
        return output;
    }

    record EncodedJpeg(byte[] bytes, int width, int height) {}

    /** Limit actual encoded bytes, not just dimensions. Never upscale or return an oversized JPEG. */
    static EncodedJpeg compressJpeg(BufferedImage source, int maxDimension, int maxBytes) {
        double scale = Math.min(1.0, (double) maxDimension / Math.max(source.getWidth(), source.getHeight()));
        int width = Math.max(1, (int) Math.round(source.getWidth() * scale));
        int height = Math.max(1, (int) Math.round(source.getHeight() * scale));
        final float[] qualities = {0.94f, 0.90f, 0.85f, 0.78f, 0.70f, 0.60f, 0.50f};
        try {
            for (int pass = 0; pass < 12; pass++) {
                boolean reuse=source.getType()==BufferedImage.TYPE_INT_RGB&&source.getWidth()==width&&source.getHeight()==height;
                BufferedImage output=reuse?source:new BufferedImage(width,height,BufferedImage.TYPE_INT_RGB);
                if(!reuse){
                    Graphics2D graphics=output.createGraphics();
                    try{
                        graphics.setColor(java.awt.Color.WHITE);graphics.fillRect(0,0,width,height);
                        graphics.setRenderingHint(RenderingHints.KEY_INTERPOLATION,RenderingHints.VALUE_INTERPOLATION_BICUBIC);
                        graphics.drawImage(source,0,0,width,height,null);
                    }finally{graphics.dispose();}
                }
                try {
                    for (float quality : qualities) {
                        byte[] bytes = encodeJpeg(output, quality, maxBytes);
                        if (bytes != null) return new EncodedJpeg(bytes, width, height);
                    }
                } finally { if(!reuse)output.flush(); }
                if (width == 1 && height == 1) break;
                width = Math.max(1, (int) Math.floor(width * 0.75));
                height = Math.max(1, (int) Math.floor(height * 0.75));
            }
        } catch (IOException ex) {
            throw new ResponseStatusException(HttpStatus.INTERNAL_SERVER_ERROR, "Could not encode JPEG");
        }
        throw new ResponseStatusException(HttpStatus.PAYLOAD_TOO_LARGE, "Could not compress image within the required byte limit");
    }

    // JPEG retries can produce multi-megabyte encodings. Keep unsuccessful trials
    // off the heap, and only allocate a byte array once the size limit is satisfied.
    private static byte[] encodeJpeg(BufferedImage source, float quality, int maxBytes) throws IOException {
        Path temporary = Files.createTempFile("starcloset-jpeg-", ".jpg");
        try {
            var writers = ImageIO.getImageWritersByFormatName("jpeg");
            if (!writers.hasNext()) throw new IOException("JPEG encoder unavailable");
            var writer = writers.next();
            try (FileImageOutputStream stream = new FileImageOutputStream(temporary.toFile())) {
                writer.setOutput(stream);
                ImageWriteParam params = writer.getDefaultWriteParam();
                params.setCompressionMode(ImageWriteParam.MODE_EXPLICIT);
                params.setCompressionQuality(quality);
                writer.write(null, new IIOImage(source, null, null), params);
            } finally { writer.dispose(); }
            if (Files.size(temporary) > maxBytes) return null;
            return Files.readAllBytes(temporary);
        } finally {
            Files.deleteIfExists(temporary);
        }
    }

    static BufferedImage decodeImage(MultipartFile image) {
        final long maxBytes = 5L * 1024 * 1024;
        if (image.isEmpty()) throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Photo is required");
        if (image.getSize() > maxBytes)
            throw new ResponseStatusException(HttpStatus.PAYLOAD_TOO_LARGE, "Photo limit is 5 MB");
        try {
            byte[] data = image.getBytes();
            if (data.length > maxBytes)
                throw new ResponseStatusException(HttpStatus.PAYLOAD_TOO_LARGE, "Photo limit is 5 MB");
            try (ImageInputStream stream = ImageIO.createImageInputStream(new ByteArrayInputStream(data))) {
                if (stream == null) throw new IOException();
                var readers = ImageIO.getImageReaders(stream);
                if (!readers.hasNext()) throw new IOException();
                var reader = readers.next();
                try {
                    reader.setInput(stream, true, true);
                    String format = reader.getFormatName().toLowerCase(Locale.ROOT);
                    if (!format.equals("jpeg") && !format.equals("jpg") && !format.equals("png"))
                        throw new IOException();
                    int width = reader.getWidth(0), height = reader.getHeight(0);
                    if (width < 1 || height < 1 || (long) width * height > 16_000_000)
                        throw new ResponseStatusException(HttpStatus.PAYLOAD_TOO_LARGE, "Photo limit is 16 megapixels");
                    BufferedImage source = reader.read(0);
                    if (source == null) throw new IOException();
                    return source;
                } finally { reader.dispose(); }
            }
        } catch (IOException | IllegalArgumentException ex) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Supply a valid JPEG or PNG photo");
        }
    }

    // Encode copied path/query characters that browsers accept but java.net.URI rejects.
    // Never rewrite the authority, decode existing escapes, or turn a fragment into a path.
    static String escapeHttpsTail(String value) {
        if(!value.regionMatches(true,0,"https://",0,8))return value;
        int start=8;
        while(start<value.length()&&"/?#".indexOf(value.charAt(start))<0)start++;
        StringBuilder out=new StringBuilder(value.substring(0,start));
        for(int i=start;i<value.length();){
            int cp=value.codePointAt(i);i+=Character.charCount(cp);
            if(Character.isISOControl(cp)||cp=='\\')throw new IllegalArgumentException("Invalid control or backslash");
            if(cp<128&&(Character.isLetterOrDigit(cp)||"-._~:/?#@!$&'()*+,;=%".indexOf(cp)>=0)){
                out.appendCodePoint(cp);
            }else{
                byte[] bytes=new String(Character.toChars(cp)).getBytes(StandardCharsets.UTF_8);
                for(byte b:bytes)out.append('%').append(java.util.HexFormat.of().withUpperCase().toHexDigits(b));
            }
        }
        return out.toString();
    }

    static URI validateHttps(String input) {
        if(input==null||input.isBlank())
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST,"Source or product URL is required. Enter a public https:// web address.");
        URI uri;
        try {uri=URI.create(escapeHttpsTail(input.strip()));}
        catch(IllegalArgumentException ex){
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST,"Invalid URL format. Paste a complete HTTPS link without spaces or unsupported characters.");
        }
        if(!"https".equalsIgnoreCase(uri.getScheme()))
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST,"Use an HTTPS URL beginning with https://.");
        if(uri.getRawUserInfo()!=null)
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST,"Remove the username or password embedded in the URL.");
        if(uri.getRawFragment()!=null)
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST,"Remove the #fragment from the URL.");
        String host=uri.getHost();
        if(host==null)
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST,"The URL must include a valid public domain name.");
        String lower=host.toLowerCase(Locale.ROOT);
        if(host.endsWith(".")||!host.contains(".")||host.matches("[0-9.]+")||host.contains(":")||
                lower.endsWith(".localhost")||lower.endsWith(".local")||lower.endsWith(".internal"))
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST,"Use a public website domain, not a local or numeric network address.");
        if(uri.getPort()!=-1&&uri.getPort()!=443)
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST,"Use the standard HTTPS port (443).");
        if(uri.toASCIIString().length()>2048)
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST,"The encoded URL exceeds 2048 characters. Use a shorter public link.");
        return uri;
    }

    /** Future official provider adapters require approved merchant and publisher accounts. */
    interface AffiliateLinkProvider {
        LinkResponse createPreview(LinkRequest request);
    }

    static final class AffiliatePreviewService implements AffiliateLinkProvider {
        @Override
        public LinkResponse createPreview(LinkRequest request) {
            String target = validateHttps(request.retailerUrl()).toASCIIString();
            String preview = "https://affiliate.example.invalid/preview?destination=" +
                URLEncoder.encode(target, StandardCharsets.UTF_8);
            return new LinkResponse("DEMO", request.itemName(), target, request.matchType(),
                preview, false, "PREVIEW_ONLY",
                "Sample link only. Future qualifying purchases through approved affiliate links may earn StarCloset a commission.");
        }
    }
}
