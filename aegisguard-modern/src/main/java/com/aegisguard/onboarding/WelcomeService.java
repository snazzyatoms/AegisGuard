package com.aegisguard.onboarding;

import com.aegisguard.AegisGuard;
import com.aegisguard.claimblocks.ClaimBlockManager;
import com.aegisguard.economy.CurrencyType;
import com.aegisguard.selection.QuickClaimSizing;
import com.aegisguard.selection.SelectionService;
import com.aegisguard.util.Safe;
import com.aegisguard.util.Text;
import net.md_5.bungee.api.chat.BaseComponent;
import net.md_5.bungee.api.chat.ClickEvent;
import net.md_5.bungee.api.chat.HoverEvent;
import net.md_5.bungee.api.chat.TextComponent;
import org.bukkit.Bukkit;
import org.bukkit.Material;
import org.bukkit.entity.Player;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.meta.BookMeta;

import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

/**
 * First-join welcome sequence (#228): a title, an actionbar nudge, and a
 * clickable chat card shown a beat after the starter items land. The card's
 * quick-claim line is computed through {@link QuickClaimSizing} and
 * {@link SelectionService#previewQuickClaim} — the same validators a real
 * claim runs — so it always describes what the player can actually claim.
 *
 * Give-once is tracked on {@code ClaimBlockData.onboarding_shown}; when the
 * ClaimBlocks manager is absent a session-scoped set still prevents spam.
 * {@code /ag guide} can resend the card via {@link #sendCard}.
 */
public final class WelcomeService {

    private final AegisGuard plugin;
    private final Set<UUID> sessionShown = ConcurrentHashMap.newKeySet();

    public WelcomeService(AegisGuard plugin) {
        this.plugin = plugin;
    }

    /**
     * First-join entry from {@code StarterKitListener.onJoin}: schedules the
     * welcome on the player's own scheduler after {@code delay_ticks} so the
     * item grant lands first. All player-facing work stays off the login thread.
     */
    public void onFirstJoin(Player player) {
        if (player == null || !enabled() || !eligible(player)) return;
        plugin.runEntityLater(player, () -> sendWelcome(player), delayTicks());
    }

    /**
     * Whether this join earns the welcome: always for true first joins; for
     * veterans only when {@code backfill_existing} is on and they own no claim.
     * The skip permission and the persisted shown flag stop repeats.
     */
    private boolean eligible(Player player) {
        if (player.hasPermission("aegis.onboarding.skip")) return false;
        if (shown(player)) return false;
        if (!player.hasPlayedBefore()) return true;
        return backfillExisting() && ownsNoClaims(player);
    }

    /** The full welcome — re-checks the opt-outs, marks shown, then delivers. */
    public void sendWelcome(Player player) {
        if (player == null || !player.isOnline() || !enabled()) return;
        if (player.hasPermission("aegis.onboarding.skip")) return;
        // Re-checked here, not just in onFirstJoin: anything scheduled twice
        // (or raced with a first claim) still delivers exactly once.
        if (shown(player)) return;
        markShown(player);
        if (titleEnabled()) {
            String server = Safe.get(() -> Bukkit.getServer().getName(), "AegisGuard", "WelcomeService.serverName");
            Text.title(player,
                    tr(player, "onboarding_title", "&bWelcome to &f{SERVER}").replace("{SERVER}", server),
                    tr(player, "onboarding_subtitle", "&7Your land starts with the Aegis Scepter"),
                    10, 60, 20);
        }
        if (actionbarEnabled()) {
            Text.actionBar(player, tr(player, "onboarding_actionbar",
                    "&eHold the Scepter and right-click your first corner"));
        }
        sendCard(player);
        if (giveGuideBook()) giveGuideBook(player);
    }

    /**
     * The chat card — also resent by {@code /ag guide} so the clickable
     * fallback exists even without the starter items.
     */
    public void sendCard(Player player) {
        if (player == null || !cardEnabled()) return;
        String border = tr(player, "onboarding_card_border",
                "&8&m                                                            ");
        sendLine(player, border);
        sendLine(player, tr(player, "onboarding_card_header", "&6&lWelcome, Settler!"));
        sendLine(player, tr(player, "onboarding_card_wand",
                "&7Scepter: right-click the first corner, left-click the second."));
        String quick = quickClaimLine(player);
        if (quick != null) sendLine(player, quick);
        sendButtons(player);
        sendLine(player, border);
    }

    /**
     * The computed quick-claim line — {@code null} when quick-claim is
     * disabled; the blocked variant names the validator's reason when the
     * preview cannot claim here.
     */
    private String quickClaimLine(Player player) {
        if (!cfg("claims.quick_claim.enabled", true)) return null;
        // The same clamp handleQuickClaim applies — the card must never
        // advertise a bigger claim than its own button will make.
        int requested = Math.min(cfgInt("claims.quick_claim.default_radius", 5),
                Math.max(1, cfgInt("claims.quick_claim.max_radius", 25)));
        QuickClaimSizing.Result sized = new QuickClaimSizing(plugin).effectiveRadius(player, requested);
        SelectionService.QuickClaimPreview preview = plugin.selection() == null
                ? null : plugin.selection().previewQuickClaim(player, sized.radius());
        if (preview == null) return null;
        if (!preview.allowed()) {
            String reason = preview.denyKey() == null ? "" : tr(player, preview.denyKey(), preview.denyKey());
            return tr(player, "onboarding_card_quickclaim_blocked",
                    "&eQuick-claim won't work here: &7{REASON}&e — use the Scepter instead.")
                    .replace("{REASON}", reason);
        }
        String line;
        if (preview.cost() > 0) {
            String cost = costText(preview);
            line = tr(player, "onboarding_card_quickclaim",
                    "&eOne click claims &b{AREA}&e blocks around you (radius &b{RADIUS}&e) — &6{COST}");
            line = line.replace("{COST}", cost);
        } else {
            line = tr(player, "onboarding_card_quickclaim_free",
                    "&eOne click claims &b{AREA}&e blocks around you (radius &b{RADIUS}&e) — &afree!");
        }
        return line.replace("{AREA}", String.valueOf(preview.area()))
                .replace("{RADIUS}", String.valueOf(preview.radius()));
    }

