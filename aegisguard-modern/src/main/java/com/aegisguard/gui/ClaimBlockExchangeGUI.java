package com.aegisguard.gui;

import com.aegisguard.util.Vars;
import com.aegisguard.util.Safe;
import com.aegisguard.AegisGuard;
import com.aegisguard.claimblocks.ClaimBlockExchangeService;
import com.aegisguard.claimblocks.ClaimBlockManager;
import org.bukkit.Bukkit;
import org.bukkit.Material;
import org.bukkit.Sound;
import org.bukkit.entity.Player;
import org.bukkit.event.inventory.InventoryClickEvent;
import org.bukkit.inventory.Inventory;
import org.bukkit.inventory.InventoryHolder;
import org.bukkit.inventory.ItemFlag;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.meta.ItemMeta;

import java.util.*;
import java.util.concurrent.ConcurrentHashMap;

public class ClaimBlockExchangeGUI {

    private final AegisGuard plugin;
    private final ClaimBlockExchangeService exchange;
    private final ClaimBlockManager blocks;

    private final Map<UUID, Session> sessions = new ConcurrentHashMap<>();

    private static final int SIZE = 54; // Increased to 54 for bottom row with exit button

    private static final int SLOT_MODE_BUY = 10;
    private static final int SLOT_MODE_SELL = 12;
    private static final int SLOT_INFO = 13;

    private static final int SLOT_MINUS_100 = 19;
    private static final int SLOT_MINUS_10 = 20;
    private static final int SLOT_MINUS_1 = 21;

    private static final int SLOT_PLUS_1 = 23;
    private static final int SLOT_PLUS_10 = 24;
    private static final int SLOT_PLUS_100 = 25;

    private static final int SLOT_CONFIRM = 31;
    private static final int SLOT_BACK = 40;     // Arrow - back to menu
    private static final int SLOT_GUIDE = 49;
    
    // Exit button slot (bottom right)
    private static final int SLOT_EXIT = 44;     // Barrier - close GUI

    public ClaimBlockExchangeGUI(AegisGuard plugin, ClaimBlockExchangeService exchange) {
        this.plugin = plugin;
        this.exchange = exchange;
        this.blocks = plugin.getClaimBlockManager();
    }

    // ------------------------------------------------------------
    // OPEN
    // ------------------------------------------------------------

    public void open(Player p) {
        if (p == null) return;

        Session s = sessions.computeIfAbsent(p.getUniqueId(), k -> new Session());
        s.guide = false;
        if (s.amount <= 0) s.amount = 100;
        if (s.mode == null) s.mode = Mode.BUY;
        clampAmount(p, s);

        // Get title from language pack with color
        String title = plugin.gui().title(p, "claimblocks_exchange_gui_title", "&8ClaimBlock Exchange");
        Inventory inv = Bukkit.createInventory(new ExchangeHolder(p.getUniqueId()), SIZE, GUIManager.color(title));

        render(p, inv, s);

        p.openInventory(inv);
        trySound(p, Sound.BLOCK_ENDER_CHEST_OPEN, 0.8f, 1.1f);
    }

    // ------------------------------------------------------------
    // CLICK (called by GUIListener)
    // ------------------------------------------------------------

