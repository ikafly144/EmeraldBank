package net.sabafly.emeraldbank;

import com.mojang.brigadier.CommandDispatcher;
import com.mojang.brigadier.exceptions.CommandSyntaxException;
import io.papermc.paper.command.brigadier.CommandSourceStack;
import io.papermc.paper.threadedregions.scheduler.AsyncScheduler;
import io.papermc.paper.threadedregions.scheduler.EntityScheduler;
import io.papermc.paper.threadedregions.scheduler.ScheduledTask;
import net.sabafly.emeraldbank.bank.Economy;
import net.sabafly.emeraldbank.bank.User;
import net.sabafly.emeraldbank.commands.PayCommand;
import net.sabafly.emeraldbank.configuration.Settings;
import net.sabafly.emeraldbank.database.Database;
import net.sabafly.emeraldbank.database.impl.Base;
import net.sabafly.emeraldbank.database.impl.H2;
import net.sabafly.emeraldbank.placeholder.EmeraldBankPlaceholderExpansion;
import net.sabafly.emeraldbank.placeholder.PlaceholderCache;
import org.bukkit.Bukkit;
import org.bukkit.OfflinePlayer;
import org.bukkit.entity.Player;
import org.bukkit.event.player.PlayerJoinEvent;
import org.bukkit.plugin.Plugin;
import org.h2.jdbc.JdbcConnection;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.mockito.MockedStatic;

import java.nio.file.Path;
import java.sql.Connection;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.List;
import java.util.Properties;
import java.util.UUID;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Consumer;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.*;

@Tag("performance")
class PerformanceBenchmarkTest {

    @Test
    void benchmarkPayUncachedJoin50AndConcurrentH2(@TempDir Path tempDir) throws Exception {
        // 1. /pay <uncached_name> main-thread duration: before (2x blocking Mojang HTTP) vs after (1x cached lookup)
        long simulatedHttpDelayMs = 25;
        long beforePayNanos = measureBeforePayUncached(simulatedHttpDelayMs);
        long afterPayNanos = measureAfterPayUncached();

        double beforePayMs = beforePayNanos / 1_000_000.0;
        double afterPayMs = afterPayNanos / 1_000_000.0;
        assertTrue(afterPayMs < beforePayMs / 5.0,
                "Expected /pay <uncached> main-thread time to drop sharply: before=" + beforePayMs + "ms, after=" + afterPayMs + "ms");

        // 2. PlayerJoinEvent across 50 joins: before (3 sync DB round-trips/join) vs after (0 sync DB calls, 1 async read, 0 async writes)
        long simulatedDbDelayMs = 2;
        int joinCount = 50;
        long beforeJoinNanos = measureBeforeJoin50(joinCount, simulatedDbDelayMs);
        JoinAfterResult afterJoin = measureAfterJoin50(joinCount, simulatedDbDelayMs);

        double beforeJoinMs = beforeJoinNanos / 1_000_000.0;
        double afterJoinMs = afterJoin.mainThreadNanos / 1_000_000.0;
        assertEquals(0, afterJoin.mainThreadDbCalls);
        assertEquals(joinCount, afterJoin.asyncReads);
        assertEquals(0, afterJoin.asyncWrites);
        assertTrue(afterJoinMs < beforeJoinMs / 5.0,
                "Expected 50-join main-thread time to drop sharply: before=" + beforeJoinMs + "ms, after=" + afterJoinMs + "ms");

        // 3. 8 concurrent threads querying H2: before (single shared H2Connection) vs after (pooled HikariDataSource)
        int threads = 8;
        int queriesPerThread = 250;
        long beforeH2Nanos = measureLegacySingleConnectionH2(tempDir.resolve("legacy"), threads, queriesPerThread);
        long afterH2Nanos = measurePooledH2(tempDir.resolve("pooled"), threads, queriesPerThread);

        double beforeH2Ms = beforeH2Nanos / 1_000_000.0;
        double afterH2Ms = afterH2Nanos / 1_000_000.0;
        double totalQueries = threads * queriesPerThread;
        double beforeQps = totalQueries / (beforeH2Nanos / 1_000_000_000.0);
        double afterQps = totalQueries / (afterH2Nanos / 1_000_000_000.0);

        System.out.printf("BENCHMARK /pay <uncached_name> (main-thread): before=%.2f ms, after=%.2f ms (%.1fx faster)%n",
                beforePayMs, afterPayMs, beforePayMs / Math.max(afterPayMs, 0.001));
        System.out.printf("BENCHMARK PlayerJoinEvent x%d (main-thread): before=%.2f ms (150 sync DB calls), after=%.2f ms (0 sync DB calls, %d async reads, %d async writes, %.1fx faster)%n",
                joinCount, beforeJoinMs, afterJoinMs, afterJoin.asyncReads, afterJoin.asyncWrites, beforeJoinMs / Math.max(afterJoinMs, 0.001));
        System.out.printf("BENCHMARK H2 %d threads x %d queries: before=%.2f ms (%.0f q/s), after=%.2f ms (%.0f q/s, %.2fx throughput)%n",
                threads, queriesPerThread, beforeH2Ms, beforeQps, afterH2Ms, afterQps, afterQps / Math.max(beforeQps, 1.0));
    }

