package net.sabafly.emeraldbank.commands;

import com.mojang.brigadier.context.CommandContext;
import com.mojang.brigadier.context.StringRange;
import com.mojang.brigadier.suggestion.Suggestion;
import com.mojang.brigadier.suggestion.Suggestions;
import com.mojang.brigadier.suggestion.SuggestionsBuilder;
import io.papermc.paper.command.brigadier.CommandSourceStack;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.TextComponent;
import net.kyori.adventure.text.event.HoverEvent;
import net.kyori.adventure.text.format.NamedTextColor;
import net.kyori.adventure.text.serializer.plain.PlainTextComponentSerializer;
import net.milkbowl.vault.economy.EconomyResponse;
import net.sabafly.emeraldbank.bank.Bank;
import net.sabafly.emeraldbank.bank.Economy;
import net.sabafly.emeraldbank.bank.User;
import net.sabafly.emeraldbank.database.Database;
import net.sabafly.emeraldbank.database.impl.Base;
import org.bukkit.OfflinePlayer;
import org.bukkit.command.CommandSender;
import org.bukkit.entity.Player;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Proxy;
import java.sql.CallableStatement;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.PreparedStatement;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.stream.Collectors;

import static org.junit.jupiter.api.Assertions.*;

class BankQueryOptimizationTest {

    private QueryCountingH2Database db;
    private TestEconomy economy;
    private BankAccountArgumentType argumentType;

    @BeforeEach
    void setUp() {
        db = new QueryCountingH2Database("test_" + UUID.randomUUID().toString().replace("-", ""));
        db.setup();
        economy = new TestEconomy(db);
        argumentType = new BankAccountArgumentType(() -> economy, () -> db);
    }

    @AfterEach
    void tearDown() {
        if (db != null) {
            db.close();
        }
    }

    @Test
    void adminTabCompletionExecutesSingleQueryAndReturnsAllMatchingBanks() {
        UUID adminId = UUID.randomUUID();
        db.saveBank(new Bank("alpha_one", 10));
        db.saveBank(new Bank("alpha_two", 20));
        db.saveBank(new Bank("beta_one", 30));

        Player admin = mockPlayer(adminId, true);
        CommandContext<CommandSourceStack> ctx = mockContext(mockSource(admin));

        db.resetQueryCount();
        Suggestions suggestions = argumentType.listSuggestions(ctx, new SuggestionsBuilder("alpha", 0)).join();

        assertEquals(1, db.getQueryCount(), "Admin tab-completion must execute exactly 1 SQL query");
        assertEquals(
                List.of("alpha_one", "alpha_two"),
                suggestions.getList().stream().map(Suggestion::getText).toList()
        );
    }

    @Test
    void consoleSenderTabCompletionExecutesSingleQueryAndReturnsAllMatchingBanks() {
        db.saveBank(new Bank("guild_a", 0));
        db.saveBank(new Bank("guild_b", 0));
        db.saveBank(new Bank("town_a", 0));

        CommandSender console = mockConsoleSender();
        CommandContext<CommandSourceStack> ctx = mockContext(mockSource(console));

        db.resetQueryCount();
        Suggestions suggestions = argumentType.listSuggestions(ctx, new SuggestionsBuilder("guild_", 0)).join();

        assertEquals(1, db.getQueryCount(), "Non-player tab-completion must execute exactly 1 SQL query");
        assertEquals(
                List.of("guild_a", "guild_b"),
                suggestions.getList().stream().map(Suggestion::getText).toList()
        );
    }

    @Test
    void regularPlayerTabCompletionExecutesSingleQueryAndReturnsOnlyMemberBanks() {
        UUID playerId = UUID.randomUUID();
        UUID otherId = UUID.randomUUID();

        db.saveBank(new Bank("shop_alpha", 100));
        db.saveBank(new Bank("shop_beta", 200));
        db.saveBank(new Bank("shop_gamma", 300));
        db.saveBank(new Bank("vault_one", 400));

        db.addOwner("shop_alpha", playerId);
        db.addMember("shop_gamma", playerId);
        db.addOwner("shop_beta", otherId);
        db.addMember("vault_one", playerId);

        Player player = mockPlayer(playerId, false);
        CommandContext<CommandSourceStack> ctx = mockContext(mockSource(player));

        db.resetQueryCount();
        Suggestions suggestions = argumentType.listSuggestions(ctx, new SuggestionsBuilder("shop_", 0)).join();

        assertEquals(1, db.getQueryCount(), "Regular player tab-completion must execute exactly 1 SQL query");
        assertEquals(
                List.of("shop_alpha", "shop_gamma"),
                suggestions.getList().stream().map(Suggestion::getText).toList()
        );
    }

