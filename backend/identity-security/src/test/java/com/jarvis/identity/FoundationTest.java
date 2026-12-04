package com.jarvis.identity;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.util.Arrays;
import java.util.List;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.context.ApplicationContext;
import org.springframework.security.core.userdetails.UserDetailsService;
import org.springframework.test.context.ActiveProfiles;

import static org.junit.jupiter.api.Assertions.*;

@ActiveProfiles("test")
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
        properties = {"spring.datasource.url=jdbc:invalid:foundation-must-not-connect", "spring.flyway.enabled=true"},
        useMainMethod = SpringBootTest.UseMainMethod.ALWAYS)
class FoundationTest {
    @LocalServerPort
    private int port;

    @Autowired
    private ApplicationContext context;

    @Test
    void startsWithExpectedIdentityAndAnIsolatedPort() {
        assertEquals("identity-security", context.getEnvironment().getProperty("spring.application.name"));
        assertEquals("0", context.getEnvironment().getProperty("server.port"));
        assertTrue(port > 0);
        assertEquals("127.0.0.1", context.getEnvironment().getProperty("server.address"));
    }

    @Test
    void livenessIsMinimalOnBothRoutes() throws Exception {
        for (String path : List.of("/health/live", "/api/v1/health")) {
            var response = get(path);
            assertEquals(200, response.statusCode());
            assertEquals("{\"status\":\"UP\"}", response.body());
            assertEquals("no-store", response.headers().firstValue("Cache-Control").orElseThrow());
        }
    }

    @Test
    void readinessStaysUnavailable() throws Exception {
        var response = get("/health/ready");
        assertEquals(503, response.statusCode());
        assertEquals("{\"status\":\"NOT_READY\"}", response.body());
    }

    @Test
    void deniesAllOtherRoutesAndVerbsWithSafeResponses() throws Exception {
        for (String path : List.of("/api/v1/private", "/actuator/env", "/actuator/configprops", "/error",
                "/login", "/oauth2/authorize", "/oauth2/jwks", "/.well-known/oauth-authorization-server")) {
            var response = get(path);
            assertEquals(403, response.statusCode());
            assertTrue(response.headers().firstValue("Content-Type").orElseThrow()
                    .startsWith("application/problem+json"));
            assertTrue(response.body().contains("\"code\":\"ACCESS_DENIED\""));
            assertTrue(response.body().contains(response.headers().firstValue("X-Request-Id").orElseThrow()));
            assertFalse(response.body().contains("foundation-only-synthetic-marker"));
            var requestId = java.util.UUID.fromString(response.headers().firstValue("X-Request-Id").orElseThrow());
            var correlationId = java.util.UUID.fromString(response.headers().firstValue("X-Correlation-Id").orElseThrow());
            assertNotEquals(requestId, correlationId);
        }
        var post = send("/health/live", "POST");
        assertEquals(403, post.statusCode());
        assertEquals("application/problem+json", post.headers().firstValue("Content-Type").orElseThrow());
        assertTrue(post.body().contains(post.headers().firstValue("X-Request-Id").orElseThrow()));
        for (String path : List.of("/oauth2/token", "/oauth2/register", "/connect/register",
                "/oauth2/revoke", "/oauth2/introspect")) {
            assertEquals(403, send(path, "POST").statusCode());
        }
    }

    @Test
    void hasNoDefaultUserOrInfrastructureClients() {
        assertTrue(context.getBeansOfType(UserDetailsService.class).isEmpty());
        assertTrue(context.getBeansOfType(javax.sql.DataSource.class).isEmpty());
        assertTrue(context.getBeansOfType(org.springframework.transaction.PlatformTransactionManager.class).isEmpty());
        assertTrue(context.getBeansOfType(com.jarvis.identity.domain.IdentityPersistence.class).isEmpty());
        assertTrue(context.getBeansOfType(org.springframework.security.oauth2.jwt.JwtEncoder.class).isEmpty());
        assertTrue(context.getBeansOfType(org.springframework.security.oauth2.jwt.JwtDecoder.class).isEmpty());
        assertTrue(context.getBeansOfType(org.springframework.security.oauth2.server.authorization
                .OAuth2AuthorizationService.class).isEmpty());
        assertFalse(Arrays.stream(context.getBeanDefinitionNames()).anyMatch(List.of(
                "kafkaAdmin", "kafkaTemplate", "kafkaProducerFactory", "kafkaConsumerFactory")::contains));
    }

    @Test
    void rejectsAnAuthenticatedEnvironmentWithoutAnImplementation() {
        assertStartupRejected("--jarvis.environment=local-authenticated",
                "Only the local-foundation JARVIS environment is supported");
    }

    @Test
    void rejectsNonLoopbackBinding() {
        assertStartupRejected("--server.address=0.0.0.0",
                "The foundation requires server.address=127.0.0.1");
    }

    private void assertStartupRejected(String override, String reason) {
        var error = assertThrows(RuntimeException.class, () -> {
            try (var ignored = SpringApplication.run(IdentitySecurityApplication.class, "--server.port=0",
                    "--spring.main.banner-mode=off", "--logging.level.root=OFF", override)) {
                fail("Unsafe configuration started");
            }
        });
        for (Throwable cause = error; cause != null; cause = cause.getCause()) {
            if (reason.equals(cause.getMessage())) {
                return;
            }
        }
        fail("Expected startup rejection: " + reason, error);
    }

    private HttpResponse<String> get(String path) throws Exception {
        return send(path, "GET");
    }

    private HttpResponse<String> send(String path, String method) throws Exception {
        var request = HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port + path))
                .timeout(java.time.Duration.ofSeconds(5))
                .method(method, HttpRequest.BodyPublishers.noBody()).build();
        try (var client = HttpClient.newHttpClient()) {
            return client.send(request, HttpResponse.BodyHandlers.ofString());
        }
    }
}
