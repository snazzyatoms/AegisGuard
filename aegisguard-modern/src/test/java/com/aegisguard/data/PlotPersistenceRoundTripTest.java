package com.aegisguard.data;

import org.junit.jupiter.api.Test;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;

/**
 * Regression: the SQL store previously read the flags/roles columns with ",":"/"-style
 * delimiters while {@link Plot#serializeFlags()} / {@link Plot#serializeRoles()} write
 * "k=v;k=v". Every flag (e.g. safe_zone) and every role silently dropped on each boot.
 * These tests pin the serializer/deserializer contract and the loader's call sites.
 */
class PlotPersistenceRoundTripTest {

    private static final Path JAVA = Path.of("src/main/java/com/aegisguard");

    @Test
    void flagsRoundTripPreservesEveryEntry() {
        Plot src = new Plot(UUID.randomUUID(), UUID.randomUUID(), "Owner", "world", 0, 0, 20, 20);
        src.setFlag("safe_zone", true);
        src.setFlag("mob_barrier", true);
        src.setFlag("pvp", false);

        String blob = src.serializeFlags();
        assertFalse(blob.isEmpty());
        // Serialized form must only contain delimiters the deserializer understands.
        assertFalse(blob.contains(","), "flags blob must not use ',' separators");
        assertFalse(blob.contains(":"), "flags blob must not use ':' separators");

        Plot dst = new Plot(UUID.randomUUID(), UUID.randomUUID(), "Owner", "world", 0, 0, 20, 20);
        dst.deserializeFlags(blob);
        assertTrue(dst.getFlag("safe_zone", false));
        assertTrue(dst.getFlag("mob_barrier", false));
        assertFalse(dst.getFlag("pvp", true));
        assertFalse(dst.getFlag("missing", false));
    }

    @Test
    void rolesRoundTripPreservesEveryMember() {
        UUID member = UUID.randomUUID();
        UUID guard = UUID.randomUUID();
        Plot src = new Plot(UUID.randomUUID(), UUID.randomUUID(), "Owner", "world", 0, 0, 20, 20);
        assertTrue(src.setRole(member, "farmer", false));
        assertTrue(src.setRole(guard, "guard", false));

        String blob = src.serializeRoles();
        assertFalse(blob.contains(","), "roles blob must not use ',' separators");
        assertFalse(blob.contains(":"), "roles blob must not use ':' separators");

        Plot dst = new Plot(UUID.randomUUID(), UUID.randomUUID(), "Owner", "world", 0, 0, 20, 20);
        dst.deserializeRoles(blob);
        assertEquals("farmer", dst.getRole(member));
        assertEquals("guard", dst.getRole(guard));
    }

    @Test
    void deserializersTolerateNullAndBlank() {
        Plot plot = new Plot(UUID.randomUUID(), UUID.randomUUID(), "Owner", "world", 0, 0, 20, 20);
        assertDoesNotThrow(() -> plot.deserializeFlags(null));
        assertDoesNotThrow(() -> plot.deserializeFlags(""));
        assertDoesNotThrow(() -> plot.deserializeRoles(null));
    }

    @Test
    void roleFlagsMultiEntryRoundTrip() {
        // Regression: serializeRoleFlags joins entries with ';' — the SQL settings blob
        // must escape that or entries past the first are dropped on load.
        Plot src = new Plot(UUID.randomUUID(), UUID.randomUUID(), "Owner", "world", 0, 0, 20, 20);
        src.setRoleFlagState("member", "build", com.aegisguard.flags.TriState.ALLOW);
        src.setRoleFlagState("member", "interact", com.aegisguard.flags.TriState.DENY);
        src.setRoleFlagState("guard", "pvp", com.aegisguard.flags.TriState.ALLOW);

        String blob = src.serializeRoleFlags();
        Plot dst = new Plot(UUID.randomUUID(), UUID.randomUUID(), "Owner", "world", 0, 0, 20, 20);
        dst.deserializeRoleFlags(blob);
        assertEquals(com.aegisguard.flags.TriState.ALLOW, dst.getRoleFlagState("member", "build"));
        assertEquals(com.aegisguard.flags.TriState.DENY, dst.getRoleFlagState("member", "interact"));
        assertEquals(com.aegisguard.flags.TriState.ALLOW, dst.getRoleFlagState("guard", "pvp"));
    }

    @Test
    void memberFlagsMultiEntryRoundTrip() {
        // #216: member-flag entries join with ';' and carry a UUID key — the same
        // escaping contract as roleFlags applies on the SQL settings blob.
        UUID member = UUID.randomUUID();
        Plot src = new Plot(UUID.randomUUID(), UUID.randomUUID(), "Owner", "world", 0, 0, 20, 20);
        src.setMemberFlagState(member, "build", com.aegisguard.flags.TriState.ALLOW);
        src.setMemberFlagState(member, "containers", com.aegisguard.flags.TriState.DENY);

        String blob = src.serializeMemberFlags();
        Plot dst = new Plot(UUID.randomUUID(), UUID.randomUUID(), "Owner", "world", 0, 0, 20, 20);
        dst.deserializeMemberFlags(blob);
        assertEquals(com.aegisguard.flags.TriState.ALLOW, dst.getMemberFlagState(member, "build"));
        assertEquals(com.aegisguard.flags.TriState.DENY, dst.getMemberFlagState(member, "containers"));
    }

