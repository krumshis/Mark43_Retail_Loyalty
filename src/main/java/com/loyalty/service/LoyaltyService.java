package com.loyalty.service;

import com.loyalty.model.Customer;
import com.loyalty.model.Reward;
import com.loyalty.model.Tier;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.sql.Timestamp;
import java.sql.Types;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.time.ZonedDateTime;
import java.time.format.DateTimeFormatter;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.List;

/**
 * All business logic for the loyalty program.
 *
 * Notes: 
 *  -   Money is stored and calculated in integer cents (avoid floating point rounding issues)
 *  -   Points are earned for full dollars spent with each purchase: $18.99 earns 18 points.
 *  -   Points expire 12 months after *date* they are earned (time of day is ignored).
 *  -   Oldest points are redeemed first.
 *  -   Points expiration date is carried to REDEEM rows.
 *  -   Tiers are caculated based on trailing 12-month spending from current *date* (no time)
 *  -   Tiers are calculated from full purchase amounts (cents are important!)
 */
public class LoyaltyService {

    /** Points expire this many months after they are earned. */
    private static final int EXPIRY_MONTHS = 12;
    private static final long INVALID_ID = -1;

    private static final DateTimeFormatter TIMESTAMP_FORMAT =
            DateTimeFormatter.ofPattern("yyyy-MM-dd'T'HH:mm:ss.SSS'Z'").withZone(ZoneOffset.UTC);

    private final Connection connection;
    private final Clock clock;

    public LoyaltyService(Connection connection) {
        this(connection, Clock.systemUTC());
    }

    LoyaltyService(Connection connection, Clock clock) {
        this.connection = connection;
        this.clock = clock;
    }

    // ---------------------------------------------------------------------
    // Setup / admin
    // ---------------------------------------------------------------------

    public void addCustomer(String username, String full_name) {
        requireNonBlank(username, "username");
        long id = -1;
        try (PreparedStatement pstm = connection.prepareStatement(
                "INSERT INTO customers (username, full_name) VALUES (?, ?)",
                Statement.RETURN_GENERATED_KEYS)) {
            pstm.setString(1, username);
            pstm.setString(2, full_name);
            pstm.executeUpdate();
            ResultSet keys = pstm.getGeneratedKeys(); 
            id = keys.getLong(1);
            System.out.println("Added new customer with  id: " + id);
        } catch (SQLException e) {
            if (isUniqueConstraintViolation(e)) {
                throw new LoyaltyException("Customer '" + username + "' already exists");
            }
            throw new RuntimeException("Failed to add customer", e);
        }
    }

    public void addReward(String name, String description, int cost) {
        requireNonBlank(name, "reward name");
        if (cost <= 0) {
            throw new LoyaltyException("Reward cost must be positive");
        }
        long id = -1;
        try (PreparedStatement pstm = connection.prepareStatement(
                "INSERT INTO rewards (name, description, cost) VALUES (?, ?, ?)",
                Statement.RETURN_GENERATED_KEYS)) {
            pstm.setString(1, name);
            pstm.setString(2, description);
            pstm.setInt(3, cost);
            pstm.executeUpdate();
            ResultSet keys = pstm.getGeneratedKeys(); 
            id = keys.getLong(1);
            System.out.println("Added new reward with  id: " + id);
        } catch (SQLException e) {
            if (isUniqueConstraintViolation(e)) {
                throw new LoyaltyException("Reward '" + name + "' already exists");
            }
            throw new RuntimeException("Failed to add reward", e);
        }
    }

    public List<Reward> listCatalog() {
        List<Reward> rewards = new ArrayList<>();
        String sql = "SELECT id, name, description, cost FROM rewards ORDER BY cost";
        try (Statement statement = connection.createStatement();
             ResultSet rs = statement.executeQuery(sql)) {
            while (rs.next()) {
                rewards.add(new Reward(rs.getInt("id"), rs.getString("name"),
                        rs.getString("description"), rs.getInt("cost")));
            }
            return rewards;
        } catch (SQLException e) {
            throw new RuntimeException("Failed to list catalog", e);
        }
    }

    // ---------------------------------------------------------------------
    // Earn
    // ---------------------------------------------------------------------

