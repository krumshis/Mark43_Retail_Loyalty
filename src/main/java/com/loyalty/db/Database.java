package com.loyalty.db;

import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.SQLException;
import java.sql.Statement;

/**
 * Owns the SQLite connection and schema setup.
 */
public final class Database {

    private Database() {
    }

    public static Connection connect(String dbFilePath) throws SQLException {
        Connection connection = DriverManager.getConnection("jdbc:sqlite:" + dbFilePath);
        // Enforce FK constraints - SQLite disables these by default per-connection.
        try (Statement statement = connection.createStatement()) {
            statement.execute("PRAGMA foreign_keys = ON");
        }
        applySchema(connection);
        return connection;
    }

    private static void applySchema(Connection connection) throws SQLException {
        String schema =
                "CREATE TABLE IF NOT EXISTS customers (" +
                "  id INTEGER PRIMARY KEY AUTOINCREMENT," +
                "  username TEXT NOT NULL UNIQUE," +
                "  full_name TEXT NOT NULL," +
                "  created_at TEXT NOT NULL DEFAULT (strftime('%Y-%m-%dT%H:%M:%fZ','now'))" +
                ");" +

                "CREATE TABLE IF NOT EXISTS rewards (" +
                "  id INTEGER PRIMARY KEY AUTOINCREMENT," +
                "  name TEXT NOT NULL UNIQUE," +
                "  description TEXT," +
                "  cost INTEGER NOT NULL CHECK (cost > 0)" +
                ");" +

                "CREATE TABLE IF NOT EXISTS purchases (" +
                "  id INTEGER PRIMARY KEY AUTOINCREMENT," +
                "  customer_id INTEGER NOT NULL REFERENCES customers(id)," +
                "  amount_cents INTEGER NOT NULL CHECK (amount_cents > 0)," +
                "  created_at TEXT NOT NULL DEFAULT (strftime('%Y-%m-%dT%H:%M:%fZ','now'))" +
                ");" +

                // Single append-only table for both earning and redeeming transactions
                // EARN rows carry their own "points_left" so that one EARN row can be
                // redeemed in multiple REDEEM rows, and the remaining balance can be tracked.
                "CREATE TABLE IF NOT EXISTS transactions (" +
                "  id INTEGER PRIMARY KEY AUTOINCREMENT," +
                "  customer_id INTEGER NOT NULL REFERENCES customers(id)," +
                "  entry_type INTEGER NOT NULL CHECK (entry_type IN (1, 2))," +
                "  create_timestamp TEXT NOT NULL DEFAULT (strftime('%Y-%m-%dT%H:%M:%fZ','now'))," +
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

                // Speeds up the two popular queries: "which points to redeem for X item in catalog"
                // and "what is the customer's balance".
                "CREATE INDEX IF NOT EXISTS idx_transactions_customer_type_expiry " +
                "  ON transactions (customer_id, entry_type, expires_at);";

        try (Statement statement = connection.createStatement()) {
            for (String stmt : schema.split(";")) {
                if (!stmt.isBlank()) {
                    statement.execute(stmt);
                }
            }
        }
    }
}
