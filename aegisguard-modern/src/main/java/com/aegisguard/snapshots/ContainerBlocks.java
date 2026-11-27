package com.aegisguard.snapshots;

import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.block.Block;
import org.bukkit.block.BlockState;
import org.bukkit.block.Chest;
import org.bukkit.inventory.BlockInventoryHolder;
import org.bukkit.inventory.Inventory;
import org.bukkit.inventory.ItemStack;

import java.util.Map;

/**
 * Live-container handling shared by both build engines for owner self-restores
 * ({@link BuildBackupService.ContainerPolicy#KEEP_LIVE}). Holds no WorldEdit references so
 * the native engine can use it on servers without WorldEdit. All calls must run on the
 * thread that owns the block's region.
 */
final class ContainerBlocks {
    private ContainerBlocks() { }

    /** Cheap name filter so the full block-state lookup only runs on blocks that can hold items. */
    static boolean mayHoldItems(Material type) {
        if (type == null) return false;
        String name = type.name();
        return name.endsWith("CHEST") || name.endsWith("SHULKER_BOX") || name.equals("BARREL")
                || name.endsWith("FURNACE") || name.equals("SMOKER") || name.equals("HOPPER")
                || name.equals("DROPPER") || name.equals("DISPENSER") || name.equals("BREWING_STAND")
                || name.equals("CHISELED_BOOKSHELF") || name.equals("DECORATED_POT")
                || name.equals("CRAFTER") || name.equals("LECTERN");
    }

    /**
     * Copies a live container's items and empties it, so overwriting the block can neither
     * destroy nor duplicate them. Chests use their own half only — a double chest's combined
     * inventory would otherwise be captured twice.
     */
    static void captureAndClear(Block block, Map<Block, ItemStack[]> live) {
        if (block == null || live.containsKey(block) || !mayHoldItems(block.getType())) return;
        Inventory inventory = blockInventory(block);
        if (inventory == null) return;
        ItemStack[] contents = inventory.getContents();
        ItemStack[] copy = new ItemStack[contents.length];
        boolean any = false;
        for (int i = 0; i < contents.length; i++) {
            if (contents[i] == null || contents[i].getType() == Material.AIR) continue;
            copy[i] = contents[i].clone();
            any = true;
        }
        if (!any) return;
        live.put(block, copy);
        inventory.clear();
    }

    /** Puts captured items back where a matching container still stands; otherwise drops them in place. */
    static void returnLive(Map<Block, ItemStack[]> live) {
        for (Map.Entry<Block, ItemStack[]> entry : live.entrySet()) {
            Block block = entry.getKey();
            Inventory inventory = mayHoldItems(block.getType()) ? blockInventory(block) : null;
            if (inventory != null && inventory.getSize() == entry.getValue().length) {
                inventory.setContents(entry.getValue());
                continue;
            }
            Location drop = block.getLocation().add(0.5D, 0.5D, 0.5D);
            for (ItemStack item : entry.getValue()) {
                if (item != null && item.getType() != Material.AIR) block.getWorld().dropItemNaturally(drop, item);
            }
        }
        live.clear();
    }

    static Inventory blockInventory(Block block) {
        BlockState state = block.getState();
        if (state instanceof Chest chest) return chest.getBlockInventory();
        if (state instanceof BlockInventoryHolder holder) return holder.getInventory();
        return null;
    }
}
