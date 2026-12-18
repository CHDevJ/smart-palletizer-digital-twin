package com.example.demo.config;

import org.springframework.scheduling.annotation.EnableScheduling;
import org.springframework.context.annotation.Configuration;
import org.springframework.scheduling.annotation.EnableAsync;

/** Planning runs in the background on Spring Boot's applicationTaskExecutor. */
@Configuration
@EnableAsync
@EnableScheduling
public class AsyncConfig {
}
