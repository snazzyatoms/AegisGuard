package com.aegisguard.protection;

import com.aegisguard.AegisGuard;
import com.aegisguard.data.Plot;
import com.aegisguard.guidance.DenialGuidance;
import com.aegisguard.hooks.protection.HookAction;
import org.bukkit.Material;
import org.bukkit.block.Block;
import org.bukkit.block.BlockFace;
import org.bukkit.block.BlockState;
import org.bukkit.block.data.Levelled;
import org.bukkit.block.data.Waterlogged;
import org.bukkit.block.data.type.PointedDripstone;
import org.bukkit.Location;
import org.bukkit.entity.ArmorStand;
import org.bukkit.entity.Entity;
import org.bukkit.entity.FallingBlock;
import org.bukkit.entity.Hanging;
import org.bukkit.entity.ItemFrame;
import org.bukkit.entity.Player;
import org.bukkit.entity.Projectile;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.block.BlockBreakEvent;
import org.bukkit.event.block.BlockBurnEvent;
import org.bukkit.event.block.BlockDispenseEvent;
import org.bukkit.event.block.BlockExplodeEvent;
import org.bukkit.event.block.BlockFromToEvent;
import org.bukkit.event.block.BlockIgniteEvent;
import org.bukkit.event.block.BlockPistonExtendEvent;
import org.bukkit.event.block.BlockPistonRetractEvent;
import org.bukkit.event.block.BlockPlaceEvent;
import org.bukkit.event.block.BlockSpreadEvent;
import org.bukkit.event.entity.EntityBreakDoorEvent;
import org.bukkit.event.entity.EntityChangeBlockEvent;
import org.bukkit.event.entity.EntityExplodeEvent;
import org.bukkit.event.entity.EntityDamageByEntityEvent;
import org.bukkit.event.entity.EntityDamageEvent;
import org.bukkit.event.entity.EntityInteractEvent;
import org.bukkit.event.entity.ProjectileHitEvent;
import org.bukkit.event.block.BlockMultiPlaceEvent;
import org.bukkit.event.block.BlockShearEntityEvent;
import org.bukkit.event.block.CauldronLevelChangeEvent;
import org.bukkit.event.block.EntityBlockFormEvent;
import org.bukkit.event.block.SpongeAbsorbEvent;
import org.bukkit.event.block.BlockFertilizeEvent;
import org.bukkit.event.world.PortalCreateEvent;
import org.bukkit.event.world.StructureGrowEvent;
import org.bukkit.event.hanging.HangingBreakEvent;
import org.bukkit.event.hanging.HangingBreakByEntityEvent;
import org.bukkit.event.hanging.HangingPlaceEvent;
import org.bukkit.event.player.PlayerBucketEmptyEvent;
import org.bukkit.event.player.PlayerBucketFillEvent;
import org.bukkit.event.player.PlayerArmorStandManipulateEvent;
import org.bukkit.event.player.PlayerInteractEvent;
import org.bukkit.event.block.Action;
import org.bukkit.inventory.InventoryHolder;
import org.bukkit.inventory.ItemStack;
import org.bukkit.event.player.PlayerInteractEntityEvent;
import org.bukkit.event.vehicle.VehicleDamageEvent;
import org.bukkit.event.vehicle.VehicleDestroyEvent;

import java.util.Iterator;

public class BlockProtectionListener implements Listener {

    private final AegisGuard plugin;

    public BlockProtectionListener(AegisGuard plugin) {
        this.plugin = plugin;
    }

    @EventHandler(ignoreCancelled = true)
    public void onBlockBreak(BlockBreakEvent e) {
        Plot plot = plugin.store().getPlotAt(e.getBlock().getLocation());
        if (plot == null) return;

        if (plugin.isBypassing(e.getPlayer())) return;
        if (plugin.protectionHooks() != null
                && plugin.protectionHooks().shouldBypass(e.getBlock().getLocation(), e.getPlayer(), HookAction.BLOCK_BREAK)) {
            return;
        }

        if (!plot.canBuildAt(e.getPlayer(), e.getBlock().getLocation(), plugin, "BLOCK_BREAK")) {
            e.setCancelled(true);
            DenialGuidance.send(plugin, e.getPlayer(), plot, "BLOCK_BREAK", "cannot_break");
            plugin.effects().playError(e.getPlayer());
        }
    }

    @EventHandler(ignoreCancelled = true)
    public void onBlockPlace(BlockPlaceEvent e) {
        Plot plot = plugin.store().getPlotAt(e.getBlock().getLocation());
        if (plot == null) return;

        if (plugin.isBypassing(e.getPlayer())) return;
        if (plugin.protectionHooks() != null
                && plugin.protectionHooks().shouldBypass(e.getBlock().getLocation(), e.getPlayer(), HookAction.BLOCK_PLACE)) {
            return;
        }

        if (!plot.canBuildAt(e.getPlayer(), e.getBlock().getLocation(), plugin, "BLOCK_PLACE")) {
            e.setCancelled(true);
            DenialGuidance.send(plugin, e.getPlayer(), plot, "BLOCK_PLACE", "cannot_place");
            plugin.effects().playError(e.getPlayer());
        }
    }

    /**
     * Block liquid/dragon-egg flow across claim borders when the player-facing liquid-flow ward
     * is protected on either side (defaults ON). Server config {@code protections.liquid_flow}
     * remains a master kill-switch.
     */
    @EventHandler(ignoreCancelled = true, priority = EventPriority.HIGH)
    public void onBlockFromTo(BlockFromToEvent e) {
        if (!plugin.cfg().liquidFlowProtection()) return;
        Block from = e.getBlock();
        Block to = e.getToBlock();
        if (from == null || to == null) return;
        Plot fromPlot = plugin.store().getPlotAt(from.getLocation());
        Plot toPlot = plugin.store().getPlotAt(to.getLocation());
        if (fromPlot == null && toPlot == null) return;
        if (fromPlot != null && toPlot != null && fromPlot.getPlotId().equals(toPlot.getPlotId())) return;

        boolean protectFrom = fromPlot != null && plugin.protection().isFlagEnabled(fromPlot, "liquid-flow");
        boolean protectTo = toPlot != null && plugin.protection().isFlagEnabled(toPlot, "liquid-flow");
        // Existing installs without the plot key still default protected via isFlagEnabled.
        if (protectFrom || protectTo) {
            e.setCancelled(true);
        }
    }

