package com.aegisguard.migration;

import com.aegisguard.util.Log;
import com.aegisguard.AegisGuard;
import com.aegisguard.data.Plot;
import com.aegisguard.util.Safe;
import org.bukkit.Bukkit;
import org.bukkit.ChatColor;
import org.bukkit.Location;
import org.bukkit.World;
import org.bukkit.command.CommandSender;
import org.bukkit.configuration.ConfigurationSection;
import org.bukkit.configuration.file.FileConfiguration;
import org.bukkit.configuration.file.YamlConfiguration;
import org.bukkit.entity.Player;

import java.io.File;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.*;
import java.util.*;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.stream.Stream;

/**
 * MigrationManager - v1.0.0
 * Handles importing claims from other land protection plugins:
 *   - GriefPrevention (YAML + MySQL/MariaDB)
 *   - GriefDefender (Hocon + MySQL/MariaDB)
 *   - Lands (YAML + MySQL)
 *   - PlotSquared (SQLite/MySQL, classic square grid)
 *
 * Features:
 *   ✅ Async import to prevent server lag
 *   ✅ Progress reporting
 *   ✅ Overlap detection (skip or force)
 *   ✅ Dry-run mode for preview
 *   ✅ Detailed logging
 *   ✅ Folia-compatible
 */
public class MigrationManager {

    private final AegisGuard plugin;
    private final Log log;
    private volatile boolean migrationInProgress = false;

    // Supported source plugins
    public enum SourcePlugin {
        GRIEFPREVENTION("GriefPrevention"),
        GRIEFDEFENDER("GriefDefender"),
        LANDS("Lands"),
        PLOTSQUARED("PlotSquared");

        private final String displayName;

        SourcePlugin(String displayName) {
            this.displayName = displayName;
        }

        public String getDisplayName() {
            return displayName;
        }

        public static SourcePlugin fromString(String name) {
            if (name == null) return null;
            String lower = name.toLowerCase(Locale.ROOT);
            return switch (lower) {
                case "griefprevention", "gp" -> GRIEFPREVENTION;
                case "griefdefender", "gd" -> GRIEFDEFENDER;
                case "lands" -> LANDS;
                case "plotsquared", "ps", "plot2" -> PLOTSQUARED;
                default -> null;
            };
        }
    }

    // Migration options
    public static class MigrationOptions {
        public boolean dryRun = false;           // Preview only, don't actually import
        public boolean forceOverlap = false;     // Import even if overlapping
        public boolean importTrusted = true;     // Import trusted players as members
        public boolean importFlags = true;       // Import flag settings
        public String worldFilter = null;        // Only import from specific world (null = all)
        public UUID ownerFilter = null;          // Only import specific owner's claims (null = all)
        public Integer focusX = null;            // Optional exact-claim targeting from migration wand
        public Integer focusZ = null;
    }

    // Migration result
    public static class MigrationResult {
        public int totalFound = 0;
        public int imported = 0;
        public int skippedOverlap = 0;
        public int skippedError = 0;
        public int skippedFiltered = 0;
        public List<String> errors = new ArrayList<>();
        public long durationMs = 0;
        public String focusedOwnerName;
        public String focusedWorld;
        public Integer focusedX1;
        public Integer focusedZ1;
        public Integer focusedX2;
        public Integer focusedZ2;
        public String focusedName;
        public int focusedTrustedCount = 0;
        public int focusedFlagCount = 0;

        public String getSummary() {
            StringBuilder sb = new StringBuilder();
            sb.append("&6═══════════════════════════════════════\n");
            sb.append("&e         Migration Complete\n");
            sb.append("&6═══════════════════════════════════════\n");
            sb.append("&7Total claims found: &f").append(totalFound).append("\n");
            sb.append("&aSuccessfully imported: &f").append(imported).append("\n");
            if (skippedOverlap > 0) {
                sb.append("&eSkipped (overlap): &f").append(skippedOverlap).append("\n");
            }
            if (skippedFiltered > 0) {
                sb.append("&eSkipped (filtered): &f").append(skippedFiltered).append("\n");
            }
            if (skippedError > 0) {
                sb.append("&cSkipped (errors): &f").append(skippedError).append("\n");
            }
            sb.append("&7Duration: &f").append(durationMs).append("ms\n");
            sb.append("&6═══════════════════════════════════════");
            return sb.toString();
        }
    }

    // Internal claim representation for migration
    private static class MigrationClaim {
        UUID sourceId;
        UUID ownerUUID;
        String ownerName;
        String sourcePlugin;
        String sourceLabel;
        String world;
        int x1, z1, x2, z2;
        Map<UUID, String> trusted = new HashMap<>();      // UUID -> role
        Set<UUID> denied = new HashSet<>();
        Map<String, Boolean> flags = new HashMap<>();
        String welcomeMessage;
        String farewellMessage;
        String entryTitle;
        String entrySubtitle;
        String plotName;
        String description;
        String plotStatus;
    }

    public MigrationManager(AegisGuard plugin) {
        this.plugin = plugin;
        this.log = Log.of(plugin, "Migration");
    }

    /**
     * Check if a migration is currently in progress.
     */
    public boolean isMigrationInProgress() {
        return migrationInProgress;
    }

    /**
     * Get list of detected source plugins that have data available.
     */
    public List<SourcePlugin> getAvailableSources() {
        List<SourcePlugin> available = new ArrayList<>();

        // Check GriefPrevention
        File gpFolder = new File(plugin.getDataFolder().getParentFile(), "GriefPreventionData");
        File gpAltFolder = new File(plugin.getDataFolder().getParentFile(), "GriefPrevention");
        if (gpFolder.exists() || gpAltFolder.exists() || 
            Bukkit.getPluginManager().isPluginEnabled("GriefPrevention")) {
            available.add(SourcePlugin.GRIEFPREVENTION);
        }

        // Check GriefDefender
        File gdFolder = new File(plugin.getDataFolder().getParentFile(), "GriefDefender");
        if (gdFolder.exists() || Bukkit.getPluginManager().isPluginEnabled("GriefDefender")) {
            available.add(SourcePlugin.GRIEFDEFENDER);
        }

        // Check Lands
        File landsFolder = new File(plugin.getDataFolder().getParentFile(), "Lands");
        if (landsFolder.exists() || Bukkit.getPluginManager().isPluginEnabled("Lands")) {
            available.add(SourcePlugin.LANDS);
        }

        // Check PlotSquared (folder still counts after the plugin is removed)
        File plotSquaredFolder = new File(plugin.getDataFolder().getParentFile(), "PlotSquared");
        if (plotSquaredFolder.exists() || Bukkit.getPluginManager().isPluginEnabled("PlotSquared")) {
            available.add(SourcePlugin.PLOTSQUARED);
        }

        return available;
    }

