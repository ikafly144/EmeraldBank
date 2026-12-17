package net.sabafly.emeraldbank.bank;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import static org.junit.jupiter.api.Assertions.*;

class BankTest {

    @Test
    void depositValidAmountIncreasesBalance() {
        Bank bank = new Bank("vault", 100.0);
        assertTrue(bank.deposit(50.0));
        assertEquals(150.0, bank.balance());
    }

    @Test
    void withdrawValidAmountDecreasesBalance() {
        Bank bank = new Bank("vault", 100.0);
        assertTrue(bank.withdraw(40.0));
        assertEquals(60.0, bank.balance());
    }

    @Test
    void withdrawExactBalanceSucceeds() {
        Bank bank = new Bank("vault", 100.0);
        assertTrue(bank.withdraw(100.0));
        assertEquals(0.0, bank.balance());
    }

    @Test
    void withdrawInsufficientFundsFailsWithoutMutatingBalance() {
        Bank bank = new Bank("vault", 25.0);
        assertFalse(bank.withdraw(100.0));
        assertEquals(25.0, bank.balance());
    }

    @ParameterizedTest
    @ValueSource(doubles = {0.0, -0.0, -50.0, Double.NaN, Double.POSITIVE_INFINITY, Double.NEGATIVE_INFINITY})
    void depositRejectsNonPositiveAndNonFiniteAmounts(double invalidAmount) {
        Bank bank = new Bank("vault", 100.0);
        assertFalse(bank.deposit(invalidAmount));
        assertEquals(100.0, bank.balance());
    }

    @ParameterizedTest
    @ValueSource(doubles = {0.0, -0.0, -50.0, Double.NaN, Double.POSITIVE_INFINITY, Double.NEGATIVE_INFINITY})
    void withdrawRejectsNonPositiveAndNonFiniteAmounts(double invalidAmount) {
        Bank bank = new Bank("vault", 100.0);
        assertFalse(bank.withdraw(invalidAmount));
        assertEquals(100.0, bank.balance());
    }

    @Test
    void depositRejectsOverflowToInfinity() {
        Bank bank = new Bank("vault", Double.MAX_VALUE);
        assertFalse(bank.deposit(Double.MAX_VALUE));
        assertEquals(Double.MAX_VALUE, bank.balance());
    }
}
