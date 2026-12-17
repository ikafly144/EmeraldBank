package net.sabafly.emeraldbank.bank;

import net.milkbowl.vault.economy.EconomyResponse;
import net.sabafly.emeraldbank.configuration.Settings;
import net.sabafly.emeraldbank.database.Database;
import org.bukkit.OfflinePlayer;
import org.bukkit.entity.Player;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import java.lang.reflect.Proxy;
import java.util.*;

import static org.junit.jupiter.api.Assertions.*;

class EconomyTest {

    private InMemoryDatabase database;
    private Economy economy;
    private UUID playerId;
    private OfflinePlayer player;

    @BeforeEach
    void setUp() {
        database = new InMemoryDatabase();
        economy = new Economy(() -> database);
        playerId = UUID.randomUUID();
        player = offlinePlayer(playerId);
        database.putUser(new OfflineTestUser(playerId, 100.0));
        database.putBank(new Bank("empty", 0.0));
        database.putBank(new Bank("funded", 100.0));
        database.resetSaveCounts();
    }

    @Test
    void bankWithdrawOnZeroBalanceReturnsFailureAndDoesNotSave() {
        EconomyResponse response = economy.bankWithdraw("empty", 100.0);

        assertEquals(EconomyResponse.ResponseType.FAILURE, response.type);
        assertFalse(response.transactionSuccess());
        assertEquals(0.0, response.amount);
        assertEquals(0.0, response.balance);
        assertEquals("Insufficient funds", response.errorMessage);
        assertEquals(0.0, database.getBank("empty").orElseThrow().balance());
        assertEquals(0, database.bankSaveCount);
    }

    @Test
    void bankWithdrawOnFundedBankSucceedsAndSaves() {
        EconomyResponse response = economy.bankWithdraw("funded", 40.0);

        assertEquals(EconomyResponse.ResponseType.SUCCESS, response.type);
        assertTrue(response.transactionSuccess());
        assertEquals(40.0, response.amount);
        assertEquals(60.0, response.balance);
        assertEquals(60.0, database.getBank("funded").orElseThrow().balance());
        assertEquals(1, database.bankSaveCount);
    }

    @Test
    void bankWithdrawOnMissingBankReturnsFailure() {
        EconomyResponse response = economy.bankWithdraw("missing", 10.0);

        assertEquals(EconomyResponse.ResponseType.FAILURE, response.type);
        assertFalse(response.transactionSuccess());
        assertEquals(0.0, response.amount);
        assertEquals(0, database.bankSaveCount);
    }

    @Test
    void bankDepositOnFundedBankSucceedsAndSaves() {
        EconomyResponse response = economy.bankDeposit("funded", 25.0);

        assertEquals(EconomyResponse.ResponseType.SUCCESS, response.type);
        assertTrue(response.transactionSuccess());
        assertEquals(25.0, response.amount);
        assertEquals(125.0, response.balance);
        assertEquals(125.0, database.getBank("funded").orElseThrow().balance());
        assertEquals(1, database.bankSaveCount);
    }

    @ParameterizedTest
    @ValueSource(doubles = {0.0, -50.0, Double.NaN, Double.POSITIVE_INFINITY, Double.NEGATIVE_INFINITY})
    void bankWithdrawRejectsInvalidAmountsWithoutSaving(double invalidAmount) {
        EconomyResponse response = economy.bankWithdraw("funded", invalidAmount);

        assertEquals(EconomyResponse.ResponseType.FAILURE, response.type);
        assertFalse(response.transactionSuccess());
        assertEquals(0.0, response.amount);
        assertFalse(response.errorMessage.isEmpty());
        assertEquals(100.0, database.getBank("funded").orElseThrow().balance());
        assertEquals(0, database.bankSaveCount);
    }

