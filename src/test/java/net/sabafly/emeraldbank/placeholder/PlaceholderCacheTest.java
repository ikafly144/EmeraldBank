package net.sabafly.emeraldbank.placeholder;

import io.papermc.paper.plugin.configuration.PluginMeta;
import io.papermc.paper.threadedregions.scheduler.AsyncScheduler;
import io.papermc.paper.threadedregions.scheduler.ScheduledTask;
import net.kyori.adventure.text.logger.slf4j.ComponentLogger;
import net.sabafly.emeraldbank.EmeraldBank;
import net.sabafly.emeraldbank.bank.Bank;
import net.sabafly.emeraldbank.bank.Economy;
import net.sabafly.emeraldbank.bank.User;
import net.sabafly.emeraldbank.database.Database;
import org.bukkit.Bukkit;
import org.bukkit.OfflinePlayer;
import org.bukkit.Server;
import org.bukkit.plugin.Plugin;
import org.junit.jupiter.api.Test;
import org.mockito.InOrder;
import org.mockito.MockedStatic;
import org.slf4j.Logger;

import java.lang.reflect.Field;
import java.time.Duration;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.Queue;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.Consumer;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

class PlaceholderCacheTest {

    private static Economy mockFormattingEconomy() {
        Economy economy = mock(Economy.class);
        when(economy.format(anyDouble())).thenAnswer(inv -> ((int) (double) inv.getArgument(0)) + " Emeralds");
        return economy;
    }

    private static User mockUser(UUID uuid, String name, double wallet, int balance) {
        User user = mock(User.class);
        when(user.getUuid()).thenReturn(uuid);
        when(user.getName()).thenReturn(name);
        when(user.wallet()).thenReturn(wallet);
        when(user.balance()).thenReturn(balance);
        return user;
    }

