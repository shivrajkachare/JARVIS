package com.jarvis.identity.domain;

import java.time.ZoneOffset;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;

import org.springframework.dao.OptimisticLockingFailureException;
import org.springframework.jdbc.core.JdbcOperations;

final class JdbcIdentityStore implements IdentityStore {
    private final JdbcOperations jdbc;

    JdbcIdentityStore(JdbcOperations jdbc) {
        this.jdbc = jdbc;
    }

    @Override
    public Optional<IdentityAccount> find(UUID id) {
        return jdbc.query("""
                SELECT a.account_status, r.role_code
                FROM identity.account a LEFT JOIN identity.account_role r USING (account_id)
                WHERE a.account_id = ?
                """, rows -> {
            if (!rows.next()) {
                return Optional.empty();
            }
            var status = IdentityAccount.Status.valueOf(rows.getString("account_status"));
            Set<String> roles = new HashSet<>();
            do {
                String code = rows.getString("role_code");
                if (code != null) {
                    roles.add(code);
                }
            } while (rows.next());
            return Optional.of(IdentityAccount.restore(id, status, roles));
        }, id);
    }

    @Override
    public void lockAccounts(UUID actor, UUID target) {
        var locked = jdbc.query("""
                SELECT account_id FROM identity.account
                WHERE account_id IN (?, ?) ORDER BY account_id FOR UPDATE
                """, (row, index) -> row.getObject("account_id", UUID.class), actor, target);
        if (locked.size() != (actor.equals(target) ? 1 : 2)) {
            throw new IllegalStateException("Identity operation is not permitted");
        }
    }

    @Override
    public AccessPolicy loadPolicy(String assignmentPermission) {
        var permissions = Set.copyOf(jdbc.queryForList(
                "SELECT permission_code FROM identity.permission_definition", String.class));
        var roles = new HashMap<String, Set<String>>();
        jdbc.query("""
                SELECT r.role_code, p.permission_code
                FROM identity.role_definition r LEFT JOIN identity.role_permission p USING (role_code)
                """, row -> {
            var grants = roles.computeIfAbsent(row.getString("role_code"), ignored -> new HashSet<>());
            String permission = row.getString("permission_code");
            if (permission != null) {
                grants.add(permission);
            }
        });
        return new AccessPolicy(permissions, roles, assignmentPermission);
    }

    @Override
    public void insertPending(UUID id) {
        requireOne(jdbc.update("INSERT INTO identity.account (account_id, account_status) VALUES (?, 'PENDING')", id));
    }

    @Override
    public void changeStatus(IdentityAccount previous, IdentityAccount.Status next) {
        if (next == IdentityAccount.Status.DISABLED) {
            jdbc.update("DELETE FROM identity.account_role WHERE account_id = ?", previous.id());
        }
        requireOne(jdbc.update("""
                UPDATE identity.account SET account_status = ?
                WHERE account_id = ? AND account_status = ?
                """, next.name(), previous.id(), previous.status().name()));
    }

    @Override
    public void insertRole(UUID accountId, String roleCode) {
        requireOne(jdbc.update("INSERT INTO identity.account_role (account_id, role_code) VALUES (?, ?)",
                accountId, roleCode));
    }

    @Override
    public void appendSuccess(Audit audit) {
        requireOne(jdbc.update("""
                INSERT INTO identity.security_audit
                    (event_id, actor_kind, actor_id, subject_id, action, outcome, occurred_at, request_id, role_code)
                VALUES (?, ?, ?, ?, ?, 'SUCCESS', ?, ?, ?)
                """, audit.eventId(), audit.actorKind().name(), audit.actorId(), audit.subjectId(),
                audit.action().name(), audit.occurredAt().atOffset(ZoneOffset.UTC), audit.requestId(), audit.roleCode()));
    }

    private static void requireOne(int count) {
        if (count != 1) {
            throw new OptimisticLockingFailureException("Identity write did not affect exactly one row");
        }
    }
}