    /**
     * Block dispensers moving liquid across claim borders. Filled buckets place a source
     * block; empty buckets scoop a source (or waterlogged block) directly on this event.
     * {@code BlockFromToEvent} only sees fluid that
     * spreads after the source lands. Same-claim dispensers keep working. Governed by the
     * liquid-flow ward and the {@code protections.liquid_flow} master switch.
     */
    @EventHandler(ignoreCancelled = true, priority = EventPriority.HIGH)
    public void onBlockDispense(BlockDispenseEvent e) {
        if (!plugin.cfg().liquidFlowProtection()) return;

        ItemStack item = e.getItem();
        if (item == null) return;
        Material type = item.getType();
        boolean placing = isLiquidBucket(type);
        boolean draining = type == Material.BUCKET;
        if (!placing && !draining) return;

        Block dispenser = e.getBlock();
        if (!(dispenser.getBlockData() instanceof org.bukkit.block.data.Directional directional)) return;
        Block target = dispenser.getRelative(directional.getFacing());
        if (draining && !isDrainableFluid(target)) return;

        if (cancelsInboundLiquid(dispenser, target, "liquid-flow")) {
            e.setCancelled(true);
        }
    }

    /**
     * Faces used to find a dispenser aimed at a cauldron. An empty-bucket drain is not
     * detected this way: that pickup is a {@code BlockDispenseEvent} for {@code BUCKET}.
     */
    private static final BlockFace[] DRAIN_FACES = {
            BlockFace.NORTH, BlockFace.SOUTH, BlockFace.EAST, BlockFace.WEST,
            BlockFace.UP, BlockFace.DOWN
    };

    /** Vanilla {@code PointedDripstoneBlock#getDripPos} searches this many steps upward. */
    private static final int DRIPSTONE_SEARCH_RANGE = 11;

    private boolean isLiquidBucket(Material type) {
        return switch (type) {
            case WATER_BUCKET, LAVA_BUCKET, POWDER_SNOW_BUCKET, COD_BUCKET, SALMON_BUCKET,
                    PUFFERFISH_BUCKET, TROPICAL_FISH_BUCKET, AXOLOTL_BUCKET, TADPOLE_BUCKET -> true;
            default -> false;
        };
    }

    @EventHandler(ignoreCancelled = true, priority = EventPriority.HIGH)
    public void onInteract(PlayerInteractEvent e) {
        Block clicked = e.getClickedBlock();
        if (clicked == null) return;

        Plot plot = plugin.store().getPlotAt(clicked.getLocation());
        if (plot == null) return;

        Player player = e.getPlayer();
        if (plugin.isBypassing(player)) return;

        if (e.getAction() == Action.PHYSICAL && clicked.getType() == Material.FARMLAND) {
            if (plugin.protection().isFlagEnabled(plot, "farm")
                    && !plot.canInteractAt(player, clicked.getLocation(), plugin, "FARM")) {
                e.setCancelled(true);
                DenialGuidance.send(plugin, player, plot, "FARM", "cannot_interact");
                plugin.effects().playError(player);
            }
            return;
        }

        if (e.getAction() != Action.RIGHT_CLICK_BLOCK) return;

        if (plugin.protectionHooks() != null
                && plugin.protectionHooks().shouldBypass(clicked.getLocation(), player, HookAction.CONTAINER_INTERACT)) {
            return;
        }

        if (isContainer(clicked) && plugin.protection().isFlagEnabled(plot, "containers")
                && !plot.canInteractAt(player, clicked.getLocation(), plugin, "CONTAINERS")) {
            e.setCancelled(true);
            DenialGuidance.send(plugin, player, plot, "CONTAINERS", "cannot_interact");
            plugin.effects().playError(player);
        }
    }

    @EventHandler(ignoreCancelled = true, priority = EventPriority.HIGH)
    public void onItemFrameInteract(PlayerInteractEntityEvent e) {
        Entity clicked = e.getRightClicked();
        if (!(clicked instanceof ItemFrame)) return;

        Player player = e.getPlayer();
        Plot plot = plugin.store().getPlotAt(clicked.getLocation());
        if (plot == null || plugin.isBypassing(player)) return;

        if (plugin.protectionHooks() != null
                && plugin.protectionHooks().shouldBypass(clicked.getLocation(), player, HookAction.OTHER)) {
            return;
        }

        if (plugin.protection().isFlagEnabled(plot, "decor")
                && !canUseDecorativeEntity(plot, player, clicked.getLocation())) {
            e.setCancelled(true);
            denyInteract(player, plot);
        }
    }

    /**
     * Chest minecarts, hopper minecarts, and chest boats are not container
     * blocks, so right-clicking them bypassed the block-level containers check
     * and let visitors empty them inside a claim.
     */
    @EventHandler(ignoreCancelled = true, priority = EventPriority.HIGH)
    public void onStorageVehicleInteract(PlayerInteractEntityEvent e) {
        Entity clicked = e.getRightClicked();
        ProtectedEntities.Category category = ProtectedEntities.classify(clicked.getType());
        if (category != ProtectedEntities.Category.CONTAINER_VEHICLE) return;

        Player player = e.getPlayer();
        Plot plot = plugin.store().getPlotAt(clicked.getLocation());
        if (plot == null || plugin.isBypassing(player)) return;

        if (plugin.protectionHooks() != null
                && plugin.protectionHooks().shouldBypass(clicked.getLocation(), player, HookAction.CONTAINER_INTERACT)) {
            return;
        }

        if (plugin.protection().isFlagEnabled(plot, "containers")
                && !plot.canInteractAt(player, clicked.getLocation(), plugin, category.permission())) {
            e.setCancelled(true);
            DenialGuidance.send(plugin, player, plot, "CONTAINERS", "cannot_interact");
            plugin.effects().playError(player);
        }
    }

