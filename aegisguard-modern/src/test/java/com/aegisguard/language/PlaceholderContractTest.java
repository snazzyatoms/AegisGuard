package com.aegisguard.language;

import org.junit.jupiter.api.Test;
import org.yaml.snakeyaml.Yaml;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.regex.Pattern;

import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertFalse;

/**
 * #189 Part A — keys whose pack text carries a {@code {TOKEN}} must receive
 * vars from the call site, or every language prints the raw token. Each row
 * pairs a key with the placeholder names its call site now supplies; the test
 * renders the real pack text with sample values and asserts nothing
 * brace-wrapped survives.
 */
class PlaceholderContractTest {

    private static final Path LANG_ROOT = Path.of("src/main/resources/lang");
    private static final List<String> LANGUAGES = List.of(
            "modern_english", "old_english", "spanish_mx", "spanish_ar",
            "portuguese_br", "french_fr", "italian_it", "german_de", "polish_pl");
    private static final List<String> BUNDLES = List.of(
            "guis.yml", "system.yml", "upgrades.yml", "expansions.yml");
    private static final Pattern TOKEN = Pattern.compile("\\{[A-Z0-9_]+}");

    /** key -> placeholder names the call site passes. */
    private static final Map<String, List<String>> TABLE = Map.ofEntries(
            Map.entry("rental_contract_need_funds", List.of("AMOUNT")),
            Map.entry("rental_contract_renewed", List.of("DAYS")),
            Map.entry("zone_deposit_refunded", List.of("DEPOSIT")),
            Map.entry("notify_mode_invalid", List.of("MODE")),
            Map.entry("notify_mode_set", List.of("MODE")),
            Map.entry("travel_fail_combat", List.of("SECONDS")),
            Map.entry("arrival_set", List.of("MODE")),
            Map.entry("group_claim_not_enough_treasury", List.of("AMOUNT")),
            Map.entry("group_deposit_policy_note", List.of("POLICY")),
            Map.entry("group_treasury_refunded_share", List.of("AMOUNT", "GROUP")),
            Map.entry("group_status_share", List.of("PLAYER", "AMOUNT")),
            Map.entry("admin_discord_bad_id", List.of("ID")),
            Map.entry("admin_discord_id_not_linked", List.of("ID")),
            Map.entry("auction_item_name", List.of("PLOT", "OWNER")),
            // #201 — sites outside the #189 table
            Map.entry("kicked_target", List.of("OWNER")),
            Map.entry("claim_blocks_not_enough", List.of("AMOUNT")),
            Map.entry("arena_main_world_only", List.of("WORLD")),
            Map.entry("log_groups_treasury_destroyed_disband", List.of("AMOUNT", "GROUP")),
            Map.entry("log_groups_treasury_destroyed_plot", List.of("AMOUNT", "PLOT", "REASON")),
            // #212 — payer-bound refund notices
            Map.entry("unclaim_confirm_refund", List.of("AMOUNT")),
            Map.entry("unclaim_confirm_no_refund", List.of()),
            Map.entry("transfer_refund_notice", List.of("AMOUNT")),
            Map.entry("market-buy-refund-basis", List.of("AMOUNT", "PERCENT")),
            Map.entry("log_refund_legacy_bound", List.of("COUNT", "DENIED")),
            // #225 — pinned sale confirm
            Map.entry("market_price_changed", List.of("OLD", "NEW")),
            Map.entry("sale_confirm_plot_line", List.of("PLOT")),
            Map.entry("sale_confirm_size_line", List.of("SIZE")),
            Map.entry("sale_confirm_owner_line", List.of("OWNER")),
            Map.entry("sale_confirm_price_line", List.of("PRICE")),
            Map.entry("sale_confirm_claims_line", List.of("AFTER", "MAX")),
            Map.entry("sale_confirm_claims_blocked_line", List.of("CURRENT", "MAX")),
            Map.entry("sale_confirm_blocks_line", List.of("AREA")),
            Map.entry("sale_confirm_blocks_after_line", List.of("LEFT")),
            // #224 — auction rules, fee disclosure, and the bid confirm
            Map.entry("auction_listed", List.of("PRICE", "DAYS", "PERCENT", "CUT", "FEE")),
            Map.entry("auction_cancelled", List.of("AMOUNT", "CUT", "FEE", "PERCENT")),
            Map.entry("auction-sold", List.of("PLAYER", "AMOUNT", "CUT", "FEE", "PERCENT")),
            Map.entry("auction-won", List.of("PLOT_OWNER", "AMOUNT", "FEE", "PERCENT")),
            Map.entry("auction_cancel_too_late", List.of("SECONDS")),
            Map.entry("auction_days_invalid", List.of("MIN", "MAX")),
            Map.entry("auction_start_price_low", List.of("AMOUNT")),
            Map.entry("auction_bid_extended", List.of("SECONDS", "LEFT")),
            Map.entry("auction_bid_changed", List.of("OLD", "NEW")),
            Map.entry("auction_lore_world", List.of("WORLD")),
            Map.entry("auction_lore_size", List.of("X", "Z")),
            Map.entry("auction_current_bid", List.of("AMOUNT")),
            Map.entry("auction_highest_bidder", List.of("PLAYER")),
            Map.entry("auction_lore_time", List.of("TIME")),
            Map.entry("auction_lore_next_bid", List.of("AMOUNT")),
            Map.entry("auction_lore_seller_cut", List.of("PERCENT", "CUT")),
            Map.entry("auction_lore_house_fee", List.of("FEE", "FEE_PERCENT")),
            Map.entry("auction_time_format", List.of("DAYS", "HOURS", "MINUTES", "SECONDS")),
            Map.entry("bid_confirm_plot_line", List.of("PLOT")),
            Map.entry("bid_confirm_current_line", List.of("AMOUNT")),
            Map.entry("bid_confirm_charge_line", List.of("AMOUNT")),
            Map.entry("bid_confirm_time_line", List.of("TIME")),
            Map.entry("bid_confirm_cut_line", List.of("CUT", "PERCENT")),
            Map.entry("bid_confirm_fee_line", List.of("FEE", "FEE_PERCENT")),
            // #245 — claim-block exchange command and service
            Map.entry("claimblocks_exchange_bought", List.of("BLOCKS", "AMOUNT", "AVAILABLE")),
            Map.entry("claimblocks_exchange_sold", List.of("BLOCKS", "AMOUNT", "AVAILABLE")),
            Map.entry("claimblocks_exchange_sellable_left", List.of("AMOUNT")),
            Map.entry("claimblocks_exchange_min_buy", List.of("AMOUNT")),
            Map.entry("claimblocks_exchange_max_buy", List.of("AMOUNT")),
            Map.entry("claimblocks_exchange_min_sell", List.of("AMOUNT")),
            Map.entry("claimblocks_exchange_max_sell", List.of("AMOUNT")),
            Map.entry("claimblocks_exchange_cooldown", List.of("SECONDS")),
            Map.entry("claimblocks_exchange_daily_cap", List.of("REMAINING")),
            Map.entry("claimblocks_exchange_insufficient_funds", List.of("AMOUNT")),
            Map.entry("claimblocks_rates_buy", List.of("PRICE")),
            Map.entry("claimblocks_rates_buy_fee", List.of("FEE")),
            Map.entry("claimblocks_rates_sell", List.of("PRICE")),
            Map.entry("claimblocks_rates_sell_fee", List.of("FEE")),
            Map.entry("claimblocks_rates_min", List.of("BUY_MIN", "SELL_MIN")),
            Map.entry("claimblocks_rates_max_trade", List.of("BUY_MAX", "SELL_MAX")),
            Map.entry("claimblocks_rates_daily", List.of("BUY_CAP", "SELL_CAP")),
            Map.entry("claimblocks_rates_bought", List.of("AMOUNT")),
            Map.entry("claimblocks_rates_sold", List.of("AMOUNT")),
            Map.entry("claimblocks_rates_buy_left", List.of("AMOUNT")),
            Map.entry("claimblocks_rates_sell_left", List.of("AMOUNT")),
            Map.entry("claimblocks_rates_cooldown", List.of("SECONDS")),
            Map.entry("claimblocks_rates_sell_lock", List.of("MINUTES")));

