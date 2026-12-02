package com.jarvis.identity.oauth;

import java.net.URI;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.regex.Pattern;
import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpSession;
import com.jarvis.identity.credential.PasswordAuthentication;
import static org.junit.jupiter.api.Assertions.*;

class BrowserLoginTest {
    private static final String ORIGIN = "https://identity.example.test";
    private final UUID source = UUID.randomUUID();
    private final UUID account = UUID.randomUUID();
    private final List<UUID> failures = new ArrayList<>();
    private final Clock clock = Clock.fixed(Instant.parse("2026-12-02T10:00:00Z"), ZoneOffset.UTC);
    private final IdentityHttp.Authorization authorization = new IdentityHttp.Authorization("next-bff",
            "https://web.example.test/api/auth/callback", "s".repeat(43), Set.of("conversation.read"),
            "c".repeat(42) + "A", "S256", "assistant");

    @Test
    void credentialsAreBoundToOneUseCsrfAndOriginalAuthorization() {
        var browser = browser();
        var start = new MockHttpServletRequest();
        var session = (MockHttpSession) start.getSession();
        var original = session.getId();
        var csrf = challenge(browser, start);
        assertNotEquals(original, session.getId());
        assertNull(browser.complete(approval(session, csrf, "https://other.example.test", "synthetic-correct")));
        assertNull(browser.complete(approval(session, "a".repeat(43), ORIGIN, "synthetic-correct")));
        var accepted = browser.complete(approval(session, csrf, ORIGIN, "synthetic-correct"));
        assertEquals(authorization, accepted.authorization());
        assertEquals(account, accepted.login().proof().account());
        assertEquals(3, accepted.login().proof().revision());
        assertTrue(session.isInvalid());
        assertTrue(failures.isEmpty());
    }

    @Test
    void wrongCredentialsAreAuditedAndCannotReuseApproval() {
        var browser = browser();
        var start = new MockHttpServletRequest();
        var csrf = challenge(browser, start);
        var session = (MockHttpSession) start.getSession();
        assertNull(browser.complete(approval(session, csrf, ORIGIN, "synthetic-wrong")));
        assertEquals(1, failures.size());
        assertTrue(session.isInvalid());
        assertTrue(failures.getFirst().version() == 4);
    }

    private BrowserLogin browser() {
        return new BrowserLogin(URI.create(ORIGIN), (id, peer, password, attempt) -> {
            assertEquals(source, peer);
            assertEquals(4, attempt.version());
            return id.equals(account) && Arrays.equals(password, "synthetic-correct".toCharArray())
                    ? Optional.of(new PasswordAuthentication.VerifiedLogin(id, 3)) : Optional.empty();
        }, request -> source, (attempt, peer, at) -> {
            assertEquals(source, peer);
            assertEquals(clock.instant(), at);
            failures.add(attempt);
        }, clock);
    }

    private String challenge(BrowserLogin browser, MockHttpServletRequest start) {
        var response = browser.challenge(start, authorization, "/oauth2/authorize");
        assertEquals("no-store", response.getHeaders().getCacheControl());
        var markup = (String) response.getBody();
        assertTrue(markup.contains("label for=\"password\""));
        var token = Pattern.compile("name=\"csrf\" value=\"([A-Za-z0-9_-]{43})\"").matcher(markup);
        assertTrue(token.find());
        return token.group(1);
    }

    private MockHttpServletRequest approval(MockHttpSession session, String csrf, String origin, String password) {
        var request = new MockHttpServletRequest("POST", "/oauth2/authorize");
        request.setSecure(true);
        request.setSession(session);
        request.addHeader("Origin", origin);
        request.setParameter("csrf", csrf);
        request.setParameter("account", account.toString());
        request.setParameter("password", password);
        return request;
    }
}