    public void handleClick(Player p, InventoryClickEvent e, ExchangeHolder holder) {
        if (p == null || e == null || holder == null) return;
        if (!holder.owner.equals(p.getUniqueId())) return;

        // Extra safety (GUIListener already cancels)
        e.setCancelled(true);

        int slot = e.getRawSlot();
        if (slot < 0 || slot >= SIZE) return;
        if (e.isShiftClick()) return;

        Session s = sessions.computeIfAbsent(p.getUniqueId(), k -> new Session());

        // Exit button - closes the menu entirely
        if (slot == SLOT_EXIT) {
            sessions.remove(p.getUniqueId());
            p.closeInventory();
            trySound(p, Sound.UI_BUTTON_CLICK, 0.7f, 1.0f);
            return;
        }

        if (s.guide) {
            if (slot == SLOT_GUIDE || slot == SLOT_BACK) {
                s.guide = false;
                render(p, e.getInventory(), s);
                trySound(p, Sound.UI_BUTTON_CLICK, 0.7f, 1.1f);
            }
            return;
        }

        if (slot == SLOT_GUIDE) {
            s.guide = true;
            renderGuide(p, e.getInventory());
            trySound(p, Sound.UI_BUTTON_CLICK, 0.7f, 1.2f);
            return;
        }

        // Back button - returns to main menu
        if (slot == SLOT_BACK) {
            sessions.remove(p.getUniqueId());
            p.closeInventory();
            trySound(p, Sound.UI_BUTTON_CLICK, 0.7f, 1.0f);
            // Open main menu
            if (plugin.gui() != null) {
                plugin.gui().openMain(p);
            }
            return;
        }

        if (slot == SLOT_MODE_BUY) {
            s.mode = Mode.BUY;
            clampAmount(p, s);
            trySound(p, Sound.UI_BUTTON_CLICK, 0.7f, 1.2f);
            render(p, e.getInventory(), s);
            return;
        }

        if (slot == SLOT_MODE_SELL) {
            s.mode = Mode.SELL;
            clampAmount(p, s);
            trySound(p, Sound.UI_BUTTON_CLICK, 0.7f, 1.2f);
            render(p, e.getInventory(), s);
            return;
        }

        long delta = switch (slot) {
            case SLOT_MINUS_100 -> -100;
            case SLOT_MINUS_10 -> -10;
            case SLOT_MINUS_1 -> -1;
            case SLOT_PLUS_1 -> 1;
            case SLOT_PLUS_10 -> 10;
            case SLOT_PLUS_100 -> 100;
            default -> 0;
        };

        if (delta != 0) {
            try {
                s.amount = Math.addExact(s.amount, delta);
            } catch (ArithmeticException ignored) {
                s.amount = delta > 0 ? Long.MAX_VALUE : 1L;
            }
            clampAmount(p, s);
            trySound(p, Sound.UI_BUTTON_CLICK, 0.6f, delta > 0 ? 1.25f : 0.85f);
            render(p, e.getInventory(), s);
            return;
        }

        if (slot == SLOT_CONFIRM) {
            boolean enabled = isExchangeEnabled();
            if (!enabled) {
                send(p, "claimblocks_exchange_disabled", "&cExchange is disabled in config.");
                trySound(p, Sound.BLOCK_NOTE_BLOCK_BASS, 1f, 0.8f);
                return;
            }

            ClaimBlockExchangeService.Result res = (s.mode == Mode.BUY)
                    ? exchange.buyTrade(p, s.amount)
                    : exchange.sellTrade(p, s.amount);

            handleResult(p, res);

            // Re-render to update balances after transaction
            render(p, e.getInventory(), s);
        }
    }

    // ------------------------------------------------------------
    // RENDER
    // ------------------------------------------------------------

