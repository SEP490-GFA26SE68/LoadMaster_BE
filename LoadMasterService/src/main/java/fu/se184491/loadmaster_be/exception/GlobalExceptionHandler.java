package fu.se184491.loadmaster_be.exception;

import fu.se184491.loadmaster_be.dto.ApiResponse;
import fu.se184491.loadmaster_be.dto.response.ImportPreviewResult;
import jakarta.servlet.http.HttpServletRequest;
import lombok.extern.slf4j.Slf4j;
import org.apache.catalina.connector.ClientAbortException;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.http.converter.HttpMessageNotReadableException;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.validation.FieldError;
import org.springframework.web.HttpMediaTypeNotSupportedException;
import org.springframework.web.HttpRequestMethodNotSupportedException;
import org.springframework.web.bind.MethodArgumentNotValidException;
import org.springframework.web.bind.MissingServletRequestParameterException;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;
import org.springframework.web.context.request.async.AsyncRequestNotUsableException;
import org.springframework.web.method.annotation.MethodArgumentTypeMismatchException;
import org.springframework.web.multipart.MaxUploadSizeExceededException;
import org.springframework.web.servlet.resource.NoResourceFoundException;

import java.util.Arrays;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

@Slf4j
@RestControllerAdvice
public class GlobalExceptionHandler {

    private static final Pattern ENUM_ERROR_PATTERN = Pattern.compile(
            "from String \"([^\"]*)\": not one of the values accepted for Enum class: (\\[[^\\]]+\\])"
    );
    private static final Pattern FIELD_NAME_PATTERN = Pattern.compile(
            "\\[\"([^\"]+)\"\\]\\)?\\s*$"
    );

    @ExceptionHandler(ImportValidationException.class)
    public ResponseEntity<ApiResponse<ImportPreviewResult>> handleImportValidationException(
            ImportValidationException ex, HttpServletRequest request) {
        log.warn("Import validation exception at {}: {}", request.getRequestURI(), ex.getMessage());

        ErrorCode errorCode = ex.getErrorCode();
        return ResponseEntity
                .status(errorCode.getHttpStatus())
                .body(ApiResponse.<ImportPreviewResult>builder()
                        .success(false)
                        .code(errorCode.name())
                        .message(ex.getMessage())
                        .data(ex.getPreviewResult())
                        .errors(ex.getPreviewResult() != null ? ex.getPreviewResult().errors() : null)
                        .build());
    }

    @ExceptionHandler(AppException.class)
    public ResponseEntity<ApiResponse<Void>> handleAppException(
            AppException ex, HttpServletRequest request) {
        log.warn("Business exception at {}: {}", request.getRequestURI(), ex.getMessage());

        ErrorCode errorCode = ex.getErrorCode();
        return ResponseEntity
                .status(errorCode.getHttpStatus())
                .body(ApiResponse.<Void>builder()
                        .success(false)
                        .code(errorCode.name())
                        .message(ex.getMessage())
                        .data(null)
                        .errors(ex.getDetails() != null ? ex.getDetails() : ex instanceof RequirementPackagesIncompleteException incomplete ? incomplete.getCounts() : null)
                        .build());
    }

    @ExceptionHandler(InsufficientCreditsException.class)
    public ResponseEntity<ApiResponse<Void>> handleInsufficientCreditsException(
            InsufficientCreditsException ex, HttpServletRequest request) {
        log.warn("Insufficient credits at {}: {}", request.getRequestURI(), ex.getMessage());

        return ResponseEntity
                .status(HttpStatus.PAYMENT_REQUIRED)
                .body(ApiResponse.<Void>builder()
                        .success(false)
                        .message(ex.getMessage())
                        .data(null)
                        .build());
    }

    /** File hay cả form quá giới hạn multipart của máy chủ: lỗi của người gửi, không phải 500. */
    @ExceptionHandler(MaxUploadSizeExceededException.class)
    public ResponseEntity<ApiResponse<Void>> handleMaxUploadSize(
            MaxUploadSizeExceededException ex, HttpServletRequest request) {
        return handleAppException(new AppException(ErrorCode.FILE_SIZE_LIMIT_EXCEEDED), request);
    }

