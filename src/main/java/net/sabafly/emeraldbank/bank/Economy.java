package net.sabafly.emeraldbank.bank;

import net.kyori.adventure.text.Component;
import net.milkbowl.vault.economy.EconomyResponse;
import net.sabafly.emeraldbank.EmeraldBank;
import net.sabafly.emeraldbank.configuration.Settings;
import net.sabafly.emeraldbank.database.Database;
import net.sabafly.emeraldbank.external.OpenInvAccess;
import org.bukkit.OfflinePlayer;
import org.bukkit.entity.Player;

import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;
import java.util.function.Function;
import java.util.function.Supplier;

import static net.kyori.adventure.text.minimessage.MiniMessage.miniMessage;
import static net.kyori.adventure.text.serializer.plain.PlainTextComponentSerializer.plainText;
import static net.sabafly.emeraldbank.util.EmeraldUtils.tagResolver;
import static net.sabafly.emeraldbank.util.PlayerInventoryUtils.*;

public class Economy extends VaultEconomy {

    private final Supplier<Database> databaseSupplier;
    private final Supplier<Settings> settingsSupplier;
    private final Function<OfflinePlayer, Optional<Player>> playerLookup;

    public Economy() {
        this(EmeraldBank::database, EmeraldBank::config, player -> Optional.ofNullable(OpenInvAccess.getOpenInvPlayer(player)));
    }

    Economy(Supplier<Database> databaseSupplier) {
        this(databaseSupplier, EmeraldBank::config, player -> Optional.empty());
    }

    public Economy(Supplier<Database> databaseSupplier, Supplier<Settings> settingsSupplier, Function<OfflinePlayer, Optional<Player>> playerLookup) {
        this.databaseSupplier = Objects.requireNonNull(databaseSupplier, "databaseSupplier");
        this.settingsSupplier = Objects.requireNonNull(settingsSupplier, "settingsSupplier");
        this.playerLookup = Objects.requireNonNull(playerLookup, "playerLookup");
    }

    private Database db() {
        return databaseSupplier.get();
    }

    private Settings settings() {
        return settingsSupplier.get();
    }

    private EconomyResponse validatePositiveAmount(double amount) {
        if (!Double.isFinite(amount) || amount <= 0) {
            return new EconomyResponse(0, 0, EconomyResponse.ResponseType.FAILURE, "Amount must be a finite positive number");
        }
        return null;
    }

    private EconomyResponse createResponse(double amount, double balance, boolean success) {
        return new EconomyResponse(
                success ? amount : 0,
                balance,
                success ? EconomyResponse.ResponseType.SUCCESS : EconomyResponse.ResponseType.FAILURE,
                "");
    }

    private void refundInventoryOrWallet(Player player, UUID uuid, Settings.Currency currency, int amount) {
        if (amount <= 0) {
            return;
        }
        int remaining = addCurrency(player, currency, amount);
        if (remaining > 0) {
            db().depositUserWallet(uuid, remaining);
        }
    }

    @Override
    public boolean isEnabled() {
        return EmeraldBank.getInstance().isEnabled();
    }

    @Override
    public String getName() {
        return "EmeraldBank";
    }

    @Override
    public boolean hasBankSupport() {
        return settings().banking.enabled;
    }

    @Override
    public int fractionalDigits() {
        return 0;
    }

    @Override
    public String format(double amount) {
        return plainText().serialize(
                miniMessage().deserialize(settings().messages.economyFormat, tagResolver("value", Component.text((int) amount)), tagResolver("currency", miniMessage().deserialize((amount == 1 ? currencyNameSingular() : currencyNamePlural()))))
        );
    }

    @Override
    public String currencyNamePlural() {
        return settings().getDefaultCurrency().namePlural;
    }

    @Override
    public String currencyNameSingular() {
        return settings().getDefaultCurrency().name;
    }

    @Override
    public boolean hasAccount(OfflinePlayer player) {
        return db().existsUser(player.getUniqueId());
    }

    @Override
    public boolean hasAccount(OfflinePlayer player, String worldName) {
        return db().existsUser(player.getUniqueId());
    }

    @Override
    public double getBalance(OfflinePlayer player) {
        User user = db().getUser(player.getUniqueId());
        int inventoryBalance = playerLookup.apply(player)
                .map(p -> getCurrencyCount(p, settings().getDefaultCurrency()))
                .orElse(0);
        return inventoryBalance + (int) user.wallet();
    }

    @Override
    public double getBalance(OfflinePlayer player, String world) {
        return getBalance(player);
    }

    @Override
    public boolean has(OfflinePlayer player, double amount) {
        if (!Double.isFinite(amount) || amount < 0) {
            return false;
        }
        return getBalance(player) >= amount;
    }

    @Override
    public boolean has(OfflinePlayer player, String worldName, double amount) {
        return has(player, amount);
    }