    @EventHandler(ignoreCancelled = true, priority = EventPriority.HIGH)
    public void onArmorStandManipulate(PlayerArmorStandManipulateEvent e) {
        Player player = e.getPlayer();
        ArmorStand stand = e.getRightClicked();

        Plot plot = plugin.store().getPlotAt(stand.getLocation());
        if (plot == null || plugin.isBypassing(player)) return;

        if (plugin.protectionHooks() != null
                && plugin.protectionHooks().shouldBypass(stand.getLocation(), player, HookAction.OTHER)) {
            return;
        }

        if (plugin.protection().isFlagEnabled(plot, "decor")
                && !canUseDecorativeEntity(plot, player, stand.getLocation())) {
            e.setCancelled(true);
            denyInteract(player, plot);
        }
    }

    @EventHandler(ignoreCancelled = true, priority = EventPriority.HIGH)
    public void onBucketEmpty(PlayerBucketEmptyEvent e) {
        Plot plot = plugin.store().getPlotAt(e.getBlockClicked().getRelative(e.getBlockFace()).getLocation());
        if (plot == null || plugin.isBypassing(e.getPlayer())) return;
        if (!plot.canBuildAt(e.getPlayer(), e.getBlockClicked().getRelative(e.getBlockFace()).getLocation(), plugin, "BLOCK_PLACE")) {
            e.setCancelled(true);
            DenialGuidance.send(plugin, e.getPlayer(), plot, "BLOCK_PLACE", "cannot_place");
            plugin.effects().playError(e.getPlayer());
        }
    }

    @EventHandler(ignoreCancelled = true, priority = EventPriority.HIGH)
    public void onBucketFill(PlayerBucketFillEvent e) {
        Plot plot = plugin.store().getPlotAt(e.getBlockClicked().getLocation());
        if (plot == null || plugin.isBypassing(e.getPlayer())) return;
        if (!plot.canBuildAt(e.getPlayer(), e.getBlockClicked().getLocation(), plugin, "BLOCK_BREAK")) {
            e.setCancelled(true);
            DenialGuidance.send(plugin, e.getPlayer(), plot, "BLOCK_BREAK", "cannot_break");
            plugin.effects().playError(e.getPlayer());
        }
    }

    @EventHandler(ignoreCancelled = true, priority = EventPriority.HIGH)
    public void onEntityExplode(EntityExplodeEvent e) {
        filterExplodedBlocks(e.blockList().iterator(), "tnt-damage");
    }

    @EventHandler(ignoreCancelled = true, priority = EventPriority.HIGH)
    public void onBlockExplode(BlockExplodeEvent e) {
        filterExplodedBlocks(e.blockList().iterator(), "tnt-damage");
    }

    @EventHandler(ignoreCancelled = true, priority = EventPriority.HIGH)
    public void onBlockIgnite(BlockIgniteEvent e) {
        Plot plot = plugin.store().getPlotAt(e.getBlock().getLocation());
        if (plot == null) return;
        if (!plugin.protection().isFlagEnabled(plot, "fire-spread")) return;

        Player player = ignitingPlayer(e);
        switch (ClaimBorderWards.fireSpreadIgnite(e.getCause(), player != null)) {
            case ALLOW -> {
                // Lightning stays with the storm ward.
            }
            case CANCEL -> e.setCancelled(true);
            case BUILD_CHECK -> {
                if (player == null) {
                    e.setCancelled(true);
                    return;
                }
                if (plugin.isBypassing(player)) return;
                if (plugin.protectionHooks() != null
                        && plugin.protectionHooks().shouldBypass(
                                e.getBlock().getLocation(), player, HookAction.BLOCK_PLACE)) {
                    return;
                }
                if (!plot.canBuildAt(player, e.getBlock().getLocation(), plugin, "BLOCK_PLACE")) {
                    e.setCancelled(true);
                    DenialGuidance.send(plugin, player, plot, "BLOCK_PLACE", "cannot_place");
                    plugin.effects().playError(player);
                }
            }
        }
    }

    @EventHandler(ignoreCancelled = true, priority = EventPriority.HIGH)
    public void onBlockSpread(BlockSpreadEvent e) {
        Plot plot = plugin.store().getPlotAt(e.getBlock().getLocation());
        if (plot == null) return;
        if (ClaimBorderWards.isSpreadingFire(e.getSource().getType())) {
            if (plugin.protection().isFlagEnabled(plot, "fire-spread")) {
                e.setCancelled(true);
            }
            return;
        }
        // Sculk charges spreading in from outside or a neighbouring claim convert
        // the owner's blocks; same-plot sculk (owner-built farms) keeps working.
        Plot sourcePlot = plugin.store().getPlotAt(e.getSource().getLocation());
        if (ClaimBorderWards.cancelsSpread(
                e.getNewState().getType(),
                plotId(sourcePlot),
                plotId(plot),
                plugin.protection().isFlagEnabled(plot, "mob-griefing"))) {
            e.setCancelled(true);
        }
    }

    @EventHandler(ignoreCancelled = true, priority = EventPriority.HIGH)
    public void onBlockBurn(BlockBurnEvent e) {
        Plot plot = plugin.store().getPlotAt(e.getBlock().getLocation());
        if (plot == null) return;
        if (plugin.protection().isFlagEnabled(plot, "fire-spread")) {
            e.setCancelled(true);
        }
    }

    @EventHandler(ignoreCancelled = true, priority = EventPriority.HIGH)
    public void onPistonExtend(BlockPistonExtendEvent e) {
        if (shouldCancelPiston(e.getBlock(), e.getDirection(), e.getBlocks(), true)) {
            e.setCancelled(true);
        }
    }

    @EventHandler(ignoreCancelled = true, priority = EventPriority.HIGH)
    public void onPistonRetract(BlockPistonRetractEvent e) {
        if (shouldCancelPiston(e.getBlock(), e.getDirection(), e.getBlocks(), false)) {
            e.setCancelled(true);
        }
    }