    @Test
    void allPlaceholdersExecuteZeroSyncDbCallsAndServeColdFallbacksThenCachedValues() {
        EmeraldBank plugin = mock(EmeraldBank.class);
        Server server = mock(Server.class);
        when(plugin.getServer()).thenReturn(server);

        Database db = mock(Database.class);
        Economy economy = mockFormattingEconomy();
        Logger logger = mock(Logger.class);
        Queue<Runnable> asyncQueue = new ArrayDeque<>();
        AtomicLong clock = new AtomicLong(1_000L);

        UUID selfId = UUID.randomUUID();
        OfflinePlayer selfPlayer = mock(OfflinePlayer.class);
        when(selfPlayer.getUniqueId()).thenReturn(selfId);

        UUID aliceId = UUID.randomUUID();
        OfflinePlayer alice = mock(OfflinePlayer.class);
        when(alice.getUniqueId()).thenReturn(aliceId);
        when(server.getOfflinePlayerIfCached("Alice")).thenReturn(alice);

        AtomicInteger selfInventory = new AtomicInteger(15);
        AtomicInteger aliceInventory = new AtomicInteger(20);

        when(db.getUser(selfId)).thenReturn(new User(selfId, 40.0, false, null));
        when(db.getUser(aliceId)).thenReturn(new User(aliceId, 100.0, false, null));

        User top1 = mockUser(UUID.randomUUID(), "RichPlayer", 500.0, 525);
        User top2 = mockUser(UUID.randomUUID(), "SecondPlayer", 300.0, 310);
        when(db.getTopUsers(0, PlaceholderCache.DEFAULT_LEADERBOARD_LIMIT)).thenReturn(List.of(top1, top2));

        User owner = mockUser(UUID.randomUUID(), "BankOwner", 10.0, 10);
        User member = mockUser(UUID.randomUUID(), "BankMember", 5.0, 5);
        when(db.getBank("vault")).thenReturn(Optional.of(new Bank("vault", 750.0)));
        when(db.getBankMembers("vault")).thenReturn(List.of(
                new Database.BankMember(owner, true),
                new Database.BankMember(member, false)
        ));
        when(db.getBanks()).thenReturn(List.of(new Bank("vault", 750.0), new Bank("guild", 200.0)));

        PlaceholderCache cache = new PlaceholderCache(
                () -> db,
                asyncQueue::add,
                Duration.ofSeconds(5),
                clock::get,
                logger,
                64,
                64
        );
        EmeraldBankPlaceholderExpansion expansion = new EmeraldBankPlaceholderExpansion(
                plugin,
                cache,
                () -> economy,
                p -> p == selfPlayer ? selfInventory.get() : (p == alice ? aliceInventory.get() : 0)
        );

        // Cold misses: zero synchronous DB calls, safe fallbacks + live inventory for balance
        assertEquals("15 Emeralds", expansion.onRequest(selfPlayer, "balance"));
        assertEquals("0 Emeralds", expansion.onRequest(selfPlayer, "wallet"));
        assertEquals("20 Emeralds", expansion.onRequest(null, "balance_Alice"));
        assertEquals("0 Emeralds", expansion.onRequest(null, "wallet_Alice"));
        assertEquals("", expansion.onRequest(null, "top_1"));
        assertEquals("0 Emeralds", expansion.onRequest(null, "top_1_balance"));
        assertEquals("0 Emeralds", expansion.onRequest(null, "bank_balance_vault"));
        assertEquals("", expansion.onRequest(null, "bank_owner_vault"));
        assertEquals("", expansion.onRequest(null, "bank_members_vault"));
        assertEquals("", expansion.onRequest(null, "bank_list"));

        verifyNoInteractions(db);
        // 2 wallets (deduplicated between balance & wallet) + 1 leaderboard + 1 bank (deduplicated across 3 bank_* queries) + 1 bank list
        assertEquals(5, asyncQueue.size());

        // Drain async tasks
        while (!asyncQueue.isEmpty()) {
            asyncQueue.poll().run();
        }

        // Warm hits: return real cached values and zero additional async tasks
        assertEquals("55 Emeralds", expansion.onRequest(selfPlayer, "balance"));
        assertEquals("40 Emeralds", expansion.onRequest(selfPlayer, "wallet"));
        assertEquals("120 Emeralds", expansion.onRequest(null, "balance_Alice"));
        assertEquals("100 Emeralds", expansion.onRequest(null, "wallet_Alice"));
        assertEquals("RichPlayer", expansion.onRequest(null, "top_1"));
        assertEquals("525 Emeralds", expansion.onRequest(null, "top_1_balance"));
        assertEquals("SecondPlayer", expansion.onRequest(null, "top_2"));
        assertEquals("310 Emeralds", expansion.onRequest(null, "top_2_balance"));
        assertEquals("", expansion.onRequest(null, "top_3"));
        assertEquals("", expansion.onRequest(null, "top_3_balance"));
        assertEquals("750 Emeralds", expansion.onRequest(null, "bank_balance_vault"));
        assertEquals("BankOwner", expansion.onRequest(null, "bank_owner_vault"));
        assertEquals("BankOwner, BankMember", expansion.onRequest(null, "bank_members_vault"));
        assertEquals("vault, guild", expansion.onRequest(null, "bank_list"));

        // Live inventory updates are reflected immediately on calling thread without DB refresh
        selfInventory.set(25);
        assertEquals("65 Emeralds", expansion.onRequest(selfPlayer, "balance"));

        assertTrue(asyncQueue.isEmpty());
        verify(db, times(1)).getUser(selfId);
        verify(db, times(1)).getUser(aliceId);
        verify(db, times(1)).getTopUsers(0, PlaceholderCache.DEFAULT_LEADERBOARD_LIMIT);
        verify(db, never()).getUserTop(anyInt());
        verify(db, times(1)).getBank("vault");
        verify(db, times(1)).getBankMembers("vault");
        verify(db, never()).getOwners(anyString());
        verify(db, never()).getMembers(anyString());
        verify(db, times(1)).getBanks();
        verifyNoInteractions(logger);
    }

