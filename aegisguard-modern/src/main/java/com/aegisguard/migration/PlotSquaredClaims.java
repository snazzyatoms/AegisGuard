package com.aegisguard.migration;

import java.io.File;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.ResultSetMetaData;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

/**
 * Reads PlotSquared v6/v7 claim data without linking the PlotSquared API.
 *
 * <p>Plot ids are converted with the classic square-grid formula used by
 * {@code ClassicPlotManager}: for plot {@code (px, pz)}, size {@code S} and
 * road width {@code R}, the owned rectangle is</p>
 *
 * <pre>
 * offset = floor(R / 2)
 * stride = S + R
 * min = id * stride - S - offset
 * max = id * stride - offset - 1
 * </pre>
 *
 * <p>That spans exactly {@code S} blocks and leaves {@code R} blocks of road
 * between neighbours. Default PlotSquared values are {@code S=42}, {@code R=7}.
 * Merged mega-plots are stored as one row per cell, so each cell becomes its
 * own claim. Augmented (partial) worlds are not a separate layout here.</p>
 *
 * <p>PlotSquared's SQL names are historical: {@code plot_helpers} holds trusted
 * players and {@code plot_trusted} holds members. This reader keeps that mapping.</p>
 */
public final class PlotSquaredClaims {

    public static final int DEFAULT_PLOT_SIZE = 42;
    public static final int DEFAULT_ROAD_WIDTH = 7;

    private PlotSquaredClaims() {
    }

    public record Area(int plotSize, int roadWidth, boolean explicit) {
        public static final Area DEFAULT = new Area(DEFAULT_PLOT_SIZE, DEFAULT_ROAD_WIDTH, false);

        public Area {
            if (plotSize < 1) plotSize = DEFAULT_PLOT_SIZE;
            if (roadWidth < 0) roadWidth = DEFAULT_ROAD_WIDTH;
        }
    }

    public record Storage(
            boolean mysql,
            String prefix,
            String sqliteDatabase,
            String host,
            int port,
            String database,
            String username,
            String password
    ) {
        public static Storage sqliteDefaults() {
            return new Storage(false, "", "storage", "localhost", 3306, "", "", "");
        }
    }

    public record ImportedPlot(
            UUID owner,
            String world,
            int minX,
            int minZ,
            int maxX,
            int maxZ,
            String alias,
            Map<UUID, String> members,
            Set<UUID> denied,
            Map<String, Boolean> flags,
            boolean usedDefaultGeometry
    ) {
    }

    /**
     * Classic PlotSquared bottom/top corners, normalized so index 0/1 are the
     * minimum X/Z and index 2/3 are the maximum.
     */
    public static int[] bounds(int plotX, int plotZ, int plotSize, int roadWidth) {
        int size = Math.max(1, plotSize);
        int road = Math.max(0, roadWidth);
        int offset = (int) Math.floor(road / 2.0d);
        int stride = size + road;
        int x1 = plotX * stride - size - offset;
        int z1 = plotZ * stride - size - offset;
        int x2 = plotX * stride - offset - 1;
        int z2 = plotZ * stride - offset - 1;
        return new int[]{
                Math.min(x1, x2), Math.min(z1, z2),
                Math.max(x1, x2), Math.max(z1, z2)
        };
    }

    public static Area resolve(Map<String, Area> areas, String worldKey) {
        if (worldKey == null || areas == null || areas.isEmpty()) return Area.DEFAULT;
        Area exact = areas.get(worldKey);
        if (exact != null) return exact;
        int semi = worldKey.indexOf(';');
        if (semi > 0) {
            Area base = areas.get(worldKey.substring(0, semi));
            if (base != null) return base;
        }
        return Area.DEFAULT;
    }

