package com.aegisguard.protection;

import org.bukkit.event.EventHandler;
import org.bukkit.event.entity.AreaEffectCloudApplyEvent;
import org.bukkit.event.entity.EntityCombustByEntityEvent;
import org.bukkit.event.entity.EntityDamageByEntityEvent;
import org.bukkit.event.entity.LingeringPotionSplashEvent;
import org.bukkit.event.entity.PotionSplashEvent;
import org.junit.jupiter.api.Test;

import java.lang.reflect.Method;
import java.util.HashSet;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Reflection over the compiled listener, not source text. Deleting a combat
 * path fails the build.
 */
class PvpHandlerCoverageTest {

    @Test
    void combatListenersStayRegistered() {
        Set<Class<?>> handled = new HashSet<>();
        for (Method method : ProtectionManager.class.getDeclaredMethods()) {
            if (method.getAnnotation(EventHandler.class) == null || method.getParameterCount() == 0) {
                continue;
            }
            handled.add(method.getParameterTypes()[0]);
        }
        assertTrue(handled.contains(EntityDamageByEntityEvent.class), "melee, projectiles, TNT, pets, crystals");
        assertTrue(handled.contains(PotionSplashEvent.class), "splash potions");
        assertTrue(handled.contains(LingeringPotionSplashEvent.class), "lingering potion splash");
        assertTrue(handled.contains(AreaEffectCloudApplyEvent.class), "lingering cloud apply");
        assertTrue(handled.contains(EntityCombustByEntityEvent.class), "flame and fire aspect");
    }
}
