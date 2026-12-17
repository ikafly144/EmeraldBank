package net.sabafly.emeraldbank.commands;

import com.mojang.brigadier.CommandDispatcher;
import com.mojang.brigadier.LiteralMessage;
import com.mojang.brigadier.exceptions.CommandSyntaxException;
import com.mojang.brigadier.exceptions.SimpleCommandExceptionType;
import io.papermc.paper.command.brigadier.CommandSourceStack;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.minimessage.tag.resolver.TagResolver;
import net.sabafly.emeraldbank.EmeraldBank;
import net.sabafly.emeraldbank.bank.Economy;
import net.sabafly.emeraldbank.configuration.Settings;
import net.sabafly.emeraldbank.database.Database;
import net.sabafly.emeraldbank.util.EmeraldUtils;
import net.sabafly.emeraldbank.util.PayUtils;
import org.bukkit.Bukkit;
import org.bukkit.OfflinePlayer;
import org.bukkit.entity.Player;
import org.junit.jupiter.api.Test;
import org.mockito.MockedStatic;

import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.mockStatic;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class PayCommandTest {

    private static CommandDispatcher<CommandSourceStack> createDispatcher() {
        CommandDispatcher<CommandSourceStack> dispatcher = new CommandDispatcher<>();
        dispatcher.getRoot().addChild(PayCommand.command());
        return dispatcher;
    }

    private static CommandSourceStack createPlayerSource(Player sender) {
        CommandSourceStack source = mock(CommandSourceStack.class);
        when(source.getSender()).thenReturn(sender);
        when(source.getExecutor()).thenReturn(sender);
        when(sender.hasPermission("emeraldbank.pay")).thenReturn(true);
        return source;
    }

    private static void stubPlayerNotFoundError(MockedStatic<EmeraldUtils> emeraldUtils, Settings.Messages messages) {
        emeraldUtils.when(EmeraldUtils::getMessages).thenReturn(messages);
        emeraldUtils.when(() -> EmeraldUtils.tagResolver(anyString(), any(Component.class)))
                .thenReturn(TagResolver.empty());
        emeraldUtils.when(() -> EmeraldUtils.createCommandException(eq(messages.errorPlayerNotFound), any(TagResolver[].class)))
                .thenAnswer(inv -> new SimpleCommandExceptionType(new LiteralMessage(messages.errorPlayerNotFound)).create());
    }

    @Test
    void payAmountFailsFastForUncachedPlayerWithoutBlockingLookup() {
        CommandDispatcher<CommandSourceStack> dispatcher = createDispatcher();
        Player sender = mock(Player.class);
        CommandSourceStack source = createPlayerSource(sender);
        Database database = mock(Database.class);
        Settings.Messages messages = new Settings.Messages();

        try (MockedStatic<Bukkit> bukkit = mockStatic(Bukkit.class);
             MockedStatic<EmeraldBank> emeraldBank = mockStatic(EmeraldBank.class);
             MockedStatic<EmeraldUtils> emeraldUtils = mockStatic(EmeraldUtils.class);
             MockedStatic<PayUtils> payUtils = mockStatic(PayUtils.class)) {

            bukkit.when(() -> Bukkit.getOfflinePlayerIfCached("UncachedUser")).thenReturn(null);
            emeraldBank.when(EmeraldBank::database).thenReturn(database);
            stubPlayerNotFoundError(emeraldUtils, messages);

            CommandSyntaxException exception = assertThrows(
                    CommandSyntaxException.class,
                    () -> dispatcher.execute("pay UncachedUser 10", source)
            );

            assertEquals(messages.errorPlayerNotFound, exception.getRawMessage().getString());
            bukkit.verify(() -> Bukkit.getOfflinePlayerIfCached("UncachedUser"));
            bukkit.verify(() -> Bukkit.getOfflinePlayer(anyString()), never());
            verify(database, never()).existsUser(any());
            payUtils.verify(() -> PayUtils.payPlayer(any(), anyInt(), any(), any()), never());
        }
    }

    @Test
    void payAllFailsFastForUncachedPlayerWithoutBlockingLookup() {
        CommandDispatcher<CommandSourceStack> dispatcher = createDispatcher();
        Player sender = mock(Player.class);
        CommandSourceStack source = createPlayerSource(sender);
        Database database = mock(Database.class);
        Settings.Messages messages = new Settings.Messages();

        try (MockedStatic<Bukkit> bukkit = mockStatic(Bukkit.class);
             MockedStatic<EmeraldBank> emeraldBank = mockStatic(EmeraldBank.class);
             MockedStatic<EmeraldUtils> emeraldUtils = mockStatic(EmeraldUtils.class);
             MockedStatic<PayUtils> payUtils = mockStatic(PayUtils.class)) {

            bukkit.when(() -> Bukkit.getOfflinePlayerIfCached("UncachedUser")).thenReturn(null);
            emeraldBank.when(EmeraldBank::database).thenReturn(database);
            stubPlayerNotFoundError(emeraldUtils, messages);

            CommandSyntaxException exception = assertThrows(
                    CommandSyntaxException.class,
                    () -> dispatcher.execute("pay UncachedUser all", source)
            );

            assertEquals(messages.errorPlayerNotFound, exception.getRawMessage().getString());
            bukkit.verify(() -> Bukkit.getOfflinePlayerIfCached("UncachedUser"));
            bukkit.verify(() -> Bukkit.getOfflinePlayer(anyString()), never());
            verify(database, never()).existsUser(any());
            payUtils.verify(() -> PayUtils.payPlayer(any(), anyInt(), any(), any()), never());
        }
    }

    @Test
    void payAmountFailsFastForCachedPlayerMissingFromDatabase() {
        CommandDispatcher<CommandSourceStack> dispatcher = createDispatcher();
        Player sender = mock(Player.class);
        CommandSourceStack source = createPlayerSource(sender);
        OfflinePlayer cachedTarget = mock(OfflinePlayer.class);
        UUID targetId = UUID.randomUUID();
        when(cachedTarget.getUniqueId()).thenReturn(targetId);
        Database database = mock(Database.class);
        when(database.existsUser(targetId)).thenReturn(false);
        Settings.Messages messages = new Settings.Messages();

        try (MockedStatic<Bukkit> bukkit = mockStatic(Bukkit.class);
             MockedStatic<EmeraldBank> emeraldBank = mockStatic(EmeraldBank.class);
             MockedStatic<EmeraldUtils> emeraldUtils = mockStatic(EmeraldUtils.class);
             MockedStatic<PayUtils> payUtils = mockStatic(PayUtils.class)) {

            bukkit.when(() -> Bukkit.getOfflinePlayerIfCached("CachedNoDb")).thenReturn(cachedTarget);
            emeraldBank.when(EmeraldBank::database).thenReturn(database);
            stubPlayerNotFoundError(emeraldUtils, messages);

            CommandSyntaxException exception = assertThrows(
                    CommandSyntaxException.class,
                    () -> dispatcher.execute("pay CachedNoDb 25", source)
            );

            assertEquals(messages.errorPlayerNotFound, exception.getRawMessage().getString());
            bukkit.verify(() -> Bukkit.getOfflinePlayerIfCached("CachedNoDb"));
            bukkit.verify(() -> Bukkit.getOfflinePlayer(anyString()), never());
            verify(database).existsUser(targetId);
            payUtils.verify(() -> PayUtils.payPlayer(any(), anyInt(), any(), any()), never());
        }
    }

    @Test
    void payAmountSucceedsForCachedDatabaseUser() throws Exception {
        CommandDispatcher<CommandSourceStack> dispatcher = createDispatcher();
        Player sender = mock(Player.class);
        CommandSourceStack source = createPlayerSource(sender);
        OfflinePlayer cachedTarget = mock(OfflinePlayer.class);
        UUID targetId = UUID.randomUUID();
        when(cachedTarget.getUniqueId()).thenReturn(targetId);
        Database database = mock(Database.class);
        when(database.existsUser(targetId)).thenReturn(true);

        try (MockedStatic<Bukkit> bukkit = mockStatic(Bukkit.class);
             MockedStatic<EmeraldBank> emeraldBank = mockStatic(EmeraldBank.class);
             MockedStatic<PayUtils> payUtils = mockStatic(PayUtils.class)) {

            bukkit.when(() -> Bukkit.getOfflinePlayerIfCached("CachedUser")).thenReturn(cachedTarget);
            emeraldBank.when(EmeraldBank::database).thenReturn(database);
            payUtils.when(() -> PayUtils.payPlayer(any(), eq(50), eq(sender), eq(cachedTarget))).thenReturn(50);

            int result = dispatcher.execute("pay CachedUser 50", source);

            assertEquals(50, result);
            bukkit.verify(() -> Bukkit.getOfflinePlayerIfCached("CachedUser"));
            bukkit.verify(() -> Bukkit.getOfflinePlayer(anyString()), never());
            verify(database).existsUser(targetId);
            payUtils.verify(() -> PayUtils.payPlayer(any(), eq(50), eq(sender), eq(cachedTarget)));
        }
    }

    @Test
    void payAllSucceedsForCachedDatabaseUser() throws Exception {
        CommandDispatcher<CommandSourceStack> dispatcher = createDispatcher();
        Player sender = mock(Player.class);
        CommandSourceStack source = createPlayerSource(sender);
        OfflinePlayer cachedTarget = mock(OfflinePlayer.class);
        UUID targetId = UUID.randomUUID();
        when(cachedTarget.getUniqueId()).thenReturn(targetId);
        Database database = mock(Database.class);
        when(database.existsUser(targetId)).thenReturn(true);
        Economy economy = mock(Economy.class);
        when(economy.getBalance(sender)).thenReturn(120.0);

        try (MockedStatic<Bukkit> bukkit = mockStatic(Bukkit.class);
             MockedStatic<EmeraldBank> emeraldBank = mockStatic(EmeraldBank.class);
             MockedStatic<PayUtils> payUtils = mockStatic(PayUtils.class)) {

            bukkit.when(() -> Bukkit.getOfflinePlayerIfCached("CachedUser")).thenReturn(cachedTarget);
            emeraldBank.when(EmeraldBank::database).thenReturn(database);
            emeraldBank.when(EmeraldBank::economy).thenReturn(economy);
            payUtils.when(() -> PayUtils.payPlayer(any(), eq(120), eq(sender), eq(cachedTarget))).thenReturn(120);

            int result = dispatcher.execute("pay CachedUser all", source);

            assertEquals(120, result);
            bukkit.verify(() -> Bukkit.getOfflinePlayerIfCached("CachedUser"));
            bukkit.verify(() -> Bukkit.getOfflinePlayer(anyString()), never());
            verify(database).existsUser(targetId);
            payUtils.verify(() -> PayUtils.payPlayer(any(), eq(120), eq(sender), eq(cachedTarget)));
        }
    }
}
