package com.aegisguard.protection;

import com.aegisguard.AegisGuard;
import com.aegisguard.data.IDataStore;
import com.aegisguard.data.Plot;
import com.aegisguard.util.EffectUtil;
import org.bukkit.Location;
import org.bukkit.configuration.file.YamlConfiguration;
import org.bukkit.World;
import org.bukkit.entity.Animals;
import org.bukkit.entity.ArmorStand;
import org.bukkit.entity.EntityType;
import org.bukkit.entity.Player;
import org.bukkit.event.player.PlayerFishEvent;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.util.UUID;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyBoolean;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * #161 — a hooked entity is pulled toward the fisher, the only forced-movement
 * vector that crosses a border without a move/teleport event. The guard must
 * release the hook when the caught entity sits in a claim the fisher cannot
 * use, or when the pull would drag a player into a claim that denies them.
 */
class FishingHookProtectionTest {

    private AegisGuard plugin;
    private IDataStore store;
    private ProtectionManager protection;
    private Player fisher;

    @BeforeEach
    void setUp() {
        plugin = mock(AegisGuard.class);
        store = mock(IDataStore.class);
        when(plugin.getConfig()).thenReturn(new YamlConfiguration());
        when(plugin.store()).thenReturn(store);
        when(plugin.effects()).thenReturn(mock(EffectUtil.class));
        protection = new ProtectionManager(plugin);
        fisher = mock(Player.class);
        when(fisher.getUniqueId()).thenReturn(UUID.randomUUID());
        when(fisher.getName()).thenReturn("Fisher");
    }

    @Test
    void hookedAnimalInsideClaimWithoutRightsIsReleased() {
        Animals animal = animalAt(insidePlot(null, false));
        PlayerFishEvent e = hookEvent(animal);

        protection.onPlayerFish(e);

        verify(e).setCancelled(true);
    }

    @Test
    void hookedAnimalInsideClaimWithAnimalsTrustStillPulls() {
        Animals animal = animalAt(insidePlot(null, true));
        PlayerFishEvent e = hookEvent(animal);

        protection.onPlayerFish(e);

        verify(e, never()).setCancelled(anyBoolean());
    }

    @Test
    void hookedAnimalOutsideClaimsIsUntouched() {
        Animals animal = mock(Animals.class);
        when(animal.getType()).thenReturn(EntityType.COW);
        when(animal.getLocation()).thenReturn(location(500, 64, 500));
        PlayerFishEvent e = hookEvent(animal);

        protection.onPlayerFish(e);

        verify(e, never()).setCancelled(anyBoolean());
    }

    @Test
    void animalRoleFlagOverrideDeniesEvenTrustedFisher() {
        Plot plot = insidePlot(false, true);
        Animals animal = animalAt(plot);
        PlayerFishEvent e = hookEvent(animal);

        protection.onPlayerFish(e);

        verify(e).setCancelled(true);
    }

    @Test
    void pullingAPlayerIntoAClaimThatDeniesThemIsCancelled() {
        Player victim = mock(Player.class);
        when(victim.getUniqueId()).thenReturn(UUID.randomUUID());
        Plot fisherPlot = insidePlot(null, true);
        when(fisherPlot.isBanned(victim.getUniqueId())).thenReturn(true);
        when(store.getPlotAt(fisher.getLocation())).thenReturn(fisherPlot);
        when(victim.getLocation()).thenReturn(location(900, 64, 900)); // wilderness
        PlayerFishEvent e = hookEvent(victim);

        protection.onPlayerFish(e);

        verify(e).setCancelled(true);
    }

    @Test
    void pullingAPlayerOutOfAClaimTheFisherCannotEnterIsCancelled() {
        Player victim = mock(Player.class);
        when(victim.getUniqueId()).thenReturn(UUID.randomUUID());
        Plot victimPlot = insidePlot(null, true);
        when(victimPlot.isBanned(fisher.getUniqueId())).thenReturn(true);
        Location victimLoc = location(5, 64, 5);
        when(victim.getLocation()).thenReturn(victimLoc);
        when(store.getPlotAt(victimLoc)).thenReturn(victimPlot);
        when(store.getPlotAt(fisher.getLocation())).thenReturn(null); // wilderness
        PlayerFishEvent e = hookEvent(victim);

        protection.onPlayerFish(e);

        verify(e).setCancelled(true);
    }

