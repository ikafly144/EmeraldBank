package net.sabafly.emeraldbank.commands;

import com.mojang.brigadier.Command;
import com.mojang.brigadier.LiteralMessage;
import com.mojang.brigadier.context.CommandContext;
import com.mojang.brigadier.exceptions.CommandSyntaxException;
import io.papermc.paper.command.brigadier.CommandSourceStack;
import io.papermc.paper.command.brigadier.argument.resolvers.selector.PlayerSelectorArgumentResolver;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.minimessage.MiniMessage;
import net.kyori.adventure.text.minimessage.tag.resolver.TagResolver;
import net.kyori.adventure.text.serializer.plain.PlainTextComponentSerializer;
import net.sabafly.emeraldbank.EmeraldBank;
import net.sabafly.emeraldbank.bank.Bank;
import net.sabafly.emeraldbank.bank.Economy;
import net.sabafly.emeraldbank.bank.User;
import net.sabafly.emeraldbank.configuration.Settings;
import net.sabafly.emeraldbank.database.Database;
import net.sabafly.emeraldbank.util.EmeraldUtils;
import org.bukkit.Bukkit;
import org.bukkit.OfflinePlayer;
import org.bukkit.entity.Player;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;
import org.junit.jupiter.api.Test;
import org.mockito.Answers;
import org.mockito.MockedStatic;

import java.nio.charset.StandardCharsets;
import java.util.*;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.*;

class BankCommandTest {

    @Test
    void removeBankMemberRemovesNonOwnerMemberWhenBankNameDiffersFromAnyPlayerName() throws Exception {
        InMemoryDatabase database = new InMemoryDatabase();
        Economy economy = new Economy();

        Player owner = mockPlayer("OwnerPlayer");
        Player member = mockPlayer("MemberPlayer");
        Map<String, OfflinePlayer> playersByName = Map.of(
                "OwnerPlayer", owner,
                "MemberPlayer", member
        );

        String bankName = "guild_vault";
        database.saveBank(new Bank(bankName, 0));
        database.addOwner(bankName, owner.getUniqueId());
        database.addMember(bankName, owner.getUniqueId());
        database.addMember(bankName, member.getUniqueId());

        try (TestEnvironment ignored = new TestEnvironment(economy, database, playersByName)) {
            CommandContext<CommandSourceStack> context = mockRemoveContext(owner, bankName, member);

            int result = BankCommand.removeBankMember(context);

            assertEquals(Command.SINGLE_SUCCESS, result);
            assertFalse(economy.isBankMember(bankName, member).transactionSuccess());
            assertTrue(economy.isBankMember(bankName, owner).transactionSuccess());
            verify(owner).sendMessage(any(Component.class));
        }
    }

    @Test
    void removeBankMemberThrowsNotMemberEvenWhenBankNameMatchesExistingMemberUsername() throws Exception {
        InMemoryDatabase database = new InMemoryDatabase();
        Economy economy = new Economy();

        Player owner = mockPlayer("OwnerPlayer");
        Player alice = mockPlayer("Alice");
        Player bob = mockPlayer("Bob");
        Map<String, OfflinePlayer> playersByName = Map.of(
                "OwnerPlayer", owner,
                "Alice", alice,
                "Bob", bob
        );

        // Bank name intentionally matches an existing member's username ("Alice")
        String bankName = "Alice";
        database.saveBank(new Bank(bankName, 0));
        database.addOwner(bankName, owner.getUniqueId());
        database.addMember(bankName, owner.getUniqueId());
        database.addMember(bankName, alice.getUniqueId());

        try (TestEnvironment env = new TestEnvironment(economy, database, playersByName)) {
            CommandContext<CommandSourceStack> context = mockRemoveContext(owner, bankName, bob);

            CommandSyntaxException exception = assertThrows(
                    CommandSyntaxException.class,
                    () -> BankCommand.removeBankMember(context)
            );

            String expected = PlainTextComponentSerializer.plainText().serialize(
                    MiniMessage.miniMessage().deserialize(
                            env.messages.errorBankingNotMember,
                            EmeraldUtils.tagResolver("player", bob.name()),
                            EmeraldUtils.tagResolver("bank", Component.text(bankName))
                    )
            );
            assertEquals(expected, exception.getRawMessage().getString());
            assertTrue(economy.isBankMember(bankName, alice).transactionSuccess());
            assertFalse(economy.isBankMember(bankName, bob).transactionSuccess());
        }
    }