    @Test
    void benchmarkPlaceholderExpansion50PlayersAndTop10() throws Exception {
        int playerCount = 50;
        int leaderboardRanks = 10;
        long simulatedDbDelayMs = 2;

        // Before: 50 players * (balance + wallet = 2 sync SQL calls) + 10 ranks * (top_i + top_i_balance = 2 sync getUserTop calls) = 120 sync SQL calls
        long beforeNanos = measureBeforePlaceholders(playerCount, leaderboardRanks, simulatedDbDelayMs);
        PlaceholderAfterResult after = measureAfterPlaceholders(playerCount, leaderboardRanks, simulatedDbDelayMs);

        double beforeMs = beforeNanos / 1_000_000.0;
        double afterColdMs = after.coldMainThreadNanos / 1_000_000.0;
        double afterWarmMs = after.warmMainThreadNanos / 1_000_000.0;

        assertEquals(0, after.mainThreadDbCalls, "Placeholder evaluation must make zero main-thread SQL calls");
        assertEquals(0, after.asyncGetUserTopCalls, "Legacy per-rank getUserTop must never be called");
        assertEquals(1, after.asyncGetTopUsersCalls, "Leaderboard must load in one batched async getTopUsers query");
        assertEquals(playerCount, after.asyncGetUserCalls, "Each player wallet must be loaded once asynchronously");
        assertTrue(afterColdMs < beforeMs / 5.0,
                "Expected cold placeholder main-thread time to drop sharply: before=" + beforeMs + "ms, afterCold=" + afterColdMs + "ms");
        assertTrue(afterWarmMs < beforeMs / 10.0,
                "Expected warm placeholder main-thread time to drop sharply: before=" + beforeMs + "ms, afterWarm=" + afterWarmMs + "ms");

        System.out.printf(
                "BENCHMARK PlaceholderAPI (%d players + top %d): before=%.2f ms (120 sync SQL calls, 20 getUserTop), afterCold=%.2f ms, afterWarm=%.2f ms (0 sync SQL calls, %d async getUser, %d batched getTopUsers, %.1fx faster)%n",
                playerCount, leaderboardRanks, beforeMs, afterColdMs, afterWarmMs,
                after.asyncGetUserCalls, after.asyncGetTopUsersCalls, beforeMs / Math.max(afterWarmMs, 0.001));
    }

    private long measureBeforePlaceholders(int playerCount, int leaderboardRanks, long simulatedDbDelayMs) {
        long start = System.nanoTime();
        // Legacy expansion ran synchronous getUser for balance & wallet per player, plus 20 synchronous getUserTop queries for top 1..10
        int totalSyncQueries = playerCount * 2 + leaderboardRanks * 2;
        for (int i = 0; i < totalSyncQueries; i++) {
            sleepUninterruptibly(simulatedDbDelayMs);
        }
        return System.nanoTime() - start;
    }