    @Test
    void leaderboardBatchesTop10IntoSingleQueryAndExpandsLimitWhenHigherRankRequested() {
        EmeraldBank plugin = mock(EmeraldBank.class);
        Database db = mock(Database.class);
        Economy economy = mockFormattingEconomy();
        Logger logger = mock(Logger.class);
        Queue<Runnable> asyncQueue = new ArrayDeque<>();
        AtomicLong clock = new AtomicLong(1_000L);

        List<User> top10 = new ArrayList<>();
        for (int i = 1; i <= 10; i++) {
            top10.add(mockUser(UUID.randomUUID(), "Player" + i, 1000 - i * 10, 1000 - i * 10));
        }
        List<User> top15 = new ArrayList<>(top10);
        for (int i = 11; i <= 15; i++) {
            top15.add(mockUser(UUID.randomUUID(), "Player" + i, 1000 - i * 10, 1000 - i * 10));
        }
        when(db.getTopUsers(0, 10)).thenReturn(top10);
        when(db.getTopUsers(0, 15)).thenReturn(top15);

        PlaceholderCache cache = new PlaceholderCache(
                () -> db,
                asyncQueue::add,
                Duration.ofSeconds(10),
                clock::get,
                logger,
                64,
                64
        );
        EmeraldBankPlaceholderExpansion expansion = new EmeraldBankPlaceholderExpansion(
                plugin,
                cache,
                () -> economy,
                _ -> 0
        );

        // Request all 20 top_1..10 placeholders on cold cache
        for (int rank = 1; rank <= 10; rank++) {
            assertEquals("", expansion.onRequest(null, "top_" + rank));
            assertEquals("0 Emeralds", expansion.onRequest(null, "top_" + rank + "_balance"));
        }
        assertEquals(1, asyncQueue.size(), "All 20 cold top_* requests must coalesce into 1 async query");

        asyncQueue.poll().run();
        verify(db, times(1)).getTopUsers(0, 10);
        verify(db, never()).getUserTop(anyInt());

        for (int rank = 1; rank <= 10; rank++) {
            assertEquals("Player" + rank, expansion.onRequest(null, "top_" + rank));
            assertEquals((1000 - rank * 10) + " Emeralds", expansion.onRequest(null, "top_" + rank + "_balance"));
        }
        assertTrue(asyncQueue.isEmpty());

        // Requesting rank 15 when 10/10 were returned triggers an expanded batched refresh
        assertEquals("", expansion.onRequest(null, "top_15"));
        assertEquals(1, asyncQueue.size());
        asyncQueue.poll().run();
        verify(db, times(1)).getTopUsers(0, 15);
        assertEquals("Player15", expansion.onRequest(null, "top_15"));
    }

