package com.dileephl.marketscanner.config;

import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.scheduling.concurrent.ThreadPoolTaskScheduler;

@Configuration(proxyBeanMethods = false)
@ConditionalOnProperty(name = "scanner.watch-push.enabled", havingValue = "true")
public class WatchPushSchedulingConfig {
    @Bean(defaultCandidate = false)
    ThreadPoolTaskScheduler watchPushScheduler() {
        var scheduler = new ThreadPoolTaskScheduler();
        scheduler.setThreadNamePrefix("watch-push-");
        return scheduler;
    }
}
