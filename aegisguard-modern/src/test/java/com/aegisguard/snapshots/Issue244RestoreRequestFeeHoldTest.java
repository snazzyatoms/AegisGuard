package com.aegisguard.snapshots;

import com.aegisguard.AegisGuard;
import com.aegisguard.data.Plot;
import com.aegisguard.economy.EconomyManager;
import com.aegisguard.territory.TerritoryLifeService;
import com.aegisguard.testkit.FakeEconomy;
import com.aegisguard.testkit.TestPlugin;
import org.bukkit.Bukkit;
import org.bukkit.OfflinePlayer;
import org.bukkit.configuration.file.YamlConfiguration;
import org.bukkit.entity.Player;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.mockito.MockedStatic;

import java.lang.reflect.Method;
import java.nio.file.Path;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyDouble;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.atLeastOnce;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.mockStatic;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * #244 — a staff-restore fee is held when the request is filed. Every terminal
 * state either keeps that fee (approved) or returns it exactly once.
 */
class Issue244RestoreRequestFeeHoldTest {

    private static final double START = 100.0D;
    private static final double FEE = 12.5D;

    @TempDir Path dir;

    private FakeEconomy economy;
    private AegisGuard plugin;
    private MockedStatic<Bukkit> bukkit;
    private RestoreRequestService service;
    private SelfRestoreService selfRestore;
    private Player requester;
    private Player staff;
    private OfflinePlayer requesterOffline;
    private UUID requesterId;
    private UUID staffId;
    private Plot plot;

    @BeforeEach
    void setUp() {
        economy = new FakeEconomy();
        plugin = TestPlugin.create(dir, economy);
        doAnswer(inv -> "¤" + EconomyManager.formatPlain(inv.getArgument(0)))
                .when(economy.eco()).formatMoney(anyDouble());

        requesterId = UUID.randomUUID();
        staffId = UUID.randomUUID();
        requester = TestPlugin.onlinePlayer(requesterId, "Requester");
        staff = TestPlugin.onlinePlayer(staffId, "Mod");
        when(staff.hasPermission(any(String.class))).thenReturn(true);
        requesterOffline = mock(OfflinePlayer.class);
        when(requesterOffline.getUniqueId()).thenReturn(requesterId);
        economy.setBalance(requesterOffline, START);

        bukkit = mockStatic(Bukkit.class);
        bukkit.when(() -> Bukkit.getOfflinePlayer(requesterId)).thenReturn(requesterOffline);
        bukkit.when(() -> Bukkit.getOfflinePlayer(staffId)).thenReturn(staff);
        bukkit.when(() -> Bukkit.getPlayer(requesterId)).thenReturn(requester);
        bukkit.when(() -> Bukkit.getPlayer(staffId)).thenReturn(staff);
        bukkit.when(Bukkit::getOnlinePlayers).thenReturn(List.of());

        selfRestore = mock(SelfRestoreService.class);
        when(selfRestore.cooldownRemainingMillis(any())).thenReturn(0L);
        var snapshots = mock(SnapshotManager.class);
        when(snapshots.selfRestore()).thenReturn(selfRestore);
        when(plugin.snapshots()).thenReturn(snapshots);

        plugin.getConfig().set("self_backup.staff_requests.cost", FEE);
        plugin.getConfig().set("self_backup.staff_requests.charge_on_request", true);
        plugin.getConfig().set("self_backup.staff_requests.notify_staff", false);

        plot = new Plot(UUID.randomUUID(), requesterId, "Requester", "world", 0, 0, 16, 16);
        plot.setPlotName("Keep");

        service = new RestoreRequestService(plugin);
        service.load();
    }

    @AfterEach
    void tearDown() {
        if (bukkit != null) bukkit.close();
    }

    @Test
    void filingChargesImmediatelyAndRecordsTheHold() throws Exception {
        plugin.getConfig().set("self_backup.staff_requests.charge_on_request", null);

        RestoreRequest request = filed();

        assertEquals(FEE, request.costCharged(), 0.001);
        assertEquals(START - FEE, balance(), 0.001);
        assertEquals(1, chargeCount());
        assertEquals(0, depositCount());
        verify(requester, atLeastOnce()).sendMessage(org.mockito.ArgumentMatchers.contains("¤12.5"));

        YamlConfiguration disk = YamlConfiguration.loadConfiguration(
                new java.io.File(dir.toFile(), "restore-requests.yml"));
        assertEquals(FEE, disk.getDouble("requests." + request.id() + ".cost"), 0.001);

        RestoreRequestService restarted = new RestoreRequestService(plugin);
        restarted.load();
        assertEquals(FEE, restarted.pending().get(0).costCharged(), 0.001);
        assertEquals(request.id(), restarted.pending().get(0).id());
    }

