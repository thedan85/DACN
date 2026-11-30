package com.project.dacn;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.scheduling.concurrent.ThreadPoolTaskScheduler;
import org.springframework.test.context.ActiveProfiles;

import static org.assertj.core.api.Assertions.assertThat;

@SpringBootTest
@ActiveProfiles("test")
class SchedulingConfigTest {

    @Autowired
    @Qualifier("taskScheduler")
    ThreadPoolTaskScheduler scheduler;

    @Test
    void defaultSchedulerHasMoreThanOneThread() {
        assertThat(scheduler.getPoolSize()).isGreaterThan(1);
    }
}
