package net.sabafly.emeraldbank.database;

import net.milkbowl.vault.economy.EconomyResponse;
import net.sabafly.emeraldbank.bank.Economy;
import net.sabafly.emeraldbank.bank.User;
import net.sabafly.emeraldbank.database.impl.H2;
import org.bukkit.OfflinePlayer;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.lang.reflect.Proxy;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;

import static org.junit.jupiter.api.Assertions.*;

class AtomicBalanceConcurrencyTest {

    private H2 database;
    private Economy economy;

    @BeforeEach
    void setUp() {
        String dbName = "emeraldbank_test_" + UUID.randomUUID().toString().replace("-", "");
        database = new H2("jdbc:h2:mem:" + dbName + ";MODE=MySQL;DB_CLOSE_DELAY=-1;LOCK_TIMEOUT=10000");
        database.setup();
        economy = new Economy(() -> database, () -> null, _ -> Optional.empty());
    }

    @AfterEach
    void tearDown() {
        if (database != null) {
            database.close();
        }
    }

    private static OfflinePlayer stubOfflinePlayer(UUID uuid) {
        return (OfflinePlayer) Proxy.newProxyInstance(
                OfflinePlayer.class.getClassLoader(),
                new Class<?>[]{OfflinePlayer.class},
                (proxy, method, args) -> switch (method.getName()) {
                    case "getUniqueId" -> uuid;
                    case "getName" -> "Player-" + uuid.toString().substring(0, 8);
                    case "isOnline" -> false;
                    case "getPlayer" -> null;
                    case "equals" -> proxy == args[0];
                    case "hashCode" -> uuid.hashCode();
                    case "toString" -> "StubOfflinePlayer{" + uuid + "}";
                    default -> throw new UnsupportedOperationException("Unexpected call: " + method.getName());
                }
        );
    }

    @Test
    void concurrentBaseBankWithdrawalsNeverOverdraw() throws Exception {
        String bankName = "shared_base_bank";
        assertTrue(database.createBank(bankName));
        assertTrue(database.depositBank(bankName, 100.0));

        int threads = 16;
        int attemptsPerThread = 20;
        double withdrawAmount = 10.0;
        CyclicBarrier barrier = new CyclicBarrier(threads);
        AtomicInteger successes = new AtomicInteger();

        try (ExecutorService executor = Executors.newFixedThreadPool(threads)) {
            List<Future<?>> futures = new ArrayList<>();
            for (int t = 0; t < threads; t++) {
                futures.add(executor.submit(() -> {
                    barrier.await();
                    for (int i = 0; i < attemptsPerThread; i++) {
                        if (database.withdrawBank(bankName, withdrawAmount)) {
                            successes.incrementAndGet();
                        }
                    }
                    return null;
                }));
            }
            for (Future<?> f : futures) {
                f.get();
            }
        }

        double finalBalance = database.getBank(bankName).orElseThrow().balance();
        assertEquals(10, successes.get(), "Exactly 10 withdrawals of 10 should succeed from balance 100");
        assertEquals(0.0, finalBalance, 1e-9, "Remaining balance must be exactly 0");
    }

    @Test
    void concurrentEconomyBankWithdrawalsReturnFailureAndConserveCurrency() throws Exception {
        UUID ownerUuid = UUID.randomUUID();
        OfflinePlayer owner = stubOfflinePlayer(ownerUuid);
        String bankName = "shared_econ_bank";
        assertTrue(economy.createBank(bankName, owner).transactionSuccess());
        assertTrue(economy.bankDeposit(bankName, 500.0).transactionSuccess());

        int threads = 16;
        int attemptsPerThread = 10;
        double withdrawAmount = 50.0;
        CyclicBarrier barrier = new CyclicBarrier(threads);
        AtomicInteger successes = new AtomicInteger();
        AtomicInteger failures = new AtomicInteger();
        AtomicLong totalWithdrawn = new AtomicLong();

        try (ExecutorService executor = Executors.newFixedThreadPool(threads)) {
            List<Future<?>> futures = new ArrayList<>();
            for (int t = 0; t < threads; t++) {
                futures.add(executor.submit(() -> {
                    barrier.await();
                    for (int i = 0; i < attemptsPerThread; i++) {
                        EconomyResponse resp = economy.bankWithdraw(bankName, withdrawAmount);
                        if (resp.transactionSuccess()) {
                            assertEquals(EconomyResponse.ResponseType.SUCCESS, resp.type);
                            assertEquals(withdrawAmount, resp.amount, 1e-9);
                            successes.incrementAndGet();
                            totalWithdrawn.addAndGet((long) resp.amount);
                        } else {
                            assertEquals(EconomyResponse.ResponseType.FAILURE, resp.type);
                            assertEquals(0.0, resp.amount, 1e-9);
                            failures.incrementAndGet();
                        }
                    }
                    return null;
                }));
            }
            for (Future<?> f : futures) {
                f.get();
            }
        }

        double finalBalance = economy.bankBalance(bankName).balance;
        assertEquals(10, successes.get());
        assertEquals(threads * attemptsPerThread - 10, failures.get());
        assertEquals(500L, totalWithdrawn.get());
        assertEquals(0.0, finalBalance, 1e-9);
    }