    /**
     * Start a migration from the specified source plugin.
     * Runs asynchronously and reports progress to the sender.
     */
    public CompletableFuture<MigrationResult> startMigration(
            CommandSender sender,
            SourcePlugin source,
            MigrationOptions options
    ) {
        if (migrationInProgress) {
            return CompletableFuture.failedFuture(
                    new IllegalStateException("A migration is already in progress!")
            );
        }

        migrationInProgress = true;
        MigrationResult result = new MigrationResult();
        long startTime = System.currentTimeMillis();

        return CompletableFuture.supplyAsync(() -> {
            try {
                sendMsg(sender, "&6Starting migration from &e" + source.getDisplayName() + "&6...");

                if (options.dryRun) {
                    sendMsg(sender, "&e⚠ DRY RUN MODE - No changes will be made");
                }

                List<MigrationClaim> claims = switch (source) {
                    case GRIEFPREVENTION -> loadGriefPreventionClaims(sender);
                    case GRIEFDEFENDER -> loadGriefDefenderClaims(sender);
                    case LANDS -> loadLandsClaims(sender);
                    case PLOTSQUARED -> loadPlotSquaredClaims(sender);
                };

                result.totalFound = claims.size();
                sendMsg(sender, "&7Found &f" + result.totalFound + "&7 claims to process...");

                // Process claims
                int processed = 0;
                for (MigrationClaim claim : claims) {
                    processed++;

                    // Progress update every 50 claims
                    if (processed % 50 == 0) {
                        sendMsg(sender, "&7Processing... &f" + processed + "/" + result.totalFound);
                    }

                    // Apply filters
                    if (options.worldFilter != null && !options.worldFilter.equalsIgnoreCase(claim.world)) {
                        result.skippedFiltered++;
                        continue;
                    }

                    if (options.ownerFilter != null && !options.ownerFilter.equals(claim.ownerUUID)) {
                        result.skippedFiltered++;
                        continue;
                    }

                    if (!matchesFocusedLocation(claim, options)) {
                        result.skippedFiltered++;
                        continue;
                    }

                    captureFocusedSummary(result, claim, options);

                    // Check for overlap
                    boolean overlaps = plugin.store().isAreaOverlapping(
                            null, claim.world, claim.x1, claim.z1, claim.x2, claim.z2
                    );

                    if (overlaps && !options.forceOverlap) {
                        result.skippedOverlap++;
                        continue;
                    }

                    // Actually import (unless dry run)
                    if (!options.dryRun) {
                        try {
                            importClaim(claim, options);
                            result.imported++;
                        } catch (Exception e) {
                            result.skippedError++;
                            result.errors.add("Failed to import claim at " + 
                                    claim.world + " (" + claim.x1 + "," + claim.z1 + "): " + e.getMessage());
                            log.warn("log_migration_error", "Migration error", e);
                        }
                    } else {
                        result.imported++; // Count as "would be imported" in dry run
                    }
                }

                result.durationMs = System.currentTimeMillis() - startTime;

                // Send summary
                for (String line : result.getSummary().split("\n")) {
                    sendMsg(sender, line);
                }

                // Log errors if any
                if (!result.errors.isEmpty() && result.errors.size() <= 10) {
                    sendMsg(sender, "&cErrors encountered:");
                    for (String error : result.errors) {
                        sendMsg(sender, "&7- " + error);
                    }
                } else if (!result.errors.isEmpty()) {
                    sendMsg(sender, "&c" + result.errors.size() + " errors occurred. Check console for details.");
                    for (String error : result.errors) {
                        log.warn("log_migration_import_error", "{ERROR}", "ERROR", error);
                    }
                }

                return result;

            } catch (Exception e) {
                log.severe("log_migration_failed", "Migration failed", e);
                result.errors.add("Fatal error: " + e.getMessage());
                throw new RuntimeException("Migration failed: " + e.getMessage(), e);
            } finally {
                migrationInProgress = false;
            }
        });
    }

    // =========================================================================
    // GRIEF PREVENTION LOADER
    // =========================================================================

    private List<MigrationClaim> loadGriefPreventionClaims(CommandSender sender) {
        List<MigrationClaim> claims = new ArrayList<>();

        // Try YAML storage first
        File gpDataFolder = new File(plugin.getDataFolder().getParentFile(), "GriefPreventionData");
        if (!gpDataFolder.exists()) {
            gpDataFolder = new File(plugin.getDataFolder().getParentFile(), "GriefPrevention");
        }

        if (gpDataFolder.exists()) {
            File claimsFolder = new File(gpDataFolder, "ClaimData");
            if (claimsFolder.exists() && claimsFolder.isDirectory()) {
                sendMsg(sender, "&7Loading GriefPrevention claims from YAML...");
                claims.addAll(loadGPYamlClaims(claimsFolder));
            }

            // Also check for world-specific folders
            File worldContainer = new File(gpDataFolder, "WorldData");
            if (worldContainer.exists()) {
                for (File worldFolder : Objects.requireNonNull(worldContainer.listFiles(File::isDirectory))) {
                    File worldClaims = new File(worldFolder, "ClaimData");
                    if (worldClaims.exists()) {
                        claims.addAll(loadGPYamlClaims(worldClaims));
                    }
                }
            }
        }

        // Try database if configured
        File gpConfig = new File(gpDataFolder, "config.yml");
        if (gpConfig.exists()) {
            FileConfiguration cfg = YamlConfiguration.loadConfiguration(gpConfig);
            String dbUrl = cfg.getString("GriefPrevention.Database.URL");
            if (dbUrl != null && !dbUrl.isEmpty() && dbUrl.contains("mysql")) {
                sendMsg(sender, "&7Loading GriefPrevention claims from MySQL...");
                String user = cfg.getString("GriefPrevention.Database.UserName", "");
                String pass = cfg.getString("GriefPrevention.Database.Password", "");
                claims.addAll(loadGPDatabaseClaims(dbUrl, user, pass));
            }
        }

        return claims;
    }