    private record PlaceholderAfterResult(
            long coldMainThreadNanos,
            long warmMainThreadNanos,
            int mainThreadDbCalls,
            int asyncGetUserCalls,
            int asyncGetTopUsersCalls,
            int asyncGetUserTopCalls
    ) {}

    private PlaceholderAfterResult measureAfterPlaceholders(int playerCount, int leaderboardRanks, long simulatedDbDelayMs) throws Exception {
        Thread mainThread = Thread.currentThread();
        AtomicInteger mainThreadDbCalls = new AtomicInteger();
        AtomicInteger asyncGetUserCalls = new AtomicInteger();
        AtomicInteger asyncGetTopUsersCalls = new AtomicInteger();
        AtomicInteger asyncGetUserTopCalls = new AtomicInteger();

        List<User> topUsers = new ArrayList<>(leaderboardRanks);
        for (int i = 1; i <= leaderboardRanks; i++) {
            final String name = "TopPlayer" + i;
            final int bal = 1000 - i * 10;
            topUsers.add(new User(UUID.randomUUID(), bal, false, null) {
                @Override
                public String getName() {
                    return name;
                }

                @Override
                public int balance() {
                    return bal;
                }
            });
        }

        Database mockDb = mock(Database.class);
        when(mockDb.getUser(any(UUID.class))).thenAnswer(inv -> {
            if (Thread.currentThread() == mainThread) {
                mainThreadDbCalls.incrementAndGet();
            } else {
                asyncGetUserCalls.incrementAndGet();
            }
            sleepUninterruptibly(simulatedDbDelayMs);
            return new User(inv.getArgument(0), 100.0, false, null);
        });
        when(mockDb.getTopUsers(anyInt(), anyInt())).thenAnswer(inv -> {
            if (Thread.currentThread() == mainThread) {
                mainThreadDbCalls.incrementAndGet();
            } else {
                asyncGetTopUsersCalls.incrementAndGet();
            }
            sleepUninterruptibly(simulatedDbDelayMs);
            return topUsers;
        });
        when(mockDb.getUserTop(anyInt())).thenAnswer(inv -> {
            if (Thread.currentThread() == mainThread) {
                mainThreadDbCalls.incrementAndGet();
            } else {
                asyncGetUserTopCalls.incrementAndGet();
            }
            sleepUninterruptibly(simulatedDbDelayMs);
            return topUsers.getFirst();
        });

        Economy stubEconomy = new Economy(() -> mockDb, PerformanceBenchmarkTest::testSettings, _ -> java.util.Optional.empty()) {
            @Override
            public String format(double amount) {
                return ((int) amount) + " Emeralds";
            }
        };

        List<Player> players = new ArrayList<>(playerCount);
        for (int i = 0; i < playerCount; i++) {
            Player player = mock(Player.class, withSettings().stubOnly());
            when(player.getUniqueId()).thenReturn(UUID.randomUUID());
            players.add(player);
        }

        ExecutorService asyncPool = Executors.newFixedThreadPool(4);
        CountDownLatch asyncCompleted = new CountDownLatch(playerCount + 1);
        EmeraldBank plugin = mock(EmeraldBank.class, withSettings().stubOnly());

        PlaceholderCache cache = new PlaceholderCache(
                () -> mockDb,
                task -> asyncPool.submit(() -> {
                    try {
                        task.run();
                    } finally {
                        asyncCompleted.countDown();
                    }
                }),
                java.time.Duration.ofSeconds(10),
                System::nanoTime,
                mock(org.slf4j.Logger.class, withSettings().stubOnly()),
                2048,
                512
        );
        EmeraldBankPlaceholderExpansion expansion = new EmeraldBankPlaceholderExpansion(
                plugin,
                cache,
                () -> stubEconomy,
                _ -> 12
        );

        try {
            // Warm up JVM dispatch before timing main-thread placeholder evaluation
            assertNotNull(stubEconomy.format(0));
            assertNotNull(players.getFirst().getUniqueId());
            assertNotNull(topUsers.getFirst().getName());
            topUsers.getFirst().balance();

            // Cold pass: all 50 players (balance + wallet) and 10 leaderboard ranks (name + balance)
            long coldStart = System.nanoTime();
            for (Player player : players) {
                assertNotNull(expansion.onRequest(player, "balance"));
                assertNotNull(expansion.onRequest(player, "wallet"));
            }
            for (int rank = 1; rank <= leaderboardRanks; rank++) {
                assertNotNull(expansion.onRequest(null, "top_" + rank));
                assertNotNull(expansion.onRequest(null, "top_" + rank + "_balance"));
            }
            long coldNanos = System.nanoTime() - coldStart;

            assertTrue(asyncCompleted.await(30, TimeUnit.SECONDS), "All async placeholder refreshes should complete");

            // Warm pass: served entirely from in-memory TTL cache
            long warmStart = System.nanoTime();
            for (Player player : players) {
                assertEquals("112 Emeralds", expansion.onRequest(player, "balance"));
                assertEquals("100 Emeralds", expansion.onRequest(player, "wallet"));
            }
            for (int rank = 1; rank <= leaderboardRanks; rank++) {
                assertEquals("TopPlayer" + rank, expansion.onRequest(null, "top_" + rank));
                assertEquals((1000 - rank * 10) + " Emeralds", expansion.onRequest(null, "top_" + rank + "_balance"));
            }
            long warmNanos = System.nanoTime() - warmStart;

            asyncPool.shutdown();
            assertTrue(asyncPool.awaitTermination(10, TimeUnit.SECONDS));

            return new PlaceholderAfterResult(
                    coldNanos,
                    warmNanos,
                    mainThreadDbCalls.get(),
                    asyncGetUserCalls.get(),
                    asyncGetTopUsersCalls.get(),
                    asyncGetUserTopCalls.get()
            );
        } finally {
            cache.close();
            asyncPool.shutdownNow();
        }
    }

