package com.tlcn.sportsnet_backend.config;


import lombok.Data;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.context.annotation.Configuration;

@Configuration
@ConfigurationProperties(prefix = "sepay")
@Data
public class SePayConfig {
    private String webhookKey;
    private String bankAccount;
    private String bankName;
}