    /**
     * Walk a worlds.yml document (root map, as SnakeYAML or a Bukkit section
     * converted to nested maps) and index plot size / road width by world and area.
     */
    public static Map<String, Area> areasFrom(Map<String, Object> root) {
        Map<String, Area> areas = new LinkedHashMap<>();
        if (root == null || root.isEmpty()) return areas;
        Object worlds = root.get("worlds");
        if (!(worlds instanceof Map<?, ?> worldMap)) return areas;
        for (Map.Entry<?, ?> entry : worldMap.entrySet()) {
            if (!(entry.getValue() instanceof Map<?, ?> section)) continue;
            String world = String.valueOf(entry.getKey());
            Area direct = areaOf(section);
            if (direct != null) areas.put(world, direct);
            Object nested = section.get("areas");
            if (!(nested instanceof Map<?, ?> areaMap)) continue;
            for (Map.Entry<?, ?> areaEntry : areaMap.entrySet()) {
                if (!(areaEntry.getValue() instanceof Map<?, ?> body)) continue;
                Area parsed = areaOf(body);
                if (parsed == null) parsed = direct;
                if (parsed == null) continue;
                String areaName = String.valueOf(areaEntry.getKey());
                areas.put(areaName, parsed);
                areas.put(world + ";" + areaName, parsed);
                areas.putIfAbsent(world, parsed);
            }
        }
        return areas;
    }

    public static Storage storageFrom(Map<String, Object> root) {
        if (root == null) return Storage.sqliteDefaults();
        Map<String, Object> storage = map(root.get("storage"));
        String prefix = firstString(root.get("prefix"), storage == null ? null : storage.get("prefix"), "");
        Map<String, Object> sqlite = firstMap(root.get("sqlite"), storage == null ? null : storage.get("sqlite"));
        Map<String, Object> mysql = firstMap(root.get("mysql"), storage == null ? null : storage.get("mysql"));
        String implementation = storage == null ? "" : string(storage.get("implementation"));
        boolean mysqlOn = bool(mysql == null ? null : mysql.get("use"))
                || "mysql".equalsIgnoreCase(implementation)
                || "mariadb".equalsIgnoreCase(implementation);
        if (bool(sqlite == null ? null : sqlite.get("use"))) mysqlOn = false;
        String dbName = firstString(
                sqlite == null ? null : sqlite.get("db"),
                "storage");
        String host = firstString(mysql == null ? null : mysql.get("host"), "localhost");
        int port = integer(mysql == null ? null : mysql.get("port"), 3306);
        String database = firstString(mysql == null ? null : mysql.get("database"), "");
        String username = firstString(mysql == null ? null : mysql.get("username"),
                mysql == null ? null : mysql.get("user"), "");
        String password = firstString(mysql == null ? null : mysql.get("password"), "");
        return new Storage(mysqlOn, sanitizePrefix(prefix), dbName, host, port, database, username, password);
    }

    public static File sqliteFile(File plotSquaredFolder, Storage storage) {
        String name = storage == null || storage.sqliteDatabase() == null || storage.sqliteDatabase().isBlank()
                ? "storage" : storage.sqliteDatabase().trim();
        List<File> candidates = new ArrayList<>();
        if (name.endsWith(".db")) candidates.add(new File(plotSquaredFolder, name));
        candidates.add(new File(plotSquaredFolder, name + ".db"));
        candidates.add(new File(plotSquaredFolder, name));
        candidates.add(new File(plotSquaredFolder, "storage.db"));
        candidates.add(new File(new File(plotSquaredFolder, "storage"), name.endsWith(".db") ? name : name + ".db"));
        for (File candidate : candidates) {
            if (candidate.isFile()) return candidate;
        }
        return candidates.get(0);
    }

