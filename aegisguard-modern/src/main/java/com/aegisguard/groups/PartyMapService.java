package com.aegisguard.groups;

import com.aegisguard.util.Log;
import com.aegisguard.AegisGuard;
import com.aegisguard.scheduler.AegisScheduler;
import com.aegisguard.util.Safe;
import org.bukkit.Bukkit;
import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.NamespacedKey;
import org.bukkit.World;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.Listener;
import org.bukkit.event.player.PlayerJoinEvent;
import org.bukkit.event.player.PlayerQuitEvent;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.PlayerInventory;
import org.bukkit.inventory.meta.ItemMeta;
import org.bukkit.inventory.meta.MapMeta;
import org.bukkit.map.MapRenderer;
import org.bukkit.map.MapView;
import org.bukkit.persistence.PersistentDataType;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.Consumer;

/**
 * One persistent party-map id per player.
 *
 * <p>{@code /ag party map} used to call {@link Bukkit#createMap(World)} on every
 * use. Those ids are written into the world ({@code map_*.dat} / {@code idcounts.dat})
 * and Bukkit never recycles them. The id is now stored on the player's persistent
 * data and reused across restarts when {@link Bukkit#getMap(int)} still loads it.
 * Repeat uses recenter that view and replace tagged items; they do not allocate.
 *
 * <p>Inventory, player data, and the map registry are touched only from
 * {@link AegisScheduler#runEntity}. Folia synchronizes map data, and that thread
 * already owns the player. Skin downloads stay on {@link AegisScheduler#runAsync}
 * inside the single shared {@link PartyMapRenderer}. Shutdown runs inline:
 * {@code onDisable} is about to stop the scheduler.
 */
public final class PartyMapService implements Listener {

    private final AegisGuard plugin;
    private final Log log;
    private final PartyMapRenderer renderer;
    private final NamespacedKey markKey;
    private final NamespacedKey mapIdKey;
    /** Session copy of the id also written to the player's persistent data. */
    private final Map<UUID, Integer> mapIds = new ConcurrentHashMap<>();
    /** Views that currently have {@link #renderer} attached, so disable can detach them. */
    private final java.util.Set<Integer> attached = ConcurrentHashMap.newKeySet();
    private final com.aegisguard.util.CooldownMap<UUID> lastMapAt = new com.aegisguard.util.CooldownMap<>();
    private final AtomicBoolean closed = new AtomicBoolean();

    public PartyMapService(AegisGuard plugin, PartyService parties) {
        this.plugin = plugin;
        this.log = Log.of(plugin, "PartyMap");
        this.renderer = new PartyMapRenderer(plugin, parties);
        this.markKey = new NamespacedKey(plugin, "party_map");
        this.mapIdKey = new NamespacedKey(plugin, "party_map_id");
    }

    /**
     * Queue a hand-out on the player's entity thread.
     *
     * @param onEntityThread {@code true} when a tagged map item was given or dropped
     *                       at their feet; invoked on the entity thread
     * @return {@code false} when the 10s cooldown is still open (no work queued)
     */
    public boolean request(Player player, Consumer<Boolean> onEntityThread) {
        if (player == null) return false;
        Consumer<Boolean> callback = onEntityThread == null ? ignored -> { } : onEntityThread;
        if (closed.get()) {
            callback.accept(false);
            return true;
        }
        UUID id = player.getUniqueId();
        if (lastMapAt.isCooling(id, PartyMapLedger.COOLDOWN_MILLIS)) return false;
        lastMapAt.mark(id);
        AegisScheduler.DispatchResult scheduled = plugin.scheduler().runEntity(
                player, () -> give(player, callback), () -> lastMapAt.clear(id));
        if (!scheduled.accepted()) {
            lastMapAt.clear(id);
            callback.accept(false);
        }
        return true;
    }

    @EventHandler
    public void onJoin(PlayerJoinEvent event) {
        Player player = event.getPlayer();
        plugin.scheduler().runEntity(player, () -> reattach(player), () -> { });
    }

    @EventHandler
    public void onQuit(PlayerQuitEvent event) {
        UUID id = event.getPlayer().getUniqueId();
        lastMapAt.clear(id);
        mapIds.remove(id);
    }

