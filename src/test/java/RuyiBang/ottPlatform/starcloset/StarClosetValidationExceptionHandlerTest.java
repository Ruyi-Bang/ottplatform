package RuyiBang.ottPlatform.starcloset;

import org.junit.jupiter.api.Test;
import org.springframework.core.MethodParameter;
import org.springframework.http.HttpStatus;
import org.springframework.validation.BeanPropertyBindingResult;
import org.springframework.validation.FieldError;
import org.springframework.web.bind.MethodArgumentNotValidException;
import org.springframework.web.multipart.MultipartFile;

import static org.junit.jupiter.api.Assertions.*;

class StarClosetValidationExceptionHandlerTest {
    @Test void futureDateReturnsBadRequestWithFieldMessage() throws Exception {
        var errors = new BeanPropertyBindingResult(new Object(), "request");
        errors.addError(new FieldError("request", "eventDate", "2026-12-21", false,
            new String[]{"PastOrPresent"}, null, "must be a date in the past or in the present"));
        var response = new StarClosetValidationExceptionHandler().handleValidation(exception(errors));

        assertEquals(HttpStatus.BAD_REQUEST, response.getStatusCode());
        var body = response.getBody();
        assertNotNull(body);
        assertEquals("API-400", body.get("code"));
        assertEquals("eventDate: must be a date in the past or in the present", body.get("message"));
        assertEquals(body.get("message"), body.get("reason"));
        assertFalse(body.toString().contains("2026-12-21"));
    }

    @Test void otherValidationErrorsReportTheirFieldsWithoutRejectedValues() throws Exception {
        var errors = new BeanPropertyBindingResult(new Object(), "request");
        errors.addError(new FieldError("request", "items[0].itemName", "private-input", false,
            new String[]{"Size"}, null, "size must be between 0 and 150"));
        errors.addError(new FieldError("request", "photoCredit", " ", false,
            new String[]{"NotBlank"}, null, "must not be blank"));
        var response = new StarClosetValidationExceptionHandler().handleValidation(exception(errors));

        assertEquals(HttpStatus.BAD_REQUEST, response.getStatusCode());
        var body = response.getBody();
        assertNotNull(body);
        String message = (String) body.get("message");
        assertTrue(message.contains("items[0].itemName: size must be between 0 and 150"));
        assertTrue(message.contains("photoCredit: must not be blank"));
        assertFalse(body.toString().contains("private-input"));
    }

    private static MethodArgumentNotValidException exception(BeanPropertyBindingResult errors) throws Exception {
        var method = StarClosetManualController.class.getMethod("extractImage",
            StarClosetManualController.ExtractRequest.class, MultipartFile.class);
        return new MethodArgumentNotValidException(new MethodParameter(method, 0), errors);
    }
}
