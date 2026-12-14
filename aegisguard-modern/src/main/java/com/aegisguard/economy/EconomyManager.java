package com.aegisguard.economy;

import com.aegisguard.AegisGuard;
import com.aegisguard.claimblocks.ClaimBlockManager;
import com.aegisguard.util.Log;
import com.aegisguard.util.Safe;
import org.bukkit.Material;
import org.bukkit.OfflinePlayer;
import org.bukkit.Sound;
import org.bukkit.entity.Player;
import org.bukkit.inventory.ItemStack;

import java.lang.reflect.Method;
import java.text.NumberFormat;
import java.util.HashMap;
import java.util.Locale;

/**
 * EconomyManager
 * - Unified currency handling (Vault / EXP / LEVEL / ITEM / CLAIM_BLOCKS)
 * - Adds safe balance helpers so GUIs can display balances reliably (especially Claim Blocks)
 * - Keeps all existing behavior; only adds compatibility + safeguards.
 */
public class EconomyManager {

    private final AegisGuard plugin;
    private final Log log;

    public EconomyManager(AegisGuard plugin) {
        this.plugin = plugin;
        this.log = Log.of(plugin, "Economy");
    }

    /**
     * @param mode {@link ChargeMode#SINK} lets staff with {@code aegis.admin.bypass}
     *        skip the check. {@link ChargeMode#REFUNDABLE} never applies bypass,
     *        because the caller may pay the amount back and a skipped charge
     *        followed by that refund would mint money.
     */
    public boolean has(Player p, double amount, CurrencyType type, ChargeMode mode) {
        // NaN/Infinity must never reach the bypass or provider paths.
        if (p == null || !Double.isFinite(amount)) return false;
        if (mode == ChargeMode.SINK && p.hasPermission("aegis.admin.bypass")) return true;
        if (amount <= 0) return true;
        if (type == null) return false;

        // Normalize amount so fractional values cannot bypass checks.
        final int intCost = toIntCost(amount);
        final long longCost = toLongCost(amount);

        return switch (type) {
            case VAULT -> plugin.vault() != null && plugin.vault().has(p, amount);
            case EXP -> getTotalExperience(p) >= intCost;
            case LEVEL -> p.getLevel() >= intCost;
            case ITEM -> {
                Material mat = (plugin.cfg() != null) ? plugin.cfg().getWorldItemCostType(p.getWorld()) : Material.DIAMOND;
                yield p.getInventory().containsAtLeast(new ItemStack(mat), intCost);
            }
            case CLAIM_BLOCKS -> {
                if (plugin.getClaimBlockManager() == null) yield false;
                yield plugin.getClaimBlockManager().getAvailableBlocks(p.getUniqueId()) >= longCost;
            }
            default -> false;
        };
    }

    /**
     * @param allowBypass {@code true} is {@link ChargeMode#SINK}; {@code false}
     *        is {@link ChargeMode#REFUNDABLE}.
     * @deprecated Call {@link #has(Player, double, CurrencyType, ChargeMode)}.
     */
    @Deprecated(since = "1.4.5")
    public boolean has(Player p, double amount, CurrencyType type, boolean allowBypass) {
        return has(p, amount, type, allowBypass ? ChargeMode.SINK : ChargeMode.REFUNDABLE);
    }

