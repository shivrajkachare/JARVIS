package com.jarvis.conversation.domain;

import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.List;
import java.util.Objects;
import javax.net.ssl.SSLContext;

/** Queries Identity as the directly authenticated Assistant workload. */
final class IdentityGrantClient implements CallerAssertionVerifier.CurrentAuthorization {
    private static final String PATH = "/api/v1/auth/assistant-assertions/current";
    private final HttpClient client;
    private final URI endpoint;

    IdentityGrantClient(URI origin, SSLContext trustAndIdentity) {
        if (!"https".equals(origin.getScheme()) || origin.getHost() == null || origin.getRawUserInfo() != null
                || origin.getRawQuery() != null || origin.getRawFragment() != null
                || !List.of("", "/").contains(origin.getRawPath())) {
            throw new IllegalArgumentException("Invalid Identity origin");
        }
        endpoint = origin.resolve(PATH);
        client = AiHttpClient.directTls(Objects.requireNonNull(trustAndIdentity), Duration.ofSeconds(1));
    }

    HttpRequest request(CallerAssertionVerifier.Assertion assertion) {
        // All text values have already passed the assertion verifier's identifier allowlists.
        String form = "operation=" + assertion.operation() + "&client=" + assertion.client()
                + "&subject=" + assertion.subject() + "&session=" + assertion.session()
                + "&expires=" + assertion.expires().getEpochSecond();
        return HttpRequest.newBuilder(endpoint).timeout(Duration.ofSeconds(2))
                .header("Content-Type", "application/x-www-form-urlencoded")
                .POST(HttpRequest.BodyPublishers.ofString(form)).build();
    }

    @Override
    public boolean permits(CallerAssertionVerifier.Assertion assertion) {
        try {
            var response = client.send(request(assertion), HttpResponse.BodyHandlers.ofInputStream());
            response.body().close();
            return response.statusCode() == 204;
        } catch (InterruptedException unavailable) {
            Thread.currentThread().interrupt();
        } catch (IOException unavailable) {
            return false;
        }
        return false;
    }
}
