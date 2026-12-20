package com.aegisguard;

import com.aegisguard.scheduler.AegisScheduler;
import com.aegisguard.util.EffectUtil;
import com.aegisguard.util.MessagesUtil;
import org.bukkit.Bukkit;
import org.bukkit.command.CommandSender;
import org.bukkit.configuration.file.YamlConfiguration;
import org.bukkit.entity.Player;
import org.bukkit.plugin.PluginManager;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.mockito.ArgumentCaptor;
import org.mockito.MockedStatic;

import java.lang.reflect.Field;
import java.nio.file.Path;
import java.util.Collections;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;
import java.util.logging.Logger;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.doNothing;
import static org.mockito.Mockito.doReturn;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.mockStatic;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.mockito.Mockito.withSettings;

/**
 * #275 — reload feedback sounds must be handed to the player's entity
 * scheduler, and a scheduler that refuses the reload must drop the gate.
 */
class Issue275ReloadFeedbackTest {

    @TempDir
    Path tempDir;

    @Test
    void reloadSuccessPlaysConfirmOnThePlayerEntityScheduler() {
        Fixture fixture = soundingPlugin();
        Runnable onApplied = mock(Runnable.class);
        AtomicReference<Throwable> globalError = captureGlobalFailures(fixture.scheduler);

        try (MockedStatic<Bukkit> ignored = offlineServer()) {
            fixture.plugin.reloadAegisGuard(false, fixture.player, onApplied);
        }

        assertNull(globalError.get(), () -> "global apply threw " + globalError.get());
        assertFalse(fixture.plugin.isReloading());
        verify(onApplied).run();
        Runnable sound = entitySound(fixture);
        verify(fixture.effects, never()).playConfirm(any());
        verify(fixture.effects, never()).playError(any());
        sound.run();
        verify(fixture.effects).playConfirm(fixture.player);
        verify(fixture.effects, never()).playError(any());
    }

    @Test
    void reloadFailurePlaysErrorOnThePlayerEntityScheduler() {
        Fixture fixture = soundingPlugin();
        doThrow(new IllegalStateException("config unreadable")).when(fixture.plugin).reloadConfig();
        Runnable onApplied = mock(Runnable.class);
        AtomicReference<Throwable> globalError = captureGlobalFailures(fixture.scheduler);

        try (MockedStatic<Bukkit> ignored = offlineServer()) {
            fixture.plugin.reloadAegisGuard(false, fixture.player, onApplied);
        }

        assertNull(globalError.get(), () -> "global apply threw " + globalError.get());
        assertFalse(fixture.plugin.isReloading());
        verify(onApplied, never()).run();
        Runnable sound = entitySound(fixture);
        verify(fixture.effects, never()).playConfirm(any());
        verify(fixture.effects, never()).playError(any());
        sound.run();
        verify(fixture.effects).playError(fixture.player);
        verify(fixture.effects, never()).playConfirm(any());
    }

    @Test
    void rejectedOrThrowingAsyncDispatchReleasesTheReloadGate() {
        for (AegisScheduler.DispatchResult rejected : new AegisScheduler.DispatchResult[] {
                AegisScheduler.DispatchResult.REJECTED_SHUTDOWN,
                AegisScheduler.DispatchResult.FAILED
        }) {
            AegisScheduler scheduler = mock(AegisScheduler.class);
            when(scheduler.runAsync(any())).thenReturn(rejected);
            AegisGuard plugin = pluginWith(scheduler);

            plugin.reloadAegisGuard(false, mock(CommandSender.class), null);
            assertFalse(plugin.isReloading(), rejected.name());
            plugin.reloadAegisGuard(false, null, null);
            assertFalse(plugin.isReloading(), rejected.name());
            verify(scheduler, times(2)).runAsync(any());
            verify(scheduler, never()).runGlobal(any());
        }

        AegisScheduler scheduler = mock(AegisScheduler.class);
        doThrow(new IllegalStateException("scheduler shut down")).when(scheduler).runAsync(any());
        AegisGuard plugin = pluginWith(scheduler);

        plugin.reloadAegisGuard(false, null, null);
        assertFalse(plugin.isReloading());
        plugin.reloadAegisGuard(false, null, null);
        assertFalse(plugin.isReloading());
        verify(scheduler, times(2)).runAsync(any());
    }

    @Test
    void rejectedOrThrowingGlobalDispatchReleasesTheReloadGate() {
        AegisScheduler rejected = inlineAsync();
        when(rejected.runGlobal(any())).thenReturn(AegisScheduler.DispatchResult.REJECTED_SHUTDOWN);
        AegisGuard rejectedPlugin = pluginWith(rejected);
        doThrow(new IllegalStateException("config unreadable")).when(rejectedPlugin).reloadConfig();

        rejectedPlugin.reloadAegisGuard(false, mock(Player.class), null);
        assertFalse(rejectedPlugin.isReloading());
        rejectedPlugin.reloadAegisGuard(false, null, null);
        assertFalse(rejectedPlugin.isReloading());
        verify(rejected, times(2)).runAsync(any());
        verify(rejected, never()).runEntity(any(), any(), any());

        AegisScheduler thrown = inlineAsync();
        doThrow(new IllegalStateException("global region shut down")).when(thrown).runGlobal(any());
        AegisGuard thrownPlugin = pluginWith(thrown);
        doThrow(new IllegalStateException("config unreadable")).when(thrownPlugin).reloadConfig();

        thrownPlugin.reloadAegisGuard(false, null, null);
        assertFalse(thrownPlugin.isReloading());
        thrownPlugin.reloadAegisGuard(false, null, null);
        assertFalse(thrownPlugin.isReloading());
        verify(thrown, times(2)).runGlobal(any());
        verify(thrown, never()).runEntity(any(), any(), any());
    }