    /** Detach the shared renderer, drop cooldown entries, and close its HTTP client. */
    public void shutdown() {
        if (!closed.compareAndSet(false, true)) return;
        for (int id : List.copyOf(attached)) detach(id);
        attached.clear();
        mapIds.clear();
        lastMapAt.clear();
        renderer.close();
    }

    private void give(Player player, Consumer<Boolean> callback) {
        if (closed.get() || !player.isOnline()) {
            lastMapAt.clear(player.getUniqueId());
            if (player.isOnline()) callback.accept(false);
            return;
        }
        int stored = storedId(player);
        World world = player.getWorld();
        int x = player.getLocation().getBlockX();
        int z = player.getLocation().getBlockZ();
        Loaded loaded;
        try {
            if (closed.get()) {
                callback.accept(false);
                return;
            }
            loaded = loadOrCreate(world, stored);
            MapView view = loaded.view();
            view.setWorld(world);
            view.setScale(MapView.Scale.FAR);
            view.setCenterX(x);
            view.setCenterZ(z);
            view.setTrackingPosition(true);
            view.setLocked(false);
            ensureRenderer(view);
        } catch (Exception failed) {
            log.warn("log_partymap_prepare_failed", "Could not prepare a party map for {PLAYER}: {ERROR}", failed, "PLAYER", player.getName());
            callback.accept(false);
            return;
        }
        int mapId = loaded.view().getId();
        detachReplaced(player.getUniqueId(), mapId);
        remember(player, mapId);
        strip(player, mapId, false);
        if (!deliver(player, loaded.view())) {
            lastMapAt.clear(player.getUniqueId());
            callback.accept(false);
            return;
        }
        if (loaded.allocated()) {
            if (stored >= 0) {
                log.info("log_partymap_reallocated", "Party map #{STORED} for {PLAYER} is gone; allocated #{MAP}. Later uses reuse that id.", "STORED", String.valueOf(stored), "PLAYER", player.getName(), "MAP", String.valueOf(mapId));
            } else {
                log.info("log_partymap_allocated", "Allocated party map #{MAP} for {PLAYER}. Repeat /ag party map reuses this id.", "MAP", String.valueOf(mapId), "PLAYER", player.getName());
            }
        }
        callback.accept(true);
    }

    /** After a restart the view still exists, but custom renderers do not. */
    private void reattach(Player player) {
        if (closed.get() || !player.isOnline()) return;
        int stored = storedId(player);
        if (stored < 0) return;
        MapView view;
        try {
            view = Bukkit.getMap(stored);
        } catch (Exception failed) {
            log.warn("log_partymap_reload_failed", "Could not reload party map #{MAP} for {PLAYER}: {ERROR}", failed, "MAP", String.valueOf(stored), "PLAYER", player.getName());
            return;
        }
        if (PartyMapLedger.reuse(stored, view != null).isEmpty()) return;
        try {
            ensureRenderer(view);
        } catch (Exception failed) {
            log.warn("log_partymap_reattach_failed", "Could not reattach party map #{MAP} for {PLAYER}: {ERROR}", failed, "MAP", String.valueOf(stored), "PLAYER", player.getName());
            return;
        }
        strip(player, stored, true);
    }

    /**
     * @return the existing view when {@link PartyMapLedger#reuse} accepts it,
     *         otherwise one newly persisted map
     */
    private Loaded loadOrCreate(World world, int stored) {
        if (world == null) throw new IllegalStateException("player has no world");
        MapView existing = stored >= 0 ? Bukkit.getMap(stored) : null;
        if (PartyMapLedger.reuse(stored, existing != null).isPresent()) {
            return new Loaded(existing, false);
        }
        return new Loaded(Bukkit.createMap(world), true);
    }

    private void ensureRenderer(MapView view) {
        boolean present = false;
        for (MapRenderer existing : List.copyOf(view.getRenderers())) {
            if (existing == renderer) {
                present = true;
                continue;
            }
            if (existing instanceof PartyMapRenderer) view.removeRenderer(existing);
        }
        if (!present) view.addRenderer(renderer);
        attached.add(view.getId());
    }

    private void detachReplaced(UUID playerId, int mapId) {
        Integer previous = mapIds.get(playerId);
        if (previous != null && previous != mapId) detach(previous);
    }

