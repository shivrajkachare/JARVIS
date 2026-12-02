package com.jarvis.conversation.domain;

import java.io.IOException;
import java.net.ConnectException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.net.http.HttpTimeoutException;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.List;
import java.util.Objects;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionStage;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.Flow;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import javax.net.ssl.SSLContext;
import javax.net.ssl.SSLParameters;
import org.springframework.http.MediaType;
import tools.jackson.core.StreamReadFeature;
import tools.jackson.databind.DeserializationFeature;
import tools.jackson.databind.json.JsonMapper;

import static com.jarvis.conversation.domain.AiGeneration.Error.*;

final class AiHttpClient implements AiGeneration.Client {
    private static final int MAX_BODY = 100_000;
    private static final JsonMapper JSON = JsonMapper.builder()
            .enable(StreamReadFeature.STRICT_DUPLICATE_DETECTION)
            .enable(DeserializationFeature.FAIL_ON_TRAILING_TOKENS).build();

    @FunctionalInterface
    interface Transport {
        CompletableFuture<HttpResponse<byte[]>> send(HttpRequest request, HttpResponse.BodyHandler<byte[]> handler);
    }

    private final Transport transport;
    private final URI endpoint;

    // No default trust or endpoint. Supply an operator-reviewed private CA and Assistant client key
    // in the context, plus a pinned origin whose hostname must match the peer certificate.
    static AiHttpClient mutualTls(URI origin, SSLContext trustAndIdentity, Duration connectTimeout) {
        return new AiHttpClient(directTls(trustAndIdentity, connectTimeout)::sendAsync, origin);
    }

    static HttpClient directTls(SSLContext trustAndIdentity, Duration connectTimeout) {
        if (connectTimeout.isZero() || connectTimeout.isNegative()
                || connectTimeout.compareTo(Duration.ofSeconds(2)) > 0) {
            throw new IllegalArgumentException("Invalid AI connection timeout");
        }
        var parameters = new SSLParameters();
        parameters.setEndpointIdentificationAlgorithm("HTTPS");
        parameters.setProtocols(new String[] {"TLSv1.3", "TLSv1.2"});
        return HttpClient.newBuilder().sslContext(Objects.requireNonNull(trustAndIdentity))
                .sslParameters(parameters).proxy(HttpClient.Builder.NO_PROXY).connectTimeout(connectTimeout)
                .followRedirects(HttpClient.Redirect.NEVER).build();
    }

    // Transport injection for offline testing of the wire contract.
    AiHttpClient(Transport transport, URI origin) {
        this.transport = Objects.requireNonNull(transport);
        if (!"https".equals(origin.getScheme()) || origin.getHost() == null || origin.getRawUserInfo() != null
                || origin.getRawQuery() != null || origin.getRawFragment() != null
                || !List.of("", "/").contains(origin.getRawPath())) {
            throw new IllegalArgumentException("Invalid AI service origin");
        }
        endpoint = origin.resolve(AiGeneration.PATH);
    }

    @Override
    public String generate(AiGeneration.Request request, String delegation, Duration remaining)
            throws AiGeneration.BeforeDelivery {
        var message = request(request, delegation, remaining);
        var pending = transport.send(message, info -> new BoundedBody(info.statusCode() == 200 || info.statusCode() == 409));
        try {
            var response = pending.get(remaining.toNanos(), TimeUnit.NANOSECONDS);
            return decode(request, response.statusCode(), response.headers().allValues("Content-Type"),
                    response.body());
        } catch (InterruptedException failure) {
            pending.cancel(true);
            Thread.currentThread().interrupt();
            throw new AiGeneration.Failure(UPSTREAM_UNAVAILABLE);
        } catch (TimeoutException failure) {
            pending.cancel(true);
            throw new AiGeneration.Failure(UPSTREAM_TIMEOUT);
        } catch (ExecutionException failure) {
            switch (failure.getCause()) {
                case HttpTimeoutException ignored -> throw new AiGeneration.Failure(UPSTREAM_TIMEOUT);
                case ConnectException ignored -> throw new AiGeneration.BeforeDelivery();
                case ResponseTooLarge ignored -> throw new AiGeneration.Failure(INVALID_UPSTREAM_RESPONSE);
                case null, default -> throw new AiGeneration.Failure(UPSTREAM_UNAVAILABLE);
            }
        }
    }

