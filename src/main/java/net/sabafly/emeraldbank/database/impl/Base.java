package net.sabafly.emeraldbank.database.impl;

import net.sabafly.emeraldbank.bank.Bank;
import net.sabafly.emeraldbank.bank.User;
import net.sabafly.emeraldbank.database.Database;
import org.apache.commons.dbutils.QueryRunner;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

import java.sql.Connection;
import java.sql.DatabaseMetaData;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Optional;
import java.util.UUID;

public abstract class Base implements Database {

    private QueryRunner runner;

    private final String CREATE_TABLE_USERS = """
            CREATE TABLE IF NOT EXISTS emeraldbank_users (
                uuid VARCHAR(36) PRIMARY KEY,
                balance DOUBLE NOT NULL,
                use_wallet_first BOOLEAN NOT NULL,
                offline_transaction DOUBLE
            )
            """;

    private final String CREATE_TABLE_BANKS = """
            CREATE TABLE IF NOT EXISTS emeraldbank_banks (
                name VARCHAR(36) PRIMARY KEY,
                balance DOUBLE NOT NULL
            )
            """;

    private final String CREATE_TABLE_BANK_MEMBERS = """
            CREATE TABLE IF NOT EXISTS emeraldbank_bank_members (
                bank VARCHAR(36) NOT NULL REFERENCES emeraldbank_banks(name) ON DELETE CASCADE,
                member VARCHAR(36) NOT NULL REFERENCES emeraldbank_users(uuid) ON DELETE CASCADE,
                is_owner BOOLEAN NOT NULL,
                PRIMARY KEY (bank, member)
            )
            """;

//    private final String CREATE_TABLE_TRANSACTIONS = """
//            CREATE TABLE IF NOT EXISTS emeraldbank_transactions (
//                id SERIAL PRIMARY KEY,
//                sender VARCHAR(36) NOT NULL REFERENCES emeraldbank_users(uuid) ON DELETE CASCADE,
//                receiver VARCHAR(36) NOT NULL REFERENCES emeraldbank_users(uuid) ON DELETE CASCADE,
//                amount DOUBLE NOT NULL,
//                date TIMESTAMP NOT NULL
//            )
//            """;

    private static final String INDEX_USERS_BALANCE = "idx_emeraldbank_users_balance";
    private static final String CREATE_INDEX_USERS_BALANCE =
            "CREATE INDEX idx_emeraldbank_users_balance ON emeraldbank_users (balance DESC)";

    private static final String INDEX_BANK_MEMBERS_MEMBER = "idx_emeraldbank_bank_members_member";
    private static final String CREATE_INDEX_BANK_MEMBERS_MEMBER =
            "CREATE INDEX idx_emeraldbank_bank_members_member ON emeraldbank_bank_members (member, is_owner, bank)";

    public abstract Connection getConnection();

    @Override
    public void setup() {
        runner = new QueryRunner();

        try (Connection connection = getConnection()) {
            runner.execute(connection, CREATE_TABLE_USERS);
            runner.execute(connection, CREATE_TABLE_BANKS);
            runner.execute(connection, CREATE_TABLE_BANK_MEMBERS);
            ensureIndex(connection, "emeraldbank_users", INDEX_USERS_BALANCE, CREATE_INDEX_USERS_BALANCE);
            ensureIndex(connection, "emeraldbank_bank_members", INDEX_BANK_MEMBERS_MEMBER, CREATE_INDEX_BANK_MEMBERS_MEMBER);
//            runner.execute(connection, CREATE_TABLE_TRANSACTIONS);
        } catch (Exception e) {
            e.printStackTrace();
        }
    }

    private static @Nullable Double getNullableDouble(ResultSet rs, String column) throws SQLException {
        return rs.getObject(column) == null ? null : rs.getDouble(column);
    }

    private void ensureUserExists(Connection connection, @NotNull UUID uuid) throws SQLException {
        runner.update(connection, "INSERT IGNORE INTO emeraldbank_users (uuid, balance, use_wallet_first, offline_transaction) VALUES (?, 0, FALSE, NULL)", uuid.toString());
    }

    void ensureIndex(Connection connection, String tableName, String indexName, String createIndexSql) throws SQLException {
        if (indexExists(connection, tableName, indexName)) {
            return;
        }
        try {
            runner.execute(connection, createIndexSql);
        } catch (SQLException e) {
            if (!isDuplicateIndexError(e)) {
                throw e;
            }
        }
    }

