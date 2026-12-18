package net.sabafly.emeraldbank.database.impl;

import net.sabafly.emeraldbank.bank.Bank;
import net.sabafly.emeraldbank.bank.User;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.List;
import java.util.Locale;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;

class BaseIndexTest {

    private TestH2Database database;

    @BeforeEach
    void setUp() {
        database = new TestH2Database("emeraldbank_test_" + UUID.randomUUID().toString().replace("-", ""));
    }

    @AfterEach
    void tearDown() {
        if (database != null) {
            database.close();
        }
    }

    @Test
    void setupCreatesSecondaryIndexesAndIsIdempotent() throws SQLException {
        database.setup();
        database.setup();

        try (Connection connection = database.getConnection()) {
            assertTrue(database.indexExists(connection, "emeraldbank_users", "idx_emeraldbank_users_balance"));
            assertTrue(database.indexExists(connection, "emeraldbank_bank_members", "idx_emeraldbank_bank_members_member"));
        }
    }

    @Test
    void setupUpgradesPreExistingTablesWithoutIndexes() throws SQLException {
        UUID userId = UUID.randomUUID();
        try (Connection connection = database.getConnection(); Statement stmt = connection.createStatement()) {
            stmt.execute("""
                    CREATE TABLE emeraldbank_users (
                        uuid VARCHAR(36) PRIMARY KEY,
                        balance DOUBLE NOT NULL,
                        use_wallet_first BOOLEAN NOT NULL,
                        offline_transaction DOUBLE
                    )
                    """);
            stmt.execute("""
                    CREATE TABLE emeraldbank_banks (
                        name VARCHAR(36) PRIMARY KEY,
                        balance DOUBLE NOT NULL
                    )
                    """);
            stmt.execute("""
                    CREATE TABLE emeraldbank_bank_members (
                        bank VARCHAR(36) NOT NULL REFERENCES emeraldbank_banks(name) ON DELETE CASCADE,
                        member VARCHAR(36) NOT NULL REFERENCES emeraldbank_users(uuid) ON DELETE CASCADE,
                        is_owner BOOLEAN NOT NULL,
                        PRIMARY KEY (bank, member)
                    )
                    """);
            stmt.executeUpdate("INSERT INTO emeraldbank_users VALUES ('" + userId + "', 250.0, FALSE, NULL)");
            stmt.executeUpdate("INSERT INTO emeraldbank_banks VALUES ('vault', 1000.0)");
            stmt.executeUpdate("INSERT INTO emeraldbank_bank_members VALUES ('vault', '" + userId + "', TRUE)");

            assertFalse(database.indexExists(connection, "emeraldbank_users", "idx_emeraldbank_users_balance"));
            assertFalse(database.indexExists(connection, "emeraldbank_bank_members", "idx_emeraldbank_bank_members_member"));
        }

        database.setup();
        database.setup();

        try (Connection connection = database.getConnection()) {
            assertTrue(database.indexExists(connection, "emeraldbank_users", "idx_emeraldbank_users_balance"));
            assertTrue(database.indexExists(connection, "emeraldbank_bank_members", "idx_emeraldbank_bank_members_member"));
        }

        User top = database.getUserTop(1);
        assertNotNull(top);
        assertEquals(userId, top.getUuid());
        assertEquals(250.0, top.wallet());

        List<Bank> ownedBanks = database.getBanksByOwner(userId);
        assertEquals(1, ownedBanks.size());
        assertEquals("vault", ownedBanks.getFirst().name());
    }

    @Test
    void duplicateIndexErrorDetectionAndPropagation() throws SQLException {
        assertTrue(Base.isDuplicateIndexError(new SQLException("Index already exists", "42S11", 42111)));
        assertTrue(Base.isDuplicateIndexError(new SQLException("Duplicate key name", "42000", 1061)));
        assertFalse(Base.isDuplicateIndexError(new SQLException("Syntax error", "42000", 1064)));

        database.setup();

        try (Connection connection = database.getConnection()) {
            // Simulate concurrent index creation where metadata check did not match the actual index name
            assertDoesNotThrow(() -> database.ensureIndex(
                    connection,
                    "emeraldbank_users",
                    "non_matching_check_name",
                    "CREATE INDEX idx_emeraldbank_users_balance ON emeraldbank_users (balance DESC)"
            ));

            // Unexpected SQL errors must propagate
            assertThrows(SQLException.class, () -> database.ensureIndex(
                    connection,
                    "emeraldbank_users",
                    "idx_invalid",
                    "CREATE INDEX idx_invalid ON nonexistent_table (balance)"
            ));
        }
    }