    private List<MigrationClaim> loadGPYamlClaims(File claimsFolder) {
        List<MigrationClaim> claims = new ArrayList<>();

        File[] files = claimsFolder.listFiles((dir, name) -> name.endsWith(".yml"));
        if (files == null) return claims;

        for (File file : files) {
            try {
                FileConfiguration cfg = YamlConfiguration.loadConfiguration(file);

                // Skip admin claims (no owner)
                String ownerStr = cfg.getString("Owner");
                if (ownerStr == null || ownerStr.isEmpty()) continue;

                MigrationClaim claim = new MigrationClaim();

                // Parse owner (GP stores as UUID or name)
                try {
                    claim.ownerUUID = UUID.fromString(ownerStr);
                    claim.ownerName = Bukkit.getOfflinePlayer(claim.ownerUUID).getName();
                    if (claim.ownerName == null) claim.ownerName = "Unknown";
                    claim.sourcePlugin = SourcePlugin.GRIEFPREVENTION.name();
                    claim.sourceLabel = SourcePlugin.GRIEFPREVENTION.getDisplayName();
                } catch (IllegalArgumentException e) {
                    // It's a player name, need to look up UUID
                    claim.ownerName = ownerStr;
                    claim.ownerUUID = Bukkit.getOfflinePlayer(ownerStr).getUniqueId();
                    claim.sourcePlugin = SourcePlugin.GRIEFPREVENTION.name();
                    claim.sourceLabel = SourcePlugin.GRIEFPREVENTION.getDisplayName();
                }

                // Parse coordinates
                // GP format: "Lesser Boundary Corner" = "world;x;y;z"
                String lesserCorner = cfg.getString("Lesser Boundary Corner");
                String greaterCorner = cfg.getString("Greater Boundary Corner");

                if (lesserCorner == null || greaterCorner == null) continue;

                String[] lesser = lesserCorner.split(";");
                String[] greater = greaterCorner.split(";");

                if (lesser.length < 4 || greater.length < 4) continue;

                claim.world = lesser[0];
                claim.x1 = Integer.parseInt(lesser[1]);
                claim.z1 = Integer.parseInt(lesser[3]);
                claim.x2 = Integer.parseInt(greater[1]);
                claim.z2 = Integer.parseInt(greater[3]);

                // Parse trusted players (Builders, Containers, Accessors, Managers)
                parseTrustedList(cfg.getStringList("Builders"), claim, "member");
                parseTrustedList(cfg.getStringList("Containers"), claim, "member");
                parseTrustedList(cfg.getStringList("Accessors"), claim, "visitor");
                parseTrustedList(cfg.getStringList("Managers"), claim, "trusted");

                // GP flags (if any)
                if (cfg.contains("Flags")) {
                    ConfigurationSection flags = cfg.getConfigurationSection("Flags");
                    if (flags != null) {
                        for (String key : flags.getKeys(false)) {
                            claim.flags.put(mapGPFlag(key), flags.getBoolean(key));
                        }
                    }
                }

                claim.plotName = cfg.getString("Name");
                claim.description = cfg.getString("Description");
                claim.welcomeMessage = cfg.getString("Greeting");
                claim.farewellMessage = cfg.getString("Farewell");
                claim.plotStatus = "ACTIVE";

                // Generate source ID from filename
                String fileName = file.getName().replace(".yml", "");
                try {
                    claim.sourceId = UUID.fromString(fileName);
                } catch (IllegalArgumentException e) {
                    claim.sourceId = UUID.nameUUIDFromBytes(fileName.getBytes());
                }

                claims.add(claim);

            } catch (Exception e) {
                log.warn("log_migration_gp_file", "Failed to parse GP claim file: {FILE} - {ERROR}", e, "FILE", file.getName());
            }
        }

        return claims;
    }

    private List<MigrationClaim> loadGPDatabaseClaims(String url, String user, String pass) {
        List<MigrationClaim> claims = new ArrayList<>();

        try (Connection conn = DriverManager.getConnection(url, user, pass)) {
            String query = "SELECT * FROM griefprevention_claimdata WHERE parentid = -1"; // Top-level claims only

            try (PreparedStatement stmt = conn.prepareStatement(query);
                 ResultSet rs = stmt.executeQuery()) {

                while (rs.next()) {
                    try {
                        MigrationClaim claim = new MigrationClaim();

                        String ownerStr = rs.getString("owner");
                        if (ownerStr == null || ownerStr.isEmpty()) continue;

                        try {
                            claim.ownerUUID = UUID.fromString(ownerStr);
                            claim.ownerName = Bukkit.getOfflinePlayer(claim.ownerUUID).getName();
                            if (claim.ownerName == null) claim.ownerName = "Unknown";
                            claim.sourcePlugin = SourcePlugin.GRIEFPREVENTION.name();
                            claim.sourceLabel = SourcePlugin.GRIEFPREVENTION.getDisplayName();
                        } catch (IllegalArgumentException e) {
                            claim.ownerName = ownerStr;
                            claim.ownerUUID = Bukkit.getOfflinePlayer(ownerStr).getUniqueId();
                            claim.sourcePlugin = SourcePlugin.GRIEFPREVENTION.name();
                            claim.sourceLabel = SourcePlugin.GRIEFPREVENTION.getDisplayName();
                        }

                        // Parse corners
                        String lesserCorner = rs.getString("lessercorner");
                        String greaterCorner = rs.getString("greatercorner");

                        if (lesserCorner == null || greaterCorner == null) continue;

                        String[] lesser = lesserCorner.split(";");
                        String[] greater = greaterCorner.split(";");

                        if (lesser.length < 4 || greater.length < 4) continue;

                        claim.world = lesser[0];
                        claim.x1 = Integer.parseInt(lesser[1]);
                        claim.z1 = Integer.parseInt(lesser[3]);
                        claim.x2 = Integer.parseInt(greater[1]);
                        claim.z2 = Integer.parseInt(greater[3]);

                        // Parse builders/trusted
                        String builders = rs.getString("builders");
                        String containers = rs.getString("containers");
                        String accessors = rs.getString("accessors");
                        String managers = rs.getString("managers");

                        if (builders != null) parseGPTrustedString(builders, claim, "member");
                        if (containers != null) parseGPTrustedString(containers, claim, "member");
                        if (accessors != null) parseGPTrustedString(accessors, claim, "visitor");
                        if (managers != null) parseGPTrustedString(managers, claim, "trusted");

                        claim.sourceId = UUID.nameUUIDFromBytes(
                                (claim.world + claim.x1 + claim.z1).getBytes()
                        );
                        claim.plotStatus = "ACTIVE";

                        claims.add(claim);

                    } catch (Exception e) {
                        log.warn("log_migration_gp_db", "Failed to parse GP database claim: {ERROR}", e);
                    }
                }
            }

        } catch (SQLException e) {
            log.warn("log_migration_gp_connect", "Failed to connect to GriefPrevention database: {ERROR}", e);
        }

        return claims;
    }