    private Runnable entitySound(Fixture fixture) {
        ArgumentCaptor<Runnable> entity = ArgumentCaptor.forClass(Runnable.class);
        verify(fixture.scheduler).runEntity(eq(fixture.player), entity.capture(), isNull());
        verify(fixture.plugin, never()).runMain(any(), any());
        return entity.getValue();
    }

    private AtomicReference<Throwable> captureGlobalFailures(AegisScheduler scheduler) {
        AtomicReference<Throwable> globalError = new AtomicReference<>();
        doAnswer(invocation -> {
            try {
                invocation.getArgument(0, Runnable.class).run();
            } catch (Throwable error) {
                globalError.set(error);
                throw error;
            }
            return AegisScheduler.DispatchResult.ACCEPTED;
        }).when(scheduler).runGlobal(any());
        return globalError;
    }

    private Fixture soundingPlugin() {
        AegisScheduler scheduler = inlineAsync();
        AegisGuard plugin = pluginWith(scheduler);
        YamlConfiguration yaml = disabledSideEffects();
        doReturn(yaml).when(plugin).getConfig();
        doNothing().when(plugin).reloadConfig();
        doNothing().when(plugin).saveConfig();
        doReturn(tempDir.toFile()).when(plugin).getDataFolder();
        EffectUtil effects = mock(EffectUtil.class);
        doReturn(effects).when(plugin).effects();
        return new Fixture(plugin, scheduler, effects, mock(Player.class));
    }

    private static AegisScheduler inlineAsync() {
        AegisScheduler scheduler = mock(AegisScheduler.class);
        when(scheduler.runAsync(any())).thenAnswer(invocation -> {
            invocation.getArgument(0, Runnable.class).run();
            return AegisScheduler.DispatchResult.ACCEPTED;
        });
        return scheduler;
    }

    private static YamlConfiguration disabledSideEffects() {
        YamlConfiguration yaml = new YamlConfiguration();
        yaml.set("localization.extract_defaults", false);
        yaml.set("claim_blocks.enabled", false);
        yaml.set("full_plot_renting.enabled", false);
        yaml.set("upkeep.enabled", false);
        yaml.set("economy.upkeep.enabled", false);
        yaml.set("mob_barrier.enabled", false);
        yaml.set("wilderness_revert.enabled", false);
        yaml.set("hooks.coreprotect.enabled", false);
        yaml.set("gui.bedrock.detect", false);
        return yaml;
    }

    private static MockedStatic<Bukkit> offlineServer() {
        MockedStatic<Bukkit> bukkit = mockStatic(Bukkit.class);
        PluginManager plugins = mock(PluginManager.class);
        bukkit.when(Bukkit::getPluginManager).thenReturn(plugins);
        bukkit.when(Bukkit::getOnlinePlayers).thenReturn(Collections.emptyList());
        when(plugins.getPlugin(any())).thenReturn(null);
        return bukkit;
    }

    private static AegisGuard pluginWith(AegisScheduler scheduler) {
        AegisGuard plugin = mock(AegisGuard.class, withSettings().defaultAnswer(org.mockito.Answers.CALLS_REAL_METHODS));
        installReloadGate(plugin);
        setField(plugin, "platformScheduler", scheduler);
        doReturn(Logger.getLogger("aegisguard-issue-275")).when(plugin).getLogger();
        doReturn(mock(MessagesUtil.class)).when(plugin).msg();
        return plugin;
    }

    /** Mocks skip field initializers, so the real gate has to be installed. */
    private static void installReloadGate(AegisGuard plugin) {
        try {
            Field field = AegisGuard.class.getDeclaredField("reloading");
            field.setAccessible(true);
            field.set(plugin, new AtomicBoolean(false));
        } catch (IllegalAccessException denied) {
            try {
                java.lang.invoke.MethodHandles.privateLookupIn(AegisGuard.class, java.lang.invoke.MethodHandles.lookup())
                        .findVarHandle(AegisGuard.class, "reloading", AtomicBoolean.class)
                        .set(plugin, new AtomicBoolean(false));
            } catch (ReflectiveOperationException error) {
                throw new AssertionError(error);
            }
        } catch (ReflectiveOperationException error) {
            throw new AssertionError(error);
        }
    }

    private static void setField(Object target, String name, Object value) {
        try {
            Field field = AegisGuard.class.getDeclaredField(name);
            field.setAccessible(true);
            field.set(target, value);
        } catch (ReflectiveOperationException error) {
            throw new AssertionError(error);
        }
    }

    private record Fixture(AegisGuard plugin, AegisScheduler scheduler, EffectUtil effects, Player player) {}
}
