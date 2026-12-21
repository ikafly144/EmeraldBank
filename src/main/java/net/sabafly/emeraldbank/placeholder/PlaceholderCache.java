package net.sabafly.emeraldbank.placeholder;

import net.sabafly.emeraldbank.EmeraldBank;
import net.sabafly.emeraldbank.bank.Bank;
import net.sabafly.emeraldbank.bank.User;
import net.sabafly.emeraldbank.database.Database;
import org.bukkit.Bukkit;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.OptionalDouble;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Consumer;
import java.util.function.LongSupplier;
import java.util.function.Supplier;

public class PlaceholderCache {

    public static final Duration DEFAULT_TTL = Duration.ofSeconds(5);
    public static final int DEFAULT_LEADERBOARD_LIMIT = 10;
    public static final int MAX_LEADERBOARD_LIMIT = 1000;
    public static final int DEFAULT_MAX_WALLET_ENTRIES = 2048;
    public static final int DEFAULT_MAX_BANK_ENTRIES = 512;

    private record CacheEntry<T>(T value, long expiresAtNanos) {
        boolean isExpired(long nowNanos) {
            return nowNanos >= expiresAtNanos;
        }
    }

    public record LeaderboardSnapshot(
            @NotNull List<User> users,
            int fetchedLimit,
            long expiresAtNanos
    ) {
        boolean isExpired(long nowNanos) {
            return nowNanos >= expiresAtNanos;
        }
    }

    public record BankSnapshot(
            double balance,
            @NotNull List<User> owners,
            @NotNull List<User> members
    ) {
    }

    private final Supplier<Database> databaseSupplier;
    private final Consumer<Runnable> asyncExecutor;
    private final long ttlNanos;
    private final LongSupplier nanoTimeSupplier;
    private final Logger logger;
    private final int maxWalletEntries;
    private final int maxBankEntries;

    private final ConcurrentHashMap<UUID, CacheEntry<Double>> walletCache = new ConcurrentHashMap<>();
    private final Set<UUID> walletInFlight = ConcurrentHashMap.newKeySet();

    private final AtomicReference<@Nullable LeaderboardSnapshot> leaderboardCache = new AtomicReference<>();
    private final AtomicBoolean leaderboardInFlight = new AtomicBoolean(false);
    private final AtomicInteger requestedLeaderboardLimit = new AtomicInteger(DEFAULT_LEADERBOARD_LIMIT);

    private final ConcurrentHashMap<String, CacheEntry<BankSnapshot>> bankCache = new ConcurrentHashMap<>();
    private final Set<String> bankInFlight = ConcurrentHashMap.newKeySet();

    private final AtomicReference<@Nullable CacheEntry<List<String>>> bankListCache = new AtomicReference<>();
    private final AtomicBoolean bankListInFlight = new AtomicBoolean(false);

    private final AtomicBoolean closed = new AtomicBoolean(false);

    public PlaceholderCache(@NotNull EmeraldBank plugin) {
        this(
                EmeraldBank::database,
                task -> Bukkit.getAsyncScheduler().runNow(plugin, _ -> task.run()),
                DEFAULT_TTL,
                System::nanoTime,
                resolveLogger(plugin),
                DEFAULT_MAX_WALLET_ENTRIES,
                DEFAULT_MAX_BANK_ENTRIES
        );
    }

    public PlaceholderCache(
            @NotNull Supplier<Database> databaseSupplier,
            @NotNull Consumer<Runnable> asyncExecutor,
            @NotNull Duration ttl,
            @NotNull LongSupplier nanoTimeSupplier,
            @NotNull Logger logger,
            int maxWalletEntries,
            int maxBankEntries
    ) {
        this.databaseSupplier = Objects.requireNonNull(databaseSupplier, "databaseSupplier");
        this.asyncExecutor = Objects.requireNonNull(asyncExecutor, "asyncExecutor");
        this.ttlNanos = Math.max(1L, Objects.requireNonNull(ttl, "ttl").toNanos());
        this.nanoTimeSupplier = Objects.requireNonNull(nanoTimeSupplier, "nanoTimeSupplier");
        this.logger = Objects.requireNonNull(logger, "logger");
        this.maxWalletEntries = Math.max(1, maxWalletEntries);
        this.maxBankEntries = Math.max(1, maxBankEntries);
    }

