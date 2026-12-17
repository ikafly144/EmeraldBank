package net.sabafly.emeraldbank.database.impl;

import com.zaxxer.hikari.HikariConfig;
import com.zaxxer.hikari.HikariDataSource;
import net.sabafly.emeraldbank.EmeraldBank;
import net.sabafly.emeraldbank.util.LogUtils;
import org.jetbrains.annotations.Nullable;

import java.sql.Connection;
import java.sql.SQLException;

public class H2 extends Base {
    private final HikariConfig config = new HikariConfig();
    private final @Nullable String jdbcUrl;
    private HikariDataSource dataSource;

    public H2() {
        this(null);
    }

    public H2(@Nullable String jdbcUrl) {
        this.jdbcUrl = jdbcUrl;
    }

    @Override
    public Connection getConnection() {
        try {
            return dataSource.getConnection();
        } catch (SQLException e) {
            throw new IllegalStateException("Failed to obtain H2 database connection", e);
        }
    }

    @Override
    public void setup() {
        String url = jdbcUrl;
        if (url == null) {
            //noinspection ResultOfMethodCallIgnored
            EmeraldBank.getInstance().getDataFolder().mkdirs();
            url = "jdbc:h2:./" + EmeraldBank.getInstance().getDataFolder() + "/data;mode=MySQL;LOCK_TIMEOUT=10000";
        }

        config.setPoolName("EmeraldBank-H2-Pool");

        config.setMaximumPoolSize(10);
        config.setMinimumIdle(5);
        config.setMaxLifetime(1800000);
        config.setKeepaliveTime(60000);
        config.setConnectionTimeout(5000);
        config.setAutoCommit(true);

        config.setDriverClassName("org.h2.Driver");
        config.setJdbcUrl(url);

        dataSource = new HikariDataSource(config);

        super.setup();
    }

    @Override
    public void close() {
        if (dataSource != null && !dataSource.isClosed()) {
            try {
                dataSource.close();
            } catch (Exception e) {
                LogUtils.getLogger().error("Failed to close H2 data source", e);
            }
        }
    }
}