    /**
     * @param mode {@link ChargeMode#SINK} lets staff with {@code aegis.admin.bypass}
     *        skip the charge. Use it only when the money is consumed and never
     *        returned. {@link ChargeMode#REFUNDABLE} never applies bypass: the
     *        caller may refund, and a skipped charge followed by that refund
     *        would mint money.
     */
    public boolean withdraw(Player p, double amount, CurrencyType type, ChargeMode mode) {
        // NaN/Infinity must never reach the bypass or provider paths.
        if (p == null || !Double.isFinite(amount)) return false;
        if (mode == ChargeMode.SINK && p.hasPermission("aegis.admin.bypass")) return true;
        if (amount <= 0) return true;
        if (type == null) return false;

        if (!has(p, amount, type, mode)) return false;

        final int intCost = toIntCost(amount);
        final long longCost = toLongCost(amount);

        // Switch EXPRESSION: guarantees a return for every path (fixes "missing return statement").
        return switch (type) {
            case VAULT -> plugin.vault() != null && plugin.vault().charge(p, amount);

            case EXP -> {
                setTotalExperience(p, getTotalExperience(p) - intCost);
                plugin.effects().playSound(p, Sound.ENTITY_EXPERIENCE_ORB_PICKUP, 1f, 0.5f);
                yield true;
            }

            case LEVEL -> {
                p.setLevel(Math.max(0, p.getLevel() - intCost));
                plugin.effects().playSound(p, Sound.ENTITY_EXPERIENCE_ORB_PICKUP, 1f, 0.5f);
                yield true;
            }

            case ITEM -> {
                Material mat = (plugin.cfg() != null) ? plugin.cfg().getWorldItemCostType(p.getWorld()) : Material.DIAMOND;
                p.getInventory().removeItem(new ItemStack(mat, intCost));
                p.updateInventory();
                plugin.effects().playSound(p, Sound.ENTITY_ITEM_BREAK, 1f, 1f);
                yield true;
            }

            case CLAIM_BLOCKS -> {
                if (plugin.getClaimBlockManager() == null) yield false;
                boolean ok = plugin.getClaimBlockManager().spend(p.getUniqueId(), longCost);
                if (ok) plugin.effects().playSound(p, Sound.BLOCK_AMETHYST_BLOCK_CHIME, 1f, 1.15f);
                yield ok;
            }

            default -> false;
        };
    }

    /**
     * @param allowBypass {@code true} is {@link ChargeMode#SINK}; {@code false}
     *        is {@link ChargeMode#REFUNDABLE}.
     * @deprecated Call {@link #withdraw(Player, double, CurrencyType, ChargeMode)}.
     */
    @Deprecated(since = "1.4.5")
    public boolean withdraw(Player p, double amount, CurrencyType type, boolean allowBypass) {
        return withdraw(p, amount, type, allowBypass ? ChargeMode.SINK : ChargeMode.REFUNDABLE);
    }

    /**
     * Pays {@code amount} of {@code type} and reports whether it landed.
     * Vault returns the provider result ({@code vault != null && vault.deposit}).
     * Other currencies need an online player and return {@code false} when that
     * player is offline or the currency cannot be applied.
     */
    public boolean depositChecked(OfflinePlayer p, double amount, CurrencyType type) {
        if (!payable(p, amount, type)) return false;
        if (type == CurrencyType.VAULT) {
            return plugin.vault() != null && plugin.vault().deposit(p, amount);
        }
        Player online = p.getPlayer();
        if (online == null) return false;
        return applyNonVault(online, amount, type);
    }

    /**
     * Offline-capable deposit. Vault reaches players who are offline. A rejected
     * payout is logged; callers that must keep the money use {@link Payouts#payOrQueue}.
     */
    public void deposit(OfflinePlayer p, double amount, CurrencyType type) {
        if (!payable(p, amount, type)) return;
        if (!depositChecked(p, amount, type)) warnFailedDeposit(p, amount, type);
    }

    public void deposit(Player p, double amount, CurrencyType type) {
        if (!payable(p, amount, type)) return;
        // Non-Vault currencies apply to this player. depositChecked uses
        // getPlayer(), which is null for an offline player, so an XP or item
        // refund held by the caller would otherwise be skipped.
        boolean paid = type == CurrencyType.VAULT
                ? depositChecked(p, amount, type)
                : applyNonVault(p, amount, type);
        if (!paid) warnFailedDeposit(p, amount, type);
    }

