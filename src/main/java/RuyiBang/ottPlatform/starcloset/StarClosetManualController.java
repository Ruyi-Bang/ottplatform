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
import javax.imageio.stream.ImageInputStream;
import java.awt.Graphics2D;
import java.awt.RenderingHints;
import java.awt.image.BufferedImage;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.net.URI;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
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
    private final Semaphore slots = new Semaphore(2);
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
            return cropItems(request, source);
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
                double scale = Math.min(1.0, 1400.0 / Math.max(source.getWidth(), source.getHeight()));
                int width = Math.max(1, (int)Math.round(source.getWidth() * scale));
                int height = Math.max(1, (int)Math.round(source.getHeight() * scale));
                BufferedImage preview = new BufferedImage(width, height, BufferedImage.TYPE_INT_RGB);
                Graphics2D graphics = preview.createGraphics();
                try {
                    graphics.setColor(java.awt.Color.WHITE);
                    graphics.fillRect(0, 0, width, height);
                    graphics.setRenderingHint(RenderingHints.KEY_INTERPOLATION, RenderingHints.VALUE_INTERPOLATION_BILINEAR);
                    graphics.drawImage(source, 0, 0, width, height, null);
                } finally { graphics.dispose(); }
                try (ByteArrayOutputStream buffer = new ByteArrayOutputStream()) {
                    if (!ImageIO.write(preview, "jpeg", buffer)) throw new IOException("JPEG encoder unavailable");
                    return new PhotoPreview(source.getWidth(),source.getHeight(),"image/jpeg",
                        Base64.getEncoder().encodeToString(buffer.toByteArray()));
                } catch (IOException ex) {
                    throw new ResponseStatusException(HttpStatus.INTERNAL_SERVER_ERROR,"Could not create photo preview");
                } finally { preview.flush(); }
            } finally { source.flush(); }
        } finally { slots.release(); }
    }

    @PostMapping(path = "/affiliate/preview", consumes = MediaType.APPLICATION_JSON_VALUE)
    public LinkResponse previewAffiliateLink(@Valid @RequestBody LinkRequest request) {
        return affiliateProvider.createPreview(request);
    }

    public enum Category { APPAREL, FOOTWEAR, BAGS, JEWELRY, ACCESSORIES }
    public enum MatchType { EXACT, SIMILAR }

    public record ExtractRequest(
        @NotBlank @Size(max = 150) String celebrity,
        @NotBlank @Size(max = 200) String event,
        @NotNull @PastOrPresent LocalDate eventDate,
        @NotBlank @Size(max = 2048) String sourceUrl,
        @NotBlank @Size(max = 300) String photoCredit,
        @NotBlank @Size(max = 1000) String mediaRights,
        boolean mediaPermissionConfirmed,
        @NotNull @Size(min = 1, max = 8) List<@NotNull @Valid ItemSelection> items
    ) {}

    // Pixel coordinates in the decoded original image, top-left origin.
    // Select coordinates using the server-generated photo-preview (decoded pixel orientation).
    public record CropRegion(@Min(0) int x, @Min(0) int y,
        @Min(1) int width, @Min(1) int height) {}

    public record ItemSelection(
        @NotNull Category category,
        @NotBlank @Size(max = 150) String itemName,
        @Size(max = 100) String brand,
        @Size(max = 100) String color,
        @Size(max = 500) String notes,
        @NotNull @Valid CropRegion crop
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

    static ExtractResponse cropItems(ExtractRequest request, BufferedImage source) {
        List<CroppedItem> results = new ArrayList<>();
        long totalBytes = 0;
        for (ItemSelection item : request.items()) {
            CropRegion region = item.crop();
            if (region.x() < 0 || region.y() < 0 || region.width() < 1 || region.height() < 1 ||
                (long) region.x() + region.width() > source.getWidth() ||
                (long) region.y() + region.height() > source.getHeight())
                throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Crop region lies outside the original image");
            BufferedImage selected = source.getSubimage(region.x(), region.y(), region.width(), region.height());
            double scale = Math.min(1.0, 1024.0 / Math.max(region.width(), region.height()));
            int width = Math.max(1, (int) Math.round(region.width() * scale));
            int height = Math.max(1, (int) Math.round(region.height() * scale));
            BufferedImage output = new BufferedImage(width, height, BufferedImage.TYPE_INT_RGB);
            Graphics2D graphics = output.createGraphics();
            try {
                graphics.setColor(java.awt.Color.WHITE);
                graphics.fillRect(0, 0, width, height);
                graphics.setRenderingHint(RenderingHints.KEY_INTERPOLATION, RenderingHints.VALUE_INTERPOLATION_BILINEAR);
                graphics.drawImage(selected, 0, 0, width, height, null);
            } finally { graphics.dispose(); }
            try (ByteArrayOutputStream bytes = new ByteArrayOutputStream()) {
                if (!ImageIO.write(output, "jpeg", bytes)) throw new IOException("JPEG encoder unavailable");
                totalBytes += bytes.size();
                if (totalBytes > 4L * 1024 * 1024)
                    throw new ResponseStatusException(HttpStatus.PAYLOAD_TOO_LARGE, "Combined cropped images exceed 4 MB");
                results.add(new CroppedItem(item.category(), item.itemName(), item.brand(), item.color(),
                    item.notes(), region, width, height, "image/jpeg",
                    Base64.getEncoder().encodeToString(bytes.toByteArray()), "DRAFT"));
            } catch (IOException ex) {
                throw new ResponseStatusException(HttpStatus.INTERNAL_SERVER_ERROR, "Could not encode cropped photo");
            } finally { output.flush(); }
        }
        return new ExtractResponse(request.celebrity(), request.event(), request.eventDate(), request.sourceUrl(),
            request.photoCredit(), request.mediaRights(), source.getWidth(), source.getHeight(),
            List.copyOf(results), "DRAFT");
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

    static URI validateHttps(String input) {
        try {
            URI uri = URI.create(input);
            String host = uri.getHost();
            if (!"https".equalsIgnoreCase(uri.getScheme()) || host == null ||
                    uri.getUserInfo() != null || (uri.getPort() != -1 && uri.getPort() != 443) ||
                    host.endsWith(".") || !host.contains(".") || host.matches("[0-9.]+") ||
                    host.toLowerCase(Locale.ROOT).endsWith(".localhost") ||
                    host.toLowerCase(Locale.ROOT).endsWith(".local") ||
                    host.toLowerCase(Locale.ROOT).endsWith(".internal") ||
                    uri.getRawFragment() != null) throw new IllegalArgumentException();
            return uri;
        } catch (IllegalArgumentException | NullPointerException ex) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST,
                "Provide a public HTTPS URL without credentials or a fragment");
        }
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
