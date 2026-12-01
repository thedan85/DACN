package com.project.dacn.common;

import com.project.dacn.common.exception.GlobalExceptionHandler;
import com.project.dacn.integration.cloudinary.CloudinaryException;
import com.project.dacn.integration.shipping.ShippingException;
import com.project.dacn.common.response.ApiResponse;
import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;
import org.junit.jupiter.api.Test;
import org.slf4j.LoggerFactory;
import org.springframework.http.ResponseEntity;

import static org.assertj.core.api.Assertions.assertThat;

class ProviderErrorRedactionTest {

    private final GlobalExceptionHandler handler = new GlobalExceptionHandler();

    @Test
    void uploadFailureDoesNotEchoProviderDetails() {
        ResponseEntity<ApiResponse<?>> response = handler.handleCloudinary(
                new CloudinaryException("Cloudinary account ibk3z2nt failed with api key 7576"));
        assertThat(response.getStatusCode().value()).isEqualTo(502);
        assertThat(response.getBody().getMessage()).isEqualTo("Upload failed");
    }

    @Test
    void providerFailuresDoNotWriteProviderDetailsToLogs() {
        Logger logger = (Logger) LoggerFactory.getLogger(GlobalExceptionHandler.class);
        ListAppender<ILoggingEvent> appender = new ListAppender<>();
        appender.start();
        logger.addAppender(appender);

        String cloudinaryDetails = "Cloudinary account secret-marker-cloudinary rejected";
        String shippingDetails = "GHN token secret-marker-shipping rejected";
        try {
            handler.handleCloudinary(new CloudinaryException(cloudinaryDetails));
            handler.handleShipping(new ShippingException(shippingDetails));

            assertThat(appender.list)
                    .extracting(ILoggingEvent::getFormattedMessage)
                    .noneMatch(message -> message.contains(cloudinaryDetails)
                            || message.contains(shippingDetails));
        } finally {
            logger.detachAppender(appender);
            appender.stop();
        }
    }

    @Test
    void shippingFailureDoesNotEchoProviderDetails() {
        ResponseEntity<ApiResponse<?>> response = handler.handleShipping(
                new ShippingException("GHN token a2489390 rejected"));
        assertThat(response.getStatusCode().value()).isEqualTo(502);
        assertThat(response.getBody().getMessage()).isEqualTo("Shipping provider unavailable");
    }
}
