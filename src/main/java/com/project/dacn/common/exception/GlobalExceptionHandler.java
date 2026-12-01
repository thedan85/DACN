package com.project.dacn.common.exception;

import com.project.dacn.common.response.ApiResponse;
import com.project.dacn.integration.realtime.RealtimeRequestValidationException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.validation.ConstraintViolationException;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.context.MessageSource;
import org.springframework.context.i18n.LocaleContextHolder;
import org.springframework.dao.ConcurrencyFailureException;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.http.ResponseEntity;
import org.springframework.http.converter.HttpMessageNotReadableException;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.security.authentication.AnonymousAuthenticationToken;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.AuthenticationException;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.web.bind.MethodArgumentNotValidException;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;
import org.springframework.web.method.annotation.MethodArgumentTypeMismatchException;
import org.springframework.web.servlet.resource.NoResourceFoundException;

@RestControllerAdvice
public class GlobalExceptionHandler {

    private static final Logger log = LoggerFactory.getLogger(GlobalExceptionHandler.class);

    @Autowired
    private MessageSource messageSource;

    @ExceptionHandler(ResourceNotFoundException.class)
    public ResponseEntity<ApiResponse<?>> handleNotFound(ResourceNotFoundException ex) {
        return ResponseEntity.status(404)
                .body(ApiResponse.of(404, ex.getMessage(), null));
    }

    @ExceptionHandler(NoResourceFoundException.class)
    public ResponseEntity<ApiResponse<?>> handleNoResource(NoResourceFoundException ex) {
        return ResponseEntity.status(404)
                .body(ApiResponse.of(404, "resource not found", null));
    }

    @ExceptionHandler(DataIntegrityViolationException.class)
    public ResponseEntity<ApiResponse<?>> handleConflict(DataIntegrityViolationException ex) {
        log.warn("Data integrity violation", ex);
        return ResponseEntity.status(409)
                .body(ApiResponse.of(409, "resource already exists or is still referenced", null));
    }

    @ExceptionHandler(ConcurrencyFailureException.class)
    public ResponseEntity<ApiResponse<?>> handleConcurrency(ConcurrencyFailureException ex) {
        log.warn("Concurrent write conflicted: {}", ex.getClass().getSimpleName());
        return ResponseEntity.status(409)
                .body(ApiResponse.of(409, "resource is busy; refresh state before trying again", null));
    }

    @ExceptionHandler(jakarta.persistence.PessimisticLockException.class)
    public ResponseEntity<ApiResponse<?>> handleJpaLockConflict(
            jakarta.persistence.PessimisticLockException ex) {
        log.warn("JPA lock conflict: {}", ex.getClass().getSimpleName());
        return ResponseEntity.status(409)
                .body(ApiResponse.of(409, "resource is busy; refresh state before trying again", null));
    }

    @ExceptionHandler(DuplicateResourceException.class)
    public ResponseEntity<ApiResponse<?>> handleDuplicate(DuplicateResourceException ex) {
        return ResponseEntity.status(409)
                .body(ApiResponse.of(409, ex.getMessage(), null));
    }

    @ExceptionHandler(OutOfStockException.class)
    public ResponseEntity<ApiResponse<?>> handleOutOfStock(OutOfStockException ex) {
        return ResponseEntity.status(409)
                .body(ApiResponse.of(409, ex.getMessage(), null));
    }

    @ExceptionHandler(InvalidOrderStateException.class)
    public ResponseEntity<ApiResponse<?>> handleInvalidOrderState(InvalidOrderStateException ex) {
        return ResponseEntity.status(409)
                .body(ApiResponse.of(409, ex.getMessage(), null));
    }

    @ExceptionHandler(UserRuleViolationException.class)
    public ResponseEntity<ApiResponse<?>> handleUserRuleViolation(UserRuleViolationException ex) {
        String message = messageSource.getMessage(ex.getMessageKey(), ex.getArgs(),
                ex.getMessageKey(), LocaleContextHolder.getLocale());
        return ResponseEntity.status(409)
                .body(ApiResponse.of(409, message, null));
    }

    @ExceptionHandler(RoleRuleViolationException.class)
    public ResponseEntity<ApiResponse<?>> handleRoleRuleViolation(RoleRuleViolationException ex) {
        String message = messageSource.getMessage(ex.getMessageKey(), ex.getArgs(),
                ex.getMessageKey(), LocaleContextHolder.getLocale());
        return ResponseEntity.status(409)
                .body(ApiResponse.of(409, message, null));
    }

    @ExceptionHandler(AdminAuthorityException.class)
    public ResponseEntity<ApiResponse<?>> handleAdminAuthority(AdminAuthorityException ex) {
        String message = messageSource.getMessage(AdminAuthorityException.MESSAGE_KEY, null,
                "You don't have permission to assign this role", LocaleContextHolder.getLocale());
        return ResponseEntity.status(403)
                .body(ApiResponse.of(403, message, null));
    }

