package com.loyalty.model;

public final class Customer {
    private final long id;
    private final String username;
    private final String full_name;

    public Customer(long id, String username, String full_name) {
        this.id = id;
        this.username = username;
        this.full_name = full_name;
    }

    public long id() {
        return id;
    }

    public String username() {
        return username;
    }

    public String full_name() {
        return full_name;
    }
}