    @Test
    void ttlExpiryRefreshesAsynchronouslyWithInFlightDeduplicationAndErrorRecovery() {
        EmeraldBank plugin = mock(EmeraldBank.class);
        Database db = mock(Database.class);
        Economy economy = mockFormattingEconomy();
        Logger logger = mock(Logger.class);
        Queue<Runnable> asyncQueue = new ArrayDeque<>();
        AtomicLong clock = new AtomicLong(1_000_000_000L);

        UUID uuid = UUID.randomUUID();
        OfflinePlayer player = mock(OfflinePlayer.class);
        when(player.getUniqueId()).thenReturn(uuid);

        when(db.getUser(uuid))
                .thenReturn(new User(uuid, 50.0, false, null))
                .thenThrow(new IllegalStateException("Transient SQL error"))
                .thenReturn(new User(uuid, 90.0, false, null));

        PlaceholderCache cache = new PlaceholderCache(
                () -> db,
                asyncQueue::add,
                Duration.ofSeconds(5),
                clock::get,
                logger,
                64,
                64
        );
        EmeraldBankPlaceholderExpansion expansion = new EmeraldBankPlaceholderExpansion(
                plugin,
                cache,
                () -> economy,
                _ -> 0
        );

        // Cold load
        assertEquals("0 Emeralds", expansion.onRequest(player, "wallet"));
        assertEquals("0 Emeralds", expansion.onRequest(player, "wallet"));
        assertEquals(1, asyncQueue.size(), "Concurrent cold misses must deduplicate");
        asyncQueue.poll().run();
        assertEquals("50 Emeralds", expansion.onRequest(player, "wallet"));

        // Advance past TTL -> stale value served, single refresh scheduled
        clock.addAndGet(Duration.ofSeconds(6).toNanos());
        assertEquals("50 Emeralds", expansion.onRequest(player, "wallet"));
        assertEquals("50 Emeralds", expansion.onRequest(player, "wallet"));
        assertEquals(1, asyncQueue.size(), "Concurrent expired reads must deduplicate");

        // Second DB call fails -> error logged, stale value retained, in-flight cleared
        asyncQueue.poll().run();
        verify(logger, times(1)).error(eq("Failed to refresh placeholder wallet cache for {}"), eq(uuid), any(IllegalStateException.class));
        assertEquals("50 Emeralds", expansion.onRequest(player, "wallet"));
        assertEquals(1, asyncQueue.size(), "In-flight flag must be cleared in finally so retry can be scheduled");

        // Retry succeeds -> updated value served
        asyncQueue.poll().run();
        assertEquals("90 Emeralds", expansion.onRequest(player, "wallet"));
        verify(db, times(3)).getUser(uuid);
    }

    @Test
    void cacheMapsAreBoundedByMaxSize() {
        Database db = mock(Database.class);
        Logger logger = mock(Logger.class);
        AtomicLong clock = new AtomicLong(1_000L);

        when(db.getUser(any(UUID.class))).thenAnswer(inv -> new User(inv.getArgument(0), 10.0, false, null));
        when(db.getBank(anyString())).thenAnswer(inv -> Optional.of(new Bank(inv.getArgument(0), 100.0)));
        when(db.getBankMembers(anyString())).thenReturn(List.of());

        PlaceholderCache cache = new PlaceholderCache(
                () -> db,
                Runnable::run,
                Duration.ofSeconds(5),
                clock::get,
                logger,
                3,
                2
        );

        for (int i = 0; i < 6; i++) {
            cache.getWallet(UUID.randomUUID());
        }
        assertTrue(cache.walletCacheSize() <= 3, "Wallet cache must stay bounded by maxWalletEntries");

        for (int i = 0; i < 5; i++) {
            cache.getBank("bank_" + i);
        }
        assertTrue(cache.bankCacheSize() <= 2, "Bank cache must stay bounded by maxBankEntries");
    }

    @Test
    void closePreventsNewAndQueuedAsyncQueries() {
        Database db = mock(Database.class);
        Logger logger = mock(Logger.class);
        Queue<Runnable> asyncQueue = new ArrayDeque<>();
        AtomicLong clock = new AtomicLong(1_000L);

        PlaceholderCache cache = new PlaceholderCache(
                () -> db,
                asyncQueue::add,
                Duration.ofSeconds(5),
                clock::get,
                logger,
                64,
                64
        );

        UUID uuid1 = UUID.randomUUID();
        cache.getWallet(uuid1);
        assertEquals(1, asyncQueue.size());

        cache.close();
        assertTrue(cache.isClosed());

        // Queued task must not touch DB after close
        asyncQueue.poll().run();
        // New requests after close must not schedule tasks
        cache.getWallet(UUID.randomUUID());
        cache.getLeaderboard(1);
        cache.getBank("vault");
        cache.getBankList();
        assertTrue(asyncQueue.isEmpty());
        verifyNoInteractions(db);
    }