    public static List<ImportedPlot> readDatabase(Connection connection, String prefix, Map<String, Area> areas)
            throws SQLException {
        if (connection == null) return List.of();
        String tablePrefix = sanitizePrefix(prefix);
        Map<Integer, PlotSeed> seeds = new LinkedHashMap<>();
        String plotSql = "SELECT id, plot_id_x, plot_id_z, owner, world FROM `" + tablePrefix + "plot`";
        try (PreparedStatement statement = connection.prepareStatement(plotSql);
             ResultSet rows = statement.executeQuery()) {
            while (rows.next()) {
                UUID owner = uuid(rows.getString("owner"));
                if (owner == null) continue;
                int id = rows.getInt("id");
                seeds.put(id, new PlotSeed(
                        id,
                        rows.getInt("plot_id_x"),
                        rows.getInt("plot_id_z"),
                        owner,
                        rows.getString("world")));
            }
        }
        if (seeds.isEmpty()) return List.of();

        Map<Integer, Map<UUID, String>> members = new LinkedHashMap<>();
        // plot_trusted is the member ("added") tier; plot_helpers is trusted.
        readTier(connection, tablePrefix, "plot_trusted", "member", members);
        readTier(connection, tablePrefix, "plot_helpers", "trusted", members);
        Map<Integer, Set<UUID>> denied = readDenied(connection, tablePrefix);
        Map<Integer, String> alias = new LinkedHashMap<>();
        Map<Integer, Boolean> denyEntry = new LinkedHashMap<>();
        Map<Integer, Map<String, String>> legacyFlags = new LinkedHashMap<>();
        readSettings(connection, tablePrefix, alias, denyEntry, legacyFlags);
        Map<Integer, Map<String, String>> flagRows = readFlagTable(connection, tablePrefix);

        List<ImportedPlot> imported = new ArrayList<>();
        for (PlotSeed seed : seeds.values()) {
            if (seed.world == null || seed.world.isBlank()) continue;
            Area area = resolve(areas, seed.world);
            int[] box = bounds(seed.plotX, seed.plotZ, area.plotSize(), area.roadWidth());
            Map<String, Boolean> flags = new LinkedHashMap<>();
            applyFlags(flags, legacyFlags.get(seed.id));
            applyFlags(flags, flagRows.get(seed.id));
            if (Boolean.TRUE.equals(denyEntry.get(seed.id))) flags.put("entry", false);
            finishBuildFlag(flags);
            String name = alias.get(seed.id);
            imported.add(new ImportedPlot(
                    seed.owner,
                    seed.world,
                    box[0], box[1], box[2], box[3],
                    name == null ? "" : name,
                    members.getOrDefault(seed.id, Map.of()),
                    denied.getOrDefault(seed.id, Set.of()),
                    flags,
                    !area.explicit()));
        }
        return imported;
    }

    /**
     * Map one PlotSquared flag onto AegisGuard's boolean flags.
     * Unknown or numeric flags are ignored. {@code break}/{@code place} are held
     * until {@link #finishBuildFlag(Map)} so public build is only opened when both are allowed.
     */
    public static void applyFlag(Map<String, Boolean> flags, String name, String rawValue) {
        if (flags == null || name == null || rawValue == null) return;
        Boolean value = boolOrNull(rawValue);
        if (value == null) return;
        switch (name.trim().toLowerCase(Locale.ROOT)) {
            case "pvp" -> flags.put("pvp", value);
            case "explosion", "explosions", "tnt" -> flags.put("tnt-damage", value);
            case "fire-spread", "firespread" -> flags.put("fire-spread", value);
            case "hostile-spawn", "mob-spawning", "mobspawning" -> flags.put("mobs", value);
            case "animal-spawn", "animal-spawning" -> flags.put("animals", value);
            case "use", "interact" -> flags.put("interact", value);
            case "break" -> flags.put("ps-break", value);
            case "place" -> flags.put("ps-place", value);
            default -> {
            }
        }
    }

    public static void finishBuildFlag(Map<String, Boolean> flags) {
        if (flags == null) return;
        Boolean canBreak = flags.remove("ps-break");
        Boolean canPlace = flags.remove("ps-place");
        if (Boolean.TRUE.equals(canBreak) && Boolean.TRUE.equals(canPlace)) {
            // AegisGuard build=false means the claim is open for everyone to build.
            flags.put("build", false);
        }
    }

    public static UUID uuid(String raw) {
        if (raw == null) return null;
        String text = raw.trim();
        if (text.isEmpty() || "*".equals(text) || "none".equalsIgnoreCase(text)) return null;
        if (text.length() == 32 && text.indexOf('-') < 0) {
            text = text.substring(0, 8) + "-" + text.substring(8, 12) + "-"
                    + text.substring(12, 16) + "-" + text.substring(16, 20) + "-"
                    + text.substring(20);
        }
        try {
            return UUID.fromString(text);
        } catch (IllegalArgumentException ignored) {
            return null;
        }
    }