    @Override
    public EconomyResponse withdrawPlayer(OfflinePlayer player, double amount) {
        EconomyResponse invalid = validatePositiveAmount(amount);
        if (invalid != null) {
            return invalid;
        }
        UUID uuid = player.getUniqueId();
        Optional<Player> onlineOrOpenInv = playerLookup.apply(player);
        boolean offline = onlineOrOpenInv.map(p -> !p.isOnline()).orElse(true);

        if (onlineOrOpenInv.isEmpty()) {
            boolean succeeded = db().withdrawUserWallet(uuid, amount, true);
            if (!succeeded) {
                return new EconomyResponse(0, getBalance(player), EconomyResponse.ResponseType.FAILURE, "Insufficient funds");
            }
            return createResponse(amount, getBalance(player), true);
        }

        Player p = onlineOrOpenInv.get();
        Settings.Currency currency = settings().getDefaultCurrency();
        int required = (int) Math.ceil(amount);
        User user = db().getUser(uuid);

        boolean succeeded;
        if (user.isUseWalletFirst()) {
            if (db().withdrawUserWallet(uuid, amount, offline)) {
                return createResponse(amount, getBalance(player), true);
            }
            int invCount = getCurrencyCount(p, currency);
            int walletAvailable = (int) Math.floor(user.wallet());
            if (walletAvailable + invCount < required) {
                return new EconomyResponse(0, getBalance(player), EconomyResponse.ResponseType.FAILURE, "Insufficient funds");
            }
            int walletToDebit = Math.min(walletAvailable, required);
            if (walletToDebit > 0 && !db().withdrawUserWallet(uuid, walletToDebit)) {
                if (invCount < required) {
                    return new EconomyResponse(0, getBalance(player), EconomyResponse.ResponseType.FAILURE, "Insufficient funds");
                }
                walletToDebit = 0;
            }
            int invNeeded = required - walletToDebit;
            int removed = invNeeded > 0 ? removeCurrency(p, currency, invNeeded) : 0;
            if (removed < invNeeded) {
                if (walletToDebit > 0) {
                    db().depositUserWallet(uuid, walletToDebit);
                }
                refundInventoryOrWallet(p, uuid, currency, removed);
                succeeded = false;
            } else {
                if (removed > invNeeded) {
                    db().depositUserWallet(uuid, removed - invNeeded);
                }
                if (offline) {
                    db().addOfflineTransaction(uuid, -amount);
                }
                succeeded = true;
            }
        } else {
            int invCount = getCurrencyCount(p, currency);
            if (invCount >= required) {
                int removed = removeCurrency(p, currency, required);
                if (removed >= required) {
                    if (removed > required) {
                        db().depositUserWallet(uuid, removed - required);
                    }
                    if (offline) {
                        db().addOfflineTransaction(uuid, -amount);
                    }
                    succeeded = true;
                } else {
                    int walletNeeded = required - removed;
                    if (db().withdrawUserWallet(uuid, walletNeeded)) {
                        if (offline) {
                            db().addOfflineTransaction(uuid, -amount);
                        }
                        succeeded = true;
                    } else {
                        refundInventoryOrWallet(p, uuid, currency, removed);
                        succeeded = false;
                    }
                }
            } else {
                int walletNeeded = required - invCount;
                if (!db().withdrawUserWallet(uuid, walletNeeded)) {
                    succeeded = false;
                } else {
                    int removed = invCount > 0 ? removeCurrency(p, currency, invCount) : 0;
                    if (removed > invCount) {
                        db().depositUserWallet(uuid, removed - invCount);
                        if (offline) {
                            db().addOfflineTransaction(uuid, -amount);
                        }
                        succeeded = true;
                    } else if (removed < invCount) {
                        int shortfall = invCount - removed;
                        if (db().withdrawUserWallet(uuid, shortfall)) {
                            if (offline) {
                                db().addOfflineTransaction(uuid, -amount);
                            }
                            succeeded = true;
                        } else {
                            db().depositUserWallet(uuid, walletNeeded);
                            refundInventoryOrWallet(p, uuid, currency, removed);
                            succeeded = false;
                        }
                    } else {
                        if (offline) {
                            db().addOfflineTransaction(uuid, -amount);
                        }
                        succeeded = true;
                    }
                }
            }
        }

        if (!succeeded) {
            return new EconomyResponse(0, getBalance(player), EconomyResponse.ResponseType.FAILURE, "Insufficient funds");
        }
        return createResponse(amount, getBalance(player), true);
    }

    @Override
    public EconomyResponse withdrawPlayer(OfflinePlayer player, String worldName, double amount) {
        return withdrawPlayer(player, amount);
    }

