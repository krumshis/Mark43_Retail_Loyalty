package com.loyalty;

import com.loyalty.cli.Cli;
import com.loyalty.db.Database;
import com.loyalty.service.LoyaltyService;

import java.sql.Connection;
import java.sql.SQLException;

public final class Main {

    private static final String DEFAULT_DB_FILE = "loyalty.db";

    public static void main(String[] args) {
        String dbFile = System.getenv().getOrDefault("LOYALTY_DB_FILE", DEFAULT_DB_FILE);

        try (Connection connection = Database.connect(dbFile)) {
            LoyaltyService service = new LoyaltyService(connection);
            int exitCode = new Cli(service).run(args);
            System.exit(exitCode);
        } catch (SQLException e) {
            System.err.println("Database error: " + e.getMessage());
            System.exit(1);
        }
    }
}
