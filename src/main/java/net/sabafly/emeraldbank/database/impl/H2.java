package net.sabafly.emeraldbank.database.impl;

import net.sabafly.emeraldbank.EmeraldBank;
import org.h2.jdbcx.JdbcConnectionPool;
import org.jetbrains.annotations.Nullable;

import java.sql.Connection;
import java.sql.SQLException;

public class H2 extends Base {
    private final @Nullable String customJdbcUrl;
    private JdbcConnectionPool pool;

    public H2() {
        this(null);
    }

    public H2(@Nullable String jdbcUrl) {
        this.customJdbcUrl = jdbcUrl;
    }

    @Override
    public Connection getConnection() {
        try {
            return pool.getConnection();
        } catch (SQLException e) {
            throw new RuntimeException("Failed to acquire H2 connection", e);
        }
    }

    @Override
    public void setup() {
        try {
            String url = customJdbcUrl;
            if (url == null) {
                //noinspection ResultOfMethodCallIgnored
                EmeraldBank.getInstance().getDataFolder().mkdirs();
                url = "jdbc:h2:./" + EmeraldBank.getInstance().getDataFolder() + "/data;mode=MySQL;LOCK_TIMEOUT=10000";
            }
            pool = JdbcConnectionPool.create(url, "", "");
            pool.setMaxConnections(20);
        } catch (Exception e) {
            throw new RuntimeException(e);
        }
        super.setup();
    }

    @Override
    public void close() {
        if (pool != null) {
            pool.dispose();
        }
    }
}