    @Test
    void removeBankMemberStillRejectsRemovingOwner() throws Exception {
        InMemoryDatabase database = new InMemoryDatabase();
        Economy economy = new Economy();

        Player owner = mockPlayer("OwnerPlayer");
        Player coOwner = mockPlayer("CoOwner");
        Map<String, OfflinePlayer> playersByName = Map.of(
                "OwnerPlayer", owner,
                "CoOwner", coOwner
        );

        String bankName = "shared_bank";
        database.saveBank(new Bank(bankName, 0));
        database.addOwner(bankName, owner.getUniqueId());
        database.addMember(bankName, owner.getUniqueId());
        database.addOwner(bankName, coOwner.getUniqueId());
        database.addMember(bankName, coOwner.getUniqueId());

        try (TestEnvironment env = new TestEnvironment(economy, database, playersByName)) {
            CommandContext<CommandSourceStack> context = mockRemoveContext(owner, bankName, coOwner);

            CommandSyntaxException exception = assertThrows(
                    CommandSyntaxException.class,
                    () -> BankCommand.removeBankMember(context)
            );

            String expected = PlainTextComponentSerializer.plainText().serialize(
                    MiniMessage.miniMessage().deserialize(
                            env.messages.errorBankingRemoveOwner,
                            EmeraldUtils.tagResolver("player", coOwner.name()),
                            EmeraldUtils.tagResolver("bank", Component.text(bankName))
                    )
            );
            assertEquals(expected, exception.getRawMessage().getString());
            assertTrue(economy.isBankMember(bankName, coOwner).transactionSuccess());
        }
    }

    private static Player mockPlayer(String name) {
        UUID uuid = UUID.nameUUIDFromBytes(("OfflinePlayer:" + name).getBytes(StandardCharsets.UTF_8));
        Player player = mock(Player.class);
        when(player.getUniqueId()).thenReturn(uuid);
        when(player.getName()).thenReturn(name);
        when(player.name()).thenReturn(Component.text(name));
        when(player.hasPermission(anyString())).thenReturn(false);
        return player;
    }

    @SuppressWarnings("unchecked")
    private static CommandContext<CommandSourceStack> mockRemoveContext(Player sender, String account, Player target) throws CommandSyntaxException {
        CommandSourceStack source = mock(CommandSourceStack.class);
        when(source.getSender()).thenReturn(sender);

        PlayerSelectorArgumentResolver resolver = mock(PlayerSelectorArgumentResolver.class);
        when(resolver.resolve(source)).thenReturn(List.of(target));

        CommandContext<CommandSourceStack> context = mock(CommandContext.class);
        when(context.getSource()).thenReturn(source);
        when(context.getArgument("account", String.class)).thenReturn(account);
        when(context.getArgument("player", PlayerSelectorArgumentResolver.class)).thenReturn(resolver);
        return context;
    }

    private static final class TestEnvironment implements AutoCloseable {
        final Settings.Messages messages = new Settings.Messages();
        private final MockedStatic<EmeraldBank> emeraldBankMock;
        private final MockedStatic<Bukkit> bukkitMock;
        private final MockedStatic<EmeraldUtils> emeraldUtilsMock;

        TestEnvironment(Economy economy, Database database, Map<String, OfflinePlayer> playersByName) {
            Settings settings = mock(Settings.class);
            settings.banking = new Settings.Banking();
            settings.banking.enabled = true;
            settings.messages = messages;

            this.emeraldBankMock = mockStatic(EmeraldBank.class);
            emeraldBankMock.when(EmeraldBank::economy).thenReturn(economy);
            emeraldBankMock.when(EmeraldBank::database).thenReturn(database);
            emeraldBankMock.when(EmeraldBank::config).thenReturn(settings);

            this.bukkitMock = mockStatic(Bukkit.class);
            bukkitMock.when(() -> Bukkit.getOfflinePlayer(anyString())).thenAnswer(invocation -> {
                String name = invocation.getArgument(0);
                OfflinePlayer existing = playersByName.get(name);
                if (existing != null) {
                    return existing;
                }
                OfflinePlayer offline = mock(OfflinePlayer.class);
                UUID uuid = UUID.nameUUIDFromBytes(("OfflinePlayer:" + name).getBytes(StandardCharsets.UTF_8));
                when(offline.getUniqueId()).thenReturn(uuid);
                when(offline.getName()).thenReturn(name);
                return offline;
            });

            this.emeraldUtilsMock = mockStatic(EmeraldUtils.class, Answers.CALLS_REAL_METHODS);
            emeraldUtilsMock.when(() -> EmeraldUtils.serializeBrigadierMessage(anyString(), any(TagResolver[].class)))
                    .thenAnswer(invocation -> {
                        String message = invocation.getArgument(0);
                        TagResolver[] resolvers = (TagResolver[]) invocation.getRawArguments()[1];
                        Component component = MiniMessage.miniMessage().deserialize(message, resolvers);
                        return new LiteralMessage(PlainTextComponentSerializer.plainText().serialize(component));
                    });
        }

