package com.jarvis.conversation.domain;

import java.security.Principal;
import java.time.Clock;
import java.util.UUID;
import javax.crypto.KeyGenerator;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import tools.jackson.databind.json.JsonMapper;

import static org.junit.jupiter.api.Assertions.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

class ConversationControllerTest {
    private static final String BASE = ConversationController.BASE;
    private static final String KEY = "example-request-key";
    private static final JsonMapper JSON = new JsonMapper();
    private final Fixture owner = new Fixture(UUID.randomUUID());
    private final Fixture outsider = new Fixture(UUID.randomUUID());
    private MockMvc mvc;
    private boolean available = true;
    private boolean allowed = true;

    private record Fixture(UUID subject) implements Principal {
        @Override public String getName() { return subject.toString(); }
    }

    @BeforeEach
    void setup() throws Exception {
        var service = new Conversations(new ConversationTest.Store(), (actor, action, id) -> {
            if (!available) {
                throw new IllegalStateException("private diagnostic");
            }
            return allowed && action != Conversations.Action.APPEND_ASSISTANT;
        }, Clock.systemUTC());
        mvc = MockMvcBuilders.standaloneSetup(new ConversationController(service, (request, operation, resource) ->
                request.getUserPrincipal() instanceof Fixture fixture
                        ? new Conversations.Actor(fixture.subject(), "nextjs-bff") : null,
                new PageTokens(KeyGenerator.getInstance("AES").generateKey()))).build();
    }

    @Test
    void authenticatesFromFixtureAndConcealsForeignAndDeletedResources() throws Exception {
        mvc.perform(post(BASE).header("X-User-Id", owner.getName()).header("X-Delegation-Resource", UUID.randomUUID())
                        .header("Idempotency-Key", KEY))
                .andExpect(status().isUnauthorized()).andExpect(result -> assertEquals("Bearer", result.getResponse().getHeader("WWW-Authenticate")));
        String location = create(KEY);
        assertEquals(location, create(KEY));
        mvc.perform(get(location).principal(outsider).header("X-User-Id", owner.getName()))
                .andExpect(status().isNotFound());
        var found = mvc.perform(get(location).principal(owner)).andExpect(status().isOk()).andReturn().getResponse();
        var conversation = JSON.readTree(found.getContentAsString());
        assertTrue(conversation.path("createdAt").asString().endsWith("Z"));
        assertFalse(conversation.has("owner"));
        assertFalse(conversation.has("sourceScope"));
        mvc.perform(delete(location).principal(owner).header("Idempotency-Key", KEY))
                .andExpect(status().isPreconditionRequired());
        mvc.perform(delete(location).principal(owner).header("Idempotency-Key", KEY).header("If-Match", "\"2\""))
                .andExpect(status().isPreconditionFailed());
        for (int i = 0; i < 2; i++) {
            mvc.perform(delete(location).principal(owner).header("Idempotency-Key", KEY).header("If-Match", "\"1\""))
                    .andExpect(status().isNoContent());
        }
        mvc.perform(get(location).principal(owner)).andExpect(status().isNotFound());
    }

