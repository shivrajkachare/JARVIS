package com.jarvis.automation;

import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.boot.kafka.autoconfigure.KafkaAutoConfiguration;

@SpringBootApplication(excludeName = "org.springframework.boot.security.autoconfigure.UserDetailsServiceAutoConfiguration",
        exclude = KafkaAutoConfiguration.class)
public class TaskAutomationApplication {
    public static void main(String[] args) {
        SpringApplication.run(TaskAutomationApplication.class, args);
    }
}
