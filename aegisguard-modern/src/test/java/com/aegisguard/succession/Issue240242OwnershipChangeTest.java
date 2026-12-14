package com.aegisguard.succession;

import com.aegisguard.AegisGuard;
import com.aegisguard.config.Modules;
import com.aegisguard.data.Plot;
import com.aegisguard.succession.SuccessionService.Kind;
import com.aegisguard.succession.SuccessionService.Outcome;
import com.aegisguard.succession.SuccessionService.PendingRollback;
import com.aegisguard.territory.OwnershipChange;
import com.aegisguard.territory.PlotEscrow;
import com.aegisguard.territory.TerritoryLifeService;
import com.aegisguard.testkit.TestPlugin;
import org.bukkit.Bukkit;
import org.bukkit.OfflinePlayer;
import org.bukkit.entity.Player;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.mockito.MockedStatic;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Set;
import java.util.UUID;
import java.util.stream.Stream;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.mockStatic;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * #240: a gifted plot's rollback window is staff-only (the giver cannot undo a
 * sale); #242: assume/rollback run the shared settle-and-change-owner path so
 * auctions, listings, renters and bans behave like every other handoff.
 */
class Issue240242OwnershipChangeTest {

    @TempDir
    Path dataFolder;

    private AegisGuard plugin;
    private SuccessionService succession;
    private TerritoryLifeService life;
    private MockedStatic<Bukkit> bukkit;

    private UUID seller;
    private UUID buyer;
    private Player sellerPlayer;
    private Player buyerPlayer;
    private Player staffPlayer;
    private Plot plot;

    @BeforeEach
    void setUp() {
        plugin = TestPlugin.create(dataFolder);
        Modules modules = Modules.of(plugin.getConfig());
        when(plugin.modules()).thenReturn(modules);
        succession = new SuccessionService(plugin);
        when(plugin.succession()).thenReturn(succession);
        when(plugin.ownershipChange()).thenReturn(new OwnershipChange(plugin));
        when(plugin.plotEscrow()).thenReturn(null);
        life = mock(TerritoryLifeService.class);
        when(plugin.territoryLife()).thenReturn(life);

        seller = UUID.randomUUID();
        buyer = UUID.randomUUID();
        sellerPlayer = player(seller, "Seller");
        buyerPlayer = player(buyer, "Buyer");
        staffPlayer = player(UUID.randomUUID(), "Staff");
        when(plugin.isAdmin(staffPlayer)).thenReturn(true);

        plot = new Plot(UUID.randomUUID(), seller, "Seller", "world", 0, 0, 16, 16);
        plugin.store().savePlot(plot);

        bukkit = mockStatic(Bukkit.class);
        bukkit.when(() -> Bukkit.getPlayer(any(UUID.class))).thenReturn(null);
    }

    @AfterEach
    void tearDown() {
        if (bukkit != null) bukkit.close();
    }

    private static Player player(UUID id, String name) {
        Player p = mock(Player.class);
        when(p.getUniqueId()).thenReturn(id);
        when(p.getName()).thenReturn(name);
        return p;
    }

    private void recordGift() {
        succession.recordTransfer(plot, seller, "Seller", buyer, sellerPlayer, Kind.GIFT);
        plot.setOwner(buyer); // hand the plot over as the GUI path does
    }

    // ----- #240: gift rollback authorization matrix -------------------------

    @Test
    void giverCannotRollbackTheirOwnGift() {
        recordGift();
        assertEquals(Outcome.STAFF_ONLY, succession.rollback(sellerPlayer, plot));
        assertEquals(buyer, plot.getOwner());
    }

    @Test
    void staffCanRollbackAGiftAndTheRecipientIsNotified() {
        recordGift();
        assertEquals(Outcome.DONE, succession.rollback(staffPlayer, plot));
        assertEquals(seller, plot.getOwner());
        verify(life).queueNoticeKey(eq(buyer), eq("succession_rollback_recipient_notice"), any(), any());
    }

    @Test
    void optInConfigRestoresGiverRollback() {
        plugin.getConfig().set("succession.rollback.allow_previous_owner_on_gift", true);
        recordGift();
        assertEquals(Outcome.DONE, succession.rollback(sellerPlayer, plot));
        assertEquals(seller, plot.getOwner());
    }

