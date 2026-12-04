package com.jarvis.identity.oauth;

import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.Base64;
import java.util.Collections;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;
import java.util.function.Supplier;
import jakarta.servlet.http.HttpServletRequest;

import org.springframework.boot.autoconfigure.condition.ConditionalOnBean;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import com.jarvis.identity.credential.PasswordAuthentication;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.oauth2.core.OAuth2AuthenticationException;
import org.springframework.security.oauth2.jwt.JwtEncoder;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.util.UriComponentsBuilder;

/** Wiring for an accepted login interaction and directly authenticated workload connector. */
@RestController
@ConditionalOnBean(IdentityHttp.Bindings.class)
final class IdentityHttp {
    private static final String FORM = MediaType.APPLICATION_FORM_URLENCODED_VALUE;
    private static final String BFF = "nextjs-bff";
    private static final String ASSISTANT = "assistant-conversation";
    private static final Set<String> CODE = Set.of("grant_type", "code", "redirect_uri", "code_verifier");
    private static final Set<String> REFRESH = Set.of("grant_type", "refresh_token");

    record Authorization(String client, String redirect, String state, Set<String> scopes,
                         String challenge, String method, String audience) {}
    record ApprovedLogin(PasswordAuthentication.VerifiedLogin proof, Instant authenticatedAt) {}

    interface LoginInteraction {
        /** Return only a fresh verified login whose CSRF-protected approval binds this exact OAuth request. */
        ApprovedLogin approved(HttpServletRequest request, Authorization authorization);
    }

    record Bindings(LoginInteraction login, AuthorizationCodes codes, Sessions sessions, ServiceDelegation delegation,
                    VerifiedPeers peers, JwtEncoder encoder, String signingKey, String issuer, String client,
                    Set<String> allowedScopes, Set<String> assistantOperations, Clock clock) {
        Bindings {
            Objects.requireNonNull(login);
            Objects.requireNonNull(codes);
            Objects.requireNonNull(sessions);
            Objects.requireNonNull(delegation);
            Objects.requireNonNull(peers);
            Objects.requireNonNull(encoder);
            Objects.requireNonNull(clock);
            allowedScopes = Set.copyOf(allowedScopes);
            assistantOperations = Set.copyOf(assistantOperations);
            if (!OAuthClients.isHttpsUri(issuer) || URI.create(issuer).getRawQuery() != null
                    || !OAuthClients.isIdentifier(client) || !OAuthClients.validScopes(allowedScopes)
                    || !OAuthClients.validScopes(assistantOperations) || !OAuthClients.isIdentifier(signingKey)) {
                throw new IllegalArgumentException("Invalid Identity HTTP binding");
            }
        }
    }

    private final Bindings binding;

    IdentityHttp(Bindings binding) {
        this.binding = Objects.requireNonNull(binding);
    }

    @GetMapping("/oauth2/authorize")
    ResponseEntity<?> authorize(HttpServletRequest request) {
        return guarded(() -> {
            if (!request.isSecure() || !parameters(request, Set.of("response_type", "client_id",
                    "redirect_uri", "state", "scope", "code_challenge", "code_challenge_method", "audience"))
                    || !"code".equals(request.getParameter("response_type"))) return oauthError(400, "invalid_request");
            var input = new Authorization(parameter(request, "client_id"), parameter(request, "redirect_uri"),
                    parameter(request, "state"), Set.of(parameter(request, "scope").split(" ", -1)),
                    parameter(request, "code_challenge"), parameter(request, "code_challenge_method"),
                    parameter(request, "audience"));
            if (!binding.client().equals(input.client()) || !binding.allowedScopes().containsAll(input.scopes())
                    || !OAuthClients.validScopes(input.scopes())) return oauthError(400, "invalid_request");
            if (!binding.codes().accepts(input)) return oauthError(400, "invalid_request");
            if (binding.login() instanceof BrowserLogin browser) {
                return browser.challenge(request, input, request.getRequestURI());
            }
            return issue(input, binding.login().approved(request, input));
        });
    }

    @PostMapping(path = "/oauth2/authorize", consumes = FORM)
    ResponseEntity<?> approve(HttpServletRequest request) {
        return guarded(() -> {
            requireForm(request, Set.of("csrf", "account", "password"));
            if (!(binding.login() instanceof BrowserLogin browser)) return decision(false);
            var login = browser.complete(request);
            return login == null ? decision(false) : issue(login.authorization(), login.login());
        });
    }