    @ParameterizedTest
    @ValueSource(doubles = {0.0, -50.0, Double.NaN, Double.POSITIVE_INFINITY, Double.NEGATIVE_INFINITY})
    void bankDepositRejectsInvalidAmountsWithoutSaving(double invalidAmount) {
        EconomyResponse response = economy.bankDeposit("funded", invalidAmount);

        assertEquals(EconomyResponse.ResponseType.FAILURE, response.type);
        assertFalse(response.transactionSuccess());
        assertEquals(0.0, response.amount);
        assertFalse(response.errorMessage.isEmpty());
        assertEquals(100.0, database.getBank("funded").orElseThrow().balance());
        assertEquals(0, database.bankSaveCount);
    }

    @ParameterizedTest
    @ValueSource(doubles = {0.0, -50.0, Double.NaN, Double.POSITIVE_INFINITY, Double.NEGATIVE_INFINITY})
    void withdrawPlayerRejectsInvalidAmountsWithoutSaving(double invalidAmount) {
        EconomyResponse response = economy.withdrawPlayer(player, invalidAmount);

        assertEquals(EconomyResponse.ResponseType.FAILURE, response.type);
        assertFalse(response.transactionSuccess());
        assertEquals(0.0, response.amount);
        assertFalse(response.errorMessage.isEmpty());
        assertEquals(100.0, database.getUser(playerId).wallet());
        assertEquals(0, database.userSaveCount);
    }

    @ParameterizedTest
    @ValueSource(doubles = {0.0, -50.0, Double.NaN, Double.POSITIVE_INFINITY, Double.NEGATIVE_INFINITY})
    void depositPlayerRejectsInvalidAmountsWithoutSaving(double invalidAmount) {
        EconomyResponse response = economy.depositPlayer(player, invalidAmount);

        assertEquals(EconomyResponse.ResponseType.FAILURE, response.type);
        assertFalse(response.transactionSuccess());
        assertEquals(0.0, response.amount);
        assertFalse(response.errorMessage.isEmpty());
        assertEquals(100.0, database.getUser(playerId).wallet());
        assertEquals(0, database.userSaveCount);
    }

    @Test
    void withdrawPlayerInsufficientFundsReturnsFailureWithoutSaving() {
        EconomyResponse response = economy.withdrawPlayer(player, 250.0);

        assertEquals(EconomyResponse.ResponseType.FAILURE, response.type);
        assertFalse(response.transactionSuccess());
        assertEquals(0.0, response.amount);
        assertEquals(100.0, response.balance);
        assertEquals(100.0, database.getUser(playerId).wallet());
        assertEquals(0, database.userSaveCount);
    }

    @Test
    void withdrawPlayerFundedSucceedsAndSaves() {
        EconomyResponse response = economy.withdrawPlayer(player, 40.0);

        assertEquals(EconomyResponse.ResponseType.SUCCESS, response.type);
        assertTrue(response.transactionSuccess());
        assertEquals(40.0, response.amount);
        assertEquals(60.0, response.balance);
        assertEquals(60.0, database.getUser(playerId).wallet());
        assertEquals(1, database.userSaveCount);
    }

    @Test
    void depositPlayerValidSucceedsAndSaves() {
        EconomyResponse response = economy.depositPlayer(player, 40.0);

        assertEquals(EconomyResponse.ResponseType.SUCCESS, response.type);
        assertTrue(response.transactionSuccess());
        assertEquals(40.0, response.amount);
        assertEquals(140.0, response.balance);
        assertEquals(140.0, database.getUser(playerId).wallet());
        assertEquals(1, database.userSaveCount);
    }

