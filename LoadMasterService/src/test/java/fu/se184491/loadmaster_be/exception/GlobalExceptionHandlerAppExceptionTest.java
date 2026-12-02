package fu.se184491.loadmaster_be.exception;

import fu.se184491.loadmaster_be.dto.ApiResponse;
import org.apache.catalina.connector.ClientAbortException;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.web.context.request.async.AsyncRequestNotUsableException;
import org.springframework.web.multipart.MaxUploadSizeExceededException;

import java.io.IOException;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;

class GlobalExceptionHandlerAppExceptionTest {

    private final GlobalExceptionHandler handler = new GlobalExceptionHandler();

    private ResponseEntity<ApiResponse<Void>> handle(AppException ex) {
        return handler.handleAppException(ex, new MockHttpServletRequest("GET", "/api/users/me"));
    }

    @Test
    @DisplayName("Lỗi nghiệp vụ trả mã trong phong bì: client phân biệt được tài khoản chưa có hồ sơ")
    void profileNotFoundCarriesCode() {
        ResponseEntity<ApiResponse<Void>> response = handle(new AppException(ErrorCode.USER_PROFILE_NOT_FOUND));

        assertEquals(HttpStatus.NOT_FOUND, response.getStatusCode());
        assertFalse(response.getBody().isSuccess());
        assertEquals("USER_PROFILE_NOT_FOUND", response.getBody().getCode());
        assertEquals(ErrorCode.USER_PROFILE_NOT_FOUND.getMessage(), response.getBody().getMessage());
    }

    @Test
    @DisplayName("Câu riêng vẫn giữ, mã vẫn là mã của ErrorCode")
    void customMessageKeepsCode() {
        ResponseEntity<ApiResponse<Void>> response = handle(new AppException(ErrorCode.OTP_INCORRECT, "Mã không đúng"));

        assertEquals(HttpStatus.BAD_REQUEST, response.getStatusCode());
        assertEquals("OTP_INCORRECT", response.getBody().getCode());
        assertEquals("Mã không đúng", response.getBody().getMessage());
    }

    @Test
    @DisplayName("Hoàn tất xếp khi còn kiện chưa xử lý: 400 kèm mã INCOMPLETE_LOADING")
    void incompleteLoadingCarriesCode() {
        ResponseEntity<ApiResponse<Void>> response = handler.handleIncompleteLoadingException(
                new IncompleteLoadingException("Còn 2 kiện"),
                new MockHttpServletRequest("POST", "/api/warehouse/tasks/1/complete"));

        assertEquals(HttpStatus.BAD_REQUEST, response.getStatusCode());
        assertFalse(response.getBody().isSuccess());
        assertEquals("INCOMPLETE_LOADING", response.getBody().getCode());
        assertEquals("Còn 2 kiện", response.getBody().getMessage());
    }

    @Test
    @DisplayName("Form gửi file quá giới hạn của máy chủ: 413 kèm mã, không phải 500")
    void uploadOverTheServerLimitCarriesCode() {
        ResponseEntity<ApiResponse<Void>> response = handler.handleMaxUploadSize(
                new MaxUploadSizeExceededException(10L), new MockHttpServletRequest("POST", "/api/driver/stops/1/proof"));

        assertEquals(HttpStatus.PAYLOAD_TOO_LARGE.value(), response.getStatusCode().value());
        assertEquals("FILE_SIZE_LIMIT_EXCEEDED", response.getBody().getCode());
    }

    @Test
    @DisplayName("Client cắt kết nối khi đang flush /api/packages: không trả 500")
    void clientAbortIsNotInternalError() {
        var request = new MockHttpServletRequest("GET", "/api/packages");
        var aborted = new AsyncRequestNotUsableException(
                "ServletResponse failed to flushBuffer",
                new ClientAbortException(new IOException("An established connection was aborted by the software in your host machine")));

        assertDoesNotThrow(() -> handler.handleClientAbort(aborted, request));
        assertNull(handler.handleGlobalException(aborted, request));
    }
}
