package com.loyalty.service;

import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.SQLException;
import java.sql.Statement;
import java.sql.Types;

/**
 * Applies a schema equivalent to the one {@code com.loyalty.db.Database} is clearly
 * intended to create, without going through {@code Database.connect(...)} itself.
 *
 * This exists so that {@link LoyaltyServiceTest} can test the service layer's own
 * logic (points math, expiry, tier lookup, redemption) in isolation. Going through
 * the real {@code Database.connect(...)} is covered separately and specifically by
 * {@code com.loyalty.db.DatabaseTest} -- as of this writing that entry point fails
 * before it ever creates a connection usable by the service layer (see the
 * "rewards" table definition in Database.java), which would otherwise cause every
 * single test in this file to fail for the same one reason instead of surfacing
 * each piece of service-layer behavior independently.
 */
public final class TestSchema {

    private TestSchema() {
    }

    public static Connection connect(String dbFilePath) throws SQLException {
        Connection connection = DriverManager.getConnection("jdbc:sqlite:" + dbFilePath);
        try (Statement statement = connection.createStatement()) {
            statement.execute("PRAGMA foreign_keys = ON");
        }
        String schema =
                "CREATE TABLE customers (" +
                "  id INTEGER PRIMARY KEY AUTOINCREMENT," +
                "  username TEXT NOT NULL UNIQUE," +
                "  full_name TEXT NOT NULL," +
                "  created_at TEXT NOT NULL DEFAULT (strftime('%Y-%m-%dT%H:%M:%fZ','now'))" +
                ");" +

                "CREATE TABLE rewards (" +
                "  id INTEGER PRIMARY KEY AUTOINCREMENT," +
                "  name TEXT NOT NULL UNIQUE," +
                "  description TEXT," +
                "  cost INTEGER NOT NULL CHECK (cost > 0)" +
                ");" +

                "CREATE TABLE purchases (" +
                "  id INTEGER PRIMARY KEY AUTOINCREMENT," +
                "  customer_id INTEGER NOT NULL REFERENCES customers(id)," +
                "  amount_cents INTEGER NOT NULL CHECK (amount_cents > 0)," +
                "  created_at TEXT NOT NULL DEFAULT (strftime('%Y-%m-%dT%H:%M:%fZ','now'))" +
                ");" +

                "CREATE TABLE transactions (" +
                "  id INTEGER PRIMARY KEY AUTOINCREMENT," +
                "  customer_id INTEGER NOT NULL REFERENCES customers(id)," +
                "  entry_type INTEGER NOT NULL CHECK (entry_type IN (1, 2))," +
                "  created_at TEXT NOT NULL DEFAULT (strftime('%Y-%m-%dT%H:%M:%fZ','now'))," +
                "  points_earned INTEGER," +
                "  purchase_id INTEGER," +
                "  earned_at TEXT," +
                "  points_used INTEGER," +
                "  reward_id INTEGER," +
                "  used_at TEXT," +
                "  points_left INTEGER," +
                "  expires_at TEXT," +
                "  FOREIGN KEY (purchase_id) REFERENCES purchases(id)," +
                "  FOREIGN KEY (reward_id) REFERENCES rewards(id)" +
                ");" +

                "CREATE INDEX idx_transactions_customer_type_expiry " +
                "  ON transactions (customer_id, entry_type, expires_at);";

        try (Statement statement = connection.createStatement()) {
            for (String stmt : schema.split(";")) {
                if (!stmt.isBlank()) {
                    statement.execute(stmt);
                }
            }
        }
        return connection;
    }
}