    @Override
    public EconomyResponse depositPlayer(OfflinePlayer player, double amount) {
        EconomyResponse invalid = validatePositiveAmount(amount);
        if (invalid != null) {
            return invalid;
        }
        UUID uuid = player.getUniqueId();
        Optional<Player> onlineOrOpenInv = playerLookup.apply(player);
        boolean offline = onlineOrOpenInv.map(p -> !p.isOnline()).orElse(true);

        if (onlineOrOpenInv.isEmpty() || settings().defaultDestination == Settings.DefaultDestination.WALLET) {
            db().depositUserWallet(uuid, amount, offline);
            return createResponse(amount, getBalance(player), true);
        }

        int items = addCurrency(onlineOrOpenInv.get(), settings().getDefaultCurrency(), (int) Math.floor(amount));
        if (items > 0) {
            db().depositUserWallet(uuid, items);
        }
        if (offline) {
            db().addOfflineTransaction(uuid, amount);
        }
        return createResponse(amount, getBalance(player), true);
    }

    @Override
    public EconomyResponse depositPlayer(OfflinePlayer player, String worldName, double amount) {
        return depositPlayer(player, amount);
    }

    @Override
    public EconomyResponse createBank(String name, OfflinePlayer player) {
        if (!db().createBank(name)) {
            return new EconomyResponse(0, 0, EconomyResponse.ResponseType.FAILURE, "Bank already exists");
        }
        db().addOwner(name, player.getUniqueId());
        return createResponse(0, 0, true);
    }

    @Override
    public EconomyResponse deleteBank(String name) {
        if (db().getBank(name).isEmpty()) {
            return new EconomyResponse(0, 0, EconomyResponse.ResponseType.FAILURE, "Bank does not exist");
        }
        db().deleteBank(name);
        return createResponse(0, 0, true);
    }

    @Override
    public EconomyResponse bankBalance(String name) {
        return db().getBank(name)
                .map(bank -> createResponse(bank.balance(), bank.balance(), true))
                .orElseGet(() -> new EconomyResponse(0, 0, EconomyResponse.ResponseType.FAILURE, "Bank does not exist"));
    }

    @Override
    public EconomyResponse bankHas(String name, double amount) {
        final var bank = db().getBank(name);
        if (bank.isEmpty()) {
            return new EconomyResponse(0, 0, EconomyResponse.ResponseType.FAILURE, "Bank does not exist");
        }
        final double balance = bank.get().balance();
        if (!Double.isFinite(amount) || amount < 0) {
            return new EconomyResponse(0, balance, EconomyResponse.ResponseType.FAILURE, "Amount must be a finite non-negative number");
        }
        return balance >= amount
                ? createResponse(amount, balance, true)
                : new EconomyResponse(0, balance, EconomyResponse.ResponseType.FAILURE, "Insufficient funds");
    }

    @Override
    public EconomyResponse bankWithdraw(String name, double amount) {
        EconomyResponse invalid = validatePositiveAmount(amount);
        if (invalid != null) {
            return invalid;
        }
        boolean succeeded = db().withdrawBank(name, amount);
        final var bank = db().getBank(name);
        if (bank.isEmpty()) {
            return new EconomyResponse(0, 0, EconomyResponse.ResponseType.FAILURE, "Bank does not exist");
        }
        if (!succeeded) {
            return new EconomyResponse(0, bank.get().balance(), EconomyResponse.ResponseType.FAILURE, "Insufficient funds");
        }
        return createResponse(amount, bank.get().balance(), true);
    }

    @Override
    public EconomyResponse bankDeposit(String name, double amount) {
        EconomyResponse invalid = validatePositiveAmount(amount);
        if (invalid != null) {
            return invalid;
        }
        if (!db().depositBank(name, amount)) {
            return new EconomyResponse(0, 0, EconomyResponse.ResponseType.FAILURE, "Bank does not exist");
        }
        double balance = db().getBank(name).map(Bank::balance).orElse(0.0);
        return createResponse(amount, balance, true);
    }

    @Override
    public EconomyResponse isBankOwner(String name, OfflinePlayer player) {
        return createResponse(-1, -1, db().getOwners(name).stream().anyMatch(owner -> owner.getUuid().equals(player.getUniqueId())));
    }

    @Override
    public EconomyResponse isBankMember(String name, OfflinePlayer player) {
        return createResponse(-1, -1, db().getMembers(name).stream().anyMatch(member -> member.getUuid().equals(player.getUniqueId())));
    }

    @Override
    public List<String> getBanks() {
        return db().getBanks().stream().map(Bank::name).toList();
    }

    @Override
    public boolean createPlayerAccount(OfflinePlayer player) {
        return db().createUser(player.getUniqueId());
    }

    @Override
    public boolean createPlayerAccount(OfflinePlayer player, String worldName) {
        return createPlayerAccount(player);
    }
}
