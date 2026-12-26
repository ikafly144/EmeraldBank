package net.sabafly.emeraldbank;

import com.mojang.brigadier.CommandDispatcher;
import com.mojang.brigadier.exceptions.CommandSyntaxException;
import io.papermc.paper.command.brigadier.CommandSourceStack;
import net.milkbowl.vault.economy.EconomyResponse;
import net.sabafly.emeraldbank.bank.Economy;
import net.sabafly.emeraldbank.bank.User;
import net.sabafly.emeraldbank.bank.VaultEconomy;
import net.sabafly.emeraldbank.commands.PayCommand;
import net.sabafly.emeraldbank.configuration.Settings;
import net.sabafly.emeraldbank.database.Database;
import net.sabafly.emeraldbank.placeholder.EmeraldBankPlaceholderExpansion;
import net.sabafly.emeraldbank.util.PayUtils;
import org.bukkit.Bukkit;
import org.bukkit.OfflinePlayer;
import org.bukkit.Server;
import org.bukkit.entity.Player;
import org.junit.jupiter.api.Test;
import org.mockito.MockedStatic;

import java.util.List;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

class CachedLookupRegressionTest {

    private static Settings testSettings() {
        Settings settings = mock(Settings.class);
        settings.messages = new Settings.Messages();
        return settings;
    }

    @Test
    void payCommandRejectsUncachedPlayerWithSingleCachedLookup() {
        Database mockDb = mock(Database.class);
        Settings settings = testSettings();
        Player sender = mock(Player.class);
        when(sender.hasPermission("emeraldbank.pay")).thenReturn(true);

        CommandSourceStack source = mock(CommandSourceStack.class);
        when(source.getSender()).thenReturn(sender);
        when(source.getExecutor()).thenReturn(sender);

        CommandDispatcher<CommandSourceStack> dispatcher = new CommandDispatcher<>();
        dispatcher.getRoot().addChild(PayCommand.command());

        try (MockedStatic<Bukkit> bukkit = mockStatic(Bukkit.class);
             MockedStatic<EmeraldBank> pluginStatic = mockStatic(EmeraldBank.class)) {
            pluginStatic.when(EmeraldBank::database).thenReturn(mockDb);
            pluginStatic.when(EmeraldBank::config).thenReturn(settings);
            bukkit.when(() -> Bukkit.getOfflinePlayerIfCached("GhostPlayer")).thenReturn(null);
            bukkit.when(() -> Bukkit.getOfflinePlayer(anyString()))
                    .thenThrow(new AssertionError("Must not call blocking Bukkit.getOfflinePlayer(String)"));

            assertThrows(CommandSyntaxException.class, () -> dispatcher.execute("pay GhostPlayer 10", source));
            assertThrows(CommandSyntaxException.class, () -> dispatcher.execute("pay GhostPlayer all", source));

            bukkit.verify(() -> Bukkit.getOfflinePlayerIfCached("GhostPlayer"), times(2));
            verifyNoInteractions(mockDb);
        }
    }

