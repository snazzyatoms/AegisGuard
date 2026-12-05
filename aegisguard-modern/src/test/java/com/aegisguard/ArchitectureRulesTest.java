package com.aegisguard;

import com.aegisguard.groups.PartyCommands;
import com.aegisguard.market.PlotAuctionService;
import com.aegisguard.util.TeleportUtil;
import com.tngtech.archunit.base.DescribedPredicate;
import com.tngtech.archunit.core.domain.JavaClass;
import com.tngtech.archunit.core.domain.JavaClasses;
import com.tngtech.archunit.core.domain.JavaMethodCall;
import com.tngtech.archunit.core.importer.ClassFileImporter;
import com.tngtech.archunit.lang.ArchCondition;
import com.tngtech.archunit.lang.ConditionEvents;
import com.tngtech.archunit.lang.SimpleConditionEvent;
import org.bukkit.entity.Entity;
import org.junit.jupiter.api.Test;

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
}
