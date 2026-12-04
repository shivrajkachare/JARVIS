package com.jarvis.identity;

import java.nio.charset.StandardCharsets;
import java.util.UUID;

import org.springframework.boot.web.server.WebServerFactoryCustomizer;
import org.springframework.boot.web.server.servlet.ConfigurableServletWebServerFactory;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.env.Environment;
import org.springframework.http.HttpMethod;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.config.http.SessionCreationPolicy;
import org.springframework.security.web.SecurityFilterChain;
import org.springframework.security.web.access.AccessDeniedHandler;

@Configuration(proxyBeanMethods = false)
class FoundationConfiguration {
    @Bean
    WebServerFactoryCustomizer<ConfigurableServletWebServerFactory> foundationBinding(Environment environment) {
        return factory -> {
            IdentityRuntimeSettings settings = IdentityRuntimeSettings.from(
                    environment.getProperty("jarvis.environment"), environment.getProperty("server.address"));
            factory.setAddress(settings.address());
        };
    }

    @Bean
    SecurityFilterChain foundationSecurity(HttpSecurity http) {
        AccessDeniedHandler denied = (request, response, exception) -> {
            String requestId = UUID.randomUUID().toString();
            response.setStatus(403);
            response.setHeader("X-Request-Id", requestId);
            response.setHeader("X-Correlation-Id", UUID.randomUUID().toString());
            response.setHeader("Cache-Control", "no-store");
            response.setContentType("application/problem+json");
            response.getOutputStream().write("""
                    {"type":"about:blank","title":"Forbidden","status":403,"code":"ACCESS_DENIED","detail":"Access is denied in this profile.","requestId":"%s"}
                    """.formatted(requestId).getBytes(StandardCharsets.UTF_8));
        };
        http.authorizeHttpRequests(rules -> rules
                        .requestMatchers(HttpMethod.GET, "/health/live", "/health/ready", "/api/v1/health").permitAll()
                        .anyRequest().denyAll())
                .sessionManagement(sessions -> sessions.sessionCreationPolicy(SessionCreationPolicy.STATELESS))
                .exceptionHandling(errors -> errors.accessDeniedHandler(denied)
                        .authenticationEntryPoint((request, response, exception) ->
                                denied.handle(request, response, null)));
        return http.build();
    }
}