    /**
     * Balance helper for GUIs.
     * Returns -1 when balance is not supported/known for that currency.
     */
    public double getBalance(Player p, CurrencyType type) {
        if (p == null || type == null) return -1;

        return switch (type) {
            case CLAIM_BLOCKS -> {
                if (plugin.getClaimBlockManager() == null) yield -1;
                yield plugin.getClaimBlockManager().getAvailableBlocks(p.getUniqueId());
            }
            case VAULT -> tryVaultBalance(p);
            case EXP -> getTotalExperience(p);
            case LEVEL -> p.getLevel();
            case ITEM -> {
                Material mat = (plugin.cfg() != null) ? plugin.cfg().getWorldItemCostType(p.getWorld()) : Material.DIAMOND;
                yield countItem(p, mat);
            }
            default -> -1;
        };
    }

    /**
     * Alias for older/reflection-based callers.
     */
    public double balance(Player p, CurrencyType type) {
        return getBalance(p, type);
    }

    /**
     * Vault-money text for player-facing messages (#231): the provider's
     * formatting when Vault is present, otherwise a plain number that never
     * renders in scientific notation. Prefer this over {@code String.valueOf}
     * anywhere a double money amount reaches a message or log.
     */
    public String formatMoney(double amount) {
        return format(amount, CurrencyType.VAULT);
    }

    /**
     * Locale-neutral plain money text with no scientific notation and no
     * grouping separators — the shared fallback when no provider formats.
     */
    public static String formatPlain(double amount) {
        if (!Double.isFinite(amount)) return String.valueOf(amount);
        NumberFormat format = NumberFormat.getNumberInstance(Locale.ROOT);
        format.setGroupingUsed(false);
        format.setMinimumFractionDigits(0);
        format.setMaximumFractionDigits(2);
        return format.format(amount);
    }

    public String format(double amount, CurrencyType type) {
        if (type == null) return formatPlain(amount);

        return switch (type) {
            case VAULT -> {
                String formatted = plugin.vault() != null ? plugin.vault().format(amount) : null;
                yield formatted == null || formatted.isBlank() ? formatPlain(amount) : formatted;
            }
            case EXP -> toIntAmount(amount) + " XP";
            case LEVEL -> toIntAmount(amount) + " Levels";
            case ITEM -> {
                Material mat = (plugin.cfg() != null)
                        ? plugin.cfg().getWorldItemCostType(null)
                        : Material.DIAMOND;

                long amt = toLongAmount(amount);
                String name = mat.name().toLowerCase().replace("_", " ");
                name = capitalizeWords(name);
                if (amt != 1) name += "s";
                yield amt + " " + name;
            }
            case CLAIM_BLOCKS -> toLongAmount(amount) + " Claim Blocks";
            default -> formatPlain(amount);
        };
    }

    // =========================================================================
    // ✅ NEW (v1.2.5): Exchange Helpers (Vault <-> ClaimBlocks)
    // =========================================================================

    /**
     * Returns true if the configured external money backend is actually available.
     * This now includes direct Coffers hookups in addition to Vault-backed providers.
     */
    public boolean isVaultReady() {
        if (plugin.cfg() != null) {
            boolean useVault = plugin.cfg().raw().getBoolean("economy.use_vault", true);
            boolean vaultEnabled = plugin.cfg().raw().getBoolean("economy.vault.enabled", true);
            if (!useVault || !vaultEnabled) return false;
        }
        return plugin.vault() != null && plugin.vault().isEnabled();
    }

    /**
     * Alias for isVaultReady() - used by commands and other callers expecting this method name.
     * Returns true if Vault economy is enabled and available.
     */
    public boolean isVaultEnabled() {
        return isVaultReady();
    }