    @ExceptionHandler(IncompleteLoadingException.class)
    public ResponseEntity<ApiResponse<Void>> handleIncompleteLoadingException(
            IncompleteLoadingException ex, HttpServletRequest request) {
        log.warn("Incomplete loading exception at {}: {}", request.getRequestURI(), ex.getMessage());

        return ResponseEntity
                .status(ErrorCode.INCOMPLETE_LOADING.getHttpStatus())
                .body(ApiResponse.<Void>builder()
                        .success(false)
                        .code(ErrorCode.INCOMPLETE_LOADING.name())
                        .message(ex.getMessage())
                        .data(null)
                        .build());
    }

    @ExceptionHandler(DuplicateUnloadException.class)
    public ResponseEntity<ApiResponse<Void>> handleDuplicateUnloadException(
            DuplicateUnloadException ex, HttpServletRequest request) {
        log.warn("Duplicate unload exception at {}: {}", request.getRequestURI(), ex.getMessage());

        return ResponseEntity
                .status(HttpStatus.CONFLICT)
                .body(ApiResponse.<Void>builder()
                        .success(false)
                        .code(ErrorCode.DUPLICATE_UNLOAD.name())
                        .message(ex.getMessage())
                        .data(null)
                        .build());
    }

    @ExceptionHandler(WrongStopException.class)
    public ResponseEntity<ApiResponse<Void>> handleWrongStopException(
            WrongStopException ex, HttpServletRequest request) {
        log.warn("Wrong stop exception at {}: {}", request.getRequestURI(), ex.getMessage());

        return ResponseEntity
                .status(HttpStatus.BAD_REQUEST)
                .body(ApiResponse.<Void>builder()
                        .success(false)
                        .code(ErrorCode.WRONG_DELIVERY_STOP.name())
                        .message(ex.getMessage())
                        .data(null)
                        .build());
    }

    @ExceptionHandler(IncompleteStopException.class)
    public ResponseEntity<ApiResponse<Void>> handleIncompleteStopException(
            IncompleteStopException ex, HttpServletRequest request) {
        log.warn("Incomplete stop exception at {}: {}", request.getRequestURI(), ex.getMessage());

        return ResponseEntity
                .status(HttpStatus.BAD_REQUEST)
                .body(ApiResponse.<Void>builder()
                        .success(false)
                        .code(ErrorCode.INCOMPLETE_STOP_UNLOAD.name())
                        .message(ex.getMessage())
                        .data(null)
                        .build());
    }

    @ExceptionHandler(MethodArgumentNotValidException.class)
    public ResponseEntity<ApiResponse<Void>> handleValidationExceptions(
            MethodArgumentNotValidException ex, HttpServletRequest request) {
        FieldError fieldError = ex.getFieldError();
        String errorMessage = fieldError != null
                ? fieldError.getDefaultMessage()
                : (!ex.getBindingResult().getAllErrors().isEmpty()
                        ? ex.getBindingResult().getAllErrors().get(0).getDefaultMessage()
                        : ErrorCode.VALIDATION_ERROR.getMessage());
        ErrorCode errorCode = ErrorCode.VALIDATION_ERROR;

        if (errorMessage != null) {
            try {
                errorCode = ErrorCode.valueOf(errorMessage);
                errorMessage = errorCode.getMessage();
            } catch (IllegalArgumentException ignored) {
                // Sử dụng trực tiếp message từ validation annotation
            }
        }

        log.warn("Validation error at {}: {}", request.getRequestURI(), errorMessage);

        return ResponseEntity
                .status(errorCode.getHttpStatus())
                .body(ApiResponse.<Void>builder()
                        .success(false)
                        .code(errorCode.name())
                        .message(errorMessage)
                        .errors(ex.getBindingResult().getTarget() instanceof fu.se184491.loadmaster_be.dto.request.cargo.PackageRequest
                                && fieldError != null ? java.util.Map.of("field", fieldError.getField(),
                                        "validation", fieldError.getCode() == null ? "" : fieldError.getCode()) : null)
                        .data(null)
                        .build());
    }

