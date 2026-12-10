package RuyiBang.ottPlatform.starcloset;

import RuyiBang.ottPlatform.ai.AiOrchestrationService;

import io.swagger.v3.oas.annotations.security.SecurityRequirement;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.multipart.MultipartFile;
import org.springframework.web.server.ResponseStatusException;

import java.awt.image.BufferedImage;
import java.util.List;
import java.util.concurrent.Semaphore;
import static RuyiBang.ottPlatform.starcloset.StarClosetManualController.*;

/** Explicit opt-in visual analysis of an authorized photograph, never a background job. */
@RestController
@RequestMapping("/api/starcloset/manual/ai")
@PreAuthorize("hasAuthority('ROLE_ADMIN')")
@SecurityRequirement(name = "bearerAuth")
public class StarClosetAiController {
    private final AiOrchestrationService orchestration;
    private final StarClosetVisionService vision;
    private final StarClosetVisionState visionState;
    private final Semaphore visionSlots = new Semaphore(1);

    public StarClosetAiController(AiOrchestrationService orchestration, StarClosetVisionService vision, StarClosetVisionState visionState) {
        this.orchestration = orchestration;
        this.vision = vision;
        this.visionState = visionState;
    }

    @GetMapping("/overview")
    public AiOrchestrationService.Overview overview() { return orchestration.overview(); }

    @GetMapping("/metrics")
    public AiOrchestrationService.UsageMetrics metrics(){return orchestration.metrics();}

    @GetMapping("/routes")
    public List<AiOrchestrationService.Route> routes() {
        return java.util.Arrays.stream(AiOrchestrationService.Capability.values())
            .flatMap(capability -> orchestration.routes(capability).stream()).toList();
    }

    public record VisionResult(String status,String provider,String model,List<StarClosetVisionService.FashionHint> items,
        StarClosetVisionState.Status tracking){}
    @PostMapping(path="/vision", consumes=MediaType.MULTIPART_FORM_DATA_VALUE)
    public VisionResult analyze(
            @RequestPart("image") MultipartFile photo,
            @RequestParam(defaultValue="false") boolean externalProcessingPermissionConfirmed,
            @RequestParam(defaultValue="false") boolean retry) {
        if (!externalProcessingPermissionConfirmed)
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Confirm photo rights and permission for processing by configured external AI providers, including their data-use terms.");
        if (orchestration.routes(AiOrchestrationService.Capability.VISION).isEmpty())
            return new VisionResult("MANUAL_REVIEW", "", "", List.of(),null);
        if (!visionSlots.tryAcquire())
            throw new ResponseStatusException(HttpStatus.TOO_MANY_REQUESTS, "Visual analysis is busy.");
        try {
            if (!IMAGE_SLOTS.tryAcquire())
                throw new ResponseStatusException(HttpStatus.TOO_MANY_REQUESTS, "Image processing is busy.");
            byte[] jpeg;
            try {
                BufferedImage source = decodeImage(photo);
                try { jpeg = compressJpeg(source, 1200, 300*1024).bytes(); }
                finally { source.flush(); }
            } finally { IMAGE_SLOTS.release(); }
            String revision=StarClosetVisionState.revision(jpeg);
            var claim=visionState.claim(revision,retry);
            if(claim.id()==null)return new VisionResult("ALREADY_REQUESTED","","",List.of(),claim.status());
            Integer count=null;
            StarClosetVisionService.Analysis analysis;
            try{
                analysis=vision.analyze(jpeg);
                count=analysis.items().size();
            }finally{visionState.finish(revision,claim.id(),count);}
            return new VisionResult(analysis.status(),analysis.provider(),analysis.model(),analysis.items(),visionState.status(revision));
        } finally { visionSlots.release(); }
    }
}
