package com.loyalty.db;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Path;
import java.sql.Connection;
import java.sql.DatabaseMetaData;
import java.sql.ResultSet;
import java.util.HashSet;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Verifies that {@link Database#connect(String)} succeeds and lays down all four
 * tables the rest of the application depends on. This is the entry point every
 * other component (LoyaltyService, Cli, Main) relies on, so if schema setup is
 * broken, nothing else in the app can work.
 */
class DatabaseTest {

    @TempDir
    Path tempDir;

    @Test
    @DisplayName("connect() succeeds and does not throw")
    void connect_succeeds() {
        String dbFile = tempDir.resolve("loyalty-test.db").toString();
        assertDoesNotThrow(() -> {
            try (Connection connection = Database.connect(dbFile)) {
                assertFalse(connection.isClosed());
            }
        });
    }

    @Test
    @DisplayName("connect() creates the customers, rewards, purchases, and transactions tables")
    void connect_createsAllExpectedTables() throws Exception {
        String dbFile = tempDir.resolve("loyalty-test.db").toString();
        try (Connection connection = Database.connect(dbFile)) {
            Set<String> tableNames = new HashSet<>();
            DatabaseMetaData meta = connection.getMetaData();
            try (ResultSet rs = meta.getTables(null, null, "%", new String[]{"TABLE"})) {
                while (rs.next()) {
                    tableNames.add(rs.getString("TABLE_NAME").toLowerCase());
                }
            }
            assertTrue(tableNames.contains("customers"), "expected a 'customers' table, found: " + tableNames);
            assertTrue(tableNames.contains("rewards"), "expected a 'rewards' table, found: " + tableNames);
            assertTrue(tableNames.contains("purchases"), "expected a 'purchases' table, found: " + tableNames);
            assertTrue(tableNames.contains("transactions"), "expected a 'transactions' table, found: " + tableNames);
        }
    }

    @Test
    @DisplayName("connect() is idempotent: calling it twice against the same file does not fail")
    void connect_isIdempotent() {
        String dbFile = tempDir.resolve("loyalty-test.db").toString();
        assertDoesNotThrow(() -> {
            try (Connection c1 = Database.connect(dbFile)) {
                // no-op, just establishing the schema once
            }
            try (Connection c2 = Database.connect(dbFile)) {
                // second call should find the tables already present (CREATE TABLE IF NOT EXISTS)
            }
        });
    }

    @Test
    @DisplayName("connect() enables foreign key enforcement for the connection")
    void connect_enablesForeignKeys() throws Exception {
        String dbFile = tempDir.resolve("loyalty-test.db").toString();
        try (Connection connection = Database.connect(dbFile);
             var statement = connection.createStatement();
             ResultSet rs = statement.executeQuery("PRAGMA foreign_keys")) {
            rs.next();
            assertTrue(rs.getInt(1) == 1, "expected PRAGMA foreign_keys to report ON (1)");
        }
    }
}
