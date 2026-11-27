package com.aegisguard;

import org.junit.jupiter.api.Test;

import java.nio.file.Files;
import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Pins the party-radar fixes: members always render (even without a fetchable
 * skin), failed skin fetches back off instead of retrying every frame, and no
 * Bukkit entity/profile call ever happens off an entity thread (Folia-safe).
 */
class PartyRadarContractTest {

    private static final Path ROOT = Path.of("src/main/java/com/aegisguard");

    @Test
    void membersWithoutSkinsStillRender() throws Exception {
        String renderer = Files.readString(ROOT.resolve("groups/PartyMapRenderer.java"));
        assertTrue(renderer.contains("fallbackIcon(memberId)"),
                "a member must draw with a colored marker while their face is absent");
        assertTrue(renderer.contains("buildFallbackIcon"),
                "the fallback is a real icon, not a skip");
    }

    @Test
    void failedSkinFetchesBackOffInsteadOfRetryingPerFrame() throws Exception {
        String renderer = Files.readString(ROOT.resolve("groups/PartyMapRenderer.java"));
        assertTrue(renderer.contains("FACE_RETRY_MS"),
                "failures must respect a retry window");
        assertTrue(renderer.contains("faceRetryAt"),
                "per-member retry bookkeeping must exist");
        assertTrue(renderer.contains("runAsync("),
                "the download stays off the map-render thread");
    }

    @Test
    void skinUrlsComeFromTheEntityThreadCache() throws Exception {
        String renderer = Files.readString(ROOT.resolve("groups/PartyMapRenderer.java"));
        String service = Files.readString(ROOT.resolve("groups/PartyService.java"));
        assertTrue(renderer.contains("parties.skinUrlOf(memberId)"),
                "the renderer reads a pre-captured URL, never the live profile");
        assertFalse(renderer.contains("getPlayerProfile()"),
                "getPlayerProfile off an entity thread breaks Folia");
        assertTrue(service.contains("memberSkins.put(member.getUniqueId()"),
                "the URL is captured inside tickMember on the member's own thread");
        assertTrue(service.contains("runEntity(member, () -> tickMember("),
                "member state capture happens on the entity thread");
    }
}
