package com.loyalty.cli;

import com.loyalty.model.Customer;
import com.loyalty.model.Reward;
import com.loyalty.service.LoyaltyException;
import com.loyalty.service.LoyaltyService;

import java.math.BigDecimal;
import java.util.List;

/**
 * Thin CLI wrapper: Parses argv, calls the service, and formats output - no business logic lives here.
 */
public final class Cli {

    private final LoyaltyService service;

    public Cli(LoyaltyService service) {
        this.service = service;
    }

    /** @return exit code (0 success, 1 known/expected failure, 2 usage error) */
    public int run(String[] args) {
        if (args.length == 0) {
            printUsage();
            return 2;
        }

        String command = args[0];
        try {
            switch (command) {
                case "add-customer":
                    requireArgCount(args, 3, "add-customer <username> <full_name>");
                    service.addCustomer(args[1], args[2]);
                    System.out.println("Added customer " + args[1] + " (" + args[2] + ")");
                    return 0;

                case "add-reward":
                    requireArgCount(args, 4, "add-reward <name> <description> <cost>");
                    service.addReward(args[1], args[2], parseInt(args[3], "cost"));
                    System.out.println("Added reward " + args[1] + " (" + args[2] + ") for " + args[3] + " points");
                    return 0;

                case "catalog":
                    requireArgCount(args, 1, "catalog");
                    printCatalog();
                    return 0;

                case "purchase":
                    requireArgCount(args, 3, "purchase <username> <amount_in_dollars>");
                    int earned = service.recordPurchase(args[1], parseAmount(args[2]));
                    System.out.println("Recorded purchase of $" + args[2] + " for " + args[1]
                            + " -> earned " + earned + " points");
                    return 0;

                case "balance":
                    requireArgCount(args, 2, "balance <username>");
                    System.out.println(args[1] + " has " + service.getBalance(args[1]) + " available points");
                    return 0;

                case "redeem":
                    requireArgCount(args, 3, "redeem <username> <reward_name>");
                    service.redeem(args[1], args[2]);
                    System.out.println("Redeemed reward '" + args[2] + "' for " + args[1]);
                    return 0;

                case "tier":
                    requireArgCount(args, 2, "tier <username>");
                    System.out.println(args[1] + " is tier " + service.getTier(args[1]));
                    return 0;

                case "history":
                    requireArgCount(args, 2, "history <username>");
                    printHistory(args[1]);
                    return 0;

                case "customer":
                    requireArgCount(args, 2, "customer <username>");
                    Customer customer = service.getCustomer(args[1]);
                    System.out.println(
                        customer.id() + " - " + customer.username() + " - " + customer.full_name());
                    return 0;

                default:
                    System.err.println("Unknown command: " + command);
                    printUsage();
                    return 2;
            }
        } catch (LoyaltyException e) {
            System.err.println("Error: " + e.getMessage());
            return 1;
        } catch (IllegalArgumentException e) {
            System.err.println("Usage error: " + e.getMessage());
            printUsage();
            return 2;
        }
    }

    private void printCatalog() {
        List<Reward> rewards = service.listCatalog();
        if (rewards.isEmpty()) {
            System.out.println("(no rewards in catalog)");
            return;
        }
        System.out.println("Rewards catalog:");
        for (Reward reward : rewards) {
            System.out.printf("  %-12s %-25s %5d points%n", reward.id(), reward.name(), reward.cost());
        }
    }

    private void printHistory(String customerId) {
        List<String> lines = service.getTransactionHistory(customerId);
        if (lines.isEmpty()) {
            System.out.println("(no transaction activity for " + customerId + ")");
            return;
        }
        System.out.println("Transaction history for " + customerId + ":");
        for (String line : lines) {
            System.out.println("  " + line);
        }
    }

    private static BigDecimal parseAmount(String raw) {
        try {
            return new BigDecimal(raw);
        } catch (NumberFormatException e) {
            throw new IllegalArgumentException("'" + raw + "' is not a valid dollar amount");
        }
    }

    private static int parseInt(String raw, String fieldName) {
        try {
            return Integer.parseInt(raw);
        } catch (NumberFormatException e) {
            throw new IllegalArgumentException("'" + raw + "' is not a valid integer for " + fieldName);
        }
    }

    private static void requireArgCount(String[] args, int expected, String usage) {
        if (args.length != expected) {
            throw new IllegalArgumentException("expected `" + usage + "`");
        }
    }

    private void printUsage() {
        System.err.println("""
                Usage: loyalty <command> [args]

                Setup:
                  add-customer <username> <full_name>
                  add-reward   <name> <description> <cost_in_points>
                  catalog

                Program:
                  purchase <username> <amount_in_dollars>
                  balance  <username>
                  redeem   <username> <reward_name>
                  tier     <username>
                  history  <username>
                  customer <username>
                """);
    }
}
