package net.sabafly.emeraldbank.bank;

import net.sabafly.emeraldbank.configuration.Settings;
import org.bukkit.entity.Player;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import java.util.Optional;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;

class UserTest {

    private static final class OfflineTestUser extends User {
        OfflineTestUser(UUID uuid, double wallet) {
            super(uuid, wallet, false, null);
        }

        @Override
        public Optional<Player> player() {
            return Optional.empty();
        }

        @Override
        Settings.DefaultDestination defaultDestination() {
            return Settings.DefaultDestination.WALLET;
        }
    }

    @Test
    void withdrawValidAmountUpdatesWalletAndOfflineTransaction() {
        User user = new OfflineTestUser(UUID.randomUUID(), 100.0);
        assertTrue(user.withdraw(40.0));
        assertEquals(60.0, user.wallet());
        assertEquals(-40.0, user.getOfflineTransaction());
    }

    @Test
    void withdrawInsufficientFundsReturnsFalseWithoutMutation() {
        User user = new OfflineTestUser(UUID.randomUUID(), 20.0);
        assertFalse(user.withdraw(50.0));
        assertEquals(20.0, user.wallet());
        assertNull(user.getOfflineTransaction());
    }

    @Test
    void depositValidAmountUpdatesWalletAndOfflineTransaction() {
        User user = new OfflineTestUser(UUID.randomUUID(), 20.0);
        user.deposit(30.0);
        assertEquals(50.0, user.wallet());
        assertEquals(30.0, user.getOfflineTransaction());
    }

    @ParameterizedTest
    @ValueSource(doubles = {0.0, -0.0, -50.0, Double.NaN, Double.POSITIVE_INFINITY, Double.NEGATIVE_INFINITY})
    void withdrawRejectsNonPositiveAndNonFiniteAmounts(double invalidAmount) {
        User user = new OfflineTestUser(UUID.randomUUID(), 100.0);
        assertFalse(user.withdraw(invalidAmount));
        assertEquals(100.0, user.wallet());
        assertNull(user.getOfflineTransaction());
    }

    @ParameterizedTest
    @ValueSource(doubles = {0.0, -0.0, -50.0, Double.NaN, Double.POSITIVE_INFINITY, Double.NEGATIVE_INFINITY})
    void depositIgnoresNonPositiveAndNonFiniteAmounts(double invalidAmount) {
        User user = new OfflineTestUser(UUID.randomUUID(), 100.0);
        user.deposit(invalidAmount);
        assertEquals(100.0, user.wallet());
        assertNull(user.getOfflineTransaction());
    }
}
