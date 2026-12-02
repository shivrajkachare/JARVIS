package com.jarvis.conversation.domain;

import java.net.URI;
import java.net.http.HttpRequest;
import java.time.Duration;
import java.util.Objects;
import java.util.concurrent.TimeUnit;
import java.util.function.Predicate;
import javax.net.ssl.SSLContext;
import tools.jackson.databind.json.JsonMapper;

/** Direct mTLS exchange of an audited, verified Assistant source grant for an AI grant. */
final class IdentityGenerationAuthority implements AiGeneration.Authority {
    private final java.net.http.HttpClient client;
    private final URI endpoint;
    private final Predicate<AiGeneration.Scope> disclosure;
    private final JsonMapper json = new JsonMapper();

    IdentityGenerationAuthority(URI origin, SSLContext trustAndIdentity, Predicate<AiGeneration.Scope> disclosure) {
        if (!"https".equals(origin.getScheme()) || origin.getHost() == null || origin.getRawUserInfo() != null
                || origin.getRawQuery() != null || origin.getRawFragment() != null
                || !java.util.List.of("", "/").contains(origin.getRawPath())) {
            throw new IllegalArgumentException("Invalid Identity origin");
        }
        endpoint = origin.resolve("/api/v1/auth/ai-generation");
        client = AiHttpClient.directTls(trustAndIdentity, Duration.ofSeconds(1));
        this.disclosure = Objects.requireNonNull(disclosure);
    }

    @Override
    public String issue(AiGeneration.Scope scope, Duration remaining) {
        if (!permittedSource(scope)) return null;
        var response = call(scope, "issue", remaining);
        if (response.statusCode() == 403) return null;
        if (response.statusCode() != 200) throw unavailable();
        var value = json.readTree(response.body()).path("assertion");
        return value.isString() ? value.asString() : null;
    }

    @Override
    public boolean mayComplete(AiGeneration.Scope scope) {
        return mayComplete(scope, Duration.ofSeconds(1));
    }

    @Override
    public boolean mayComplete(AiGeneration.Scope scope, Duration remaining) {
        if (!permittedSource(scope)) return false;
        return switch (call(scope, "current", remaining).statusCode()) {
            case 204 -> true;
            case 403 -> false;
            default -> throw unavailable();
        };
    }

    private boolean permittedSource(AiGeneration.Scope scope) {
        var proof = scope.user().proof();
        return proof != null && "message.create".equals(proof.operation())
                && proof.subject().equals(scope.user().subject()) && proof.resource().equals(scope.conversationId())
                && disclosure.test(scope);
    }

    private java.net.http.HttpResponse<byte[]> call(AiGeneration.Scope scope, String action, Duration remaining) {
        var budget = remaining.compareTo(Duration.ofSeconds(1)) < 0 ? remaining : Duration.ofSeconds(1);
        var form = "grant=" + scope.user().proof().id() + "&resource=" + scope.conversationId() + "&action=" + action;
        var request = HttpRequest.newBuilder(endpoint).timeout(budget)
                .header("Content-Type", "application/x-www-form-urlencoded")
                .POST(HttpRequest.BodyPublishers.ofString(form)).build();
        var pending = client.sendAsync(request, response -> new AiHttpClient.BoundedBody(response.statusCode() == 200));
        try {
            return pending.get(budget.toNanos(), TimeUnit.NANOSECONDS);
        } catch (InterruptedException failure) {
            pending.cancel(true);
            Thread.currentThread().interrupt();
            throw unavailable();
        } catch (java.util.concurrent.ExecutionException | java.util.concurrent.TimeoutException failure) {
            pending.cancel(true);
            throw unavailable();
        }
    }

    private static IllegalStateException unavailable() {
        return new IllegalStateException("Identity generation authority unavailable");
    }
}