    private static Logger resolveLogger(@NotNull EmeraldBank plugin) {
        Logger pluginLogger = plugin.getSLF4JLogger();
        return pluginLogger != null ? pluginLogger : LoggerFactory.getLogger(PlaceholderCache.class);
    }

    public @NotNull OptionalDouble getWallet(@NotNull UUID uuid) {
        long now = nanoTimeSupplier.getAsLong();
        CacheEntry<Double> entry = walletCache.get(uuid);
        if (entry == null || entry.isExpired(now)) {
            scheduleWalletRefresh(uuid);
        }
        return entry == null ? OptionalDouble.empty() : OptionalDouble.of(entry.value());
    }

    public @Nullable LeaderboardSnapshot getLeaderboard(int requestedRank) {
        int clampedRank = Math.max(1, Math.min(requestedRank, MAX_LEADERBOARD_LIMIT));
        requestedLeaderboardLimit.accumulateAndGet(clampedRank, Math::max);

        long now = nanoTimeSupplier.getAsLong();
        LeaderboardSnapshot snapshot = leaderboardCache.get();
        boolean needsLargerLimit = snapshot != null
                && clampedRank > snapshot.fetchedLimit()
                && snapshot.users().size() >= snapshot.fetchedLimit();
        if (snapshot == null || snapshot.isExpired(now) || needsLargerLimit) {
            scheduleLeaderboardRefresh();
        }
        return snapshot;
    }

    public @Nullable BankSnapshot getBank(@NotNull String bankName) {
        long now = nanoTimeSupplier.getAsLong();
        CacheEntry<BankSnapshot> entry = bankCache.get(bankName);
        if (entry == null || entry.isExpired(now)) {
            scheduleBankRefresh(bankName);
        }
        return entry == null ? null : entry.value();
    }

    public @Nullable List<String> getBankList() {
        long now = nanoTimeSupplier.getAsLong();
        CacheEntry<List<String>> entry = bankListCache.get();
        if (entry == null || entry.isExpired(now)) {
            scheduleBankListRefresh();
        }
        return entry == null ? null : entry.value();
    }

    public void close() {
        closed.set(true);
        walletCache.clear();
        bankCache.clear();
        leaderboardCache.set(null);
        bankListCache.set(null);
    }

    public boolean isClosed() {
        return closed.get();
    }

    int walletCacheSize() {
        return walletCache.size();
    }

    int bankCacheSize() {
        return bankCache.size();
    }

    private void scheduleWalletRefresh(@NotNull UUID uuid) {
        if (closed.get() || !walletInFlight.add(uuid)) {
            return;
        }
        try {
            asyncExecutor.accept(() -> {
                try {
                    if (closed.get()) {
                        return;
                    }
                    Database db = databaseSupplier.get();
                    if (db == null) {
                        return;
                    }
                    User user = db.getUser(uuid);
                    if (!closed.get()) {
                        putBounded(walletCache, uuid, user.wallet(), maxWalletEntries, nanoTimeSupplier.getAsLong());
                    }
                } catch (Exception e) {
                    logger.error("Failed to refresh placeholder wallet cache for {}", uuid, e);
                } finally {
                    walletInFlight.remove(uuid);
                }
            });
        } catch (RuntimeException e) {
            walletInFlight.remove(uuid);
            logger.error("Failed to schedule placeholder wallet cache refresh for {}", uuid, e);
        }
    }

