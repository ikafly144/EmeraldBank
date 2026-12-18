package net.sabafly.emeraldbank;

import com.mojang.brigadier.CommandDispatcher;
import com.mojang.brigadier.exceptions.CommandSyntaxException;
import io.papermc.paper.command.brigadier.CommandSourceStack;
import io.papermc.paper.threadedregions.scheduler.AsyncScheduler;
import io.papermc.paper.threadedregions.scheduler.EntityScheduler;
import io.papermc.paper.threadedregions.scheduler.ScheduledTask;
import net.sabafly.emeraldbank.bank.User;
import net.sabafly.emeraldbank.commands.PayCommand;
import net.sabafly.emeraldbank.configuration.Settings;
import net.sabafly.emeraldbank.database.Database;
import net.sabafly.emeraldbank.database.impl.Base;
import net.sabafly.emeraldbank.database.impl.H2;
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
