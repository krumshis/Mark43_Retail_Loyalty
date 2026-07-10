package com.loyalty.model;

public final class Reward {
    private final long id;
    private final String name;
    private final String description;
    private final Integer cost;

    public Reward(long id, String name, String description, int cost) {
        this.id = id;
        this.name = name;
        this.description = description;
        this.cost = cost;
    }

    public long id() {
        return id;
    }

    public String name() {
        return name;
    }

    public String description() {
        return description;
    }

    public int cost() {
        return cost;
    }
}
