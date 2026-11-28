package com.aegisguard.hooks;

import org.bukkit.Location;
import org.bukkit.block.data.BlockData;

/**
 * Records plugin-driven block edits for an optional logging plugin.
 * The inactive logger is the default so call sites stay safe when no hook is bound.
 */
public interface BlockChangeLogger {

    BlockChangeLogger INACTIVE = new BlockChangeLogger() {
        @Override
        public boolean active() {
            return false;
        }

        @Override
        public void logChange(Location location, BlockData before, BlockData after) {
            // No logging plugin is bound.
        }
    };

    static BlockChangeLogger inactive() {
        return INACTIVE;
    }

    boolean active();

    /**
     * Record a block edit that already happened on the region that owns {@code location}.
     * Implementations must not touch the world themselves and must not throw.
     */
    void logChange(Location location, BlockData before, BlockData after);
}
