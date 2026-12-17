package net.sabafly.emeraldbank.bank;

import net.kyori.adventure.text.Component;
import net.milkbowl.vault.economy.EconomyResponse;
import net.sabafly.emeraldbank.EmeraldBank;
import net.sabafly.emeraldbank.database.Database;
import org.bukkit.OfflinePlayer;

import java.util.List;
import java.util.Objects;
import java.util.function.Supplier;

import static net.kyori.adventure.text.minimessage.MiniMessage.miniMessage;
import static net.kyori.adventure.text.serializer.plain.PlainTextComponentSerializer.plainText;
import static net.sabafly.emeraldbank.EmeraldBank.config;
import static net.sabafly.emeraldbank.util.EmeraldUtils.tagResolver;

public class Economy extends VaultEconomy {

    private final Supplier<Database> databaseSupplier;

    public Economy() {
        this(EmeraldBank::database);
    }

    Economy(Supplier<Database> databaseSupplier) {
        this.databaseSupplier = Objects.requireNonNull(databaseSupplier, "databaseSupplier");
    }

    private Database db() {
        return databaseSupplier.get();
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
        return config().banking.enabled;
    }

    @Override
    public int fractionalDigits() {
        return 0;
    }

    @Override
    public String format(double amount) {
        return plainText().serialize(
                miniMessage().deserialize(config().messages.economyFormat, tagResolver("value", Component.text((int) amount)), tagResolver("currency", miniMessage().deserialize((amount == 1 ? currencyNameSingular() : currencyNamePlural()))))
        );
    }

    @Override
    public String currencyNamePlural() {
        return config().getDefaultCurrency().namePlural;
    }

    @Override
    public String currencyNameSingular() {
        return config().getDefaultCurrency().name;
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
        return db().getUser(player.getUniqueId()).balance();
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
        return db().getUser(player.getUniqueId()).balance() >= amount;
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
        User user = db().getUser(player.getUniqueId());
        boolean succeed = user.withdraw(amount);
        if (!succeed) {
            return new EconomyResponse(0, user.balance(), EconomyResponse.ResponseType.FAILURE, "Insufficient funds");
        }
        db().saveUser(user);
        return createResponse(amount, user.balance(), true);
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
        User user = db().getUser(player.getUniqueId());
        user.deposit(amount);
        db().saveUser(user);
        return createResponse(amount, user.balance(), true);
    }

    @Override
    public EconomyResponse depositPlayer(OfflinePlayer player, String worldName, double amount) {
        return depositPlayer(player, amount);
    }

    @Override
    public EconomyResponse createBank(String name, OfflinePlayer player) {
        if (db().getBank(name).isPresent()) {
            return new EconomyResponse(0, 0, EconomyResponse.ResponseType.FAILURE, "Bank already exists");
        }
        Bank bank = new Bank(name, 0);
        db().saveBank(bank);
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
        final var bank = db().getBank(name);
        if (bank.isEmpty()) {
            return new EconomyResponse(0, 0, EconomyResponse.ResponseType.FAILURE, "Bank does not exist");
        }
        final var bankAccount = bank.get();
        if (!bankAccount.withdraw(amount)) {
            return new EconomyResponse(0, bankAccount.balance(), EconomyResponse.ResponseType.FAILURE, "Insufficient funds");
        }
        db().saveBank(bankAccount);
        return createResponse(amount, bankAccount.balance(), true);
    }

    @Override
    public EconomyResponse bankDeposit(String name, double amount) {
        EconomyResponse invalid = validatePositiveAmount(amount);
        if (invalid != null) {
            return invalid;
        }
        final var bank = db().getBank(name);
        if (bank.isEmpty()) {
            return new EconomyResponse(0, 0, EconomyResponse.ResponseType.FAILURE, "Bank does not exist");
        }
        final var bankAccount = bank.get();
        if (!bankAccount.deposit(amount)) {
            return new EconomyResponse(0, bankAccount.balance(), EconomyResponse.ResponseType.FAILURE, "Amount must be a finite positive number");
        }
        db().saveBank(bankAccount);
        return createResponse(amount, bankAccount.balance(), true);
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
        if (db().existsUser(player.getUniqueId())) {
            return false;
        }
        db().saveUser(new User(player.getUniqueId(), 0, false, null));
        return true;
    }

    @Override
    public boolean createPlayerAccount(OfflinePlayer player, String worldName) {
        return createPlayerAccount(player);
    }
}