    @Test
    void hookedArmorStandInsideClaimWithoutRightsIsReleased() {
        Plot plot = insidePlot(null, false);
        when(plot.getFlag("decor", true)).thenReturn(true);
        ArmorStand stand = mock(ArmorStand.class);
        when(stand.getType()).thenReturn(EntityType.ARMOR_STAND);
        Location loc = location(5, 64, 5);
        when(stand.getLocation()).thenReturn(loc);
        when(store.getPlotAt(loc)).thenReturn(plot);
        PlayerFishEvent e = hookEvent(stand);

        protection.onPlayerFish(e);

        verify(e).setCancelled(true);
    }

    @Test
    void hookedArmorStandWithDecorTrustStillPulls() {
        Plot plot = insidePlot(null, false);
        when(plot.getFlag("decor", true)).thenReturn(true);
        when(plot.canUseWard(any(Player.class), any(Location.class), any(), anyString()))
                .thenReturn(true);
        ArmorStand stand = mock(ArmorStand.class);
        when(stand.getType()).thenReturn(EntityType.ARMOR_STAND);
        Location loc = location(5, 64, 5);
        when(stand.getLocation()).thenReturn(loc);
        when(store.getPlotAt(loc)).thenReturn(plot);
        PlayerFishEvent e = hookEvent(stand);

        protection.onPlayerFish(e);

        verify(e, never()).setCancelled(anyBoolean());
    }

    @Test
    void nonEntityHookStatesAreIgnored() {
        PlayerFishEvent e = mock(PlayerFishEvent.class);
        when(e.getState()).thenReturn(PlayerFishEvent.State.FISHING);
        when(e.getPlayer()).thenReturn(fisher);

        protection.onPlayerFish(e);

        verify(e, never()).setCancelled(anyBoolean());
    }

    @Test
    void adminFisherBypassesTheGuard() {
        when(plugin.isAdmin(fisher)).thenReturn(true);
        Animals animal = animalAt(insidePlot(null, false));
        PlayerFishEvent e = hookEvent(animal);

        protection.onPlayerFish(e);

        verify(e, never()).setCancelled(anyBoolean());
    }

    // ---------------------------------------------------------------

    private PlayerFishEvent hookEvent(org.bukkit.entity.Entity caught) {
        PlayerFishEvent e = mock(PlayerFishEvent.class);
        when(e.getState()).thenReturn(PlayerFishEvent.State.CAUGHT_ENTITY);
        when(e.getCaught()).thenReturn(caught);
        when(e.getPlayer()).thenReturn(fisher);
        return e;
    }

    private Animals animalAt(Plot plot) {
        Animals animal = mock(Animals.class);
        when(animal.getType()).thenReturn(EntityType.COW);
        Location loc = location(5, 64, 5);
        when(animal.getLocation()).thenReturn(loc);
        if (plot != null) {
            when(store.getPlotAt(loc)).thenReturn(plot);
        }
        return animal;
    }

    /** A claim at the test location; animals flag on; per-permission/override stubs. */
    private Plot insidePlot(Boolean animalsOverride, boolean animalsAllowed) {
        Plot plot = mock(Plot.class);
        when(plot.getPlotId()).thenReturn(UUID.randomUUID());
        when(plot.getFlag(anyString(), anyBoolean())).thenAnswer(inv -> inv.getArgument(1));
        when(plot.resolveRoleFlagOverride(any(UUID.class), anyString()))
                .thenReturn(animalsOverride);
        when(plot.hasPermission(any(UUID.class), anyString(), any())).thenReturn(animalsAllowed);
        return plot;
    }

    private static Location location(double x, double y, double z) {
        return new Location(mock(World.class), x, y, z);
    }
}
