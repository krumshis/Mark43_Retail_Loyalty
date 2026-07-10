package com.loyalty.service;

import com.loyalty.model.Reward;
import com.loyalty.model.Tier;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.math.BigDecimal;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.Statement;
import java.time.Duration;
import java.time.Instant;
import java.time.format.DateTimeFormatter;
import java.time.ZoneOffset;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Behavioral tests for {@link LoyaltyService}, covering the business rules
 * documented on the class: whole-dollar point earning, FIFO/oldest-first
 * redemption, 12-month point expiry, and trailing-12-month tier lookup.
 *
 * These tests build their own connection via {@link TestSchema} rather than
 * {@code com.loyalty.db.Database}, so that service-layer behavior can be
 * verified independently of schema setup (which has its own dedicated test:
 * {@code com.loyalty.db.DatabaseTest} -- as of this writing, {@code Database.connect()}
 * still fails before it ever hands back a usable connection). Where a test seeds
 * transaction/purchase rows directly with SQL rather than going through
 * {@code recordPurchase}, it's because {@code recordPurchase} is exercised on its
 * own further down and this lets the balance/redeem/tier/history tests stay
 * focused on their own method.
 */
class LoyaltyServiceTest {

    private static final DateTimeFormatter TIMESTAMP_FORMAT =
            DateTimeFormatter.ofPattern("yyyy-MM-dd'T'HH:mm:ss.SSS'Z'").withZone(ZoneOffset.UTC);

    @TempDir
    Path tempDir;

    private Connection connection;
    private MutableClock clock;
    private LoyaltyService service;

    @BeforeEach
    void setUp() throws Exception {
        String dbFile = tempDir.resolve("loyalty-service-test.db").toString();
        connection = TestSchema.connect(dbFile);
        clock = new MutableClock(Instant.parse("2026-06-15T00:00:00.000Z"));
        service = new LoyaltyService(connection, clock);
    }

    @AfterEach
    void tearDown() throws Exception {
        connection.close();
    }

    // ---------------------------------------------------------------------
    // Customers
    // ---------------------------------------------------------------------

    @Test
    @DisplayName("addCustomer then getCustomer round-trips username and full name")
    void addCustomer_thenGetCustomer_roundTrips() {
        service.addCustomer("jdoe", "Jane Doe");
        var customer = service.getCustomer("jdoe");
        assertEquals("jdoe", customer.username());
        assertEquals("Jane Doe", customer.full_name());
    }

    @Test
    @DisplayName("addCustomer rejects a duplicate username")
    void addCustomer_duplicateUsername_throws() {
        service.addCustomer("jdoe", "Jane Doe");
        assertThrows(LoyaltyException.class, () -> service.addCustomer("jdoe", "Someone Else"));
    }

    @Test
    @DisplayName("addCustomer rejects a blank username")
    void addCustomer_blankUsername_throws() {
        assertThrows(LoyaltyException.class, () -> service.addCustomer("  ", "Jane Doe"));
    }

    @Test
    @DisplayName("getCustomer throws for an unknown username")
    void getCustomer_unknownUsername_throws() {
        assertThrows(LoyaltyException.class, () -> service.getCustomer("nobody"));
    }

    // ---------------------------------------------------------------------
    // Rewards / catalog
    // ---------------------------------------------------------------------

    @Test
    @DisplayName("addReward then findRewardByName round-trips its fields")
    void addReward_thenFind_roundTrips() {
        service.addReward("Free Coffee", "A small coffee", 10);
        Reward reward = service.findRewardByName("Free Coffee");
        assertEquals("Free Coffee", reward.name());
        assertEquals("A small coffee", reward.description());
        assertEquals(10, reward.cost());
    }

    @Test
    @DisplayName("addReward rejects a duplicate name")
    void addReward_duplicateName_throws() {
        service.addReward("Free Coffee", "A small coffee", 10);
        assertThrows(LoyaltyException.class, () -> service.addReward("Free Coffee", "Another one", 20));
    }

    @Test
    @DisplayName("addReward rejects a non-positive cost")
    void addReward_nonPositiveCost_throws() {
        assertThrows(LoyaltyException.class, () -> service.addReward("Freebie", "desc", 0));
        assertThrows(LoyaltyException.class, () -> service.addReward("Freebie", "desc", -5));
    }

