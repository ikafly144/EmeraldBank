package net.sabafly.emeraldbank;

import io.papermc.paper.threadedregions.scheduler.AsyncScheduler;
import io.papermc.paper.threadedregions.scheduler.EntityScheduler;
import io.papermc.paper.threadedregions.scheduler.GlobalRegionScheduler;
import io.papermc.paper.threadedregions.scheduler.ScheduledTask;
import net.kyori.adventure.text.Component;
import net.sabafly.emeraldbank.bank.User;
import net.sabafly.emeraldbank.configuration.Settings;
import net.sabafly.emeraldbank.database.Database;
import net.sabafly.emeraldbank.external.OpenInvAccess;
import org.bukkit.Bukkit;
import org.bukkit.entity.Player;
import org.bukkit.event.player.PlayerJoinEvent;
import org.bukkit.plugin.Plugin;
import org.junit.jupiter.api.Test;
import org.mockito.MockedStatic;
import org.slf4j.Logger;

import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.function.Consumer;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.*;

class AsyncJoinSyncRegressionTest {

    private static Settings testSettings() {
        Settings settings = mock(Settings.class);
        settings.messages = new Settings.Messages();
        return settings;
    }

    @Test
    void notifyOfflineTransactionReturnsFlagAndClearsValue() {
        UUID uuid = UUID.randomUUID();
        Player player = mock(Player.class);
        Settings settings = testSettings();

        try (MockedStatic<Bukkit> bukkit = mockStatic(Bukkit.class);
             MockedStatic<OpenInvAccess> openInv = mockStatic(OpenInvAccess.class);
             MockedStatic<EmeraldBank> pluginStatic = mockStatic(EmeraldBank.class)) {
            pluginStatic.when(EmeraldBank::config).thenReturn(settings);
            bukkit.when(() -> Bukkit.getOfflinePlayer(uuid)).thenReturn(player);
            openInv.when(() -> OpenInvAccess.getOpenInvPlayer(player)).thenReturn(player);

            User nullUser = new User(uuid, 10, false, null);
            assertFalse(nullUser.notifyOfflineTransaction());
            assertNull(nullUser.getOfflineTransaction());

            User zeroUser = new User(uuid, 10, false, 0.0);
            assertFalse(zeroUser.notifyOfflineTransaction());
            assertNull(zeroUser.getOfflineTransaction());

            User pendingUser = new User(uuid, 10, false, 25.0);
            assertTrue(pendingUser.notifyOfflineTransaction());
            assertNull(pendingUser.getOfflineTransaction());
            verify(player, times(1)).sendMessage(any(Component.class));
        }
    }

    @Test
    void onPlayerJoinRunsZeroSyncDbCallsAndSkipsWriteWhenNoOfflineTransaction() {
        UUID uuid = UUID.randomUUID();
        Player player = mock(Player.class);
        EntityScheduler entityScheduler = mock(EntityScheduler.class);
        AsyncScheduler asyncScheduler = mock(AsyncScheduler.class);
        GlobalRegionScheduler globalScheduler = mock(GlobalRegionScheduler.class);
        Database mockDb = mock(Database.class);
        Settings settings = testSettings();
        Logger logger = mock(Logger.class);

        when(player.getUniqueId()).thenReturn(uuid);
        when(player.isOnline()).thenReturn(true);
        when(player.getScheduler()).thenReturn(entityScheduler);

        User user = new User(uuid, 50, false, 0.0);
        when(mockDb.getUser(uuid)).thenReturn(user);

        List<Consumer<ScheduledTask>> asyncTasks = new ArrayList<>();
        when(asyncScheduler.runNow(any(Plugin.class), any())).thenAnswer(inv -> {
            asyncTasks.add(inv.getArgument(1));
            return mock(ScheduledTask.class);
        });

        List<Consumer<ScheduledTask>> entityTasks = new ArrayList<>();
        when(entityScheduler.run(any(Plugin.class), any(), any())).thenAnswer(inv -> {
            entityTasks.add(inv.getArgument(1));
            return mock(ScheduledTask.class);
        });

        EmeraldBank plugin = mock(EmeraldBank.class);
        doCallRealMethod().when(plugin).onPlayerJoin(any(PlayerJoinEvent.class));
        when(plugin.getSLF4JLogger()).thenReturn(logger);

        PlayerJoinEvent event = mock(PlayerJoinEvent.class);
        when(event.getPlayer()).thenReturn(player);

        try (MockedStatic<Bukkit> bukkit = mockStatic(Bukkit.class);
             MockedStatic<EmeraldBank> pluginStatic = mockStatic(EmeraldBank.class)) {
            bukkit.when(Bukkit::getAsyncScheduler).thenReturn(asyncScheduler);
            bukkit.when(Bukkit::getGlobalRegionScheduler).thenReturn(globalScheduler);
            pluginStatic.when(EmeraldBank::database).thenReturn(mockDb);
            pluginStatic.when(EmeraldBank::config).thenReturn(settings);

            plugin.onPlayerJoin(event);

            // Zero synchronous DB calls on join thread and zero global region scheduler usage
            verifyNoInteractions(mockDb);
            verifyNoInteractions(globalScheduler);
            assertEquals(1, asyncTasks.size());

            // Execute async load task
            asyncTasks.removeFirst().accept(mock(ScheduledTask.class));
            verify(mockDb, times(1)).getUser(uuid);
            verify(mockDb, never()).saveUser(any());
            verify(mockDb, never()).clearOfflineTransaction(any());
            assertEquals(1, entityTasks.size());

            // Execute entity scheduler task
            entityTasks.removeFirst().accept(mock(ScheduledTask.class));
            assertTrue(asyncTasks.isEmpty(), "No async save should be scheduled when offlineTransaction is 0");
            verify(mockDb, never()).saveUser(any());
            verify(mockDb, never()).clearOfflineTransaction(any());
            verifyNoInteractions(logger);
        }
    }

