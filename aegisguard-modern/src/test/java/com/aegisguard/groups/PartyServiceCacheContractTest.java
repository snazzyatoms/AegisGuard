package com.aegisguard.groups;

import com.aegisguard.AegisGuard;
import com.aegisguard.scheduler.AegisScheduler;
import com.aegisguard.util.ConsoleMessages;
import org.bukkit.Location;
import org.bukkit.World;
import org.bukkit.configuration.file.YamlConfiguration;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.lang.reflect.ParameterizedType;
import java.lang.reflect.Type;
import java.nio.file.Path;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/**
 * A UUID-keyed cache on {@link PartyService} must be empty after
 * {@code forgetMember} and {@code shutdown}. Preference maps are persisted
 * player settings and are the only exception.
 */
class PartyServiceCacheContractTest {

    private static final Set<String> PREFERENCE_MAPS = Set.of("trackPref", "hidePref");

    private static final Set<String> FORGET_MEMBER_MAPS = Set.of(
            "lastPositions", "memberHealth", "lastPingAt",
            "memberNames", "memberSkins", "lastInviteAt");

    @TempDir
    Path temp;

    @Test
    void forgetMemberAndShutdownEmptyEveryMemberCache() throws Exception {
        AegisGuard plugin = mock(AegisGuard.class);
        YamlConfiguration config = new YamlConfiguration();
        config.set("party.enabled", true);
        when(plugin.getConfig()).thenReturn(config);
        when(plugin.getDataFolder()).thenReturn(temp.toFile());
        when(plugin.scheduler()).thenReturn(mock(AegisScheduler.class));
        when(plugin.console()).thenReturn(mock(ConsoleMessages.class));
        PartyService service = new PartyService(plugin);

        UUID sentinel = UUID.randomUUID();
        World world = mock(World.class);
        Party party = new Party(sentinel, "Cache");
        for (Field field : PartyService.class.getDeclaredFields()) {
            if (!uuidKeyed(field)) continue;
            if (PREFERENCE_MAPS.contains(field.getName())) continue;
            field.setAccessible(true);
            Object key = "parties".equals(field.getName()) ? party.getPartyId() : sentinel;
            Object holder = field.get(service);
            if (holder instanceof Map<?, ?> map) {
                @SuppressWarnings("unchecked")
                Map<Object, Object> writable = (Map<Object, Object>) map;
                writable.put(key, valueFor(field.getName(), party, world));
            } else if (holder instanceof com.aegisguard.util.CooldownMap<?> cooldowns) {
                @SuppressWarnings("unchecked")
                com.aegisguard.util.CooldownMap<Object> writable =
                        (com.aegisguard.util.CooldownMap<Object>) cooldowns;
                writable.entries().put(key, 5L);
            }
        }
        assertNotEmpty(service, "memberNames");

        Method forgetMember = PartyService.class.getDeclaredMethod("forgetMember", UUID.class);
        forgetMember.setAccessible(true);
        forgetMember.invoke(service, sentinel);

        for (String name : FORGET_MEMBER_MAPS) {
            assertFalse(contains(service, name, sentinel), name + " still holds the member after forgetMember");
        }

        service.shutdown();

        for (Field field : PartyService.class.getDeclaredFields()) {
            if (!uuidKeyed(field)) continue;
            if (PREFERENCE_MAPS.contains(field.getName())) continue;
            field.setAccessible(true);
            Object holder = field.get(service);
            if (holder instanceof Map<?, ?> map) {
                assertTrue(map.isEmpty(), field.getName() + " survived forgetMember and shutdown");
            } else if (holder instanceof com.aegisguard.util.CooldownMap<?> cooldowns) {
                assertEquals(0, cooldowns.size(), field.getName() + " survived forgetMember and shutdown");
            }
        }
        assertNotNull(world);
    }

    private static boolean uuidKeyed(Field field) {
        Type generic = field.getGenericType();
        if (!(generic instanceof ParameterizedType parameterized)) return false;
        Type[] args = parameterized.getActualTypeArguments();
        return args.length > 0 && args[0] == UUID.class;
    }

    private static Object valueFor(String name, Party party, World world) {
        return switch (name) {
            case "partyByPlayer", "parties" -> party;
            case "remotePresence" -> new PartyService.RemoteMember("n", "srv", false, 1L);
            case "lastPositions" -> new Location(world, 1, 2, 3);
            case "memberHealth" -> 10.0d;
            case "lastInviteAt", "lastPingAt" -> 5L;
            default -> "cached";
        };
    }

    private static boolean contains(PartyService service, String name, UUID id) throws Exception {
        Field field = PartyService.class.getDeclaredField(name);
        field.setAccessible(true);
        Object holder = field.get(service);
        if (holder instanceof Map<?, ?> map) return map.containsKey(id);
        if (holder instanceof com.aegisguard.util.CooldownMap<?> cooldowns) return cooldowns.entries().containsKey(id);
        return false;
    }

    private static void assertNotEmpty(PartyService service, String name) throws Exception {
        Field field = PartyService.class.getDeclaredField(name);
        field.setAccessible(true);
        Object holder = field.get(service);
        if (holder instanceof Map<?, ?> map) {
            assertFalse(map.isEmpty(), name);
        } else if (holder instanceof com.aegisguard.util.CooldownMap<?> cooldowns) {
            assertFalse(cooldowns.size() == 0, name);
        }
    }

}