    @Test
    void tableAKeysRenderWithNoRawTokenInAnyPack() throws Exception {
        for (String language : LANGUAGES) {
            Map<String, Object> pack = loadLanguage(language);
            for (Map.Entry<String, List<String>> row : TABLE.entrySet()) {
                Object raw = pack.get(row.getKey());
                assertNotNull(raw, language + " missing " + row.getKey());
                String text = String.valueOf(raw);
                for (String var : row.getValue()) {
                    text = text.replace("{" + var + "}", "SAMPLE");
                }
                assertFalse(TOKEN.matcher(text).find(),
                        language + " " + row.getKey() + " leaves a raw token: " + raw);
            }
        }
    }

    @SuppressWarnings("unchecked")
    private Map<String, Object> loadLanguage(String language) throws Exception {
        Map<String, Object> flattened = new HashMap<>();
        Yaml yaml = new Yaml();
        for (String bundle : BUNDLES) {
            Object loaded = yaml.load(Files.readString(LANG_ROOT.resolve(language).resolve(bundle)));
            flatten("", (Map<String, Object>) loaded, flattened);
        }
        return flattened;
    }

    @SuppressWarnings("unchecked")
    private void flatten(String prefix, Map<String, Object> source, Map<String, Object> target) {
        for (Map.Entry<String, Object> entry : source.entrySet()) {
            String key = prefix.isEmpty() ? entry.getKey() : prefix + "." + entry.getKey();
            if (entry.getValue() instanceof Map<?, ?> nested) {
                flatten(key, (Map<String, Object>) nested, target);
            } else {
                target.put(key, entry.getValue());
            }
        }
    }
}