    boolean indexExists(Connection connection, String tableName, String indexName) throws SQLException {
        DatabaseMetaData metaData = connection.getMetaData();
        String catalog = connection.getCatalog();
        String schema = connection.getSchema();
        String normalizedTable = metaData.storesUpperCaseIdentifiers()
                ? tableName.toUpperCase(Locale.ROOT)
                : metaData.storesLowerCaseIdentifiers()
                ? tableName.toLowerCase(Locale.ROOT)
                : tableName;

        if (hasIndex(metaData, catalog, schema, normalizedTable, indexName)) {
            return true;
        }
        if (!normalizedTable.equals(tableName)) {
            return hasIndex(metaData, catalog, schema, tableName, indexName);
        }
        return false;
    }

    private boolean hasIndex(DatabaseMetaData metaData, String catalog, String schema, String tableName, String indexName) throws SQLException {
        try (ResultSet rs = metaData.getIndexInfo(catalog, schema, tableName, false, true)) {
            while (rs.next()) {
                String existingIndexName = rs.getString("INDEX_NAME");
                if (existingIndexName != null && existingIndexName.equalsIgnoreCase(indexName)) {
                    return true;
                }
            }
        }
        return false;
    }

    static boolean isDuplicateIndexError(SQLException e) {
        return "42S11".equalsIgnoreCase(e.getSQLState()) || e.getErrorCode() == 1061;
    }

    @Override
    public @NotNull User getUser(@NotNull UUID uuid) {
        try (Connection connection = getConnection()) {
            User user = runner.query(connection, "SELECT * FROM emeraldbank_users WHERE uuid = ?", rs -> {
                if (!rs.next()) {
                    return null;
                }
                return new User(uuid, rs.getDouble("balance"), rs.getBoolean("use_wallet_first"), getNullableDouble(rs, "offline_transaction"));
            }, uuid.toString());
            if (user != null) {
                return user;
            }
            ensureUserExists(connection, uuid);
            return runner.query(connection, "SELECT * FROM emeraldbank_users WHERE uuid = ?", rs -> {
                if (!rs.next()) {
                    return new User(uuid, 0, false, null);
                }
                return new User(uuid, rs.getDouble("balance"), rs.getBoolean("use_wallet_first"), getNullableDouble(rs, "offline_transaction"));
            }, uuid.toString());
        } catch (Exception e) {
            e.printStackTrace();
        }
        throw new IllegalStateException("Failed to get user");
    }

    @Override
    public void saveUser(@NotNull User user) {
        try (Connection connection = getConnection()) {
            runner.update(connection, "INSERT INTO emeraldbank_users (uuid, balance, use_wallet_first, offline_transaction) VALUES (?, ?, ?, ?) ON DUPLICATE KEY UPDATE balance = ?, use_wallet_first = ?, offline_transaction = ?",
                    user.getUuid().toString(), user.wallet(), user.isUseWalletFirst(), user.getOfflineTransaction(),
                    user.wallet(), user.isUseWalletFirst(), user.getOfflineTransaction()
            );
        } catch (Exception e) {
            e.printStackTrace();
        }
    }

    @Override
    public @NotNull Optional<Bank> getBank(@NotNull String name) {
        try (Connection connection = getConnection()) {
            return Optional.ofNullable(runner.query(connection, "SELECT * FROM emeraldbank_banks WHERE name = ?", rs -> {
                if (!rs.next()) {
                    return null;
                }
                return new Bank(rs.getString("name"), rs.getDouble("balance"));
            }, name));
        } catch (Exception e) {
            e.printStackTrace();
        }
        return Optional.empty();
    }

    @Override
    public @NotNull List<@NotNull User> getUsers() {
        try (Connection connection = getConnection()) {
            return runner.query(connection, "SELECT * FROM emeraldbank_users", rs -> {
                List<User> users = new ArrayList<>();
                while (rs.next()) {
                    users.add(new User(UUID.fromString(rs.getString("uuid")), rs.getDouble("balance"), rs.getBoolean("use_wallet_first"), rs.getDouble("offline_transaction")));
                }
                return users;
            });
        } catch (Exception e) {
            e.printStackTrace();
        }
        return List.of();
    }

    @Override
    public int getBankCount() {
        try (Connection connection = getConnection()) {
            return runner.query(connection, "SELECT COUNT(*) FROM emeraldbank_banks", rs -> {
                rs.next();
                return rs.getInt(1);
            });
        } catch (Exception e) {
            e.printStackTrace();
        }
        return 0;
    }

    @Override
    public int getUserCount() {
        try (Connection connection = getConnection()) {
            return runner.query(connection, "SELECT COUNT(*) FROM emeraldbank_users", rs -> {
                rs.next();
                return rs.getInt(1);
            });
        } catch (Exception e) {
            e.printStackTrace();
        }
        return 0;
    }

