package RuyiBang.ottPlatform.starcloset;

import jakarta.validation.Validation;
import org.junit.jupiter.api.Test;
import java.time.LocalDate;
import java.util.List;
import static org.junit.jupiter.api.Assertions.*;

class StarClosetOptionalPhotoMetadataTest {
    @Test void sourceOnlyRequestIsValid() {
        var item=new StarClosetManualController.ItemSelection(StarClosetManualController.Category.APPAREL,
            "Jacket",null,null,null,new StarClosetManualController.CropRegion(0,0,1,1));
        var request=new StarClosetManualController.ExtractRequest("Example","Event",LocalDate.now().minusDays(1),
            "https://example.org/event",true,List.of(item));
        try(var factory=Validation.buildDefaultValidatorFactory()){
            assertTrue(factory.getValidator().validate(request).isEmpty());
        }
    }
    @Test void editingStillRequiresPermissionConfirmation() {
        var invalid=new StarClosetDraftController.EventEdit("Example","Event",LocalDate.now().minusDays(1),
            "https://example.org/event",false,null,StarClosetDraftController.EventType.OTHER);
        try(var factory=Validation.buildDefaultValidatorFactory()){
            assertTrue(factory.getValidator().validate(invalid).stream().anyMatch(v->v.getPropertyPath().toString().equals("mediaPermissionConfirmed")));
        }
    }
    @Test void recoverySnapshotsStripLegacyMetadataRecursively()throws Exception{
        var mapper=new com.fasterxml.jackson.databind.ObjectMapper();
        var node=mapper.readTree("{\"sourceUrl\":\"https://example.org\",\"photoCredit\":\"old\",\"photo\":{\"mediaRights\":\"old\",\"id\":\"keep\"},\"intakeCandidate\":{\"licenseHint\":\"old\"}}");
        StarClosetWorkDraftController.removeRetiredMetadata(node);
        assertEquals("https://example.org",node.get("sourceUrl").asText());
        assertFalse(node.has("photoCredit"));
        assertFalse(node.get("photo").has("mediaRights"));
        assertEquals("keep",node.get("photo").get("id").asText());
        assertFalse(node.get("intakeCandidate").has("licenseHint"));
    }
}