    @Test
    void concurrentEconomyBankDepositsAndWithdrawalsPreserveAllDeltas() throws Exception {
        OfflinePlayer owner = stubOfflinePlayer(UUID.randomUUID());
        String bankName = "mixed_bank";
        double initialBalance = 1000.0;
        assertTrue(economy.createBank(bankName, owner).transactionSuccess());
        assertTrue(economy.bankDeposit(bankName, initialBalance).transactionSuccess());

        int depositorThreads = 8;
        int withdrawerThreads = 8;
        int opsPerThread = 25;
        CyclicBarrier barrier = new CyclicBarrier(depositorThreads + withdrawerThreads);
        AtomicLong totalDeposited = new AtomicLong();
        AtomicLong totalWithdrawn = new AtomicLong();

        try (ExecutorService executor = Executors.newFixedThreadPool(depositorThreads + withdrawerThreads)) {
            List<Future<?>> futures = new ArrayList<>();
            for (int t = 0; t < depositorThreads; t++) {
                futures.add(executor.submit(() -> {
                    barrier.await();
                    for (int i = 0; i < opsPerThread; i++) {
                        EconomyResponse resp = economy.bankDeposit(bankName, 10.0);
                        assertTrue(resp.transactionSuccess());
                        totalDeposited.addAndGet((long) resp.amount);
                    }
                    return null;
                }));
            }
            for (int t = 0; t < withdrawerThreads; t++) {
                futures.add(executor.submit(() -> {
                    barrier.await();
                    for (int i = 0; i < opsPerThread; i++) {
                        EconomyResponse resp = economy.bankWithdraw(bankName, 15.0);
                        if (resp.transactionSuccess()) {
                            totalWithdrawn.addAndGet((long) resp.amount);
                        } else {
                            assertEquals(0.0, resp.amount, 1e-9);
                        }
                    }
                    return null;
                }));
            }
            for (Future<?> f : futures) {
                f.get();
            }
        }

        double finalBalance = economy.bankBalance(bankName).balance;
        assertEquals(depositorThreads * opsPerThread * 10L, totalDeposited.get());
        assertTrue(finalBalance >= 0.0, "Bank balance must never go negative");
        assertEquals(initialBalance + totalDeposited.get() - totalWithdrawn.get(), finalBalance, 1e-9,
                "Exact currency conservation must hold across concurrent deposits and withdrawals");
    }

    @Test
    void concurrentBaseWalletWithdrawalsNeverOverdraw() throws Exception {
        UUID userUuid = UUID.randomUUID();
        assertTrue(database.depositUserWallet(userUuid, 100.0));

        int threads = 16;
        int attemptsPerThread = 20;
        CyclicBarrier barrier = new CyclicBarrier(threads);
        AtomicInteger successes = new AtomicInteger();

        try (ExecutorService executor = Executors.newFixedThreadPool(threads)) {
            List<Future<?>> futures = new ArrayList<>();
            for (int t = 0; t < threads; t++) {
                futures.add(executor.submit(() -> {
                    barrier.await();
                    for (int i = 0; i < attemptsPerThread; i++) {
                        if (database.withdrawUserWallet(userUuid, 10.0)) {
                            successes.incrementAndGet();
                        }
                    }
                    return null;
                }));
            }
            for (Future<?> f : futures) {
                f.get();
            }
        }

        User user = database.getUser(userUuid);
        assertEquals(10, successes.get());
        assertEquals(0.0, user.wallet(), 1e-9);
    }