    private void parseTrustedList(List<String> list, MigrationClaim claim, String role) {
        if (list == null) return;
        for (String entry : list) {
            if (entry == null || entry.isEmpty() || entry.startsWith("[")) continue; // Skip permission groups
            try {
                UUID uuid = UUID.fromString(entry);
                if (!uuid.equals(claim.ownerUUID)) {
                    claim.trusted.put(uuid, role);
                }
            } catch (IllegalArgumentException e) {
                // Player name, try lookup
                UUID uuid = Bukkit.getOfflinePlayer(entry).getUniqueId();
                if (!uuid.equals(claim.ownerUUID)) {
                    claim.trusted.put(uuid, role);
                }
            }
        }
    }

    private void parseGPTrustedString(String data, MigrationClaim claim, String role) {
        if (data == null || data.isEmpty()) return;
        String[] entries = data.split(";");
        for (String entry : entries) {
            if (entry == null || entry.isEmpty() || entry.startsWith("[")) continue;
            try {
                UUID uuid = UUID.fromString(entry);
                if (!uuid.equals(claim.ownerUUID)) {
                    claim.trusted.put(uuid, role);
                }
            } catch (IllegalArgumentException ignored) {}
        }
    }

    private String mapGPFlag(String gpFlag) {
        return switch (gpFlag.toLowerCase()) {
            case "pvp" -> "pvp";
            case "explosions", "tnt" -> "tnt-damage";
            case "firespread" -> "fire-spread";
            case "mobspawning" -> "mobs";
            case "enderpearlaccess" -> "interact";
            default -> gpFlag.toLowerCase();
        };
    }

    // =========================================================================
    // GRIEF DEFENDER LOADER
    // =========================================================================

    private List<MigrationClaim> loadGriefDefenderClaims(CommandSender sender) {
        List<MigrationClaim> claims = new ArrayList<>();

        File gdFolder = new File(plugin.getDataFolder().getParentFile(), "GriefDefender");
        if (!gdFolder.exists()) {
            sendMsg(sender, "&cGriefDefender data folder not found!");
            return claims;
        }

        // Check for HOCON files (default storage)
        File claimsFolder = new File(gdFolder, "worlds");
        if (claimsFolder.exists()) {
            sendMsg(sender, "&7Loading GriefDefender claims from HOCON...");
            claims.addAll(loadGDHoconClaims(claimsFolder));
        }

        // Check config for database
        File gdConfig = new File(gdFolder, "global.conf");
        if (gdConfig.exists()) {
            try {
                String content = Files.readString(gdConfig.toPath());
                if (content.contains("storage-method=mysql") || content.contains("storage-method=mariadb")) {
                    sendMsg(sender, "&7Loading GriefDefender claims from database...");
                    claims.addAll(loadGDDatabaseClaims(gdFolder));
                }
            } catch (IOException ignored) {}
        }

        return claims;
    }

    private List<MigrationClaim> loadGDHoconClaims(File worldsFolder) {
        List<MigrationClaim> claims = new ArrayList<>();

        // GD structure: worlds/<world>/claims/<uuid>.conf
        for (File worldFolder : Objects.requireNonNull(worldsFolder.listFiles(File::isDirectory))) {
            String worldName = worldFolder.getName();
            File claimsDir = new File(worldFolder, "claims");

            if (!claimsDir.exists()) continue;

            // Recursive search for claim files
            try (Stream<Path> paths = Files.walk(claimsDir.toPath())) {
                paths.filter(p -> p.toString().endsWith(".conf"))
                        .forEach(path -> {
                            try {
                                MigrationClaim claim = parseGDHoconClaim(path.toFile(), worldName);
                                if (claim != null) claims.add(claim);
                            } catch (Exception e) {
                                log.warn("log_migration_gd_claim", "Failed to parse GD claim: {PATH} - {ERROR}", e, "PATH", String.valueOf(path));
                            }
                        });
            } catch (IOException e) {
                log.warn("log_migration_gd_scan", "Failed to scan GD claims folder: {ERROR}", e);
            }
        }

        return claims;
    }

