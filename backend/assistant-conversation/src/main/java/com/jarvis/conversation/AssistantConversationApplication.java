package com.jarvis.conversation;

import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.boot.kafka.autoconfigure.KafkaAutoConfiguration;

@SpringBootApplication(excludeName = "org.springframework.boot.security.autoconfigure.UserDetailsServiceAutoConfiguration",
        exclude = KafkaAutoConfiguration.class)
public class AssistantConversationApplication {
    public static void main(String[] args) {
        SpringApplication.run(AssistantConversationApplication.class, args);
    }
}