    @Test
    void rollbackMatrixCoversEveryKind() {
        // A new PendingRollback.Kind must declare its rule — extend the matrix.
        assertEquals(Set.of(Kind.GIFT, Kind.SUCCESSION), Set.of(Kind.values()));

        for (Kind kind : Kind.values()) {
            assertTrue(SuccessionService.mayRollback(kind, true, false, false),
                    kind + ": staff may always roll back");
            assertTrue(SuccessionService.mayRollback(kind, false, true, true),
                    kind + ": previous owner under the opt-in");
            assertFalse(SuccessionService.mayRollback(kind, false, false, false),
                    kind + ": a stranger may never roll back");
        }
        // The divergent rules — the whole point of the kind split.
        assertFalse(SuccessionService.mayRollback(Kind.GIFT, false, true, false));
        assertTrue(SuccessionService.mayRollback(Kind.SUCCESSION, false, true, false));
    }

    // ----- #242: every handoff settles escrow/listings and keeps bans --------

    @Test
    void assumeClearsListingsAndRenterButKeepsBans() {
        UUID heir = UUID.randomUUID();
        UUID banned = UUID.randomUUID();
        UUID member = UUID.randomUUID();
        plot.setHeir(heir);
        plot.addBan(banned, seller);
        plot.setRole(member, "member");
        plot.setForSale(true, 500.0);
        plot.setForRent(true, 10.0);

        OfflinePlayer inactiveOwner = mock(OfflinePlayer.class);
        when(inactiveOwner.getLastPlayed()).thenReturn(1L);
        bukkit.when(() -> Bukkit.getOfflinePlayer(seller)).thenReturn(inactiveOwner);
        Player heirPlayer = player(heir, "Heir");

        assertEquals(Outcome.DONE, succession.assume(heirPlayer, plot));

        assertEquals(heir, plot.getOwner());
        assertFalse(plot.isForSale(), "sale listing must close on inheritance");
        assertFalse(plot.isForRent(), "rental listing must close on inheritance");
        assertTrue(plot.isBanned(banned), "the old owner's bans carry over (#242)");
        assertEquals(seller, plot.getBanIssuers().get(banned));
        assertFalse(plot.getPlayerRoles().containsKey(member), "members reset by default");
        assertEquals("co_owner", plot.getPlayerRoles().get(seller), "previous owner locked as co-owner");
        assertTrue(plot.isMemberLocked(seller));
        assertEquals(null, plot.getHeir());
    }

    @Test
    void busyEscrowAbortsTheHandoff() {
        PlotEscrow escrow = mock(PlotEscrow.class);
        when(escrow.settleBeforeOwnershipChange(any(), any(), anyString()))
                .thenReturn(PlotEscrow.Result.BUSY);
        when(plugin.plotEscrow()).thenReturn(escrow);

        OwnershipChange svc = new OwnershipChange(plugin);
        OwnershipChange.Result res = svc.change(plot, buyer, "Buyer", seller,
                OwnershipChange.Reason.GIFT, OwnershipChange.Options.none());

        assertEquals(OwnershipChange.Result.BUSY, res);
        assertEquals(seller, plot.getOwner(), "a BUSY settle must leave ownership untouched");
    }

    @Test
    void rollbackSettlesAndKeepsBansPlacedByRecipient() {
        UUID banned = UUID.randomUUID();
        plot.setForSale(true, 42.0);
        recordGift();
        plot.addBan(banned, buyer); // the recipient banned someone while owning it

        assertEquals(Outcome.DONE, succession.rollback(staffPlayer, plot));
        assertEquals(seller, plot.getOwner());
        assertFalse(plot.isForSale());
        assertTrue(plot.isBanned(banned));
    }

    // ----- recurrence guard -------------------------------------------------

    @Test
    void changePlotOwnerCallersAreAllowListed() throws IOException {
        // Every ownership handoff goes through OwnershipChange; the allow-list
        // is paths that settle under their own lock (market sale, auction
        // settlement, server-zone conversion) plus the stores themselves.
        Set<String> allowed = Set.of(
                "OwnershipChange.java", "IDataStore.java", "YMLDataStore.java",
                "SQLDataStore.java", "PlotMarketGUI.java", "PlotAuctionService.java",
                "ConvertToServerGUI.java");
        try (Stream<Path> files = Files.walk(Path.of("src/main/java"))) {
            StringBuilder violations = new StringBuilder();
            for (Path f : files.filter(p -> p.toString().endsWith(".java")).sorted().toList()) {
                if (allowed.contains(f.getFileName().toString())) continue;
                if (Files.readString(f).contains("changePlotOwner(")) {
                    violations.append(f).append(System.lineSeparator());
                }
            }
            assertEquals("", violations.toString(),
                    "route ownership changes through OwnershipChange (#242)");
        }
    }
}