    @Test
    void concurrentEconomyWalletDepositsAndWithdrawalsConserveCurrency() throws Exception {
        UUID userUuid = UUID.randomUUID();
        OfflinePlayer player = stubOfflinePlayer(userUuid);
        double initialBalance = 500.0;
        assertTrue(economy.depositPlayer(player, initialBalance).transactionSuccess());

        int depositorThreads = 8;
        int withdrawerThreads = 8;
        int opsPerThread = 25;
        CyclicBarrier barrier = new CyclicBarrier(depositorThreads + withdrawerThreads);
        AtomicLong totalDeposited = new AtomicLong();
        AtomicLong totalWithdrawn = new AtomicLong();

        try (ExecutorService executor = Executors.newFixedThreadPool(depositorThreads + withdrawerThreads)) {
            List<Future<?>> futures = new ArrayList<>();
            for (int t = 0; t < depositorThreads; t++) {
                futures.add(executor.submit(() -> {
                    barrier.await();
                    for (int i = 0; i < opsPerThread; i++) {
                        EconomyResponse resp = economy.depositPlayer(player, 10.0);
                        assertTrue(resp.transactionSuccess());
                        totalDeposited.addAndGet((long) resp.amount);
                    }
                    return null;
                }));
            }
            for (int t = 0; t < withdrawerThreads; t++) {
                futures.add(executor.submit(() -> {
                    barrier.await();
                    for (int i = 0; i < opsPerThread; i++) {
                        EconomyResponse resp = economy.withdrawPlayer(player, 15.0);
                        if (resp.transactionSuccess()) {
                            totalWithdrawn.addAndGet((long) resp.amount);
                        } else {
                            assertEquals(0.0, resp.amount, 1e-9);
                        }
                    }
                    return null;
                }));
            }
            for (Future<?> f : futures) {
                f.get();
            }
        }

        User finalUser = database.getUser(userUuid);
        double expectedBalance = initialBalance + totalDeposited.get() - totalWithdrawn.get();
        assertTrue(finalUser.wallet() >= 0.0, "Wallet balance must never go negative");
        assertEquals(expectedBalance, finalUser.wallet(), 1e-9, "Wallet balance must reflect every delta");
        assertNotNull(finalUser.getOfflineTransaction());
        assertEquals(expectedBalance, finalUser.getOfflineTransaction(), 1e-9,
                "Offline transaction total must accurately reflect all offline deltas");
    }

    @Test
    void clearOfflineTransactionDoesNotOverwriteConcurrentDeposits() throws Exception {
        UUID userUuid = UUID.randomUUID();
        assertTrue(database.depositUserWallet(userUuid, 100.0, true));

        CyclicBarrier barrier = new CyclicBarrier(2);
        try (ExecutorService executor = Executors.newFixedThreadPool(2)) {
            Future<?> clearer = executor.submit(() -> {
                barrier.await();
                for (int i = 0; i < 50; i++) {
                    database.clearOfflineTransaction(userUuid);
                }
                return null;
            });
            Future<?> depositor = executor.submit(() -> {
                barrier.await();
                for (int i = 0; i < 50; i++) {
                    assertTrue(database.depositUserWallet(userUuid, 10.0));
                }
                return null;
            });
            clearer.get();
            depositor.get();
        }

        database.clearOfflineTransaction(userUuid);
        User user = database.getUser(userUuid);
        assertEquals(600.0, user.wallet(), 1e-9, "clearOfflineTransaction must never overwrite wallet balance");
        assertNull(user.getOfflineTransaction(), "offline_transaction must be cleared to NULL");
    }

    @Test
    void invalidInputsAndInsufficientFundsReturnFailure() {
        OfflinePlayer player = stubOfflinePlayer(UUID.randomUUID());
        assertTrue(economy.createBank("valid_bank", player).transactionSuccess());
        assertTrue(economy.bankDeposit("valid_bank", 50.0).transactionSuccess());

        EconomyResponse overdraw = economy.bankWithdraw("valid_bank", 100.0);
        assertEquals(EconomyResponse.ResponseType.FAILURE, overdraw.type);
        assertEquals(0.0, overdraw.amount, 1e-9);
        assertEquals(50.0, overdraw.balance, 1e-9);

        assertEquals(EconomyResponse.ResponseType.FAILURE, economy.bankWithdraw("missing_bank", 10.0).type);
        assertEquals(EconomyResponse.ResponseType.FAILURE, economy.bankDeposit("missing_bank", 10.0).type);
        assertEquals(EconomyResponse.ResponseType.FAILURE, economy.bankWithdraw("valid_bank", -5.0).type);
        assertEquals(EconomyResponse.ResponseType.FAILURE, economy.bankDeposit("valid_bank", -5.0).type);
        assertEquals(EconomyResponse.ResponseType.FAILURE, economy.withdrawPlayer(player, -5.0).type);
        assertEquals(EconomyResponse.ResponseType.FAILURE, economy.depositPlayer(player, -5.0).type);
        assertEquals(50.0, economy.bankBalance("valid_bank").balance, 1e-9);
    }

    @Test
    void bankTransferCompensatesWhenDestinationFails() {
        OfflinePlayer owner = stubOfflinePlayer(UUID.randomUUID());
        assertTrue(economy.createBank("source_bank", owner).transactionSuccess());
        assertTrue(economy.bankDeposit("source_bank", 200.0).transactionSuccess());

        EconomyResponse withdraw = economy.bankWithdraw("source_bank", 150.0);
        assertTrue(withdraw.transactionSuccess());

        EconomyResponse deposit = economy.bankDeposit("nonexistent_bank", withdraw.amount);
        assertFalse(deposit.transactionSuccess());
        // Compensate
        assertTrue(economy.bankDeposit("source_bank", withdraw.amount).transactionSuccess());

        assertEquals(200.0, economy.bankBalance("source_bank").balance, 1e-9);
    }
}