    private MigrationClaim parseGDHoconClaim(File file, String worldName) throws IOException {
        // Simple HOCON parser for GD claim format
        String content = Files.readString(file.toPath());

        MigrationClaim claim = new MigrationClaim();
        claim.world = worldName;

        // Extract owner UUID
        String ownerMatch = extractHoconValue(content, "owner-uuid");
        if (ownerMatch == null || ownerMatch.isEmpty()) return null;

        try {
            claim.ownerUUID = UUID.fromString(ownerMatch);
            claim.ownerName = Bukkit.getOfflinePlayer(claim.ownerUUID).getName();
            if (claim.ownerName == null) claim.ownerName = "Unknown";
            claim.sourcePlugin = SourcePlugin.GRIEFDEFENDER.name();
            claim.sourceLabel = SourcePlugin.GRIEFDEFENDER.getDisplayName();
        } catch (IllegalArgumentException e) {
            return null;
        }

        // Extract bounds
        String lesserX = extractHoconValue(content, "lesser-boundary-corner", "x");
        String lesserZ = extractHoconValue(content, "lesser-boundary-corner", "z");
        String greaterX = extractHoconValue(content, "greater-boundary-corner", "x");
        String greaterZ = extractHoconValue(content, "greater-boundary-corner", "z");

        if (lesserX == null || lesserZ == null || greaterX == null || greaterZ == null) {
            return null;
        }

        claim.x1 = Integer.parseInt(lesserX);
        claim.z1 = Integer.parseInt(lesserZ);
        claim.x2 = Integer.parseInt(greaterX);
        claim.z2 = Integer.parseInt(greaterZ);

        // Extract UUID from filename
        String fileName = file.getName().replace(".conf", "");
        try {
            claim.sourceId = UUID.fromString(fileName);
        } catch (IllegalArgumentException e) {
            claim.sourceId = UUID.nameUUIDFromBytes(fileName.getBytes());
        }

        // Parse trusted (accessors, builders, containers, managers)
        parseGDTrusted(content, "accessors", claim, "visitor");
        parseGDTrusted(content, "builders", claim, "member");
        parseGDTrusted(content, "containers", claim, "member");
        parseGDTrusted(content, "managers", claim, "trusted");
        claim.plotName = extractHoconValue(content, "name");
        claim.welcomeMessage = extractHoconValue(content, "greeting");
        claim.entryTitle = extractHoconValue(content, "greeting-title");
        claim.entrySubtitle = extractHoconValue(content, "greeting-subtitle");
        claim.plotStatus = "ACTIVE";

        return claim;
    }

    private String extractHoconValue(String content, String... keys) {
        // Simple extraction - looks for key=value or key { nested }
        StringBuilder keyPath = new StringBuilder();
        for (int i = 0; i < keys.length; i++) {
            if (i > 0) keyPath.append(".*?");
            keyPath.append(keys[i]);
        }

        java.util.regex.Pattern pattern = java.util.regex.Pattern.compile(
                keys[keys.length - 1] + "\\s*[=:]\\s*\"?([^\"\\s,}]+)\"?"
        );
        java.util.regex.Matcher matcher = pattern.matcher(content);

        if (matcher.find()) {
            return matcher.group(1);
        }
        return null;
    }

    private void parseGDTrusted(String content, String section, MigrationClaim claim, String role) {
        // Look for section=[uuid1, uuid2] or section { uuid1={} }
        int start = content.indexOf(section + "=[");
        if (start != -1) {
            int end = content.indexOf("]", start);
            if (end != -1) {
                String list = content.substring(start + section.length() + 2, end);
                for (String entry : list.split(",")) {
                    String uuid = entry.trim().replace("\"", "");
                    if (uuid.isEmpty()) continue;
                    try {
                        UUID parsed = UUID.fromString(uuid);
                        if (!parsed.equals(claim.ownerUUID)) {
                            claim.trusted.put(parsed, role);
                        }
                    } catch (IllegalArgumentException ignored) {}
                }
            }
        }
    }

    private List<MigrationClaim> loadGDDatabaseClaims(File gdFolder) {
        List<MigrationClaim> claims = new ArrayList<>();

        // Read database config from global.conf
        File config = new File(gdFolder, "global.conf");
        if (!config.exists()) return claims;

        try {
            String content = Files.readString(config.toPath());

            String address = extractHoconValue(content, "address");
            String database = extractHoconValue(content, "database");
            String username = extractHoconValue(content, "username");
            String password = extractHoconValue(content, "password");

            if (address == null || database == null) return claims;

            String url = "jdbc:mysql://" + address + "/" + database;

            try (Connection conn = DriverManager.getConnection(url, username, password)) {
                String query = "SELECT * FROM gd_claims WHERE type = 'basic'";

                try (PreparedStatement stmt = conn.prepareStatement(query);
                     ResultSet rs = stmt.executeQuery()) {

                    while (rs.next()) {
                        try {
                            MigrationClaim claim = new MigrationClaim();

                            claim.ownerUUID = UUID.fromString(rs.getString("owner_uuid"));
                            claim.ownerName = Bukkit.getOfflinePlayer(claim.ownerUUID).getName();
                            if (claim.ownerName == null) claim.ownerName = "Unknown";
                            claim.sourcePlugin = SourcePlugin.GRIEFDEFENDER.name();
                            claim.sourceLabel = SourcePlugin.GRIEFDEFENDER.getDisplayName();

                            claim.world = rs.getString("world_uuid");
                            // GD may store world UUID, need to convert
                            World world = Bukkit.getWorld(UUID.fromString(claim.world));
                            if (world != null) claim.world = world.getName();

                            claim.x1 = rs.getInt("lesser_x");
                            claim.z1 = rs.getInt("lesser_z");
                            claim.x2 = rs.getInt("greater_x");
                            claim.z2 = rs.getInt("greater_z");

                            claim.sourceId = UUID.fromString(rs.getString("uuid"));
                            claim.plotStatus = "ACTIVE";

                            claims.add(claim);

                        } catch (Exception e) {
                            log.warn("log_migration_gd_db", "Failed to parse GD database claim: {ERROR}", e);
                        }
                    }
                }

            } catch (SQLException e) {
                log.warn("log_migration_gd_connect", "Failed to connect to GriefDefender database: {ERROR}", e);
            }

        } catch (IOException e) {
            log.warn("log_migration_gd_config", "Failed to read GriefDefender config: {ERROR}", e);
        }

        return claims;
    }

    // =========================================================================
    // LANDS LOADER
    // =========================================================================