    /**
     * Vanilla mob-griefing ward (mirrors the gamerule players know): endermen stealing/placing
     * blocks, sheep grazing, snow golem trails, ravagers trampling crops, silverfish infesting,
     * the wither eating blocks, and falling sand/gravel/anvils landing inside claims all route
     * through EntityChangeBlockEvent. Player-attributed changes get a normal build check instead.
     */
    @EventHandler(ignoreCancelled = true, priority = EventPriority.HIGH)
    public void onEntityChangeBlock(EntityChangeBlockEvent e) {
        Plot plot = plugin.store().getPlotAt(e.getBlock().getLocation());
        if (plot == null) return;

        // Projectiles (arrows breaking pots/chorus/dripstone, flaming arrows lighting
        // TNT/campfires/candles) are judged by their shooter, not as mob griefing (#217).
        Player player = resolvePlayer(e.getEntity());
        if (player != null) {
            if (plugin.isBypassing(player)) return;
            if (plugin.protectionHooks() != null
                    && plugin.protectionHooks().shouldBypass(
                            e.getBlock().getLocation(), player, HookAction.BLOCK_BREAK)) {
                return;
            }
            if (!plot.canBuildAt(player, e.getBlock().getLocation(), plugin, "BLOCK_BREAK")) {
                e.setCancelled(true);
                if (player.isOnline()) {
                    DenialGuidance.send(plugin, player, plot, "BLOCK_BREAK", "cannot_break");
                    plugin.effects().playError(player);
                }
            }
            return;
        }

        if (plugin.protection().isFlagEnabled(plot, "mob-griefing")) {
            boolean samePlotFall = false;
            if (e.getEntity() instanceof FallingBlock falling) {
                Location origin = fallingOrigin(falling);
                Plot originPlot = origin == null ? null : plugin.store().getPlotAt(origin);
                samePlotFall = originPlot != null && originPlot.getPlotId().equals(plot.getPlotId());
            }
            boolean farmAllowed = plugin.protection().allowsFarmMobs(plot);
            if (ClaimBorderWards.mobChange(e.getEntity().getType(), samePlotFall, farmAllowed)
                    == ClaimBorderWards.MobChangeRuling.CANCEL) {
                e.setCancelled(true);
            }
        }
    }

    /**
     * {@code FallingBlock.getOrigin()} is Paper API; on runtimes without it the
     * entity's spawn point is unknowable, so the listener treats the fall as
     * border-crossing and the ward keeps cancelling it.
     */
    private static Location fallingOrigin(FallingBlock falling) {
        try {
            return falling.getOrigin();
        } catch (LinkageError noPaperApi) {
            return null;
        }
    }

    /** Frost Walker / snow-golem trails forming blocks inside claims. */
    @EventHandler(ignoreCancelled = true, priority = EventPriority.HIGH)
    public void onEntityBlockForm(EntityBlockFormEvent e) {
        Plot plot = plugin.store().getPlotAt(e.getBlock().getLocation());
        if (plot == null) return;

        Player player = resolvePlayer(e.getEntity());
        if (player != null) {
            if (plugin.isBypassing(player)) return;
            if (plugin.protectionHooks() != null
                    && plugin.protectionHooks().shouldBypass(
                            e.getBlock().getLocation(), player, HookAction.BLOCK_PLACE)) {
                return;
            }
            if (!plot.canBuildAt(player, e.getBlock().getLocation(), plugin, "BLOCK_PLACE")) {
                e.setCancelled(true);
                if (player.isOnline()) {
                    DenialGuidance.send(plugin, player, plot, "BLOCK_PLACE", "cannot_place");
                    plugin.effects().playError(player);
                }
            }
            return;
        }

        if (plugin.protection().isFlagEnabled(plot, "mob-griefing")) {
            e.setCancelled(true);
        }
    }

    /** Zombies breaking claim doors. */
    @EventHandler(ignoreCancelled = true, priority = EventPriority.HIGH)
    public void onEntityBreakDoor(EntityBreakDoorEvent e) {
        Plot plot = plugin.store().getPlotAt(e.getBlock().getLocation());
        if (plot == null) return;
        if (plugin.protection().isFlagEnabled(plot, "mob-griefing")) {
            e.setCancelled(true);
        }
    }

    /** Mobs trampling turtle eggs / farmland inside claims. */
    @EventHandler(ignoreCancelled = true, priority = EventPriority.HIGH)
    public void onEntityTrample(EntityInteractEvent e) {
        Block block = e.getBlock();
        if (block == null) return;
        Material type = block.getType();
        if (type != Material.TURTLE_EGG && type != Material.FARMLAND) return;

        Plot plot = plugin.store().getPlotAt(block.getLocation());
        if (plot == null) return;
        if (plugin.protection().isFlagEnabled(plot, "mob-griefing")) {
            e.setCancelled(true);
        }
    }

    /**
     * Sponge placed outside a claim can drain water inside it (absorb radius crosses borders).
     * Filter absorbed blocks the same way explosions are filtered: same-claim sponges work.
     */
    @EventHandler(ignoreCancelled = true, priority = EventPriority.HIGH)
    public void onSpongeAbsorb(SpongeAbsorbEvent e) {
        Plot spongePlot = plugin.store().getPlotAt(e.getBlock().getLocation());
        e.getBlocks().removeIf(state -> {
            Plot target = plugin.store().getPlotAt(state.getLocation());
            if (target == null) return false;
            if (spongePlot != null && spongePlot.getPlotId().equals(target.getPlotId())) return false;
            return plugin.protection().isFlagEnabled(target, "liquid-flow");
        });
    }

