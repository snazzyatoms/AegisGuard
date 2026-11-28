package com.aegisguard.language;

import org.bukkit.configuration.file.YamlConfiguration;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;

class LanguageResourceSynchronizerTest {

    @Test
    void addsOnlyMissingKeysAndPreservesAdministratorCustomizations() {
        YamlConfiguration installed = new YamlConfiguration();
        installed.set("button_exit", "&4My Custom Exit");
        installed.set("custom.server_key", "keep me");

        YamlConfiguration packaged = new YamlConfiguration();
        packaged.set("button_exit", "&cClose");
        packaged.set("doctor.menu.title", "&8Doctor");
        packaged.set("doctor.menu.lore", List.of("&7Safe repair tools"));

        assertEquals(2, LanguageResourceSynchronizer.mergeMissing(installed, packaged));
        assertEquals("&4My Custom Exit", installed.getString("button_exit"));
        assertEquals("keep me", installed.getString("custom.server_key"));
        assertEquals("&8Doctor", installed.getString("doctor.menu.title"));
        assertEquals(List.of("&7Safe repair tools"), installed.getStringList("doctor.menu.lore"));
        assertEquals(0, LanguageResourceSynchronizer.mergeMissing(installed, packaged));
    }

    @Test
    void partyMapFailureKeyIsInsertedWithoutReplacingACustomizedLine() {
        YamlConfiguration installed = new YamlConfiguration();
        installed.set("party_map_given", "&aCustom");
        YamlConfiguration packaged = new YamlConfiguration();
        packaged.set("party_map_given", "&aPack");
        packaged.set("party_map_failed", "&cCould not prepare a party map right now.");

        assertEquals(1, LanguageResourceSynchronizer.mergeMissing(installed, packaged));
        assertEquals("&aCustom", installed.getString("party_map_given"));
        assertEquals("&cCould not prepare a party map right now.", installed.getString("party_map_failed"));
        assertEquals(0, LanguageResourceSynchronizer.mergeMissing(installed, packaged));
    }
}