    @Test
    void queriesUseSecondaryIndexesAndReturnExpectedResults() throws SQLException {
        database.setup();
        SeedResult seed = seedDatabase(database, 2_000, 1_000);

        try (Connection connection = database.getConnection()) {
            String userTopPlan = explain(connection,
                    "EXPLAIN SELECT * FROM emeraldbank_users ORDER BY balance DESC LIMIT 1 OFFSET 5");
            String topUsersPlan = explain(connection,
                    "EXPLAIN SELECT * FROM emeraldbank_users ORDER BY balance DESC LIMIT 10 OFFSET 20");
            String banksByOwnerPlan = explain(connection,
                    "EXPLAIN SELECT * FROM emeraldbank_banks WHERE name IN (SELECT bank FROM emeraldbank_bank_members WHERE member = ? AND is_owner = TRUE)",
                    seed.targetMember.toString());
            String banksByMemberPlan = explain(connection,
                    "EXPLAIN SELECT * FROM emeraldbank_banks WHERE name IN (SELECT bank FROM emeraldbank_bank_members WHERE member = ?)",
                    seed.targetMember.toString());

            assertTrue(userTopPlan.toUpperCase(Locale.ROOT).contains("IDX_EMERALDBANK_USERS_BALANCE"),
                    "Expected getUserTop to use idx_emeraldbank_users_balance, got:\n" + userTopPlan);
            assertTrue(topUsersPlan.toUpperCase(Locale.ROOT).contains("IDX_EMERALDBANK_USERS_BALANCE"),
                    "Expected getTopUsers to use idx_emeraldbank_users_balance, got:\n" + topUsersPlan);
            assertTrue(banksByOwnerPlan.toUpperCase(Locale.ROOT).contains("IDX_EMERALDBANK_BANK_MEMBERS_MEMBER"),
                    "Expected getBanksByOwner to use idx_emeraldbank_bank_members_member, got:\n" + banksByOwnerPlan);
            assertTrue(banksByMemberPlan.toUpperCase(Locale.ROOT).contains("IDX_EMERALDBANK_BANK_MEMBERS_MEMBER"),
                    "Expected getBanksByMember to use idx_emeraldbank_bank_members_member, got:\n" + banksByMemberPlan);
        }

        User rank1 = database.getUserTop(1);
        assertNotNull(rank1);
        assertEquals(seed.richestUser, rank1.getUuid());
        assertEquals(2000.0, rank1.wallet());

        List<User> top5 = database.getTopUsers(0, 5);
        assertEquals(5, top5.size());
        assertEquals(2000.0, top5.get(0).wallet());
        assertEquals(1999.0, top5.get(1).wallet());
        assertEquals(1996.0, top5.get(4).wallet());

        List<Bank> ownedBanks = database.getBanksByOwner(seed.targetMember);
        assertEquals(1, ownedBanks.size());
        assertEquals(seed.targetOwnedBank, ownedBanks.getFirst().name());

        List<Bank> memberBanks = database.getBanksByMember(seed.targetMember);
        assertEquals(2, memberBanks.size());
    }