    @Test
    @DisplayName("listCatalog returns rewards ordered by ascending cost")
    void listCatalog_ordersByCostAscending() {
        service.addReward("Gift Card", "desc", 500);
        service.addReward("Free Coffee", "desc", 10);
        service.addReward("Tote Bag", "desc", 100);

        List<Reward> catalog = service.listCatalog();

        assertEquals(3, catalog.size());
        assertEquals("Free Coffee", catalog.get(0).name());
        assertEquals("Tote Bag", catalog.get(1).name());
        assertEquals("Gift Card", catalog.get(2).name());
    }

    // ---------------------------------------------------------------------
    // recordPurchase
    // ---------------------------------------------------------------------

    @Test
    @DisplayName("recordPurchase earns one point per whole dollar spent, flooring cents")
    void recordPurchase_earnsFlooredWholeDollarPoints() {
        service.addCustomer("jdoe", "Jane Doe");

        int points = service.recordPurchase("jdoe", new BigDecimal("19.99"));

        assertEquals(19, points, "a $19.99 purchase should earn 19 points, not round up to 20");
    }

    @Test
    @DisplayName("recordPurchase increases the customer's balance by the points earned")
    void recordPurchase_increasesBalance() {
        service.addCustomer("jdoe", "Jane Doe");

        service.recordPurchase("jdoe", new BigDecimal("25.00"));

        assertEquals(25, service.getBalance("jdoe"));
    }

    @Test
    @DisplayName("recordPurchase rejects a zero or negative amount")
    void recordPurchase_nonPositiveAmount_throws() {
        service.addCustomer("jdoe", "Jane Doe");
        assertThrows(LoyaltyException.class, () -> service.recordPurchase("jdoe", BigDecimal.ZERO));
        assertThrows(LoyaltyException.class, () -> service.recordPurchase("jdoe", new BigDecimal("-5.00")));
    }

    @Test
    @DisplayName("recordPurchase rejects a null amount")
    void recordPurchase_nullAmount_throws() {
        service.addCustomer("jdoe", "Jane Doe");
        assertThrows(LoyaltyException.class, () -> service.recordPurchase("jdoe", null));
    }

    @Test
    @DisplayName("recordPurchase throws for an unknown customer")
    void recordPurchase_unknownCustomer_throws() {
        assertThrows(LoyaltyException.class, () -> service.recordPurchase("nobody", new BigDecimal("10.00")));
    }

    @Test
    @DisplayName("recordPurchase does not violate the reward_id/purchase_id foreign keys "
            + "when writing the EARN row (it has no reward yet, so it must not reference row id 0)")
    void recordPurchase_doesNotViolateForeignKeyConstraints() {
        // The EARN transaction row recordPurchase writes has no associated reward, and the
        // transactions.reward_id column is declared as a foreign key into rewards(id). Ids are
        // AUTOINCREMENT and start at 1, so writing a literal 0 as a "not applicable" placeholder
        // is not a valid reference and trips referential integrity as soon as foreign keys are
        // enforced -- which is exactly what Database.connect() turns on for every connection.
        service.addCustomer("jdoe", "Jane Doe");
        assertDoesNotThrow(() -> service.recordPurchase("jdoe", new BigDecimal("10.00")));
    }

    // ---------------------------------------------------------------------
    // Balance
    // ---------------------------------------------------------------------

    @Test
    @DisplayName("a brand new customer has a zero balance")
    void getBalance_newCustomer_isZero() {
        service.addCustomer("jdoe", "Jane Doe");
        assertEquals(0, service.getBalance("jdoe"));
    }

    @Test
    @DisplayName("getBalance sums un-expired EARN points for the customer")
    void getBalance_sumsUnexpiredEarnedPoints() throws Exception {
        long customerId = seedCustomer("jdoe", "Jane Doe");
        seedEarnRow(customerId, 30, clock.instant().minus(Duration.ofDays(10)), clock.instant().plus(Duration.ofDays(300)));
        seedEarnRow(customerId, 12, clock.instant().minus(Duration.ofDays(5)), clock.instant().plus(Duration.ofDays(300)));

        assertEquals(42, service.getBalance("jdoe"));
    }