    private void render(Player p, Inventory inv, Session s) {
        inv.clear();

        // Background filler - NO lore, empty name
        ItemStack glass = filler(Material.BLACK_STAINED_GLASS_PANE);
        for (int i = 0; i < inv.getSize(); i++) inv.setItem(i, glass);

        boolean enabled = isExchangeEnabled();

        // Labels (localized, styled by state)
        String buyLabel = tr(p, "claimblocks_exchange_buy_label", "BUY");
        String sellLabel = tr(p, "claimblocks_exchange_sell_label", "SELL");

        String buyName = (s.mode == Mode.BUY ? "&a&l" : "&7") + buyLabel;
        String sellName = (s.mode == Mode.SELL ? "&e&l" : "&7") + sellLabel;

        String permExchange = plugin.cfg().raw().getString("claim_blocks.exchange.permissions.exchange", "aegis.claimblocks.exchange");
        String permSell = plugin.cfg().raw().getString("claim_blocks.exchange.permissions.sell", "aegis.claimblocks.sell");

        inv.setItem(SLOT_MODE_BUY, item(
                Material.EMERALD,
                buyName,
                trList(p, "claimblocks_exchange_buy_lore", List.of("&7Buy ClaimBlocks with money.", "&8Requires: &f{PERM}"), Vars.of("PERM", permExchange))
        ));

        inv.setItem(SLOT_MODE_SELL, item(
                Material.GOLD_INGOT,
                sellName,
                trList(p, "claimblocks_exchange_sell_lore", List.of("&7Sell ClaimBlocks for money.", "&8Requires: &f{PERM}"), Vars.of("PERM", permSell))
        ));

        // Amount controls
        List<String> minusLore = trList(p, "claimblocks_exchange_minus_lore", List.of("&7Decrease the amount."));
        List<String> plusLore = trList(p, "claimblocks_exchange_plus_lore", List.of("&7Increase the amount."));

        inv.setItem(SLOT_MINUS_100, item(Material.RED_DYE, tr(p, "claimblocks_exchange_minus_100_title", "&c-100"), minusLore));
        inv.setItem(SLOT_MINUS_10, item(Material.RED_DYE, tr(p, "claimblocks_exchange_minus_10_title", "&c-10"), minusLore));
        inv.setItem(SLOT_MINUS_1, item(Material.RED_DYE, tr(p, "claimblocks_exchange_minus_1_title", "&c-1"), minusLore));

        inv.setItem(SLOT_PLUS_1, item(Material.LIME_DYE, tr(p, "claimblocks_exchange_plus_1_title", "&a+1"), plusLore));
        inv.setItem(SLOT_PLUS_10, item(Material.LIME_DYE, tr(p, "claimblocks_exchange_plus_10_title", "&a+10"), plusLore));
        inv.setItem(SLOT_PLUS_100, item(Material.LIME_DYE, tr(p, "claimblocks_exchange_plus_100_title", "&a+100"), plusLore));

        // Balances
        long avail = (blocks != null) ? blocks.getAvailableBlocks(p.getUniqueId()) : 0;
        long total = (blocks != null) ? blocks.getTotalBlocks(p.getUniqueId()) : 0;
        long spent = (blocks != null) ? blocks.getSpentBlocks(p.getUniqueId()) : 0;

        double vaultBal = (plugin.vault() != null) ? plugin.vault().balance(p) : 0.0;

        // Quote lore
        List<String> lore = new ArrayList<>();

        String state = enabled
                ? tr(p, "claimblocks_exchange_state_yes", "&aYes")
                : tr(p, "claimblocks_exchange_state_no", "&cNo");

        lore.add(apply(
                tr(p, "claimblocks_exchange_line_enabled", "&7Exchange Enabled: {STATE}"),
                Vars.of("STATE", state)
        ));

        lore.add(apply(
                tr(p, "claimblocks_exchange_line_money", "&7Your Balance: &e{MONEY}"),
                Vars.of("MONEY", money(vaultBal))
        ));

        lore.add(apply(
                tr(p, "claimblocks_exchange_line_blocks", "&7ClaimBlocks: &f{AVAILABLE} &8available"),
                Vars.of("AVAILABLE", String.valueOf(avail))
        ));

        lore.add(apply(
                tr(p, "claimblocks_exchange_line_totals", "&8Total: &7{TOTAL}  &8Spent: &7{SPENT}"),
                Vars.of("TOTAL", String.valueOf(total), "SPENT", String.valueOf(spent))
        ));

        lore.add(tr(p, "claimblocks_exchange_spacer", " "));

        if (s.mode == Mode.BUY) {
            ClaimBlockExchangeService.Quote q = exchange.quoteBuy(s.amount);

            lore.add(apply(
                    tr(p, "claimblocks_exchange_line_buy_amount", "&aBuy Amount: &f{AMOUNT}"),
                    Vars.of("AMOUNT", String.valueOf(q.blocks()))
            ));
            lore.add(apply(
                    tr(p, "claimblocks_exchange_line_unit", "&7Unit Price: &e{UNIT}"),
                    Vars.of("UNIT", money(q.unitPrice()))
            ));
            lore.add(apply(
                    tr(p, "claimblocks_exchange_line_subtotal", "&7Subtotal: &e{SUBTOTAL}"),
                    Vars.of("SUBTOTAL", money(q.subtotal()))
            ));
            lore.add(apply(
                    tr(p, "claimblocks_exchange_line_fee", "&7Fee: &6{FEE}"),
                    Vars.of("FEE", money(q.fee()))
            ));
            lore.add(apply(
                    tr(p, "claimblocks_exchange_line_total_cost", "&aTotal Cost: &e{TOTAL}"),
                    Vars.of("TOTAL", money(q.totalOrPayout()))
            ));
        } else {
            ClaimBlockExchangeService.Quote q = exchange.quoteSell(s.amount);

            lore.add(apply(
                    tr(p, "claimblocks_exchange_line_sell_amount", "&eSell Amount: &f{AMOUNT}"),
                    Vars.of("AMOUNT", String.valueOf(q.blocks()))
            ));
            lore.add(apply(
                    tr(p, "claimblocks_exchange_line_unit", "&7Unit Price: &e{UNIT}"),
                    Vars.of("UNIT", money(q.unitPrice()))
            ));
            lore.add(apply(
                    tr(p, "claimblocks_exchange_line_gross", "&7Gross: &e{GROSS}"),
                    Vars.of("GROSS", money(q.subtotal()))
            ));
            lore.add(apply(
                    tr(p, "claimblocks_exchange_line_fee", "&7Fee: &6{FEE}"),
                    Vars.of("FEE", money(q.fee()))
            ));
            lore.add(apply(
                    tr(p, "claimblocks_exchange_line_payout", "&aPayout: &e{PAYOUT}"),
                    Vars.of("PAYOUT", money(q.totalOrPayout()))
            ));
        }

        inv.setItem(SLOT_INFO, item(
                Material.PAPER,
                tr(p, "claimblocks_exchange_quote_title", "&b&lExchange Quote"),
                lore
        ));

        // Confirm
        String confirmTitle = enabled
                ? tr(p, "claimblocks_exchange_confirm_title", "&a&lCONFIRM")
                : tr(p, "claimblocks_exchange_confirm_disabled_title", "&c&lDISABLED");

        List<String> confirmLore = enabled
                ? trList(p, "claimblocks_exchange_confirm_lore", List.of("&7Click to confirm this exchange.", "&8Shift-click is ignored."))
                : trList(p, "claimblocks_exchange_confirm_disabled_lore", List.of("&7Set: &fclaim_blocks.exchange.enabled: true", "&8Shift-click is ignored."));

        inv.setItem(SLOT_CONFIRM, item(Material.ANVIL, confirmTitle, confirmLore));

        // Back button (slot 40 - arrow, returns to main menu)
        inv.setItem(SLOT_BACK, item(
                Material.ARROW,
                tr(p, "button_back", "&e⟵ Back to Menu"),
                trList(p, "back_lore", List.of("&7Return to the main panel."))
        ));
        
        // Exit button (slot 44 - barrier, closes GUI)
        inv.setItem(SLOT_EXIT, item(
                Material.BARRIER,
                tr(p, "button_exit", "&c✖ Close"),
                trList(p, "exit_lore", List.of("&7Close this menu."))
        ));

        inv.setItem(SLOT_GUIDE, item(
                Material.KNOWLEDGE_BOOK,
                tr(p, "claimblocks_exchange_guide_button", "&b&lHow Exchange Works"),
                trList(p, "claimblocks_exchange_guide_button_lore", List.of(
                        "&7Learn about rates, fees, limits,",
                        "&7sell locks, and safe trading.",
                        " ",
                        "&eClick to open the guide."
                ))
        ));
    }

