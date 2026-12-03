package com.jarvis.identity.domain;

import static org.junit.jupiter.api.Assertions.*;

import java.lang.reflect.Proxy;
import java.net.ConnectException;
import java.sql.Connection;
import java.sql.SQLException;
import java.sql.Types;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import javax.sql.rowset.RowSetMetaDataImpl;
import javax.sql.rowset.RowSetProvider;

import org.junit.jupiter.api.Test;
import org.springframework.dao.OptimisticLockingFailureException;
import org.springframework.dao.DataAccessResourceFailureException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.ResultSetExtractor;
import org.springframework.jdbc.datasource.SingleConnectionDataSource;
import org.springframework.jdbc.support.JdbcTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

/** Exercises the real JDBC row mapper with synthetic result rows. */
class JdbcIdentityStoreTest {
    private static final UUID ID = UUID.fromString("00000000-0000-4000-8000-000000000001");

    @Test
    void restoresAllAssignedRolesFromJoinedRows() {
        var account = storeWithRows(new String[] {"ACTIVE", "reader"}, new String[] {"ACTIVE", "writer"})
                .find(ID).orElseThrow();
        assertEquals(ID, account.id());
        assertEquals(IdentityAccount.Status.ACTIVE, account.status());
        assertEquals(Set.of("reader", "writer"), account.roleIds());
    }

    @Test
    void mapsMissingAccountsAndRejectsInconsistentRows() {
        assertTrue(storeWithRows().find(ID).isEmpty());
        var pending = storeWithRows(new String[] {"PENDING", null}).find(ID).orElseThrow();
        assertTrue(pending.roleIds().isEmpty());
        assertThrows(IllegalArgumentException.class, () -> storeWithRows(new String[] {"DISABLED", "reader"}).find(ID));
    }

    @Test
    void rejectsAStatusWriteWithNoMatchingPreviousRow() {
        var store = new JdbcIdentityStore(new JdbcTemplate() {
            @Override
            public int update(String sql, Object... args) {
                assertArrayEquals(new Object[] {"ACTIVE", ID, "PENDING"}, args);
                return 0;
            }
        });
        assertThrows(OptimisticLockingFailureException.class,
                () -> store.changeStatus(IdentityAccount.pending(ID), IdentityAccount.Status.ACTIVE));
    }

    @Test
    void springCommitTranslationCanReplaceAnAcknowledgementFailureWithClosedConnectionState() {
        for (boolean disconnected : new boolean[] {true, false}) {
            var events = new ArrayList<String>();
            boolean[] autoCommit = {true};
            boolean[] closed = {false};
            var connection = (Connection) Proxy.newProxyInstance(Connection.class.getClassLoader(),
                    new Class<?>[] {Connection.class}, (proxy, method, arguments) -> {
                        switch (method.getName()) {
                            case "getAutoCommit": return autoCommit[0];
                            case "setAutoCommit":
                                events.add("auto=" + arguments[0]);
                                if (closed[0]) throw new SQLException("closed", "08003");
                                autoCommit[0] = (boolean) arguments[0];
                                return null;
                            case "commit":
                                assertFalse(autoCommit[0]);
                                events.add("commit");
                                closed[0] = disconnected;
                                throw new SQLException("acknowledgement lost", "08007");
                            case "rollback":
                                events.add("rollback");
                                if (closed[0]) throw new SQLException("closed", "08003");
                                return null;
                            case "isClosed": return closed[0];
                            case "close":
                                closed[0] = true;
                                return null;
                            case "toString": return "transaction boundary fixture";
                            default: throw new AssertionError(method.getName());
                        }
                    });
            try (var source = new SingleConnectionDataSource(connection, true)) {
                var template = new TransactionTemplate(new JdbcTransactionManager(source));
                var failure = assertThrows(DataAccessResourceFailureException.class,
                        () -> template.executeWithoutResult(status -> assertFalse(autoCommit[0])));
                assertEquals(disconnected ? "08003" : "08007",
                        assertInstanceOf(SQLException.class, failure.getCause()).getSQLState());
                assertEquals(List.of("auto=false", "commit", "rollback", "auto=true"), events);
            }
        }
    }

    @Test
    void outageClassifierRequiresBothConnectionRefusalAndTheDriverState() {
        IdentityPostgresIT.assertConnectionRefused(new SQLException("fixture", "08001", new ConnectException()));
        assertThrows(AssertionError.class,
                () -> IdentityPostgresIT.assertConnectionRefused(new SQLException("fixture", "28P01")));
        assertThrows(AssertionError.class,
                () -> IdentityPostgresIT.assertConnectionRefused(new SQLException("fixture", "08001")));
        assertThrows(AssertionError.class, () -> IdentityPostgresIT.assertConnectionRefused(
                new SQLException("fixture", "08001", new java.net.SocketTimeoutException())));
    }

    private static JdbcIdentityStore storeWithRows(String[]... values) {
        return new JdbcIdentityStore(new JdbcTemplate() {
            @Override
            public <T> T query(String sql, ResultSetExtractor<T> extractor, Object... args) {
                assertArrayEquals(new Object[] {ID}, args);
                var columns = new RowSetMetaDataImpl();
                try (var rows = RowSetProvider.newFactory().createCachedRowSet()) {
                    columns.setColumnCount(2);
                    columns.setColumnName(1, "account_status");
                    columns.setColumnName(2, "role_code");
                    columns.setColumnType(1, Types.VARCHAR);
                    columns.setColumnType(2, Types.VARCHAR);
                    rows.setMetaData(columns);
                    for (String[] row : values) {
                        rows.moveToInsertRow();
                        rows.updateString(1, row[0]);
                        rows.updateString(2, row[1]);
                        rows.insertRow();
                    }
                    rows.moveToCurrentRow();
                    rows.beforeFirst();
                    return extractor.extractData(rows);
                } catch (SQLException error) {
                    throw new AssertionError(error);
                }
            }
        });
    }
}