    @ExceptionHandler(DataIntegrityViolationException.class)
    public ResponseEntity<ApiResponse<Void>> handleDataIntegrityViolation(
            DataIntegrityViolationException ex,
            HttpServletRequest request) {

        String causeMsg = ex.getMostSpecificCause() != null ? ex.getMostSpecificCause().getMessage() : ex.getMessage();
        log.warn("Database constraint violation at {}: {}",
                request.getRequestURI(), causeMsg);

        if (causeMsg != null && causeMsg.toLowerCase().contains("value too long")) {
            return ResponseEntity
                    .status(HttpStatus.BAD_REQUEST)
                    .body(ApiResponse.<Void>builder()
                            .success(false)
                            .message("Dữ liệu đầu vào vượt quá độ dài tối đa cho phép")
                            .data(null)
                            .build());
        }

        // Match only the package-code unique key; never relabel FK/other unique errors.
        Throwable duplicateCause = ex;
        while (duplicateCause != null) {
            if (duplicateCause instanceof org.hibernate.exception.ConstraintViolationException violation) {
                String key = violation.getConstraintName();
                if ("23505".equals(violation.getSQLState()) && key != null
                        && (key.equalsIgnoreCase("packages_package_code_key")
                        || key.equalsIgnoreCase("uk_packages_package_code"))) {
                    return packageInputError(ErrorCode.PACKAGE_CODE_ALREADY_EXISTS);
                }
            }
            if (duplicateCause instanceof java.sql.SQLException sql
                    && "23505".equals(sql.getSQLState()) && sql.getMessage() != null
                    && sql.getMessage().matches("(?s).*\\(package_code\\).*")) {
                return packageInputError(ErrorCode.PACKAGE_CODE_ALREADY_EXISTS);
            }
            duplicateCause = duplicateCause.getCause();
        }

        Throwable cause = ex;

        while (cause != null) {
            if (cause instanceof org.hibernate.exception.ConstraintViolationException constraintEx) {

                String constraintName = constraintEx.getConstraintName();
                if (constraintName != null) {
                    String lower = constraintName.toLowerCase();
                    if (lower.contains("uk_package_types_company_code")) {
                        return ResponseEntity
                                .status(HttpStatus.CONFLICT)
                                .body(ApiResponse.<Void>builder()
                                        .success(false)
                                        .code("PACKAGE_TYPE_CODE_ALREADY_EXISTS")
                                        .message("Mã loại kiện đã tồn tại trong công ty")
                                        .data(null)
                                        .build());
                    }
                    if (lower.contains("chk_") && lower.contains("tax_code")) {
                        return ResponseEntity
                                .status(HttpStatus.BAD_REQUEST)
                                .body(ApiResponse.<Void>builder()
                                        .success(false)
                                        .code(ErrorCode.INVALID_TAX_CODE_FORMAT.name())
                                        .message(ErrorCode.INVALID_TAX_CODE_FORMAT.getMessage())
                                        .data(null)
                                        .build());
                    }
                    if (lower.contains("chk_") && lower.contains("phone")) {
                        return ResponseEntity
                                .status(HttpStatus.BAD_REQUEST)
                                .body(ApiResponse.<Void>builder()
                                        .success(false)
                                        .code(ErrorCode.INVALID_PHONE_NUMBER.name())
                                        .message(ErrorCode.INVALID_PHONE_NUMBER.getMessage())
                                        .data(null)
                                        .build());
                    }
                    if (lower.contains("phone")) {
                        return ResponseEntity
                                .status(HttpStatus.CONFLICT)
                                .body(ApiResponse.<Void>builder()
                                        .success(false)
                                        .code(ErrorCode.PHONE_NUMBER_ALREADY_EXISTS.name())
                                        .message(ErrorCode.PHONE_NUMBER_ALREADY_EXISTS.getMessage())
                                        .data(null)
                                        .build());
                    }
                    if (lower.contains("resolved_after_created")) {
                        return ResponseEntity
                                .status(HttpStatus.BAD_REQUEST)
                                .body(ApiResponse.<Void>builder()
                                        .success(false)
                                        .code(ErrorCode.RESOLVED_BEFORE_CREATED.name())
                                        .message(ErrorCode.RESOLVED_BEFORE_CREATED.getMessage())
                                        .data(null)
                                        .build());
                    }
                    if (lower.contains("after_created") || lower.contains("expires_after")) {
                        return ResponseEntity
                                .status(HttpStatus.BAD_REQUEST)
                                .body(ApiResponse.<Void>builder()
                                        .success(false)
                                        .code(ErrorCode.EXPIRES_BEFORE_CREATED.name())
                                        .message(ErrorCode.EXPIRES_BEFORE_CREATED.getMessage())
                                        .data(null)
                                        .build());
                    }
                    if (lower.contains("created_at_check")
                            || lower.contains("resolved_at_check")
                            || lower.contains("expires_at_check")
                            || lower.contains("otp_resend_allowed_at_check")) {
                        return ResponseEntity
                                .status(HttpStatus.BAD_REQUEST)
                                .body(ApiResponse.<Void>builder()
                                        .success(false)
                                        .code(ErrorCode.INVALID_TIMESTAMP_FORMAT.name())
                                        .message(ErrorCode.INVALID_TIMESTAMP_FORMAT.getMessage())
                                        .data(null)
                                        .build());
                    }
                    if (lower.contains("tax_code")) {
                        return ResponseEntity
                                .status(HttpStatus.CONFLICT)
                                .body(ApiResponse.<Void>builder()
                                        .success(false)
                                        .code("TAX_CODE_ALREADY_EXISTS")
                                        .message("Mã số thuế này đã tồn tại trong hệ thống")
                                        .data(null)
                                        .build());
                    }
                    if (lower.contains("company_code")) {
                        return ResponseEntity
                                .status(HttpStatus.CONFLICT)
                                .body(ApiResponse.<Void>builder()
                                        .success(false)
                                        .code("COMPANY_CODE_ALREADY_EXISTS")
                                        .message("Mã định danh công ty này đã tồn tại trong hệ thống")
                                        .data(null)
                                        .build());
                    }
                    if (lower.contains("email")) {
                        return ResponseEntity
                                .status(HttpStatus.CONFLICT)
                                .body(ApiResponse.<Void>builder()
                                        .success(false)
                                        .code("EMAIL_ALREADY_EXISTS")
                                        .message("Email này đã được sử dụng cho một tài khoản khác trong hệ thống")
                                        .data(null)
                                        .build());
                    }
                    if (lower.contains("keycloak_id")) {
                        return ResponseEntity
                                .status(HttpStatus.CONFLICT)
                                .body(ApiResponse.<Void>builder()
                                        .success(false)
                                        .code("KEYCLOAK_ID_ALREADY_EXISTS")
                                        .message("Tài khoản định danh Keycloak đã được liên kết với người dùng khác")
                                        .data(null)
                                        .build());
                    }
                }
            }

            cause = cause.getCause();
        }

        String userFriendlyMessage = "Dữ liệu đang vi phạm ràng buộc hoặc được sử dụng bởi dữ liệu khác";
        if (causeMsg != null) {
            String lowerCause = causeMsg.toLowerCase();
            if (lowerCause.contains("tax_code") && lowerCause.contains("already exists")) {
                userFriendlyMessage = "Mã số thuế này đã tồn tại trong hệ thống";
            } else if (lowerCause.contains("company_code") && lowerCause.contains("already exists")) {
                userFriendlyMessage = "Mã định danh công ty này đã tồn tại trong hệ thống";
            } else if (lowerCause.contains("email") && lowerCause.contains("already exists")) {
                userFriendlyMessage = "Email này đã được sử dụng cho một tài khoản khác trong hệ thống";
            } else if (lowerCause.contains("foreign key") || lowerCause.contains("violates foreign key constraint")) {
                userFriendlyMessage = "Dữ liệu tham chiếu không hợp lệ hoặc đối tượng liên quan không tồn tại";
            }
        }

        return ResponseEntity
                .status(HttpStatus.CONFLICT)
                .body(ApiResponse.<Void>builder()
                        .success(false)
                        .message(userFriendlyMessage)
                        .data(null)
                        .build());
    }

