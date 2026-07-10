package com.loyalty.model;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;

/**
 * Tests for {@link Tier#fromSpending(long)} based on the thresholds documented
 * on the enum itself:
 *   PLATINUM: $2,000+ (200,000 cents) trailing 12-month spend
 *   GOLD:     $500+   (50,000 cents)
 *   SILVER:   $100+   (10,000 cents)
 *   BRONZE:   everyone else
 */
class TierTest {

    @Test
    @DisplayName("zero spending is BRONZE")
    void zeroSpending_isBronze() {
        assertEquals(Tier.BRONZE, Tier.fromSpending(0));
    }

    @Test
    @DisplayName("just under the SILVER threshold is still BRONZE")
    void justBelowSilverThreshold_isBronze() {
        assertEquals(Tier.BRONZE, Tier.fromSpending(9_999));
    }

    @Test
    @DisplayName("exactly $100 (the SILVER threshold) is SILVER")
    void atSilverThreshold_isSilver() {
        assertEquals(Tier.SILVER, Tier.fromSpending(10_000));
    }

    @Test
    @DisplayName("just under the GOLD threshold is still SILVER")
    void justBelowGoldThreshold_isSilver() {
        assertEquals(Tier.SILVER, Tier.fromSpending(49_999));
    }

    @Test
    @DisplayName("exactly $500 (the GOLD threshold) is GOLD")
    void atGoldThreshold_isGold() {
        assertEquals(Tier.GOLD, Tier.fromSpending(50_000));
    }

    @Test
    @DisplayName("just under the PLATINUM threshold is still GOLD")
    void justBelowPlatinumThreshold_isGold() {
        assertEquals(Tier.GOLD, Tier.fromSpending(199_999));
    }

    @Test
    @DisplayName("exactly $2,000 (the PLATINUM threshold) is PLATINUM")
    void atPlatinumThreshold_isPlatinum() {
        assertEquals(Tier.PLATINUM, Tier.fromSpending(200_000));
    }

    @Test
    @DisplayName("very large spend is PLATINUM")
    void largeSpend_isPlatinum() {
        assertEquals(Tier.PLATINUM, Tier.fromSpending(10_000_000));
    }

    @Test
    @DisplayName("negative spending is treated as BRONZE")
    void negativeSpending_isBronze() {
        assertEquals(Tier.BRONZE, Tier.fromSpending(-500));
    }
}
