package net.sabafly.emeraldbank.commands;

import com.mojang.brigadier.StringReader;
import com.mojang.brigadier.arguments.ArgumentType;
import com.mojang.brigadier.arguments.StringArgumentType;
import com.mojang.brigadier.context.CommandContext;
import com.mojang.brigadier.exceptions.CommandSyntaxException;
import com.mojang.brigadier.suggestion.Suggestions;
import com.mojang.brigadier.suggestion.SuggestionsBuilder;
import io.papermc.paper.command.brigadier.CommandSourceStack;
import io.papermc.paper.command.brigadier.argument.CustomArgumentType;
import net.sabafly.emeraldbank.EmeraldBank;
import net.sabafly.emeraldbank.bank.Bank;
import net.sabafly.emeraldbank.bank.Economy;
import net.sabafly.emeraldbank.database.Database;
import org.bukkit.entity.Player;
import org.jetbrains.annotations.NotNull;

import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.function.Supplier;

public class BankAccountArgumentType implements CustomArgumentType<String, String> {
    private final Supplier<Economy> economySupplier;
    private final Supplier<Database> databaseSupplier;

    public BankAccountArgumentType() {
        this(EmeraldBank::economy, EmeraldBank::database);
    }

    BankAccountArgumentType(@NotNull Supplier<Economy> economySupplier, @NotNull Supplier<Database> databaseSupplier) {
        this.economySupplier = economySupplier;
        this.databaseSupplier = databaseSupplier;
    }

    @Override
    public @NotNull String parse(@NotNull StringReader reader) throws CommandSyntaxException {
        String account = reader.readUnquotedString();
        if (!economySupplier.get().getBanks().contains(account)) {
            throw CommandSyntaxException.BUILT_IN_EXCEPTIONS.dispatcherUnknownCommand().createWithContext(reader);
        }
        return account;
    }

    @Override
    public <S> @NotNull CompletableFuture<Suggestions> listSuggestions(final @NotNull CommandContext<S> context, final @NotNull SuggestionsBuilder builder) {
        Economy economy = economySupplier.get();
        if (!economy.hasBankSupport())
            return builder.buildFuture();
        if (!(context.getSource() instanceof CommandSourceStack source))
            return builder.buildFuture();
        final String remaining = builder.getRemaining();
        final List<String> banks;
        if (!(source.getSender() instanceof Player player) || player.hasPermission("emeraldbank.admin")) {
            banks = economy.getBanks();
        } else {
            banks = databaseSupplier.get().getBanksByMember(player.getUniqueId()).stream()
                    .map(Bank::name)
                    .toList();
        }
        banks.stream()
                .filter(bank -> bank.startsWith(remaining))
                .forEach(builder::suggest);
        return builder.buildFuture();
    }

    @Override
    public @NotNull ArgumentType<String> getNativeType() {
        return StringArgumentType.word();
    }
}