    private List<MigrationClaim> loadLandsClaims(CommandSender sender) {
        List<MigrationClaim> claims = new ArrayList<>();

        File landsFolder = new File(plugin.getDataFolder().getParentFile(), "Lands");
        if (!landsFolder.exists()) {
            sendMsg(sender, "&cLands data folder not found!");
            return claims;
        }

        // Lands stores data in lands/<uuid>.yml
        File dataFolder = new File(landsFolder, "lands");
        if (dataFolder.exists()) {
            sendMsg(sender, "&7Loading Lands claims from YAML...");
            claims.addAll(loadLandsYamlClaims(dataFolder));
        }

        return claims;
    }

    private List<MigrationClaim> loadLandsYamlClaims(File landsFolder) {
        List<MigrationClaim> claims = new ArrayList<>();

        File[] files = landsFolder.listFiles((dir, name) -> name.endsWith(".yml"));
        if (files == null) return claims;

        for (File file : files) {
            try {
                FileConfiguration cfg = YamlConfiguration.loadConfiguration(file);

                String ownerStr = cfg.getString("owner");
                if (ownerStr == null || ownerStr.isEmpty()) continue;

                UUID ownerUUID;
                try {
                    ownerUUID = UUID.fromString(ownerStr);
                } catch (IllegalArgumentException e) {
                    continue;
                }

                String ownerName = Bukkit.getOfflinePlayer(ownerUUID).getName();
                if (ownerName == null) ownerName = "Unknown";

                // Lands uses chunks, we need to convert to coordinates
                ConfigurationSection chunks = cfg.getConfigurationSection("chunks");
                if (chunks == null) continue;

                // Group chunks by world and find bounding box
                Map<String, int[]> worldBounds = new HashMap<>();

                for (String chunkKey : chunks.getKeys(false)) {
                    // Format: "world:x:z" or just "x:z"
                    String[] parts = chunkKey.split(":");
                    String worldName;
                    int chunkX, chunkZ;

                    if (parts.length == 3) {
                        worldName = parts[0];
                        chunkX = Integer.parseInt(parts[1]);
                        chunkZ = Integer.parseInt(parts[2]);
                    } else if (parts.length == 2) {
                        worldName = cfg.getString("world", "world");
                        chunkX = Integer.parseInt(parts[0]);
                        chunkZ = Integer.parseInt(parts[1]);
                    } else {
                        continue;
                    }

                    // Convert chunk to block coords
                    int blockX1 = chunkX << 4;
                    int blockZ1 = chunkZ << 4;
                    int blockX2 = blockX1 + 15;
                    int blockZ2 = blockZ1 + 15;

                    worldBounds.compute(worldName, (k, bounds) -> {
                        if (bounds == null) {
                            return new int[]{blockX1, blockZ1, blockX2, blockZ2};
                        }
                        bounds[0] = Math.min(bounds[0], blockX1);
                        bounds[1] = Math.min(bounds[1], blockZ1);
                        bounds[2] = Math.max(bounds[2], blockX2);
                        bounds[3] = Math.max(bounds[3], blockZ2);
                        return bounds;
                    });
                }

                // Create a claim for each world's bounding box
                for (Map.Entry<String, int[]> entry : worldBounds.entrySet()) {
                    MigrationClaim claim = new MigrationClaim();
                    claim.ownerUUID = ownerUUID;
                    claim.ownerName = ownerName;
                    claim.sourcePlugin = SourcePlugin.LANDS.name();
                    claim.sourceLabel = SourcePlugin.LANDS.getDisplayName();
                    claim.world = entry.getKey();
                    claim.x1 = entry.getValue()[0];
                    claim.z1 = entry.getValue()[1];
                    claim.x2 = entry.getValue()[2];
                    claim.z2 = entry.getValue()[3];

                    // Generate source ID
                    String fileName = file.getName().replace(".yml", "");
                    try {
                        claim.sourceId = UUID.fromString(fileName);
                    } catch (IllegalArgumentException e) {
                        claim.sourceId = UUID.nameUUIDFromBytes((fileName + entry.getKey()).getBytes());
                    }

                    // Parse trusted players
                    ConfigurationSection members = cfg.getConfigurationSection("members");
                    if (members != null) {
                        for (String memberKey : members.getKeys(false)) {
                            try {
                                UUID memberUUID = UUID.fromString(memberKey);
                                if (!memberUUID.equals(ownerUUID)) {
                                    String role = members.getString(memberKey + ".role", "member");
                                    claim.trusted.put(memberUUID, mapLandsRole(role));
                                }
                            } catch (IllegalArgumentException ignored) {}
                        }
                    }

                    // Parse flags
                    ConfigurationSection flags = cfg.getConfigurationSection("flags");
                    if (flags != null) {
                        for (String flagKey : flags.getKeys(false)) {
                            claim.flags.put(mapLandsFlag(flagKey), flags.getBoolean(flagKey));
                        }
                    }

                    // Messages
                    claim.plotName = cfg.getString("name");
                    claim.description = cfg.getString("title");
                    claim.welcomeMessage = cfg.getString("enter-message");
                    claim.farewellMessage = cfg.getString("leave-message");
                    claim.plotStatus = "ACTIVE";

                    claims.add(claim);
                }

            } catch (Exception e) {
                log.warn("log_migration_lands_file", "Failed to parse Lands file: {FILE} - {ERROR}", e, "FILE", file.getName());
            }
        }

        return claims;
    }

    private String mapLandsRole(String landsRole) {
        if (landsRole == null) return "member";
        return switch (landsRole.toLowerCase()) {
            case "owner" -> "owner";
            case "admin", "moderator" -> "trusted";
            case "member" -> "member";
            default -> "visitor";
        };
    }

    private String mapLandsFlag(String landsFlag) {
        if (landsFlag == null) return landsFlag;
        return switch (landsFlag.toLowerCase()) {
            case "block_break", "block_place" -> "build";
            case "interact_general" -> "interact";
            case "attack_player" -> "pvp";
            case "monster_spawn" -> "mobs";
            case "animal_spawn" -> "animals";
            case "tnt_griefing" -> "tnt-damage";
            case "fire_spread" -> "fire-spread";
            default -> landsFlag.toLowerCase().replace("_", "-");
        };
    }

