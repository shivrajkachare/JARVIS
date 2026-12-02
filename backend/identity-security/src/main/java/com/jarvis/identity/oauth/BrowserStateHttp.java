package com.jarvis.identity.oauth;

import java.time.Instant;
import java.util.Map;
import java.util.UUID;
import jakarta.servlet.http.HttpServletRequest;
import org.springframework.boot.autoconfigure.condition.ConditionalOnBean;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RestController;

/** Internal storage contract for the single accepted BFF workload. */
@RestController
@ConditionalOnBean(BrowserStateHttp.Bindings.class)
final class BrowserStateHttp {
    record Bindings(VerifiedPeers peers, JdbcBrowserSecurity store) {}
    record Command(String action, String id, String state, String payload, Long expires, UUID owner) {}

    private final Bindings binding;

    BrowserStateHttp(Bindings binding) {
        this.binding = binding;
    }

    @PostMapping(path = "/api/v1/auth/browser-state", consumes = "application/json")
    ResponseEntity<?> access(HttpServletRequest request, @RequestBody Command command) {
        try {
            if (!"nextjs-bff".equals(binding.peers().client(request).service())) return result(403, null);
            if (command.id() == null || !command.id().matches("[a-f0-9]{64}") || command.action() == null) {
                return result(400, null);
            }
            var store = binding.store();
            return switch (command.action()) {
                case "save-flow" -> {
                    if (command.state() == null || !command.state().matches("[a-f0-9]{64}")) yield result(400, null);
                    store.saveFlow(command.id(), command.state(), payload(command), expiry(command, 300));
                    yield result(204, null);
                }
                case "consume-flow" -> {
                    if (command.state() == null || !command.state().matches("[a-f0-9]{64}")) yield result(400, null);
                    var payload = store.consumeFlow(command.id(), command.state());
                    yield payload == null ? result(404, null) : result(200, Map.of("payload", payload));
                }
                case "save-session" -> {
                    store.saveSession(command.id(), payload(command), expiry(command, 900));
                    yield result(204, null);
                }
                case "claim" -> {
                    var claim = store.claim(command.id(), owner(command));
                    yield result(200, claim.payload() == null ? Map.of("status", claim.status())
                            : Map.of("status", claim.status(), "payload", claim.payload()));
                }
                case "finish" -> result(store.finish(command.id(), owner(command),
                        command.payload() == null ? null : payload(command)) ? 204 : 409, null);
                default -> result(400, null);
            };
        } catch (SecurityException denied) {
            return result(403, null);
        } catch (IllegalArgumentException malformed) {
            return result(400, null);
        } catch (RuntimeException unavailable) {
            return result(503, null);
        }
    }

    private static String payload(Command command) {
        var payload = command.payload();
        if (payload == null || payload.length() > 65536 || !payload.matches("[A-Za-z0-9_-]+")) {
            throw new IllegalArgumentException();
        }
        return payload;
    }

    private static UUID owner(Command command) {
        var owner = command.owner();
        if (owner == null || owner.version() != 4 || owner.variant() != 2) throw new IllegalArgumentException();
        return owner;
    }

    private Instant expiry(Command command, long seconds) {
        if (command.expires() == null) throw new IllegalArgumentException();
        return binding.store().validExpiry(command.expires(), seconds);
    }

    private static ResponseEntity<?> result(int status, Object body) {
        return ResponseEntity.status(status).header("Cache-Control", "no-store").body(body);
    }
}
