package com.aegisguard.economy;

import com.aegisguard.AegisGuard;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.mockito.ArgumentMatchers.anyDouble;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/**
 * #231 — money placeholders must never render a raw double: no scientific
 * notation for large values and no stray {@code .0} tail. {@code formatMoney}
 * is the Vault-aware entry point; {@code formatPlain} is the locale-neutral
 * fallback every wrapper shares.
 */
class Issue231MoneyFormatTest {

    private AegisGuard plugin;
    private VaultHook vault;
    private EconomyManager economy;

    @BeforeEach
    void setUp() {
        plugin = mock(AegisGuard.class);
        vault = mock(VaultHook.class);
        economy = new EconomyManager(plugin);
        when(plugin.getLogger()).thenReturn(java.util.logging.Logger.getLogger("test"));
    }

    @Test
    void formatMoneyWithoutVaultNeverUsesScientificNotation() {
        assertEquals("1500", economy.formatMoney(1500.0));
        assertEquals("10000000", economy.formatMoney(1.0E7));
        assertEquals("0.5", economy.formatMoney(0.5));
    }

    @Test
    void formatMoneyWithVaultDelegatesToTheProvider() {
        when(plugin.vault()).thenReturn(vault);
        when(vault.format(anyDouble())).thenAnswer(inv -> "$" + (long) (double) inv.getArgument(0));
        assertEquals("$1500", economy.formatMoney(1500.0));
    }

    @Test
    void blankVaultProviderFormatFallsBackToPlain() {
        when(plugin.vault()).thenReturn(vault);
        when(vault.format(anyDouble())).thenReturn(null);
        assertEquals("1500", economy.formatMoney(1500.0));
        when(vault.format(anyDouble())).thenReturn("  ");
        assertEquals("1500", economy.formatMoney(1500.0));
    }

    @Test
    void formatPlainRoundsToCents() {
        assertEquals("1234.57", EconomyManager.formatPlain(1234.567));
        assertEquals("1234.5", EconomyManager.formatPlain(1234.5));
    }

    @Test
    void rawFormatFallbacksStayPlain() {
        assertEquals("1500", economy.format(1500.0, null));
        assertEquals("2500000", economy.format(2.5E6, CurrencyType.VAULT));
    }

    @Test
    void refundMathFallbackStaysPlain() {
        // An EconomyManager without Vault: RefundMath's catch and blank path
        // must still produce a readable number.
        assertFalse(RefundMath.format(plugin, 1.0E7, "VAULT").contains("E"));
    }
}
