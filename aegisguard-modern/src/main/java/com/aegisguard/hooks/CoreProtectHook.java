package com.aegisguard.hooks;

import com.aegisguard.AegisGuard;
import com.aegisguard.util.Safe;
import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.block.data.BlockData;
import org.bukkit.plugin.Plugin;

import java.lang.reflect.Method;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.Consumer;

/**
 * Soft CoreProtect logger for block edits AegisGuard itself performs
 * (build restores and wilderness revert).
 *
 * <p>The CoreProtect API jar is a {@code provided} dependency, but this class
 * binds it by reflection and is loaded only after CoreProtect is detected.
 * A server without CoreProtect never initializes these classes, so startup
 * cannot fail with {@code NoClassDefFoundError}.</p>
 *
 * <p>Callers must already be on the region that owns the block
 * ({@link com.aegisguard.scheduler.AegisScheduler#runAt}). CoreProtect copies
 * the block into its queue on the calling thread; hopping to another region
 * would make that read illegal on Folia. This hook does not schedule work.</p>
 */
public final class CoreProtectHook implements BlockChangeLogger {

    private static final int MIN_API = 6;

    private final Object api;
    private final Method logRemoval;
    private final Method logPlacement;
    private final boolean removalDataIsString;
    private final boolean placementDataIsString;
    private final String user;
    private final Consumer<String> warn;
    private final AtomicBoolean warned = new AtomicBoolean();

    private CoreProtectHook(Object api, Method logRemoval, Method logPlacement, String user, Consumer<String> warn) {
        this.api = api;
        this.logRemoval = logRemoval;
        this.logPlacement = logPlacement;
        this.removalDataIsString = logRemoval.getParameterTypes()[3] == String.class;
        this.placementDataIsString = logPlacement.getParameterTypes()[3] == String.class;
        this.user = user;
        this.warn = warn == null ? ignored -> { } : warn;
    }

    /**
     * Bind the installed CoreProtect plugin. Returns the inactive logger when
     * the API is missing, disabled, or older than the block-data overloads.
     */
    public static BlockChangeLogger create(AegisGuard plugin) {
        if (plugin == null) return BlockChangeLogger.inactive();
        try {
            Plugin coreProtect = plugin.getServer().getPluginManager().getPlugin("CoreProtect");
            if (coreProtect == null) return BlockChangeLogger.inactive();
            Method getApi = coreProtect.getClass().getMethod("getAPI");
            Object api = getApi.invoke(coreProtect);
            String configured = plugin.getConfig().getString("hooks.coreprotect.user", "#aegisguard");
            return bind(api, configured, detail -> plugin.console().warning(
                    "log_coreprotect_log_failed",
                    "CoreProtect log call failed: {ERROR}",
                    "ERROR", detail == null ? "" : detail));
        } catch (Exception | LinkageError e) {
            Safe.note("CoreProtectHook.bind", e);
            return BlockChangeLogger.inactive();
        }
    }

    /**
     * Bind an already-resolved CoreProtect API object. Visible so tests can
     * exercise the reflection lookup without a running server.
     */
    public static BlockChangeLogger bind(Object api, String configuredUser) {
        return bind(api, configuredUser, null);
    }

    public static BlockChangeLogger bind(Object api, String configuredUser, Consumer<String> warn) {
        if (api == null) return BlockChangeLogger.inactive();
        try {
            if (!apiEnabled(api)) return BlockChangeLogger.inactive();
            if (!apiVersionSupported(api)) return BlockChangeLogger.inactive();
            Method removal = findLogMethod(api.getClass(), "logRemoval");
            Method placement = findLogMethod(api.getClass(), "logPlacement");
            if (removal == null || placement == null) return BlockChangeLogger.inactive();
            return new CoreProtectHook(api, removal, placement, sanitizeUser(configuredUser), warn);
        } catch (Exception | LinkageError e) {
            Safe.note("CoreProtectHook.create", e);
            return BlockChangeLogger.inactive();
        }
    }

    @Override
    public boolean active() {
        return true;
    }

    @Override
    public void logChange(Location location, BlockData before, BlockData after) {
        if (location == null || location.getWorld() == null) return;
        if (before != null && before.equals(after)) return;
        try {
            if (before != null) invoke(logRemoval, removalDataIsString, location, before);
            if (after != null) invoke(logPlacement, placementDataIsString, location, after);
        } catch (Exception | LinkageError error) {
            if (warned.compareAndSet(false, true)) {
                // Logging must never fail a restore or a wilderness revert.
                String detail = error.getMessage() == null ? error.getClass().getSimpleName() : error.getMessage();
                warn.accept(detail);
            }
        }
    }

    private void invoke(Method method, boolean dataIsString, Location location, BlockData data) throws Exception {
        Object payload = dataIsString ? data.getAsString() : data;
        method.invoke(api, user, location, data.getMaterial(), payload);
    }

    private static boolean apiEnabled(Object api) {
        try {
            Method isEnabled = api.getClass().getMethod("isEnabled");
            Object result = isEnabled.invoke(api);
            return result instanceof Boolean enabled && enabled;
        } catch (NoSuchMethodException ignored) {
            return true;
        } catch (Exception | LinkageError e) {
            Safe.note("CoreProtectHook.apiEnabled", e);
            return false;
        }
    }

    private static boolean apiVersionSupported(Object api) {
        try {
            Method version = api.getClass().getMethod("APIVersion");
            Object result = version.invoke(api);
            if (result instanceof Number number) return number.intValue() >= MIN_API;
            return true;
        } catch (NoSuchMethodException ignored) {
            return true;
        } catch (Exception | LinkageError e) {
            Safe.note("CoreProtectHook.apiVersion", e);
            return false;
        }
    }

    /**
     * CoreProtect 2.x exposes {@code logRemoval}/{@code logPlacement} as
     * {@code (String user, Location, Material, BlockData)} since API 6, and some
     * builds use a {@code String} block-data argument instead.
     */
    static Method findLogMethod(Class<?> type, String name) {
        Method stringFallback = null;
        for (Method method : type.getMethods()) {
            if (!method.getName().equals(name)) continue;
            Class<?>[] params = method.getParameterTypes();
            if (params.length != 4) continue;
            if (params[0] != String.class) continue;
            if (!Location.class.isAssignableFrom(params[1])) continue;
            if (!Material.class.isAssignableFrom(params[2])) continue;
            if (BlockData.class.isAssignableFrom(params[3])) return method;
            if (params[3] == String.class) stringFallback = method;
        }
        return stringFallback;
    }

    static String sanitizeUser(String configured) {
        String user = configured == null ? "" : configured.trim();
        if (user.isEmpty()) user = "#aegisguard";
        if (user.length() > 32) user = user.substring(0, 32);
        return user;
    }
}