    @ExceptionHandler(AccessDeniedException.class)
    public ResponseEntity<ApiResponse<Void>> handleAccessDeniedException(
            AccessDeniedException ex, HttpServletRequest request) {
        log.warn("Access denied at {}: {}", request.getRequestURI(), ex.getMessage());

        return ResponseEntity
                .status(ErrorCode.UNAUTHORIZED.getHttpStatus())
                .body(ApiResponse.<Void>builder()
                        .success(false)
                        .message(ErrorCode.UNAUTHORIZED.getMessage())
                        .data(null)
                        .build());
    }

    @ExceptionHandler(IllegalArgumentException.class)
    public ResponseEntity<ApiResponse<Void>> handleIllegalArgumentException(
            IllegalArgumentException ex, HttpServletRequest request) {
        log.warn("Illegal argument at {}: {}", request.getRequestURI(), ex.getMessage());

        return ResponseEntity
                .status(ErrorCode.INVALID_INPUT.getHttpStatus())
                .body(ApiResponse.<Void>builder()
                        .success(false)
                        .message(ex.getMessage())
                        .data(null)
                        .build());
    }

    @ExceptionHandler(IllegalStateException.class)
    public ResponseEntity<ApiResponse<Void>> handleIllegalStateException(
            IllegalStateException ex, HttpServletRequest request) {
        log.warn("Illegal state at {}: {}", request.getRequestURI(), ex.getMessage());

        return ResponseEntity
                .status(ErrorCode.INVALID_INPUT.getHttpStatus())
                .body(ApiResponse.<Void>builder()
                        .success(false)
                        .message(ex.getMessage())
                        .data(null)
                        .build());
    }