    /**
     * Bonemeal (and dispenser bonemeal) converting/spreading blocks into claims. Player use gets
     * a per-block build check; source-less (dispenser) fertilization is blocked cross-claim via
     * the mob-griefing ward.
     */
    @EventHandler(ignoreCancelled = true, priority = EventPriority.HIGH)
    public void onBlockFertilize(BlockFertilizeEvent e) {
        Block source = e.getBlock();
        Player player = e.getPlayer();
        Plot sourcePlot = plugin.store().getPlotAt(source.getLocation());

        boolean[] denied = {false};
        e.getBlocks().removeIf(state -> {
            Plot target = plugin.store().getPlotAt(state.getLocation());
            if (target == null) return false;
            if (sourcePlot != null && sourcePlot.getPlotId().equals(target.getPlotId())) return false;

            if (player != null) {
                if (plugin.isBypassing(player)) return false;
                if (!target.canBuildAt(player, state.getLocation(), plugin, "BLOCK_PLACE")) {
                    denied[0] = true;
                    return true;
                }
                return false;
            }
            return plugin.protection().isFlagEnabled(target, "mob-griefing");
        });

        if (denied[0] && player != null) {
            Plot sourcePlotFinal = sourcePlot;
            if (sourcePlotFinal == null) {
                // Any remaining target plot is fine for the guidance context.
                sourcePlotFinal = e.getBlocks().stream()
                        .map(s -> plugin.store().getPlotAt(s.getLocation()))
                        .filter(java.util.Objects::nonNull).findFirst().orElse(null);
            }
            if (sourcePlotFinal != null) {
                DenialGuidance.send(plugin, player, sourcePlotFinal, "BLOCK_PLACE", "cannot_place");
                plugin.effects().playError(player);
            }
        }
    }

    /**
     * Projectiles that hit redstone-triggerable blocks (targets, wooden buttons, pressure
     * plates) fire no interact event, so the redstone ward never ran — an arrow shot into a
     * claim could trip mechanisms. Player shots reuse the interact check; source-less shots
     * (dispensers) are blocked under the ward.
     */
    @EventHandler(ignoreCancelled = true, priority = EventPriority.HIGH)
    public void onProjectileBlockHit(ProjectileHitEvent e) {
        Block hit = e.getHitBlock();
        if (hit == null) return;
        if (!isProjectileTriggerable(hit.getType())) return;

        Plot plot = plugin.store().getPlotAt(hit.getLocation());
        if (plot == null) return;
        if (!plugin.protection().isFlagEnabled(plot, "redstone")) return;

        Player shooter = null;
        if (e.getEntity() instanceof Projectile proj
                && proj.getShooter() instanceof Player p) {
            shooter = p;
        }

        if (shooter == null) {
            e.setCancelled(true);
            return;
        }
        if (plugin.isBypassing(shooter)) return;
        if (plugin.protectionHooks() != null
                && plugin.protectionHooks().shouldBypass(hit.getLocation(), shooter, HookAction.REDSTONE_INTERACT)) {
            return;
        }

        if (!plot.canUseWard(shooter, hit.getLocation(), plugin, "REDSTONE")) {
            e.setCancelled(true);
            DenialGuidance.send(plugin, shooter, plot, "REDSTONE", "cannot_interact");
            plugin.effects().playError(shooter);
        }
    }

    private boolean isProjectileTriggerable(Material type) {
        String name = type.name();
        return type == Material.TARGET
                || name.endsWith("_BUTTON")
                || name.endsWith("_PRESSURE_PLATE");
    }

    /**
     * Portal creation (nether ignition, world-gen exit portals) filters created blocks that
     * would land inside claims the creator cannot build in — keeps portals from punching
     * portal blocks or frames through a protected border.
     */
    @EventHandler(ignoreCancelled = true, priority = EventPriority.HIGH)
    public void onPortalCreate(PortalCreateEvent e) {
        Player creator = e.getEntity() instanceof Player p ? p : null;
        boolean removed = false;
        for (Iterator<BlockState> it = e.getBlocks().iterator(); it.hasNext();) {
            BlockState state = it.next();
            Plot target = plugin.store().getPlotAt(state.getLocation());
            if (target == null) continue;
            if (creator != null) {
                if (plugin.isBypassing(creator)) continue;
                if (!target.canBuildAt(creator, state.getLocation(), plugin, "BLOCK_PLACE")) {
                    it.remove();
                    removed = true;
                }
            } else if (plugin.protection().isFlagEnabled(target, "mob-griefing")) {
                it.remove();
                removed = true;
            }
        }
        if (removed && e.getBlocks().isEmpty()) {
            e.setCancelled(true);
            if (creator != null) {
                plugin.effects().playError(creator);
            }
        }
    }

    /** Dispenser shears: a dispenser outside a claim must not shear an animal inside it. */
    @EventHandler(ignoreCancelled = true, priority = EventPriority.HIGH)
    public void onBlockShearEntity(BlockShearEntityEvent e) {
        Plot target = plugin.store().getPlotAt(e.getEntity().getLocation());
        if (target == null) return;

        Plot source = plugin.store().getPlotAt(e.getBlock().getLocation());
        if (source != null && source.getPlotId().equals(target.getPlotId())) return;

        if (plugin.protection().isFlagEnabled(target, "animals")) {
            e.setCancelled(true);
        }
    }

    /**
     * Tree/mushroom growth filters blocks that would land inside claims: bonemeal use by a
     * player still needs build rights per block; unowned growth is stopped by mob-griefing.
     */
    @EventHandler(ignoreCancelled = true, priority = EventPriority.HIGH)
    public void onStructureGrow(StructureGrowEvent e) {
        Player player = e.getPlayer();
        Plot sourcePlot = plugin.store().getPlotAt(e.getLocation());

        boolean[] denied = {false};
        e.getBlocks().removeIf(state -> {
            Plot target = plugin.store().getPlotAt(state.getLocation());
            if (target == null) return false;
            if (sourcePlot != null && sourcePlot.getPlotId().equals(target.getPlotId())) return false;

            if (player != null) {
                if (plugin.isBypassing(player)) return false;
                if (!target.canBuildAt(player, state.getLocation(), plugin, "BLOCK_PLACE")) {
                    denied[0] = true;
                    return true;
                }
                return false;
            }
            return plugin.protection().isFlagEnabled(target, "mob-griefing");
        });

        if (denied[0] && player != null) {
            Plot context = sourcePlot != null ? sourcePlot
                    : e.getBlocks().stream()
                            .map(s -> plugin.store().getPlotAt(s.getLocation()))
                            .filter(java.util.Objects::nonNull).findFirst().orElse(null);
            if (context != null) {
                DenialGuidance.send(plugin, player, context, "BLOCK_PLACE", "cannot_place");
                plugin.effects().playError(player);
            }
        }
    }

