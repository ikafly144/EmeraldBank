package net.sabafly.emeraldbank.commands;

import com.mojang.brigadier.LiteralMessage;
import com.mojang.brigadier.exceptions.CommandSyntaxException;
import com.mojang.brigadier.exceptions.SimpleCommandExceptionType;
import net.milkbowl.vault.economy.EconomyResponse;
import net.sabafly.emeraldbank.bank.Bank;
import net.sabafly.emeraldbank.bank.Economy;
import net.sabafly.emeraldbank.database.Database;
import org.bukkit.OfflinePlayer;
import org.bukkit.command.CommandSender;
import org.bukkit.entity.Player;
import org.junit.jupiter.api.Test;

import java.lang.reflect.Proxy;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class BankListAuthorizationTest {

    private static final UUID ALICE_UUID = UUID.fromString("00000000-0000-0000-0000-000000000001");
    private static final UUID BOB_UUID = UUID.fromString("00000000-0000-0000-0000-000000000002");
    private static final UUID CHARLIE_UUID = UUID.fromString("00000000-0000-0000-0000-000000000003");

    private static final Map<String, Set<UUID>> MEMBERSHIPS = Map.of(
            "alice_bank", Set.of(ALICE_UUID),
            "shared_bank", Set.of(ALICE_UUID, BOB_UUID),
            "bob_secret", Set.of(BOB_UUID)
    );

    private static final List<String> ALL_BANKS = List.of("alice_bank", "shared_bank", "bob_secret");

    private final Economy enabledEconomy = new StubEconomy(true, ALL_BANKS, MEMBERSHIPS);
    private final Economy disabledEconomy = new StubEconomy(false, ALL_BANKS, MEMBERSHIPS);
    private final Database database = stubDatabase(MEMBERSHIPS);

    @Test
    void regularPlayerListsOnlyOwnBanks() {
        Player alice = stubPlayer(ALICE_UUID, Set.of("emeraldbank.banking.account.list"));

        List<String> visible = BankCommand.getVisibleBanks(alice, enabledEconomy, database);

        assertEquals(List.of("alice_bank", "shared_bank"), visible);
    }

    @Test
    void playerWithZeroBanksGetsEmptyListWithoutException() {
        Player charlie = stubPlayer(CHARLIE_UUID, Set.of("emeraldbank.banking.account.list"));

        List<String> visible = BankCommand.getVisibleBanks(charlie, enabledEconomy, database);

        assertEquals(List.of(), visible);
    }

    @Test
    void bypassMemberPlayerListsAllBanks() {
        Player charlie = stubPlayer(CHARLIE_UUID, Set.of("emeraldbank.banking.account.list", "emeraldbank.bypass.member"));

        List<String> visible = BankCommand.getVisibleBanks(charlie, enabledEconomy, database);

        assertEquals(ALL_BANKS, visible);
    }

    @Test
    void adminPlayerListsAllBanks() {
        Player charlie = stubPlayer(CHARLIE_UUID, Set.of("emeraldbank.banking.account.list", "emeraldbank.admin"));

        List<String> visible = BankCommand.getVisibleBanks(charlie, enabledEconomy, database);

        assertEquals(ALL_BANKS, visible);
    }

    @Test
    void consoleSenderListsAllBanks() {
        CommandSender console = stubConsole();

        List<String> visible = BankCommand.getVisibleBanks(console, enabledEconomy, database);

        assertEquals(ALL_BANKS, visible);
    }

    @Test
    void nonMemberCannotInspectOtherPlayersBank() {
        Player alice = stubPlayer(ALICE_UUID, Set.of("emeraldbank.banking.account.list"));

        assertFalse(BankCommand.canAccessBankAsMember(alice, "bob_secret", enabledEconomy));
        CommandSyntaxException ex = assertThrows(CommandSyntaxException.class, () ->
                BankCommand.getIsBankMember(alice, "bob_secret", enabledEconomy, BankListAuthorizationTest::disabledError, BankListAuthorizationTest::notMemberError)
        );
        assertEquals("not_member:bob_secret", ex.getRawMessage().getString());
    }

    @Test
    void memberCanInspectOwnBank() throws CommandSyntaxException {
        Player alice = stubPlayer(ALICE_UUID, Set.of("emeraldbank.banking.account.list"));

        assertTrue(BankCommand.canAccessBankAsMember(alice, "alice_bank", enabledEconomy));
        BankCommand.isBankMember result = BankCommand.getIsBankMember(
                alice, "alice_bank", enabledEconomy, BankListAuthorizationTest::disabledError, BankListAuthorizationTest::notMemberError
        );
        assertEquals("alice_bank", result.account());
    }

    @Test
    void bypassMemberCanInspectAnyBank() throws CommandSyntaxException {
        Player charlie = stubPlayer(CHARLIE_UUID, Set.of("emeraldbank.bypass.member"));

        assertTrue(BankCommand.canAccessBankAsMember(charlie, "bob_secret", enabledEconomy));
        BankCommand.isBankMember result = BankCommand.getIsBankMember(
                charlie, "bob_secret", enabledEconomy, BankListAuthorizationTest::disabledError, BankListAuthorizationTest::notMemberError
        );
        assertEquals("bob_secret", result.account());
    }

    @Test
    void adminCanInspectAnyBank() throws CommandSyntaxException {
        Player charlie = stubPlayer(CHARLIE_UUID, Set.of("emeraldbank.admin"));

        assertTrue(BankCommand.canAccessBankAsMember(charlie, "bob_secret", enabledEconomy));
        BankCommand.isBankMember result = BankCommand.getIsBankMember(
                charlie, "bob_secret", enabledEconomy, BankListAuthorizationTest::disabledError, BankListAuthorizationTest::notMemberError
        );
        assertEquals("bob_secret", result.account());
    }

    @Test
    void consoleCanInspectAnyBank() throws CommandSyntaxException {
        CommandSender console = stubConsole();

        assertTrue(BankCommand.canAccessBankAsMember(console, "bob_secret", enabledEconomy));
        BankCommand.isBankMember result = BankCommand.getIsBankMember(
                console, "bob_secret", enabledEconomy, BankListAuthorizationTest::disabledError, BankListAuthorizationTest::notMemberError
        );
        assertEquals("bob_secret", result.account());
    }

    @Test
    void disabledBankSupportThrowsEvenForConsoleAndAdmins() {
        CommandSender console = stubConsole();
        Player admin = stubPlayer(CHARLIE_UUID, Set.of("emeraldbank.admin"));

        CommandSyntaxException consoleEx = assertThrows(CommandSyntaxException.class, () ->
                BankCommand.getIsBankMember(console, "alice_bank", disabledEconomy, BankListAuthorizationTest::disabledError, BankListAuthorizationTest::notMemberError)
        );
        CommandSyntaxException adminEx = assertThrows(CommandSyntaxException.class, () ->
                BankCommand.getIsBankMember(admin, "alice_bank", disabledEconomy, BankListAuthorizationTest::disabledError, BankListAuthorizationTest::notMemberError)
        );
        assertEquals("banking_disabled", consoleEx.getRawMessage().getString());
        assertEquals("banking_disabled", adminEx.getRawMessage().getString());
    }

    @Test
    void suggestionsFilterForRegularPlayersAndAllowBypassAdminAndConsole() {
        Player alice = stubPlayer(ALICE_UUID, Set.of());
        Player bypass = stubPlayer(CHARLIE_UUID, Set.of("emeraldbank.bypass.member"));
        Player admin = stubPlayer(CHARLIE_UUID, Set.of("emeraldbank.admin"));
        CommandSender console = stubConsole();

        assertEquals(List.of("alice_bank", "shared_bank"), BankAccountArgumentType.getSuggestedBanks(alice, "", enabledEconomy, database));
        assertEquals(List.of("alice_bank"), BankAccountArgumentType.getSuggestedBanks(alice, "alice", enabledEconomy, database));
        assertEquals(List.of(), BankAccountArgumentType.getSuggestedBanks(alice, "bob", enabledEconomy, database));
        assertEquals(ALL_BANKS, BankAccountArgumentType.getSuggestedBanks(bypass, "", enabledEconomy, database));
        assertEquals(ALL_BANKS, BankAccountArgumentType.getSuggestedBanks(admin, "", enabledEconomy, database));
        assertEquals(ALL_BANKS, BankAccountArgumentType.getSuggestedBanks(console, "", enabledEconomy, database));
        assertEquals(List.of(), BankAccountArgumentType.getSuggestedBanks(console, "", disabledEconomy, database));
    }

    private static CommandSyntaxException disabledError() {
        return new SimpleCommandExceptionType(new LiteralMessage("banking_disabled")).create();
    }

    private static CommandSyntaxException notMemberError(String account, Player player) {
        return new SimpleCommandExceptionType(new LiteralMessage("not_member:" + account)).create();
    }

    private static Player stubPlayer(UUID uuid, Set<String> permissions) {
        return (Player) Proxy.newProxyInstance(
                Player.class.getClassLoader(),
                new Class<?>[]{Player.class},
                (proxy, method, args) -> switch (method.getName()) {
                    case "getUniqueId" -> uuid;
                    case "hasPermission" -> args != null && args.length == 1 && args[0] instanceof String perm && permissions.contains(perm);
                    case "toString" -> "StubPlayer(" + uuid + ")";
                    case "equals" -> proxy == args[0];
                    case "hashCode" -> System.identityHashCode(proxy);
                    default -> throw new UnsupportedOperationException("Unexpected Player call: " + method.getName());
                }
        );
    }

    private static CommandSender stubConsole() {
        return (CommandSender) Proxy.newProxyInstance(
                CommandSender.class.getClassLoader(),
                new Class<?>[]{CommandSender.class},
                (proxy, method, args) -> switch (method.getName()) {
                    case "hasPermission" -> true;
                    case "toString" -> "StubConsole";
                    case "equals" -> proxy == args[0];
                    case "hashCode" -> System.identityHashCode(proxy);
                    default -> throw new UnsupportedOperationException("Unexpected CommandSender call: " + method.getName());
                }
        );
    }

    private static Database stubDatabase(Map<String, Set<UUID>> memberships) {
        return (Database) Proxy.newProxyInstance(
                Database.class.getClassLoader(),
                new Class<?>[]{Database.class},
                (proxy, method, args) -> {
                    if ("getBanksByMember".equals(method.getName()) && args != null && args.length == 1 && args[0] instanceof UUID uuid) {
                        return ALL_BANKS.stream()
                                .filter(bank -> memberships.getOrDefault(bank, Set.of()).contains(uuid))
                                .map(name -> new Bank(name, 0))
                                .toList();
                    }
                    throw new UnsupportedOperationException("Unexpected Database call: " + method.getName());
                }
        );
    }

    private static final class StubEconomy extends Economy {
        private final boolean bankSupport;
        private final List<String> banks;
        private final Map<String, Set<UUID>> memberships;

        private StubEconomy(boolean bankSupport, List<String> banks, Map<String, Set<UUID>> memberships) {
            this.bankSupport = bankSupport;
            this.banks = banks;
            this.memberships = memberships;
        }

        @Override
        public boolean hasBankSupport() {
            return bankSupport;
        }

        @Override
        public List<String> getBanks() {
            return banks;
        }

        @Override
        public EconomyResponse isBankMember(String name, OfflinePlayer player) {
            boolean isMember = memberships.getOrDefault(name, Set.of()).contains(player.getUniqueId());
            return new EconomyResponse(
                    0,
                    0,
                    isMember ? EconomyResponse.ResponseType.SUCCESS : EconomyResponse.ResponseType.FAILURE,
                    ""
            );
        }
    }
}