    @Test
    void boundsAndScopesPaginationAndKeepsMessageSnapshot() throws Exception {
        String first = create(KEY);
        create(KEY + "2");
        var listing = mvc.perform(get(BASE).principal(owner).header("X-Delegation-Resource", UUID.randomUUID())
                        .param("limit", "1")).andExpect(status().isOk())
                .andReturn().getResponse();
        var cursor = JSON.readTree(listing.getContentAsString()).path("nextCursor").asString();
        mvc.perform(get(BASE).principal(outsider).header("X-Delegation-Resource", UUID.randomUUID())
                .param("cursor", cursor)).andExpect(result -> assertEquals(422, result.getResponse().getStatus()));
        var next = mvc.perform(get(BASE).principal(owner).header("X-Delegation-Resource", UUID.randomUUID())
                        .param("cursor", cursor)).andExpect(status().isOk())
                .andReturn().getResponse();
        assertEquals(1, JSON.readTree(next.getContentAsString()).path("items").size());
        var message = submit(first, KEY, "{\"text\":\"first\"}").andExpect(status().isCreated()).andReturn().getResponse();
        assertEquals(message.getHeader("Location"), submit(first, KEY, "{\"text\":\"first\"}")
                .andExpect(status().isCreated()).andReturn().getResponse().getHeader("Location"));
        mvc.perform(get(message.getHeader("Location")).principal(owner)).andExpect(status().isOk());
        submit(first, KEY, "{\"text\":\"different\"}").andExpect(status().isConflict());
        submit(first, KEY + "2", "{\"text\":\"second\"}").andExpect(status().isCreated());
        var history = first + "/messages";
        var page = mvc.perform(get(history).principal(owner).param("limit", "1")).andExpect(status().isOk())
                .andReturn().getResponse();
        cursor = JSON.readTree(page.getContentAsString()).path("nextCursor").asString();
        submit(first, KEY + "3", "{\"text\":\"third\"}").andExpect(status().isCreated());
        var end = mvc.perform(get(history).principal(owner).param("cursor", cursor)).andExpect(status().isOk())
                .andReturn().getResponse();
        assertEquals(1, JSON.readTree(end.getContentAsString()).path("items").size());
        mvc.perform(get(history).principal(owner).param("limit", "101")).andExpect(result -> assertEquals(422, result.getResponse().getStatus()));
    }

    @Test
    void rejectsUnsafeInputsAndReturnsRedactedCorrelatedProblems() throws Exception {
        String location = create(KEY);
        submit(location, KEY, "{\"text\":\"one\",\"text\":\"two\"}").andExpect(status().isBadRequest());
        submit(location, KEY, "{\"text\":\"one\"} {}").andExpect(status().isBadRequest());
        submit(location, KEY, "{\"text\":\"one\",\"role\":\"ASSISTANT\"}").andExpect(result -> assertEquals(422, result.getResponse().getStatus()));
        submit(location, KEY, "{\"text\":42}").andExpect(result -> assertEquals(422, result.getResponse().getStatus()));
        submit(location, KEY, "x".repeat(100_001)).andExpect(result -> assertEquals(413, result.getResponse().getStatus()));
        mvc.perform(post(location + "/messages").principal(owner).header("Idempotency-Key", KEY).content("text"))
                .andExpect(status().isUnsupportedMediaType());
        allowed = false;
        mvc.perform(get(location).principal(owner)).andExpect(status().isForbidden());
        available = false;
        var correlation = UUID.randomUUID().toString();
        var response = mvc.perform(get(location).principal(owner).header("X-Request-Id", "forged")
                        .header("X-Correlation-Id", correlation))
                .andExpect(status().isServiceUnavailable()).andExpect(result -> assertEquals("application/problem+json", result.getResponse().getContentType()))
                .andExpect(result -> assertEquals(correlation, result.getResponse().getHeader("X-Correlation-Id"))).andReturn().getResponse();
        var problem = JSON.readTree(response.getContentAsString());
        assertEquals(response.getHeader("X-Request-Id"), problem.path("requestId").asString());
        assertEquals("SERVICE_UNAVAILABLE", problem.path("code").asString());
        assertFalse(response.getContentAsString().contains("private diagnostic"));
        available = true;
        allowed = true;
        var invalid = mvc.perform(get(BASE + "/private-input").principal(owner)).andExpect(status().isBadRequest())
                .andReturn().getResponse();
        assertFalse(invalid.getContentAsString().contains("private-input"));
    }

    private String create(String key) throws Exception {
        return mvc.perform(post(BASE).principal(owner).header("X-Delegation-Resource", UUID.randomUUID())
                        .header("Idempotency-Key", key))
                .andExpect(status().isCreated()).andReturn().getResponse().getHeader("Location");
    }

    private org.springframework.test.web.servlet.ResultActions submit(String location, String key, String body)
            throws Exception {
        return mvc.perform(post(location + "/messages").principal(owner).header("Idempotency-Key", key)
                .contentType("application/json").content(body));
    }
}
