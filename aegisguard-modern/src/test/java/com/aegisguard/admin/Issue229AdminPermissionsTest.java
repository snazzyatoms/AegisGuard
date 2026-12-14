package com.aegisguard.admin;

import com.aegisguard.AegisGuard;
import com.aegisguard.testkit.FakeEconomy;
import com.aegisguard.testkit.TestPlugin;
import com.aegisguard.util.EffectUtil;
import org.bukkit.command.Command;
import org.bukkit.entity.Player;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyBoolean;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * #229 — /agadmin splits into granular nodes: the command itself only needs
 * {@code aegis.admin.access} (granted by aegis.admin and every leaf), each
 * subcommand checks its mapped node, unmapped subcommands still need
 * aegis.admin, and tab-completion hides what the sender cannot run.
 */
class Issue229AdminPermissionsTest {

    private AegisGuard plugin;
    private AdminCommand command;
    private Player mod;

    @BeforeEach
    void setUp() throws Exception {
        Path temp = Files.createTempDirectory("admin-perms-229");
        plugin = TestPlugin.create(temp, new FakeEconomy());
        when(plugin.effects()).thenReturn(mock(EffectUtil.class));
        when(plugin.isAdmin(any())).thenReturn(false);
        command = new AdminCommand(plugin);
        mod = TestPlugin.onlinePlayer(UUID.randomUUID(), "Mod");
    }

    /** Grants exactly the given nodes on the test moderator. */
    private void grant(String... nodes) {
        List<String> granted = List.of(nodes);
        when(mod.hasPermission(anyString())).thenAnswer(inv -> granted.contains(inv.getArgument(0)));
    }

    private Command cmd() {
        return mock(Command.class);
    }

    // ------------------------------------------------------------------
    // The mapping table
    // ------------------------------------------------------------------

    @Test
    void dedicatedNodesGuardTheirSubcommands() {
        grant("aegis.admin.reload");
        assertTrue(AdminPermissions.canUse(mod, "reload", new String[]{"reload"}));
        assertFalse(AdminPermissions.canUse(mod, "restore", new String[]{"restore"}));
        assertFalse(AdminPermissions.canUse(mod, "snapshot", new String[]{"snapshot"}));
        assertFalse(AdminPermissions.canUse(mod, "inspect", new String[]{"inspect"}));
        assertFalse(AdminPermissions.canUse(mod, "plots", new String[]{"plots"}));
        assertFalse(AdminPermissions.canUse(mod, "health", new String[]{"health"}));
        assertFalse(AdminPermissions.canUse(mod, "network", new String[]{"network"}));
    }

    @Test
    void networkBroadcastHasItsOwnNode() {
        grant("aegis.admin.network");
        assertTrue(AdminPermissions.canUse(mod, "network", new String[]{"network", "find", "x"}));
        assertFalse(AdminPermissions.canUse(mod, "network", new String[]{"network", "broadcast", "hi"}));
        // The legacy broadcast node still unlocks it for existing grants.
        grant("aegis.admin.broadcast");
        assertTrue(AdminPermissions.canUse(mod, "network", new String[]{"network", "broadcast", "hi"}));
        assertFalse(AdminPermissions.canUse(mod, "network", new String[]{"network", "find", "x"}));
    }

    @Test
    void unmappedSubcommandsFallBackToTheBundle() {
        grant("aegis.admin.reload");
        assertFalse(AdminPermissions.canUse(mod, "transition", new String[]{"transition"}));
        assertFalse(AdminPermissions.canUse(mod, "help", new String[]{"help"}));
        grant("aegis.admin");
        assertTrue(AdminPermissions.canUse(mod, "transition", new String[]{"transition"}));
    }

    @Test
    void leafActionSplitsInsideBlocksAndDoctor() {
        grant("aegis.admin.blocks.view");
        assertTrue(AdminPermissions.canUse(mod, "blocks", new String[]{"blocks", "get", "x"}));
        assertFalse(AdminPermissions.canUse(mod, "blocks", new String[]{"blocks", "add", "x", "10"}));
        grant("aegis.admin.doctor.repair");
        assertTrue(AdminPermissions.canUse(mod, "doctor", new String[]{"doctor", "repair", "confirm"}));
        assertFalse(AdminPermissions.canUse(mod, "doctor", new String[]{"doctor", "report"}));
    }

    // ------------------------------------------------------------------
    // End to end through onCommand
    // ------------------------------------------------------------------

    @Test
    void reloadOnlyModeratorReloadsButCannotRestore() {
        grant("aegis.admin.access", "aegis.admin.reload");
        assertTrue(command.onCommand(mod, cmd(), "agadmin", new String[]{"reload"}));
        verify(plugin).reloadAegisGuard(eq(true), any(), any());

        command.onCommand(mod, cmd(), "agadmin", new String[]{"restore", "here"});
        verify(plugin.msg()).send(mod, "no_perm");
    }