    @Test
    void tabCompletionEdgeCases() {
        UUID playerId = UUID.randomUUID();
        Player regularPlayer = mockPlayer(playerId, false);
        Player adminPlayer = mockPlayer(UUID.randomUUID(), true);
        CommandSender console = mockConsoleSender();

        // Empty bank table
        db.resetQueryCount();
        assertTrue(argumentType.listSuggestions(mockContext(mockSource(regularPlayer)), new SuggestionsBuilder("", 0)).join().isEmpty());
        assertEquals(1, db.getQueryCount());

        db.resetQueryCount();
        assertTrue(argumentType.listSuggestions(mockContext(mockSource(adminPlayer)), new SuggestionsBuilder("", 0)).join().isEmpty());
        assertEquals(1, db.getQueryCount());

        db.resetQueryCount();
        assertTrue(argumentType.listSuggestions(mockContext(mockSource(console)), new SuggestionsBuilder("", 0)).join().isEmpty());
        assertEquals(1, db.getQueryCount());

        // Player with zero memberships when banks exist
        db.saveBank(new Bank("bank_a", 50));
        db.saveBank(new Bank("bank_b", 60));

        db.resetQueryCount();
        assertTrue(argumentType.listSuggestions(mockContext(mockSource(regularPlayer)), new SuggestionsBuilder("bank", 0)).join().isEmpty());
        assertEquals(1, db.getQueryCount());

        // Banking disabled -> 0 queries
        economy.setBankSupport(false);
        db.resetQueryCount();
        assertTrue(argumentType.listSuggestions(mockContext(mockSource(adminPlayer)), new SuggestionsBuilder("", 0)).join().isEmpty());
        assertEquals(0, db.getQueryCount());
    }

    @Test
    void getBankMembersExecutesSingleQueryAndFormatsOwnersAndMembers() {
        UUID ownerId = UUID.randomUUID();
        UUID memberOneId = UUID.randomUUID();
        UUID memberTwoId = UUID.randomUUID();
        UUID otherBankUserId = UUID.randomUUID();

        db.saveBank(new Bank("guild", 500));
        db.saveBank(new Bank("other", 100));
        db.addOwner("guild", ownerId);
        db.addMember("guild", memberOneId);
        db.addMember("guild", memberTwoId);
        db.addOwner("other", otherBankUserId);

        db.resetQueryCount();
        List<Database.BankMember> members = db.getBankMembers("guild");

        assertEquals(1, db.getQueryCount(), "getBankMembers must execute exactly 1 SQL query");
        assertEquals(3, members.size());

        Map<UUID, Boolean> roleByUuid = members.stream()
                .collect(Collectors.toMap(m -> m.user().getUuid(), Database.BankMember::isOwner));
        assertEquals(Map.of(ownerId, true, memberOneId, false, memberTwoId, false), roleByUuid);

        // Verify exact Adventure Component rendering (colors, hover text, comma separator)
        Map<UUID, String> names = Map.of(ownerId, "Alice", memberOneId, "Bob", memberTwoId, "Charlie");
        Map<UUID, Database.BankMember> byUuid = members.stream()
                .collect(Collectors.toMap(m -> m.user().getUuid(), m -> m));
        List<Database.BankMember> ordered = List.of(
                byUuid.get(ownerId),
                byUuid.get(memberOneId),
                byUuid.get(memberTwoId)
        );
        Component rendered = BankCommand.formatBankMembers(ordered, u -> names.get(u.getUuid()));

        // Matches existing JoinConfiguration.separators(Component.text(", "), Component.empty()) behavior
        assertEquals("Alice, BobCharlie", PlainTextComponentSerializer.plainText().serialize(rendered));
        List<Component> children = rendered.children();
        assertEquals(4, children.size(), "Expected owner, comma separator, member, and last member");

        Component ownerComp = children.get(0);
        assertEquals(NamedTextColor.GREEN, ownerComp.color());
        Component ownerText = ownerComp.children().getFirst();
        assertEquals("Alice", ((TextComponent) ownerText).content());
        HoverEvent<?> ownerHover = ownerText.hoverEvent();
        assertNotNull(ownerHover);
        assertEquals("Owner", PlainTextComponentSerializer.plainText().serialize((Component) ownerHover.value()));

        assertEquals(", ", ((TextComponent) children.get(1)).content());

        Component memberComp = children.get(2);
        assertEquals(NamedTextColor.WHITE, memberComp.color());
        Component memberText = memberComp.children().getFirst();
        assertEquals("Bob", ((TextComponent) memberText).content());
        HoverEvent<?> memberHover = memberText.hoverEvent();
        assertNotNull(memberHover);
        assertEquals("Member", PlainTextComponentSerializer.plainText().serialize((Component) memberHover.value()));

        // Empty bank returns empty list in 1 query
        db.resetQueryCount();
        assertTrue(db.getBankMembers("nonexistent").isEmpty());
        assertEquals(1, db.getQueryCount());
    }