    private void renderGuide(Player p, Inventory inv) {
        inv.clear();
        ItemStack glass = filler(Material.CYAN_STAINED_GLASS_PANE);
        for (int i = 0; i < inv.getSize(); i++) inv.setItem(i, glass);

        inv.setItem(4, item(
                Material.KNOWLEDGE_BOOK,
                tr(p, "claimblocks_exchange_guide_title", "&b&lClaimBlock Exchange Guide"),
                trList(p, "claimblocks_exchange_guide_intro", List.of(
                        "&7Turn server money into claim growth,",
                        "&7or sell eligible ClaimBlocks for money.",
                        " ",
                        "&8The quote is always shown before you confirm."
                ))
        ));

        inv.setItem(11, item(Material.EMERALD,
                tr(p, "claimblocks_exchange_guide_buy", "&aBuying ClaimBlocks"),
                trList(p, "claimblocks_exchange_guide_buy_lore", List.of(
                        "&7Choose BUY, select an amount, and review",
                        "&7the unit price, fee, and final cost.",
                        "&7Confirmed blocks become available immediately."
                ))));

        inv.setItem(13, item(Material.PAPER,
                tr(p, "claimblocks_exchange_guide_quote", "&fReading Your Quote"),
                trList(p, "claimblocks_exchange_guide_quote_lore", List.of(
                        "&7Subtotal = amount × unit price.",
                        "&7Fees are added to buys and removed from sales.",
                        "&7The green total is the final transaction value."
                ))));

        inv.setItem(15, item(Material.GOLD_INGOT,
                tr(p, "claimblocks_exchange_guide_sell", "&6Selling ClaimBlocks"),
                trList(p, "claimblocks_exchange_guide_sell_lore", List.of(
                        "&7Only eligible non-starter blocks can be sold.",
                        "&7A successful sale removes blocks only when",
                        "&7the economy payout succeeds."
                ))));

        inv.setItem(29, item(Material.SHIELD,
                tr(p, "claimblocks_exchange_guide_protection", "&dTrading Protections"),
                trList(p, "claimblocks_exchange_guide_protection_lore", List.of(
                        "&7Sell locks prevent immediate buy-back abuse.",
                        "&7Cooldowns and caps keep the economy stable.",
                        "&7Failed payouts restore deducted ClaimBlocks."
                ))));

        inv.setItem(31, item(Material.CLOCK,
                tr(p, "claimblocks_exchange_guide_limits", "&eYour Live Rates & Limits"),
                buildLiveRatesLore(p)));

        inv.setItem(33, item(Material.COMPASS,
                tr(p, "claimblocks_exchange_guide_steps", "&bQuick Steps"),
                trList(p, "claimblocks_exchange_guide_steps_lore", List.of(
                        "&f1. &7Choose BUY or SELL.",
                        "&f2. &7Adjust the amount.",
                        "&f3. &7Read the complete quote.",
                        "&f4. &7Press CONFIRM once."
                ))));

        // Keep a standard Back control in the guide view (returns to the exchange console).
        inv.setItem(SLOT_BACK, item(Material.ARROW,
                tr(p, "button_back", "&e⟵ Back"),
                trList(p, "claimblocks_exchange_guide_back_lore", List.of("&7Return to the trading console."))));
        inv.setItem(SLOT_GUIDE, item(Material.BOOK,
                tr(p, "claimblocks_exchange_guide_back", "&eBack to Exchange"),
                trList(p, "claimblocks_exchange_guide_back_lore", List.of("&7Return to the trading console."))));
        inv.setItem(SLOT_EXIT, item(Material.BARRIER,
                tr(p, "button_exit", "&c✖ Close"),
                trList(p, "exit_lore", List.of("&7Close this menu."))));
    }