    // =========================================================================
    // PLOTSQUARED LOADER
    // =========================================================================

    private List<MigrationClaim> loadPlotSquaredClaims(CommandSender sender) {
        List<MigrationClaim> claims = new ArrayList<>();
        File folder = new File(plugin.getDataFolder().getParentFile(), "PlotSquared");
        if (!folder.isDirectory()) {
            sendKey(sender, "migration_ps_folder_missing");
            return claims;
        }

        try {
            PlotSquaredClaims.Storage storage = PlotSquaredClaims.storageFrom(readYamlMap(storageFile(folder)));
            Map<String, PlotSquaredClaims.Area> areas = PlotSquaredClaims.areasFrom(readYamlMap(worldsFile(folder)));
            sendKey(sender, storage.mysql() ? "migration_ps_loading_mysql" : "migration_ps_loading_sqlite");

            List<PlotSquaredClaims.ImportedPlot> rows;
            if (storage.mysql()) {
                if (storage.database() == null || storage.database().isBlank()) {
                    sendKey(sender, "migration_ps_mysql_name_missing");
                    return claims;
                }
                String url = "jdbc:mysql://" + storage.host() + ":" + storage.port() + "/" + storage.database();
                try (Connection connection = DriverManager.getConnection(url, storage.username(), storage.password())) {
                    rows = PlotSquaredClaims.readDatabase(connection, storage.prefix(), areas);
                }
            } else {
                File database = PlotSquaredClaims.sqliteFile(folder, storage);
                if (!database.isFile()) {
                    sendKey(sender, "migration_ps_database_missing");
                    return claims;
                }
                Class.forName("org.sqlite.JDBC");
                String url = "jdbc:sqlite:" + database.getAbsolutePath() + "?mode=ro";
                try (Connection connection = openSqlite(url, database)) {
                    rows = PlotSquaredClaims.readDatabase(connection, storage.prefix(), areas);
                }
            }

            boolean warnedDefault = false;
            for (PlotSquaredClaims.ImportedPlot row : rows) {
                if (row.usedDefaultGeometry() && !warnedDefault) {
                    warnedDefault = true;
                    plugin.console().warning("log_ps_default_geometry",
                            "PlotSquared worlds.yml had no plot size for {WORLD}. Using the classic default (42 block plots, road width 7).",
                            "WORLD", row.world() == null ? "" : row.world());
                }
                claims.add(toMigrationClaim(row));
            }
            sendKey(sender, "migration_ps_loaded", "COUNT", Integer.toString(claims.size()));
        } catch (ClassNotFoundException e) {
            plugin.console().warning("log_ps_sqlite_driver",
                    "PlotSquared import needs the SQLite driver (org.sqlite.JDBC): {ERROR}",
                    "ERROR", e.getMessage() == null ? "" : e.getMessage());
            sendKey(sender, "migration_ps_sqlite_driver_missing");
        } catch (Exception e) {
            plugin.console().warning("log_ps_read_failed",
                    "Failed to read PlotSquared data: {ERROR}",
                    "ERROR", e.getMessage() == null ? "" : e.getMessage());
            sendKey(sender, "migration_ps_read_failed");
        }
        return claims;
    }

    private File storageFile(File folder) {
        File modern = new File(folder, "config/storage.yml");
        if (modern.isFile()) return modern;
        File settings = new File(folder, "settings/settings.yml");
        if (settings.isFile()) return settings;
        File legacy = new File(folder, "config/settings.yml");
        return legacy.isFile() ? legacy : modern;
    }

    private File worldsFile(File folder) {
        File config = new File(folder, "config/worlds.yml");
        if (config.isFile()) return config;
        File settings = new File(folder, "settings/worlds.yml");
        return settings.isFile() ? settings : config;
    }

    private Map<String, Object> readYamlMap(File file) {
        if (file == null || !file.isFile()) return Map.of();
        YamlConfiguration yaml = YamlConfiguration.loadConfiguration(file);
        return sectionToMap(yaml);
    }

    private Map<String, Object> sectionToMap(ConfigurationSection section) {
        Map<String, Object> out = new LinkedHashMap<>();
        if (section == null) return out;
        for (String key : section.getKeys(false)) {
            if (section.isConfigurationSection(key)) {
                out.put(key, sectionToMap(section.getConfigurationSection(key)));
            } else {
                out.put(key, section.get(key));
            }
        }
        return out;
    }

    private Connection openSqlite(String readOnlyUrl, File database) throws SQLException {
        try {
            return DriverManager.getConnection(readOnlyUrl);
        } catch (SQLException readOnlyFailed) {
            return DriverManager.getConnection("jdbc:sqlite:" + database.getAbsolutePath());
        }
    }

    private MigrationClaim toMigrationClaim(PlotSquaredClaims.ImportedPlot row) {
        MigrationClaim claim = new MigrationClaim();
        claim.ownerUUID = row.owner();
        claim.ownerName = ownerName(row.owner());
        claim.sourcePlugin = SourcePlugin.PLOTSQUARED.name();
        claim.sourceLabel = SourcePlugin.PLOTSQUARED.getDisplayName();
        claim.world = bukkitWorldName(row.world());
        claim.x1 = row.minX();
        claim.z1 = row.minZ();
        claim.x2 = row.maxX();
        claim.z2 = row.maxZ();
        claim.plotName = row.alias();
        claim.plotStatus = "ACTIVE";
        claim.sourceId = UUID.nameUUIDFromBytes(
                (row.world() + ":" + row.minX() + ":" + row.minZ() + ":" + row.owner()).getBytes());
        for (Map.Entry<UUID, String> member : row.members().entrySet()) {
            if (member.getKey() != null && !member.getKey().equals(row.owner())) {
                claim.trusted.put(member.getKey(), member.getValue());
            }
        }
        claim.denied.addAll(row.denied());
        claim.flags.putAll(row.flags());
        return claim;
    }

