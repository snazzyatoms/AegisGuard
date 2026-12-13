package com.aegisguard.protection;

import org.bukkit.Bukkit;
import org.bukkit.Location;
import org.bukkit.entity.AnimalTamer;
import org.bukkit.entity.AreaEffectCloud;
import org.bukkit.entity.Entity;
import org.bukkit.entity.Player;
import org.bukkit.entity.Projectile;
import org.bukkit.entity.TNTPrimed;
import org.bukkit.entity.Tameable;
import org.bukkit.projectiles.ProjectileSource;
import org.jetbrains.annotations.Nullable;
import com.aegisguard.util.Safe;

import java.util.UUID;

/**
 * Attributes a damaging entity to the player who caused it.
 *
 * <p>Does not use {@code EntityDamageEvent#getDamageSource()}: {@code plugin.yml}
 * declares {@code api-version: 1.20}, and that method exists only from 1.20.4.
 * Evoker fangs report the evoker mob, never a player, so they are not handled.
 * End crystals and respawn anchors expose no attacker here.
 */
public final class DamageSources {

    private DamageSources() {}

    /**
     * @param playerId owning player, online or not
     * @param online the owner when they are on the server right now
     * @param origin where the hit is judged from. The online attacker's location
     *               when this event can read it, otherwise the damager's location.
     *               A tamed pet always uses the pet's location: that is where the
     *               bite happens, including when the owner is offline.
     */
    public record Attribution(UUID playerId, @Nullable Player online, Location origin) {}

    public static @Nullable Attribution resolve(Entity damager) {
        if (damager == null) {
            return null;
        }
        if (damager instanceof Player player) {
            return of(player.getUniqueId(), player, playerOrDamager(player, damager));
        }
        if (damager instanceof Projectile projectile) {
            ProjectileSource shooter = projectile.getShooter();
            if (shooter instanceof Player player) {
                return of(player.getUniqueId(), player, playerOrDamager(player, damager));
            }
            return null;
        }
        if (damager instanceof TNTPrimed tnt) {
            if (tnt.getSource() instanceof Player player) {
                return of(player.getUniqueId(), player, playerOrDamager(player, damager));
            }
            return null;
        }
        if (damager instanceof Tameable tameable && tameable.isTamed()
                && tameable.getOwner() instanceof AnimalTamer owner) {
            Player online = onlineOwner(owner);
            return of(owner.getUniqueId(), online, damager.getLocation());
        }
        if (damager instanceof AreaEffectCloud cloud && cloud.getSource() instanceof Player player) {
            return of(player.getUniqueId(), player, playerOrDamager(player, damager));
        }
        return null;
    }

    private static Attribution of(UUID playerId, @Nullable Player online, Location origin) {
        return new Attribution(playerId, online, origin);
    }

    private static Location playerOrDamager(@Nullable Player player, Entity damager) {
        if (player != null) {
            try {
                Location loc = player.getLocation();
                if (loc != null) {
                    return loc;
                }
            } catch (RuntimeException | LinkageError crossRegion) {
                // Folia: reading a shooter's location from another region's
                // thread throws, and an event handler that throws leaves the
                // block change uncancelled. Judge from the damager — the
                // event's own entity, always owned by this thread.
                Safe.note("DamageSources.playerLoc", crossRegion);
            }
        }
        return damager.getLocation();
    }

    private static @Nullable Player onlineOwner(AnimalTamer tamer) {
        if (tamer instanceof Player player) {
            return player;
        }
        if (tamer.getUniqueId() == null || Bukkit.getServer() == null) {
            return null;
        }
        return Bukkit.getPlayer(tamer.getUniqueId());
    }
}
