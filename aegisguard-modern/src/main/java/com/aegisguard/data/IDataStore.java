package com.aegisguard.data;

import com.aegisguard.flags.TriState;
import org.bukkit.Location;

import java.util.Collection;
import java.util.List;
import java.util.UUID;

public interface IDataStore {

    // --------------------------------------------------
    // LIFECYCLE
    // --------------------------------------------------

    /** Load all plots and related state into memory/caches. */
    void load();

    /**
     * Save the entire datastore state.
     * SQL implementations may queue async writes, but must ensure correctness.
     */
    void save();

    /**
     * Save the entire datastore state synchronously.
     * When this returns, data must be persisted to disk/DB.
     */
    void saveSync();

    // --------------------------------------------------
    // PLOT SAVING
    // --------------------------------------------------

    /**
     * Save a single plot.
     * SQL implementations may queue async writes.
     * YML coalesces the write onto one async flush; {@link #savePlotSync(Plot)}
     * is the path that waits for disk.
     */
    void savePlot(Plot plot);

    /**
     * Save a single plot synchronously.
     * When this returns, the plot must be persisted to disk/DB.
     */
    void savePlotSync(Plot plot);

    // --------------------------------------------------
    // PLOTS
    // --------------------------------------------------

    void createPlot(UUID owner, Location c1, Location c2);
    void addPlot(Plot plot);

    /** Rebuild owner/spatial indexes in memory without performing disk or database I/O. */
    default void reindexPlot(Plot plot) {
        addPlot(plot);
    }
    void removePlot(UUID owner, UUID plotId);

    /**
     * Runs {@code afterDurableDelete} once the deletion is durable — after the
     * queued DELETE commits on SQL, or after the flush carrying the removal on
     * YML. If the durable write fails the callback never runs. Stores without
     * an async write path run it immediately after {@link #removePlot}.
     */
    default void removePlot(UUID owner, UUID plotId, Runnable afterDurableDelete) {
        removePlot(owner, plotId);
        if (afterDurableDelete != null) afterDurableDelete.run();
    }

    void removeAllPlots(UUID owner);

    /**
     * Whether the last {@link #load()} confirmed the complete plot set. A store
     * that swallowed a backend failure during load reports false so consumers
     * cleaning derived state (e.g. group↔plot links) defer instead of wiping
     * it against a partial index.
     */
    default boolean isPlotIndexComplete() {
        return true;
    }

    /**
     * Whether this plot belongs to another backend in a shared-DB network.
     * YML storage has no network concept and always returns false; SQL
     * implementations tag rows with {@code network.server_name}.
     */
    default boolean isRemotePlot(Plot plot) {
        return false;
    }

    /**
     * Transfer ownership of a plot to a new owner.
     * Implementations must ensure caches stay in sync and prior owner privileges do not persist.
     */
    void changePlotOwner(Plot plot, UUID newOwner, String newOwnerName);

    /** Update plot geometry while rebuilding spatial indexes atomically in memory. */
    void updatePlotBounds(Plot plot, int x1, int z1, int x2, int z2);

    void removeBannedPlots();

    // --------------------------------------------------
    // ROLES
    // --------------------------------------------------

    void addPlayerRole(Plot plot, UUID uuid, String role);
    void removePlayerRole(Plot plot, UUID uuid);

    // --------------------------------------------------
    // ROLE FLAG OVERRIDES
    // --------------------------------------------------

    TriState getRoleFlagState(Plot plot, String roleId, String flagKey);
    void setRoleFlagState(Plot plot, String roleId, String flagKey, TriState state);

    // --------------------------------------------------
    // MEMBER FLAG OVERRIDES
    // --------------------------------------------------

    TriState getMemberFlagState(Plot plot, UUID memberId, String flagKey);
    void setMemberFlagState(Plot plot, UUID memberId, String flagKey, TriState state);

    // --------------------------------------------------
    // WILDERNESS
    // --------------------------------------------------

    void logWildernessBlock(Location loc, String oldMat, String newMat, UUID playerUUID);
    void revertWildernessBlocks(long timestamp, int limit);

    // --------------------------------------------------
    // DIRTY FLAG
    // --------------------------------------------------

    boolean isDirty();
    void setDirty(boolean dirty);

    // --------------------------------------------------
    // QUERIES
    // --------------------------------------------------

    List<Plot> getPlots(UUID owner);
    Plot getPlot(UUID owner, UUID plotId);

    /**
     * Resolve a plot by id regardless of current owner (needed after transfers).
     */
    default Plot getPlotById(UUID plotId) {
        if (plotId == null) return null;
        for (Plot plot : getAllPlots()) {
            if (plot != null && plotId.equals(plot.getPlotId())) return plot;
        }
        return null;
    }

    Collection<Plot> getAllPlots();
    Collection<Plot> getPlotsForSale();
    Collection<Plot> getPlotsForAuction();

    /**
     * Network-aware listing (BungeeCord shared-DB mode): local plots plus plots
     * owned by other backends. Remote plots are read-only views — they are
     * never indexed for protection or returned by {@link #getAllPlots()}.
     * Non-network stores return {@link #getAllPlots()} unchanged.
     */
    default Collection<Plot> getNetworkPlots() {
        return getAllPlots();
    }

    /**
     * Resolve a plot by id including remote (other-backend) plots. Falls back
     * to {@link #getPlotById(UUID)} on non-network stores.
     */
    default Plot getNetworkPlotById(UUID plotId) {
        return getPlotById(plotId);
    }

    Plot getPlotAt(Location loc);
    boolean isAreaOverlapping(Plot ignore, String world, int x1, int z1, int x2, int z2);

    /**
     * Get all plots in a specific world.
     *
     * @param worldName The name of the world
     * @return Collection of plots in the specified world
     */
    default Collection<Plot> getPlotsInWorld(String worldName) {
        if (worldName == null || worldName.isEmpty()) {
            return List.of();
        }

        return getAllPlots().stream()
                .filter(plot -> plot != null && worldName.equalsIgnoreCase(plot.getWorldName()))
                .toList();
    }

    /**
     * Optional shutdown hook.
     * SQL implementations should flush pending async DB tasks and close pools safely.
     * YML implementations can simply saveSync().
     *
     * IMPORTANT: After this returns, no queued writes should still be pending.
     */
    default void shutdown() { }
}