        @Override
        public void close() {
            emeraldUtilsMock.close();
            bukkitMock.close();
            emeraldBankMock.close();
        }
    }

    private static final class InMemoryDatabase implements Database {
        private final Map<UUID, User> users = new HashMap<>();
        private final Map<String, Bank> banks = new HashMap<>();
        private final Map<String, Set<UUID>> members = new HashMap<>();
        private final Map<String, Set<UUID>> owners = new HashMap<>();

        @Override
        public void setup() {
        }

        @Override
        public void close() {
        }

        @Override
        public @NotNull User getUser(@NotNull UUID uuid) {
            return users.computeIfAbsent(uuid, id -> new User(id, 0, false, null));
        }

        @Override
        public void saveUser(@NotNull User user) {
            users.put(user.getUuid(), user);
        }

        @Override
        public @NotNull Optional<Bank> getBank(@NotNull String name) {
            return Optional.ofNullable(banks.get(name));
        }

        @Override
        public @NotNull List<@NotNull User> getUsers() {
            return new ArrayList<>(users.values());
        }

        @Override
        public int getUserCount() {
            return users.size();
        }

        @Override
        public int getBankCount() {
            return banks.size();
        }

        @Override
        public @Nullable User getUserTop(int position) {
            return null;
        }

        @Override
        public @NotNull List<@NotNull User> getTopUsers(int after, int limit) {
            return List.of();
        }

        @Override
        public void saveBank(@NotNull Bank bank) {
            banks.put(bank.name(), bank);
            members.computeIfAbsent(bank.name(), _ -> new LinkedHashSet<>());
            owners.computeIfAbsent(bank.name(), _ -> new LinkedHashSet<>());
        }

        @Override
        public @NotNull List<Bank> getBanksByOwner(@NotNull UUID owner) {
            return owners.entrySet().stream()
                    .filter(e -> e.getValue().contains(owner))
                    .map(e -> banks.get(e.getKey()))
                    .filter(Objects::nonNull)
                    .toList();
        }

        @Override
        public @NotNull List<Bank> getBanksByMember(@NotNull UUID member) {
            return members.entrySet().stream()
                    .filter(e -> e.getValue().contains(member))
                    .map(e -> banks.get(e.getKey()))
                    .filter(Objects::nonNull)
                    .toList();
        }

        @Override
        public void deleteBank(@NotNull String name) {
            banks.remove(name);
            members.remove(name);
            owners.remove(name);
        }

        @Override
        public @NotNull List<User> getMembers(@NotNull String bank) {
            return members.getOrDefault(bank, Set.of()).stream()
                    .map(this::getUser)
                    .toList();
        }

        @Override
        public @NotNull List<BankMember> getBankMembers(@NotNull String bank) {
            Set<UUID> bankOwners = owners.getOrDefault(bank, Set.of());
            return members.getOrDefault(bank, Set.of()).stream()
                    .map(uuid -> new BankMember(getUser(uuid), bankOwners.contains(uuid)))
                    .toList();
        }

        @Override
        public @NotNull List<User> getOwners(String name) {
            return owners.getOrDefault(name, Set.of()).stream()
                    .map(this::getUser)
                    .toList();
        }

        @Override
        public void addMember(@NotNull String bank, @NotNull UUID member) {
            members.computeIfAbsent(bank, _ -> new LinkedHashSet<>()).add(member);
        }

        @Override
        public void addOwner(@NotNull String bank, @NotNull UUID owner) {
            owners.computeIfAbsent(bank, _ -> new LinkedHashSet<>()).add(owner);
        }