    @Test
    void playerWithoutAccessGetsNoPerm() {
        grant(); // nothing
        command.onCommand(mod, cmd(), "agadmin", new String[]{"reload"});
        verify(plugin.msg()).send(mod, "no_perm");
        verify(plugin, never()).reloadAegisGuard(anyBoolean(), any(), any());
    }

    // ------------------------------------------------------------------
    // Tab completion
    // ------------------------------------------------------------------

    @Test
    void tabCompleteOnlyOffersRunnableSubcommands() {
        grant("aegis.admin.access", "aegis.admin.reload");
        List<String> out = command.onTabComplete(mod, cmd(), "agadmin", new String[]{""});
        assertTrue(out.contains("reload"));
        assertFalse(out.contains("restore"));
        assertFalse(out.contains("network"));

        // Deeper completions for an unrunnable subcommand stay empty.
        assertTrue(command.onTabComplete(mod, cmd(), "agadmin",
                new String[]{"restore", "he"}).isEmpty());
    }

    @Test
    void networkTabHidesBroadcastWithoutTheNode() {
        grant("aegis.admin.access", "aegis.admin.network");
        List<String> out = command.onTabComplete(mod, cmd(), "agadmin",
                new String[]{"network", ""});
        assertTrue(out.contains("find"));
        assertFalse(out.contains("broadcast"));
    }

    // ------------------------------------------------------------------
    // plugin.yml wiring
    // ------------------------------------------------------------------

    @Test
    @SuppressWarnings("unchecked")
    void pluginYmlDeclaresGranularNodesAsAdminChildren() throws Exception {
        // Raw SnakeYAML — permission node names contain dots, which
        // YamlConfiguration would read as nested paths.
        org.yaml.snakeyaml.Yaml yaml = new org.yaml.snakeyaml.Yaml();
        java.util.Map<String, Object> doc;
        try (var input = Files.newInputStream(Path.of("src/main/resources/plugin.yml"))) {
            doc = yaml.load(input);
        }

        var commands = (java.util.Map<String, Object>) doc.get("commands");
        var aegisadmin = (java.util.Map<String, Object>) commands.get("aegisadmin");
        assertEquals("aegis.admin.access", aegisadmin.get("permission"));

        var perms = (java.util.Map<String, Object>) doc.get("permissions");
        var admin = (java.util.Map<String, Object>) perms.get("aegis.admin");
        var adminChildren = (java.util.Map<String, Object>) admin.get("children");
        assertEquals(Boolean.TRUE, adminChildren.get("aegis.admin.access"));

        String[] leaves = {"aegis.admin.reload", "aegis.admin.snapshot",
                "aegis.admin.restore", "aegis.admin.inspect", "aegis.admin.plots",
                "aegis.admin.health", "aegis.admin.network",
                "aegis.admin.network.broadcast"};
        for (String leaf : leaves) {
            var node = (java.util.Map<String, Object>) perms.get(leaf);
            assertTrue(node != null, leaf + " is declared");
            assertEquals("op", node.get("default"), leaf);
            var children = (java.util.Map<String, Object>) node.get("children");
            assertTrue(children != null
                            && children.get("aegis.admin.access") == Boolean.TRUE,
                    leaf + " grants aegis.admin.access");
            assertEquals(Boolean.TRUE, adminChildren.get(leaf),
                    leaf + " is an aegis.admin child");
        }

        // Pre-existing leaf nodes that map to subcommands must also grant
        // aegis.admin.access, or a moderator holding only that leaf could not
        // get past the command gate (Codex P1 on #229).
        String[] legacyLeaves = {"aegis.admin.audit", "aegis.admin.migrate",
                "aegis.admin.rentals", "aegis.admin.discovery",
                "aegis.admin.activity", "aegis.admin.restorequeue",
                "aegis.admin.season", "aegis.admin.skill",
                "aegis.admin.staffchat", "aegis.admin.discord",
                "aegis.admin.wand", "aegis.admin.bypass", "aegis.admin.merge",
                "aegis.admin.manage", "aegis.serverzone.manage", "aegis.convert",
                "aegis.admin.blocks.view", "aegis.admin.blocks.manage",
                "aegis.admin.doctor.repair", "aegis.admin.broadcast"};
        for (String leaf : legacyLeaves) {
            var node = (java.util.Map<String, Object>) perms.get(leaf);
            assertTrue(node != null, leaf + " is declared");
            var children = (java.util.Map<String, Object>) node.get("children");
            assertTrue(children != null
                            && children.get("aegis.admin.access") == Boolean.TRUE,
                    leaf + " grants aegis.admin.access");
        }
    }
}