    @Test
    void bankHasValidatesExistenceAndFiniteNonNegativeAmount() {
        assertEquals(EconomyResponse.ResponseType.FAILURE, economy.bankHas("missing", 0.0).type);
        assertEquals(EconomyResponse.ResponseType.FAILURE, economy.bankHas("funded", -1.0).type);
        assertEquals(EconomyResponse.ResponseType.FAILURE, economy.bankHas("funded", Double.NaN).type);
        assertEquals(EconomyResponse.ResponseType.FAILURE, economy.bankHas("funded", Double.POSITIVE_INFINITY).type);
        assertEquals(EconomyResponse.ResponseType.FAILURE, economy.bankHas("funded", Double.NEGATIVE_INFINITY).type);
        assertEquals(EconomyResponse.ResponseType.FAILURE, economy.bankHas("funded", 101.0).type);

        EconomyResponse zeroCheck = economy.bankHas("empty", 0.0);
        assertEquals(EconomyResponse.ResponseType.SUCCESS, zeroCheck.type);
        assertTrue(zeroCheck.transactionSuccess());

        EconomyResponse fundedCheck = economy.bankHas("funded", 100.0);
        assertEquals(EconomyResponse.ResponseType.SUCCESS, fundedCheck.type);
        assertTrue(fundedCheck.transactionSuccess());
    }

    @Test
    void hasValidatesFiniteNonNegativeAmount() {
        assertFalse(economy.has(player, -1.0));
        assertFalse(economy.has(player, Double.NaN));
        assertFalse(economy.has(player, Double.POSITIVE_INFINITY));
        assertFalse(economy.has(player, Double.NEGATIVE_INFINITY));
        assertFalse(economy.has(player, 101.0));
        assertTrue(economy.has(player, 0.0));
        assertTrue(economy.has(player, 100.0));
    }

    private static OfflinePlayer offlinePlayer(UUID uuid) {
        return (OfflinePlayer) Proxy.newProxyInstance(
                OfflinePlayer.class.getClassLoader(),
                new Class<?>[]{OfflinePlayer.class},
                (proxy, method, args) -> {
                    if ("getUniqueId".equals(method.getName())) {
                        return uuid;
                    }
                    throw new UnsupportedOperationException("Unexpected method: " + method.getName());
                }
        );
    }

    private static final class OfflineTestUser extends User {
        OfflineTestUser(UUID uuid, double wallet) {
            super(uuid, wallet, false, null);
        }

        @Override
        public Optional<Player> player() {
            return Optional.empty();
        }

        @Override
        Settings.DefaultDestination defaultDestination() {
            return Settings.DefaultDestination.WALLET;
        }
    }

    private static final class InMemoryDatabase implements Database {
        private final Map<UUID, User> users = new HashMap<>();
        private final Map<String, Bank> banks = new HashMap<>();
        int userSaveCount = 0;
        int bankSaveCount = 0;

        void putUser(User user) {
            users.put(user.getUuid(), user);
        }

        void putBank(Bank bank) {
            banks.put(bank.name(), bank);
        }

        void resetSaveCounts() {
            userSaveCount = 0;
            bankSaveCount = 0;
        }

        @Override
        public void setup() {
        }

        @Override
        public void close() {
        }

        @Override
        public @NotNull User getUser(@NotNull UUID uuid) {
            return users.computeIfAbsent(uuid, id -> new OfflineTestUser(id, 0.0));
        }

        @Override
        public void saveUser(@NotNull User user) {
            userSaveCount++;
            users.put(user.getUuid(), user);
        }

        @Override
        public @NotNull Optional<Bank> getBank(@NotNull String name) {
            return Optional.ofNullable(banks.get(name));
        }

        @Override
        public @NotNull List<@NotNull User> getUsers() {
            return List.copyOf(users.values());
        }

        @Override
        public int getUserCount() {
            return users.size();
        }

        @Override
        public int getBankCount() {
            return banks.size();
        }

        @Override
        public @Nullable User getUserTop(int position) {
            return null;
        }

        @Override
        public @NotNull List<@NotNull User> getTopUsers(int after, int limit) {
            return List.of();
        }

        @Override
        public void saveBank(@NotNull Bank bank) {
            bankSaveCount++;
            banks.put(bank.name(), bank);
        }

        @Override
        public @NotNull List<Bank> getBanksByOwner(@NotNull UUID owner) {
            return List.of();
        }

        @Override
        public @NotNull List<Bank> getBanksByMember(@NotNull UUID member) {
            return List.of();
        }