    @Test
    @DisplayName("getBalance excludes EARN points whose expiry date has already passed")
    void getBalance_excludesExpiredPoints() throws Exception {
        long customerId = seedCustomer("jdoe", "Jane Doe");
        seedEarnRow(customerId, 50, clock.instant().minus(Duration.ofDays(400)), clock.instant().minus(Duration.ofDays(30)));

        assertEquals(0, service.getBalance("jdoe"), "points past their expiry date should not count toward balance");
    }

    @Test
    @DisplayName("getBalance throws for an unknown customer")
    void getBalance_unknownCustomer_throws() {
        assertThrows(LoyaltyException.class, () -> service.getBalance("nobody"));
    }

    // ---------------------------------------------------------------------
    // Redeem
    // ---------------------------------------------------------------------

    @Test
    @DisplayName("redeem succeeds and deducts points when the balance covers the reward cost")
    void redeem_success_deductsBalance() throws Exception {
        long customerId = seedCustomer("jdoe", "Jane Doe");
        service.addReward("Free Coffee", "desc", 10);
        seedEarnRow(customerId, 30, clock.instant().minus(Duration.ofDays(10)), clock.instant().plus(Duration.ofDays(300)));

        service.redeem("jdoe", "Free Coffee");

        assertEquals(20, service.getBalance("jdoe"));
    }

    @Test
    @DisplayName("redeem consumes the oldest un-expired points first")
    void redeem_consumesOldestPointsFirst() throws Exception {
        long customerId = seedCustomer("jdoe", "Jane Doe");
        service.addReward("Gift Card", "desc", 15);
        Instant now = clock.instant();
        long olderRowId = seedEarnRow(customerId, 10, now.minus(Duration.ofDays(20)), now.plus(Duration.ofDays(300)));
        long newerRowId = seedEarnRow(customerId, 10, now.minus(Duration.ofDays(5)), now.plus(Duration.ofDays(300)));

        service.redeem("jdoe", "Gift Card");

        assertEquals(0, pointsLeft(olderRowId), "the older EARN row should be fully consumed first");
        assertEquals(5, pointsLeft(newerRowId), "only the remaining 5 points should come from the newer row");
    }

    @Test
    @DisplayName("redeem throws when the customer does not have enough points")
    void redeem_insufficientBalance_throws() {
        service.addCustomer("jdoe", "Jane Doe");
        service.addReward("Gift Card", "desc", 500);

        assertThrows(LoyaltyException.class, () -> service.redeem("jdoe", "Gift Card"));
    }

    @Test
    @DisplayName("redeem throws for an unknown reward name")
    void redeem_unknownReward_throws() {
        service.addCustomer("jdoe", "Jane Doe");
        assertThrows(LoyaltyException.class, () -> service.redeem("jdoe", "Does Not Exist"));
    }

    @Test
    @DisplayName("redeem throws for an unknown customer")
    void redeem_unknownCustomer_throws() {
        service.addReward("Gift Card", "desc", 10);
        assertThrows(LoyaltyException.class, () -> service.redeem("nobody", "Gift Card"));
    }

    // ---------------------------------------------------------------------
    // Tier
    // ---------------------------------------------------------------------

    @Test
    @DisplayName("a customer with no purchases is BRONZE")
    void getTier_noPurchases_isBronze() {
        service.addCustomer("jdoe", "Jane Doe");
        assertEquals(Tier.BRONZE, service.getTier("jdoe"));
    }

    @Test
    @DisplayName("getTier reflects trailing 12-month spend at the PLATINUM boundary")
    void getTier_atPlatinumBoundary() throws Exception {
        long customerId = seedCustomer("jdoe", "Jane Doe");
        seedPurchase(customerId, 200_000, clock.instant().minus(Duration.ofDays(30)));

        assertEquals(Tier.PLATINUM, service.getTier("jdoe"));
    }

    @Test
    @DisplayName("getTier reflects trailing 12-month spend at the GOLD boundary")
    void getTier_atGoldBoundary() throws Exception {
        long customerId = seedCustomer("jdoe", "Jane Doe");
        seedPurchase(customerId, 50_000, clock.instant().minus(Duration.ofDays(30)));

        assertEquals(Tier.GOLD, service.getTier("jdoe"));
    }

    @Test
    @DisplayName("getTier ignores purchases older than the trailing 12-month window")
    void getTier_ignoresPurchasesOlderThanTwelveMonths() throws Exception {
        long customerId = seedCustomer("jdoe", "Jane Doe");
        // 400 days ago is outside the trailing 12-month window.
        seedPurchase(customerId, 500_000, clock.instant().minus(Duration.ofDays(400)));

        assertEquals(Tier.BRONZE, service.getTier("jdoe"));
    }