    /**
     * Records a purchase (in cents) and points: 1 point per whole dollar spent.
     * A purchase of $19.99 earns 19 points; the leftover 99 cents does not
     * roll over into a fractional point or a future purchase. This mirrors
     * how most real point programs floor rather than round, since rounding
     * up would mean giving away points the customer didn't actually earn.
     *
     * @return points earned from this purchase
     */
    public int recordPurchase(String username, BigDecimal amount) {
        if (amount == null || amount.signum() <= 0) {
            throw new LoyaltyException("Purchase amount must be positive");
        }

        long customer_id = findCustomerIdByUsername(username);
        long cents = amount.setScale(2, RoundingMode.HALF_UP)
                .movePointRight(2).longValueExact();
        int points = (int) (cents / 100);       

        Instant now = clock.instant();
        String earned_at = TIMESTAMP_FORMAT.format(now.truncatedTo(ChronoUnit.DAYS));
        // Points expire 12 months & 1 day after the date they are earned, plus one day.
        Instant expire = now.atOffset(ZoneOffset.UTC).plusMonths(EXPIRY_MONTHS).plusDays(1)
                .truncatedTo(ChronoUnit.DAYS).toInstant();
        String expires_at = TIMESTAMP_FORMAT.format(expire);

        withTransaction(() -> {
            long purchase_id = -1;
            try (PreparedStatement pstm = connection.prepareStatement(
                    "INSERT INTO purchases (customer_id, amount_cents, created_at) VALUES (?, ?, ?)",
                    Statement.RETURN_GENERATED_KEYS)) {
                pstm.setLong(1, customer_id);
                pstm.setLong(2, cents);
                pstm.setString(3, earned_at);
                pstm.executeUpdate();
                try (ResultSet keys = pstm.getGeneratedKeys()) {
                    keys.next();
                    purchase_id = keys.getLong(1);
                }
            }

            if (points > 0) {
                try (PreparedStatement pstm = connection.prepareStatement(
                        "INSERT INTO transactions " +
                        "(customer_id, entry_type, points_earned, purchase_id, earned_at, " +
                        "points_used, reward_id, used_at, points_left, expires_at) " +
                        "VALUES (?, 1, ?, ?, ?, 0, ?, ?, ?, ?)")) {
                    pstm.setLong(1, customer_id);
                    pstm.setLong(2, points);
                    pstm.setLong(3, purchase_id);
                    pstm.setString(4, earned_at);
                    pstm.setNull(5, java.sql.Types.INTEGER);   // reward_id is null for EARN
                    pstm.setString(6, "");       // used_at
                    pstm.setLong(7, points);
                    pstm.setString(8, expires_at);
                    pstm.executeUpdate();
                }
            }
        });
        return points;
    }

    // ---------------------------------------------------------------------
    // Balance
    // ---------------------------------------------------------------------

    /**
     * Current point balance, not counting expired points.
     * There's no background job to mark points as expired, so the method
     * evaluates it by comparing expire_at to provided time.
     * Dates are compared as strings in UTC ISO format.
     */
    public int getBalance(String username) {
        long customer_id = findCustomerIdByUsername(username);
        return pointsBalance(customer_id, TIMESTAMP_FORMAT.format(clock.instant()));
    }

    private int pointsBalance(long id, String cutoff_time) {
        String sql = "SELECT COALESCE(SUM(points_left), 0) AS balance " +
                "FROM transactions " +
                "WHERE customer_id = ? AND entry_type = 1 AND expires_at > ?";
        try (PreparedStatement pstm = connection.prepareStatement(sql)) {
            pstm.setLong(1, id);
            pstm.setString(2, cutoff_time);
            try (ResultSet rs = pstm.executeQuery()) {
                rs.next();
                return rs.getInt("balance");
            }
        } catch (SQLException e) {
            throw new RuntimeException("Failed to compute balance", e);
        }
    }

    // ---------------------------------------------------------------------
    // Redeem
    // ---------------------------------------------------------------------

