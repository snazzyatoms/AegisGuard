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
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNull;

/**
 * The entity ward table. A type the animals, container, or decor handlers
 * already protect must not fall through to {@link ProtectedEntities.Category#OTHER}.
 */
class ProtectedEntitiesTest {

    @Test
    void handledTypesKeepTheirCategory() {
        assertCategory(EntityType.MINECART_CHEST, ProtectedEntities.Category.CONTAINER_VEHICLE);
        assertCategory(EntityType.MINECART_HOPPER, ProtectedEntities.Category.CONTAINER_VEHICLE);
        assertCategory(EntityType.CHEST_BOAT, ProtectedEntities.Category.CONTAINER_VEHICLE);
        assertCategory(EntityType.VILLAGER, ProtectedEntities.Category.VILLAGER);
        assertCategory(EntityType.WANDERING_TRADER, ProtectedEntities.Category.VILLAGER);
        assertCategory(EntityType.IRON_GOLEM, ProtectedEntities.Category.GOLEM);
        assertCategory(EntityType.ALLAY, ProtectedEntities.Category.ANIMAL);
        assertCategory(EntityType.ARMOR_STAND, ProtectedEntities.Category.ARMOR_STAND);
        assertCategory(EntityType.ITEM_FRAME, ProtectedEntities.Category.ITEM_FRAME);
        assertCategory(EntityType.GLOW_ITEM_FRAME, ProtectedEntities.Category.ITEM_FRAME);
        assertCategory(EntityType.COW, ProtectedEntities.Category.ANIMAL);
        assertCategory(EntityType.SHEEP, ProtectedEntities.Category.ANIMAL);
        assertCategory(EntityType.HORSE, ProtectedEntities.Category.ANIMAL);
    }

    @Test
    void mustProtectListIsNeverOther() {
        EntityType[] mustProtect = {
                EntityType.MINECART_CHEST,
                EntityType.MINECART_HOPPER,
                EntityType.CHEST_BOAT,
                EntityType.VILLAGER,
                EntityType.WANDERING_TRADER,
                EntityType.IRON_GOLEM,
                EntityType.ALLAY,
                EntityType.ARMOR_STAND,
                EntityType.ITEM_FRAME,
                EntityType.GLOW_ITEM_FRAME,
                EntityType.COW,
                EntityType.SHEEP,
                EntityType.HORSE
        };
        for (EntityType type : mustProtect) {
            assertNotEquals(ProtectedEntities.Category.OTHER, ProtectedEntities.classify(type), type.name());
        }
    }

    @Test
    void permissionsFollowTheCategory() {
        assertEquals("CONTAINERS", ProtectedEntities.Category.CONTAINER_VEHICLE.permission());
        assertEquals("ANIMALS", ProtectedEntities.Category.ANIMAL.permission());
        assertEquals("ANIMALS", ProtectedEntities.Category.VILLAGER.permission());
        assertEquals("ANIMALS", ProtectedEntities.Category.GOLEM.permission());
        assertEquals("DECOR", ProtectedEntities.Category.ARMOR_STAND.permission());
        assertEquals("DECOR", ProtectedEntities.Category.ITEM_FRAME.permission());
        assertNull(ProtectedEntities.Category.OTHER.permission());
    }

    @Test
    void everyEntityTypeMatchesTheWardItAlreadyHad() {
        for (EntityType type : EntityType.values()) {
            assertEquals(expected(type.getEntityClass()), ProtectedEntities.classify(type), type.name());
        }
    }

    private static void assertCategory(EntityType type, ProtectedEntities.Category category) {
        assertEquals(category, ProtectedEntities.classify(type), type.name());
    }

    /**
     * The classification the old instanceof checks produced, written against
     * the Bukkit interfaces rather than {@link ProtectedEntities#classify}.
     */
    private static ProtectedEntities.Category expected(Class<? extends Entity> entityClass) {
        if (entityClass == null) {
            return ProtectedEntities.Category.OTHER;
        }
        if (StorageMinecart.class.isAssignableFrom(entityClass)
                || HopperMinecart.class.isAssignableFrom(entityClass)
                || ChestBoat.class.isAssignableFrom(entityClass)) {
            return ProtectedEntities.Category.CONTAINER_VEHICLE;
        }
        if (ArmorStand.class.isAssignableFrom(entityClass)) {
            return ProtectedEntities.Category.ARMOR_STAND;
        }
        if (ItemFrame.class.isAssignableFrom(entityClass)) {
            return ProtectedEntities.Category.ITEM_FRAME;
        }
        if (AbstractVillager.class.isAssignableFrom(entityClass)) {
            return ProtectedEntities.Category.VILLAGER;
        }
        if (Golem.class.isAssignableFrom(entityClass)) {
            return ProtectedEntities.Category.GOLEM;
        }
        if (Allay.class.isAssignableFrom(entityClass)
                || Animals.class.isAssignableFrom(entityClass)
                || Tameable.class.isAssignableFrom(entityClass)
                || WaterMob.class.isAssignableFrom(entityClass)) {
            return ProtectedEntities.Category.ANIMAL;
        }
        return ProtectedEntities.Category.OTHER;
    }
}
