package com.project.dacn.integration.payment.vietqr;

import com.project.dacn.common.response.ApiResponse;
import com.project.dacn.dto.request.payment.VietQrWebhookRequest;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;

@RestController
@RequestMapping("/api/v1/webhooks/vietqr")
@RequiredArgsConstructor
public class VietQrWebhookController {
    private final VietQrWebhookService service;
    private final VietQrProperties properties;

    @PostMapping
    public ResponseEntity<ApiResponse<?>> handle(
            @RequestHeader(value = "X-VietQR-Webhook-Token", required = false) String token,
            @Valid @RequestBody VietQrWebhookRequest request) {
        String secret = properties.getWebhookSecret();
        if (secret == null || secret.isBlank()) {
            return ResponseEntity.status(503).body(ApiResponse.of(503, "webhook disabled", null));
        }
        if (token == null || !MessageDigest.isEqual(secret.getBytes(StandardCharsets.UTF_8),
                token.getBytes(StandardCharsets.UTF_8))) {
            return ResponseEntity.status(401).body(ApiResponse.of(401, "unauthorized", null));
        }
        return ResponseEntity.ok(ApiResponse.ok(service.handle(request)));
    }
}