    @Test
    void getBankMembersThrowsIllegalStateExceptionOnSqlFailure() {
        db.setFailQueries(true);
        assertThrows(IllegalStateException.class, () -> db.getBankMembers("guild"));
    }

    @Test
    void seededDataset200Banks50MembersQueryCountAndLatencyComparison() {
        final int bankCount = 200;
        final int memberCount = 50;
        UUID regularPlayerId = UUID.randomUUID();

        // Seed 200 banks; regularPlayer is member of 10 of them
        for (int i = 0; i < bankCount; i++) {
            String bankName = String.format("bank_%03d", i);
            db.saveBank(new Bank(bankName, i * 10.0));
            if (i % 20 == 0) {
                db.addMember(bankName, regularPlayerId);
            }
        }

        // Seed 50 members on bank_001 (5 owners, 45 regular members)
        String targetBank = "bank_001";
        List<UUID> seededMembers = new ArrayList<>();
        for (int i = 0; i < memberCount; i++) {
            UUID memberId = UUID.randomUUID();
            seededMembers.add(memberId);
            if (i < 5) {
                db.addOwner(targetBank, memberId);
            } else {
                db.addMember(targetBank, memberId);
            }
        }

        Player regularPlayer = mockPlayer(regularPlayerId, false);
        CommandContext<CommandSourceStack> ctx = mockContext(mockSource(regularPlayer));

        // --- Baseline N+1 tab-completion (1 + B queries) ---
        db.resetQueryCount();
        long baselineTabStart = System.nanoTime();
        List<String> baselineTabSuggestions = economy.getBanks().stream()
                .filter(bank -> bank.startsWith("bank_"))
                .filter(bank -> economy.isBankMember(bank, regularPlayer).transactionSuccess() || regularPlayer.hasPermission("emeraldbank.admin"))
                .toList();
        long baselineTabNanos = System.nanoTime() - baselineTabStart;
        int baselineTabQueries = db.getQueryCount();

        // --- Post-fix tab-completion (1 query) ---
        db.resetQueryCount();
        long fixedTabStart = System.nanoTime();
        List<String> fixedTabSuggestions = argumentType
                .listSuggestions(ctx, new SuggestionsBuilder("bank_", 0))
                .join()
                .getList()
                .stream()
                .map(Suggestion::getText)
                .toList();
        long fixedTabNanos = System.nanoTime() - fixedTabStart;
        int fixedTabQueries = db.getQueryCount();

        assertEquals(1 + bankCount, baselineTabQueries, "Baseline tab-completion should run 1 + B queries");
        assertEquals(1, fixedTabQueries, "Optimized tab-completion must run 1 query");
        assertEquals(Set.copyOf(baselineTabSuggestions), Set.copyOf(fixedTabSuggestions));
        assertEquals(10, fixedTabSuggestions.size());

        // --- Baseline N+1 /bank account list (1 + M queries) ---
        db.resetQueryCount();
        long baselineListStart = System.nanoTime();
        List<User> baselineMembers = db.getMembers(targetBank);
        Map<UUID, Boolean> baselineRoles = baselineMembers.stream()
                .collect(Collectors.toMap(
                        User::getUuid,
                        m -> economy.isBankOwner(targetBank, mockOfflinePlayer(m.getUuid())).transactionSuccess()
                ));
        long baselineListNanos = System.nanoTime() - baselineListStart;
        int baselineListQueries = db.getQueryCount();

        // --- Post-fix /bank account list (1 query) ---
        db.resetQueryCount();
        long fixedListStart = System.nanoTime();
        List<Database.BankMember> fixedMembers = db.getBankMembers(targetBank);
        Map<UUID, Boolean> fixedRoles = fixedMembers.stream()
                .collect(Collectors.toMap(m -> m.user().getUuid(), Database.BankMember::isOwner));
        long fixedListNanos = System.nanoTime() - fixedListStart;
        int fixedListQueries = db.getQueryCount();

        assertEquals(1 + memberCount, baselineListQueries, "Baseline member listing should run 1 + M queries");
        assertEquals(1, fixedListQueries, "Optimized member listing must run 1 query");
        assertEquals(baselineRoles, fixedRoles);
        assertEquals(memberCount, fixedMembers.size());
        assertEquals(5, fixedMembers.stream().filter(Database.BankMember::isOwner).count());

        System.out.printf(
                "BENCHMARK [200 banks, 50 members]%n" +
                        "  Tab-completion: baseline=%d queries (%.3f ms) -> fixed=%d query (%.3f ms)%n" +
                        "  Member listing: baseline=%d queries (%.3f ms) -> fixed=%d query (%.3f ms)%n",
                baselineTabQueries, baselineTabNanos / 1_000_000.0,
                fixedTabQueries, fixedTabNanos / 1_000_000.0,
                baselineListQueries, baselineListNanos / 1_000_000.0,
                fixedListQueries, fixedListNanos / 1_000_000.0
        );
    }

