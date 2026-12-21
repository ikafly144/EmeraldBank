package net.sabafly.emeraldbank.placeholder;

import me.clip.placeholderapi.expansion.PlaceholderExpansion;
import net.sabafly.emeraldbank.EmeraldBank;
import net.sabafly.emeraldbank.bank.Economy;
import net.sabafly.emeraldbank.bank.User;
import net.sabafly.emeraldbank.external.OpenInvAccess;
import net.sabafly.emeraldbank.util.PlayerInventoryUtils;
import org.bukkit.OfflinePlayer;
import org.bukkit.entity.Player;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

import java.util.List;
import java.util.Objects;
import java.util.OptionalDouble;
import java.util.function.Supplier;
import java.util.function.ToIntFunction;
import java.util.stream.IntStream;
import java.util.stream.Stream;

public class EmeraldBankPlaceholderExpansion extends PlaceholderExpansion {

    private final EmeraldBank plugin;
    private final PlaceholderCache cache;
    private final Supplier<Economy> economySupplier;
    private final ToIntFunction<OfflinePlayer> inventoryBalanceLookup;

    public EmeraldBankPlaceholderExpansion(EmeraldBank plugin) {
        this(
                plugin,
                new PlaceholderCache(plugin),
                EmeraldBank::economy,
                EmeraldBankPlaceholderExpansion::computeLiveInventoryBalance
        );
    }

    public EmeraldBankPlaceholderExpansion(
            EmeraldBank plugin,
            PlaceholderCache cache,
            Supplier<Economy> economySupplier,
            ToIntFunction<OfflinePlayer> inventoryBalanceLookup
    ) {
        this.plugin = Objects.requireNonNull(plugin, "plugin");
        this.cache = Objects.requireNonNull(cache, "cache");
        this.economySupplier = Objects.requireNonNull(economySupplier, "economySupplier");
        this.inventoryBalanceLookup = Objects.requireNonNull(inventoryBalanceLookup, "inventoryBalanceLookup");
    }

    private static int computeLiveInventoryBalance(OfflinePlayer offlinePlayer) {
        Player livePlayer = OpenInvAccess.getOpenInvPlayer(offlinePlayer);
        if (livePlayer == null) {
            return 0;
        }
        return PlayerInventoryUtils.getCurrencyCount(livePlayer, EmeraldBank.config().getDefaultCurrency());
    }

    private Economy economy() {
        return economySupplier.get();
    }

    public void close() {
        cache.close();
    }

    @Override
    public @NotNull String getIdentifier() {
        return "emeraldbank";
    }

    @Override
    public @NotNull String getAuthor() {
        return "ikafly144";
    }

    @Override
    public @NotNull String getVersion() {
        return plugin.getPluginMeta().getVersion();
    }

    @Override
    public boolean persist() {
        return true;
    }

    @Override
    public @NotNull List<String> getPlaceholders() {
        return Stream.concat(
                        Stream.of(
                                "balance",
                                "balance_<player>",
                                "wallet",
                                "wallet_<player>",
                                "bank_balance_<bank>",
                                "bank_owner_<bank>",
                                "bank_members_<bank>",
                                "bank_list"
                        ),
                        IntStream.rangeClosed(1, 10)
                                .mapToObj(i -> "top_" + i)
                                .mapMulti((s, consumer) -> {
                                    consumer.accept(s);
                                    consumer.accept(s + "_balance");
                                })
                )
                .map(s -> "%" + getIdentifier() + "_" + s + "%")
                .toList();
    }


    @Override
    public @Nullable String onRequest(OfflinePlayer player, @NotNull String params) {
        try {
            if (params.startsWith("balance_")) {
                OfflinePlayer offlinePlayer = plugin.getServer().getOfflinePlayerIfCached(params.substring(8));
                if (offlinePlayer == null) {
                    return economy().format(0);
                }
                return formatCombinedBalance(offlinePlayer);
            }
            if (params.startsWith("wallet_")) {
                OfflinePlayer offlinePlayer = plugin.getServer().getOfflinePlayerIfCached(params.substring(7));
                if (offlinePlayer == null) {
                    return economy().format(0);
                }
                return economy().format(cache.getWallet(offlinePlayer.getUniqueId()).orElse(0.0));
            }
            if (params.startsWith("top_")) {
                String[] parts = params.split("_");
                if (parts.length < 2 || parts.length > 3) return null;
                int rank = Integer.parseInt(parts[1]);
                if (rank < 1 || rank > 1000) return null;
                boolean isBalance = parts.length == 3;
                if (isBalance && !parts[2].equals("balance")) return null;

                PlaceholderCache.LeaderboardSnapshot snapshot = cache.getLeaderboard(rank);
                if (snapshot == null) {
                    return isBalance ? economy().format(0) : "";
                }
                if (rank > snapshot.users().size()) {
                    return "";
                }
                User user = snapshot.users().get(rank - 1);
                return isBalance ? economy().format(user.balance()) : user.getName();
            }
            try {
                if (params.startsWith("bank_balance_")) {
                    String bankName = params.substring(13);
                    PlaceholderCache.BankSnapshot snapshot = cache.getBank(bankName);
                    return economy().format(snapshot == null ? 0.0 : snapshot.balance());
                }
                if (params.startsWith("bank_owner_")) {
                    String bankName = params.substring(11);
                    PlaceholderCache.BankSnapshot snapshot = cache.getBank(bankName);
                    if (snapshot == null || snapshot.owners().isEmpty()) {
                        return "";
                    }
                    return String.join(", ", snapshot.owners().stream().map(User::getName).toList());
                }
                if (params.startsWith("bank_members_")) {
                    String bankName = params.substring(13);
                    PlaceholderCache.BankSnapshot snapshot = cache.getBank(bankName);
                    if (snapshot == null || snapshot.members().isEmpty()) {
                        return "";
                    }
                    return String.join(", ", snapshot.members().stream().map(User::getName).toList());
                }
                if (params.startsWith("bank_list")) {
                    List<String> banks = cache.getBankList();
                    return banks == null ? "" : String.join(", ", banks);
                }

            } catch (Exception e) {
                return "";
            }
            if (player == null) {
                return null;
            }
            if (params.equals("balance")) {
                return formatCombinedBalance(player);
            }
            if (params.equals("wallet")) {
                return economy().format(cache.getWallet(player.getUniqueId()).orElse(0.0));
            }
            return null;
        } catch (Exception e) {
            return null;
        }
    }

    private String formatCombinedBalance(OfflinePlayer offlinePlayer) {
        OptionalDouble cachedWallet = cache.getWallet(offlinePlayer.getUniqueId());
        int inventoryBalance = inventoryBalanceLookup.applyAsInt(offlinePlayer);
        return economy().format(inventoryBalance + (int) cachedWallet.orElse(0.0));
    }

    @Override
    public String onPlaceholderRequest(Player player, @NotNull String params) {
        return onRequest(player, params);
    }
}
