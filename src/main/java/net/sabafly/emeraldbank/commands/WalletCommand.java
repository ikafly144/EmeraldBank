package net.sabafly.emeraldbank.commands;

import com.mojang.brigadier.arguments.IntegerArgumentType;
import com.mojang.brigadier.context.CommandContext;
import com.mojang.brigadier.tree.LiteralCommandNode;
import io.papermc.paper.command.brigadier.CommandSourceStack;
import io.papermc.paper.command.brigadier.Commands;
import io.papermc.paper.command.brigadier.argument.ArgumentTypes;
import io.papermc.paper.command.brigadier.argument.resolvers.selector.PlayerSelectorArgumentResolver;
import net.kyori.adventure.text.minimessage.tag.resolver.Placeholder;
import org.bukkit.OfflinePlayer;
import org.bukkit.entity.Player;

import java.util.Objects;

import static net.kyori.adventure.text.minimessage.MiniMessage.miniMessage;
import static net.sabafly.emeraldbank.EmeraldBank.config;
import static net.sabafly.emeraldbank.EmeraldBank.database;
import static net.sabafly.emeraldbank.util.EmeraldUtils.*;
import static net.sabafly.emeraldbank.util.PlayerInventoryUtils.*;

public class WalletCommand {
    public static LiteralCommandNode<CommandSourceStack> command() {
        return Commands.literal("wallet")
                .then(Commands.literal("balance")
                        .requires(context -> context.getSender().hasPermission("emeraldbank.wallet.balance"))
                        .executes(context -> {
                            if (!(context.getSource().getExecutor() instanceof Player player))
                                throw net.minecraft.commands.CommandSourceStack.ERROR_NOT_PLAYER.create();
                            return printWallet(context, player);
                        })
                        .then(Commands.argument("player", ArgumentTypes.player())
                                .requires(context -> context.getSender().hasPermission("emeraldbank.wallet.balance.all"))
                                .executes(context -> {
                                    final Player target = context.getArgument("player", PlayerSelectorArgumentResolver.class).resolve(context.getSource()).getFirst();
                                    return printWallet(context, target);
                                })
                                .build())
                        .build())
                .then(Commands.literal("add")
                        .requires(context -> context.getSender().hasPermission("emeraldbank.wallet.add"))
                        .then(Commands.argument("amount", IntegerArgumentType.integer(1))
                                .requires(context -> context.getSender().hasPermission("emeraldbank.wallet.add"))
                                .executes(context -> {
                                    if (!(context.getSource().getExecutor() instanceof Player player))
                                        throw net.minecraft.commands.CommandSourceStack.ERROR_NOT_PLAYER.create();
                                    int amount = context.getArgument("amount", Integer.class);
                                    if (getCurrencyCount(player, config().getDefaultCurrency()) < amount)
                                        throw createCommandException(getMessages().errorAddWallet, tagResolver("value", formatCurrency(amount)), tagResolver("player", player.name()));
                                    amount = removeCurrency(player, config().getDefaultCurrency(), amount);
                                    if (amount > 0) {
                                        database().depositUserWallet(player.getUniqueId(), amount);
                                    }
                                    context.getSource().getSender().sendMessage(miniMessage().deserialize(getMessages().addWallet, tagResolver("value", formatCurrency(amount)), tagResolver("player", player.name())));
                                    return amount;
                                })
                        )
                        .then(Commands.literal("all")
                                .requires(context -> context.getSender().hasPermission("emeraldbank.wallet.add"))
                                .executes(context -> {
                                    if (!(context.getSource().getExecutor() instanceof Player player))
                                        throw net.minecraft.commands.CommandSourceStack.ERROR_NOT_PLAYER.create();
                                    int count = getCurrencyCount(player, config().getDefaultCurrency());
                                    count = removeCurrency(player, config().getDefaultCurrency(), count);
                                    if (count > 0) {
                                        database().depositUserWallet(player.getUniqueId(), count);
                                    }
                                    context.getSource().getSender().sendMessage(miniMessage().deserialize(getMessages().addWallet, tagResolver("value", formatCurrency(count)), tagResolver("player", player.name())));
                                    return count;
                                })
                                .build())
                        .build())
                .then(Commands.literal("withdraw")
                        .requires(context -> context.getSender().hasPermission("emeraldbank.wallet.withdraw"))
                        .then(Commands.argument("amount", IntegerArgumentType.integer(1))
                                .requires(context -> context.getSender().hasPermission("emeraldbank.wallet.withdraw"))
                                .executes(context -> {
                                    if (!(context.getSource().getExecutor() instanceof Player player))
                                        throw net.minecraft.commands.CommandSourceStack.ERROR_NOT_PLAYER.create();
                                    int amount = context.getArgument("amount", Integer.class);
                                    if (!database().withdrawUserWallet(player.getUniqueId(), amount))
                                        throw createCommandException(getMessages().errorWithdrawWallet, tagResolver("value", formatCurrency(amount)), tagResolver("player", player.name()));
                                    // 余り
                                    int remaining;
                                    try {
                                        remaining = addCurrency(player, config().getDefaultCurrency(), amount);
                                    } catch (RuntimeException e) {
                                        database().depositUserWallet(player.getUniqueId(), amount);
                                        throw e;
                                    }
                                    if (remaining > 0) {
                                        database().depositUserWallet(player.getUniqueId(), remaining);
                                    }
                                    amount -= remaining;
                                    context.getSource().getSender().sendMessage(miniMessage().deserialize(getMessages().withdrawWallet, tagResolver("value", formatCurrency(amount)), tagResolver("player", player.name())));
                                    return amount;
                                })
                        )
                        .build())
                .build();
    }

    static int printWallet(CommandContext<CommandSourceStack> context, OfflinePlayer player) {
        final double balance = database().getUser(player.getUniqueId()).wallet();
        context.getSource().getSender().sendMessage(miniMessage().deserialize(getMessages().wallet,
                Placeholder.unparsed("player", Objects.requireNonNull(player.getName())),
                tagResolver("value", formatCurrency(balance))));
        return (int) balance;
    }

}