    @Test
    @DisplayName("getTier sums multiple purchases within the trailing 12-month window")
    void getTier_sumsMultiplePurchasesInWindow() throws Exception {
        long customerId = seedCustomer("jdoe", "Jane Doe");
        seedPurchase(customerId, 30_000, clock.instant().minus(Duration.ofDays(200)));
        seedPurchase(customerId, 25_000, clock.instant().minus(Duration.ofDays(10)));

        // 30,000 + 25,000 = 55,000 cents, at/above the $500 GOLD threshold.
        assertEquals(Tier.GOLD, service.getTier("jdoe"));
    }

    // ---------------------------------------------------------------------
    // Transaction history
    // ---------------------------------------------------------------------

    @Test
    @DisplayName("getTransactionHistory returns one line per EARN and REDEEM entry")
    void getTransactionHistory_returnsOneLinePerEntry() throws Exception {
        long customerId = seedCustomer("jdoe", "Jane Doe");
        service.addReward("Free Coffee", "desc", 10);
        seedEarnRow(customerId, 20, clock.instant().minus(Duration.ofDays(5)), clock.instant().plus(Duration.ofDays(300)));

        service.redeem("jdoe", "Free Coffee");

        List<String> history = service.getTransactionHistory("jdoe");

        assertEquals(2, history.size());
        assertTrue(history.get(0).startsWith("EARN"), "expected the EARN entry first: " + history);
        assertTrue(history.get(1).startsWith("REDEEM"), "expected the REDEEM entry second: " + history);
    }

    @Test
    @DisplayName("getTransactionHistory returns an empty list for a customer with no activity")
    void getTransactionHistory_noActivity_isEmpty() {
        service.addCustomer("jdoe", "Jane Doe");
        assertDoesNotThrow(() -> assertEquals(0, service.getTransactionHistory("jdoe").size()));
    }

    // ---------------------------------------------------------------------
    // Fixture helpers
    // ---------------------------------------------------------------------

    private long seedCustomer(String username, String fullName) throws Exception {
        service.addCustomer(username, fullName);
        return service.findCustomerIdByUsername(username);
    }

    private void seedPurchase(long customerId, long amountCents, Instant createdAt) throws Exception {
        try (PreparedStatement pstm = connection.prepareStatement(
                "INSERT INTO purchases (customer_id, amount_cents, created_at) VALUES (?, ?, ?)")) {
            pstm.setLong(1, customerId);
            pstm.setLong(2, amountCents);
            pstm.setString(3, TIMESTAMP_FORMAT.format(createdAt));
            pstm.executeUpdate();
        }
    }

    /** Inserts an EARN (entry_type = 1) transaction row directly and returns its id. */
    private long seedEarnRow(long customerId, int points, Instant earnedAt, Instant expiresAt) throws Exception {
        try (PreparedStatement pstm = connection.prepareStatement(
                "INSERT INTO transactions " +
                "(customer_id, entry_type, points_earned, purchase_id, earned_at, " +
                "points_used, reward_id, used_at, points_left, expires_at) " +
                "VALUES (?, 1, ?, ?, ?, 0, ?, '', ?, ?)",
                Statement.RETURN_GENERATED_KEYS)) {
            pstm.setLong(1, customerId);
            pstm.setInt(2, points); 
            pstm.setNull(3, java.sql.Types.INTEGER);
            pstm.setString(4, TIMESTAMP_FORMAT.format(earnedAt));
            pstm.setNull(5, java.sql.Types.INTEGER);
            pstm.setInt(6, points);
            pstm.setString(7, TIMESTAMP_FORMAT.format(expiresAt));
            pstm.executeUpdate();
            try (var keys = pstm.getGeneratedKeys()) {
                keys.next();
                return keys.getLong(1);
            }
        }
    }

    private int pointsLeft(long transactionRowId) throws Exception {
        try (PreparedStatement pstm = connection.prepareStatement(
                "SELECT points_left FROM transactions WHERE id = ?")) {
            pstm.setLong(1, transactionRowId);
            try (var rs = pstm.executeQuery()) {
                rs.next();
                return rs.getInt("points_left");
            }
        }
    }
}