    private String costText(SelectionService.QuickClaimPreview preview) {
        if (plugin.eco() == null) {
            return java.math.BigDecimal.valueOf(preview.cost()).stripTrailingZeros().toPlainString();
        }
        return plugin.eco().format(preview.cost(), preview.currency());
    }

    /** Three clickable buttons on one line, labels + hover text from keys. */
    private void sendButtons(Player player) {
        TextComponent line = new TextComponent("");
        line.addExtra(button(player, "onboarding_button_quickclaim", "&a[Quick Claim]",
                "/ag quickclaim", "onboarding_hover_quickclaim",
                "&7Claim the land around you now"));
        line.addExtra("  ");
        line.addExtra(button(player, "onboarding_button_menu", "&b[Open Menu]",
                "/ag menu", "onboarding_hover_menu", "&7Open the AegisGuard menu"));
        line.addExtra("  ");
        line.addExtra(button(player, "onboarding_button_guide", "&d[Guide]",
                "/ag guide", "onboarding_hover_guide", "&7Replay the claiming guide"));
        sendComponent(player, line);
    }

    private TextComponent button(Player player, String key, String fallback, String command,
                               String hoverKey, String hoverFallback) {
        TextComponent button = new TextComponent(
                TextComponent.fromLegacyText(Text.color(tr(player, key, fallback))));
        button.setClickEvent(new ClickEvent(ClickEvent.Action.RUN_COMMAND, command));
        button.setHoverEvent(new HoverEvent(HoverEvent.Action.SHOW_TEXT,
                TextComponent.fromLegacyText(Text.color(tr(player, hoverKey, hoverFallback)))));
        return button;
    }

    private void sendLine(Player player, String legacyText) {
        sendComponent(player, new TextComponent(
                TextComponent.fromLegacyText(Text.color(legacyText))));
    }

    private void sendComponent(Player player, BaseComponent component) {
        Safe.run(() -> player.spigot().sendMessage(component), "WelcomeService.send");
    }

    /** The optional written book — replaces nothing; the quickstart note stays. */
    private void giveGuideBook(Player player) {
        List<String> pages = trList(player, "onboarding_book_pages", List.of(
                "&0Welcome! Hold the Aegis Scepter, right-click a corner, left-click the other, then run /ag claim.",
                "&0Or stand on open land and run /ag quickclaim to claim around you instantly."
        ));
        ItemStack book = new ItemStack(Material.WRITTEN_BOOK);
        BookMeta meta = (BookMeta) book.getItemMeta();
        if (meta == null) return;
        meta.setTitle(Text.strip(tr(player, "onboarding_book_title", "Settler's Guide")));
        meta.setAuthor(Text.strip(tr(player, "onboarding_book_author", "AegisGuard")));
        List<BaseComponent[]> components = new ArrayList<>(pages.size());
        for (String page : pages) {
            components.add(TextComponent.fromLegacyText(Text.color(page)));
        }
        meta.spigot().setPages(components.toArray(new BaseComponent[0][]));
        book.setItemMeta(meta);
        player.getInventory().addItem(book);
    }

    private boolean shown(Player player) {
        if (sessionShown.contains(player.getUniqueId())) return true;
        ClaimBlockManager blocks = plugin.getClaimBlockManager();
        return blocks != null && blocks.getOrCreate(player.getUniqueId()).hasSeenOnboarding();
    }

    private void markShown(Player player) {
        sessionShown.add(player.getUniqueId());
        ClaimBlockManager blocks = plugin.getClaimBlockManager();
        if (blocks != null) {
            blocks.getOrCreate(player.getUniqueId()).setOnboardingShown(true);
            blocks.saveAsync();
        }
    }

    private boolean ownsNoClaims(Player player) {
        return plugin.store() == null || plugin.store().getPlots(player.getUniqueId()).isEmpty();
    }

    private boolean enabled() { return cfg("starter_kit.first_join.welcome.enabled", true); }
    private boolean titleEnabled() { return cfg("starter_kit.first_join.welcome.title", true); }
    private boolean cardEnabled() { return cfg("starter_kit.first_join.welcome.chat_card", true); }
    private boolean actionbarEnabled() { return cfg("starter_kit.first_join.welcome.actionbar", true); }
    private boolean giveGuideBook() { return cfg("starter_kit.first_join.welcome.give_guide_book", false); }
    private boolean backfillExisting() { return cfg("starter_kit.first_join.welcome.backfill_existing", false); }
    private long delayTicks() { return Math.max(1L, cfgInt("starter_kit.first_join.welcome.delay_ticks", 40)); }

    private boolean cfg(String path, boolean def) {
        return plugin.getConfig() == null ? def : plugin.getConfig().getBoolean(path, def);
    }

    private int cfgInt(String path, int def) {
        return plugin.getConfig() == null ? def : plugin.getConfig().getInt(path, def);
    }

    private String tr(Player player, String key, String fallback) {
        return Safe.get(() -> plugin.gui().tr(player, key, fallback), fallback, "WelcomeService.tr");
    }

    private List<String> trList(Player player, String key, List<String> fallback) {
        return Safe.get(() -> plugin.gui().trList(player, key, fallback), fallback, "WelcomeService.trList");
    }
}
