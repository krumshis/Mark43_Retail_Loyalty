package com.loyalty.cli;

import com.loyalty.service.LoyaltyService;
import com.loyalty.service.TestSchema;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Path;
import java.sql.Connection;

import static org.junit.jupiter.api.Assertions.assertEquals;

/**
 * Tests for {@link Cli}'s argument parsing and exit-code contract
 * (0 success, 1 known/expected failure, 2 usage error), using a real
 * {@link LoyaltyService} backed by a test schema rather than a mock,
 * since the service has no interface to mock against.
 */
class CliTest {

    @TempDir
    Path tempDir;

    private Connection connection;
    private Cli cli;

    @BeforeEach
    void setUp() throws Exception {
        String dbFile = tempDir.resolve("cli-test.db").toString();
        connection = TestSchema.connect(dbFile);
        cli = new Cli(new LoyaltyService(connection));
    }

    @AfterEach
    void tearDown() throws Exception {
        connection.close();
    }

    @Test
    @DisplayName("no arguments prints usage and returns exit code 2")
    void noArgs_returnsUsageErrorCode() {
        assertEquals(2, cli.run(new String[0]));
    }

    @Test
    @DisplayName("an unknown command returns exit code 2")
    void unknownCommand_returnsUsageErrorCode() {
        assertEquals(2, cli.run(new String[]{"not-a-real-command"}));
    }

    @Test
    @DisplayName("add-customer with the wrong number of arguments returns exit code 2")
    void addCustomer_wrongArgCount_returnsUsageErrorCode() {
        assertEquals(2, cli.run(new String[]{"add-customer", "onlyone"}));
    }

    @Test
    @DisplayName("add-customer with valid arguments succeeds with exit code 0")
    void addCustomer_valid_returnsSuccessCode() {
        assertEquals(0, cli.run(new String[]{"add-customer", "jdoe", "Jane Doe"}));
    }

    @Test
    @DisplayName("add-customer twice with the same username returns exit code 1 (known failure)")
    void addCustomer_duplicate_returnsKnownFailureCode() {
        assertEquals(0, cli.run(new String[]{"add-customer", "jdoe", "Jane Doe"}));
        assertEquals(1, cli.run(new String[]{"add-customer", "jdoe", "Jane Doe"}));
    }

    @Test
    @DisplayName("purchase with a non-numeric amount returns exit code 2 (usage error)")
    void purchase_nonNumericAmount_returnsUsageErrorCode() {
        cli.run(new String[]{"add-customer", "jdoe", "Jane Doe"});
        assertEquals(2, cli.run(new String[]{"purchase", "jdoe", "not-a-number"}));
    }

    @Test
    @DisplayName("balance for an unknown customer returns exit code 1 (known failure)")
    void balance_unknownCustomer_returnsKnownFailureCode() {
        assertEquals(1, cli.run(new String[]{"balance", "nobody"}));
    }

    @Test
    @DisplayName("catalog with no rewards succeeds with exit code 0")
    void catalog_empty_returnsSuccessCode() {
        assertEquals(0, cli.run(new String[]{"catalog"}));
    }
}
