package net.sabafly.emeraldbank.bank;

import net.milkbowl.vault.economy.Economy;
import net.milkbowl.vault.economy.EconomyResponse;
import org.bukkit.Bukkit;
import org.bukkit.OfflinePlayer;
import org.jetbrains.annotations.Nullable;

public abstract class VaultEconomy implements Economy {

    private @Nullable OfflinePlayer resolvePlayer(@Nullable String playerName) {
        if (playerName == null) {
            return null;
        }
        OfflinePlayer online = Bukkit.getPlayerExact(playerName);
        if (online != null) {
            return online;
        }
        return Bukkit.getOfflinePlayerIfCached(playerName);
    }

    private EconomyResponse playerNotFoundResponse() {
        return new EconomyResponse(0, 0, EconomyResponse.ResponseType.FAILURE, "Player not found");
    }

    @Override
    public boolean hasAccount(String s) {
        OfflinePlayer player = resolvePlayer(s);
        return player != null && hasAccount(player);
    }

    @Override
    public boolean hasAccount(String s, String s1) {
        OfflinePlayer player = resolvePlayer(s);
        return player != null && hasAccount(player);
    }

    @Override
    public double getBalance(String s) {
        OfflinePlayer player = resolvePlayer(s);
        return player == null ? 0 : getBalance(player);
    }

    @Override
    public double getBalance(String s, String s1) {
        OfflinePlayer player = resolvePlayer(s);
        return player == null ? 0 : getBalance(player);
    }

    @Override
    public boolean has(String s, double v) {
        OfflinePlayer player = resolvePlayer(s);
        return player != null && has(player, v);
    }

    @Override
    public boolean has(String s, String s1, double v) {
        OfflinePlayer player = resolvePlayer(s);
        return player != null && has(player, v);
    }

    @Override
    public EconomyResponse withdrawPlayer(String s, double v) {
        OfflinePlayer player = resolvePlayer(s);
        return player == null ? playerNotFoundResponse() : withdrawPlayer(player, v);
    }

    @Override
    public EconomyResponse withdrawPlayer(String s, String s1, double v) {
        OfflinePlayer player = resolvePlayer(s);
        return player == null ? playerNotFoundResponse() : withdrawPlayer(player, v);
    }

    @Override
    public EconomyResponse depositPlayer(String s, double v) {
        OfflinePlayer player = resolvePlayer(s);
        return player == null ? playerNotFoundResponse() : depositPlayer(player, v);
    }

    @Override
    public EconomyResponse depositPlayer(String s, String s1, double v) {
        OfflinePlayer player = resolvePlayer(s);
        return player == null ? playerNotFoundResponse() : depositPlayer(player, v);
    }

    @Override
    public EconomyResponse createBank(String s, String s1) {
        OfflinePlayer player = resolvePlayer(s1);
        return player == null ? playerNotFoundResponse() : createBank(s, player);
    }

    @Override
    public EconomyResponse isBankOwner(String s, String s1) {
        OfflinePlayer player = resolvePlayer(s1);
        return player == null ? playerNotFoundResponse() : isBankOwner(s, player);
    }

    @Override
    public EconomyResponse isBankMember(String s, String s1) {
        OfflinePlayer player = resolvePlayer(s1);
        return player == null ? playerNotFoundResponse() : isBankMember(s, player);
    }

    @Override
    public boolean createPlayerAccount(String s) {
        return createPlayerAccount(s, null);
    }

    @Override
    public boolean createPlayerAccount(String s, String s1) {
        OfflinePlayer player = resolvePlayer(s);
        return player != null && createPlayerAccount(player, s1);
    }
}