    /**
     * Check if a player can afford a sink charge. Staff with {@code aegis.admin.bypass}
     * count as able to pay, matching the historical 3-argument {@code has}.
     * Refundable flows must call {@link #has(Player, double, CurrencyType, ChargeMode)}
     * with {@link ChargeMode#REFUNDABLE}.
     *
     * @param player       The player to check
     * @param amount       The amount required
     * @param currencyType The type of currency
     * @return true if the player can afford the amount
     */
    public boolean canAfford(Player player, double amount, CurrencyType currencyType) {
        return has(player, amount, currencyType, ChargeMode.SINK);
    }

    public boolean hasVaultMoney(Player p, double amount) {
        if (p == null || !Double.isFinite(amount)) return false;
        if (amount <= 0) return true;
        return isVaultReady() && plugin.vault().has(p, amount);
    }

    public boolean withdrawVaultMoney(Player p, double amount) {
        if (p == null || !Double.isFinite(amount)) return false;
        if (amount <= 0) return true;
        return isVaultReady() && plugin.vault().charge(p, amount);
    }

    public void depositVaultMoney(Player p, double amount) {
        if (!payable(p, amount, CurrencyType.VAULT)) return;
        if (!isVaultReady() || !depositChecked(p, amount, CurrencyType.VAULT)) {
            warnFailedDeposit(p, amount, CurrencyType.VAULT);
        }
    }

    /**
     * Add ClaimBlocks that were purchased via the exchange.
     * This records EXCHANGE lots so sell-lock (EXCHANGE_PURCHASED_ONLY) works properly.
     */
    public void grantClaimBlocksFromExchange(Player p, long blocks) {
        if (p == null) return;
        if (blocks <= 0) return;

        if (plugin.getClaimBlockManager() != null) {
            plugin.getClaimBlockManager().addBoughtFromExchange(p.getUniqueId(), blocks);
        }
    }

    /**
     * Withdraw ClaimBlocks for an exchange SELL operation (sell-lock aware).
     * Use this instead of withdraw(...CLAIM_BLOCKS...) for exchange selling.
     */
    public ClaimBlockManager.SaleWithdrawResult withdrawClaimBlocksForExchangeSell(Player p, long blocks, ClaimBlockManager.SellLockConfig lock) {
        if (p == null) return ClaimBlockManager.SaleWithdrawResult.fail("invalid_player", blocks, 0, 0);
        if (blocks <= 0) return ClaimBlockManager.SaleWithdrawResult.ok(blocks, 0, 0, 0);

        if (plugin.getClaimBlockManager() == null) {
            return ClaimBlockManager.SaleWithdrawResult.fail("claimblocks_unavailable", blocks, 0, 0);
        }

        boolean bypass = p.hasPermission("aegisguard.claimblocks.selllock.bypass");
        return plugin.getClaimBlockManager().withdrawForExchangeSell(p.getUniqueId(), blocks, lock, bypass);
    }

    // ----------------------------
    // Internals
    // ----------------------------

    private static boolean payable(OfflinePlayer p, double amount, CurrencyType type) {
        return p != null && type != null && amount > 0.0D && Double.isFinite(amount);
    }

    /** Non-Vault currencies. {@code false} only when the payout cannot be applied. */
    private boolean applyNonVault(Player p, double amount, CurrencyType type) {
        final int intAmt = toIntAmount(amount);
        final long longAmt = toLongAmount(amount);
        return switch (type) {
            case EXP -> {
                if (intAmt > 0) p.giveExp(intAmt);
                yield true;
            }
            case LEVEL -> {
                if (intAmt > 0) p.giveExpLevels(intAmt);
                yield true;
            }
            case ITEM -> {
                Material mat = (plugin.cfg() != null) ? plugin.cfg().getWorldItemCostType(p.getWorld()) : Material.DIAMOND;
                int stackAmt = Math.max(1, (int) Math.min(Integer.MAX_VALUE, longAmt));
                HashMap<Integer, ItemStack> left = p.getInventory().addItem(new ItemStack(mat, stackAmt));
                for (ItemStack drop : left.values()) {
                    p.getWorld().dropItemNaturally(p.getLocation(), drop);
                }
                yield true;
            }
            case CLAIM_BLOCKS -> {
                // Existing behavior: this refunds spent blocks (upgrades).
                if (plugin.getClaimBlockManager() == null) yield false;
                plugin.getClaimBlockManager().refund(p.getUniqueId(), longAmt);
                yield true;
            }
            case VAULT -> false;
        };
    }

