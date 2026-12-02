package com.jarvis.identity.oauth;

import java.net.URI;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.time.Clock;
import java.time.Instant;
import java.util.Base64;
import java.util.Objects;
import java.util.UUID;
import java.util.function.Function;
import jakarta.servlet.http.HttpServletRequest;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.util.HtmlUtils;
import com.jarvis.identity.credential.PasswordAuthentication;

/** Identity-owned browser interaction. The connector supplies the trusted throttle source. */
final class BrowserLogin implements IdentityHttp.LoginInteraction {
    private static final String FLOW = BrowserLogin.class.getName() + ".flow";
    private static final SecureRandom RANDOM = new SecureRandom();
    record Pending(IdentityHttp.Authorization authorization, String csrf, Instant expires) {}
    record Completed(IdentityHttp.Authorization authorization, IdentityHttp.ApprovedLogin login) {}
    interface Credentials {
        java.util.Optional<PasswordAuthentication.VerifiedLogin> verify(UUID account, UUID trustedSource, char[] password, UUID attempt);
    }
    interface FailureAudit {
        void append(UUID attempt, UUID trustedSource, Instant at);
    }

    private final String origin;
    private final Credentials credentials;
    private final Function<HttpServletRequest, UUID> source;
    private final FailureAudit audit;
    private final Clock clock;

    BrowserLogin(URI issuer, PasswordAuthentication credentials, Function<HttpServletRequest, UUID> source,
                 FailureAudit audit, Clock clock) {
        this(issuer, credentials::verifyLogin, source, audit, clock);
    }

    BrowserLogin(URI issuer, Credentials credentials, Function<HttpServletRequest, UUID> source,
                 FailureAudit audit, Clock clock) {
        if (!"https".equals(issuer.getScheme()) || issuer.getHost() == null || issuer.getRawUserInfo() != null) {
            throw new IllegalArgumentException("Invalid login origin");
        }
        origin = "https://" + issuer.getHost() + (issuer.getPort() < 0 || issuer.getPort() == 443 ? "" : ":" + issuer.getPort());
        this.credentials = Objects.requireNonNull(credentials);
        this.source = Objects.requireNonNull(source);
        this.audit = Objects.requireNonNull(audit);
        this.clock = Objects.requireNonNull(clock);
    }

    @Override
    public IdentityHttp.ApprovedLogin approved(HttpServletRequest request, IdentityHttp.Authorization authorization) {
        return null;
    }

    ResponseEntity<?> challenge(HttpServletRequest request, IdentityHttp.Authorization authorization, String action) {
        var bytes = new byte[32];
        RANDOM.nextBytes(bytes);
        var csrf = Base64.getUrlEncoder().withoutPadding().encodeToString(bytes);
        var session = request.getSession(true);
        var expires = clock.instant().plusSeconds(180);
        synchronized (session) {
            request.changeSessionId();
            session.setAttribute(FLOW, new Pending(authorization, csrf, expires));
        }
        return ResponseEntity.ok().contentType(MediaType.TEXT_HTML).header("Cache-Control", "no-store")
                .header("Referrer-Policy", "no-referrer")
                .header("Content-Security-Policy", "default-src 'none'; form-action 'self'; frame-ancestors 'none'; base-uri 'none'")
                .body("""
                        <!doctype html><html lang="en"><meta charset="utf-8">
                        <meta name="viewport" content="width=device-width, initial-scale=1">
                        <title>Sign in to JARVIS</title><main><h1>Sign in to JARVIS</h1>
                        <form method="post" action="%s">
                        <input type="hidden" name="csrf" value="%s">
                        <p><label for="account">Account ID</label><br>
                        <input id="account" name="account" autocomplete="username" required maxlength="36"></p>
                        <p><label for="password">Password</label><br>
                        <input id="password" name="password" type="password" autocomplete="current-password" required maxlength="256"></p>
                        <button type="submit">Sign in</button></form></main></html>
                        """.formatted(HtmlUtils.htmlEscape(action), csrf));
    }

    Completed complete(HttpServletRequest request) {
        if (!request.isSecure() || !origin.equals(request.getHeader("Origin"))) return null;
        var session = request.getSession(false);
        if (session == null) return null;
        var csrf = request.getParameter("csrf");
        Pending flow;
        synchronized (session) {
            if (!(session.getAttribute(FLOW) instanceof Pending pending) || csrf == null
                    || !csrf.matches("[A-Za-z0-9_-]{43}") || !same(csrf, pending.csrf())) return null;
            session.removeAttribute(FLOW);
            flow = pending;
        }
        if (!clock.instant().isBefore(flow.expires())) return null;
        var trustedSource = Objects.requireNonNull(source.apply(request));
        var attempt = UUID.randomUUID();
        var account = request.getParameter("account");
        var password = request.getParameter("password").toCharArray();
        if (AccessTokens.isUuid(account)) {
            java.util.Optional<PasswordAuthentication.VerifiedLogin> verified;
            try {
                verified = credentials.verify(UUID.fromString(account), trustedSource, password, attempt);
            } finally {
                java.util.Arrays.fill(password, (char) 0);
            }
            if (verified.isPresent()) {
                session.invalidate();
                return new Completed(flow.authorization(),
                        new IdentityHttp.ApprovedLogin(verified.orElseThrow(), clock.instant()));
            }
        } else {
            java.util.Arrays.fill(password, '\0');
        }
        audit.append(attempt, trustedSource, clock.instant());
        session.invalidate();
        return null;
    }

    private static boolean same(String first, String second) {
        return MessageDigest.isEqual(first.getBytes(java.nio.charset.StandardCharsets.US_ASCII),
                second.getBytes(java.nio.charset.StandardCharsets.US_ASCII));
    }
}