    private ResponseEntity<?> issue(Authorization input, ApprovedLogin login) {
        var now = binding.clock().instant();
        if (login == null || login.proof() == null || login.authenticatedAt() == null
                || login.authenticatedAt().isAfter(now) || !login.authenticatedAt().isAfter(now.minusSeconds(300))) {
            return oauthError(403, "access_denied");
        }
        var proof = login.proof();
        var principal = UsernamePasswordAuthenticationToken.authenticated(proof.account().toString(), null, Set.of());
        var issued = binding.codes().issue(principal, proof.revision(), login.authenticatedAt(),
                binding.issuer().replaceFirst("/$", "") + "/oauth2/authorize", input.client(), input.redirect(),
                input.state(), input.scopes(), input.challenge(), input.method(), input.audience());
        var redirect = UriComponentsBuilder.fromUriString(issued.getRedirectUri())
                .queryParam("code", issued.getAuthorizationCode().getTokenValue())
                .queryParam("state", issued.getState()).queryParam("iss", binding.issuer()).build().encode().toUri();
        return headers(303).location(redirect).build();
    }

    @PostMapping(path = "/oauth2/token", consumes = FORM)
    ResponseEntity<?> token(HttpServletRequest request) {
        return guarded(() -> {
            requirePeer(request, BFF);
            var credentials = basic(request);
            if (credentials == null || !binding.client().equals(credentials[0])) {
                return headers(401).header(HttpHeaders.WWW_AUTHENTICATE, "Basic").body(Map.of("error", "invalid_client"));
            }
            return switch (parameter(request, "grant_type")) {
                case "authorization_code" -> {
                    requireForm(request, CODE);
                    var exchange = binding.codes().redeem(credentials[0], credentials[1], parameter(request, "code"),
                            parameter(request, "redirect_uri"), parameter(request, "code_verifier"));
                    var access = exchange.tokens().getAccessToken();
                    yield tokens(access.getTokenValue(), access.getExpiresAt(), exchange.refreshToken());
                }
                case "refresh_token" -> {
                    requireForm(request, REFRESH);
                    var rotation = binding.sessions().rotate(credentials[0], credentials[1], parameter(request, "refresh_token"));
                    if (rotation.isEmpty()) yield oauthError(400, "invalid_grant");
                    var value = rotation.orElseThrow();
                    yield tokens(value.access().getTokenValue(), value.access().getExpiresAt(), value.refreshToken());
                }
                default -> oauthError(400, "unsupported_grant_type");
            };
        });
    }

    @PostMapping("/api/v1/auth/session/logout")
    ResponseEntity<?> logout(HttpServletRequest request) {
        return guarded(() -> {
            requirePeer(request, BFF);
            return decision(binding.sessions().logout(bearer(request), binding.client(), binding.allowedScopes()));
        });
    }

    @PostMapping(path = "/api/v1/auth/session/revoke", consumes = FORM)
    ResponseEntity<?> revoke(HttpServletRequest request) {
        return guarded(() -> {
            requirePeer(request, BFF);
            requireForm(request, Set.of("subject", "session"));
            return decision(binding.sessions().administrativelyRevoke(bearer(request), binding.client(),
                    binding.allowedScopes(), uuid(request, "subject"), uuid(request, "session")));
        });
    }

    @PostMapping(path = "/api/v1/auth/session/current", consumes = FORM)
    ResponseEntity<?> current(HttpServletRequest request) {
        return guarded(() -> {
            requirePeer(request, BFF);
            requireForm(request, Set.of("operation"));
            return decision(binding.delegation().permitsIssuance(request, route(request), bearer(request), binding.client()));
        });
    }

    @PostMapping(path = "/api/v1/auth/assistant-assertions", consumes = FORM)
    ResponseEntity<?> assertion(HttpServletRequest request) {
        return guarded(() -> {
            requireForm(request, Set.of("operation", "resource"));
            return binding.delegation().issue(request, route(request), uuid(request, "resource"), bearer(request),
                    binding.client(), binding.encoder(), binding.signingKey())
                    .<ResponseEntity<?>>map(value -> headers(200).body(Map.of("assertion", value))).orElseGet(() -> decision(false));
        });
    }

    @PostMapping(path = "/api/v1/auth/assistant-assertions/current", consumes = FORM)
    ResponseEntity<?> assertionCurrent(HttpServletRequest request) {
        return guarded(() -> {
            requireForm(request, Set.of("operation", "client", "subject", "session", "expires"));
            return decision(binding.delegation().permitsReceive(request, route(request), parameter(request, "client"),
                    uuid(request, "subject"), uuid(request, "session"),
                    Instant.ofEpochSecond(Long.parseLong(parameter(request, "expires")))));
        });
    }

    @PostMapping(path = "/api/v1/auth/ai-generation", consumes = FORM)
    ResponseEntity<?> generation(HttpServletRequest request) {
        return guarded(() -> {
            requirePeer(request, ASSISTANT);
            requireForm(request, Set.of("grant", "resource", "action"));
            var source = uuid(request, "grant");
            var resource = uuid(request, "resource");
            return switch (parameter(request, "action")) {
                case "issue" -> headers(200).body(Map.of("assertion", binding.delegation()
                        .issueGeneration(request, source, resource, binding.encoder(), binding.signingKey())));
                case "current" -> decision(binding.delegation().permitsGeneration(request, source, resource));
                default -> oauthError(400, "invalid_request");
            };
        });
    }