    public static String sanitizePrefix(String raw) {
        if (raw == null) return "";
        String cleaned = raw.replace("`", "").trim();
        if (!cleaned.matches("[A-Za-z0-9_]*")) return "";
        return cleaned;
    }

    private static void applyFlags(Map<String, Boolean> flags, Map<String, String> raw) {
        if (raw == null) return;
        for (Map.Entry<String, String> entry : raw.entrySet()) {
            applyFlag(flags, entry.getKey(), entry.getValue());
        }
    }

    private static void readTier(Connection connection, String prefix, String table, String role,
                                 Map<Integer, Map<UUID, String>> into) throws SQLException {
        String sql = "SELECT plot_plot_id, user_uuid FROM `" + prefix + table + "`";
        try (PreparedStatement statement = connection.prepareStatement(sql);
             ResultSet rows = statement.executeQuery()) {
            while (rows.next()) {
                UUID id = uuid(rows.getString("user_uuid"));
                if (id == null) continue;
                into.computeIfAbsent(rows.getInt("plot_plot_id"), ignored -> new LinkedHashMap<>())
                        .put(id, role);
            }
        } catch (SQLException error) {
            if (!missingTable(error)) throw error;
        }
    }

    private static Map<Integer, Set<UUID>> readDenied(Connection connection, String prefix) throws SQLException {
        Map<Integer, Set<UUID>> denied = new LinkedHashMap<>();
        String sql = "SELECT plot_plot_id, user_uuid FROM `" + prefix + "plot_denied`";
        try (PreparedStatement statement = connection.prepareStatement(sql);
             ResultSet rows = statement.executeQuery()) {
            while (rows.next()) {
                UUID id = uuid(rows.getString("user_uuid"));
                if (id == null) continue;
                denied.computeIfAbsent(rows.getInt("plot_plot_id"), ignored -> new LinkedHashSet<>()).add(id);
            }
        } catch (SQLException error) {
            if (!missingTable(error)) throw error;
        }
        return denied;
    }

    private static void readSettings(Connection connection, String prefix,
                                     Map<Integer, String> alias,
                                     Map<Integer, Boolean> denyEntry,
                                     Map<Integer, Map<String, String>> legacyFlags) throws SQLException {
        String sql = "SELECT * FROM `" + prefix + "plot_settings`";
        try (PreparedStatement statement = connection.prepareStatement(sql);
             ResultSet rows = statement.executeQuery()) {
            Set<String> columns = columns(rows);
            while (rows.next()) {
                if (!columns.contains("plot_plot_id")) continue;
                int id = rows.getInt("plot_plot_id");
                if (columns.contains("alias")) {
                    String name = rows.getString("alias");
                    if (name != null && !name.isBlank()) alias.put(id, name.trim());
                }
                if (columns.contains("deny_entry")) {
                    denyEntry.put(id, rows.getInt("deny_entry") != 0);
                }
                if (columns.contains("flags")) {
                    String packed = rows.getString("flags");
                    Map<String, String> parsed = parseLegacyFlags(packed);
                    if (!parsed.isEmpty()) legacyFlags.put(id, parsed);
                }
            }
        } catch (SQLException error) {
            if (!missingTable(error)) throw error;
        }
    }

    private static Map<Integer, Map<String, String>> readFlagTable(Connection connection, String prefix)
            throws SQLException {
        Map<Integer, Map<String, String>> flags = new LinkedHashMap<>();
        String sql = "SELECT plot_id, flag, value FROM `" + prefix + "plot_flags`";
        try (PreparedStatement statement = connection.prepareStatement(sql);
             ResultSet rows = statement.executeQuery()) {
            while (rows.next()) {
                String name = rows.getString("flag");
                if (name == null || name.isBlank()) continue;
                flags.computeIfAbsent(rows.getInt("plot_id"), ignored -> new LinkedHashMap<>())
                        .put(name, rows.getString("value"));
            }
        } catch (SQLException error) {
            if (!missingTable(error)) throw error;
        }
        return flags;
    }