    @Test
    void onPlayerJoinSavesAsynchronouslyOnlyWhenOfflineTransactionCleared() {
        UUID uuid = UUID.randomUUID();
        Player player = mock(Player.class);
        EntityScheduler entityScheduler = mock(EntityScheduler.class);
        AsyncScheduler asyncScheduler = mock(AsyncScheduler.class);
        Database mockDb = mock(Database.class);
        Settings settings = testSettings();
        Logger logger = mock(Logger.class);

        when(player.getUniqueId()).thenReturn(uuid);
        when(player.isOnline()).thenReturn(true);
        when(player.getScheduler()).thenReturn(entityScheduler);

        User user = new User(uuid, 50, false, 40.0);
        when(mockDb.getUser(uuid)).thenReturn(user);

        List<Consumer<ScheduledTask>> asyncTasks = new ArrayList<>();
        when(asyncScheduler.runNow(any(Plugin.class), any())).thenAnswer(inv -> {
            asyncTasks.add(inv.getArgument(1));
            return mock(ScheduledTask.class);
        });

        List<Consumer<ScheduledTask>> entityTasks = new ArrayList<>();
        when(entityScheduler.run(any(Plugin.class), any(), any())).thenAnswer(inv -> {
            entityTasks.add(inv.getArgument(1));
            return mock(ScheduledTask.class);
        });

        EmeraldBank plugin = mock(EmeraldBank.class);
        doCallRealMethod().when(plugin).onPlayerJoin(any(PlayerJoinEvent.class));
        when(plugin.getSLF4JLogger()).thenReturn(logger);

        PlayerJoinEvent event = mock(PlayerJoinEvent.class);
        when(event.getPlayer()).thenReturn(player);

        try (MockedStatic<Bukkit> bukkit = mockStatic(Bukkit.class);
             MockedStatic<OpenInvAccess> openInv = mockStatic(OpenInvAccess.class);
             MockedStatic<EmeraldBank> pluginStatic = mockStatic(EmeraldBank.class)) {
            bukkit.when(Bukkit::getAsyncScheduler).thenReturn(asyncScheduler);
            bukkit.when(() -> Bukkit.getOfflinePlayer(uuid)).thenReturn(player);
            openInv.when(() -> OpenInvAccess.getOpenInvPlayer(player)).thenReturn(player);
            pluginStatic.when(EmeraldBank::database).thenReturn(mockDb);
            pluginStatic.when(EmeraldBank::config).thenReturn(settings);

            plugin.onPlayerJoin(event);
            verifyNoInteractions(mockDb);

            // Async read
            asyncTasks.removeFirst().accept(mock(ScheduledTask.class));
            verify(mockDb, times(1)).getUser(uuid);

            // Entity scheduler notification
            entityTasks.removeFirst().accept(mock(ScheduledTask.class));
            verify(player, times(1)).sendMessage(any(Component.class));
            assertNull(user.getOfflineTransaction());
            assertEquals(1, asyncTasks.size(), "Async clear should be scheduled after clearing offline transaction");
            verify(mockDb, never()).saveUser(any());
            verify(mockDb, never()).clearOfflineTransaction(any());

            // Async write
            asyncTasks.removeFirst().accept(mock(ScheduledTask.class));
            verify(mockDb, times(1)).clearOfflineTransaction(uuid);
            verify(mockDb, never()).saveUser(any());
            verifyNoInteractions(logger);
        }
    }

    @Test
    void onPlayerJoinLogsDatabaseExceptionsCleanly() {
        UUID uuid = UUID.randomUUID();
        Player player = mock(Player.class);
        AsyncScheduler asyncScheduler = mock(AsyncScheduler.class);
        Database mockDb = mock(Database.class);
        Logger logger = mock(Logger.class);

        when(player.getUniqueId()).thenReturn(uuid);
        when(mockDb.getUser(uuid)).thenThrow(new IllegalStateException("DB down"));

        List<Consumer<ScheduledTask>> asyncTasks = new ArrayList<>();
        when(asyncScheduler.runNow(any(Plugin.class), any())).thenAnswer(inv -> {
            asyncTasks.add(inv.getArgument(1));
            return mock(ScheduledTask.class);
        });

        EmeraldBank plugin = mock(EmeraldBank.class);
        doCallRealMethod().when(plugin).onPlayerJoin(any(PlayerJoinEvent.class));
        when(plugin.getSLF4JLogger()).thenReturn(logger);

        PlayerJoinEvent event = mock(PlayerJoinEvent.class);
        when(event.getPlayer()).thenReturn(player);

        try (MockedStatic<Bukkit> bukkit = mockStatic(Bukkit.class);
             MockedStatic<EmeraldBank> pluginStatic = mockStatic(EmeraldBank.class)) {
            bukkit.when(Bukkit::getAsyncScheduler).thenReturn(asyncScheduler);
            pluginStatic.when(EmeraldBank::database).thenReturn(mockDb);

            plugin.onPlayerJoin(event);
            assertDoesNotThrow(() -> asyncTasks.removeFirst().accept(mock(ScheduledTask.class)));
            verify(logger).error(eq("Failed to load user {} on player join"), eq(uuid), any(IllegalStateException.class));
        }
    }
}