    @ExceptionHandler(MethodArgumentNotValidException.class)
    public ResponseEntity<ApiResponse<?>> handleValidation(MethodArgumentNotValidException ex) {
        String message = ex.getBindingResult().getFieldErrors().stream()
                .map(fe -> fe.getField() + ": " + fe.getDefaultMessage())
                .sorted()
                .collect(java.util.stream.Collectors.joining("; "));
        if (message.isBlank()) {
            message = "validation failed";
        }
        return ResponseEntity.badRequest()
                .body(ApiResponse.of(400, message, null));
    }

    @ExceptionHandler(RealtimeRequestValidationException.class)
    public ResponseEntity<ApiResponse<?>> handleRealtimeValidation(RealtimeRequestValidationException ex) {
        return ResponseEntity.badRequest()
                .body(ApiResponse.of(400, "invalid realtime credential request", null));
    }

    @ExceptionHandler(com.project.dacn.integration.realtime.RealtimeUnavailableException.class)
    public ResponseEntity<ApiResponse<?>> handleRealtimeUnavailable(
            com.project.dacn.integration.realtime.RealtimeUnavailableException ex) {
        return ResponseEntity.status(503)
                .body(ApiResponse.of(503, "realtime credentials unavailable", null));
    }

    @ExceptionHandler(ConstraintViolationException.class)
    public ResponseEntity<ApiResponse<?>> handleConstraintViolation(ConstraintViolationException ex) {
        return ResponseEntity.badRequest()
                .body(ApiResponse.of(400, ex.getMessage(), null));
    }

    @ExceptionHandler(IllegalArgumentException.class)
    public ResponseEntity<ApiResponse<?>> handleIllegalArgument(IllegalArgumentException ex) {
        return ResponseEntity.badRequest()
                .body(ApiResponse.of(400, ex.getMessage(), null));
    }

    @ExceptionHandler(MethodArgumentTypeMismatchException.class)
    public ResponseEntity<ApiResponse<?>> handleTypeMismatch(MethodArgumentTypeMismatchException ex) {
        return ResponseEntity.badRequest()
                .body(ApiResponse.of(400, "invalid value for " + ex.getName(), null));
    }

    @ExceptionHandler(com.project.dacn.integration.cloudinary.CloudinaryException.class)
    public ResponseEntity<ApiResponse<?>> handleCloudinary(
            com.project.dacn.integration.cloudinary.CloudinaryException ex) {
        log.error("Cloudinary upload failed");
        return ResponseEntity.status(502)
                .body(ApiResponse.of(502, "Upload failed", null));
    }

    @ExceptionHandler(com.project.dacn.integration.shipping.ShippingException.class)
    public ResponseEntity<ApiResponse<?>> handleShipping(
            com.project.dacn.integration.shipping.ShippingException ex) {
        log.error("Shipping provider request failed");
        return ResponseEntity.status(502).body(ApiResponse.of(502, "Shipping provider unavailable", null));
    }

    @ExceptionHandler(org.springframework.web.multipart.MaxUploadSizeExceededException.class)
    public ResponseEntity<ApiResponse<?>> handleOversize(
            org.springframework.web.multipart.MaxUploadSizeExceededException ex) {
        return ResponseEntity.badRequest()
                .body(ApiResponse.of(400, "file too large: max 10MB", null));
    }

    @ExceptionHandler(org.springframework.web.multipart.support.MissingServletRequestPartException.class)
    public ResponseEntity<ApiResponse<?>> handleMissingPart(
            org.springframework.web.multipart.support.MissingServletRequestPartException ex) {
        return ResponseEntity.badRequest()
                .body(ApiResponse.of(400, "missing file part: " + ex.getRequestPartName(), null));
    }

    @ExceptionHandler(HttpMessageNotReadableException.class)
    public ResponseEntity<ApiResponse<?>> handleNotReadable(HttpMessageNotReadableException ex) {
        return ResponseEntity.badRequest()
                .body(ApiResponse.of(400, "malformed request body", null));
    }

    // Auth-specific exceptions
    @ExceptionHandler(EmailAlreadyExistsException.class)
    public ResponseEntity<ApiResponse<?>> handleEmailExists(EmailAlreadyExistsException ex) {
        String message = messageSource.getMessage("error.email.exists", null, 
                "Email already exists", LocaleContextHolder.getLocale());
        return ResponseEntity.status(409)
                .body(ApiResponse.of(409, message, null));
    }

    @ExceptionHandler(AccountNotFoundException.class)
    public ResponseEntity<ApiResponse<?>> handleAccountNotFound(AccountNotFoundException ex) {
        String message = messageSource.getMessage("error.account.not.found", null,
                "The account does not exist", LocaleContextHolder.getLocale());
        return ResponseEntity.status(404)
                .body(ApiResponse.of(404, message, null));
    }