    @Override
    public @Nullable User getUserTop(int position) {
        try (Connection connection = getConnection()) {
            return runner.query(connection, "SELECT * FROM emeraldbank_users ORDER BY balance DESC LIMIT 1 OFFSET ?", rs -> {
                if (!rs.next()) {
                    return null;
                }
                return new User(UUID.fromString(rs.getString("uuid")), rs.getDouble("balance"), rs.getBoolean("use_wallet_first"), rs.getDouble("offline_transaction"));
            }, position - 1);
        } catch (Exception e) {
            e.printStackTrace();
        }
        throw new IllegalStateException("Failed to get user top");
    }

    @Override
    public @NotNull List<@NotNull User> getTopUsers(int after, int limit) {
        try (Connection connection = getConnection()) {
            return runner.query(connection, "SELECT * FROM emeraldbank_users ORDER BY balance DESC LIMIT ? OFFSET ?", rs -> {
                List<User> users = new ArrayList<>();
                while (rs.next()) {
                    users.add(new User(UUID.fromString(rs.getString("uuid")), rs.getDouble("balance"), rs.getBoolean("use_wallet_first"), rs.getDouble("offline_transaction")));
                }
                return users;
            }, limit, after);
        } catch (Exception e) {
            e.printStackTrace();
        }
        return List.of();
    }

    @Override
    public void saveBank(@NotNull Bank bank) {
        try (Connection connection = getConnection()) {
            runner.update(connection, "INSERT INTO emeraldbank_banks (name, balance) VALUES (?, ?) ON DUPLICATE KEY UPDATE balance = ?",
                    bank.name(), bank.balance(), bank.balance());
        } catch (Exception e) {
            e.printStackTrace();
        }
    }

    @Override
    public @NotNull List<Bank> getBanksByOwner(@NotNull UUID owner) {
        try (Connection connection = getConnection()) {
            return runner.query(connection, "SELECT * FROM emeraldbank_banks WHERE name IN (SELECT bank FROM emeraldbank_bank_members WHERE member = ? AND is_owner = TRUE)", rs -> {
                List<Bank> banks = new ArrayList<>();
                while (rs.next()) {
                    banks.add(new Bank(rs.getString("name"), rs.getDouble("balance")));
                }
                return banks;
            }, owner.toString());
        } catch (Exception e) {
            e.printStackTrace();
        }
        throw new IllegalStateException("Failed to get banks by owner");
    }

    @Override
    public @NotNull List<Bank> getBanksByMember(@NotNull UUID member) {
        try (Connection connection = getConnection()) {
            return runner.query(connection, "SELECT * FROM emeraldbank_banks WHERE name IN (SELECT bank FROM emeraldbank_bank_members WHERE member = ?)", rs -> {
                List<Bank> banks = new ArrayList<>();
                while (rs.next()) {
                    banks.add(new Bank(rs.getString("name"), rs.getDouble("balance")));
                }
                return banks;
            }, member.toString());
        } catch (Exception e) {
            e.printStackTrace();
        }
        throw new IllegalStateException("Failed to get banks by member");
    }

    @Override
    public void deleteBank(@NotNull String name) {
        try (Connection connection = getConnection()) {
            runner.update(connection, "DELETE FROM emeraldbank_banks WHERE name = ?", name);
        } catch (Exception e) {
            e.printStackTrace();
        }
    }

    @Override
    public @NotNull List<User> getMembers(@NotNull String bank) {
        try (Connection connection = getConnection()) {
            return runner.query(connection, "SELECT * FROM emeraldbank_users WHERE uuid IN (SELECT member FROM emeraldbank_bank_members WHERE bank = ?)", rs -> {
                List<User> users = new ArrayList<>();
                while (rs.next()) {
                    users.add(new User(UUID.fromString(rs.getString("uuid")), rs.getDouble("balance"), rs.getBoolean("use_wallet_first"), rs.getDouble("offline_transaction")));
                }
                return users;
            }, bank);
        } catch (Exception e) {
            e.printStackTrace();
        }
        throw new IllegalStateException("Failed to get members");
    }