        @Override
        public void removeMember(@NotNull String bank, @NotNull UUID member) {
            Set<UUID> bankMembers = members.get(bank);
            if (bankMembers != null) {
                bankMembers.remove(member);
            }
        }

        @Override
        public List<Bank> getBanks() {
            return new ArrayList<>(banks.values());
        }

        @Override
        public boolean existsUser(UUID uniqueId) {
            return users.containsKey(uniqueId);
        }

        @Override
        public void removeOwner(String account, @NotNull UUID uniqueId) {
            Set<UUID> bankOwners = owners.get(account);
            if (bankOwners != null) {
                bankOwners.remove(uniqueId);
            }
        }

        @Override
        public boolean createBank(@NotNull String name) {
            if (banks.containsKey(name)) {
                return false;
            }
            saveBank(new Bank(name, 0.0));
            return true;
        }

        @Override
        public boolean withdrawBank(@NotNull String name, double amount) {
            if (!Double.isFinite(amount) || amount < 0) {
                return false;
            }
            Bank bank = banks.get(name);
            if (bank == null || bank.balance() < amount) {
                return false;
            }
            banks.put(name, new Bank(name, bank.balance() - amount));
            return true;
        }

        @Override
        public boolean depositBank(@NotNull String name, double amount) {
            if (!Double.isFinite(amount) || amount < 0) {
                return false;
            }
            Bank bank = banks.get(name);
            if (bank == null) {
                return false;
            }
            banks.put(name, new Bank(name, bank.balance() + amount));
            return true;
        }

        @Override
        public boolean createUser(@NotNull UUID uuid) {
            if (users.containsKey(uuid)) {
                return false;
            }
            users.put(uuid, new User(uuid, 0, false, null));
            return true;
        }

        @Override
        public boolean withdrawUserWallet(@NotNull UUID uuid, double amount) {
            return withdrawUserWallet(uuid, amount, false);
        }

        @Override
        public boolean withdrawUserWallet(@NotNull UUID uuid, double amount, boolean recordOfflineTransaction) {
            if (!Double.isFinite(amount) || amount < 0) {
                return false;
            }
            User user = users.get(uuid);
            if (user == null || user.wallet() < amount) {
                return false;
            }
            Double offlineTx = recordOfflineTransaction
                    ? (user.getOfflineTransaction() == null ? 0.0 : user.getOfflineTransaction()) - amount
                    : user.getOfflineTransaction();
            users.put(uuid, new User(uuid, user.wallet() - amount, user.isUseWalletFirst(), offlineTx));
            return true;
        }

        @Override
        public boolean depositUserWallet(@NotNull UUID uuid, double amount) {
            return depositUserWallet(uuid, amount, false);
        }

        @Override
        public boolean depositUserWallet(@NotNull UUID uuid, double amount, boolean recordOfflineTransaction) {
            if (!Double.isFinite(amount) || amount < 0) {
                return false;
            }
            User user = getUser(uuid);
            Double offlineTx = recordOfflineTransaction
                    ? (user.getOfflineTransaction() == null ? 0.0 : user.getOfflineTransaction()) + amount
                    : user.getOfflineTransaction();
            users.put(uuid, new User(uuid, user.wallet() + amount, user.isUseWalletFirst(), offlineTx));
            return true;
        }

        @Override
        public void setUserWallet(@NotNull UUID uuid, double amount) {
            if (!Double.isFinite(amount) || amount < 0) {
                return;
            }
            User user = getUser(uuid);
            users.put(uuid, new User(uuid, amount, user.isUseWalletFirst(), user.getOfflineTransaction()));
        }

        @Override
        public void addOfflineTransaction(@NotNull UUID uuid, double delta) {
            if (!Double.isFinite(delta)) {
                return;
            }
            User user = getUser(uuid);
            double next = (user.getOfflineTransaction() == null ? 0.0 : user.getOfflineTransaction()) + delta;
            users.put(uuid, new User(uuid, user.wallet(), user.isUseWalletFirst(), next));
        }

        @Override
        public void clearOfflineTransaction(@NotNull UUID uuid) {
            User user = users.get(uuid);
            if (user != null) {
                users.put(uuid, new User(uuid, user.wallet(), user.isUseWalletFirst(), null));
            }
        }
    }
}