    @Test
    void insufficientFundsRefusesWithoutStoringOrCharging() {
        economy.setBalance(requesterOffline, 5.0D);

        SelfRestoreService.Attempt attempt = service.file(requester, plot, snapshot());

        assertInstanceOf(SelfRestoreService.Attempt.FeeRejected.class, attempt);
        assertTrue(service.pending().isEmpty());
        assertEquals(5.0D, balance(), 0.001);
        assertEquals(0, chargeCount());
        verify(requester, atLeastOnce()).sendMessage(org.mockito.ArgumentMatchers.contains("¤12.5"));
        verify(requester, never()).sendMessage(org.mockito.ArgumentMatchers.contains("12.50"));
    }

    @Test
    void failedChargeRefusesWithoutStoringOrLeavingAHold() {
        economy.failCharges(true);

        SelfRestoreService.Attempt attempt = service.file(requester, plot, snapshot());

        assertInstanceOf(SelfRestoreService.Attempt.FeeRejected.class, attempt);
        assertTrue(service.pending().isEmpty());
        assertEquals(START, balance(), 0.001);
        assertHeldNet(0.0D);
    }

    @Test
    void missingEconomyRefusesWithoutStoring() {
        when(economy.vault().isEnabled()).thenReturn(false);

        SelfRestoreService.Attempt attempt = service.file(requester, plot, snapshot());

        assertInstanceOf(SelfRestoreService.Attempt.FeeRejected.class, attempt);
        assertTrue(service.pending().isEmpty());
        assertEquals(START, balance(), 0.001);
        assertEquals(0, chargeCount());
    }

    @Test
    void duplicateFilingDoesNotChargeAgain() {
        ClaimSnapshot point = snapshot();
        RestoreRequest first = filed(point);

        SelfRestoreService.Attempt again = service.file(requester, plot, point);

        assertInstanceOf(SelfRestoreService.Attempt.Duplicate.class, again);
        assertEquals(1, service.pending().size());
        assertEquals(first.id(), service.pending().get(0).id());
        assertEquals(FEE, first.costCharged(), 0.001);
        assertEquals(1, chargeCount());
        assertHeldNet(FEE);
    }

    @Test
    void replacingARequestRefundsThePreviousHold() {
        RestoreRequest first = filed();
        ClaimSnapshot other = snapshot();

        SelfRestoreService.Attempt.Queued queued =
                assertInstanceOf(SelfRestoreService.Attempt.Queued.class,
                        service.file(requester, plot, other));

        assertEquals(RestoreRequest.Status.SUPERSEDED, first.status());
        assertEquals(0.0D, first.costCharged(), 0.001);
        assertEquals(FEE, queued.request().costCharged(), 0.001);
        assertEquals(1, service.pending().size());
        assertHeldNet(FEE);
    }

    @Test
    void approvedKeepsTheFeeAndDoesNotChargeAgain() {
        RestoreRequest request = filed();
        economy.setBalance(requesterOffline, 0.0D);
        when(selfRestore.runApproved(any(), any())).thenReturn(CompletableFuture.completedFuture(
                restored(SnapshotManager.RestoreStatus.COMPLETE)));

        service.approve(staff, request.id().toString());
        service.approve(staff, request.id().toString());

        assertEquals(RestoreRequest.Status.APPROVED, request.status());
        assertEquals(FEE, request.costCharged(), 0.001);
        assertEquals(1, chargeCount());
        assertEquals(0, depositCount());
        assertEquals(0.0D, balance(), 0.001);
        verify(selfRestore, times(1)).runApproved(any(), any());
    }