    private long measureBeforePayUncached(long simulatedHttpDelayMs) {
        long start = System.nanoTime();
        // Legacy PayCommand called Bukkit.getOfflinePlayer(target) twice synchronously
        sleepUninterruptibly(simulatedHttpDelayMs);
        sleepUninterruptibly(simulatedHttpDelayMs);
        return System.nanoTime() - start;
    }

    private static Settings testSettings() {
        Settings settings = mock(Settings.class);
        settings.messages = new Settings.Messages();
        return settings;
    }

    private long measureAfterPayUncached() {
        Database mockDb = mock(Database.class);
        Settings settings = testSettings();
        Player sender = mock(Player.class);
        when(sender.hasPermission("emeraldbank.pay")).thenReturn(true);

        CommandSourceStack source = mock(CommandSourceStack.class);
        when(source.getSender()).thenReturn(sender);
        when(source.getExecutor()).thenReturn(sender);

        CommandDispatcher<CommandSourceStack> dispatcher = new CommandDispatcher<>();
        dispatcher.getRoot().addChild(PayCommand.command());

        try (MockedStatic<Bukkit> bukkit = mockStatic(Bukkit.class);
             MockedStatic<EmeraldBank> pluginStatic = mockStatic(EmeraldBank.class)) {
            pluginStatic.when(EmeraldBank::database).thenReturn(mockDb);
            pluginStatic.when(EmeraldBank::config).thenReturn(settings);
            bukkit.when(() -> Bukkit.getOfflinePlayerIfCached("UncachedTarget")).thenReturn(null);
            bukkit.when(() -> Bukkit.getOfflinePlayer(anyString()))
                    .thenThrow(new AssertionError("Blocking lookup invoked"));

            // Warm up JVM classloading (e.g. Brigadier/NMS/MiniMessage) before timing handler duration
            assertThrows(CommandSyntaxException.class, () -> dispatcher.execute("pay WarmupTarget 10", source));

            long start = System.nanoTime();
            assertThrows(CommandSyntaxException.class, () -> dispatcher.execute("pay UncachedTarget 10", source));
            return System.nanoTime() - start;
        }
    }