    @ExceptionHandler(HttpRequestMethodNotSupportedException.class)
    public ResponseEntity<ApiResponse<Void>> handleHttpRequestMethodNotSupportedException(
            HttpRequestMethodNotSupportedException ex, HttpServletRequest request) {
        return ResponseEntity
                .status(HttpStatus.METHOD_NOT_ALLOWED)
                .body(ApiResponse.<Void>builder()
                        .success(false)
                        .message("Phương thức HTTP không được hỗ trợ: " + ex.getMethod())
                        .data(null)
                        .build());
    }

    @ExceptionHandler(HttpMediaTypeNotSupportedException.class)
    public ResponseEntity<ApiResponse<Void>> handleHttpMediaTypeNotSupportedException(
            HttpMediaTypeNotSupportedException ex, HttpServletRequest request) {
        return ResponseEntity
                .status(HttpStatus.UNSUPPORTED_MEDIA_TYPE)
                .body(ApiResponse.<Void>builder()
                        .success(false)
                        .message("Định dạng dữ liệu không được hỗ trợ: " + ex.getContentType())
                        .data(null)
                        .build());
    }

    @ExceptionHandler(MissingServletRequestParameterException.class)
    public ResponseEntity<ApiResponse<Void>> handleMissingServletRequestParameterException(
            MissingServletRequestParameterException ex, HttpServletRequest request) {
        return ResponseEntity
                .status(HttpStatus.BAD_REQUEST)
                .body(ApiResponse.<Void>builder()
                        .success(false)
                        .message("Thiếu tham số bắt buộc: " + ex.getParameterName())
                        .data(null)
                        .build());
    }