    @Test
    void payCommandUsesSingleCachedLookupForCachedPlayer() throws Exception {
        Database mockDb = mock(Database.class);
        Economy mockEconomy = mock(Economy.class);
        Settings settings = testSettings();
        Player sender = mock(Player.class);
        when(sender.hasPermission("emeraldbank.pay")).thenReturn(true);
        when(mockEconomy.getBalance(sender)).thenReturn(50.0);

        UUID targetId = UUID.randomUUID();
        OfflinePlayer cachedTarget = mock(OfflinePlayer.class);
        when(cachedTarget.getUniqueId()).thenReturn(targetId);
        when(mockDb.existsUser(targetId)).thenReturn(true);

        CommandSourceStack source = mock(CommandSourceStack.class);
        when(source.getSender()).thenReturn(sender);
        when(source.getExecutor()).thenReturn(sender);

        CommandDispatcher<CommandSourceStack> dispatcher = new CommandDispatcher<>();
        dispatcher.getRoot().addChild(PayCommand.command());

        try (MockedStatic<Bukkit> bukkit = mockStatic(Bukkit.class);
             MockedStatic<EmeraldBank> pluginStatic = mockStatic(EmeraldBank.class);
             MockedStatic<PayUtils> payUtils = mockStatic(PayUtils.class)) {
            pluginStatic.when(EmeraldBank::database).thenReturn(mockDb);
            pluginStatic.when(EmeraldBank::economy).thenReturn(mockEconomy);
            pluginStatic.when(EmeraldBank::config).thenReturn(settings);
            bukkit.when(() -> Bukkit.getOfflinePlayerIfCached("Alice")).thenReturn(cachedTarget);
            bukkit.when(() -> Bukkit.getOfflinePlayer(anyString()))
                    .thenThrow(new AssertionError("Must not call blocking Bukkit.getOfflinePlayer(String)"));
            payUtils.when(() -> PayUtils.payPlayer(any(), eq(25), eq(sender), eq(cachedTarget))).thenReturn(25);
            payUtils.when(() -> PayUtils.payPlayer(any(), eq(50), eq(sender), eq(cachedTarget))).thenReturn(50);

            assertEquals(25, dispatcher.execute("pay Alice 25", source));
            assertEquals(50, dispatcher.execute("pay Alice all", source));

            bukkit.verify(() -> Bukkit.getOfflinePlayerIfCached("Alice"), times(2));
            payUtils.verify(() -> PayUtils.payPlayer(any(), eq(25), eq(sender), eq(cachedTarget)), times(1));
            payUtils.verify(() -> PayUtils.payPlayer(any(), eq(50), eq(sender), eq(cachedTarget)), times(1));
        }
    }

    @Test
    void placeholderExpansionUsesCachedLookupAndReturnsFormattedZeroOnMiss() {
        EmeraldBank plugin = mock(EmeraldBank.class);
        Server server = mock(Server.class);
        when(plugin.getServer()).thenReturn(server);

        Database mockDb = mock(Database.class);
        Economy mockEconomy = mock(Economy.class);
        when(mockEconomy.format(0)).thenReturn("0 Emeralds");
        when(mockEconomy.format(35.0)).thenReturn("35 Emeralds");

        UUID cachedId = UUID.randomUUID();
        OfflinePlayer cachedPlayer = mock(OfflinePlayer.class);
        when(cachedPlayer.getUniqueId()).thenReturn(cachedId);
        when(mockDb.getUser(cachedId)).thenReturn(new User(cachedId, 35.0, false, null));

        when(server.getOfflinePlayerIfCached("Missing")).thenReturn(null);
        when(server.getOfflinePlayerIfCached("Alice")).thenReturn(cachedPlayer);
        when(server.getOfflinePlayer(anyString()))
                .thenThrow(new AssertionError("Must not call blocking Server.getOfflinePlayer(String)"));

        io.papermc.paper.threadedregions.scheduler.AsyncScheduler asyncScheduler =
                mock(io.papermc.paper.threadedregions.scheduler.AsyncScheduler.class);
        java.util.List<java.util.function.Consumer<io.papermc.paper.threadedregions.scheduler.ScheduledTask>> asyncTasks =
                new java.util.ArrayList<>();
        when(asyncScheduler.runNow(eq(plugin), any())).thenAnswer(inv -> {
            asyncTasks.add(inv.getArgument(1));
            return mock(io.papermc.paper.threadedregions.scheduler.ScheduledTask.class);
        });

        EmeraldBankPlaceholderExpansion expansion = new EmeraldBankPlaceholderExpansion(plugin);

        try (MockedStatic<Bukkit> bukkit = mockStatic(Bukkit.class);
             MockedStatic<EmeraldBank> pluginStatic = mockStatic(EmeraldBank.class)) {
            bukkit.when(Bukkit::getAsyncScheduler).thenReturn(asyncScheduler);
            pluginStatic.when(EmeraldBank::database).thenReturn(mockDb);
            pluginStatic.when(EmeraldBank::economy).thenReturn(mockEconomy);

            assertEquals("0 Emeralds", expansion.onRequest(null, "balance_Missing"));
            assertEquals("0 Emeralds", expansion.onRequest(null, "wallet_Missing"));
            assertEquals("0 Emeralds", expansion.onRequest(null, "balance_Alice"));
            assertEquals("0 Emeralds", expansion.onRequest(null, "wallet_Alice"));
            verifyNoInteractions(mockDb);

            assertEquals(1, asyncTasks.size());
            asyncTasks.removeFirst().accept(mock(io.papermc.paper.threadedregions.scheduler.ScheduledTask.class));

            assertEquals("35 Emeralds", expansion.onRequest(null, "balance_Alice"));
            assertEquals("35 Emeralds", expansion.onRequest(null, "wallet_Alice"));

            verify(server, times(2)).getOfflinePlayerIfCached("Missing");
            verify(server, times(4)).getOfflinePlayerIfCached("Alice");
            verify(server, never()).getOfflinePlayer(anyString());
        }
    }