        @Override
        public void deleteBank(@NotNull String name) {
            banks.remove(name);
        }

        @Override
        public @NotNull List<User> getMembers(@NotNull String bank) {
            return List.of();
        }

        @Override
        public @NotNull List<BankMember> getBankMembers(@NotNull String bank) {
            return List.of();
        }

        @Override
        public @NotNull List<User> getOwners(String name) {
            return List.of();
        }

        @Override
        public void addMember(@NotNull String bank, @NotNull UUID member) {
        }

        @Override
        public void addOwner(@NotNull String bank, @NotNull UUID owner) {
        }

        @Override
        public void removeMember(@NotNull String bank, @NotNull UUID member) {
        }

        @Override
        public List<Bank> getBanks() {
            return List.copyOf(banks.values());
        }

        @Override
        public boolean existsUser(UUID uniqueId) {
            return users.containsKey(uniqueId);
        }

        @Override
        public void removeOwner(String account, @NotNull UUID uniqueId) {
        }

        @Override
        public @NotNull List<BankMember> getBankMembers(@NotNull String bank) {
            return List.of();
        }

        @Override
        public boolean createBank(@NotNull String name) {
            if (banks.containsKey(name)) {
                return false;
            }
            banks.put(name, new Bank(name, 0.0));
            bankSaveCount++;
            return true;
        }

        @Override
        public boolean withdrawBank(@NotNull String name, double amount) {
            if (!Double.isFinite(amount) || amount < 0) {
                return false;
            }
            Bank bank = banks.get(name);
            if (bank == null || bank.balance() < amount) {
                return false;
            }
            banks.put(name, new Bank(name, bank.balance() - amount));
            bankSaveCount++;
            return true;
        }

        @Override
        public boolean depositBank(@NotNull String name, double amount) {
            if (!Double.isFinite(amount) || amount < 0) {
                return false;
            }
            Bank bank = banks.get(name);
            if (bank == null) {
                return false;
            }
            banks.put(name, new Bank(name, bank.balance() + amount));
            bankSaveCount++;
            return true;
        }

        @Override
        public boolean createUser(@NotNull UUID uuid) {
            if (users.containsKey(uuid)) {
                return false;
            }
            users.put(uuid, new OfflineTestUser(uuid, 0.0));
            userSaveCount++;
            return true;
        }

        @Override
        public boolean withdrawUserWallet(@NotNull UUID uuid, double amount) {
            return withdrawUserWallet(uuid, amount, false);
        }

        @Override
        public boolean withdrawUserWallet(@NotNull UUID uuid, double amount, boolean recordOfflineTransaction) {
            if (!Double.isFinite(amount) || amount < 0) {
                return false;
            }
            User user = users.get(uuid);
            if (user == null || user.wallet() < amount) {
                return false;
            }
            users.put(uuid, new OfflineTestUser(uuid, user.wallet() - amount));
            userSaveCount++;
            return true;
        }

        @Override
        public boolean depositUserWallet(@NotNull UUID uuid, double amount) {
            return depositUserWallet(uuid, amount, false);
        }

        @Override
        public boolean depositUserWallet(@NotNull UUID uuid, double amount, boolean recordOfflineTransaction) {
            if (!Double.isFinite(amount) || amount < 0) {
                return false;
            }
            User user = getUser(uuid);
            users.put(uuid, new OfflineTestUser(uuid, user.wallet() + amount));
            userSaveCount++;
            return true;
        }

        @Override
        public void setUserWallet(@NotNull UUID uuid, double amount) {
            if (!Double.isFinite(amount) || amount < 0) {
                return;
            }
            users.put(uuid, new OfflineTestUser(uuid, amount));
            userSaveCount++;
        }

        @Override
        public void addOfflineTransaction(@NotNull UUID uuid, double delta) {
        }

        @Override
        public void clearOfflineTransaction(@NotNull UUID uuid) {
        }
    }
}