    HttpRequest request(AiGeneration.Request request, String delegation, Duration remaining) {
        return HttpRequest.newBuilder(endpoint).timeout(remaining)
                .header("Content-Type", "application/json")
                .header("Accept", "application/json")
                .header("Authorization", "Bearer " + delegation)
                .header("X-Correlation-Id", request.correlationId().toString())
                .header("Idempotency-Key", request.messageId().toString())
                .POST(HttpRequest.BodyPublishers.ofByteArray(JSON.writeValueAsBytes(request))).build();
    }

    static String decode(AiGeneration.Request request, int status, List<String> contentType, byte[] body) {
        switch (status) {
            case 401, 403 -> throw new AiGeneration.Failure(UPSTREAM_DENIED);
            case 429, 503 -> throw new AiGeneration.Failure(UPSTREAM_UNAVAILABLE);
            case 409 -> throw conflict(contentType, body);
            case 504 -> throw new AiGeneration.Failure(UPSTREAM_TIMEOUT);
            case 200 -> { }
            default -> throw new AiGeneration.Failure(status >= 500 ? UPSTREAM_UNAVAILABLE : INVALID_UPSTREAM_RESPONSE);
        }
        try {
            var media = contentType.size() == 1 ? MediaType.parseMediaType(contentType.getFirst()) : null;
            if (media == null || !MediaType.APPLICATION_JSON.equalsTypeAndSubtype(media)
                    || (media.getCharset() != null && !StandardCharsets.UTF_8.equals(media.getCharset()))
                    || body.length > MAX_BODY) {
                throw new AiGeneration.Failure(INVALID_UPSTREAM_RESPONSE);
            }
            var value = JSON.readTree(StandardCharsets.UTF_8.newDecoder().decode(ByteBuffer.wrap(body)).toString());
            if (value == null || !value.isObject() || !value.path("schemaVersion").isIntegralNumber()
                    || !value.path("schemaVersion").asString().equals("1")
                    || !value.path("conversationId").asString().equals(request.conversationId().toString())
                    || !value.path("messageId").asString().equals(request.messageId().toString())
                    || !value.path("correlationId").asString().equals(request.correlationId().toString())
                    || !value.path("text").isString()) {
                throw new AiGeneration.Failure(INVALID_UPSTREAM_RESPONSE);
            }
            var text = value.path("text").asString();
            Conversations.validateText(text);
            return text;
        } catch (IllegalArgumentException | tools.jackson.core.JacksonException | Conversations.Failure
                 | java.nio.charset.CharacterCodingException failure) {
            throw new AiGeneration.Failure(INVALID_UPSTREAM_RESPONSE);
        }
    }

    private static AiGeneration.Failure conflict(List<String> contentType, byte[] body) {
        if (contentType.size() == 1 && body.length <= MAX_BODY) {
            try {
                if (body.length > 0 && MediaType.APPLICATION_PROBLEM_JSON.equalsTypeAndSubtype(MediaType.parseMediaType(contentType.getFirst()))
                        && "GENERATION_PENDING".equals(JSON.readTree(body).path("code").asString())) {
                    return new AiGeneration.Failure(UPSTREAM_PENDING);
                }
            } catch (IllegalArgumentException | tools.jackson.core.JacksonException ignored) {
                // Ambiguous responses are reconciled under the original execution ID.
            }
        }
        return new AiGeneration.Failure(INVALID_UPSTREAM_RESPONSE);
    }

    static final class ResponseTooLarge extends IOException {}

    static final class BoundedBody implements HttpResponse.BodySubscriber<byte[]> {
        private final HttpResponse.BodySubscriber<byte[]> delegate = HttpResponse.BodySubscribers.ofByteArray();
        private final boolean keepBody;
        private Flow.Subscription subscription;
        private int received;

        BoundedBody(boolean keepBody) { this.keepBody = keepBody; }
        @Override public CompletionStage<byte[]> getBody() { return delegate.getBody(); }

        @Override public void onSubscribe(Flow.Subscription subscription) {
            this.subscription = subscription;
            delegate.onSubscribe(subscription);
        }

        @Override public void onNext(List<ByteBuffer> buffers) {
            for (var bytes : buffers) {
                if (bytes.remaining() > MAX_BODY - received) {
                    subscription.cancel();
                    delegate.onError(new ResponseTooLarge());
                    return;
                }
                received += bytes.remaining();
            }
            delegate.onNext(keepBody ? buffers : List.of());
        }

        @Override public void onError(Throwable error) { delegate.onError(error); }
        @Override public void onComplete() { delegate.onComplete(); }
    }
}
