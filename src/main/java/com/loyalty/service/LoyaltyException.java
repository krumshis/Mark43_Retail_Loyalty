package com.loyalty.service;

/**
 * User-facing failure (not found, insufficient balance,
 * invalid input, etc.), as opposed to an unexpected infrastructure failure
 * CLI layer should can catch it and print a clean message instead of a stack trace.
 */
public class LoyaltyException extends RuntimeException {
    public LoyaltyException(String message) {
        super(message);
    }
}