    @ExceptionHandler(MethodArgumentTypeMismatchException.class)
    public ResponseEntity<ApiResponse<Void>> handleMethodArgumentTypeMismatchException(
            MethodArgumentTypeMismatchException ex, HttpServletRequest request) {
        String message;
        Class<?> requiredType = ex.getRequiredType();
        if (requiredType != null && requiredType.isEnum()) {
            message = String.format(
                    "Giá trị tham số '%s' không hợp lệ: '%s'. Các giá trị hợp lệ: %s",
                    ex.getName(),
                    ex.getValue(),
                    Arrays.toString(requiredType.getEnumConstants())
            );
        } else {
            message = String.format(
                    "Giá trị tham số '%s' không đúng định dạng: '%s'",
                    ex.getName(),
                    ex.getValue()
            );
        }
        log.warn("Type mismatch at {}: {}", request.getRequestURI(), message);

        return ResponseEntity
                .status(HttpStatus.BAD_REQUEST)
                .body(ApiResponse.<Void>builder()
                        .success(false)
                        .message(message)
                        .data(null)
                        .build());
    }

    @ExceptionHandler(HttpMessageNotReadableException.class)
    public ResponseEntity<ApiResponse<Void>> handleHttpMessageNotReadableException(
            HttpMessageNotReadableException ex, HttpServletRequest request) {
        if (request.getRequestURI().matches("/api/packages(?:/batch|/\\d+)?")) {
            Throwable cause = ex;
            while (cause != null) {
                if (cause instanceof tools.jackson.core.JacksonException mapping
                        && !mapping.getPath().isEmpty()) {
                    String field = mapping.getPath().get(mapping.getPath().size() - 1).getPropertyName();
                    ErrorCode code = switch (field == null ? "" : field) {
                        case "fragilityLevel" -> ErrorCode.IMPORT_INVALID_FRAGILITY_LEVEL;
                        case "priority" -> ErrorCode.IMPORT_INVALID_PRIORITY;
                        case "quantity" -> ErrorCode.IMPORT_INVALID_QUANTITY;
                        case "maxLayers" -> ErrorCode.IMPORT_INVALID_MAX_LAYERS;
                        default -> null;
                    };
                    if (code != null) return packageInputError(code);
                }
                cause = cause.getCause();
            }
        }
        String rawMessage = ex.getMostSpecificCause() != null
                ? ex.getMostSpecificCause().getMessage()
                : ex.getMessage();
        log.warn("Malformed JSON or invalid enum body at {}: {}", request.getRequestURI(), rawMessage);

        String message = "Dữ liệu JSON đầu vào không đúng định dạng hoặc bị thiếu";
        if (rawMessage != null) {
            Matcher enumMatcher = ENUM_ERROR_PATTERN.matcher(rawMessage);
            if (enumMatcher.find()) {
                String invalidValue = enumMatcher.group(1);
                String validValues = resolveAllowedEnumValues(rawMessage, enumMatcher.group(2));
                Matcher fieldMatcher = FIELD_NAME_PATTERN.matcher(rawMessage);
                if (fieldMatcher.find()) {
                    String fieldName = fieldMatcher.group(1);
                    message = String.format(
                            "Giá trị trường '%s' không hợp lệ: '%s'. Các giá trị hợp lệ: %s",
                            fieldName,
                            invalidValue,
                            validValues
                    );
                } else {
                    message = String.format(
                            "Giá trị Enum không hợp lệ: '%s'. Các giá trị hợp lệ: %s",
                            invalidValue,
                            validValues
                    );
                }
            }
        }

        return ResponseEntity
                .status(HttpStatus.BAD_REQUEST)
                .body(ApiResponse.<Void>builder()
                        .success(false)
                        .message(message)
                        .data(null)
                        .build());
    }