    @Override
    public @NotNull List<BankMember> getBankMembers(@NotNull String bank) {
        try (Connection connection = getConnection()) {
            return runner.query(connection, """
                    SELECT u.uuid, u.balance, u.use_wallet_first, u.offline_transaction, m.is_owner
                    FROM emeraldbank_users u
                    INNER JOIN emeraldbank_bank_members m ON u.uuid = m.member
                    WHERE m.bank = ?
                    """, rs -> {
                List<BankMember> members = new ArrayList<>();
                while (rs.next()) {
                    User user = new User(
                            UUID.fromString(rs.getString("uuid")),
                            rs.getDouble("balance"),
                            rs.getBoolean("use_wallet_first"),
                            rs.getDouble("offline_transaction")
                    );
                    members.add(new BankMember(user, rs.getBoolean("is_owner")));
                }
                return members;
            }, bank);
        } catch (Exception e) {
            e.printStackTrace();
        }
        throw new IllegalStateException("Failed to get bank members");
    }

    @Override
    public void addMember(@NotNull String bank, @NotNull UUID member) {
        getUser(member);
        try (Connection connection = getConnection()) {
            runner.update(connection, "INSERT IGNORE INTO emeraldbank_bank_members (bank, member, is_owner) VALUES (?, ?, FALSE)",
                    bank, member.toString());
        } catch (Exception e) {
            e.printStackTrace();
        }
    }

    @Override
    public void removeMember(@NotNull String bank, @NotNull UUID member) {
        try (Connection connection = getConnection()) {
            runner.update(connection, "DELETE FROM emeraldbank_bank_members WHERE bank = ? AND member = ?", bank, member.toString());
        } catch (Exception e) {
            e.printStackTrace();
        }
    }

    @Override
    public boolean existsUser(UUID uniqueId) {
        try (Connection connection = getConnection()) {
            return runner.query(connection, "SELECT EXISTS(SELECT 1 FROM emeraldbank_users WHERE uuid = ?)", rs -> {
                rs.next();
                return rs.getBoolean(1);
            }, uniqueId.toString());
        } catch (Exception e) {
            e.printStackTrace();
        }
        throw new IllegalStateException("Failed to check if user exists");
    }

    @Override
    public @NotNull List<User> getOwners(String name) {
        try (Connection connection = getConnection()) {
            return runner.query(connection, "SELECT * FROM emeraldbank_users WHERE uuid IN (SELECT member FROM emeraldbank_bank_members WHERE bank = ? AND is_owner = TRUE)", rs -> {
                List<User> users = new ArrayList<>();
                while (rs.next()) {
                    users.add(new User(UUID.fromString(rs.getString("uuid")), rs.getDouble("balance"), rs.getBoolean("use_wallet_first"), rs.getDouble("offline_transaction")));
                }
                return users;
            }, name);
        } catch (Exception e) {
            e.printStackTrace();
        }
        throw new IllegalStateException("Failed to get owners");
    }

    @Override
    public void addOwner(@NotNull String bank, @NotNull UUID owner) {
        getUser(owner);
        try (Connection connection = getConnection()) {
            runner.update(connection, "INSERT INTO emeraldbank_bank_members (bank, member, is_owner) VALUES (?, ?, TRUE) ON DUPLICATE KEY UPDATE is_owner = TRUE",
                    bank, owner.toString());
        } catch (Exception e) {
            e.printStackTrace();
        }
    }

    @Override
    public List<Bank> getBanks() {
        try (Connection connection = getConnection()) {
            return runner.query(connection, "SELECT * FROM emeraldbank_banks", rs -> {
                List<Bank> banks = new ArrayList<>();
                while (rs.next()) {
                    banks.add(new Bank(rs.getString("name"), rs.getDouble("balance")));
                }
                return banks;
            });
        } catch (Exception e) {
            e.printStackTrace();
        }
        throw new IllegalStateException("Failed to get banks");
    }

    @Override
    public void removeOwner(String account, @NotNull UUID uniqueId) {
        // make member owner
        try (Connection connection = getConnection()) {
            runner.update(connection, "UPDATE emeraldbank_bank_members SET is_owner = FALSE WHERE bank = ? AND member = ?", account, uniqueId.toString());
        } catch (Exception e) {
            e.printStackTrace();
        }
    }

    @Override
    public boolean createBank(@NotNull String name) {
        try (Connection connection = getConnection()) {
            return runner.update(connection, "INSERT IGNORE INTO emeraldbank_banks (name, balance) VALUES (?, 0)", name) == 1;
        } catch (Exception e) {
            e.printStackTrace();
            return false;
        }
    }

    @Override
    public boolean withdrawBank(@NotNull String name, double amount) {
        if (amount < 0 || Double.isNaN(amount) || Double.isInfinite(amount)) {
            return false;
        }
        try (Connection connection = getConnection()) {
            return runner.update(connection, "UPDATE emeraldbank_banks SET balance = balance - ? WHERE name = ? AND balance >= ?",
                    amount, name, amount) == 1;
        } catch (Exception e) {
            e.printStackTrace();
            return false;
        }
    }

