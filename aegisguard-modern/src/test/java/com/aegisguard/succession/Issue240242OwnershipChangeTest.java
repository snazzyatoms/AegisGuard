package com.aegisguard.succession;

import com.aegisguard.AegisGuard;
import com.aegisguard.config.Modules;
import com.aegisguard.data.Plot;
import com.aegisguard.market.PlotAuctionService;
import com.aegisguard.succession.SuccessionService.Kind;
import com.aegisguard.succession.SuccessionService.Outcome;
import com.aegisguard.succession.SuccessionService.PendingRollback;
import com.aegisguard.territory.OwnershipChange;
import com.aegisguard.territory.PlotEscrow;
import com.aegisguard.territory.TerritoryLifeService;
import com.aegisguard.testkit.FakeDataStore;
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
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import java.util.stream.Stream;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.mockStatic;
import static org.mockito.Mockito.never;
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

    // ----- #273: plot lock spans the handoff; restore never re-bans the owner --

    @Test
    void issue273PlotLockStaysHeldAcrossTheFullHandoff() throws Exception {
        PlotAuctionService auctions = new PlotAuctionService(plugin);
        when(plugin.auctions()).thenReturn(auctions);
        when(plugin.plotEscrow()).thenReturn(new PlotEscrow(plugin));

        List<String> leaks = new ArrayList<>();
        AtomicBoolean swapStarted = new AtomicBoolean();
        AtomicInteger savesAfterSwap = new AtomicInteger();
        AtomicBoolean settled = new AtomicBoolean();
        FakeDataStore probing = new FakeDataStore() {
            @Override
            public void changePlotOwner(Plot target, UUID newOwner, String newOwnerName) {
                probeHeld(leaks, "changePlotOwner", auctions, plot.getPlotId());
                swapStarted.set(true);
                super.changePlotOwner(target, newOwner, newOwnerName);
            }

            @Override
            public void savePlot(Plot target) {
                probeHeld(leaks, "savePlot", auctions, plot.getPlotId());
                if (swapStarted.get()) savesAfterSwap.incrementAndGet();
                super.savePlot(target);
            }
        };
        when(plugin.store()).thenReturn(probing);
        doAnswer(invocation -> {
            settled.set(true);
            probeHeld(leaks, "settleTenants", auctions, plot.getPlotId());
            return null;
        }).when(life).settleTenants(any(), any());

        plot.setForSale(true, 80.0);
        plot.setForAuction(true);

        OwnershipChange.Result res = new OwnershipChange(plugin).change(
                plot, buyer, "Buyer", seller,
                OwnershipChange.Reason.GIFT, OwnershipChange.Options.none());

        assertEquals(OwnershipChange.Result.DONE, res);
        assertEquals(List.of(), leaks, "a second thread must not take the plot lock during the handoff");
        assertTrue(settled.get(), "escrow settlement runs while the outer hold is still taken");
        assertTrue(swapStarted.get());
        assertTrue(savesAfterSwap.get() >= 2,
                "changePlotOwner and the final savePlot both run under the held lock");
        assertEquals(buyer, plot.getOwner());
        assertFalse(plot.isForSale());
        assertFalse(plot.isForAuction(), "re-entrant clearAuction must run under the same hold");
        assertTrue(otherThreadAcquired(auctions, plot.getPlotId()),
                "the finally unlock must release the hold change() took");
    }

    @Test
    void issue273BusyPlotLockRefusesWithoutMutation() throws Exception {
        PlotAuctionService auctions = new PlotAuctionService(plugin);
        when(plugin.auctions()).thenReturn(auctions);
        PlotEscrow escrow = mock(PlotEscrow.class);
        when(escrow.settleBeforeOwnershipChange(any(), any(), anyString()))
                .thenReturn(PlotEscrow.Result.SETTLED);
        when(plugin.plotEscrow()).thenReturn(escrow);

        UUID renter = UUID.randomUUID();
        UUID banned = UUID.randomUUID();
        plot.setForSale(true, 80.0);
        plot.setForRent(true, 12.0);
        plot.setRenter(renter, System.currentTimeMillis() + 86_400_000L);
        plot.setForAuction(true);
        plot.addBan(banned, seller);
        int saves = TestPlugin.store(plugin).saved().size();

        CountDownLatch held = new CountDownLatch(1);
        CountDownLatch release = new CountDownLatch(1);
        AtomicBoolean holderLocked = new AtomicBoolean();
        Thread holder = new Thread(() -> {
            holderLocked.set(auctions.tryLockPlot(plot.getPlotId()));
            held.countDown();
            try {
                release.await(15, TimeUnit.SECONDS);
            } catch (InterruptedException ie) {
                Thread.currentThread().interrupt();
            } finally {
                if (holderLocked.get()) auctions.unlockPlot(plot.getPlotId());
            }
        }, "plot-lock-holder");
        holder.start();
        assertTrue(held.await(5, TimeUnit.SECONDS));
        assertTrue(holderLocked.get());

        OwnershipChange.Result res;
        try {
            res = new OwnershipChange(plugin).change(
                    plot, buyer, "Buyer", seller,
                    OwnershipChange.Reason.GIFT, new OwnershipChange.Options(true, true));
        } finally {
            release.countDown();
            holder.join(5_000);
        }

        assertEquals(OwnershipChange.Result.BUSY, res);
        assertFalse(holder.isAlive(), "the holder must release the plot lock");
        assertEquals(seller, plot.getOwner());
        assertTrue(plot.isForSale());
        assertEquals(80.0, plot.getSalePrice());
        assertTrue(plot.isForRent());
        assertEquals(renter, plot.getCurrentRenter());
        assertTrue(plot.isForAuction());
        assertTrue(plot.isBanned(banned));
        assertEquals(seller, plot.getBanIssuers().get(banned));
        assertEquals(saves, TestPlugin.store(plugin).saved().size(), "a busy lock must not save the plot");
        verify(escrow, never()).settleBeforeOwnershipChange(any(), any(), anyString());
        verify(life, never()).clearOffer(any());
    }

    @Test
    void issue273KeepBansDoesNotRebanTheNewOwner() {
        PlotAuctionService auctions = new PlotAuctionService(plugin);
        when(plugin.auctions()).thenReturn(auctions);
        when(plugin.plotEscrow()).thenReturn(new PlotEscrow(plugin));

        UUID other = UUID.randomUUID();
        UUID bystander = UUID.randomUUID();
        // Incoming owner was banned, and is also the issuer of someone else's ban.
        plot.addBan(buyer, seller);
        plot.addBan(other, buyer);
        plot.addBan(bystander, seller);
        plot.setForSale(true, 15.0);

        OwnershipChange.Result res = new OwnershipChange(plugin).change(
                plot, buyer, "Buyer", seller,
                OwnershipChange.Reason.SUCCESSION, new OwnershipChange.Options(true, false));

        assertEquals(OwnershipChange.Result.DONE, res);
        assertEquals(buyer, plot.getOwner());
        assertFalse(plot.isBanned(buyer), "keepBans must not put the new owner back on the ban list");
        assertFalse(plot.getBanIssuers().containsKey(buyer),
                "keepBans must not restore a ban-issuer entry for the new owner");
        assertTrue(plot.isBanned(other));
        assertEquals(buyer, plot.getBanIssuers().get(other),
                "an issuer who is the new owner still stands for everyone else");
        assertTrue(plot.isBanned(bystander));
        assertEquals(seller, plot.getBanIssuers().get(bystander));
        assertFalse(plot.isForSale());
        assertTrue(otherThreadAcquiredQuietly(auctions, plot.getPlotId()));
    }

    /** @return true when a different thread acquired {@code plotId}'s lock */
    private static boolean otherThreadAcquired(PlotAuctionService auctions, UUID plotId)
            throws InterruptedException {
        AtomicBoolean acquired = new AtomicBoolean();
        AtomicReference<Throwable> failure = new AtomicReference<>();
        Thread probe = new Thread(() -> {
            try {
                if (auctions.tryLockPlot(plotId)) {
                    acquired.set(true);
                    auctions.unlockPlot(plotId);
                }
            } catch (Throwable t) {
                failure.set(t);
            }
        }, "plot-lock-probe");
        probe.start();
        probe.join(5_000);
        if (probe.isAlive()) {
            probe.interrupt();
            throw new AssertionError("plot lock probe blocked");
        }
        if (failure.get() != null) throw new AssertionError(failure.get());
        return acquired.get();
    }

    private static void probeHeld(List<String> leaks, String phase,
                                  PlotAuctionService auctions, UUID plotId) {
        try {
            if (otherThreadAcquired(auctions, plotId)) leaks.add(phase);
        } catch (InterruptedException ie) {
            Thread.currentThread().interrupt();
            leaks.add(phase + ":interrupted");
        }
    }

    private static boolean otherThreadAcquiredQuietly(PlotAuctionService auctions, UUID plotId) {
        try {
            return otherThreadAcquired(auctions, plotId);
        } catch (InterruptedException ie) {
            Thread.currentThread().interrupt();
            return false;
        }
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
