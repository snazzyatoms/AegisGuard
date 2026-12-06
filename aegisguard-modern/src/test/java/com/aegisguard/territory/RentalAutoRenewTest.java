package com.aegisguard.territory;

import com.aegisguard.AegisGuard;
import com.aegisguard.data.IDataStore;
import com.aegisguard.data.Plot;
import com.aegisguard.economy.VaultHook;
import com.aegisguard.territory.TerritoryLifeService.RentalContract;
import org.bukkit.Bukkit;
import org.bukkit.OfflinePlayer;
import org.bukkit.configuration.file.YamlConfiguration;
import org.bukkit.plugin.PluginManager;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.mockito.MockedStatic;

import java.io.File;
import java.lang.reflect.Field;
import java.util.Map;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

/**
 * Regression tests for #115: an auto-renewed renter was charged and then
 * evicted in the same tick because only the contract was extended — the
 * plot's rent end time was never moved or saved.
 */
class RentalAutoRenewTest {

    @TempDir
    File dataFolder;

    private TerritoryLifeService newService(MockedStatic<Bukkit> bukkit, AegisGuard plugin) {
        PluginManager pm = mock(PluginManager.class);
        bukkit.when(Bukkit::getPluginManager).thenReturn(pm);
        return new TerritoryLifeService(plugin);
    }

    private AegisGuard pluginWith(YamlConfiguration cfg, IDataStore store, VaultHook vault) {
        AegisGuard plugin = mock(AegisGuard.class);
        when(plugin.getConfig()).thenReturn(cfg);
        when(plugin.getDataFolder()).thenReturn(dataFolder);
        when(plugin.store()).thenReturn(store);
        when(plugin.vault()).thenReturn(vault);
        return plugin;
    }

    private IDataStore storeWith(Plot plot) {
        IDataStore store = mock(IDataStore.class);
        when(store.getPlotById(plot.getPlotId())).thenReturn(plot);
        return store;
    }

    private VaultHook vaultPaying() {
        VaultHook vault = mock(VaultHook.class);
        when(vault.has(any(OfflinePlayer.class), anyDouble())).thenReturn(true);
        when(vault.charge(any(OfflinePlayer.class), anyDouble())).thenReturn(true);
        when(vault.deposit(any(OfflinePlayer.class), anyDouble())).thenReturn(true);
        return vault;
    }

    @SuppressWarnings("unchecked")
    private void seedContract(TerritoryLifeService svc, RentalContract contract) throws Exception {
        Field f = TerritoryLifeService.class.getDeclaredField("contracts");
        f.setAccessible(true);
        ((Map<UUID, RentalContract>) f.get(svc)).put(contract.plotId(), contract);
    }

    private void stubOfflinePlayers(MockedStatic<Bukkit> bukkit) {
        OfflinePlayer any = mock(OfflinePlayer.class);
        bukkit.when(() -> Bukkit.getOfflinePlayer(any(UUID.class))).thenReturn(any);
        bukkit.when(() -> Bukkit.getPlayer(any(UUID.class))).thenReturn(null);
    }

    private Plot expiredRentedPlot(UUID ownerId, UUID renterId, long now) {
        Plot plot = new Plot(UUID.randomUUID(), ownerId, "owner", "world", 0, 0, 15, 15);
        plot.setRenter(renterId, now - 1_000L);
        plot.setRentEndTime(now - 1_000L);
        return plot;
    }

    private RentalContract autoRenewContract(Plot plot, UUID ownerId, UUID renterId, long now) {
        return new RentalContract(plot.getPlotId(), ownerId, renterId, 100.0D, 50.0D, 7,
                now - 8L * 86_400_000L, now - 1_000L, false, true);
    }

    @Test
    void autoRenewKeepsRenterAndMovesPlotEndTime() throws Exception {
        long now = System.currentTimeMillis();
        UUID ownerId = UUID.randomUUID(), renterId = UUID.randomUUID();
        Plot plot = expiredRentedPlot(ownerId, renterId, now);
        RentalContract contract = autoRenewContract(plot, ownerId, renterId, now);

        YamlConfiguration cfg = new YamlConfiguration();
        cfg.set("full_plot_renting.auto_renew.enabled", true);
        IDataStore store = storeWith(plot);
        AegisGuard plugin = pluginWith(cfg, store, vaultPaying());

        try (MockedStatic<Bukkit> bukkit = mockStatic(Bukkit.class)) {
            stubOfflinePlayers(bukkit);
            TerritoryLifeService svc = newService(bukkit, plugin);
            seedContract(svc, contract);

            assertEquals(1, svc.processAutoRenewals());

            // The bug: contract extended but plot end time untouched → same-tick eviction.
            assertEquals(contract.expiresAt(), plot.getRentEndTime());
            assertTrue(plot.getRentEndTime() > now, "plot end time must move past now");
            verify(store).savePlot(plot);
            verify(plugin.vault()).deposit(any(OfflinePlayer.class), eq(100.0D));
        }
    }

    @Test
    void orphanContractNeverChargesTheRenter() throws Exception {
        long now = System.currentTimeMillis();
        UUID ownerId = UUID.randomUUID(), renterId = UUID.randomUUID();
        Plot plot = expiredRentedPlot(ownerId, renterId, now);
        RentalContract contract = autoRenewContract(plot, ownerId, renterId, now);

        YamlConfiguration cfg = new YamlConfiguration();
        cfg.set("full_plot_renting.auto_renew.enabled", true);
        IDataStore store = mock(IDataStore.class); // no plot — orphan contract
        when(store.getPlotById(any())).thenReturn(null);
        VaultHook vault = vaultPaying();
        AegisGuard plugin = pluginWith(cfg, store, vault);

        try (MockedStatic<Bukkit> bukkit = mockStatic(Bukkit.class)) {
            stubOfflinePlayers(bukkit);
            TerritoryLifeService svc = newService(bukkit, plugin);
            seedContract(svc, contract);

            assertEquals(0, svc.processAutoRenewals());
            verify(vault, never()).charge(any(OfflinePlayer.class), anyDouble());
        }
    }

    @Test
    void manualRenewAndAutoRenewProduceSameState() throws Exception {
        long now = System.currentTimeMillis();
        UUID ownerId = UUID.randomUUID(), renterId = UUID.randomUUID();

        Plot manualPlot = expiredRentedPlot(ownerId, renterId, now);
        RentalContract manual = autoRenewContract(manualPlot, ownerId, renterId, now);
        Plot autoPlot = expiredRentedPlot(ownerId, renterId, now);
        RentalContract auto = autoRenewContract(autoPlot, ownerId, renterId, now);

        YamlConfiguration cfg = new YamlConfiguration();
        cfg.set("full_plot_renting.auto_renew.enabled", true);
        IDataStore store = storeWith(manualPlot);
        when(store.getPlotById(autoPlot.getPlotId())).thenReturn(autoPlot);
        AegisGuard plugin = pluginWith(cfg, store, vaultPaying());

        try (MockedStatic<Bukkit> bukkit = mockStatic(Bukkit.class)) {
            stubOfflinePlayers(bukkit);
            TerritoryLifeService svc = newService(bukkit, plugin);
            seedContract(svc, manual);
            seedContract(svc, auto);

            svc.renew(manualPlot.getPlotId());
            svc.processAutoRenewals();

            assertEquals(manual.expiresAt(), manualPlot.getRentEndTime());
            assertEquals(auto.expiresAt(), autoPlot.getRentEndTime());
            assertEquals(manual.expiresAt(), auto.expiresAt());
        }
    }
}