    private long measureBeforeJoin50(int joins, long simulatedDbDelayMs) {
        long start = System.nanoTime();
        // Legacy onPlayerJoin ran 3 synchronous DB calls per join (discarded getUser + getUser + unconditional saveUser)
        for (int i = 0; i < joins; i++) {
            sleepUninterruptibly(simulatedDbDelayMs);
            sleepUninterruptibly(simulatedDbDelayMs);
            sleepUninterruptibly(simulatedDbDelayMs);
        }
        return System.nanoTime() - start;
    }

    private record JoinAfterResult(long mainThreadNanos, int mainThreadDbCalls, int asyncReads, int asyncWrites) {}

    private JoinAfterResult measureAfterJoin50(int joins, long simulatedDbDelayMs) throws Exception {
        Thread mainThread = Thread.currentThread();
        AtomicInteger mainThreadDbCalls = new AtomicInteger();
        AtomicInteger asyncReads = new AtomicInteger();
        AtomicInteger asyncWrites = new AtomicInteger();

        Database mockDb = mock(Database.class);
        when(mockDb.getUser(any(UUID.class))).thenAnswer(inv -> {
            if (Thread.currentThread() == mainThread) {
                mainThreadDbCalls.incrementAndGet();
            } else {
                asyncReads.incrementAndGet();
            }
            sleepUninterruptibly(simulatedDbDelayMs);
            return new User(inv.getArgument(0), 10.0, false, 0.0);
        });
        doAnswer(inv -> {
            if (Thread.currentThread() == mainThread) {
                mainThreadDbCalls.incrementAndGet();
            } else {
                asyncWrites.incrementAndGet();
            }
            sleepUninterruptibly(simulatedDbDelayMs);
            return null;
        }).when(mockDb).saveUser(any(User.class));

        ExecutorService asyncPool = Executors.newFixedThreadPool(4);
        CountDownLatch completedEntityTasks = new CountDownLatch(joins);

        ScheduledTask dummyTask = mock(ScheduledTask.class);
        AsyncScheduler asyncScheduler = mock(AsyncScheduler.class);
        Settings settings = testSettings();
        when(asyncScheduler.runNow(any(Plugin.class), any())).thenAnswer(inv -> {
            Consumer<ScheduledTask> task = inv.getArgument(1);
            asyncPool.submit(() -> {
                try (MockedStatic<EmeraldBank> workerPluginStatic = mockStatic(EmeraldBank.class)) {
                    workerPluginStatic.when(EmeraldBank::database).thenReturn(mockDb);
                    workerPluginStatic.when(EmeraldBank::config).thenReturn(settings);
                    task.accept(dummyTask);
                }
            });
            return dummyTask;
        });

        EmeraldBank plugin = mock(EmeraldBank.class);
        doCallRealMethod().when(plugin).onPlayerJoin(any(PlayerJoinEvent.class));
        when(plugin.getSLF4JLogger()).thenReturn(mock(org.slf4j.Logger.class));

        List<PlayerJoinEvent> events = new ArrayList<>(joins);
        for (int i = 0; i < joins; i++) {
            Player player = mock(Player.class);
            EntityScheduler entityScheduler = mock(EntityScheduler.class);
            when(player.getUniqueId()).thenReturn(UUID.randomUUID());
            when(player.isOnline()).thenReturn(true);
            when(player.getScheduler()).thenReturn(entityScheduler);
            when(entityScheduler.run(any(Plugin.class), any(), any())).thenAnswer(inv -> {
                Consumer<ScheduledTask> task = inv.getArgument(1);
                task.accept(dummyTask);
                completedEntityTasks.countDown();
                return dummyTask;
            });
            PlayerJoinEvent event = mock(PlayerJoinEvent.class);
            when(event.getPlayer()).thenReturn(player);
            events.add(event);
        }

        try (MockedStatic<Bukkit> bukkit = mockStatic(Bukkit.class);
             MockedStatic<EmeraldBank> pluginStatic = mockStatic(EmeraldBank.class)) {
            bukkit.when(Bukkit::getAsyncScheduler).thenReturn(asyncScheduler);
            pluginStatic.when(EmeraldBank::database).thenReturn(mockDb);
            pluginStatic.when(EmeraldBank::config).thenReturn(settings);

            long start = System.nanoTime();
            for (PlayerJoinEvent event : events) {
                plugin.onPlayerJoin(event);
            }
            long mainThreadNanos = System.nanoTime() - start;

            assertTrue(completedEntityTasks.await(30, TimeUnit.SECONDS), "All async join tasks should complete");
            asyncPool.shutdown();
            assertTrue(asyncPool.awaitTermination(10, TimeUnit.SECONDS));

            return new JoinAfterResult(mainThreadNanos, mainThreadDbCalls.get(), asyncReads.get(), asyncWrites.get());
        } finally {
            asyncPool.shutdownNow();
        }
    }

