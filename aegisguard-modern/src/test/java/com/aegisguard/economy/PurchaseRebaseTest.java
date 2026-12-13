package com.aegisguard.economy;

import com.aegisguard.AegisGuard;
import com.aegisguard.config.AGConfig;
import com.aegisguard.data.Plot;
import org.bukkit.configuration.file.YamlConfiguration;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/**
 * #212 — a real sale re-bases the refund record onto the buyer, capped at the
 * original claim price; merges sum only the basis the merging owner paid.
 */
class PurchaseRebaseTest {

    private AegisGuard plugin;
    private YamlConfiguration config;
    private UUID seller;
    private UUID buyer;

    @BeforeEach
    void setUp() {
        plugin = mock(AegisGuard.class);
        AGConfig cfg = mock(AGConfig.class);
        config = new YamlConfiguration();
        config.set("economy.refund_after_sale", "REBASE");
        when(cfg.raw()).thenReturn(config);
        when(plugin.cfg()).thenReturn(cfg);
        seller = UUID.randomUUID();
        buyer = UUID.randomUUID();
    }

    private Plot plot(UUID owner) {
        return new Plot(UUID.randomUUID(), owner, "Owner", "world", 0, 0, 16, 16);
    }

    @Test
    void saleRebasesOntoBuyerCappedAtOriginalBasis() {
        Plot plot = plot(seller);
        plot.recordPurchase(200.0, "VAULT", seller);
        Plot.PurchaseRecord previous = plot.purchaseRecord();

        PurchaseRebase.afterSale(plugin, plot, buyer, 500.0, previous);

        assertEquals(buyer, plot.getPurchasePayer());
        assertEquals(200.0, plot.getPurchasePrice(), "basis caps at the original claim price");
        assertEquals("VAULT", plot.getPurchaseCurrency());
    }

    @Test
    void saleKeepsPaidPriceWhenLowerThanBasis() {
        Plot plot = plot(seller);
        plot.recordPurchase(200.0, "VAULT", seller);

        PurchaseRebase.afterSale(plugin, plot, buyer, 40.0, plot.purchaseRecord());

        assertEquals(buyer, plot.getPurchasePayer());
        assertEquals(40.0, plot.getPurchasePrice());
    }

    @Test
    void saleWithNoPreviousRecordLeavesNothingToRefund() {
        Plot plot = plot(seller);
        PurchaseRebase.afterSale(plugin, plot, buyer, 500.0, plot.purchaseRecord());

        assertEquals(0.0, plot.getPurchasePrice());
        assertNull(plot.getPurchasePayer());
    }

    @Test
    void freeSaleClearsTheRecord() {
        Plot plot = plot(seller);
        plot.recordPurchase(200.0, "VAULT", seller);

        PurchaseRebase.afterSale(plugin, plot, buyer, 0.0, plot.purchaseRecord());

        assertEquals(0.0, plot.getPurchasePrice());
        assertNull(plot.getPurchasePayer());
    }

    @Test
    void claimBlocksBasisNeverRebasesIntoMoney() {
        // A claim bought with ClaimBlocks was never paid in Vault — re-basing
        // it onto the buyer would mint a money refund from free land.
        Plot plot = plot(seller);
        plot.recordPurchase(200.0, "CLAIM_BLOCKS", seller);

        PurchaseRebase.afterSale(plugin, plot, buyer, 500.0, plot.purchaseRecord());

        assertEquals(0.0, plot.getPurchasePrice());
        assertNull(plot.getPurchasePayer());
    }

    @Test
    void noneModeClearsTheRecordOnSale() {
        config.set("economy.refund_after_sale", "NONE");
        Plot plot = plot(seller);
        plot.recordPurchase(200.0, "VAULT", seller);

        PurchaseRebase.afterSale(plugin, plot, buyer, 500.0, plot.purchaseRecord());

        assertEquals(0.0, plot.getPurchasePrice());
        assertNull(plot.getPurchasePayer());
    }

    @Test
    void rollbackRestoresThePreviousRecord() {
        Plot plot = plot(seller);
        plot.recordPurchase(200.0, "VAULT", seller);
        Plot.PurchaseRecord previous = plot.purchaseRecord();

        PurchaseRebase.afterSale(plugin, plot, buyer, 500.0, previous);
        plot.restorePurchaseRecord(previous);

        assertEquals(seller, plot.getPurchasePayer());
        assertEquals(200.0, plot.getPurchasePrice());
    }

    // ---------------------------------------------------------------
    // merge basis
    // ---------------------------------------------------------------

    @Test
    void mergeSumsOnlyWhatTheMergingOwnerPaid() {
        UUID merging = UUID.randomUUID();
        Plot survivor = plot(merging);
        survivor.recordPurchase(100.0, "VAULT", merging);
        Plot absorbed = plot(merging);
        // Paid by someone else (gifted plot) — contributes nothing.
        absorbed.recordPurchase(60.0, "VAULT", UUID.randomUUID());

        PurchaseRebase.afterMerge(survivor, absorbed, merging);

        assertEquals(merging, survivor.getPurchasePayer());
        assertEquals(100.0, survivor.getPurchasePrice());
    }

    @Test
    void mergeSumsBothOwnedPurchases() {
        UUID merging = UUID.randomUUID();
        Plot survivor = plot(merging);
        survivor.recordPurchase(100.0, "VAULT", merging);
        Plot absorbed = plot(merging);
        absorbed.recordPurchase(60.0, "VAULT", merging);

        PurchaseRebase.afterMerge(survivor, absorbed, merging);

        assertEquals(160.0, survivor.getPurchasePrice());
        assertEquals(merging, survivor.getPurchasePayer());
    }

    @Test
    void mergeClearsAStaleRecordWhenNothingWasPaidByTheOwner() {
        UUID merging = UUID.randomUUID();
        Plot survivor = plot(merging);
        // A third party paid — leaving this record bound to them would let a
        // later transfer resurrect a refund for a non-owner.
        survivor.recordPurchase(100.0, "VAULT", UUID.randomUUID());
        Plot absorbed = plot(merging);

        PurchaseRebase.afterMerge(survivor, absorbed, merging);

        assertEquals(0.0, survivor.getPurchasePrice());
        assertNull(survivor.getPurchasePayer());
    }

    @Test
    void mergeSkipsClaimBlocksBasis() {
        UUID merging = UUID.randomUUID();
        Plot survivor = plot(merging);
        survivor.recordPurchase(100.0, "VAULT", merging);
        Plot absorbed = plot(merging);
        absorbed.recordPurchase(48.0, "CLAIM_BLOCKS", merging);

        PurchaseRebase.afterMerge(survivor, absorbed, merging);

        assertEquals(100.0, survivor.getPurchasePrice(),
                "block-bought land must not become a Vault refund basis");
    }
}