    private List<String> buildLiveRatesLore(Player player) {
        ClaimBlockExchangeService.ExchangeOverview overview = exchange.getOverview(player);
        String unlimited = tr(player, "claimblocks_exchange_guide_unlimited", "Unlimited");
        List<String> lore = new ArrayList<>();
        lore.add(apply(tr(player, "claimblocks_exchange_guide_buy_rate", "&aBuy: &f{PRICE} &7per block"),
                Vars.of("PRICE", money(overview.buyPrice()))));
        lore.add(apply(tr(player, "claimblocks_exchange_guide_sell_rate", "&6Sell: &f{PRICE} &7per block"),
                Vars.of("PRICE", money(overview.sellPrice()))));
        lore.add(apply(tr(player, "claimblocks_exchange_guide_buy_fee", "&7Buy Fee: &f{PERCENT}% + {FLAT}"),
                Vars.of("PERCENT", compactNumber(overview.buyFeePercent()), "FLAT", money(overview.buyFeeFlat()))));
        lore.add(apply(tr(player, "claimblocks_exchange_guide_sell_fee", "&7Sell Fee: &f{PERCENT}% + {FLAT}"),
                Vars.of("PERCENT", compactNumber(overview.sellFeePercent()), "FLAT", money(overview.sellFeeFlat()))));
        lore.add(" ");
        lore.add(apply(tr(player, "claimblocks_exchange_guide_trade_range",
                        "&7Per Trade: Buy &f{BUY_MIN}-{BUY_MAX} &8| &7Sell &f{SELL_MIN}-{SELL_MAX}"),
                Vars.of(
                        "BUY_MIN", String.valueOf(overview.buyMinimum()),
                        "BUY_MAX", overview.buyMaximum() <= 0 ? unlimited : String.valueOf(overview.buyMaximum()),
                        "SELL_MIN", String.valueOf(overview.sellMinimum()),
                        "SELL_MAX", overview.sellMaximum() <= 0 ? unlimited : String.valueOf(overview.sellMaximum())
                )));
        lore.add(apply(tr(player, "claimblocks_exchange_guide_daily_remaining",
                        "&7Today Remaining: Buy &a{BUY} &8| &7Sell &6{SELL}"),
                Vars.of(
                        "BUY", overview.buyRemainingToday() < 0 ? unlimited : String.valueOf(overview.buyRemainingToday()),
                        "SELL", overview.sellRemainingToday() < 0 ? unlimited : String.valueOf(overview.sellRemainingToday())
                )));
        lore.add(apply(tr(player, "claimblocks_exchange_guide_hourly_remaining",
                        "&7Trades This Hour: &f{TRADES}"),
                Vars.of("TRADES", overview.tradesRemainingThisHour() < 0
                        ? unlimited : String.valueOf(overview.tradesRemainingThisHour()))));
        lore.add(apply(tr(player, "claimblocks_exchange_guide_cooldown_live",
                        "&7Cooldown Remaining: &e{SECONDS}s"),
                Vars.of("SECONDS", String.valueOf(overview.cooldownRemainingSeconds()))));
        if (overview.sellLockEnabled()) {
            lore.add(apply(tr(player, "claimblocks_exchange_guide_sell_lock_live",
                            "&dSell Lock: &f{MINUTES} minutes"),
                    Vars.of("MINUTES", String.valueOf(overview.sellLockMinutes()))));
        }
        return lore;
    }

