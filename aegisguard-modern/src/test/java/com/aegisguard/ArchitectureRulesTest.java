package com.aegisguard;

import com.aegisguard.groups.PartyCommands;
import com.aegisguard.groups.PartyRosterStore;
import com.aegisguard.market.PlotAuctionService;
import com.aegisguard.network.NetworkPlayerDataService;
import com.aegisguard.util.TeleportUtil;
import com.tngtech.archunit.base.DescribedPredicate;
import com.tngtech.archunit.core.domain.JavaClass;
import com.tngtech.archunit.core.domain.JavaClasses;
import com.tngtech.archunit.core.domain.JavaMethodCall;
import com.tngtech.archunit.core.importer.ClassFileImporter;
import com.tngtech.archunit.lang.ArchCondition;
import com.tngtech.archunit.lang.ArchRule;
import com.tngtech.archunit.lang.ConditionEvents;
import com.tngtech.archunit.lang.SimpleConditionEvent;
import com.tngtech.archunit.library.freeze.FreezingArchRule;
import org.bukkit.configuration.file.FileConfiguration;
import org.bukkit.entity.Entity;
import org.bukkit.plugin.java.JavaPlugin;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Set;

import static com.tngtech.archunit.lang.syntax.ArchRuleDefinition.classes;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Recurrence guard for the auction lock (#122). Market code must not sleep
 * a tick thread to wait for a plot lock.
 */
class ArchitectureRulesTest {

    @Test
    void marketCodeDoesNotCallThreadSleep() {
        JavaClasses market = new ClassFileImporter().importPackages("com.aegisguard.market");
        assertTrue(market.contain(PlotAuctionService.class),
                "the market package must be on the test classpath");
        classes().should(new ArchCondition<>("not call Thread.sleep") {
            @Override
            public void check(JavaClass item, ConditionEvents events) {
                item.getMethodCallsFromSelf().forEach(call -> {
                    if ("sleep".equals(call.getName())
                            && Thread.class.getName().equals(call.getTargetOwner().getName())) {
                        events.add(SimpleConditionEvent.violated(call, call.getDescription()));
                    }
                });
            }
        }).check(market);
    }

    /**
     * Pre-existing raw teleports outside {@code travel/}, {@code arena/}, and
     * {@link TeleportUtil}. Empty after #119: party rally was the only one.
     * Add a class here only with a comment naming its cleanup.
     */
    private static final Set<String> RAW_ENTITY_TELEPORT_ALLOW = Set.of();

    @Test
    void rawEntityTeleportsStayInsideTravelHelpers() {
        JavaClasses production = new ClassFileImporter()
                .withImportOption(location -> {
                    String path = location.toString();
                    return !path.contains("test-classes") && !path.contains("/src/test/");
                })
                .importPackages("com.aegisguard");
        assertTrue(production.contain(PartyCommands.class),
                "production classes must be on the test classpath");
        assertTrue(production.contain(TeleportUtil.class));

        classes().that(new DescribedPredicate<>("are outside the teleport helpers") {
            @Override
            public boolean test(JavaClass input) {
                String name = input.getName();
                if (!name.startsWith("com.aegisguard.")) return false;
                if (name.startsWith("com.aegisguard.travel.")) return false;
                if (name.startsWith("com.aegisguard.arena.")) return false;
                if (name.equals(TeleportUtil.class.getName())) return false;
                return !RAW_ENTITY_TELEPORT_ALLOW.contains(name);
            }
        }).should(new ArchCondition<>("not call Entity.teleport*") {
            @Override
            public void check(JavaClass item, ConditionEvents events) {
                item.getMethodCallsFromSelf().forEach(call -> {
                    if (isRawEntityTeleport(call)) {
                        events.add(SimpleConditionEvent.violated(call, call.getDescription()));
                    }
                });
            }
        }).check(production);
    }

    /**
     * Async waits that are already off the tick thread. A new {@code Thread.sleep}
     * anywhere else fails {@link #productionCodeDoesNotSleepOnATickThread()}.
     */
    private static final Set<String> THREAD_SLEEP_ALLOW = Set.of(
            NetworkPlayerDataService.class.getName(),
            PartyRosterStore.class.getName()
    );

    /**
     * Whole-file {@code FileConfiguration.save} / {@code JavaPlugin.saveConfig}
     * callers that are not the config service. Each one is a follow-up: move it
     * off tick and region threads the way plots.yml was (#148). GUI clicks that
     * used to call these on the player thread schedule the write asynchronously.
     * <p>
     * Shutdown ({@code onDisable}) and doctor repair still save synchronously
     * on purpose. Do not add a class here without naming that follow-up.
     */
    private static final Set<String> CONFIG_SAVE_ALLOW = Set.of(
            "com.aegisguard.data.YMLDataStore", // async flush + flushNow; assertNotTickThread
            "com.aegisguard.alliance.AllianceManager",
            "com.aegisguard.arena.ArenaPersistenceQueue",
            "com.aegisguard.audit.AuditService",
            "com.aegisguard.beacon.BeaconStore",
            "com.aegisguard.caravans.CaravanStore",
            "com.aegisguard.claimblocks.ClaimBlockExchangeService",
            "com.aegisguard.claimblocks.ClaimBlockManager",
            "com.aegisguard.claimblocks.LevelBonusLedger", // #239 reward ledger owns level-bonus-ledger.yml
            "com.aegisguard.expansions.ExpansionRequestManager",
            "com.aegisguard.groups.GroupManager",
            "com.aegisguard.groups.PartyRosterStore",
            "com.aegisguard.hooks.DiscordLinkManager",
            "com.aegisguard.horizons.HorizonService",
            "com.aegisguard.language.LanguageResourceSynchronizer",
            "com.aegisguard.util.MessagesUtil", // one-shot legacy playerdata.yml migration on enable
            "com.aegisguard.notify.NotificationManager",
            "com.aegisguard.protection.FlightSkillService",
            "com.aegisguard.routes.RouteService",
            "com.aegisguard.season.SeasonService",
            "com.aegisguard.snapshots.AutomaticBackupStateStore",
            "com.aegisguard.snapshots.BuildBackupMetadataStore",
            "com.aegisguard.snapshots.RestoreOperationStore",
            "com.aegisguard.snapshots.RestoreRequestService",
            "com.aegisguard.snapshots.SnapshotManager"
    );

    private static final ArchRule FROZEN_DEPRECATED_SCHEDULER = FreezingArchRule.freeze(
            classes().should(new ArchCondition<>("not call AegisGuard.runGlobal* or runMain*") {
                @Override
                public void check(JavaClass item, ConditionEvents events) {
                    item.getMethodCallsFromSelf().forEach(call -> {
                        if (!"com.aegisguard.AegisGuard".equals(call.getTargetOwner().getName())) return;
                        String name = call.getName();
                        if (name.startsWith("runGlobal") || name.startsWith("runMain")) {
                            events.add(SimpleConditionEvent.violated(call, call.getDescription()));
                        }
                    });
                }
            }).as("deprecated AegisGuard scheduler spellings stay frozen")
    );

    @Test
    void productionCodeDoesNotSleepOnATickThread() {
        JavaClasses production = productionClasses();
        classes().that(new DescribedPredicate<>("are not the allow-listed async waits") {
            @Override
            public boolean test(JavaClass input) {
                return !THREAD_SLEEP_ALLOW.contains(input.getName());
            }
        }).should(noThreadSleep()).check(production);
    }

    @Test
    void configSavesStayInsideTheConfigService() {
        JavaClasses production = productionClasses();
        classes().that(new DescribedPredicate<>("are outside config save owners") {
            @Override
            public boolean test(JavaClass input) {
                String name = input.getName();
                if (!name.startsWith("com.aegisguard.")) return false;
                if (name.startsWith("com.aegisguard.config.")) return false;
                if (name.equals(AegisGuard.class.getName())) return false;
                if (CONFIG_SAVE_ALLOW.contains(name)) return false;
                int nested = name.indexOf('$');
                return nested < 0 || !CONFIG_SAVE_ALLOW.contains(name.substring(0, nested));
            }
        }).should(new ArchCondition<>("not call FileConfiguration.save or JavaPlugin.saveConfig") {
            @Override
            public void check(JavaClass item, ConditionEvents events) {
                item.getMethodCallsFromSelf().forEach(call -> {
                    if (isConfigSave(call)) {
                        events.add(SimpleConditionEvent.violated(call, call.getDescription()));
                    }
                });
            }
        }).check(production);
    }

    /**
     * #131 — per-key cooldown state goes through {@link com.aegisguard.util.CooldownMap};
     * raw {@code Map<UUID, Long>} fields named like cooldowns ({@code *At},
     * {@code *Until}, {@code *Cooldowns}) used to each carry their own prune helper.
     * The allow-set holds ledgers whose values are expiries/deadlines consumed
     * elsewhere — not rate limits. Add new entries only with a cleanup comment.
     */
    private static final Set<String> RAW_COOLDOWN_FIELD_ALLOW = Set.of(
            "com.aegisguard.protection.FlightSkillService.expiresAt", // buff ledger, not a rate limit
            "com.aegisguard.market.TradeStallService.pendingBindUntil" // pending-bind deadline ledger
    );

    @Test
    void cooldownMapsStayInsideCooldownMap() {
        JavaClasses production = productionClasses();
        classes().should(new ArchCondition<>("not declare raw Map cooldown fields") {
            @Override
            public void check(JavaClass item, ConditionEvents events) {
                if (item.getName().equals("com.aegisguard.util.CooldownMap")) return;
                item.getFields().forEach(field -> {
                    String fieldName = field.getName();
                    boolean cooldownNamed = fieldName.endsWith("At")
                            || fieldName.endsWith("Until")
                            || fieldName.endsWith("Cooldowns");
                    if (!cooldownNamed) return;
                    String rawType = field.getRawType().getName();
                    boolean rawMap = "java.util.Map".equals(rawType)
                            || "java.util.concurrent.ConcurrentHashMap".equals(rawType);
                    if (!rawMap) return;
                    if (!(field.getType() instanceof com.tngtech.archunit.core.domain.JavaParameterizedType parameterized)
                            || parameterized.getActualTypeArguments().size() != 2
                            || !"java.util.UUID".equals(parameterized.getActualTypeArguments().get(0).toErasure().getName())
                            || !"java.lang.Long".equals(parameterized.getActualTypeArguments().get(1).toErasure().getName())) {
                        return;
                    }
                    if (RAW_COOLDOWN_FIELD_ALLOW.contains(item.getName() + "." + fieldName)) return;
                    events.add(SimpleConditionEvent.violated(field,
                            item.getName() + "." + fieldName
                                    + " — route cooldown state through com.aegisguard.util.CooldownMap"));
                });
            }
        }).check(production);
    }

    /**
     * #128 — {@code AegisGuard} schedules task classes; business logic
     * (charging, evicting, deleting plots) must live in services and
     * {@code com.aegisguard.tasks}, not on the plugin class.
     */
    private static final Set<String> AGGREGATE_BANNED_CALLS = Set.of(
            "com.aegisguard.data.IDataStore.removePlot",
            "com.aegisguard.economy.VaultHook.charge",
            "com.aegisguard.economy.VaultHook.deposit",
            "com.aegisguard.data.Plot.clearRenter"
    );

    @Test
    void pluginClassDoesNotRunBusinessLogic() {
        JavaClasses production = productionClasses();
        classes().that(new DescribedPredicate<>("are AegisGuard itself") {
            @Override
            public boolean test(JavaClass input) {
                return input.getName().equals(AegisGuard.class.getName());
            }
        }).should(new ArchCondition<>("not call charge/removePlot/clearRenter directly") {
            @Override
            public void check(JavaClass item, ConditionEvents events) {
                item.getMethodCallsFromSelf().forEach(call -> {
                    String id = call.getTargetOwner().getName() + "." + call.getName();
                    if (AGGREGATE_BANNED_CALLS.contains(id)) {
                        events.add(SimpleConditionEvent.violated(call,
                                id + " — business logic belongs in tasks/ or a service, not AegisGuard"));
                    }
                });
            }
        }).check(production);
    }

    /**
     * #130 — reward payouts go through {@code ArenaRewardService}'s ports.
     * The only economy call allowed on {@code ArenaService} is the port
     * wiring inside its constructor (entry-fee withdraw would be
     * allow-listed here the same way if ever added).
     */
    @Test
    void arenaServiceDoesNotMoveMoneyOutsideRewardPorts() {
        JavaClasses production = productionClasses();
        classes().that(new DescribedPredicate<>("are ArenaService") {
            @Override
            public boolean test(JavaClass input) {
                return input.getName().equals("com.aegisguard.arena.ArenaService");
            }
        }).should(new ArchCondition<>("not call economy deposit/withdraw outside <init>") {
            @Override
            public void check(JavaClass item, ConditionEvents events) {
                item.getMethodCallsFromSelf().forEach(call -> {
                    String owner = call.getTargetOwner().getName();
                    String name = call.getName();
                    boolean economyMove = (owner.equals("com.aegisguard.economy.EconomyManager")
                            || owner.equals("com.aegisguard.economy.VaultHook"))
                            && (name.startsWith("deposit") || name.startsWith("withdraw"));
                    String origin = call.getOrigin().getName();
                    boolean portWiring = call.getOriginOwner().getName()
                            .equals("com.aegisguard.arena.ArenaService")
                            && (origin.equals("<init>") || origin.startsWith("lambda$new"));
                    if (economyMove && !portWiring) {
                        events.add(SimpleConditionEvent.violated(call,
                                owner + "." + name + " — payouts belong in ArenaRewardService ports"));
                    }
                });
            }
        }).check(production);
    }

    /**
     * #184 — the Plot Status upkeep button must route through
     * {@code UpkeepPrepay}'s rules (owner-only charge, prepay cap, cooldown)
     * instead of calling {@code VaultHook.charge} directly.
     */
    @Test
    void plotStatusGuiDoesNotChargeVaultDirectly() {
        JavaClasses production = productionClasses();
        classes().that(new DescribedPredicate<>("are PlotStatusGUI") {
            @Override
            public boolean test(JavaClass input) {
                return input.getName().equals("com.aegisguard.gui.PlotStatusGUI");
            }
        }).should(new ArchCondition<>("not call VaultHook charge/deposit directly") {
            @Override
            public void check(JavaClass item, ConditionEvents events) {
                item.getMethodCallsFromSelf().forEach(call -> {
                    String id = call.getTargetOwner().getName() + "." + call.getName();
                    if (id.startsWith("com.aegisguard.economy.VaultHook.charge")
                            || id.startsWith("com.aegisguard.economy.VaultHook.deposit")) {
                        events.add(SimpleConditionEvent.violated(call,
                                id + " — early upkeep payments belong in UpkeepPrepay"));
                    }
                });
            }
        }).check(production);
    }

    /**
     * #186 — every path that makes a plot take land must commit inside
     * {@code ClaimLocks.withWorldLock}; new {@code updatePlotBounds}/{@code addPlot}
     * callers fail the build until the locking discipline is reviewed.
     */
    private static final Set<String> LAND_COMMIT_CALLERS = Set.of(
            "com.aegisguard.selection.SelectionService",
            "com.aegisguard.expansions.ExpansionRequestManager",
            "com.aegisguard.gui.LevelingGUI",
            "com.aegisguard.gui.ClaimMergeGUI",
            "com.aegisguard.admin.AdminCommand",
            "com.aegisguard.claim.ClaimLocks"
    );

    private static final List<String> LAND_COMMIT_PREFIXES = List.of(
            "com.aegisguard.data.",
            "com.aegisguard.snapshots.",
            "com.aegisguard.migration."
    );

    @Test
    void landTakingCommitsStayInsideClaimLocks() {
        JavaClasses production = productionClasses();
        classes().that().areNotInterfaces().should(new ArchCondition<>(
                "call updatePlotBounds/addPlot only from ClaimLocks-reviewed callers") {
            @Override
            public void check(JavaClass item, ConditionEvents events) {
                boolean allowed = LAND_COMMIT_CALLERS.contains(item.getName())
                        || LAND_COMMIT_PREFIXES.stream().anyMatch(p -> item.getName().startsWith(p));
                if (allowed) return;
                item.getMethodCallsFromSelf().forEach(call -> {
                    String owner = call.getTargetOwner().getName();
                    String name = call.getName();
                    if (owner.startsWith("com.aegisguard.data.")
                            && ("updatePlotBounds".equals(name) || "addPlot".equals(name))) {
                        events.add(SimpleConditionEvent.violated(call,
                                owner + "." + name + " — land commits belong inside ClaimLocks.withWorldLock"));
                    }
                });
            }
        }).check(production);
    }

    @Test
    void deprecatedSchedulerSpellingsStayFrozen() {
        FROZEN_DEPRECATED_SCHEDULER.check(productionClasses());
    }

    private static JavaClasses productionClasses() {
        JavaClasses production = new ClassFileImporter()
                .withImportOption(location -> {
                    String path = location.toString();
                    return !path.contains("test-classes") && !path.contains("/src/test/");
                })
                .importPackages("com.aegisguard");
        assertTrue(production.contain(AegisGuard.class), "production classes must be on the test classpath");
        return production;
    }

    private static ArchCondition<JavaClass> noThreadSleep() {
        return new ArchCondition<>("not call Thread.sleep") {
            @Override
            public void check(JavaClass item, ConditionEvents events) {
                item.getMethodCallsFromSelf().forEach(call -> {
                    if ("sleep".equals(call.getName())
                            && Thread.class.getName().equals(call.getTargetOwner().getName())) {
                        events.add(SimpleConditionEvent.violated(call, call.getDescription()));
                    }
                });
            }
        };
    }

    private static boolean isConfigSave(JavaMethodCall call) {
        String name = call.getName();
        JavaClass owner = call.getTargetOwner();
        if ("saveConfig".equals(name)) {
            try {
                return owner.isAssignableTo(JavaPlugin.class);
            } catch (Throwable ignored) {
                return JavaPlugin.class.getName().equals(owner.getName())
                        || AegisGuard.class.getName().equals(owner.getName());
            }
        }
        if (!"save".equals(name)) return false;
        try {
            return owner.isAssignableTo(FileConfiguration.class);
        } catch (Throwable ignored) {
            String ownerName = owner.getName();
            return "org.bukkit.configuration.file.FileConfiguration".equals(ownerName)
                    || "org.bukkit.configuration.file.YamlConfiguration".equals(ownerName);
        }
    }

    private static boolean isRawEntityTeleport(JavaMethodCall call) {
        String name = call.getName();
        if (!name.startsWith("teleport")) return false;
        JavaClass owner = call.getTargetOwner();
        String ownerName = owner.getName();
        if (!ownerName.equals("org.bukkit.entity.Entity")
                && !ownerName.equals("org.bukkit.entity.Player")
                && !ownerName.startsWith("org.bukkit.entity.")) {
            return false;
        }
        try {
            return owner.isAssignableTo(Entity.class);
        } catch (Throwable ignored) {
            return ownerName.equals("org.bukkit.entity.Entity")
                    || ownerName.equals("org.bukkit.entity.Player");
        }
    }

    /**
     * #127 — all plot deletions route through {@code PlotDeletionService}.
     * The store layer implements the call; only the service may invoke it.
     */
    @Test
    void plotDeletionGoesThroughTheService() {
        JavaClasses production = productionClasses();
        classes().that(new DescribedPredicate<>("are not the deletion service or the store layer") {
            @Override
            public boolean test(JavaClass input) {
                String name = input.getName();
                if (!name.startsWith("com.aegisguard.")) return false;
                return !name.startsWith("com.aegisguard.data.")
                        && !name.equals("com.aegisguard.territory.PlotDeletionService");
            }
        }).should(new ArchCondition<>("not call IDataStore.removePlot or removeAllPlots") {
            @Override
            public void check(JavaClass item, ConditionEvents events) {
                item.getMethodCallsFromSelf().forEach(call -> {
                    if (!"com.aegisguard.data.IDataStore".equals(call.getTargetOwner().getName())) return;
                    String name = call.getName();
                    if ("removePlot".equals(name) || "removeAllPlots".equals(name)) {
                        events.add(SimpleConditionEvent.violated(call, call.getDescription()));
                    }
                });
            }
        }).check(production);
    }

    /**
     * #133 — flag/role mutations route through {@code PlotMutationService}.
     * GUIs that have been converted must not persist or mutate plot
     * flags/roles directly. Add each GUI here as it converts.
     */
    private static final Set<String> MUTATION_SERVICE_GUIS = Set.of(
            "com.aegisguard.gui.PlotFlagsGUI",
            "com.aegisguard.gui.RolesGUI",
            "com.aegisguard.gui.ModerationGUI"
    );

    private static final Set<String> PLOT_MUTATION_METHODS = Set.of(
            "setFlag", "setRole", "undoLastRoleChange", "setMemberLocked",
            "setRoleNickname", "setRoleFlagState", "addBan", "removeBan"
    );

    @Test
    void convertedGuisRouteMutationsThroughTheService() {
        JavaClasses production = productionClasses();
        classes().that(new DescribedPredicate<>("are mutation-service GUIs") {
            @Override
            public boolean test(JavaClass input) {
                String name = input.getName();
                int nested = name.indexOf('$');
                return MUTATION_SERVICE_GUIS.contains(name)
                        || (nested > 0 && MUTATION_SERVICE_GUIS.contains(name.substring(0, nested)));
            }
        }).should(new ArchCondition<>("not persist or mutate plot flags/roles directly") {
            @Override
            public void check(JavaClass item, ConditionEvents events) {
                item.getMethodCallsFromSelf().forEach(call -> {
                    String owner = call.getTargetOwner().getName();
                    String name = call.getName();
                    boolean storeMutation = "com.aegisguard.data.IDataStore".equals(owner)
                            && ("savePlot".equals(name) || "setDirty".equals(name)
                            || "addPlayerRole".equals(name) || "removePlayerRole".equals(name)
                            || "setRoleFlagState".equals(name));
                    boolean plotMutation = "com.aegisguard.data.Plot".equals(owner)
                            && PLOT_MUTATION_METHODS.contains(name);
                    if (storeMutation || plotMutation) {
                        events.add(SimpleConditionEvent.violated(call,
                                owner + "." + name + " — route through PlotMutationService"));
                    }
                });
            }
        }).check(production);
    }

    /**
     * #134 — per-subsystem logging routes through {@code util.Log}.
     * Packages that have been converted must not call
     * {@code JavaPlugin.getLogger()} at all — append each package prefix
     * here as it converts.
     */
    private static final Set<String> LOG_CONVERTED_PREFIXES = Set.of(
            "com.aegisguard.data.",
            "com.aegisguard.arena.",
            "com.aegisguard.economy.",
            "com.aegisguard.market.",
            "com.aegisguard.listeners.",
            "com.aegisguard.protection.",
            "com.aegisguard.gui.",
            "com.aegisguard.beacon.",
            "com.aegisguard.caravans.",
            "com.aegisguard.gatherings.",
            "com.aegisguard.guestpass.",
            "com.aegisguard.season.",
            "com.aegisguard.horizons.",
            "com.aegisguard.notify.",
            "com.aegisguard.scheduler.",
            "com.aegisguard.visualization.",
            "com.aegisguard.admin.",
            "com.aegisguard.alliance.",
            "com.aegisguard.audit.",
            "com.aegisguard.claimblocks.",
            "com.aegisguard.config.",
            "com.aegisguard.territory.",
            "com.aegisguard.routes.",
            "com.aegisguard.language.",
            "com.aegisguard.network.",
            "com.aegisguard.migration.",
            "com.aegisguard.expansions.",
            "com.aegisguard.groups.",
            "com.aegisguard.snapshots.",
            "com.aegisguard.hooks.",
            "com.aegisguard.util.",
            "com.aegisguard.AegisGuard"
    );

    /**
     * The logging layer itself keeps direct {@code getLogger()} access: {@code Log}
     * wraps it, {@code ConsoleMessages} is the delegate it renders through,
     * {@code TeleportUtil} is a {@code Plugin}-typed helper that cannot build a
     * {@code Log}, and {@code Safe} only stores a plain {@code Logger}.
     */
    private static final Set<String> LOG_INFRA_EXCLUDED = Set.of(
            "com.aegisguard.util.Log",
            "com.aegisguard.util.ConsoleMessages",
            "com.aegisguard.util.TeleportUtil",
            "com.aegisguard.util.Safe"
    );

    @Test
    void convertedPackagesDoNotCallGetLogger() {
        JavaClasses production = productionClasses();
        classes().that(new DescribedPredicate<>("are in converted packages") {
            @Override
            public boolean test(JavaClass input) {
                String name = input.getName();
                int nested = name.indexOf('$');
                String outer = nested > 0 ? name.substring(0, nested) : name;
                if (LOG_INFRA_EXCLUDED.contains(outer)) return false;
                for (String prefix : LOG_CONVERTED_PREFIXES) {
                    if (outer.startsWith(prefix)) return true;
                }
                return false;
            }
        }).should(new ArchCondition<>("not call JavaPlugin.getLogger") {
            @Override
            public void check(JavaClass item, ConditionEvents events) {
                item.getMethodCallsFromSelf().forEach(call -> {
                    if (!"getLogger".equals(call.getName())) return;
                    String owner = call.getTargetOwner().getName();
                    if ("com.aegisguard.AegisGuard".equals(owner)
                            || "org.bukkit.plugin.java.JavaPlugin".equals(owner)
                            || "org.bukkit.plugin.Plugin".equals(owner)) {
                        events.add(SimpleConditionEvent.violated(call,
                                owner + ".getLogger — route through util.Log"));
                    }
                });
            }
        }).check(production);
    }

    /**
     * #182 — unsaved group state must never be dropped by a reload. Mutators
     * mark work via {@code GroupManager.saveAsync()}; only {@code GroupManager}
     * itself may touch {@code setDirty}, and the raw {@code load()} is reserved
     * for {@code AegisGuard} boot — {@code reloadAegisGuard} must use
     * {@code reloadPreservingChanges()} instead.
     */
    @Test
    void groupStateWritesGoThroughSaveAsync() {
        JavaClasses production = productionClasses();

        classes().that(new DescribedPredicate<>("are outside GroupManager") {
            @Override
            public boolean test(JavaClass input) {
                return !"com.aegisguard.groups.GroupManager".equals(input.getName());
            }
        }).should(new ArchCondition<>("not call GroupManager.setDirty") {
            @Override
            public void check(JavaClass item, ConditionEvents events) {
                item.getMethodCallsFromSelf().forEach(call -> {
                    if ("com.aegisguard.groups.GroupManager".equals(call.getTargetOwner().getName())
                            && "setDirty".equals(call.getName())) {
                        events.add(SimpleConditionEvent.violated(call,
                                "GroupManager.setDirty — use saveAsync() so the change reaches disk"));
                    }
                });
            }
        }).check(production);

        classes().that(new DescribedPredicate<>("are outside GroupManager") {
            @Override
            public boolean test(JavaClass input) {
                return !"com.aegisguard.groups.GroupManager".equals(input.getName());
            }
        }).should(new ArchCondition<>("not call GroupManager.load except boot") {
            @Override
            public void check(JavaClass item, ConditionEvents events) {
                item.getMethodCallsFromSelf().forEach(call -> {
                    if (!"com.aegisguard.groups.GroupManager".equals(call.getTargetOwner().getName())
                            || !"load".equals(call.getName())) return;
                    // AegisGuard.onEnable is the boot path; every other caller —
                    // including AegisGuard.reloadAegisGuard — must use
                    // reloadPreservingChanges() so unsaved work flushes first.
                    boolean bootCaller = "com.aegisguard.AegisGuard".equals(item.getName())
                            && !"reloadAegisGuard".equals(call.getOrigin().getName());
                    if (!bootCaller) {
                        events.add(SimpleConditionEvent.violated(call,
                                "GroupManager.load — reload must go through reloadPreservingChanges()"));
                    }
                });
            }
        }).check(production);
    }

    /**
     * #183 — treasury balances are money. Only {@code GroupTreasury}
     * (settlement), {@code SocialCommands} (deposit / claim move), and the
     * data stores (load) may assign them; {@code SnapshotManager} notably must
     * not, because restoring an old balance mints or destroys Vault money.
     */
    private static final Set<String> TREASURY_WRITER_ALLOW = Set.of(
            "com.aegisguard.groups.GroupTreasury",
            "com.aegisguard.commands.SocialCommands",
            "com.aegisguard.data.YMLDataStore",
            "com.aegisguard.data.SQLDataStore"
    );

    @Test
    void treasuryBalancesOnlyWrittenBySettlementPaths() {
        JavaClasses production = productionClasses();
        classes().that(new DescribedPredicate<>("are outside the treasury writers") {
            @Override
            public boolean test(JavaClass input) {
                String name = input.getName();
                int nested = name.indexOf('$');
                return !TREASURY_WRITER_ALLOW.contains(name)
                        && !(nested > 0 && TREASURY_WRITER_ALLOW.contains(name.substring(0, nested)));
            }
        }).should(new ArchCondition<>("not call setTreasuryBalance") {
            @Override
            public void check(JavaClass item, ConditionEvents events) {
                item.getMethodCallsFromSelf().forEach(call -> {
                    String owner = call.getTargetOwner().getName();
                    if ("setTreasuryBalance".equals(call.getName())
                            && ("com.aegisguard.data.Plot".equals(owner)
                            || "com.aegisguard.groups.PlotGroup".equals(owner))) {
                        events.add(SimpleConditionEvent.violated(call,
                                owner + ".setTreasuryBalance — treasury money settles through GroupTreasury"));
                    }
                });
            }
        }).check(production);
    }

    /**
     * #132 — GUI code must not swallow {@code Throwable}/{@code Exception}
     * catch-alls; best-effort work routes through {@code util.Safe} so failures
     * log once per context and Errors still propagate.
     */
    @Test
    void guiDoesNotCatchThrowableOrException() {
        JavaClasses gui = new ClassFileImporter().importPackages("com.aegisguard.gui");
        classes().should(new ArchCondition<>("not catch Throwable or Exception") {
            @Override
            public void check(JavaClass item, ConditionEvents events) {
                item.getCodeUnits().forEach(unit -> unit.getTryCatchBlocks().forEach(block ->
                        block.getCaughtThrowables().forEach(caught -> {
                            if ("java.lang.Throwable".equals(caught.getName())
                                    || "java.lang.Exception".equals(caught.getName())) {
                                events.add(SimpleConditionEvent.violated(block,
                                        item.getName() + " catches " + caught.getName()
                                                + " in " + unit.getName()));
                            }
                        })));
            }
        }).check(gui);
    }

    /**
     * #198 — ClaimBlocks land is live used area, never spent. Deleting a plot
     * already returns 100% of it, so the deletion service must never credit a
     * ClaimBlocks balance (the old unclaim refund minted free blocks).
     */
    @Test
    void plotDeletionNeverCreditsClaimBlocks() {
        JavaClasses production = productionClasses();
        classes().that().haveFullyQualifiedName("com.aegisguard.territory.PlotDeletionService")
                .should(new ArchCondition<>("not credit ClaimBlocks balances") {
                    @Override
                    public void check(JavaClass item, ConditionEvents events) {
                        item.getMethodCallsFromSelf().forEach(call -> {
                            if (!"com.aegisguard.claimblocks.ClaimBlockManager"
                                    .equals(call.getTargetOwner().getName())) return;
                            String name = call.getName();
                            if ("adjustAvailableBlocks".equals(name)
                                    || "setAvailableBlocks".equals(name)
                                    || "addBonus".equals(name)) {
                                events.add(SimpleConditionEvent.violated(call, call.getDescription()));
                            }
                        });
                    }
                }).check(production);
    }

    /**
     * #199 — the group↔plot link is owned by {@code GroupManager}: only its
     * attach/detach/cleanup paths may write it, so deletions can never leave a
     * stale link behind again.
     */
    @Test
    void onlyGroupManagerWritesLinkedPlotId() {
        JavaClasses production = productionClasses();
        classes().that(new DescribedPredicate<>("are not GroupManager") {
            @Override
            public boolean test(JavaClass input) {
                return input.getName().startsWith("com.aegisguard.")
                        && !input.getName().equals("com.aegisguard.groups.GroupManager");
            }
        }).should(new ArchCondition<>("not call PlotGroup.setLinkedPlotId") {
            @Override
            public void check(JavaClass item, ConditionEvents events) {
                item.getMethodCallsFromSelf().forEach(call -> {
                    if ("com.aegisguard.groups.PlotGroup".equals(call.getTargetOwner().getName())
                            && "setLinkedPlotId".equals(call.getName())) {
                        events.add(SimpleConditionEvent.violated(call, call.getDescription()));
                    }
                });
            }
        }).check(production);
    }

    /**
     * #212 — the purchase record is payer-bound: only the claim recorder, the
     * sale re-base, the player merge, the stores, and {@code Plot} itself may
     * write it, so no transfer path can silently hand the refund along.
     */
    @Test
    void onlyRefundOwnersWritePurchaseRecord() {
        JavaClasses production = productionClasses();
        java.util.Set<String> allowed = java.util.Set.of(
                "com.aegisguard.data.Plot",
                "com.aegisguard.data.YMLDataStore",
                "com.aegisguard.data.SQLDataStore",
                "com.aegisguard.commands.ClaimsCommands",
                "com.aegisguard.economy.PurchaseRebase",
                "com.aegisguard.economy.RefundPayerMigration",
                "com.aegisguard.claim.MergeCarry",
                "com.aegisguard.gui.ClaimMergeGUI",
                "com.aegisguard.gui.PlotMarketGUI",
                "com.aegisguard.gui.ConvertToServerGUI");
        classes().that(new DescribedPredicate<>("are not a purchase-record writer") {
            @Override
            public boolean test(JavaClass input) {
                return input.getName().startsWith("com.aegisguard.")
                        && !allowed.contains(input.getName());
            }
        }).should(new ArchCondition<>("not call Plot.recordPurchase/restorePurchaseRecord") {
            @Override
            public void check(JavaClass item, ConditionEvents events) {
                item.getMethodCallsFromSelf().forEach(call -> {
                    if ("com.aegisguard.data.Plot".equals(call.getTargetOwner().getName())
                            && ("recordPurchase".equals(call.getName())
                            || "restorePurchaseRecord".equals(call.getName()))) {
                        events.add(SimpleConditionEvent.violated(call, call.getDescription()));
                    }
                });
            }
        }).check(production);
    }
}