    // --- Test doubles ---

    private static final class QueryCountingH2Database extends Base {
        private final String dbName;
        private Connection physicalConnection;
        private final AtomicInteger queryCount = new AtomicInteger();
        private volatile boolean failQueries = false;

        QueryCountingH2Database(String dbName) {
            this.dbName = dbName;
        }

        @Override
        public void setup() {
            try {
                physicalConnection = DriverManager.getConnection("jdbc:h2:mem:" + dbName + ";MODE=MySQL;DB_CLOSE_DELAY=-1");
                physicalConnection.setAutoCommit(true);
            } catch (SQLException e) {
                throw new RuntimeException(e);
            }
            super.setup();
        }

        @Override
        public Connection getConnection() {
            return (Connection) Proxy.newProxyInstance(
                    Connection.class.getClassLoader(),
                    new Class<?>[]{Connection.class},
                    (proxy, method, args) -> {
                        if ("close".equals(method.getName())) {
                            return null;
                        }
                        if (failQueries && ("prepareStatement".equals(method.getName())
                                || "prepareCall".equals(method.getName())
                                || "createStatement".equals(method.getName()))) {
                            throw new SQLException("Simulated SQL failure");
                        }
                        try {
                            Object result = method.invoke(physicalConnection, args);
                            if (result instanceof CallableStatement cs) {
                                return wrapStatement(cs, CallableStatement.class);
                            }
                            if (result instanceof PreparedStatement ps) {
                                return wrapStatement(ps, PreparedStatement.class);
                            }
                            if (result instanceof Statement st) {
                                return wrapStatement(st, Statement.class);
                            }
                            return result;
                        } catch (InvocationTargetException e) {
                            throw e.getCause();
                        }
                    }
            );
        }

        private <T extends Statement> T wrapStatement(T delegate, Class<T> iface) {
            @SuppressWarnings("unchecked")
            T proxy = (T) Proxy.newProxyInstance(
                    iface.getClassLoader(),
                    new Class<?>[]{iface},
                    (p, method, args) -> {
                        String name = method.getName();
                        if ("execute".equals(name) || "executeQuery".equals(name) || "executeUpdate".equals(name)) {
                            queryCount.incrementAndGet();
                        }
                        try {
                            return method.invoke(delegate, args);
                        } catch (InvocationTargetException e) {
                            throw e.getCause();
                        }
                    }
            );
            return proxy;
        }

