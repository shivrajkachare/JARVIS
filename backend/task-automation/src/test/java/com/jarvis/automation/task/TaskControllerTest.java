package com.jarvis.automation.task;

import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;
import static org.junit.jupiter.api.Assertions.*;

class TaskControllerTest {
    private static final String BASE = TaskController.BASE;
    private static final Instant NOW = Instant.parse("2026-12-02T10:00:00Z");
    private final UUID owner = UUID.randomUUID();
    private final UUID resource = UUID.randomUUID();
    private final Clock clock = Clock.fixed(NOW, ZoneOffset.UTC);
    private final Tasks tasks = new Tasks(new TasksTest.Fixture(), (subject, op, id, revision) -> true, clock);
    private final org.springframework.test.web.servlet.MockMvc mvc = MockMvcBuilders.standaloneSetup(
            new TaskController(tasks, TaskController.verifiedPrincipal(clock))).build();

    @Test
    void ownerScopedRoutesAndIdempotency() throws Exception {
        String path = create();
        assertEquals(path, create());
        UUID task = UUID.fromString(path.substring(BASE.length() + 1));
        mvc.perform(get(path).secure(true).principal(principal(owner, "task.read", task)))
                .andExpect(status().isOk()).andExpect(result -> assertEquals("\"1\"", result.getResponse().getHeader("ETag")));
        var outsider = UUID.randomUUID();
        mvc.perform(get(path).secure(true).principal(principal(outsider, "task.read", task)))
                .andExpect(status().isNotFound());
        var list = mvc.perform(get(BASE).secure(true).header("X-Delegation-Resource", resource)
                .principal(principal(outsider, "task.list", resource))).andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString();
        assertEquals("[]", list);
    }

    @Test
    void checksPrincipalScopeResourceTransportAndExpiry() throws Exception {
        String path = create();
        UUID task = UUID.fromString(path.substring(BASE.length() + 1));
        mvc.perform(get(path).secure(true).header("X-User-Id", owner)).andExpect(status().isUnauthorized());
        mvc.perform(get(path).secure(true).principal(principal(owner, "task.list", task))).andExpect(status().isUnauthorized());
        mvc.perform(get(path).secure(true).principal(principal(owner, "task.read", resource))).andExpect(status().isUnauthorized());
        mvc.perform(get(path).principal(principal(owner, "task.read", task))).andExpect(status().isUnauthorized());
        mvc.perform(get(path).secure(true).principal(new TaskController.Verified(owner, "task.read", task, NOW)))
                .andExpect(status().isUnauthorized()).andExpect(result -> assertNotNull(result.getResponse().getHeader("X-Request-Id")));
    }

    @Test
    void requiresRevisionAndPreservesApprovalLifecycle() throws Exception {
        String path = create();
        UUID task = UUID.fromString(path.substring(BASE.length() + 1));
        var decision = post(path + "/decision").secure(true).principal(principal(owner, "task.decide", task))
                .header("Idempotency-Key", "task-approve-request").contentType(MediaType.APPLICATION_JSON)
                .content("{\"decision\":\"APPROVE\",\"approvalExpiresAt\":\"2026-12-02T10:00:10Z\"}");
        mvc.perform(decision).andExpect(status().isPreconditionRequired());
        mvc.perform(decision.header("If-Match", "\"1\"")).andExpect(status().isOk());
        mvc.perform(post(path + "/revocation").secure(true).principal(principal(owner, "task.revoke", task))
                .header("Idempotency-Key", "task-revoke-request").header("If-Match", "\"1\""))
                .andExpect(status().isOk());
        assertEquals(Tasks.State.REVOKED, tasks.read(owner, task).state());
    }

    private String create() throws Exception {
        return mvc.perform(post(BASE).secure(true).header("X-Delegation-Resource", resource)
                .principal(principal(owner, "task.create", resource)).header("Idempotency-Key", "task-create-request")
                .contentType(MediaType.APPLICATION_JSON).content("""
                        {"operation":"test.proposal","target":"00000000-0000-4000-8000-000000000001",
                         "parametersDigest":"aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa",
                         "expiresAt":"2026-12-02T10:01:00Z"}
                        """)).andExpect(status().isCreated()).andReturn().getResponse().getHeader("Location");
    }

    private static TaskController.Verified principal(UUID owner, String scope, UUID resource) {
        return new TaskController.Verified(owner, scope, resource, NOW.plusSeconds(30));
    }
}
