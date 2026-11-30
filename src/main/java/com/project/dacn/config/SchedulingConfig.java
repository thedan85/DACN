package com.project.dacn.config;

import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.scheduling.concurrent.ThreadPoolTaskScheduler;

/**
 * Default scheduler for {@code @Scheduled} workers.
 *
 * <p>The GHN scheduler bean is also a {@code TaskScheduler}, so Spring would
 * otherwise use its single thread for every scheduled job. A slow Rabbit
 * confirm in the outbox relay then delays realtime signal dispatch past the
 * next order transition, and the inbox coalesces the two revisions.
 */
@Configuration
public class SchedulingConfig {

    @Bean
    public ThreadPoolTaskScheduler taskScheduler() {
        ThreadPoolTaskScheduler scheduler = new ThreadPoolTaskScheduler();
        scheduler.setPoolSize(4);
        scheduler.setThreadNamePrefix("scheduled-");
        scheduler.setWaitForTasksToCompleteOnShutdown(true);
        scheduler.setAwaitTerminationSeconds(30);
        return scheduler;
    }
}
