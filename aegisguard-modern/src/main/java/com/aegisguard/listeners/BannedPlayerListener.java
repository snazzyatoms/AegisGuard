package com.aegisguard.listeners;

import com.aegisguard.AegisGuard;
import com.aegisguard.hooks.DiscordWebhook;
import com.aegisguard.scheduler.AegisScheduler;
import com.aegisguard.territory.PlotDeletionService;
import com.aegisguard.util.Log;
import com.aegisguard.util.Vars;
import com.aegisguard.util.Safe;
import org.bukkit.Bukkit;
import org.bukkit.OfflinePlayer;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.player.AsyncPlayerPreLoginEvent;
import org.bukkit.event.player.PlayerLoginEvent;
import org.bukkit.event.player.PlayerQuitEvent;

import java.awt.Color;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

/**
 * BannedPlayerListener
 * - Automatically deletes plots if the owner is banned.
 * - Online bans (quit), login rejection, and a startup/periodic sweep of
 *   players banned while they were offline.
 */
public class BannedPlayerListener implements Listener {

    private final AegisGuard plugin;
    private final Log log;

    public BannedPlayerListener(AegisGuard plugin) {
        this.plugin = plugin;
        this.log = Log.of(plugin, "Bans");
    }

    /**
     * Scenario 1: Player is banned while online and gets kicked/quits.
     */
    @EventHandler
    public void onPlayerQuit(PlayerQuitEvent e) {
        if (e.getPlayer().isBanned()) {
            processBanWipe(e.getPlayer().getUniqueId(), e.getPlayer().getName());
        }
    }

    /**
     * Scenario 2: Another plugin already marked the async pre-login as a ban.
     * The server itself often still reports {@code ALLOWED} here and applies
     * the ban later, in {@link #onLogin}.
     */
    @EventHandler
    public void onPreLogin(AsyncPlayerPreLoginEvent e) {
        if (e.getLoginResult() == AsyncPlayerPreLoginEvent.Result.KICK_BANNED) {
            processBanWipe(e.getUniqueId(), e.getName());
        }
    }

    /**
     * Scenario 3: The login listener has applied the ban. This is the reliable
     * signal for a player banned from console or a web panel while offline.
     */
    @EventHandler(priority = EventPriority.MONITOR)
    public void onLogin(PlayerLoginEvent e) {
        if (e.getResult() == PlayerLoginEvent.Result.KICK_BANNED) {
            processBanWipe(e.getPlayer().getUniqueId(), e.getPlayer().getName());
        }
    }

    /**
     * Startup and periodic entry. Collects {@link Bukkit#getBannedPlayers()}
     * and schedules one global-region removal for every plot they still own.
     */
    public void sweepKnownBans() {
        if (!wipeEnabled() || plugin.store() == null) return;
        List<UUID> ids = new ArrayList<>();
        try {
            for (OfflinePlayer player : Bukkit.getBannedPlayers()) {
                if (player != null && player.getUniqueId() != null) ids.add(player.getUniqueId());
            }
        } catch (RuntimeException e) {
            Safe.note("BannedPlayerListener.sweep", e);
            return;
        }
        int count = BannedPlotSweeper.sweep(ids, plugin.store(), this::deletePlot, this::onGlobalRegion);
        if (count <= 0 || plugin.console() == null) return;
        plugin.console().info("log_banned_plots_removed",
                "Auto-removed {COUNT} plots belonging to {PLAYER}",
                "COUNT", String.valueOf(count),
                "PLAYER", "banned players");
    }

    /**
     * One banned player. Removals run on the global region; the console and
     * Discord notices stay off that removal so a webhook cannot block it.
     */
    private void processBanWipe(UUID uuid, String name) {
        if (!wipeEnabled() || uuid == null || plugin.store() == null) return;

        int count = BannedPlotSweeper.sweep(List.of(uuid), plugin.store(), this::deletePlot, this::onGlobalRegion);
        if (count <= 0) return;

        Runnable notify = () -> notifyBanWipe(name, count);
        AegisScheduler scheduler = plugin.scheduler();
        if (scheduler == null) notify.run();
        else scheduler.runAsync(notify);
    }

    private boolean wipeEnabled() {
        return plugin.cfg() != null && plugin.cfg().autoRemoveBannedPlots();
    }

    /** Every ban-wipe removal goes through the deletion service (#127). */
    private void deletePlot(com.aegisguard.data.Plot plot) {
        if (plot == null) return;
        PlotDeletionService deletion = plugin.plotDeletion();
        if (deletion != null) {
            deletion.delete(plot, PlotDeletionService.DeletionReason.BAN_WIPE, plot.getOwner());
        } else {
            log.warn("log_bans_delete_unavailable",
                    "Ban wipe could not delete plot {PLOT}: deletion service unavailable",
                    "PLOT", String.valueOf(plot.getPlotId()));
        }
    }

    /**
     * Hand the removal to the global region. A missing scheduler (unit tests)
     * or a null dispatch result runs inline. A real rejection does not: the
     * event must not fire on a region or async thread.
     */
    private void onGlobalRegion(Runnable task) {
        if (task == null) return;
        AegisScheduler scheduler = plugin.scheduler();
        if (scheduler == null) {
            task.run();
            return;
        }
        AegisScheduler.DispatchResult result = scheduler.runGlobal(task);
        if (result == null) {
            task.run();
            return;
        }
        if (!result.accepted()) {
            log.warn("log_bans_removal_unscheduled",
                    "Banned plot removal was not scheduled ({RESULT})",
                    "RESULT", String.valueOf(result));
        }
    }

    private void notifyBanWipe(String name, int count) {
        plugin.console().warning("log_banned_player_detected",
                "Banned Player Detected: {PLAYER}",
                "PLAYER", name == null ? "" : name);
        plugin.console().info("log_banned_plots_removed",
                "Auto-removed {COUNT} plots belonging to {PLAYER}",
                "COUNT", String.valueOf(count),
                "PLAYER", name == null ? "" : name);

        if (plugin.getDiscord() != null && plugin.getDiscord().isEnabled()) {
            DiscordWebhook.EmbedObject embed = new DiscordWebhook.EmbedObject()
                    .setTitle(plugin.console().plain("discord_ban_wipe_title", "Banned Player Wipe"))
                    .setColor(Color.RED)
                    .setDescription(plugin.console().plain(
                            "discord_ban_wipe_description",
                            "Player **{PLAYER}** was detected as banned. Their land has been seized.",
                            Vars.of("PLAYER", name == null ? "" : name)))
                    .addField(
                            plugin.console().plain("discord_ban_wipe_action_name", "Action"),
                            plugin.console().plain("discord_ban_wipe_action_value", "All plots removed"),
                            true)
                    .addField(
                            plugin.console().plain("discord_ban_wipe_count_name", "Count"),
                            String.valueOf(count),
                            true)
                    .setFooter(plugin.console().plain("discord_ban_wipe_footer", "AegisGuard Automation"), null);

            plugin.getDiscord().send(embed);
        }
    }
}
