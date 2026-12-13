package com.aegisguard.protection;

import com.aegisguard.AegisGuard;
import com.aegisguard.data.Plot;
import com.aegisguard.guidance.DenialGuidance;
import com.aegisguard.hooks.protection.HookAction;
import com.destroystokyo.paper.event.block.TNTPrimeEvent;
import org.bukkit.entity.Entity;
import org.bukkit.entity.Player;
import org.bukkit.entity.Projectile;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;

/**
 * Paper-family TNT priming ward (#217). A projectile lighting TNT fires this
 * event instead of EntityChangeBlockEvent, so the shooter's trust is judged
 * here exactly like BlockProtectionListener's change-block path. Unowned
 * projectiles and mobs fall back to the mob-griefing ward.
 *
 * This listener is loaded reflectively so the plugin remains loadable on
 * servers that only expose the Spigot API (no Paper event classes).
 */
public final class PaperTNTPrimeListener implements Listener {

    private final AegisGuard plugin;

    public PaperTNTPrimeListener(AegisGuard plugin) {
        this.plugin = plugin;
    }

    @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
    public void onTNTPrime(TNTPrimeEvent event) {
        TNTPrimeEvent.PrimeReason reason = event.getReason();
        if (reason != TNTPrimeEvent.PrimeReason.PROJECTILE
                && reason != TNTPrimeEvent.PrimeReason.FIRE) {
            return;
        }

        Plot plot = plugin.store().getPlotAt(event.getBlock().getLocation());
        if (plot == null) return;

        Player player = resolvePlayer(event.getPrimerEntity());
        if (player != null) {
            if (plugin.isBypassing(player)) return;
            if (plugin.protectionHooks() != null
                    && plugin.protectionHooks().shouldBypass(
                            event.getBlock().getLocation(), player, HookAction.BLOCK_BREAK)) {
                return;
            }
            if (!plot.canBuildAt(player, event.getBlock().getLocation(), plugin, "BLOCK_BREAK")) {
                event.setCancelled(true);
                if (player.isOnline()) {
                    DenialGuidance.send(plugin, player, plot, "BLOCK_BREAK", "cannot_break");
                    plugin.effects().playError(player);
                }
            }
            return;
        }

        if (plugin.protection().isFlagEnabled(plot, "mob-griefing")) {
            event.setCancelled(true);
        }
    }

    private static Player resolvePlayer(Entity entity) {
        if (entity instanceof Player player) return player;
        if (entity instanceof Projectile projectile && projectile.getShooter() instanceof Player player) {
            return player;
        }
        return null;
    }
}