    private String resolveAllowedEnumValues(String rawMessage, String defaultEnumValues) {
        if (!rawMessage.contains("UserRole")) {
            return defaultEnumValues;
        }
        Authentication auth = SecurityContextHolder.getContext().getAuthentication();
        if (auth != null && auth.getAuthorities() != null) {
            boolean isSystemAdmin = auth.getAuthorities().stream()
                    .anyMatch(a -> "ROLE_SYSTEM_ADMIN".equals(a.getAuthority()) || "SYSTEM_ADMIN".equals(a.getAuthority()));
            if (isSystemAdmin) {
                return "[SYSTEM_ADMIN, SYSTEM_MANAGER, SYSTEM_SUPPORTER, ADMIN, MANAGER, DISPATCHER, WAREHOUSE_WORKER, DRIVER]";
            }
            boolean isSystemManager = auth.getAuthorities().stream()
                    .anyMatch(a -> "ROLE_SYSTEM_MANAGER".equals(a.getAuthority()) || "SYSTEM_MANAGER".equals(a.getAuthority()));
            if (isSystemManager) {
                return "[ADMIN, MANAGER, DISPATCHER, WAREHOUSE_WORKER, DRIVER]";
            }
            boolean isCompanyAdmin = auth.getAuthorities().stream()
                    .anyMatch(a -> "ROLE_ADMIN".equals(a.getAuthority()) || "ADMIN".equals(a.getAuthority()));
            if (isCompanyAdmin) {
                return "[MANAGER, DISPATCHER, WAREHOUSE_WORKER, DRIVER]";
            }
        }
        return defaultEnumValues;
    }

    @ExceptionHandler(NoResourceFoundException.class)
    public ResponseEntity<ApiResponse<Void>> handleNoResourceFoundException(
            NoResourceFoundException ex, HttpServletRequest request) {
        log.warn("Resource not found at {}: {}", request.getRequestURI(), ex.getMessage());

        return ResponseEntity
                .status(HttpStatus.NOT_FOUND)
                .body(ApiResponse.<Void>builder()
                        .success(false)
                        .message("Không tìm thấy đường dẫn API hoặc thiếu tham số đường dẫn: " + request.getRequestURI())
                        .data(null)
                        .build());
    }


    /**
     * Client (trình duyệt, app, proxy) đã cắt TCP trước khi Tomcat kịp flush body — thường do đổi trang, React Query
     * hủy request, timeout, hoặc phần mềm trên máy (antivirus). Controller đã xong; không phải lỗi nghiệp vụ hay 500.
     * Không ghi ERROR và không cố ghi phong bì: kết nối đã chết.
     */
    @ExceptionHandler({AsyncRequestNotUsableException.class, ClientAbortException.class})
    public void handleClientAbort(Exception ex, HttpServletRequest request) {
        log.debug("Client aborted request at {}: {}", request.getRequestURI(), ex.getMessage());
    }

    @ExceptionHandler(Exception.class)
    public ResponseEntity<ApiResponse<Void>> handleGlobalException(
            Exception ex, HttpServletRequest request) {
        if (isClientAbort(ex)) {
            handleClientAbort(ex, request);
            return null;
        }
        log.error("Unhandled exception at " + request.getRequestURI(), ex);

        return ResponseEntity
                .status(ErrorCode.INTERNAL_SERVER_ERROR.getHttpStatus())
                .body(ApiResponse.<Void>builder()
                        .success(false)
                        .message(ErrorCode.INTERNAL_SERVER_ERROR.getMessage())
                        .data(null)
                        .build());
    }

    private static boolean isClientAbort(Throwable ex) {
        while (ex != null) {
            if (ex instanceof AsyncRequestNotUsableException || ex instanceof ClientAbortException) {
                return true;
            }
            ex = ex.getCause();
        }
        return false;
    }
    private ResponseEntity<ApiResponse<Void>> packageInputError(ErrorCode code) {
        return ResponseEntity.status(code.getHttpStatus()).body(ApiResponse.<Void>builder()
                .success(false).code(code.name()).message(code.getMessage()).data(null).build());
    }

}

