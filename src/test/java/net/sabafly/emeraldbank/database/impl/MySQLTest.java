package net.sabafly.emeraldbank.database.impl;

import com.zaxxer.hikari.HikariConfig;
import net.sabafly.emeraldbank.configuration.Settings;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.spongepowered.configurate.CommentedConfigurationNode;
import org.spongepowered.configurate.yaml.YamlConfigurationLoader;

import java.io.BufferedReader;
import java.io.StringReader;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;

class MySQLTest {

    @Test
    void createHikariConfigDefaultsToPreferredSslModeAndOmitsUseSslFalse() {
        Settings.DatabaseSettings dbSettings = new Settings.DatabaseSettings();
        dbSettings.host = "db.example.com";
        dbSettings.port = 3307;
        dbSettings.database = "economy";
        dbSettings.username = "bank_user";
        dbSettings.password = "secret";

        HikariConfig config = MySQL.createHikariConfig(dbSettings);

        assertEquals("jdbc:mysql://db.example.com:3307/economy", config.getJdbcUrl());
        assertFalse(config.getJdbcUrl().contains("useSSL=false"));
        assertFalse(config.getJdbcUrl().contains("useSSL"));
        assertEquals("PREFERRED", config.getDataSourceProperties().getProperty("sslMode"));
        assertEquals("bank_user", config.getDataSourceProperties().getProperty("user"));
        assertEquals("secret", config.getDataSourceProperties().getProperty("password"));
    }

    @ParameterizedTest
    @EnumSource(Settings.DatabaseSettings.SslMode.class)
    void createHikariConfigAppliesConfiguredSslMode(Settings.DatabaseSettings.SslMode mode) {
        Settings.DatabaseSettings dbSettings = new Settings.DatabaseSettings();
        dbSettings.sslMode = mode;

        HikariConfig config = MySQL.createHikariConfig(dbSettings);

        assertFalse(config.getJdbcUrl().contains("useSSL=false"));
        assertEquals(mode.name(), config.getDataSourceProperties().getProperty("sslMode"));
    }

    @Test
    void createHikariConfigFallsBackToPreferredWhenSslModeIsNull() {
        Settings.DatabaseSettings dbSettings = new Settings.DatabaseSettings();
        dbSettings.sslMode = null;

        HikariConfig config = MySQL.createHikariConfig(dbSettings);

        assertEquals("PREFERRED", config.getDataSourceProperties().getProperty("sslMode"));
    }

    @Test
    void databaseSettingsWithoutSslModeInYamlDefaultsToPreferred() throws Exception {
        String yaml = """
                type: MYSQL
                host: 127.0.0.1
                port: 3306
                database: emeraldbank
                username: root
                password: password
                """;

        YamlConfigurationLoader loader = YamlConfigurationLoader.builder()
                .source(() -> new BufferedReader(new StringReader(yaml)))
                .build();
        CommentedConfigurationNode node = loader.load();
        Settings.DatabaseSettings settings = node.get(Settings.DatabaseSettings.class);

        assertNotNull(settings);
        assertEquals(Settings.DatabaseSettings.DatabaseType.MYSQL, settings.type);
        assertEquals(Settings.DatabaseSettings.SslMode.PREFERRED, settings.sslMode);
    }

    @ParameterizedTest
    @EnumSource(Settings.DatabaseSettings.SslMode.class)
    void databaseSettingsDeserializesConfiguredSslModeFromYaml(Settings.DatabaseSettings.SslMode mode) throws Exception {
        String yaml = """
                type: MYSQL
                ssl-mode: %s
                """.formatted(mode.name());

        YamlConfigurationLoader loader = YamlConfigurationLoader.builder()
                .source(() -> new BufferedReader(new StringReader(yaml)))
                .build();
        CommentedConfigurationNode node = loader.load();
        Settings.DatabaseSettings settings = node.get(Settings.DatabaseSettings.class);

        assertNotNull(settings);
        assertEquals(mode, settings.sslMode);
    }
}