    private String compactNumber(double value) {
        if (Math.rint(value) == value) return String.valueOf((long) value);
        return String.format(Locale.US, "%.2f", value);
    }

    private void clampAmount(Player player, Session session) {
        ClaimBlockExchangeService.ExchangeOverview overview = exchange.getOverview(player);
        long minimum = session.mode == Mode.SELL ? overview.sellMinimum() : overview.buyMinimum();
        long maximum = session.mode == Mode.SELL ? overview.sellMaximum() : overview.buyMaximum();
        long safeMinimum = Math.max(1L, minimum);
        session.amount = Math.max(safeMinimum, session.amount);
        if (maximum > 0L) session.amount = Math.min(session.amount, Math.max(safeMinimum, maximum));
    }

    public void closeSession(UUID playerId) {
        if (playerId != null) sessions.remove(playerId);
    }

    /**
     * Tiny robustness tweak:
     * - supports config values like enabled: true and enabled: "yes"
     * (some YAML parsers / configs may write "yes" as a string).
     */
    private boolean isExchangeEnabled() {
        Object raw = null;
        raw = Safe.get(() -> plugin.cfg().raw().get("claim_blocks.exchange.enabled"), raw, "ClaimBlockExchangeGUI.exchangeEnabledCfg");

        if (raw instanceof Boolean b) return b;

        if (raw instanceof String s) {
            String v = s.trim().toLowerCase(Locale.ROOT);
            return v.equals("true")
                    || v.equals("yes")
                    || v.equals("y")
                    || v.equals("1")
                    || v.equals("on")
                    || v.equals("enabled");
        }

        return plugin.cfg().raw().getBoolean("claim_blocks.exchange.enabled", false);
    }

    // ------------------------------------------------------------
    // RESULT HANDLING (chat localized, service details preserved)
    // ------------------------------------------------------------

