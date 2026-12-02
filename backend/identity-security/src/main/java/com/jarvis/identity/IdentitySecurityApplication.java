package com.jarvis.identity;

import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;

@SpringBootApplication(excludeName = "org.springframework.boot.security.autoconfigure.UserDetailsServiceAutoConfiguration")
public class IdentitySecurityApplication {
    public static void main(String[] args) {
        SpringApplication.run(IdentitySecurityApplication.class, args);
    }
}