    private void scheduleLeaderboardRefresh() {
        if (closed.get() || !leaderboardInFlight.compareAndSet(false, true)) {
            return;
        }
        int limit = requestedLeaderboardLimit.get();
        try {
            asyncExecutor.accept(() -> {
                try {
                    if (closed.get()) {
                        return;
                    }
                    Database db = databaseSupplier.get();
                    if (db == null) {
                        return;
                    }
                    List<User> users = List.copyOf(db.getTopUsers(0, limit));
                    if (!closed.get()) {
                        long expiresAt = nanoTimeSupplier.getAsLong() + ttlNanos;
                        leaderboardCache.set(new LeaderboardSnapshot(users, limit, expiresAt));
                    }
                } catch (Exception e) {
                    logger.error("Failed to refresh placeholder leaderboard cache", e);
                } finally {
                    leaderboardInFlight.set(false);
                }
            });
        } catch (RuntimeException e) {
            leaderboardInFlight.set(false);
            logger.error("Failed to schedule placeholder leaderboard cache refresh", e);
        }
    }

    private void scheduleBankRefresh(@NotNull String bankName) {
        if (closed.get() || !bankInFlight.add(bankName)) {
            return;
        }
        try {
            asyncExecutor.accept(() -> {
                try {
                    if (closed.get()) {
                        return;
                    }
                    Database db = databaseSupplier.get();
                    if (db == null) {
                        return;
                    }
                    double balance = db.getBank(bankName).map(Bank::balance).orElse(0.0);
                    List<Database.BankMember> bankMembers = db.getBankMembers(bankName);
                    List<User> owners = new ArrayList<>();
                    List<User> members = new ArrayList<>(bankMembers.size());
                    for (Database.BankMember member : bankMembers) {
                        members.add(member.user());
                        if (member.isOwner()) {
                            owners.add(member.user());
                        }
                    }
                    if (!closed.get()) {
                        BankSnapshot snapshot = new BankSnapshot(balance, List.copyOf(owners), List.copyOf(members));
                        putBounded(bankCache, bankName, snapshot, maxBankEntries, nanoTimeSupplier.getAsLong());
                    }
                } catch (Exception e) {
                    logger.error("Failed to refresh placeholder bank cache for {}", bankName, e);
                } finally {
                    bankInFlight.remove(bankName);
                }
            });
        } catch (RuntimeException e) {
            bankInFlight.remove(bankName);
            logger.error("Failed to schedule placeholder bank cache refresh for {}", bankName, e);
        }
    }

    private void scheduleBankListRefresh() {
        if (closed.get() || !bankListInFlight.compareAndSet(false, true)) {
            return;
        }
        try {
            asyncExecutor.accept(() -> {
                try {
                    if (closed.get()) {
                        return;
                    }
                    Database db = databaseSupplier.get();
                    if (db == null) {
                        return;
                    }
                    List<String> banks = db.getBanks().stream().map(Bank::name).toList();
                    if (!closed.get()) {
                        long expiresAt = nanoTimeSupplier.getAsLong() + ttlNanos;
                        bankListCache.set(new CacheEntry<>(List.copyOf(banks), expiresAt));
                    }
                } catch (Exception e) {
                    logger.error("Failed to refresh placeholder bank list cache", e);
                } finally {
                    bankListInFlight.set(false);
                }
            });
        } catch (RuntimeException e) {
            bankListInFlight.set(false);
            logger.error("Failed to schedule placeholder bank list cache refresh", e);
        }
    }

    private <K, V> void putBounded(ConcurrentHashMap<K, CacheEntry<V>> map, K key, V value, int maxSize, long now) {
        map.put(key, new CacheEntry<>(value, now + ttlNanos));
        if (map.size() > maxSize) {
            map.entrySet().removeIf(entry -> entry.getValue().isExpired(now));
            if (map.size() > maxSize) {
                int toRemove = map.size() - maxSize;
                var iterator = map.keySet().iterator();
                while (toRemove > 0 && iterator.hasNext()) {
                    K candidate = iterator.next();
                    if (!candidate.equals(key)) {
                        iterator.remove();
                        toRemove--;
                    }
                }
            }
        }
    }
}