    @Test
    void vaultEconomyStringOverloadsCheckOnlineThenCachedWithoutBlocking() {
        Player onlinePlayer = mock(Player.class);
        OfflinePlayer cachedPlayer = mock(OfflinePlayer.class);

        StubVaultEconomy economy = new StubVaultEconomy();

        try (MockedStatic<Bukkit> bukkit = mockStatic(Bukkit.class)) {
            bukkit.when(() -> Bukkit.getPlayerExact("OnlineUser")).thenReturn(onlinePlayer);
            bukkit.when(() -> Bukkit.getPlayerExact("CachedUser")).thenReturn(null);
            bukkit.when(() -> Bukkit.getOfflinePlayerIfCached("CachedUser")).thenReturn(cachedPlayer);
            bukkit.when(() -> Bukkit.getPlayerExact("UnknownUser")).thenReturn(null);
            bukkit.when(() -> Bukkit.getOfflinePlayerIfCached("UnknownUser")).thenReturn(null);
            bukkit.when(() -> Bukkit.getOfflinePlayer(anyString()))
                    .thenThrow(new AssertionError("Must not call blocking Bukkit.getOfflinePlayer(String)"));

            // Uncached player returns false / 0 / FAILURE
            assertFalse(economy.hasAccount("UnknownUser"));
            assertFalse(economy.hasAccount("UnknownUser", "world"));
            assertEquals(0.0, economy.getBalance("UnknownUser"));
            assertEquals(0.0, economy.getBalance("UnknownUser", "world"));
            assertFalse(economy.has("UnknownUser", 10.0));
            assertFalse(economy.has("UnknownUser", "world", 10.0));
            assertEquals(EconomyResponse.ResponseType.FAILURE, economy.withdrawPlayer("UnknownUser", 10.0).type);
            assertEquals(EconomyResponse.ResponseType.FAILURE, economy.withdrawPlayer("UnknownUser", "world", 10.0).type);
            assertEquals(EconomyResponse.ResponseType.FAILURE, economy.depositPlayer("UnknownUser", 10.0).type);
            assertEquals(EconomyResponse.ResponseType.FAILURE, economy.depositPlayer("UnknownUser", "world", 10.0).type);
            assertEquals(EconomyResponse.ResponseType.FAILURE, economy.createBank("bank", "UnknownUser").type);
            assertEquals(EconomyResponse.ResponseType.FAILURE, economy.isBankOwner("bank", "UnknownUser").type);
            assertEquals(EconomyResponse.ResponseType.FAILURE, economy.isBankMember("bank", "UnknownUser").type);
            assertFalse(economy.createPlayerAccount("UnknownUser"));
            assertFalse(economy.createPlayerAccount("UnknownUser", "world"));

            // Online player resolves via getPlayerExact without touching getOfflinePlayerIfCached
            assertTrue(economy.hasAccount("OnlineUser"));
            assertEquals(100.0, economy.getBalance("OnlineUser"));
            assertTrue(economy.has("OnlineUser", 50.0));
            assertEquals(EconomyResponse.ResponseType.SUCCESS, economy.withdrawPlayer("OnlineUser", 10.0).type);
            assertEquals(EconomyResponse.ResponseType.SUCCESS, economy.depositPlayer("OnlineUser", 10.0).type);
            assertEquals(EconomyResponse.ResponseType.SUCCESS, economy.createBank("bank", "OnlineUser").type);
            assertEquals(EconomyResponse.ResponseType.SUCCESS, economy.isBankOwner("bank", "OnlineUser").type);
            assertEquals(EconomyResponse.ResponseType.SUCCESS, economy.isBankMember("bank", "OnlineUser").type);
            assertTrue(economy.createPlayerAccount("OnlineUser"));
            bukkit.verify(() -> Bukkit.getOfflinePlayerIfCached("OnlineUser"), never());

            // Cached offline player resolves via getOfflinePlayerIfCached
            assertTrue(economy.hasAccount("CachedUser", "world"));
            assertEquals(100.0, economy.getBalance("CachedUser", "world"));
            assertTrue(economy.has("CachedUser", "world", 50.0));
            assertEquals(EconomyResponse.ResponseType.SUCCESS, economy.withdrawPlayer("CachedUser", "world", 10.0).type);
            assertEquals(EconomyResponse.ResponseType.SUCCESS, economy.depositPlayer("CachedUser", "world", 10.0).type);
            assertTrue(economy.createPlayerAccount("CachedUser", "world"));
        }
    }