        void resetQueryCount() {
            queryCount.set(0);
        }

        int getQueryCount() {
            return queryCount.get();
        }

        void setFailQueries(boolean failQueries) {
            this.failQueries = failQueries;
        }

        @Override
        public void close() {
            if (physicalConnection != null) {
                try {
                    physicalConnection.close();
                } catch (SQLException ignored) {
                }
            }
        }
    }

    private static final class TestEconomy extends Economy {
        private final Database database;
        private boolean bankSupport = true;

        TestEconomy(Database database) {
            this.database = database;
        }

        void setBankSupport(boolean bankSupport) {
            this.bankSupport = bankSupport;
        }

        @Override
        public boolean hasBankSupport() {
            return bankSupport;
        }

        @Override
        public List<String> getBanks() {
            return database.getBanks().stream().map(Bank::name).toList();
        }

        @Override
        public EconomyResponse isBankOwner(String name, OfflinePlayer player) {
            boolean match = database.getOwners(name).stream().anyMatch(owner -> owner.getUuid().equals(player.getUniqueId()));
            return new EconomyResponse(match ? -1 : 0, -1, match ? EconomyResponse.ResponseType.SUCCESS : EconomyResponse.ResponseType.FAILURE, "");
        }

        @Override
        public EconomyResponse isBankMember(String name, OfflinePlayer player) {
            boolean match = database.getMembers(name).stream().anyMatch(member -> member.getUuid().equals(player.getUniqueId()));
            return new EconomyResponse(match ? -1 : 0, -1, match ? EconomyResponse.ResponseType.SUCCESS : EconomyResponse.ResponseType.FAILURE, "");
        }
    }

    private static Player mockPlayer(UUID uuid, boolean admin) {
        return (Player) Proxy.newProxyInstance(
                Player.class.getClassLoader(),
                new Class<?>[]{Player.class},
                (proxy, method, args) -> switch (method.getName()) {
                    case "getUniqueId" -> uuid;
                    case "hasPermission" -> admin && args != null && args.length == 1 && "emeraldbank.admin".equals(args[0]);
                    case "equals" -> proxy == args[0];
                    case "hashCode" -> System.identityHashCode(proxy);
                    case "toString" -> "MockPlayer(" + uuid + ", admin=" + admin + ")";
                    default -> throw new UnsupportedOperationException(method.getName());
                }
        );
    }

    private static OfflinePlayer mockOfflinePlayer(UUID uuid) {
        return (OfflinePlayer) Proxy.newProxyInstance(
                OfflinePlayer.class.getClassLoader(),
                new Class<?>[]{OfflinePlayer.class},
                (proxy, method, args) -> switch (method.getName()) {
                    case "getUniqueId" -> uuid;
                    case "equals" -> proxy == args[0];
                    case "hashCode" -> System.identityHashCode(proxy);
                    default -> throw new UnsupportedOperationException(method.getName());
                }
        );
    }

    private static CommandSender mockConsoleSender() {
        return (CommandSender) Proxy.newProxyInstance(
                CommandSender.class.getClassLoader(),
                new Class<?>[]{CommandSender.class},
                (proxy, method, args) -> switch (method.getName()) {
                    case "hasPermission" -> true;
                    case "equals" -> proxy == args[0];
                    case "hashCode" -> System.identityHashCode(proxy);
                    case "toString" -> "MockConsoleSender";
                    default -> throw new UnsupportedOperationException(method.getName());
                }
        );
    }

    private static CommandSourceStack mockSource(CommandSender sender) {
        return (CommandSourceStack) Proxy.newProxyInstance(
                CommandSourceStack.class.getClassLoader(),
                new Class<?>[]{CommandSourceStack.class},
                (proxy, method, args) -> switch (method.getName()) {
                    case "getSender" -> sender;
                    case "equals" -> proxy == args[0];
                    case "hashCode" -> System.identityHashCode(proxy);
                    default -> throw new UnsupportedOperationException(method.getName());
                }
        );
    }

    private static CommandContext<CommandSourceStack> mockContext(CommandSourceStack source) {
        return new CommandContext<>(source, "", Map.of(), null, null, List.of(), StringRange.at(0), null, null, false);
    }
}
