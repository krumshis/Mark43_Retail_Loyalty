package com.loyalty.model;

/**
 * Represents a loyalty tier based on trailing 12-month spending.
 * Stored in cents to keep everything integer (no floating point rounding issues)
 */
public enum Tier {
    PLATINUM(200_000),   // $2,000+ in previous 12 months
    GOLD(50_000),       // $500+ --""--
    SILVER(10_000),     // $100+ --""--
    BRONZE(0);           // everyone else

    private final long min_spending;

    Tier(long spending) {
        this.min_spending = spending;
    }

    public static Tier fromSpending(long spent_cents) {
        for (Tier tier : values()) {
            if (spent_cents >= tier.min_spending) {
                return tier;
            }
        }
        return BRONZE;
    }
}
