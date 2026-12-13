package com.aegisguard.protection;

import org.bukkit.entity.AbstractVillager;
import org.bukkit.entity.Allay;
import org.bukkit.entity.Animals;
import org.bukkit.entity.ArmorStand;
import org.bukkit.entity.ChestBoat;
import org.bukkit.entity.Entity;
import org.bukkit.entity.EntityType;
import org.bukkit.entity.Golem;
import org.bukkit.entity.ItemFrame;
import org.bukkit.entity.Tameable;
import org.bukkit.entity.WaterMob;
import org.bukkit.entity.minecart.HopperMinecart;
import org.bukkit.entity.minecart.StorageMinecart;
import org.jetbrains.annotations.Nullable;

/**
 * One classification for entities the protection wards treat as a group.
 * Container vehicles need {@code CONTAINERS}. Animals, villagers, and golems
 * need {@code ANIMALS} — villagers, traders, golems, and allays do not all
 * implement {@link Animals}, which is why visitor kills were fixed type by
 * type. Armor stands and item frames need {@code DECOR}. Anything else is not
 * one of those wards.
 *
 * <p>The mapping follows the entity class, so a type that implements the same
 * interface as one already protected stays protected without a new switch arm.
 */
public final class ProtectedEntities {

    private ProtectedEntities() {}

    public enum Category {
        CONTAINER_VEHICLE,
        ANIMAL,
        VILLAGER,
        GOLEM,
        ARMOR_STAND,
        ITEM_FRAME,
        OTHER;

        /**
         * Permission token this category is checked against, or null when the
         * category is not a protected interaction.
         */
        public @Nullable String permission() {
            return switch (this) {
                case CONTAINER_VEHICLE -> "CONTAINERS";
                case ANIMAL, VILLAGER, GOLEM -> "ANIMALS";
                case ARMOR_STAND, ITEM_FRAME -> "DECOR";
                case OTHER -> null;
            };
        }
    }

    public static Category classify(@Nullable EntityType type) {
        if (type == null) {
            return Category.OTHER;
        }
        Class<? extends Entity> entityClass = type.getEntityClass();
        if (entityClass == null) {
            return Category.OTHER;
        }
        if (StorageMinecart.class.isAssignableFrom(entityClass)
                || HopperMinecart.class.isAssignableFrom(entityClass)
                || ChestBoat.class.isAssignableFrom(entityClass)) {
            return Category.CONTAINER_VEHICLE;
        }
        if (ArmorStand.class.isAssignableFrom(entityClass)) {
            return Category.ARMOR_STAND;
        }
        if (ItemFrame.class.isAssignableFrom(entityClass)) {
            return Category.ITEM_FRAME;
        }
        if (AbstractVillager.class.isAssignableFrom(entityClass)) {
            return Category.VILLAGER;
        }
        if (Golem.class.isAssignableFrom(entityClass)) {
            return Category.GOLEM;
        }
        if (Allay.class.isAssignableFrom(entityClass)
                || Animals.class.isAssignableFrom(entityClass)
                || Tameable.class.isAssignableFrom(entityClass)
                || WaterMob.class.isAssignableFrom(entityClass)) {
            return Category.ANIMAL;
        }
        return Category.OTHER;
    }
}