    @Test
    void sqlSettingsCoversMemberFlags() throws Exception {
        String sql = Files.readString(JAVA.resolve("data/SQLDataStore.java"));
        assertTrue(sql.contains("\"memberFlags\""),
                "settings blob must persist member-flag overrides");
        assertTrue(sql.contains("plot.deserializeMemberFlags(value)"),
                "applySettings must hydrate member flags through Plot.deserializeMemberFlags");
    }

    @Test
    void sqlSettingsBlobEscapesSemicolons() throws Exception {
        String sql = Files.readString(JAVA.resolve("data/SQLDataStore.java"));
        assertTrue(sql.contains("splitSettings(settings)"),
                "applySettings must split on unescaped ';' only");
        assertTrue(sql.contains("unescapeSettingsValue"),
                "applySettings must reverse value escapes");
        assertTrue(sql.contains("replace(\";\", \"\\\\;\")"),
                "serializeSettings must escape ';' inside values");
    }

    @Test
    void sqlSettingsCoversWarpCategoryAndGroup() throws Exception {
        String sql = Files.readString(JAVA.resolve("data/SQLDataStore.java"));
        // YML persists warp.warp-category and group.* — SQL must not drop them.
        for (String key : new String[]{"warpCategory", "groupEnabled", "groupTreasury", "groupId", "groupName"}) {
            assertTrue(sql.contains("\"" + key + "\""), "settings blob missing " + key);
        }
    }


    @Test
    void sqlAuctionBlobRoundTrips() throws Exception {
        // #222 — the listing itself must persist: active flag, start price,
        // and end time beside the bid, with matching parse cases.
        String sql = Files.readString(JAVA.resolve("data/SQLDataStore.java"));
        for (String key : new String[]{"auctionActive", "auctionStart", "auctionEnd", "auctionExtensions"}) {
            assertTrue(sql.contains("add.accept(\"" + key + "\""),
                    "settings blob missing " + key);
            assertTrue(sql.contains("case \"" + key + "\" ->"),
                    "settings parser missing " + key);
        }
    }

    @Test
    void sqlLoaderUsesCanonicalDeserializers() throws Exception {
        String sql = Files.readString(JAVA.resolve("data/SQLDataStore.java"));
        assertTrue(sql.contains("plot.deserializeFlags("),
                "SQLDataStore must hydrate flags through Plot.deserializeFlags");
        assertTrue(sql.contains("plot.deserializeRoles("),
                "SQLDataStore must hydrate roles through Plot.deserializeRoles");
        assertFalse(sql.contains("flagsStr.split(\",\")"),
                "SQLDataStore must not parse the flags column with comma/colon delimiters");
        assertFalse(sql.contains("rolesStr.split(\",\")"),
                "SQLDataStore must not parse the roles column with comma/colon delimiters");
    }

    @Test
    void sqlPurchasePayerBlobRoundTrips() throws Exception {
        // #212 — the payer must be written beside price/currency, and the
        // loader must apply it order-robustly (blob keys may arrive in any
        // order, so every purchase case re-applies the full triple).
        String sql = Files.readString(JAVA.resolve("data/SQLDataStore.java"));
        assertTrue(sql.contains("add.accept(\"purchasePayer\", plot.getPurchasePayer().toString())"),
                "settings blob must persist purchasePayer");
        assertTrue(sql.contains("case \"purchasePayer\" ->"),
                "settings parser must handle purchasePayer");
        assertTrue(sql.contains("UUID.fromString(value.trim())"),
                "purchasePayer must parse as a UUID, leniently");
    }

    @Test
    void plotPurchaseRecordRoundTripsPayerPriceCurrency() {
        // The record itself is the single source of truth every store writes
        // from and every refund gate reads.
        UUID payer = UUID.randomUUID();
        Plot plot = new Plot(UUID.randomUUID(), UUID.randomUUID(), "Owner", "world", 0, 0, 16, 16);
        plot.recordPurchase(200.0, "VAULT", payer);
        Plot.PurchaseRecord record = plot.purchaseRecord();
        assertEquals(200.0, record.price());
        assertEquals("VAULT", record.currency());
        assertEquals(payer, record.payer());

        Plot restored = new Plot(UUID.randomUUID(), UUID.randomUUID(), "Owner", "world", 0, 0, 16, 16);
        restored.restorePurchaseRecord(record);
        assertEquals(payer, restored.getPurchasePayer());
        assertEquals(200.0, restored.getPurchasePrice());
        assertEquals("VAULT", restored.getPurchaseCurrency());
    }
}
