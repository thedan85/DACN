package com.project.dacn.integration.payment.vietqr;

import com.project.dacn.repository.payment.PaymentRepository;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.data.jpa.test.autoconfigure.DataJpaTest;
import org.springframework.data.domain.PageRequest;
import org.springframework.test.context.ActiveProfiles;

import java.time.Instant;

import static org.assertj.core.api.Assertions.assertThat;

@DataJpaTest
@ActiveProfiles("test")
class VietQrAutoConfirmRepositoryTest {
    @Autowired PaymentRepository payments;

    @Test
    void candidateQueryRunsAgainstIsolatedDatabase() {
        assertThat(payments.findAutoConfirmCandidates(Instant.now().minusSeconds(2), PageRequest.of(0, 100)))
                .isEmpty();
    }
}
