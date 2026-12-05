package com.aegisguard;

import com.aegisguard.market.PlotAuctionService;
import com.tngtech.archunit.core.domain.JavaClass;
import com.tngtech.archunit.core.domain.JavaClasses;
import com.tngtech.archunit.core.importer.ClassFileImporter;
import com.tngtech.archunit.lang.ArchCondition;
import com.tngtech.archunit.lang.ConditionEvents;
import com.tngtech.archunit.lang.SimpleConditionEvent;
import org.junit.jupiter.api.Test;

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
}
