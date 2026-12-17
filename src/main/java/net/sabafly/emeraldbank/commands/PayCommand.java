package net.sabafly.emeraldbank.commands;

import com.mojang.brigadier.arguments.IntegerArgumentType;
import com.mojang.brigadier.arguments.StringArgumentType;
import com.mojang.brigadier.context.CommandContext;
import com.mojang.brigadier.exceptions.CommandSyntaxException;
import com.mojang.brigadier.tree.LiteralCommandNode;
import io.papermc.paper.command.brigadier.CommandSourceStack;
import io.papermc.paper.command.brigadier.Commands;
import net.kyori.adventure.text.Component;
import net.sabafly.emeraldbank.util.PayUtils;
import org.bukkit.Bukkit;
import org.bukkit.OfflinePlayer;
import org.bukkit.entity.Player;
import static net.sabafly.emeraldbank.EmeraldBank.*;
import static net.sabafly.emeraldbank.util.EmeraldUtils.*;

public class PayCommand {
    public static LiteralCommandNode<CommandSourceStack> command() {
        return Commands.literal("pay")
                        .requires(context -> context.getSender().hasPermission("emeraldbank.pay"))
                        .then(
                                Commands.argument("target", StringArgumentType.word())
                                        .requires(context -> context.getSender().hasPermission("emeraldbank.pay") && context.getSender() instanceof Player)
                                        .then(
                                                Commands.argument("amount", IntegerArgumentType.integer(1))
                                                        .requires(context -> context.getSender().hasPermission("emeraldbank.pay"))
                                                        .executes(context -> {
                                                            if (!(context.getSource().getExecutor() instanceof Player player))
                                                                throw net.minecraft.commands.CommandSourceStack.ERROR_NOT_PLAYER.create();
                                                            final OfflinePlayer target = getTargetPlayer(context);
                                                            final int amount = context.getArgument("amount", Integer.class);
                                                            return PayUtils.payPlayer(context, amount, player, target);
                                                        })
                                                        .build()
                                        )
                                        .then(
                                                Commands.literal("all")
                                                        .requires(context -> context.getSender().hasPermission("emeraldbank.pay"))
                                                        .executes(context -> {
                                                            if (!(context.getSource().getExecutor() instanceof Player player))
                                                                throw net.minecraft.commands.CommandSourceStack.ERROR_NOT_PLAYER.create();
                                                            final OfflinePlayer target = getTargetPlayer(context);
                                                            final int amount = (int) economy().getBalance(player);
                                                            return PayUtils.payPlayer(context, amount, player, target);
                                                        })
                                        )
                                        .build()
                        )
                        .build();
    }

    private static OfflinePlayer getTargetPlayer(CommandContext<CommandSourceStack> context) throws CommandSyntaxException {
        final String target = context.getArgument("target", String.class);
        final OfflinePlayer offlinePlayer = Bukkit.getOfflinePlayerIfCached(target);
        if (offlinePlayer == null || !database().existsUser(offlinePlayer.getUniqueId())) {
            throw createCommandException(getMessages().errorPlayerNotFound, tagResolver("player", Component.text(target)));
        }
        return offlinePlayer;
    }

}