    private void handleResult(Player p, ClaimBlockExchangeService.Result res) {
        switch (res.type()) {
            case OK -> {
                send(p, "claimblocks_exchange_success", "&a[OK] Exchange complete: &f{MESSAGE}",
                        Vars.of("MESSAGE", safe(res.message())));
                trySound(p, Sound.ENTITY_PLAYER_LEVELUP, 0.8f, 1.25f);
            }
            case NO_PERMISSION -> {
                send(p, "claimblocks_exchange_no_permission", "&cYou do not have permission to use the exchange.");
                trySound(p, Sound.BLOCK_NOTE_BLOCK_BASS, 1f, 0.8f);
            }
            case VAULT_UNAVAILABLE -> {
                send(p, "claimblocks_exchange_vault_unavailable", "&cVault economy is not available.");
                trySound(p, Sound.BLOCK_NOTE_BLOCK_BASS, 1f, 0.8f);
            }
            case WORLD_BLOCKED -> {
                send(p, "claimblocks_exchange_world_blocked", "&cExchange is not allowed in this world.");
                trySound(p, Sound.BLOCK_NOTE_BLOCK_BASS, 1f, 0.8f);
            }
            case COOLDOWN -> {
                send(p, "claimblocks_exchange_cooldown", "&eCooldown: wait &6{SECONDS}s&e.",
                        Vars.of("SECONDS", String.valueOf(res.longA())));
                trySound(p, Sound.BLOCK_NOTE_BLOCK_BASS, 1f, 0.9f);
            }
            case DAILY_CAP -> {
                send(p, "claimblocks_exchange_daily_cap", "&eDaily cap reached. &7Remaining today: &6{REMAINING}&e.",
                        Vars.of("REMAINING", String.valueOf(res.longA())));
                trySound(p, Sound.BLOCK_NOTE_BLOCK_BASS, 1f, 0.9f);
            }
            case INSUFFICIENT_FUNDS -> {
                send(p, "claimblocks_exchange_insufficient_funds", "&cInsufficient funds. Need: &e{AMOUNT}",
                        Vars.of("AMOUNT", money(res.dblA())));
                trySound(p, Sound.BLOCK_NOTE_BLOCK_BASS, 1f, 0.85f);
            }
            case INSUFFICIENT_BLOCKS -> {
                send(p, "claimblocks_exchange_insufficient_blocks", "&cNot enough ClaimBlocks to sell.");
                trySound(p, Sound.BLOCK_NOTE_BLOCK_BASS, 1f, 0.85f);
            }
            case GIFTED_NOT_SELLABLE -> {
                send(p, "claimblocks_exchange_gifted_not_sellable",
                        "&eGifted ClaimBlocks can be used for land but not sold.");
                trySound(p, Sound.BLOCK_NOTE_BLOCK_BASS, 1f, 0.85f);
            }
            case SELL_LOCKED -> {
                send(p, "claimblocks_exchange_sell_locked", "&eSome purchased blocks are locked. Try again later.");
                trySound(p, Sound.BLOCK_NOTE_BLOCK_BASS, 1f, 0.9f);
            }
            default -> {
                send(p, "claimblocks_exchange_trade_failed", "&cExchange failed: &7{REASON}",
                        Vars.of("REASON", safe(res.message())));
                trySound(p, Sound.BLOCK_NOTE_BLOCK_BASS, 1f, 0.8f);
            }
        }
    }

    // ------------------------------------------------------------
    // Helpers (Codex + msg() style)
    // ------------------------------------------------------------

    private String tr(Player p, String key, String fallback) {
        String result = plugin.gui().tr(p, key, fallback);
        // If result equals the key itself, use fallback
        if (result == null || result.equals(key) || result.contains("[Missing")) {
            return fallback;
        }
        return result;
    }
    
    private String tr(Player p, String key) {
        return tr(p, key, key);
    }

    private List<String> trList(Player p, String key, List<String> fallback) {
        List<String> result = plugin.gui().trList(p, key, fallback);
        // If result contains the key itself or is empty, use fallback
        if (result == null || result.isEmpty() || (result.size() == 1 && result.get(0).equals(key))) {
            return fallback;
        }
        return result;
    }
    
    private List<String> trList(Player p, String key) {
        return trList(p, key, List.of());
    }