    private long measureLegacySingleConnectionH2(Path dbDir, int threads, int queriesPerThread) throws Exception {
        LegacySingleConnectionH2 legacy = new LegacySingleConnectionH2("jdbc:h2:" + dbDir.resolve("data").toAbsolutePath() + ";mode=MySQL");
        legacy.setup();
        try {
            return runConcurrentH2Workload(legacy, threads, queriesPerThread);
        } finally {
            legacy.close();
        }
    }

    private long measurePooledH2(Path dbDir, int threads, int queriesPerThread) throws Exception {
        H2 pooled = new H2("jdbc:h2:" + dbDir.resolve("data").toAbsolutePath() + ";mode=MySQL");
        pooled.setup();
        try {
            return runConcurrentH2Workload(pooled, threads, queriesPerThread);
        } finally {
            pooled.close();
        }
    }

    private long runConcurrentH2Workload(Base db, int threads, int queriesPerThread) throws Exception {
        List<UUID> uuids = new ArrayList<>();
        for (int i = 0; i < 64; i++) {
            UUID id = UUID.randomUUID();
            uuids.add(id);
            db.saveUser(new User(id, i * 10.0, false, null));
        }

        try (ExecutorService executor = Executors.newFixedThreadPool(threads)) {
            CountDownLatch ready = new CountDownLatch(threads);
            CountDownLatch start = new CountDownLatch(1);
            List<Future<?>> futures = new ArrayList<>();
            for (int t = 0; t < threads; t++) {
                final int threadIdx = t;
                futures.add(executor.submit(() -> {
                    ready.countDown();
                    try {
                        start.await();
                    } catch (InterruptedException e) {
                        Thread.currentThread().interrupt();
                        return;
                    }
                    for (int i = 0; i < queriesPerThread; i++) {
                        UUID id = uuids.get((threadIdx * 7 + i) % uuids.size());
                        db.getUser(id);
                    }
                }));
            }
            ready.await();
            long begin = System.nanoTime();
            start.countDown();
            for (Future<?> f : futures) {
                f.get(60, TimeUnit.SECONDS);
            }
            return System.nanoTime() - begin;
        }
    }

    private static void sleepUninterruptibly(long millis) {
        try {
            Thread.sleep(millis);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }

    private static class LegacySingleConnectionH2 extends Base {
        private final String jdbcUrl;
        private NonClosingH2Connection connection;

        LegacySingleConnectionH2(String jdbcUrl) {
            this.jdbcUrl = jdbcUrl;
        }

        @Override
        public Connection getConnection() {
            return connection;
        }

        @Override
        public void setup() {
            try {
                connection = new NonClosingH2Connection(jdbcUrl, new Properties(), "", null, false);
                connection.setAutoCommit(true);
            } catch (Exception e) {
                throw new RuntimeException(e);
            }
            super.setup();
        }

        @Override
        public void close() {
            try {
                if (connection != null) {
                    connection.realClose();
                }
            } catch (SQLException e) {
                throw new RuntimeException(e);
            }
        }

        private static class NonClosingH2Connection extends JdbcConnection {
            NonClosingH2Connection(String url, Properties info, String user, Object password, boolean forbidCreation) throws SQLException {
                super(url, info, user, password, forbidCreation);
            }

            @Override
            public synchronized void close() {
            }

            public synchronized void realClose() throws SQLException {
                super.close();
            }
        }
    }
}