    /**
     * Cauldron fill and drain crossing a claim border (liquid-flow ward). Rain, snow,
     * evaporation, and extinguishing pass. A dripstone fill is compared to the stalactite's
     * plot. A dispenser is compared the same way as {@link #onBlockDispense}. Players stay
     * on the interactables ward.
     */
    @EventHandler(ignoreCancelled = true, priority = EventPriority.HIGH)
    public void onCauldronLevelChange(CauldronLevelChangeEvent e) {
        boolean playerActor = e.getEntity() instanceof Player;
        if (playerActor) return;
        if (e.getReason() == CauldronLevelChangeEvent.ChangeReason.EVAPORATE
                || e.getReason() == CauldronLevelChangeEvent.ChangeReason.EXTINGUISH) {
            return;
        }

        Block cauldron = e.getBlock();
        Block actor = e.getReason() == CauldronLevelChangeEvent.ChangeReason.NATURAL_FILL
                ? findDrippingStalactite(cauldron)
                : findFacingDispenser(cauldron);
        Plot cauldronPlot = plugin.store().getPlotAt(cauldron.getLocation());
        Plot actorPlot = actor == null ? null : plugin.store().getPlotAt(actor.getLocation());
        if (ClaimBorderWards.cancelsCauldron(
                e.getReason(),
                false,
                actor != null,
                plotId(actorPlot),
                plotId(cauldronPlot),
                cauldronPlot != null && plugin.protection().isFlagEnabled(cauldronPlot, "liquid-flow"))) {
            e.setCancelled(true);
        }
    }

    /** Beds and other multi-block placements where the extra blocks land inside a claim. */
    @EventHandler(ignoreCancelled = true, priority = EventPriority.HIGH)
    public void onBlockMultiPlace(BlockMultiPlaceEvent e) {
        Player player = e.getPlayer();
        if (plugin.isBypassing(player)) return;

        for (BlockState state : e.getReplacedBlockStates()) {
            Plot plot = plugin.store().getPlotAt(state.getLocation());
            if (plot == null) continue;
            if (plugin.protectionHooks() != null
                    && plugin.protectionHooks().shouldBypass(state.getLocation(), player, HookAction.BLOCK_PLACE)) {
                continue;
            }
            if (!plot.canBuildAt(player, state.getLocation(), plugin, "BLOCK_PLACE")) {
                e.setCancelled(true);
                DenialGuidance.send(plugin, player, plot, "BLOCK_PLACE", "cannot_place");
                plugin.effects().playError(player);
                return;
            }
        }
    }

    @EventHandler(ignoreCancelled = true, priority = EventPriority.HIGH)
    public void onHangingPlace(HangingPlaceEvent e) {
        Player player = e.getPlayer();
        if (player == null) return;

        Hanging hanging = e.getEntity();
        Plot plot = plugin.store().getPlotAt(hanging.getLocation());
        if (plot == null || plugin.isBypassing(player)) return;

        if (plugin.protectionHooks() != null
                && plugin.protectionHooks().shouldBypass(hanging.getLocation(), player, HookAction.BLOCK_PLACE)) {
            return;
        }

        if (!plot.canBuildAt(player, hanging.getLocation(), plugin, "BLOCK_PLACE")) {
            e.setCancelled(true);
            DenialGuidance.send(plugin, player, plot, "BLOCK_PLACE", "cannot_place");
            plugin.effects().playError(player);
        }
    }

    @EventHandler(ignoreCancelled = true, priority = EventPriority.HIGH)
    public void onHangingBreak(HangingBreakByEntityEvent e) {
        Hanging hanging = e.getEntity();
        Plot plot = plugin.store().getPlotAt(hanging.getLocation());
        if (plot == null) return;

        Player player = resolvePlayer(e.getRemover());
        if (player == null) {
            e.setCancelled(true);
            return;
        }
        if (plugin.isBypassing(player)) return;

        if (plugin.protectionHooks() != null
                && plugin.protectionHooks().shouldBypass(hanging.getLocation(), player, HookAction.BLOCK_BREAK)) {
            return;
        }

        boolean decorProtected = plugin.protection().isFlagEnabled(plot, "decor");
        if (decorProtected && !canUseDecorativeEntity(plot, player, hanging.getLocation())
                && !plot.canBuildAt(player, hanging.getLocation(), plugin, "BLOCK_BREAK")) {
            e.setCancelled(true);
            DenialGuidance.send(plugin, player, plot, "DECOR", "cannot_interact");
            plugin.effects().playError(player);
        } else if (!decorProtected && !plot.canBuildAt(player, hanging.getLocation(), plugin, "BLOCK_BREAK")) {
            e.setCancelled(true);
            DenialGuidance.send(plugin, player, plot, "BLOCK_BREAK", "cannot_break");
            plugin.effects().playError(player);
        }
    }

    @EventHandler(ignoreCancelled = true, priority = EventPriority.HIGH)
    public void onHangingBreakOther(HangingBreakEvent e) {
        if (e instanceof HangingBreakByEntityEvent) return;

        Plot plot = plugin.store().getPlotAt(e.getEntity().getLocation());
        if (plot == null) return;

        e.setCancelled(true);
    }

