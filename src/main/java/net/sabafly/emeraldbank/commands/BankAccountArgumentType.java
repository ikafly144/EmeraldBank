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
import net.sabafly.emeraldbank.bank.Economy;
import org.bukkit.command.CommandSender;
import org.jetbrains.annotations.NotNull;

import java.util.List;
import java.util.concurrent.CompletableFuture;

import static net.sabafly.emeraldbank.EmeraldBank.economy;

public class BankAccountArgumentType implements CustomArgumentType<String, String> {
    @Override
    public @NotNull String parse(@NotNull StringReader reader) throws CommandSyntaxException {
        String account = reader.readUnquotedString();
        if (!economy().getBanks().contains(account)) {
            throw CommandSyntaxException.BUILT_IN_EXCEPTIONS.dispatcherUnknownCommand().createWithContext(reader);
        }
        return account;
    }

    @Override
    public <S> @NotNull CompletableFuture<Suggestions> listSuggestions(final @NotNull CommandContext<S> context, final @NotNull SuggestionsBuilder builder) {
        if (!(context.getSource() instanceof CommandSourceStack source))
            return builder.buildFuture();
        getSuggestedBanks(source.getSender(), builder.getRemaining(), economy())
                .forEach(builder::suggest);
        return builder.buildFuture();
    }

    static List<String> getSuggestedBanks(CommandSender sender, String remaining, Economy economy) {
        if (!economy.hasBankSupport())
            return List.of();
        return economy.getBanks().stream()
                .filter(bank -> bank.startsWith(remaining))
                .filter(bank -> BankCommand.canAccessBankAsMember(sender, bank, economy))
                .toList();
    }

    @Override
    public @NotNull ArgumentType<String> getNativeType() {
        return StringArgumentType.word();
    }
}