    private List<String> trList(Player p, String key, List<String> fallback, Map<String, String> placeholders) {
        List<String> base = trList(p, key, fallback);
        return applyList(base, placeholders);
    }

    private String apply(String s, Map<String, String> placeholders) {
        if (s == null) return "";
        if (placeholders == null || placeholders.isEmpty()) return s;

        String out = s;
        for (Map.Entry<String, String> e : placeholders.entrySet()) {
            String k = e.getKey();
            String v = e.getValue() == null ? "" : e.getValue();
            out = out.replace("{" + k + "}", v);
        }
        return out;
    }

    private List<String> applyList(List<String> list, Map<String, String> placeholders) {
        if (list == null) return List.of();
        if (placeholders == null || placeholders.isEmpty()) return list;

        List<String> out = new ArrayList<>(list.size());
        for (String line : list) out.add(apply(line, placeholders));
        return out;
    }

    private void send(Player p, String key, String fallback) {
        send(p, key, fallback, Collections.emptyMap());
    }

    private void send(Player p, String key, String fallback, Map<String, String> placeholders) {
        if (p == null) return;

        String prefix = Safe.get(() -> {
            if (plugin.msg() != null) {
                String px = plugin.msg().get(p, "prefix");
                if (px != null && !px.isBlank() && !px.equalsIgnoreCase("prefix")) return px;
            }
            return "&8[&bAegisGuard&8]&r ";
        }, "&8[&bAegisGuard&8]&r ", "ClaimBlockExchangeGUI.prefix");

        String msg = null;
        msg = Safe.get(() -> plugin.msg() != null ? plugin.msg().get(p, key) : null,
                msg, "ClaimBlockExchangeGUI.get");

        // Use fallback if msg is null, blank, equals key, or is a missing marker
        if (msg == null || msg.isBlank() || msg.equalsIgnoreCase(key) || msg.contains("[Missing")) {
            msg = fallback;
        }

        if (msg == null || msg.trim().isEmpty()) return;

        msg = apply(msg, placeholders);

        p.sendMessage(GUIManager.color(prefix + msg));
    }

    private String safe(String s) {
        return (s == null || s.isBlank()) ? "Unknown" : s;
    }

    private String money(double amt) {
        if (plugin.vault() != null) return plugin.vault().format(amt);
        return String.format("$%,.2f", amt);
    }

    private void trySound(Player p, Sound s, float v, float pitch) {
        if (plugin.effects() != null) plugin.effects().playSound(p, s, v, pitch);
    }

    /**
     * Create a filler item with NO display name and NO lore.
     * This prevents the raw key from showing up when hovering.
     */
    private ItemStack filler(Material mat) {
        ItemStack it = new ItemStack(mat);
        ItemMeta meta = it.getItemMeta();
        if (meta != null) {
            meta.setDisplayName(" "); // Single space - invisible but not null
            meta.setLore(null); // No lore at all
            meta.addItemFlags(ItemFlag.HIDE_ATTRIBUTES, ItemFlag.HIDE_ENCHANTS);
            it.setItemMeta(meta);
        }
        return it;
    }

    private ItemStack item(Material mat, String name, List<String> lore) {
        ItemStack it = new ItemStack(mat);
        ItemMeta meta = it.getItemMeta();
        if (meta != null) {
            meta.setDisplayName(GUIManager.color(name == null ? "" : name));
            if (lore != null && !lore.isEmpty()) {
                List<String> out = new ArrayList<>();
                for (String line : lore) out.add(GUIManager.color(line));
                meta.setLore(out);
            }
            meta.addItemFlags(ItemFlag.HIDE_ATTRIBUTES, ItemFlag.HIDE_ENCHANTS);
            it.setItemMeta(meta);
        }
        return it;
    }

    private enum Mode { BUY, SELL }

    private static final class Session {
        Mode mode = Mode.BUY;
        long amount = 100;
        boolean guide;
    }

    // IMPORTANT: public so GUIListener can instanceof it
    public static final class ExchangeHolder implements InventoryHolder {
        public final UUID owner;
        public ExchangeHolder(UUID owner) { this.owner = owner; }
        @Override public Inventory getInventory() { return null; }
    }
}