    @EventHandler(ignoreCancelled = true, priority = EventPriority.HIGH)
    public void onArmorStandDamage(EntityDamageByEntityEvent e) {
        if (ProtectedEntities.classify(e.getEntity().getType()) != ProtectedEntities.Category.ARMOR_STAND) return;
        if (!(e.getEntity() instanceof ArmorStand stand)) return;

        Plot plot = plugin.store().getPlotAt(stand.getLocation());
        if (plot == null) return;

        Player player = resolvePlayer(e.getDamager());
        if (player == null) {
            // Blasts are flag-gated by onDecorExplosionDamage instead.
            if (!isExplosion(e.getCause())) {
                e.setCancelled(true);
            }
            return;
        }
        if (plugin.isBypassing(player)) return;

        if (plugin.protectionHooks() != null
                && plugin.protectionHooks().shouldBypass(stand.getLocation(), player, HookAction.BLOCK_BREAK)) {
            return;
        }

        boolean decorProtected = plugin.protection().isFlagEnabled(plot, "decor");
        if (decorProtected) {
            if (!canUseDecorativeEntity(plot, player, stand.getLocation())
                    && !plot.canBuildAt(player, stand.getLocation(), plugin, "BLOCK_BREAK")) {
                e.setCancelled(true);
                DenialGuidance.send(plugin, player, plot, "DECOR", "cannot_interact");
                plugin.effects().playError(player);
            }
        } else if (!plot.canBuildAt(player, stand.getLocation(), plugin, "BLOCK_BREAK")) {
            e.setCancelled(true);
            DenialGuidance.send(plugin, player, plot, "BLOCK_BREAK", "cannot_break");
            plugin.effects().playError(player);
        }
    }

    @EventHandler(ignoreCancelled = true, priority = EventPriority.HIGH)
    public void onItemFrameDamage(EntityDamageByEntityEvent e) {
        if (!(e.getEntity() instanceof ItemFrame frame)) return;

        Plot plot = plugin.store().getPlotAt(frame.getLocation());
        if (plot == null) return;

        Player player = resolvePlayer(e.getDamager());
        if (player == null) {
            // Blasts are flag-gated by onDecorExplosionDamage instead.
            if (!isExplosion(e.getCause())) {
                e.setCancelled(true);
            }
            return;
        }
        if (plugin.isBypassing(player)) return;

        if (plugin.protectionHooks() != null
                && plugin.protectionHooks().shouldBypass(frame.getLocation(), player, HookAction.BLOCK_BREAK)) {
            return;
        }

        boolean decorProtected = plugin.protection().isFlagEnabled(plot, "decor");
        if (decorProtected) {
            if (!canUseDecorativeEntity(plot, player, frame.getLocation())
                    && !plot.canBuildAt(player, frame.getLocation(), plugin, "BLOCK_BREAK")) {
                e.setCancelled(true);
                DenialGuidance.send(plugin, player, plot, "DECOR", "cannot_interact");
                plugin.effects().playError(player);
            }
        } else if (!plot.canBuildAt(player, frame.getLocation(), plugin, "BLOCK_BREAK")) {
            e.setCancelled(true);
            DenialGuidance.send(plugin, player, plot, "BLOCK_BREAK", "cannot_break");
            plugin.effects().playError(player);
        }
    }

    /**
     * Explosion damage to hanging decor. Beds and respawn anchors damage through a
     * plain {@link EntityDamageEvent} with {@code BLOCK_EXPLOSION} and no damager;
     * creepers, TNT, withers and end crystals arrive as
     * {@link EntityDamageByEntityEvent} with a non-player damager. Both follow the
     * same {@code tnt-damage} / {@code explosions} ward rule that protects blocks in
     * {@link #filterExplodedBlocks}. A blast a player pulled the trigger on is left
     * to the decor damage gate instead, so their trust decides.
     */
    @EventHandler(ignoreCancelled = true, priority = EventPriority.HIGH)
    public void onDecorExplosionDamage(EntityDamageEvent e) {
        if (!isExplosion(e.getCause())) return;
        Entity entity = e.getEntity();
        if (!(entity instanceof ItemFrame) && !(entity instanceof ArmorStand)) return;
        if (e instanceof EntityDamageByEntityEvent byEntity
                && resolvePlayer(byEntity.getDamager()) != null) {
            return;
        }
        Plot plot = plugin.store().getPlotAt(entity.getLocation());
        if (plot == null) return;
        if (plugin.protection().isFlagEnabled(plot, "tnt-damage")
                || plugin.protection().isFlagEnabled(plot, "explosions")) {
            e.setCancelled(true);
        }
    }

    private static boolean isExplosion(EntityDamageEvent.DamageCause cause) {
        return cause == EntityDamageEvent.DamageCause.BLOCK_EXPLOSION
                || cause == EntityDamageEvent.DamageCause.ENTITY_EXPLOSION;
    }

    @EventHandler(ignoreCancelled = true, priority = EventPriority.HIGH)
    public void onVehicleDamage(VehicleDamageEvent e) {
        Plot plot = plugin.store().getPlotAt(e.getVehicle().getLocation());
        if (plot == null) return;
        if (!plugin.protection().isFlagEnabled(plot, "vehicles")) return;

        Player player = resolvePlayer(e.getAttacker());
        if (player == null) {
            e.setCancelled(true);
            return;
        }
        if (plugin.isBypassing(player)) return;

        if (plugin.protectionHooks() != null
                && plugin.protectionHooks().shouldBypass(e.getVehicle().getLocation(), player, HookAction.OTHER)) {
            return;
        }

        if (!plot.canInteractAt(player, e.getVehicle().getLocation(), plugin, "VEHICLES")) {
            e.setCancelled(true);
            denyInteract(player, plot, "VEHICLES");
        }
    }

    @EventHandler(ignoreCancelled = true, priority = EventPriority.HIGH)
    public void onVehicleDestroy(VehicleDestroyEvent e) {
        Plot plot = plugin.store().getPlotAt(e.getVehicle().getLocation());
        if (plot == null) return;
        if (!plugin.protection().isFlagEnabled(plot, "vehicles")) return;

        Player player = resolvePlayer(e.getAttacker());
        if (player == null) {
            e.setCancelled(true);
            return;
        }
        if (plugin.isBypassing(player)) return;

        if (plugin.protectionHooks() != null
                && plugin.protectionHooks().shouldBypass(e.getVehicle().getLocation(), player, HookAction.OTHER)) {
            return;
        }

        if (!plot.canInteractAt(player, e.getVehicle().getLocation(), plugin, "VEHICLES")) {
            e.setCancelled(true);
            DenialGuidance.track(plugin, player, plot);
        }
    }

