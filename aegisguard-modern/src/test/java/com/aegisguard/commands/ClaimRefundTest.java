package com.aegisguard.commands;

import com.aegisguard.AegisGuard;
import com.aegisguard.economy.EconomyManager;
import com.aegisguard.economy.VaultHook;
import com.aegisguard.territory.TerritoryLifeService;
import com.aegisguard.util.EffectUtil;
import org.bukkit.Bukkit;
import org.bukkit.OfflinePlayer;
import org.bukkit.entity.Player;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.MockedStatic;

import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyDouble;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.mockStatic;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * A rejected claim refunds the charge. Staff bypass must not skip that charge,
 * or the refund mints the claim cost. A provider that rejects the refund must
 * queue a settlement instead of pretending the money landed.
 */
class ClaimRefundTest {

    private static final double STARTING_BALANCE = 100.0;
    private static final double COST = 40.0;

    private final double[] balance = new double[1];
    private final List<Double> charges = new ArrayList<>();
    private final List<Double> deposits = new ArrayList<>();

    private AegisGuard plugin;
    private VaultHook vault;
    private Player player;
    private UUID playerId;
    private ClaimsCommands commands;
    private MockedStatic<Bukkit> bukkit;

    @BeforeEach
    void setUp() {
        plugin = mock(AegisGuard.class);
        vault = mock(VaultHook.class);
        player = mock(Player.class);
        playerId = UUID.randomUUID();
        EconomyManager economy = new EconomyManager(plugin);
        when(plugin.eco()).thenReturn(economy);
        when(plugin.vault()).thenReturn(vault);
        when(plugin.effects()).thenReturn(mock(EffectUtil.class));
        when(player.getUniqueId()).thenReturn(playerId);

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
        when(vault.deposit(any(OfflinePlayer.class), anyDouble())).thenAnswer(invocation -> {
            double amount = invocation.getArgument(1, Double.class);
            balance[0] += amount;
            deposits.add(amount);
            return true;
        });

        bukkit = mockStatic(Bukkit.class);
        bukkit.when(() -> Bukkit.getOfflinePlayer(playerId)).thenReturn(player);

        commands = new ClaimsCommands(plugin);
    }

    @AfterEach
    void tearDown() {
        if (bukkit != null) bukkit.close();
    }

    @Test
    void bypassPlayerRejectedClaimDoesNotMint() {
        when(player.hasPermission("aegis.admin.bypass")).thenReturn(true);

        boolean confirmed = commands.chargeAndConfirmClaim(player, COST, () -> null) != null;

        assertFalse(confirmed);
        assertEquals(STARTING_BALANCE, balance[0], 0.0001,
                "net balance change is 0, not +" + COST);
        assertEquals(List.of(COST), charges, "the bypass player is still charged");
        assertEquals(List.of(COST), deposits, "the rejection refunds that same charge");
    }

    @Test
    void normalPlayerRejectedClaimIsRefundedExactlyTheCost() {
        when(player.hasPermission("aegis.admin.bypass")).thenReturn(false);

        boolean confirmed = commands.chargeAndConfirmClaim(player, COST, () -> null) != null;

        assertFalse(confirmed);
        assertEquals(List.of(COST), charges);
        assertEquals(List.of(COST), deposits, "the rejected claim refunds exactly the cost");
        assertEquals(STARTING_BALANCE, balance[0], 0.0001);
    }

    @Test
    void rejectedClaimWhoseRefundTheProviderRejectsIsQueued() {
        when(player.hasPermission("aegis.admin.bypass")).thenReturn(false);
        when(vault.deposit(any(OfflinePlayer.class), anyDouble())).thenReturn(false);
        TerritoryLifeService life = mock(TerritoryLifeService.class);
        when(plugin.territoryLife()).thenReturn(life);

        boolean confirmed = commands.chargeAndConfirmClaim(player, COST, () -> null) != null;

        assertFalse(confirmed);
        assertEquals(STARTING_BALANCE - COST, balance[0], 0.0001,
                "a rejected deposit must not credit the live balance");
        assertEquals(List.of(COST), charges);
        assertEquals(List.of(), deposits);
        verify(life).addSettlement(eq(playerId), eq(COST), eq("Rejected claim refund"));
    }
}