    /**
     * Redeems points for the given customer, if they have enough
     * un-expired points, starting from oldest to newest. 
     */
    public void redeem(String username, String reward_name) {
        long customer_id = findCustomerIdByUsername(username);
        Reward reward = findRewardByName(reward_name);
        String now = TIMESTAMP_FORMAT.format(clock.instant());

        withTransaction(() -> {
            int balance = pointsBalance(customer_id, now);
            if (balance < reward.cost()) {
                throw new LoyaltyException(String.format(
                        "Insufficient balance: '%s' '%s' costs %d points but customer '%s' has %d available",
                        reward_name, reward.description(), reward.cost(), username, balance));
            }

            int reward_cost = reward.cost();  // will decrement as we redeem
            String select_points = "SELECT id, points_left FROM transactions " +
                    "WHERE customer_id = ? AND entry_type = 1 AND expires_at > ? AND points_left > 0 " +
                    "ORDER BY earned_at ASC";
            try (PreparedStatement select = connection.prepareStatement(select_points)) {
                select.setLong(1, customer_id);
                select.setString(2, now);
                try (ResultSet rs = select.executeQuery()) {
                    try (PreparedStatement update = connection.prepareStatement(
                            "UPDATE transactions SET points_left = ? WHERE id = ?")) {
                        while (reward_cost > 0 && rs.next()) {
                            long id = rs.getLong("id");
                            int points_left = rs.getInt("points_left");
                            int points_redeemed = Math.min(points_left, reward_cost);
                            update.setInt(1, points_left - points_redeemed);
                            update.setLong(2, id);
                            update.executeUpdate();
                            reward_cost -= points_redeemed;
                        }
                    }
                }
            }

            // If there's still a cost left, it's a data integrity problem because we checked balance first.
            if (reward_cost > 0) {
                throw new IllegalStateException(
                        "Ledger inconsistency: could not source enough un-expired points during redemption");
            }

            try(PreparedStatement pstm = connection.prepareStatement(
                        "INSERT INTO transactions " +
                        "(customer_id, entry_type, points_earned, purchase_id, earned_at, " +
                        "points_used, reward_id, used_at, points_left, expires_at) " +
                        "VALUES (?, 2, 0, ?, ?, ?, ?, ?, 0, ?)")) {
                    pstm.setLong(1, customer_id);
                    pstm.setNull(2, java.sql.Types.INTEGER); // purchase_id is null for REDEEM
                    pstm.setString(3, "");    // earned_at
                    pstm.setLong(4, reward_cost);
                    pstm.setLong(5, reward.id());
                    pstm.setString(6, now);
                    pstm.setString(7, "");    // expires_at
                    pstm.executeUpdate();
                }
        });
    }

    // ---------------------------------------------------------------------
    // Tier
    // ---------------------------------------------------------------------

    /**
     * Tier is based on purchases in 12 months before the date.
     */
    public Tier getTier(String username) {
        long customer_id = findCustomerIdByUsername(username);
        String start_time = TIMESTAMP_FORMAT.format(
                clock.instant().atZone(ZoneOffset.UTC).minusMonths(EXPIRY_MONTHS).toInstant());

        String sql = "SELECT COALESCE(SUM(amount_cents), 0) AS spend FROM purchases " +
                "WHERE customer_id = ? AND created_at >= ?";
        try (PreparedStatement pstm = connection.prepareStatement(sql)) {
            pstm.setLong(1, customer_id);
            pstm.setString(2, start_time);
            try (ResultSet rs = pstm.executeQuery()) {
                rs.next();
                long amount = rs.getLong("spend");
                return Tier.fromSpending(amount);
            }
        } catch (SQLException e) {
            throw new RuntimeException("Failed to compute tier", e);
        }
    }

    // ---------------------------------------------------------------------
    // History (supporting view, useful for demoing expiry/FIFO behavior)
    // ---------------------------------------------------------------------