    @PostMapping(path = "/api/v1/auth/ai-generation/current", consumes = FORM)
    ResponseEntity<?> generationCurrent(HttpServletRequest request) {
        return guarded(() -> {
            requirePeer(request, "ai-intelligence");
            requireForm(request, Set.of("grant", "resource", "subject", "session", "client", "expires"));
            var expiry = parameter(request, "expires");
            if (!expiry.matches("[0-9]{1,12}")) throw new IllegalArgumentException();
            return decision(binding.delegation().permitsGenerationReceive(request, uuid(request, "grant"),
                    uuid(request, "resource"), uuid(request, "subject"), uuid(request, "session"),
                    parameter(request, "client"), Instant.ofEpochSecond(Long.parseLong(expiry))));
        });
    }

    private ServiceDelegation.Route route(HttpServletRequest request) {
        var operation = parameter(request, "operation");
        if (!binding.assistantOperations().contains(operation)) throw new SecurityException();
        return new ServiceDelegation.Route(BFF, ASSISTANT, operation);
    }

    private ResponseEntity<?> tokens(String access, Instant expires, String refresh) {
        long remaining = Duration.between(binding.clock().instant(), expires).toSeconds();
        if (remaining <= 0 || remaining > 300) return oauthError(503, "temporarily_unavailable");
        return headers(200).body(Map.of("token_type", "Bearer", "access_token", access,
                "refresh_token", refresh, "expires_in", remaining));
    }

    private void requirePeer(HttpServletRequest request, String service) {
        if (!service.equals(binding.peers().client(request).service())) throw new SecurityException();
    }

    private static UUID uuid(HttpServletRequest request, String name) {
        var value = parameter(request, name);
        if (!AccessTokens.isUuid(value)) throw new IllegalArgumentException();
        return UUID.fromString(value);
    }

    private static void requireForm(HttpServletRequest request, Set<String> names) {
        if (request.getQueryString() != null || !parameters(request, names)) throw new IllegalArgumentException();
    }

    private static boolean parameters(HttpServletRequest request, Set<String> names) {
        return request.getParameterMap().keySet().equals(names) && names.stream().allMatch(name -> {
            var values = request.getParameterValues(name);
            return values.length == 1 && !values[0].isEmpty() && values[0].length() <= 1024;
        });
    }

    private static String parameter(HttpServletRequest request, String name) {
        var values = request.getParameterValues(name);
        if (values == null || values.length != 1 || values[0].isEmpty() || values[0].length() > 1024) {
            throw new IllegalArgumentException();
        }
        return values[0];
    }

    private static String header(HttpServletRequest request) {
        var values = Collections.list(request.getHeaders(HttpHeaders.AUTHORIZATION));
        return values.size() == 1 ? values.getFirst() : "";
    }

    private static String bearer(HttpServletRequest request) {
        var header = header(request);
        if (!header.matches("Bearer [A-Za-z0-9_-]+\\.[A-Za-z0-9_-]+\\.[A-Za-z0-9_-]+") || header.length() > 4103) {
            throw new SecurityException();
        }
        return header.substring(7);
    }

    private static String[] basic(HttpServletRequest request) {
        var header = header(request);
        if (!header.matches("Basic [A-Za-z0-9+/=]{1,208}")) return null;
        try {
            var value = new String(Base64.getDecoder().decode(header.substring(6)), StandardCharsets.US_ASCII);
            var parts = value.split(":", -1);
            return parts.length == 2 && OAuthClients.isIdentifier(parts[0])
                    && parts[1].matches("[A-Za-z0-9_-]{32,72}") ? parts : null;
        } catch (IllegalArgumentException invalid) {
            return null;
        }
    }

    private static ResponseEntity<?> guarded(Supplier<ResponseEntity<?>> operation) {
        try {
            return operation.get();
        } catch (OAuth2AuthenticationException denied) {
            var code = denied.getError().getErrorCode();
            return switch (code) {
                case "invalid_client" -> headers(401).header(HttpHeaders.WWW_AUTHENTICATE, "Basic").body(Map.of("error", code));
                case "access_denied" -> oauthError(403, code);
                case "invalid_request", "invalid_grant" -> oauthError(400, code);
                default -> oauthError(400, "invalid_request");
            };
        } catch (IllegalArgumentException malformed) {
            return oauthError(400, "invalid_request");
        } catch (SecurityException denied) {
            return decision(false);
        } catch (RuntimeException unavailable) {
            return oauthError(503, "temporarily_unavailable");
        }
    }

    private static ResponseEntity<?> decision(boolean allowed) {
        return allowed ? headers(204).build() : oauthError(403, "access_denied");
    }

    private static ResponseEntity<?> oauthError(int status, String code) {
        return headers(status).body(Map.of("error", code));
    }

    private static ResponseEntity.BodyBuilder headers(int status) {
        return ResponseEntity.status(status).header(HttpHeaders.CACHE_CONTROL, "no-store")
                .header("Pragma", "no-cache").header("Referrer-Policy", "no-referrer");
    }
}