    @Test
    void deniedReturnsTheFeeOnce() throws Exception {
        RestoreRequest request = filed();
        service.deny(staff, request.id().toString());
        service.deny(staff, request.id().toString());
        release(request);

        assertEquals(RestoreRequest.Status.DENIED, request.status());
        assertEquals(0.0D, request.costCharged(), 0.001);
        assertEquals(1, chargeCount());
        assertEquals(1, depositCount());
        assertHeldNet(0.0D);
    }

    @Test
    void withdrawnReturnsTheFeeOnce() throws Exception {
        RestoreRequest request = filed();
        service.withdraw(requester, plot);
        service.withdraw(requester, plot);
        release(request);

        assertEquals(RestoreRequest.Status.WITHDRAWN, request.status());
        assertEquals(0.0D, request.costCharged(), 0.001);
        assertEquals(1, chargeCount());
        assertEquals(1, depositCount());
        assertHeldNet(0.0D);
    }

    @Test
    void expiredReturnsTheFeeOnce() throws Exception {
        RestoreRequest request = filed();
        expireOnDisk(request.id());
        RestoreRequestService restarted = new RestoreRequestService(plugin);
        restarted.load();
        assertEquals(FEE, restarted.pending().get(0).costCharged(), 0.001);

        restarted.sweep();
        restarted.sweep();

        assertTrue(restarted.pending().isEmpty());
        assertEquals(1, chargeCount());
        assertEquals(1, depositCount());
        assertHeldNet(0.0D);
        YamlConfiguration disk = YamlConfiguration.loadConfiguration(
                new java.io.File(dir.toFile(), "restore-requests.yml"));
        assertEquals(0.0D, disk.getDouble("requests." + request.id() + ".cost"), 0.001);
        assertEquals("EXPIRED", disk.getString("requests." + request.id() + ".status"));
    }

    @Test
    void failedRestoreReturnsTheFeeOnce() throws Exception {
        RestoreRequest request = filed();
        when(selfRestore.runApproved(any(), any())).thenReturn(CompletableFuture.completedFuture(
                restored(SnapshotManager.RestoreStatus.FAILED)));

        service.approve(staff, request.id().toString());
        service.approve(staff, request.id().toString());
        release(request);

        assertEquals(RestoreRequest.Status.FAILED, request.status());
        assertEquals(0.0D, request.costCharged(), 0.001);
        assertEquals(1, chargeCount());
        assertEquals(1, depositCount());
        assertHeldNet(0.0D);
        verify(selfRestore, times(1)).runApproved(any(), any());
    }

    @Test
    void repeatedRefundDoesNotPayTwice() throws Exception {
        RestoreRequest request = filed();
        int deposits = depositCount();

        release(request);
        release(request);

        assertEquals(0.0D, request.costCharged(), 0.001);
        assertEquals(deposits + 1, depositCount());
        assertHeldNet(0.0D);
    }

    @Test
    void overlappingRefundsPayOnce() throws Exception {
        RestoreRequest request = filed();
        CountDownLatch holdCleared = new CountDownLatch(1);
        CountDownLatch overlapDone = new CountDownLatch(1);
        AtomicReference<Throwable> failure = new AtomicReference<>();
        doAnswer(inv -> {
            holdCleared.countDown();
            assertTrue(overlapDone.await(5, TimeUnit.SECONDS));
            OfflinePlayer player = inv.getArgument(0);
            double amount = inv.getArgument(1);
            economy.calls().add("deposit " + player.getUniqueId() + " " + amount);
            economy.setBalance(player, economy.balanceOf(player.getUniqueId()) + amount);
            return true;
        }).when(economy.vault()).deposit(any(OfflinePlayer.class), anyDouble());

        Thread overlap = new Thread(() -> {
            try {
                assertTrue(holdCleared.await(5, TimeUnit.SECONDS));
                release(request);
            } catch (Throwable thrown) {
                failure.compareAndSet(null, thrown);
            } finally {
                overlapDone.countDown();
            }
        });
        overlap.start();
        release(request);
        overlap.join(5_000L);

        if (failure.get() != null) throw new AssertionError(failure.get());
        assertEquals(0.0D, request.costCharged(), 0.001);
        assertEquals(1, depositCount());
        assertHeldNet(0.0D);
    }