    private String bukkitWorldName(String stored) {
        if (stored == null) return "";
        int semi = stored.indexOf(';');
        if (semi <= 0) return stored;
        String base = stored.substring(0, semi);
        if (Bukkit.getWorld(stored) == null && Bukkit.getWorld(base) != null) return base;
        return stored;
    }

    private String ownerName(UUID owner) {
        if (owner == null) return "Unknown";
        if (com.aegisguard.data.Plot.SERVER_OWNER_UUID.equals(owner)) return "Server";
        String name = Safe.get(() -> Bukkit.getOfflinePlayer(owner).getName(), null,
                "MigrationManager.ownerName");
        if (name != null && !name.isBlank()) return name;
        return "Unknown";
    }

    // =========================================================================
    // IMPORT LOGIC
    // =========================================================================

    private void importClaim(MigrationClaim claim, MigrationOptions options) {
        // Validate world exists
        World world = Bukkit.getWorld(claim.world);
        if (world == null) {
            throw new IllegalStateException("World not found: " + claim.world);
        }

        // Create the Plot
        UUID plotId = UUID.randomUUID();
        Plot plot = new Plot(
                plotId,
                claim.ownerUUID,
                claim.ownerName,
                claim.world,
                claim.x1, claim.z1,
                claim.x2, claim.z2
        );

        // Import trusted players and denials
        if (options.importTrusted) {
            for (Map.Entry<UUID, String> entry : claim.trusted.entrySet()) {
                plot.setRole(entry.getKey(), entry.getValue());
            }
            for (UUID banned : claim.denied) {
                if (banned != null && !banned.equals(claim.ownerUUID)) plot.addBan(banned);
            }
        }

        // Import flags
        if (options.importFlags) {
            for (Map.Entry<String, Boolean> entry : claim.flags.entrySet()) {
                plot.setFlag(entry.getKey(), entry.getValue());
            }
        }

        // Import messages
        if (claim.welcomeMessage != null && !claim.welcomeMessage.isEmpty()) {
            plot.setWelcomeMessage(claim.welcomeMessage);
        }
        if (claim.farewellMessage != null && !claim.farewellMessage.isEmpty()) {
            plot.setFarewellMessage(claim.farewellMessage);
        }
        if (claim.entryTitle != null && !claim.entryTitle.isEmpty()) {
            plot.setEntryTitle(claim.entryTitle);
        }
        if (claim.entrySubtitle != null && !claim.entrySubtitle.isEmpty()) {
            plot.setEntrySubtitle(claim.entrySubtitle);
        }
        if (claim.plotName != null && !claim.plotName.isEmpty()) {
            plot.setPlotName(claim.plotName);
        }
        if (claim.description != null && !claim.description.isEmpty()) {
            plot.setDescription(claim.description);
        } else if (claim.sourceLabel != null && !claim.sourceLabel.isEmpty()) {
            plot.setDescription("Imported from " + claim.sourceLabel);
        }
        if (claim.plotStatus != null && !claim.plotStatus.isEmpty()) {
            plot.setPlotStatus(claim.plotStatus);
        }

        // Add to data store
        plugin.store().addPlot(plot);
        plugin.store().setDirty(true);

        // Log
        log.info("log_migration_imported", "Imported claim for {OWNER} at {WORLD} ({X1},{Z1} to {X2},{Z2})", "OWNER", claim.ownerName, "WORLD", claim.world, "X1", String.valueOf(claim.x1), "Z1", String.valueOf(claim.z1), "X2", String.valueOf(claim.x2), "Z2", String.valueOf(claim.z2));
    }

    // =========================================================================
    // UTILITIES
    // =========================================================================

    /** Player-facing migration text. Resolved from the active language pack on the sender's thread. */
    private void sendKey(CommandSender sender, String key, String... kv) {
        if (sender == null || key == null || plugin.msg() == null) return;
        Runnable deliver = () -> plugin.msg().send(sender, key, kv);
        if (sender instanceof Player player) plugin.runMain(player, deliver);
        else deliver.run();
    }

    private void sendMsg(CommandSender sender, String message) {
        if (sender == null) return;

        String colored = ChatColor.translateAlternateColorCodes('&', message);

        // Folia-safe message sending
        if (sender instanceof Player player) {
            plugin.runMain(player, () -> player.sendMessage(colored));
        } else {
            sender.sendMessage(colored);
        }
    }

    /**
     * Get a preview of what would be imported without actually doing it.
     */
    public CompletableFuture<MigrationResult> previewMigration(
            CommandSender sender,
            SourcePlugin source,
            MigrationOptions options
    ) {
        MigrationOptions previewOpts = new MigrationOptions();
        previewOpts.dryRun = true;
        previewOpts.forceOverlap = options.forceOverlap;
        previewOpts.importTrusted = options.importTrusted;
        previewOpts.importFlags = options.importFlags;
        previewOpts.worldFilter = options.worldFilter;
        previewOpts.ownerFilter = options.ownerFilter;
        previewOpts.focusX = options.focusX;
        previewOpts.focusZ = options.focusZ;

        return startMigration(sender, source, previewOpts);
    }

    private boolean matchesFocusedLocation(MigrationClaim claim, MigrationOptions options) {
        if (claim == null || options == null) return false;
        if (options.focusX == null || options.focusZ == null) return true;
        return options.focusX >= claim.x1 && options.focusX <= claim.x2
                && options.focusZ >= claim.z1 && options.focusZ <= claim.z2;
    }

    private void captureFocusedSummary(MigrationResult result, MigrationClaim claim, MigrationOptions options) {
        if (result == null || claim == null || options == null) return;
        if (options.focusX == null || options.focusZ == null) return;
        if (result.focusedWorld != null) return;

        result.focusedOwnerName = claim.ownerName;
        result.focusedWorld = claim.world;
        result.focusedX1 = claim.x1;
        result.focusedZ1 = claim.z1;
        result.focusedX2 = claim.x2;
        result.focusedZ2 = claim.z2;
        result.focusedName = claim.plotName;
        result.focusedTrustedCount = claim.trusted.size();
        result.focusedFlagCount = claim.flags.size();
    }
}
