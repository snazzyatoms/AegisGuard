package com.aegisguard.commands;

import com.aegisguard.AegisGuard;
import com.aegisguard.config.AGConfig;
import com.aegisguard.data.Plot;
import com.aegisguard.gui.GUIManager;
import com.aegisguard.gui.TransferConfirmGUI;
import com.aegisguard.selection.ClaimLimits;
import com.aegisguard.testkit.FakeDataStore;
import com.aegisguard.testkit.FakeEconomy;
import com.aegisguard.testkit.TestPlugin;
import com.aegisguard.util.EffectUtil;
import org.bukkit.Bukkit;
import org.bukkit.Location;
import org.bukkit.OfflinePlayer;
import org.bukkit.World;
import org.bukkit.entity.Player;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.MockedStatic;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.mockito.Mockito.mockStatic;

/**
 * #226 — a plot transfer is refused when the recipient is already at the
 * world claim cap, closing the alt-account farming path that claiming,
 * buying, and auction wins already enforce.
 */
class Issue226TransferClaimLimitTest {

    private Path temp;
    private AegisGuard plugin;
    private FakeDataStore store;
    private TransferConfirmGUI confirm;
    private MockedStatic<Bukkit> bukkit;
    private World world;
    private Player owner;
    private UUID ownerId;
    private UUID recipientId;
    private Player onlineRecipient;
    private Plot held;

    @BeforeEach
    void setUp() throws Exception {
        temp = Files.createTempDirectory("transfer-limit");
        plugin = TestPlugin.create(temp, new FakeEconomy());
        store = TestPlugin.store(plugin);
        when(plugin.effects()).thenReturn(mock(EffectUtil.class));

        bukkit = mockStatic(Bukkit.class);
        // GUIManager's statics touch the item factory at class-init time.
        bukkit.when(Bukkit::getItemFactory)
                .thenReturn(mock(org.bukkit.inventory.ItemFactory.class));

        confirm = mock(TransferConfirmGUI.class);
        GUIManager gui = mock(GUIManager.class);
        when(gui.transferConfirm()).thenReturn(confirm);
        when(plugin.gui()).thenReturn(gui);

        world = mock(World.class);
        when(world.getName()).thenReturn("world");
        when(world.getUID()).thenReturn(UUID.randomUUID());

        ownerId = UUID.randomUUID();
        owner = mock(Player.class);
        when(owner.getUniqueId()).thenReturn(ownerId);
        when(owner.getName()).thenReturn("Giver");
        when(owner.getLocation()).thenReturn(new Location(world, 5, 64, 5));

        held = new Plot(UUID.randomUUID(), ownerId, "Giver", "world", 0, 0, 15, 15);
        store.addPlot(held);

        recipientId = UUID.randomUUID();
        onlineRecipient = mock(Player.class);
        when(onlineRecipient.getUniqueId()).thenReturn(recipientId);
        when(onlineRecipient.getName()).thenReturn("Target");
        when(onlineRecipient.isOnline()).thenReturn(true);

        bukkit.when(() -> Bukkit.getPlayer(recipientId)).thenReturn(null);
        bukkit.when(() -> Bukkit.getPlayerExact("Target")).thenReturn(null);
        bukkit.when(() -> Bukkit.getOfflinePlayer("Target")).thenReturn(onlineRecipient);
        bukkit.when(() -> Bukkit.getWorld("world")).thenReturn(world);
    }

    @AfterEach
    void tearDown() {
        if (bukkit != null) bukkit.close();
    }

    private void giveRecipientPlots(int count) {
        for (int i = 0; i < count; i++) {
            int base = 100 * (i + 1);
            store.addPlot(new Plot(UUID.randomUUID(), recipientId, "Target",
                    "world", base, base, base + 10, base + 10));
        }
    }

    @Test
    void recipientAtTheCapCannotReceive() {
        giveRecipientPlots(2); // claims.max_claims_per_player + per-world = 2
        assertFalse(ClaimLimits.canReceive(plugin, recipientId, world));
    }

    @Test
    void recipientUnderTheCapCanReceive() {
        giveRecipientPlots(1);
        assertTrue(ClaimLimits.canReceive(plugin, recipientId, world));
    }

    @Test
    void onlineRecipientWithBypassPermissionCanReceive() {
        giveRecipientPlots(2);
        bukkit.when(() -> Bukkit.getPlayer(recipientId)).thenReturn(onlineRecipient);
        when(onlineRecipient.hasPermission("aegis.admin.bypass-limits")).thenReturn(true);
        assertTrue(ClaimLimits.canReceive(plugin, recipientId, world));
    }

    @Test
    void onlineAdminRecipientCanReceive() {
        giveRecipientPlots(2);
        bukkit.when(() -> Bukkit.getPlayer(recipientId)).thenReturn(onlineRecipient);
        when(plugin.isAdmin(onlineRecipient)).thenReturn(true);
        assertTrue(ClaimLimits.canReceive(plugin, recipientId, world));
    }

    @Test
    void transferIsRefusedEarlyWhenTheRecipientIsAtTheCap() {
        giveRecipientPlots(2);
        new SocialCommands(plugin).handleTransfer(owner, new String[]{"transfer", "Target"});
        verify(confirm, never()).open(any(), any(), any());
    }

    @Test
    void transferOpensTheConfirmUnderTheCap() {
        giveRecipientPlots(1);
        new SocialCommands(plugin).handleTransfer(owner, new String[]{"transfer", "Target"});
        verify(confirm).open(eq(owner), eq(held), eq(onlineRecipient));
    }

    @Test
    void toggleOffLetsTheTransferThrough() {
        giveRecipientPlots(2);
        plugin.getConfig().set("transfer.enforce_claim_limit", false);
        AGConfig fresh = new AGConfig(plugin);
        when(plugin.cfg()).thenReturn(fresh);
        assertFalse(ClaimLimits.transferClaimLimitEnabled(plugin));
        new SocialCommands(plugin).handleTransfer(owner, new String[]{"transfer", "Target"});
        verify(confirm).open(eq(owner), eq(held), eq(onlineRecipient));
    }
}