    private void warnFailedDeposit(OfflinePlayer p, double amount, CurrencyType type) {
        String who = p == null || p.getUniqueId() == null ? "unknown" : p.getUniqueId().toString();
        log.warn("log_economy_deposit_failed",
                "Deposit failed: {AMOUNT} {TYPE} to {PLAYER} was rejected by the provider and was not delivered.",
                "AMOUNT", formatPlain(amount), "TYPE", String.valueOf(type), "PLAYER", who);
    }

    /** Costs should never be fractional; round UP to prevent paying 0 for 0.1, etc. */
    private int toIntCost(double amount) {
        return (int) Math.max(0, Math.ceil(amount));
    }

    private long toLongCost(double amount) {
        return (long) Math.max(0L, Math.ceil(amount));
    }

    /** For display/deposit, use normal rounding (more intuitive). */
    private int toIntAmount(double amount) {
        return (int) Math.max(0, Math.round(amount));
    }

    private long toLongAmount(double amount) {
        return Math.max(0L, Math.round(amount));
    }

    private int countItem(Player p, Material mat) {
        if (p == null || mat == null) return 0;
        int total = 0;
        for (ItemStack it : p.getInventory().getContents()) {
            if (it != null && it.getType() == mat) total += it.getAmount();
        }
        return total;
    }

    private double tryVaultBalance(Player p) {
        if (plugin.vault() == null) return -1;

        Object v = plugin.vault();

        // Try common wrapper methods without hard-linking to a specific API.
        for (String methodName : new String[]{"balance", "getBalance", "getPlayerBalance"}) {
            try {
                Method m = v.getClass().getMethod(methodName, Player.class);
                Object out = m.invoke(v, p);
                return asDouble(out);
            } catch (Exception | LinkageError e) {
                Safe.note("EconomyManager.balance", e);
            }
        }
        return -1;
    }

    private double asDouble(Object o) {
        if (o == null) return -1;
        if (o instanceof Number n) return n.doubleValue();
        try { return Double.parseDouble(String.valueOf(o)); } catch (Exception | LinkageError e) { Safe.note("EconomyManager.asDouble", e); }
        return -1;
    }

    private String capitalizeWords(String s) {
        if (s == null || s.isBlank()) return s;
        char[] chars = s.toCharArray();
        boolean found = false;

        for (int i = 0; i < chars.length; i++) {
            if (!found && Character.isLetter(chars[i])) {
                chars[i] = Character.toUpperCase(chars[i]);
                found = true;
            } else if (Character.isWhitespace(chars[i]) || chars[i] == '.' || chars[i] == '\'') {
                found = false;
            }
        }
        return String.valueOf(chars);
    }

    private int getTotalExperience(Player player) {
        int level = player.getLevel();
        int experience;

        if (level >= 0 && level <= 15) {
            experience = (int) Math.ceil(Math.pow(level, 2) + 6 * level);
        } else if (level <= 30) {
            experience = (int) Math.ceil((2.5 * Math.pow(level, 2) - 40.5 * level + 360));
        } else {
            experience = (int) Math.ceil(((4.5 * Math.pow(level, 2) - 162.5 * level + 2220)));
        }

        return experience + Math.round(player.getExp() * player.getExpToLevel());
    }

    private void setTotalExperience(Player player, int amount) {
        amount = Math.max(0, amount);
        player.setExp(0);
        player.setLevel(0);
        player.setTotalExperience(0);
        player.giveExp(amount);
    }
}
