package com.dileephl.marketscanner.config;

import org.springframework.boot.context.properties.ConfigurationProperties;

@ConfigurationProperties(prefix = "scanner.watch-push")
public record WatchPushProperties(boolean enabled, String subject, String publicKey, String privateKey) {}