    private void detach(int mapId) {
        attached.remove(mapId);
        Safe.run(() -> {
            MapView view = Bukkit.getMap(mapId);
            if (view != null) view.removeRenderer(renderer);
        }, "PartyMapService.detach");
    }

    private void remember(Player player, int mapId) {
        mapIds.put(player.getUniqueId(), mapId);
        player.getPersistentDataContainer().set(mapIdKey, PersistentDataType.INTEGER, mapId);
    }

    private int storedId(Player player) {
        Integer cached = mapIds.get(player.getUniqueId());
        if (cached != null && cached >= 0) return cached;
        Integer saved = player.getPersistentDataContainer().get(mapIdKey, PersistentDataType.INTEGER);
        if (saved == null || saved < 0) return PartyMapLedger.UNASSIGNED;
        mapIds.put(player.getUniqueId(), saved);
        return saved;
    }

    private void strip(Player player, int retainedId, boolean keepOne) {
        List<Held> held = holdings(player);
        List<Integer> ids = new ArrayList<>(held.size());
        for (Held slot : held) ids.add(slot.mapId());
        for (int index : PartyMapLedger.staleIndexes(ids, retainedId, keepOne)) {
            held.get(index).clear().run();
        }
    }

    private List<Held> holdings(Player player) {
        List<Held> held = new ArrayList<>();
        PlayerInventory inventory = player.getInventory();
        for (int slot = 0; slot < inventory.getSize(); slot++) {
            int index = slot;
            held.add(new Held(partyMapId(inventory.getItem(index)), () -> inventory.setItem(index, null)));
        }
        held.add(new Held(partyMapId(player.getItemOnCursor()), () -> player.setItemOnCursor(null)));
        var ender = player.getEnderChest();
        for (int slot = 0; slot < ender.getSize(); slot++) {
            int index = slot;
            held.add(new Held(partyMapId(ender.getItem(index)), () -> ender.setItem(index, null)));
        }
        return held;
    }

    /** {@code null} when the stack is not a plugin party map. */
    private Integer partyMapId(ItemStack stack) {
        if (stack == null || stack.getType() != Material.FILLED_MAP || !stack.hasItemMeta()) return null;
        ItemMeta meta = stack.getItemMeta();
        if (meta == null || !meta.getPersistentDataContainer().has(markKey, PersistentDataType.BYTE)) return null;
        Integer id = meta.getPersistentDataContainer().get(mapIdKey, PersistentDataType.INTEGER);
        return id == null ? PartyMapLedger.UNASSIGNED : id;
    }

    private boolean deliver(Player player, MapView view) {
        ItemStack item = new ItemStack(Material.FILLED_MAP);
        if (!(item.getItemMeta() instanceof MapMeta meta)) return false;
        meta.setMapView(view);
        meta.setDisplayName(plugin.gui() == null ? "§e⚑ Party Map"
                : plugin.gui().tr(player, "party_map_name", "&e⚑ Party Map"));
        meta.setLore(plugin.gui() == null ? List.of(
                "§7Your crew shows as head icons.",
                "§7Pings are flagged in red.",
                "§8/ag party hide §7— go off the map")
                : plugin.gui().trList(player, "party_map_lore", List.of(
                        "&7Your crew shows as head icons.",
                        "&7Pings are flagged in red.",
                        "&8/ag party hide &7— go off the map")));
        meta.getPersistentDataContainer().set(markKey, PersistentDataType.BYTE, (byte) 1);
        meta.getPersistentDataContainer().set(mapIdKey, PersistentDataType.INTEGER, view.getId());
        item.setItemMeta(meta);
        Map<Integer, ItemStack> leftover = player.getInventory().addItem(item);
        if (leftover.isEmpty()) return true;
        Location at = player.getLocation();
        if (at.getWorld() == null) return false;
        leftover.values().forEach(extra -> at.getWorld().dropItemNaturally(at, extra));
        return true;
    }

    private static String message(Throwable failed) {
        String text = failed.getMessage();
        return text == null || text.isBlank() ? failed.getClass().getSimpleName() : text;
    }

    private record Loaded(MapView view, boolean allocated) {}

    private record Held(Integer mapId, Runnable clear) {}
}