    private static class StubVaultEconomy extends VaultEconomy {
        @Override public boolean isEnabled() { return true; }
        @Override public String getName() { return "Stub"; }
        @Override public boolean hasBankSupport() { return true; }
        @Override public int fractionalDigits() { return 0; }
        @Override public String format(double amount) { return String.valueOf((int) amount); }
        @Override public String currencyNamePlural() { return "Emeralds"; }
        @Override public String currencyNameSingular() { return "Emerald"; }
        @Override public boolean hasAccount(OfflinePlayer player) { return player != null; }
        @Override public boolean hasAccount(OfflinePlayer player, String worldName) { return player != null; }
        @Override public double getBalance(OfflinePlayer player) { return 100.0; }
        @Override public double getBalance(OfflinePlayer player, String world) { return 100.0; }
        @Override public boolean has(OfflinePlayer player, double amount) { return amount <= 100.0; }
        @Override public boolean has(OfflinePlayer player, String worldName, double amount) { return amount <= 100.0; }
        @Override public EconomyResponse withdrawPlayer(OfflinePlayer player, double amount) {
            return new EconomyResponse(amount, 100.0 - amount, EconomyResponse.ResponseType.SUCCESS, "");
        }
        @Override public EconomyResponse withdrawPlayer(OfflinePlayer player, String worldName, double amount) {
            return withdrawPlayer(player, amount);
        }
        @Override public EconomyResponse depositPlayer(OfflinePlayer player, double amount) {
            return new EconomyResponse(amount, 100.0 + amount, EconomyResponse.ResponseType.SUCCESS, "");
        }
        @Override public EconomyResponse depositPlayer(OfflinePlayer player, String worldName, double amount) {
            return depositPlayer(player, amount);
        }
        @Override public EconomyResponse createBank(String name, OfflinePlayer player) {
            return new EconomyResponse(0, 0, EconomyResponse.ResponseType.SUCCESS, "");
        }
        @Override public EconomyResponse deleteBank(String name) {
            return new EconomyResponse(0, 0, EconomyResponse.ResponseType.SUCCESS, "");
        }
        @Override public EconomyResponse bankBalance(String name) {
            return new EconomyResponse(0, 0, EconomyResponse.ResponseType.SUCCESS, "");
        }
        @Override public EconomyResponse bankHas(String name, double amount) {
            return new EconomyResponse(0, 0, EconomyResponse.ResponseType.SUCCESS, "");
        }
        @Override public EconomyResponse bankWithdraw(String name, double amount) {
            return new EconomyResponse(0, 0, EconomyResponse.ResponseType.SUCCESS, "");
        }
        @Override public EconomyResponse bankDeposit(String name, double amount) {
            return new EconomyResponse(0, 0, EconomyResponse.ResponseType.SUCCESS, "");
        }
        @Override public EconomyResponse isBankOwner(String name, OfflinePlayer player) {
            return new EconomyResponse(0, 0, EconomyResponse.ResponseType.SUCCESS, "");
        }
        @Override public EconomyResponse isBankMember(String name, OfflinePlayer player) {
            return new EconomyResponse(0, 0, EconomyResponse.ResponseType.SUCCESS, "");
        }
        @Override public List<String> getBanks() { return List.of(); }
        @Override public boolean createPlayerAccount(OfflinePlayer player) { return player != null; }
        @Override public boolean createPlayerAccount(OfflinePlayer player, String worldName) { return player != null; }
    }
}