    @ExceptionHandler(GoogleLoginNotAllowedException.class)
    public ResponseEntity<ApiResponse<?>> handleGoogleLoginNotAllowed(
            GoogleLoginNotAllowedException ex) {
        return ResponseEntity.status(403)
                .body(ApiResponse.of(403, ex.getMessage(), null));
    }

    @ExceptionHandler(GoogleLoginNotConfiguredException.class)
    public ResponseEntity<ApiResponse<?>> handleGoogleLoginNotConfigured(
            GoogleLoginNotConfiguredException ex) {
        log.error("Google sign-in requested but app.auth.google.client-id is not set");
        return ResponseEntity.status(503)
                .body(ApiResponse.of(503, ex.getMessage(), null));
    }

    @ExceptionHandler(VietQrNotConfiguredException.class)
    public ResponseEntity<ApiResponse<?>> handleVietQrNotConfigured(
            VietQrNotConfiguredException ex) {
        log.error("VietQR requested but configuration is missing: {}", ex.getMessage());
        return ResponseEntity.status(503)
                .body(ApiResponse.of(503, ex.getMessage(), null));
    }

    @ExceptionHandler(ForecastNotAvailableException.class)
    public ResponseEntity<ApiResponse<?>> handleForecastNotAvailable(
            ForecastNotAvailableException ex) {
        return ResponseEntity.status(503)
                .body(ApiResponse.of(503, ex.getMessage(), null));
    }


    @ExceptionHandler(InvalidPasswordException.class)
    public ResponseEntity<ApiResponse<?>> handleInvalidPassword(InvalidPasswordException ex) {
        String message = messageSource.getMessage("error.password.invalid", null,
                "Invalid password", LocaleContextHolder.getLocale());
        return ResponseEntity.status(401)
                .body(ApiResponse.of(401, message, null));
    }

    @ExceptionHandler(UserLockedException.class)
    public ResponseEntity<ApiResponse<?>> handleUserLocked(UserLockedException ex) {
        String message = messageSource.getMessage("error.user.locked", null,
                "User account is locked", LocaleContextHolder.getLocale());
        return ResponseEntity.status(403)
                .body(ApiResponse.of(403, message, null));
    }

    @ExceptionHandler(RateLimitExceededException.class)
    public ResponseEntity<ApiResponse<?>> handleRateLimit(RateLimitExceededException ex) {
        return ResponseEntity.status(429)
                .body(ApiResponse.of(429, ex.getMessage(), null));
    }

    @ExceptionHandler(InvalidTokenException.class)
    public ResponseEntity<ApiResponse<?>> handleInvalidToken(InvalidTokenException ex) {
        String message = messageSource.getMessage("error.token.invalid", null,
                "Invalid or expired token", LocaleContextHolder.getLocale());
        return ResponseEntity.status(401)
                .body(ApiResponse.of(401, message, null));
    }

    // Security exceptions - prevent @PreAuthorize from becoming 500
    @ExceptionHandler(AccessDeniedException.class)
    public ResponseEntity<ApiResponse<?>> handleAccessDenied(AccessDeniedException ex, HttpServletRequest request) {
        // Distinguish between anonymous (401) and authenticated but lacking permission (403)
        Authentication auth = SecurityContextHolder.getContext().getAuthentication();
        boolean isAnonymous = auth == null || !auth.isAuthenticated() 
                || auth instanceof AnonymousAuthenticationToken;
        
        if (isAnonymous) {
            // User not authenticated -> 401
            String message = messageSource.getMessage("error.unauthorized", null,
                    "Unauthorized", LocaleContextHolder.getLocale());
            return ResponseEntity.status(401)
                    .body(ApiResponse.of(401, message, null));
        } else {
            // User authenticated but lacks permission -> 403
            String message = messageSource.getMessage("error.forbidden", null,
                    "Access denied", LocaleContextHolder.getLocale());
            return ResponseEntity.status(403)
                    .body(ApiResponse.of(403, message, null));
        }
    }

    @ExceptionHandler(AuthenticationException.class)
    public ResponseEntity<ApiResponse<?>> handleAuthentication(AuthenticationException ex) {
        String message = messageSource.getMessage("error.unauthorized", null,
                "Unauthorized", LocaleContextHolder.getLocale());
        return ResponseEntity.status(401)
                .body(ApiResponse.of(401, message, null));
    }

    @ExceptionHandler(Exception.class)
    public ResponseEntity<ApiResponse<?>> handleGeneric(Exception ex) {
        log.error("Unhandled exception", ex);
        return ResponseEntity.internalServerError()
                .body(ApiResponse.of(500, "internal server error", null));
    }
}
