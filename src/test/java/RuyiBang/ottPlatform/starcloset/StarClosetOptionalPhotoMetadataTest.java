package RuyiBang.ottPlatform.starcloset;

import jakarta.validation.Validation;
import org.junit.jupiter.api.Test;
import java.time.LocalDate;
import java.util.List;
import static org.junit.jupiter.api.Assertions.*;

class StarClosetOptionalPhotoMetadataTest {
    private static StarClosetManualController.ExtractRequest request(String credit,String rights,boolean permission) {
        var item=new StarClosetManualController.ItemSelection(StarClosetManualController.Category.APPAREL,
            "Jacket",null,null,null,new StarClosetManualController.CropRegion(0,0,1,1));
        return new StarClosetManualController.ExtractRequest("Example","Event",LocalDate.now().minusDays(1),
            "https://example.org/event",credit,rights,permission,List.of(item));
    }

    @Test void omittedPhotoMetadataIsValidAndStoredAsEmptyStrings() {
        var request=request(null,null,true);
        assertEquals("",request.photoCredit());
        assertEquals("",request.mediaRights());
        try(var factory=Validation.buildDefaultValidatorFactory()){
            assertTrue(factory.getValidator().validate(request).isEmpty());
        }
    }

    @Test void existingMetadataAndLengthConstraintsArePreserved() {
        var request=request("  Existing credit  ","Existing license",true);
        assertEquals("Existing credit",request.photoCredit());
        assertEquals("Existing license",request.mediaRights());
        try(var factory=Validation.buildDefaultValidatorFactory()){
            assertTrue(factory.getValidator().validate(request).isEmpty());
            assertTrue(factory.getValidator().validate(request("X".repeat(301),"Y".repeat(1001),true))
                .stream().map(v->v.getPropertyPath().toString()).collect(java.util.stream.Collectors.toSet())
                .containsAll(java.util.Set.of("photoCredit","mediaRights")));
        }
    }

    @Test void eventUpdateAllowsOmittedMetadataWithoutDisablingPermissionValidation() {
        var edit=new StarClosetDraftController.EventEdit("Example","Event",LocalDate.now().minusDays(1),
            "https://example.org/event",null,null,true,null,StarClosetDraftController.EventType.OTHER);
        assertNull(edit.photoCredit());assertNull(edit.mediaRights());
        try(var factory=Validation.buildDefaultValidatorFactory()){
            var validator=factory.getValidator();
            assertTrue(validator.validate(edit).isEmpty());
            var invalid=new StarClosetDraftController.EventEdit("Example","Event",LocalDate.now().minusDays(1),
                "https://example.org/event",null,null,false,null,StarClosetDraftController.EventType.OTHER);
            assertTrue(validator.validate(invalid).stream().anyMatch(v->v.getPropertyPath().toString().equals("mediaPermissionConfirmed")));
            var replacement=new StarClosetDraftController.ItemPhotoReplacement("https://example.org/event",
                null,null,true,new StarClosetManualController.CropRegion(0,0,1,1),false,false);
            assertTrue(validator.validate(replacement).isEmpty());
        }
    }
}