    @Test
    void offlineOrRejectedDepositQueuesTheRefundOnce() throws Exception {
        TerritoryLifeService life = mock(TerritoryLifeService.class);
        when(plugin.territoryLife()).thenReturn(life);
        economy.failDeposits(true);
        bukkit.when(() -> Bukkit.getPlayer(requesterId)).thenReturn(null);

        RestoreRequest request = filed();
        assertHeldNet(FEE);

        service.deny(staff, request.id().toString());
        service.deny(staff, request.id().toString());
        release(request);

        assertEquals(0.0D, request.costCharged(), 0.001);
        assertHeldNet(FEE);
        verify(life, times(1)).addSettlement(eq(requesterId), eq(FEE), eq("Restore request refund"));
    }

    @Test
    void nullVaultRefundQueuesInsteadOfDroppingTheHold() throws Exception {
        RestoreRequest request = filed();
        TerritoryLifeService life = mock(TerritoryLifeService.class);
        when(plugin.territoryLife()).thenReturn(life);
        when(plugin.vault()).thenReturn(null);

        service.withdraw(requester, plot);
        service.withdraw(requester, plot);
        release(request);

        assertEquals(RestoreRequest.Status.WITHDRAWN, request.status());
        assertEquals(0.0D, request.costCharged(), 0.001);
        verify(life, times(1)).addSettlement(eq(requesterId), eq(FEE), eq("Restore request refund"));
    }

    @Test
    void chargeOnRequestFalseWaitsUntilApproval() {
        plugin.getConfig().set("self_backup.staff_requests.charge_on_request", false);
        when(selfRestore.runApproved(any(), any())).thenReturn(CompletableFuture.completedFuture(
                restored(SnapshotManager.RestoreStatus.COMPLETE)));

        RestoreRequest request = filed();

        assertEquals(0.0D, request.costCharged(), 0.001);
        assertEquals(0, chargeCount());
        assertHeldNet(0.0D);
        assertEquals(RestoreRequest.Status.PENDING, request.status());

        economy.setBalance(requesterOffline, 0.0D);
        service.approve(staff, request.id().toString());
        assertEquals(RestoreRequest.Status.PENDING, request.status());
        assertEquals(0, chargeCount());
        verify(selfRestore, times(0)).runApproved(any(), any());

        economy.setBalance(requesterOffline, START);
        service.approve(staff, request.id().toString());

        assertEquals(RestoreRequest.Status.APPROVED, request.status());
        assertEquals(FEE, request.costCharged(), 0.001);
        assertEquals(1, chargeCount());
        assertEquals(0, depositCount());
        assertEquals(START - FEE, balance(), 0.001);
    }

    private RestoreRequest filed() {
        return filed(snapshot());
    }

    private RestoreRequest filed(ClaimSnapshot point) {
        SelfRestoreService.Attempt attempt = service.file(requester, plot, point);
        assertInstanceOf(SelfRestoreService.Attempt.Queued.class, attempt);
        return ((SelfRestoreService.Attempt.Queued) attempt).request();
    }

    private ClaimSnapshot snapshot() {
        return new ClaimSnapshot(plot, ClaimSnapshot.SnapshotType.MANUAL, "restore", requesterId);
    }

    private SnapshotManager.RestoreResult restored(SnapshotManager.RestoreStatus status) {
        return new SnapshotManager.RestoreResult(
                UUID.randomUUID(), plot.getPlotId(), status, null, status.name());
    }

    private void expireOnDisk(UUID id) throws Exception {
        java.io.File stored = new java.io.File(dir.toFile(), "restore-requests.yml");
        YamlConfiguration disk = YamlConfiguration.loadConfiguration(stored);
        disk.set("requests." + id + ".expiresAt", 1L);
        disk.save(stored);
    }

    private void release(RestoreRequest request) throws Exception {
        Method method = RestoreRequestService.class.getDeclaredMethod("refundRecorded", RestoreRequest.class);
        method.setAccessible(true);
        method.invoke(service, request);
    }

    private double balance() {
        return economy.balanceOf(requesterId);
    }

    private void assertHeldNet(double expected) {
        assertEquals(expected, START - balance(), 0.001, "charged minus refunded");
    }

    private int chargeCount() {
        return (int) economy.calls().stream().filter(call -> call.startsWith("charge ")).count();
    }

    private int depositCount() {
        return (int) economy.calls().stream().filter(call -> call.startsWith("deposit ")).count();
    }

}
