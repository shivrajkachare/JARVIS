package com.jarvis.identity.credential;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.HashMap;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;

/** Bounded single-process admission limiter. Charges attempts before credential lookup. */
final class AttemptThrottle {
    private record Window(Instant expires, int used) {}

    private final Map<UUID, Window> accounts = new HashMap<>();
    private final Map<UUID, Window> sources = new HashMap<>();
    private final Clock clock;
    private final Duration duration;
    private final int accountLimit;
    private final int sourceLimit;
    private final int capacity;

    AttemptThrottle(Clock clock, Duration duration, int accountLimit, int sourceLimit, int capacity) {
        if (duration.isNegative() || duration.isZero() || duration.compareTo(Duration.ofMinutes(10)) > 0
                || accountLimit < 1 || sourceLimit < 1 || capacity < 1 || capacity > 16_384) {
            throw new IllegalArgumentException("Invalid authentication throttle bounds");
        }
        this.clock = Objects.requireNonNull(clock);
        this.duration = duration;
        this.accountLimit = accountLimit;
        this.sourceLimit = sourceLimit;
        this.capacity = capacity;
    }

    synchronized boolean admit(UUID account, UUID source) {
        if (account == null || source == null) {
            return false;
        }
        Instant now = clock.instant();
        // Charge a source even when its account is throttled. Otherwise a single source can probe blocked keys freely.
        return charge(sources, source, sourceLimit, now) && charge(accounts, account, accountLimit, now);
    }

    private boolean charge(Map<UUID, Window> windows, UUID id, int limit, Instant now) {
        Window window = windows.get(id);
        if (window != null && now.isBefore(window.expires())) {
            if (window.used() >= limit) {
                return false;
            }
            windows.put(id, new Window(window.expires(), window.used() + 1));
            return true;
        }
        if (window == null && windows.size() >= capacity) {
            windows.values().removeIf(entry -> !now.isBefore(entry.expires()));
            if (windows.size() >= capacity) {
                return false;
            }
        }
        windows.put(id, new Window(now.plus(duration), 1));
        return true;
    }
}