    @Test
    @Tag("performance")
    void benchmarkIndexedVsUnindexedQueries() throws SQLException {
        int userCount = 10_000;
        int membershipCount = 5_000;
        int iterations = 100;

        database.setup();
        SeedResult seed = seedDatabase(database, userCount, membershipCount);

        // Drop secondary indexes (and H2's auto-created FK index on member to mirror MySQL, which ignores inline REFERENCES)
        try (Connection connection = database.getConnection(); Statement stmt = connection.createStatement()) {
            stmt.execute("DROP INDEX idx_emeraldbank_users_balance");
            stmt.execute("DROP INDEX idx_emeraldbank_bank_members_member");
            try (ResultSet rs = connection.getMetaData().getImportedKeys(connection.getCatalog(), connection.getSchema(), "EMERALDBANK_BANK_MEMBERS")) {
                while (rs.next()) {
                    String fkName = rs.getString("FK_NAME");
                    if (fkName != null) {
                        stmt.execute("ALTER TABLE emeraldbank_bank_members DROP CONSTRAINT " + fkName);
                    }
                }
            }
            stmt.execute("ANALYZE");
        }

        BenchmarkResult unindexed = runBenchmark(database, seed, iterations);

        // Re-create secondary indexes via Base.setup() and measure indexed performance
        database.setup();
        try (Connection connection = database.getConnection(); Statement stmt = connection.createStatement()) {
            stmt.execute("ANALYZE");
        }

        BenchmarkResult indexed = runBenchmark(database, seed, iterations);

        System.out.printf(Locale.ROOT,
                "Benchmark (%d users, %d memberships, %d iterations):%n" +
                "  getUserTop:       unindexed=%.2f ms, indexed=%.2f ms (%.2fx)%n" +
                "  getTopUsers:      unindexed=%.2f ms, indexed=%.2f ms (%.2fx)%n" +
                "  getBanksByOwner:  unindexed=%.2f ms, indexed=%.2f ms (%.2fx)%n" +
                "  getBanksByMember: unindexed=%.2f ms, indexed=%.2f ms (%.2fx)%n",
                userCount, membershipCount, iterations,
                unindexed.userTopMs, indexed.userTopMs, unindexed.userTopMs / Math.max(indexed.userTopMs, 0.001),
                unindexed.topUsersMs, indexed.topUsersMs, unindexed.topUsersMs / Math.max(indexed.topUsersMs, 0.001),
                unindexed.banksByOwnerMs, indexed.banksByOwnerMs, unindexed.banksByOwnerMs / Math.max(indexed.banksByOwnerMs, 0.001),
                unindexed.banksByMemberMs, indexed.banksByMemberMs, unindexed.banksByMemberMs / Math.max(indexed.banksByMemberMs, 0.001)
        );

        assertTrue(indexed.userTopMs < unindexed.userTopMs,
                "Expected indexed getUserTop (" + indexed.userTopMs + " ms) to be faster than unindexed (" + unindexed.userTopMs + " ms)");
        assertTrue(indexed.topUsersMs < unindexed.topUsersMs,
                "Expected indexed getTopUsers (" + indexed.topUsersMs + " ms) to be faster than unindexed (" + unindexed.topUsersMs + " ms)");
        assertTrue(indexed.banksByOwnerMs < unindexed.banksByOwnerMs,
                "Expected indexed getBanksByOwner (" + indexed.banksByOwnerMs + " ms) to be faster than unindexed (" + unindexed.banksByOwnerMs + " ms)");
        assertTrue(indexed.banksByMemberMs < unindexed.banksByMemberMs,
                "Expected indexed getBanksByMember (" + indexed.banksByMemberMs + " ms) to be faster than unindexed (" + unindexed.banksByMemberMs + " ms)");
    }

    private BenchmarkResult runBenchmark(Base db, SeedResult seed, int iterations) {
        // Warmup
        for (int i = 0; i < 5; i++) {
            db.getUserTop(1 + i);
            db.getTopUsers(i * 10, 10);
            db.getBanksByOwner(seed.sampleMembers[i % seed.sampleMembers.length]);
            db.getBanksByMember(seed.sampleMembers[i % seed.sampleMembers.length]);
        }

        // Vary query parameters across iterations to avoid H2's small per-session query cache
        long t0 = System.nanoTime();
        for (int i = 0; i < iterations; i++) {
            assertNotNull(db.getUserTop(1 + (i % 25)));
        }
        double userTopMs = (System.nanoTime() - t0) / 1_000_000.0;

        long t1 = System.nanoTime();
        for (int i = 0; i < iterations; i++) {
            assertEquals(10, db.getTopUsers((i % 25) * 10, 10).size());
        }
        double topUsersMs = (System.nanoTime() - t1) / 1_000_000.0;

        long t2 = System.nanoTime();
        for (int i = 0; i < iterations; i++) {
            db.getBanksByOwner(seed.sampleMembers[i % seed.sampleMembers.length]);
        }
        double banksByOwnerMs = (System.nanoTime() - t2) / 1_000_000.0;

        long t3 = System.nanoTime();
        for (int i = 0; i < iterations; i++) {
            db.getBanksByMember(seed.sampleMembers[i % seed.sampleMembers.length]);
        }
        double banksByMemberMs = (System.nanoTime() - t3) / 1_000_000.0;

        return new BenchmarkResult(userTopMs, topUsersMs, banksByOwnerMs, banksByMemberMs);
    }

