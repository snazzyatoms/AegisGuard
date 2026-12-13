package com.aegisguard.testkit;

import com.aegisguard.data.IDataStore;
import com.aegisguard.data.Plot;
import com.aegisguard.flags.TriState;
import org.bukkit.Location;

import java.util.ArrayList;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/**
 * In-memory {@link IDataStore} for behavioral tests (#135). Stores plots by id,
 * records every persist call so tests can assert "saved exactly once", and
 * mirrors the stores' self-persisting role writers. Anything a test does not
 * need throws {@link UnsupportedOperationException} instead of silently
 * returning wrong data.
 */
public class FakeDataStore implements IDataStore {

    private final Map<UUID, Plot> plots = new LinkedHashMap<>();
    private final List<UUID> saved = new ArrayList<>();
    private final List<UUID> removed = new ArrayList<>();
    private int dirtyMarks;
    private boolean dirty;

    /** Every plotId passed to savePlot/savePlotSync, in order. */
    public List<UUID> saved() {
        return saved;
    }

    /** Every plotId passed to removePlot, in order. */
    public List<UUID> removed() {
        return removed;
    }

    /** How many times setDirty(true) was called. */
    public int dirtyMarks() {
        return dirtyMarks;
    }

    @Override
    public void load() { }

    @Override
    public void save() { }

    @Override
    public void saveSync() { }

    @Override
    public void savePlot(Plot plot) {
        if (plot == null) return;
        plots.put(plot.getPlotId(), plot);
        saved.add(plot.getPlotId());
    }

    @Override
    public void savePlotSync(Plot plot) {
        savePlot(plot);
    }

    @Override
    public void createPlot(UUID owner, Location c1, Location c2) {
        throw new UnsupportedOperationException("createPlot not needed by tests");
    }

    @Override
    public void addPlot(Plot plot) {
        if (plot != null) plots.put(plot.getPlotId(), plot);
    }

    @Override
    public void removePlot(UUID owner, UUID plotId) {
        plots.remove(plotId);
        removed.add(plotId);
    }

    @Override
    public void removeAllPlots(UUID owner) {
        plots.values().removeIf(plot -> plot.isOwner(owner));
    }

    @Override
    public void changePlotOwner(Plot plot, UUID newOwner, String newOwnerName) {
        if (plot == null || newOwner == null) return;
        if (newOwner.equals(plot.getOwner())) {
            plot.setOwnerName(newOwnerName);
            savePlot(plot);
            return;
        }
        plot.internalSetOwner(newOwner, newOwnerName);
        plot.clearPlayerAccess();
        plot.setHeir(null);
        savePlot(plot);
    }

    @Override
    public void updatePlotBounds(Plot plot, int x1, int z1, int x2, int z2) {
        savePlot(plot);
    }

    @Override
    public void removeBannedPlots() { }

    @Override
    public void addPlayerRole(Plot plot, UUID uuid, String role) {
        plot.setRole(uuid, role);
        savePlot(plot);
    }

    @Override
    public void removePlayerRole(Plot plot, UUID uuid) {
        plot.setRole(uuid, null);
        savePlot(plot);
    }

    @Override
    public TriState getRoleFlagState(Plot plot, String roleId, String flagKey) {
        return plot.getRoleFlagState(roleId, flagKey);
    }

    @Override
    public void setRoleFlagState(Plot plot, String roleId, String flagKey, TriState state) {
        plot.setRoleFlagState(roleId, flagKey, state);
        savePlot(plot);
    }

    @Override
    public TriState getMemberFlagState(Plot plot, UUID memberId, String flagKey) {
        return plot.getMemberFlagState(memberId, flagKey);
    }

    @Override
    public void setMemberFlagState(Plot plot, UUID memberId, String flagKey, TriState state) {
        plot.setMemberFlagState(memberId, flagKey, state);
        savePlot(plot);
    }

    @Override
    public void logWildernessBlock(Location loc, String oldMat, String newMat, UUID playerUUID) { }

    @Override
    public void revertWildernessBlocks(long timestamp, int limit) { }

    @Override
    public boolean isDirty() {
        return dirty;
    }

    @Override
    public void setDirty(boolean dirty) {
        if (dirty) dirtyMarks++;
        this.dirty = dirty;
    }

    @Override
    public List<Plot> getPlots(UUID owner) {
        List<Plot> out = new ArrayList<>();
        for (Plot plot : plots.values()) {
            if (plot.isOwner(owner)) out.add(plot);
        }
        return out;
    }

    @Override
    public Plot getPlot(UUID owner, UUID plotId) {
        Plot plot = plots.get(plotId);
        return plot != null && plot.isOwner(owner) ? plot : null;
    }

    @Override
    public Collection<Plot> getAllPlots() {
        return new ArrayList<>(plots.values());
    }

    @Override
    public Collection<Plot> getPlotsForSale() {
        return List.of();
    }

    @Override
    public Collection<Plot> getPlotsForAuction() {
        return List.of();
    }

    @Override
    public Plot getPlotAt(Location loc) {
        for (Plot plot : plots.values()) {
            if (plot.isInside(loc)) return plot;
        }
        return null;
    }

    @Override
    public boolean isAreaOverlapping(Plot ignore, String world, int x1, int z1, int x2, int z2) {
        return false;
    }
}
