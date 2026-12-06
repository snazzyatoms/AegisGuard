package com.aegisguard.hooks;

import com.aegisguard.util.Log;
import com.aegisguard.AegisGuard;
import com.aegisguard.data.IDataStore; // Interface
import com.aegisguard.data.SQLDataStore;
import java.util.concurrent.TimeUnit;

/**
 * WildernessRevertTask
 * - This task runs periodically to clean up the wilderness.
 * - It queries the database for block changes older than a set time
 * and reverts them if the player is offline or far away.
 *
 * <p>Implements {@link Runnable} directly; {@link com.aegisguard.AegisGuard}
 * schedules this through the Folia-aware scheduler rather than Bukkit's
 * legacy scheduler API.</p>
 */
public class WildernessRevertTask implements Runnable {

    private final AegisGuard plugin;
    private final Log log;
    private final IDataStore dataStore; // Should always reference the interface
    private final boolean supported;
    private final long revertBeforeTimestamp;
    private final int revertBatchSize;

    public WildernessRevertTask(AegisGuard plugin, IDataStore dataStore) {
        this.plugin = plugin;
        this.log = Log.of(plugin, "Wilderness");
        this.dataStore = dataStore;
        
        // This feature ONLY works with SQLDataStore (for logging purposes)
        if (!(dataStore instanceof SQLDataStore)) {
            log.warn("log_wilderness_no_sql", "Wilderness Revert is enabled, but SQL-backed storage is not active. This feature will remain disabled.");
            this.supported = false;
            this.revertBeforeTimestamp = 0;
            this.revertBatchSize = 0;
            return;
        }

        this.supported = true;
        long hours = plugin.cfg().raw().getLong("wilderness_revert.revert_after_hours", 2);
        this.revertBeforeTimestamp = TimeUnit.HOURS.toMillis(hours);
        this.revertBatchSize = plugin.cfg().raw().getInt("wilderness_revert.revert_batch_size", 500);
        
        log.info("log_wilderness_enabled", "Wilderness Revert task enabled. Reverting changes older than {HOURS} hours.", "HOURS", String.valueOf(hours));
    }

    @Override
    public void run() {
        if (!supported) {
            return;
        }

        // Since this class only proceeds if dataStore is an instance of SQLDataStore, 
        // we can safely call the IDataStore method.
        if (revertBatchSize <= 0) {
            return;
        }

        // This whole operation runs asynchronously (as scheduled in AegisGuard.java)
        try {
            long checkTime = System.currentTimeMillis() - revertBeforeTimestamp;
            
            // FIX: Call the method via the interface (dataStore), not a concrete field (sqlStore).
            dataStore.revertWildernessBlocks(checkTime, revertBatchSize);
            
        } catch (Exception e) {
            log.severe("log_wilderness_batch_failed", "Wilderness revert batch failed; no successful completion was recorded for this batch: {ERROR}", e);
        }
    }
}