    @Test
    void onDisableClosesPlaceholderExpansionBeforeClosingDatabase() throws Exception {
        EmeraldBank plugin = mock(EmeraldBank.class);
        doCallRealMethod().when(plugin).onDisable();

        EmeraldBankPlaceholderExpansion expansion = mock(EmeraldBankPlaceholderExpansion.class);
        Database db = mock(Database.class);
        PluginMeta meta = mock(PluginMeta.class);
        when(meta.getVersion()).thenReturn("1.0.0");
        when(plugin.getPluginMeta()).thenReturn(meta);
        when(plugin.getComponentLogger()).thenReturn(mock(ComponentLogger.class));

        Field expansionField = EmeraldBank.class.getDeclaredField("placeholderExpansion");
        expansionField.setAccessible(true);
        expansionField.set(plugin, expansion);

        Field dbField = EmeraldBank.class.getDeclaredField("database");
        dbField.setAccessible(true);
        dbField.set(plugin, db);

        plugin.onDisable();

        InOrder order = inOrder(expansion, db);
        order.verify(expansion).close();
        order.verify(db).close();
    }

    @Test
    void invalidInputHandlingRemainsUnchanged() {
        EmeraldBank plugin = mock(EmeraldBank.class);
        Database db = mock(Database.class);
        Economy economy = mockFormattingEconomy();
        Logger logger = mock(Logger.class);
        Queue<Runnable> asyncQueue = new ArrayDeque<>();

        PlaceholderCache cache = new PlaceholderCache(
                () -> db,
                asyncQueue::add,
                Duration.ofSeconds(5),
                System::nanoTime,
                logger,
                64,
                64
        );
        EmeraldBankPlaceholderExpansion expansion = new EmeraldBankPlaceholderExpansion(
                plugin,
                cache,
                () -> economy,
                _ -> 0
        );

        assertNull(expansion.onRequest(null, "top_0"));
        assertNull(expansion.onRequest(null, "top_1001"));
        assertNull(expansion.onRequest(null, "top_abc"));
        assertNull(expansion.onRequest(null, "top_1_unknown"));
        assertNull(expansion.onRequest(null, "top_1_balance_extra"));
        assertNull(expansion.onRequest(null, "balance"));
        assertNull(expansion.onRequest(null, "wallet"));
        assertNull(expansion.onRequest(null, "unknown_placeholder"));

        assertTrue(asyncQueue.isEmpty());
        verifyNoInteractions(db);
    }

    @Test
    void defaultConstructorSchedulesRefreshesViaBukkitAsyncScheduler() {
        EmeraldBank plugin = mock(EmeraldBank.class);
        Database db = mock(Database.class);
        Economy economy = mockFormattingEconomy();
        AsyncScheduler asyncScheduler = mock(AsyncScheduler.class);

        UUID uuid = UUID.randomUUID();
        OfflinePlayer player = mock(OfflinePlayer.class);
        when(player.getUniqueId()).thenReturn(uuid);
        when(db.getUser(uuid)).thenReturn(new User(uuid, 77.0, false, null));

        List<Consumer<ScheduledTask>> scheduled = new ArrayList<>();
        when(asyncScheduler.runNow(eq(plugin), any())).thenAnswer(inv -> {
            scheduled.add(inv.getArgument(1));
            return mock(ScheduledTask.class);
        });

        try (MockedStatic<Bukkit> bukkit = mockStatic(Bukkit.class);
             MockedStatic<EmeraldBank> pluginStatic = mockStatic(EmeraldBank.class)) {
            bukkit.when(Bukkit::getAsyncScheduler).thenReturn(asyncScheduler);
            pluginStatic.when(EmeraldBank::database).thenReturn(db);
            pluginStatic.when(EmeraldBank::economy).thenReturn(economy);

            EmeraldBankPlaceholderExpansion expansion = new EmeraldBankPlaceholderExpansion(plugin);

            assertEquals("0 Emeralds", expansion.onRequest(player, "wallet"));
            verifyNoInteractions(db);
            assertEquals(1, scheduled.size());

            scheduled.removeFirst().accept(mock(ScheduledTask.class));
            assertEquals("77 Emeralds", expansion.onRequest(player, "wallet"));
            verify(db, times(1)).getUser(uuid);
        }
    }
}