    private void filterExplodedBlocks(Iterator<Block> iterator, String flag) {
        while (iterator.hasNext()) {
            Block block = iterator.next();
            Plot plot = plugin.store().getPlotAt(block.getLocation());
            if (plot != null && (plugin.protection().isFlagEnabled(plot, flag) || plugin.protection().isFlagEnabled(plot, "explosions"))) {
                iterator.remove();
            }
        }
    }

    /**
     * Cancel only when a moved block crosses into or out of a protected plot. Motion that
     * stays inside the piston's claim is allowed. An extend that pushes no block still
     * moves the piston head into the facing block, so that target is checked too.
     */
    private boolean shouldCancelPiston(Block piston, BlockFace direction, Iterable<Block> movedBlocks, boolean extend) {
        boolean anyMoved = false;
        if (movedBlocks != null) {
            for (Block moved : movedBlocks) {
                if (moved == null) continue;
                anyMoved = true;
                if (cancelsPistonBorder(moved, moved.getRelative(direction))) {
                    return true;
                }
            }
        }
        if (ClaimBorderWards.pistonHeadIsTheMovedBlock(extend, !anyMoved)) {
            return cancelsPistonBorder(piston, piston.getRelative(direction));
        }
        return false;
    }

    private boolean cancelsPistonBorder(Block from, Block to) {
        Plot fromPlot = plugin.store().getPlotAt(from.getLocation());
        Plot toPlot = plugin.store().getPlotAt(to.getLocation());
        return ClaimBorderWards.cancelsPistonMove(
                plotId(fromPlot),
                fromPlot != null && plugin.protection().isFlagEnabled(fromPlot, "piston-use"),
                plotId(toPlot),
                toPlot != null && plugin.protection().isFlagEnabled(toPlot, "piston-use"));
    }

    private boolean cancelsInboundLiquid(Block source, Block target, String flag) {
        Plot sourcePlot = plugin.store().getPlotAt(source.getLocation());
        Plot targetPlot = plugin.store().getPlotAt(target.getLocation());
        return ClaimBorderWards.cancelsInboundLiquid(
                true,
                plotId(sourcePlot),
                plotId(targetPlot),
                targetPlot != null && plugin.protection().isFlagEnabled(targetPlot, flag));
    }

    private boolean isDrainableFluid(Block block) {
        if (block == null) return false;
        boolean waterlogged = block.getBlockData() instanceof Waterlogged logged && logged.isWaterlogged();
        boolean sourceLevel = true;
        if (block.getBlockData() instanceof Levelled levelled) {
            sourceLevel = levelled.getLevel() == 0;
        }
        return ClaimBorderWards.isDrainableFluid(block.getType(), sourceLevel, waterlogged);
    }

    /**
     * Stalactite tip that can drip into this cauldron, using the same upward search as
     * vanilla (air and non-occluding, non-fluid blocks, at most ten steps). No tip means
     * the natural fill is weather.
     */
    private Block findDrippingStalactite(Block cauldron) {
        if (cauldron == null) return null;
        Block cursor = cauldron;
        for (int step = 1; step < DRIPSTONE_SEARCH_RANGE; step++) {
            cursor = cursor.getRelative(BlockFace.UP);
            if (isDrippingTip(cursor)) return cursor;
            if (!canDripThrough(cursor)) return null;
        }
        return null;
    }

    private boolean isDrippingTip(Block block) {
        if (block.getType() != Material.POINTED_DRIPSTONE) return false;
        if (!(block.getBlockData() instanceof PointedDripstone drip)) return false;
        return drip.getVerticalDirection() == BlockFace.DOWN
                && drip.getThickness() == PointedDripstone.Thickness.TIP
                && !drip.isWaterlogged();
    }

    private boolean canDripThrough(Block block) {
        Material type = block.getType();
        if (type.isAir()) return true;
        if (block.isLiquid()) return false;
        if (type.isOccluding()) return false;
        if (block.getBlockData() instanceof Waterlogged logged && logged.isWaterlogged()) return false;
        if (type == Material.POINTED_DRIPSTONE) return false;
        return true;
    }

    private Block findFacingDispenser(Block target) {
        if (target == null) return null;
        for (BlockFace face : DRAIN_FACES) {
            Block adjacent = target.getRelative(face);
            if (adjacent.getType() != Material.DISPENSER) continue;
            if (!(adjacent.getBlockData() instanceof org.bukkit.block.data.Directional facing)) continue;
            if (facing.getFacing() == face.getOppositeFace()) return adjacent;
        }
        return null;
    }

    private Player ignitingPlayer(BlockIgniteEvent event) {
        Player player = event.getPlayer();
        if (player != null) return player;
        Entity entity = event.getIgnitingEntity();
        if (entity instanceof Player direct) return direct;
        if (entity instanceof Projectile projectile && projectile.getShooter() instanceof Player shooter) {
            return shooter;
        }
        return null;
    }

    private static String plotId(Plot plot) {
        return plot == null ? null : plot.getPlotId().toString();
    }

    private boolean isContainer(Block block) {
        if (block == null) return false;
        BlockState state = block.getState();
        return state instanceof InventoryHolder;
    }

    private boolean canUseDecorativeEntity(Plot plot, Player player, org.bukkit.Location location) {
        return plot.canUseWard(player, location, plugin, "DECOR");
    }

    private void denyInteract(Player player, Plot plot) {
        denyInteract(player, plot, "INTERACT");
    }

    private void denyInteract(Player player, Plot plot, String permission) {
        DenialGuidance.send(plugin, player, plot, permission, "cannot_interact");
        plugin.effects().playError(player);
    }

    private Player resolvePlayer(Entity entity) {
        DamageSources.Attribution attribution = DamageSources.resolve(entity);
        return attribution == null ? null : attribution.online();
    }
}
