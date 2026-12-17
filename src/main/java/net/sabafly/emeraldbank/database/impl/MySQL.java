package net.sabafly.emeraldbank.database.impl;

import com.zaxxer.hikari.HikariConfig;
import com.zaxxer.hikari.HikariDataSource;
import net.sabafly.emeraldbank.EmeraldBank;
import net.sabafly.emeraldbank.configuration.Settings;
import net.sabafly.emeraldbank.database.Database;

import java.sql.Connection;
import java.sql.SQLException;
import java.util.Objects;

public class MySQL extends Base implements Database {

    private HikariConfig config;
    private HikariDataSource dataSource;

    @Override
    public Connection getConnection() {
        try {
            return dataSource.getConnection();
        } catch (SQLException e) {
            e.printStackTrace();
            return null;
        }
    }

    static HikariConfig createHikariConfig(Settings.DatabaseSettings dbSettings) {
        HikariConfig config = new HikariConfig();
        config.setPoolName("EmeraldBank-Pool");

        config.setMaximumPoolSize(10);
        config.setMinimumIdle(5);
        config.setMaxLifetime(1800000);
        config.setKeepaliveTime(60000);
        config.setConnectionTimeout(5000);

        config.setDriverClassName("com.mysql.cj.jdbc.Driver");
        config.setJdbcUrl("jdbc:mysql://" + dbSettings.host + ":" + dbSettings.port + "/" + dbSettings.database);
        config.addDataSourceProperty("user", dbSettings.username);
        config.addDataSourceProperty("password", dbSettings.password);
        Settings.DatabaseSettings.SslMode sslMode = Objects.requireNonNullElse(
                dbSettings.sslMode,
                Settings.DatabaseSettings.SslMode.PREFERRED
        );
        config.addDataSourceProperty("sslMode", sslMode.name());
        return config;
    }

    @Override
    public void setup() {
        config = createHikariConfig(EmeraldBank.config().database);
        dataSource = new HikariDataSource(config);

        super.setup();
    }

    @Override
    public void close() {
        try {
            dataSource.close();
        } catch (Exception e) {
            e.printStackTrace();
        }
    }

}