    public List<String> getTransactionHistory(String username) {
        long customer_id = findCustomerIdByUsername(username);
        List<String> lines = new ArrayList<>();
        String sql = "SELECT id, entry_type, points_earned, earned_at, points_used, used_at, points_left, expires_at " +
                "FROM transactions WHERE customer_id = ? ORDER BY id ASC";
        try (PreparedStatement pstm = connection.prepareStatement(sql)) {
            pstm.setLong(1, customer_id);
            try (ResultSet rs = pstm.executeQuery()) {
                while (rs.next()) {
                    int type = rs.getInt("entry_type");
                    if (type == 1) {
                        lines.add(String.format("EARN: %+4d pts | earned %s | expires %s | %+4d remains",
                                rs.getInt("points_earned"), rs.getString("earned_at"), 
                                rs.getString("expires_at"), rs.getInt("points_left")));
                    } else {
                        lines.add(String.format("REDEEM: %+4d pts  | %s",
                            rs.getInt("points_used"),  rs.getString("used_at")));
                    }
                }
            }
            return lines;
        } catch (SQLException e) {
            throw new RuntimeException("Failed to load transaction history", e);
        }
    }

    // ---------------------------------------------------------------------
    // Helpers
    // ---------------------------------------------------------------------

    public long findCustomerIdByUsername(String username) {
        requireNonBlank(username, "username");
        String sql = "SELECT id FROM customers WHERE username = ?";
        try (PreparedStatement pstm = connection.prepareStatement(sql)) {
            pstm.setString(1, username);
            try (ResultSet rs = pstm.executeQuery()) {
                if (!rs.next()) {
                    throw new LoyaltyException("Customer '" + username + "' does not exist");
                }
                return rs.getLong("id");
            }
        } catch (SQLException e) {
            throw new RuntimeException("Failed to look up customer", e);
        }
    }

    public Reward findRewardByName(String name) {
        requireNonBlank(name, "name");
        String sql = "SELECT id, name, description, cost FROM rewards WHERE name = ?";
        try (PreparedStatement pstm = connection.prepareStatement(sql)) {
            pstm.setString(1, name);
            try (ResultSet rs = pstm.executeQuery()) {
                if (!rs.next()) {
                    throw new LoyaltyException("Reward '" + name + "' does not exist");
                }
                return new Reward(rs.getInt("id"), rs.getString("name"), rs.getString("description"), rs.getInt("cost"));
            }
        } catch (SQLException e) {
            throw new RuntimeException("Failed to look up reward", e);
        }
    }

    public Customer getCustomer(String username) {
        String sql = "SELECT id, username, full_name FROM customers WHERE username = ?";
        try (PreparedStatement pstm = connection.prepareStatement(sql)) {
            pstm.setString(1, username);
            try (ResultSet rs = pstm.executeQuery()) {
                if (!rs.next()) {
                    throw new LoyaltyException("Customer '" + username + "' does not exist");
                }
                return new Customer(rs.getInt("id"), rs.getString("username"), rs.getString("full_name"));
            }
        } catch (SQLException e) {
            throw new RuntimeException("Failed to look up customer", e);
        }
    }

    private static void requireNonBlank(String value, String fieldName) {
        if (value == null || value.isBlank()) {
            throw new LoyaltyException(fieldName + " must not be blank");
        }
    }

    private static boolean isUniqueConstraintViolation(SQLException e) {
        String message = e.getMessage();
        return message != null && message.contains("UNIQUE constraint failed");
    }

    @FunctionalInterface
    private interface TransactionalWork {
        void run() throws SQLException;
    }

    /**
     * Runs a block of work as a single transaction, committing on success and
     * rolling back on any failure (business error or SQL error alike) so a
     * partially-applied redemption or purchase never lands in the database.
     */
    private void withTransaction(TransactionalWork work) {
        boolean originalAutoCommit;
        try {
            originalAutoCommit = connection.getAutoCommit();
            connection.setAutoCommit(false);
        } catch (SQLException e) {
            throw new RuntimeException("Failed to start transaction", e);
        }

        try {
            work.run();
            connection.commit();
        } catch (Exception e) {
            try {
                connection.rollback();
            } catch (SQLException rollbackFailure) {
                e.addSuppressed(rollbackFailure);
            }
            if (e instanceof LoyaltyException) {
                throw (LoyaltyException) e;
            }
            throw new RuntimeException("Transaction failed", e);
        } finally {
            try {
                connection.setAutoCommit(originalAutoCommit);
            } catch (SQLException ignored) {
                // Best-effort restore; connection is likely being closed by the caller anyway.
            }
        }
    }
}