    static Map<String, String> parseLegacyFlags(String packed) {
        Map<String, String> flags = new LinkedHashMap<>();
        if (packed == null || packed.isBlank()) return flags;
        for (String element : packed.split(",")) {
            int split = element.indexOf(':');
            if (split <= 0 || split >= element.length() - 1) continue;
            String name = element.substring(0, split).trim();
            String value = element.substring(split + 1).trim().replace('\u00af', ':').replace('\u00b4', ',');
            if (!name.isEmpty() && !value.isEmpty()) flags.put(name, value);
        }
        return flags;
    }

    private static Set<String> columns(ResultSet rows) throws SQLException {
        ResultSetMetaData meta = rows.getMetaData();
        Set<String> names = new LinkedHashSet<>();
        for (int i = 1; i <= meta.getColumnCount(); i++) {
            String label = meta.getColumnLabel(i);
            if (label != null) names.add(label.toLowerCase(Locale.ROOT));
        }
        return names;
    }

    private static boolean missingTable(SQLException error) {
        String message = error.getMessage() == null ? "" : error.getMessage().toLowerCase(Locale.ROOT);
        return message.contains("no such table")
                || message.contains("doesn't exist")
                || message.contains("does not exist")
                || message.contains("unknown table");
    }

    private static Area areaOf(Map<?, ?> section) {
        Integer size = nestedInt(section, "plot", "size");
        Integer road = nestedInt(section, "road", "width");
        if (size == null && road == null) return null;
        return new Area(
                size == null ? DEFAULT_PLOT_SIZE : size,
                road == null ? DEFAULT_ROAD_WIDTH : road,
                true);
    }

    private static Integer nestedInt(Map<?, ?> section, String child, String key) {
        Object nested = section.get(child);
        if (!(nested instanceof Map<?, ?> map)) return null;
        return integerOrNull(map.get(key));
    }

    @SuppressWarnings("unchecked")
    private static Map<String, Object> map(Object value) {
        if (!(value instanceof Map<?, ?> raw)) return null;
        Map<String, Object> copy = new LinkedHashMap<>();
        for (Map.Entry<?, ?> entry : raw.entrySet()) {
            if (entry.getKey() != null) copy.put(String.valueOf(entry.getKey()), entry.getValue());
        }
        return copy;
    }

    private static Map<String, Object> firstMap(Object first, Object second) {
        Map<String, Object> primary = map(first);
        return primary != null ? primary : map(second);
    }

    private static String string(Object value) {
        return value == null ? "" : String.valueOf(value).trim();
    }

    private static String firstString(Object... values) {
        String fallback = "";
        if (values.length > 0 && values[values.length - 1] instanceof String last) {
            fallback = last;
        }
        int end = values.length;
        if (values.length > 0 && values[values.length - 1] instanceof String) end--;
        for (int i = 0; i < end; i++) {
            String text = string(values[i]);
            if (!text.isEmpty()) return text;
        }
        return fallback;
    }

    private static boolean bool(Object value) {
        if (value instanceof Boolean flag) return flag;
        if (value instanceof Number number) return number.intValue() != 0;
        String text = string(value).toLowerCase(Locale.ROOT);
        return text.equals("true") || text.equals("yes") || text.equals("1");
    }

    private static Boolean boolOrNull(String raw) {
        String text = raw.trim().toLowerCase(Locale.ROOT);
        return switch (text) {
            case "true", "yes", "allow", "1" -> Boolean.TRUE;
            case "false", "no", "deny", "0" -> Boolean.FALSE;
            default -> null;
        };
    }

    private static int integer(Object value, int fallback) {
        Integer parsed = integerOrNull(value);
        return parsed == null ? fallback : parsed;
    }

    private static Integer integerOrNull(Object value) {
        if (value instanceof Number number) return number.intValue();
        if (value == null) return null;
        try {
            return Integer.parseInt(String.valueOf(value).trim());
        } catch (NumberFormatException ignored) {
            return null;
        }
    }

    private record PlotSeed(int id, int plotX, int plotZ, UUID owner, String world) {
    }
}