    private SeedResult seedDatabase(Base db, int userCount, int membershipCount) throws SQLException {
        UUID richestUser = null;
        UUID targetMember = null;
        UUID[] sampleMembers = new UUID[25];
        String targetOwnedBank = "bank_0";

        try (Connection connection = db.getConnection()) {
            boolean originalAutoCommit = connection.getAutoCommit();
            connection.setAutoCommit(false);
            try (PreparedStatement insertUser = connection.prepareStatement(
                    "INSERT INTO emeraldbank_users (uuid, balance, use_wallet_first, offline_transaction) VALUES (?, ?, FALSE, NULL)");
                 PreparedStatement insertBank = connection.prepareStatement(
                         "INSERT INTO emeraldbank_banks (name, balance) VALUES (?, ?)");
                 PreparedStatement insertMember = connection.prepareStatement(
                         "INSERT INTO emeraldbank_bank_members (bank, member, is_owner) VALUES (?, ?, ?)")) {

                UUID[] users = new UUID[userCount];
                for (int i = 0; i < userCount; i++) {
                    UUID uuid = UUID.randomUUID();
                    users[i] = uuid;
                    double balance = i + 1;
                    if (i == userCount - 1) {
                        richestUser = uuid;
                    }
                    insertUser.setString(1, uuid.toString());
                    insertUser.setDouble(2, balance);
                    insertUser.addBatch();
                }
                insertUser.executeBatch();

                int bankCount = Math.max(10, membershipCount / 2);
                for (int i = 0; i < bankCount; i++) {
                    insertBank.setString(1, "bank_" + i);
                    insertBank.setDouble(2, i * 100.0);
                    insertBank.addBatch();
                }
                insertBank.executeBatch();

                targetMember = users[0];
                System.arraycopy(users, 0, sampleMembers, 0, Math.min(sampleMembers.length, users.length));
                // Target member owns bank_0 and is a non-owner member of bank_1
                insertMember.setString(1, targetOwnedBank);
                insertMember.setString(2, targetMember.toString());
                insertMember.setBoolean(3, true);
                insertMember.addBatch();

                insertMember.setString(1, "bank_1");
                insertMember.setString(2, targetMember.toString());
                insertMember.setBoolean(3, false);
                insertMember.addBatch();

                for (int i = 2; i < membershipCount; i++) {
                    String bankName = "bank_" + (i % bankCount);
                    UUID memberUuid = users[1 + (i % (userCount - 1))];
                    insertMember.setString(1, bankName);
                    insertMember.setString(2, memberUuid.toString());
                    insertMember.setBoolean(3, i % 5 == 0);
                    insertMember.addBatch();
                }
                insertMember.executeBatch();

                connection.commit();
            } finally {
                connection.setAutoCommit(originalAutoCommit);
            }

            try (Statement stmt = connection.createStatement()) {
                stmt.execute("ANALYZE");
            }
        }

        return new SeedResult(richestUser, targetMember, targetOwnedBank, sampleMembers);
    }

    private String explain(Connection connection, String sql, Object... params) throws SQLException {
        try (PreparedStatement ps = connection.prepareStatement(sql)) {
            for (int i = 0; i < params.length; i++) {
                ps.setObject(i + 1, params[i]);
            }
            try (ResultSet rs = ps.executeQuery()) {
                StringBuilder plan = new StringBuilder();
                while (rs.next()) {
                    plan.append(rs.getString(1)).append('\n');
                }
                return plan.toString();
            }
        }
    }

    private record SeedResult(UUID richestUser, UUID targetMember, String targetOwnedBank, UUID[] sampleMembers) {
    }

    private record BenchmarkResult(double userTopMs, double topUsersMs, double banksByOwnerMs, double banksByMemberMs) {
    }

    private static class TestH2Database extends Base {
        private final NonClosingH2Connection connection;

        TestH2Database(String dbName) {
            try {
                this.connection = new NonClosingH2Connection("jdbc:h2:mem:" + dbName + ";mode=MySQL");
                this.connection.setAutoCommit(true);
            } catch (SQLException e) {
                throw new RuntimeException(e);
            }
        }

        @Override
        public Connection getConnection() {
            return connection;
        }

        @Override
        public void close() {
            try {
                connection.realClose();
            } catch (SQLException ignored) {
            }
        }

        private static class NonClosingH2Connection extends org.h2.jdbc.JdbcConnection {
            NonClosingH2Connection(String url) throws SQLException {
                super(url, new java.util.Properties(), "", null, false);
            }

            @Override
            public synchronized void close() {
            }

            public synchronized void realClose() throws SQLException {
                super.close();
            }
        }
    }
}
