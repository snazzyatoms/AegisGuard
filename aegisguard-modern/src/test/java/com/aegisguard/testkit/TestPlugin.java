package com.aegisguard.testkit;

import com.aegisguard.AegisGuard;
import com.aegisguard.config.AGConfig;
import com.aegisguard.scheduler.AegisScheduler;
import com.aegisguard.util.ConsoleMessages;
import com.aegisguard.util.MessagesUtil;
import org.bukkit.configuration.file.YamlConfiguration;
import org.bukkit.entity.Player;

import java.io.File;
import java.nio.file.Path;
import java.util.logging.Logger;

import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/**
 * A Mockito {@link AegisGuard} pre-wired with the testkit fakes (#135):
 * the real shipped {@code config.yml} (so defaults match production),
 * {@link ImmediateScheduler}, {@link FakeDataStore}, {@link FakeEconomy},
 * and a real {@link ConsoleMessages} over a real {@link Logger}.
 */
public final class TestPlugin {

    private TestPlugin() { }

    public static AegisGuard create(Path dataFolder) {
        return create(dataFolder, new FakeEconomy());
    }

    public static AegisGuard create(Path dataFolder, FakeEconomy economy) {
        AegisGuard plugin = mock(AegisGuard.class);
        YamlConfiguration config = YamlConfiguration.loadConfiguration(
                new File("src/main/resources/config.yml"));
        FakeDataStore store = new FakeDataStore();
        Logger logger = Logger.getLogger("aegisguard-test");

        when(plugin.getConfig()).thenReturn(config);
        when(plugin.getDataFolder()).thenReturn(dataFolder.toFile());
        when(plugin.getLogger()).thenReturn(logger);

        // Build mocks before stubbing — creating a mock inside thenReturn()
        // trips Mockito's UnfinishedStubbing check.
        AegisScheduler scheduler = ImmediateScheduler.immediate();
        ConsoleMessages console = new ConsoleMessages(plugin);
        MessagesUtil messages = mock(MessagesUtil.class);
        AGConfig agConfig = new AGConfig(plugin);

        when(plugin.scheduler()).thenReturn(scheduler);
        when(plugin.store()).thenReturn(store);
        when(plugin.vault()).thenReturn(economy.vault());
        when(plugin.eco()).thenReturn(economy.eco());
        when(plugin.console()).thenReturn(console);
        when(plugin.msg()).thenReturn(messages);
        when(plugin.cfg()).thenReturn(agConfig);
        return plugin;
    }

    /** The fake store behind {@link AegisGuard#store()}. */
    public static FakeDataStore store(AegisGuard plugin) {
        return (FakeDataStore) plugin.store();
    }

    /** A {@link org.bukkit.entity.Player} stub wired for {@code sendMessage} capture. */
    public static Player onlinePlayer(java.util.UUID id, String name) {
        Player player = mock(Player.class);
        when(player.getUniqueId()).thenReturn(id);
        when(player.getName()).thenReturn(name);
        when(player.isOnline()).thenReturn(true);
        return player;
    }
}
