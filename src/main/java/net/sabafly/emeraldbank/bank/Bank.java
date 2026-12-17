package net.sabafly.emeraldbank.bank;

import org.jetbrains.annotations.NotNull;

public class Bank {

    private final String name;
    private double balance;

    public Bank(@NotNull String name, double balance) {
        this.name = name;
        this.balance = balance;
    }

    public boolean deposit(double amount) {
        if (!Double.isFinite(amount) || amount <= 0) {
            return false;
        }
        double updated = balance + amount;
        if (!Double.isFinite(updated)) {
            return false;
        }
        balance = updated;
        return true;
    }

    public boolean withdraw(double amount) {
        if (!Double.isFinite(amount) || amount <= 0 || balance < amount) {
            return false;
        }
        balance -= amount;
        return true;
    }

    public double balance() {
        return balance;
    }

    public String name() {
        return name;
    }
}