    @Override
    public boolean depositBank(@NotNull String name, double amount) {
        if (amount < 0 || Double.isNaN(amount) || Double.isInfinite(amount)) {
            return false;
        }
        try (Connection connection = getConnection()) {
            return runner.update(connection, "UPDATE emeraldbank_banks SET balance = balance + ? WHERE name = ?",
                    amount, name) == 1;
        } catch (Exception e) {
            e.printStackTrace();
            return false;
        }
    }

    @Override
    public boolean createUser(@NotNull UUID uuid) {
        try (Connection connection = getConnection()) {
            return runner.update(connection, "INSERT IGNORE INTO emeraldbank_users (uuid, balance, use_wallet_first, offline_transaction) VALUES (?, 0, FALSE, NULL)",
                    uuid.toString()) == 1;
        } catch (Exception e) {
            e.printStackTrace();
            return false;
        }
    }

    @Override
    public boolean withdrawUserWallet(@NotNull UUID uuid, double amount) {
        return withdrawUserWallet(uuid, amount, false);
    }

    @Override
    public boolean withdrawUserWallet(@NotNull UUID uuid, double amount, boolean recordOfflineTransaction) {
        if (amount < 0 || Double.isNaN(amount) || Double.isInfinite(amount)) {
            return false;
        }
        try (Connection connection = getConnection()) {
            if (amount == 0) {
                ensureUserExists(connection, uuid);
            }
            if (recordOfflineTransaction) {
                return runner.update(connection,
                        "UPDATE emeraldbank_users SET balance = balance - ?, offline_transaction = COALESCE(offline_transaction, 0) - ? WHERE uuid = ? AND balance >= ?",
                        amount, amount, uuid.toString(), amount) == 1;
            }
            return runner.update(connection,
                    "UPDATE emeraldbank_users SET balance = balance - ? WHERE uuid = ? AND balance >= ?",
                    amount, uuid.toString(), amount) == 1;
        } catch (Exception e) {
            e.printStackTrace();
            return false;
        }
    }

    @Override
    public boolean depositUserWallet(@NotNull UUID uuid, double amount) {
        return depositUserWallet(uuid, amount, false);
    }

    @Override
    public boolean depositUserWallet(@NotNull UUID uuid, double amount, boolean recordOfflineTransaction) {
        if (amount < 0 || Double.isNaN(amount) || Double.isInfinite(amount)) {
            return false;
        }
        try (Connection connection = getConnection()) {
            ensureUserExists(connection, uuid);
            if (recordOfflineTransaction) {
                return runner.update(connection,
                        "UPDATE emeraldbank_users SET balance = balance + ?, offline_transaction = COALESCE(offline_transaction, 0) + ? WHERE uuid = ?",
                        amount, amount, uuid.toString()) == 1;
            }
            return runner.update(connection,
                    "UPDATE emeraldbank_users SET balance = balance + ? WHERE uuid = ?",
                    amount, uuid.toString()) == 1;
        } catch (Exception e) {
            e.printStackTrace();
            return false;
        }
    }

    @Override
    public void setUserWallet(@NotNull UUID uuid, double amount) {
        if (amount < 0 || Double.isNaN(amount) || Double.isInfinite(amount)) {
            return;
        }
        try (Connection connection = getConnection()) {
            ensureUserExists(connection, uuid);
            runner.update(connection, "UPDATE emeraldbank_users SET balance = ? WHERE uuid = ?",
                    amount, uuid.toString());
        } catch (Exception e) {
            e.printStackTrace();
        }
    }

    @Override
    public void addOfflineTransaction(@NotNull UUID uuid, double delta) {
        if (delta == 0 || Double.isNaN(delta) || Double.isInfinite(delta)) {
            return;
        }
        try (Connection connection = getConnection()) {
            ensureUserExists(connection, uuid);
            runner.update(connection, "UPDATE emeraldbank_users SET offline_transaction = COALESCE(offline_transaction, 0) + ? WHERE uuid = ?",
                    delta, uuid.toString());
        } catch (Exception e) {
            e.printStackTrace();
        }
    }

    @Override
    public void clearOfflineTransaction(@NotNull UUID uuid) {
        try (Connection connection = getConnection()) {
            runner.update(connection, "UPDATE emeraldbank_users SET offline_transaction = NULL WHERE uuid = ?",
                    uuid.toString());
        } catch (Exception e) {
            e.printStackTrace();
        }
    }
}
