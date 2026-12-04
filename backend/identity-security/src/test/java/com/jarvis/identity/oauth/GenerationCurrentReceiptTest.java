package com.jarvis.identity.oauth;

import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.Set;
import java.util.UUID;

import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class GenerationCurrentReceiptTest {
    private final Instant now = Instant.parse("2026-12-04T00:00:00Z");
    private final Clock clock = Clock.fixed(now, ZoneOffset.UTC);
    private final ServiceDelegation.Route route =
            new ServiceDelegation.Route("assistant-conversation", "ai-intelligence", "generation.create");
    private final ServiceDelegation.Grant issued = new ServiceDelegation.Grant(UUID.randomUUID(),
            UUID.randomUUID(), UUID.randomUUID(), UUID.randomUUID(), route, "next-bff", now.plusSeconds(30));
    private final ServiceDelegation.Rule source = new ServiceDelegation.Rule(Set.of("next-bff"), "message.create");
    private final ServiceDelegation.Rule generation = new ServiceDelegation.Rule(Set.of("next-bff"), "generation.create");

    @Test
    void exactReceiptRequiresBothCurrentPermissions() {
        assertTrue(ServiceDelegation.currentGenerationReceipt(issued, issued, source, generation,
                now.plusSeconds(60), clock, (grant, permissions) -> {
                    assertEquals(issued, grant);
                    assertEquals(Set.of("message.create", "generation.create"), permissions);
                    return true;
                }));
        assertFalse(ServiceDelegation.currentGenerationReceipt(issued, issued, source, generation,
                now.plusSeconds(60), clock, (grant, permissions) -> false));
    }

    @Test
    void mismatchedOrUnknownReceiptDeniedBeforeCurrentCheck() {
        var changed = new ServiceDelegation.Grant(issued.id(), issued.subject(), issued.session(),
                UUID.randomUUID(), route, issued.client(), issued.expires());
        assertFalse(ServiceDelegation.currentGenerationReceipt(issued, changed, source, generation,
                now.plusSeconds(60), clock, (grant, permissions) -> fail("Mismatched grant queried")));
        assertFalse(ServiceDelegation.currentGenerationReceipt(null, issued, source, generation,
                now.plusSeconds(60), clock, (grant, permissions) -> fail("Unknown grant queried")));
    }

    @Test
    void expiredTrustGrantOrUnregisteredClientDenied() {
        var expired = new ServiceDelegation.Grant(issued.id(), issued.subject(), issued.session(),
                issued.resource(), route, issued.client(), now);
        var wrongClient = new ServiceDelegation.Rule(Set.of("other-client"), "generation.create");
        assertFalse(ServiceDelegation.currentGenerationReceipt(issued, issued, source, generation,
                now, clock, (grant, permissions) -> fail("Expired trust queried")));
        assertFalse(ServiceDelegation.currentGenerationReceipt(expired, expired, source, generation,
                now.plusSeconds(60), clock, (grant, permissions) -> fail("Expired grant queried")));
        assertFalse(ServiceDelegation.currentGenerationReceipt(issued, issued, source, wrongClient,
                now.plusSeconds(60), clock, (grant, permissions) -> fail("Unregistered client queried")));
    }
}
