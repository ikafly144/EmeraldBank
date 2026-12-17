package net.sabafly.emeraldbank.database;

import net.sabafly.emeraldbank.bank.Bank;
import net.sabafly.emeraldbank.bank.User;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

import java.util.List;
import java.util.Optional;
import java.util.UUID;

public interface Database {

    void setup();

    void close();

    @NotNull User getUser(@NotNull UUID uuid);

    void saveUser(@NotNull User user);

    @NotNull Optional<Bank> getBank(@NotNull String name);

    @NotNull List<@NotNull User> getUsers();

    int getUserCount();

    int getBankCount();

    @Nullable User getUserTop(int position);

    @NotNull List<@NotNull User> getTopUsers(int after, int limit);

    void saveBank(@NotNull Bank bank);

    @NotNull List<Bank> getBanksByOwner(@NotNull UUID owner);

    @NotNull List<Bank> getBanksByMember(@NotNull UUID member);

    void deleteBank(@NotNull String name);

    @NotNull List<User> getMembers(@NotNull String bank);

    @NotNull List<BankMember> getBankMembers(@NotNull String bank);

    @NotNull List<User> getOwners(String name);

    record BankMember(@NotNull User user, boolean isOwner) {
    }

    void addMember(@NotNull String bank, @NotNull UUID member);

    void addOwner(@NotNull String bank, @NotNull UUID owner);

    void removeMember(@NotNull String bank, @NotNull UUID member);

    List<Bank> getBanks();

    boolean existsUser(UUID uniqueId);

    void removeOwner(String account, @NotNull UUID uniqueId);

    boolean createBank(@NotNull String name);

    boolean withdrawBank(@NotNull String name, double amount);

    boolean depositBank(@NotNull String name, double amount);

    boolean createUser(@NotNull UUID uuid);

    boolean withdrawUserWallet(@NotNull UUID uuid, double amount);

    boolean withdrawUserWallet(@NotNull UUID uuid, double amount, boolean recordOfflineTransaction);

    boolean depositUserWallet(@NotNull UUID uuid, double amount);

    boolean depositUserWallet(@NotNull UUID uuid, double amount, boolean recordOfflineTransaction);

    void setUserWallet(@NotNull UUID uuid, double amount);

    void addOfflineTransaction(@NotNull UUID uuid, double delta);

    void clearOfflineTransaction(@NotNull UUID uuid);
}
