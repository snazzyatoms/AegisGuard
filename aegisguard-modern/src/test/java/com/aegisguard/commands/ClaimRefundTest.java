package com.aegisguard.commands;

import com.aegisguard.AegisGuard;
import com.aegisguard.economy.EconomyManager;
import com.aegisguard.economy.VaultHook;
import com.aegisguard.util.EffectUtil;
import org.bukkit.OfflinePlayer;
import org.bukkit.entity.Player;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyDouble;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/**
 * A rejected claim refunds the charge. Staff bypass must not skip that charge,
 * or the refund mints the claim cost.
 */
class ClaimRefundTest {

    private static final double STARTING_BALANCE = 100.0;
    private static final double COST = 40.0;

    private final double[] balance = new double[1];
    private final List<Double> charges = new ArrayList<>();
    private final List<Double> deposits = new ArrayList<>();

    private AegisGuard plugin;
    private Player player;
    private ClaimsCommands commands;

    @BeforeEach
    void setUp() {
        plugin = mock(AegisGuard.class);
        VaultHook vault = mock(VaultHook.class);
        player = mock(Player.class);
        EconomyManager economy = new EconomyManager(plugin);
        when(plugin.eco()).thenReturn(economy);
        when(plugin.vault()).thenReturn(vault);
        when(plugin.effects()).thenReturn(mock(EffectUtil.class));

        balance[0] = STARTING_BALANCE;
        when(vault.has(any(OfflinePlayer.class), anyDouble())).thenAnswer(invocation ->
                balance[0] + 1e-9 >= invocation.getArgument(1, Double.class));
        when(vault.charge(any(OfflinePlayer.class), anyDouble())).thenAnswer(invocation -> {
            double amount = invocation.getArgument(1, Double.class);
            if (balance[0] + 1e-9 < amount) return false;
            balance[0] -= amount;
            charges.add(amount);
            return true;
        });
        doAnswer(invocation -> {
            double amount = invocation.getArgument(1, Double.class);
            balance[0] += amount;
            deposits.add(amount);
            return null;
        }).when(vault).give(any(OfflinePlayer.class), anyDouble());

        commands = new ClaimsCommands(plugin);
    }

    @Test
    void bypassPlayerRejectedClaimDoesNotMint() {
        when(player.hasPermission("aegis.admin.bypass")).thenReturn(true);

        boolean confirmed = commands.chargeAndConfirmClaim(player, COST, () -> false);

        assertFalse(confirmed);
        assertEquals(STARTING_BALANCE, balance[0], 0.0001,
                "net balance change is 0, not +" + COST);
        assertEquals(List.of(COST), charges, "the bypass player is still charged");
        assertEquals(List.of(COST), deposits, "the rejection refunds that same charge");
    }

    @Test
    void normalPlayerRejectedClaimIsRefundedExactlyTheCost() {
        when(player.hasPermission("aegis.admin.bypass")).thenReturn(false);

        boolean confirmed = commands.chargeAndConfirmClaim(player, COST, () -> false);

        assertFalse(confirmed);
        assertEquals(List.of(COST), charges);
        assertEquals(List.of(COST), deposits, "the rejected claim refunds exactly the cost");
        assertEquals(STARTING_BALANCE, balance[0], 0.0001);
    }
}
