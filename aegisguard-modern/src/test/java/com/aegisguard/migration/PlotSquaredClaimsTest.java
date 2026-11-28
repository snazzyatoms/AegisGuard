package com.aegisguard.migration;

import org.junit.jupiter.api.Test;
import org.yaml.snakeyaml.Yaml;

import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.Statement;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class PlotSquaredClaimsTest {

    private static final UUID OWNER = UUID.fromString("11111111-1111-1111-1111-111111111111");
    private static final UUID TRUSTED = UUID.fromString("22222222-2222-2222-2222-222222222222");
    private static final UUID MEMBER = UUID.fromString("33333333-3333-3333-3333-333333333333");
    private static final UUID DENIED = UUID.fromString("44444444-4444-4444-4444-444444444444");

    @Test
    void classicGridMatchesPlotSquaredDefaults() {
        int[] origin = PlotSquaredClaims.bounds(0, 0, 42, 7);
        assertEquals(-45, origin[0]);
        assertEquals(-45, origin[1]);
        assertEquals(-4, origin[2]);
        assertEquals(-4, origin[3]);
        assertEquals(42, origin[2] - origin[0] + 1);

        int[] next = PlotSquaredClaims.bounds(1, 0, 42, 7);
        assertEquals(4, next[0]);
        assertEquals(45, next[2]);
        // Seven road blocks sit between plot 0's max (-4) and plot 1's min (4).
        assertEquals(7, next[0] - origin[2] - 1);

        int[] negative = PlotSquaredClaims.bounds(-1, -1, 42, 7);
        assertEquals(42, negative[2] - negative[0] + 1);
        assertEquals(42, negative[3] - negative[1] + 1);
    }

    @Test
    void worldsYamlSuppliesSizeAndRoad() {
        String yaml = """
                worlds:
                  plotworld:
                    plot:
                      size: 32
                    road:
                      width: 5
                    areas:
                      market:
                        plot:
                          size: 16
                        road:
                          width: 3
                """;
        Map<String, Object> root = loadYaml(yaml);
        Map<String, PlotSquaredClaims.Area> areas = PlotSquaredClaims.areasFrom(root);
        PlotSquaredClaims.Area world = areas.get("plotworld");
        assertEquals(32, world.plotSize());
        assertEquals(5, world.roadWidth());
        assertTrue(world.explicit());
        assertEquals(16, areas.get("plotworld;market").plotSize());
        assertEquals(16, PlotSquaredClaims.resolve(areas, "plotworld;market").plotSize());
        assertFalse(PlotSquaredClaims.resolve(areas, "missing").explicit());
        assertEquals(42, PlotSquaredClaims.resolve(areas, "missing").plotSize());
    }

    @Test
    void storageYamlSelectsSqliteOrMysql() {
        PlotSquaredClaims.Storage sqlite = PlotSquaredClaims.storageFrom(loadYaml("""
                prefix: ps_
                sqlite:
                  db: storage
                  use: true
                mysql:
                  use: false
                  database: plots
                """));
        assertFalse(sqlite.mysql());
        assertEquals("ps_", sqlite.prefix());
        assertEquals("storage", sqlite.sqliteDatabase());

        PlotSquaredClaims.Storage mysql = PlotSquaredClaims.storageFrom(loadYaml("""
                storage:
                  implementation: MYSQL
                  prefix: ag_
                  mysql:
                    host: db.example
                    port: "3307"
                    database: plots
                    username: plotuser
                    password: secret
                """));
        assertTrue(mysql.mysql());
        assertEquals("ag_", mysql.prefix());
        assertEquals("db.example", mysql.host());
        assertEquals(3307, mysql.port());
        assertEquals("plots", mysql.database());
        assertEquals("plotuser", mysql.username());
    }

    @Test
    void sqliteRowsBecomeClaimsWithPlotSquaredRoleNames() throws Exception {
        try (Connection connection = DriverManager.getConnection("jdbc:sqlite::memory:")) {
            try (Statement statement = connection.createStatement()) {
                statement.execute("""
                        CREATE TABLE plot (
                          id INTEGER PRIMARY KEY,
                          plot_id_x INT NOT NULL,
                          plot_id_z INT NOT NULL,
                          owner VARCHAR(40) NOT NULL,
                          world VARCHAR(45) NOT NULL
                        )
                        """);
                statement.execute("CREATE TABLE plot_helpers (plot_plot_id INT, user_uuid VARCHAR(40))");
                statement.execute("CREATE TABLE plot_trusted (plot_plot_id INT, user_uuid VARCHAR(40))");
                statement.execute("CREATE TABLE plot_denied (plot_plot_id INT, user_uuid VARCHAR(40))");
                statement.execute("""
                        CREATE TABLE plot_settings (
                          plot_plot_id INT,
                          alias VARCHAR(50),
                          deny_entry INT,
                          flags VARCHAR(512)
                        )
                        """);
                statement.execute("CREATE TABLE plot_flags (plot_id INT, flag VARCHAR(64), value VARCHAR(512))");
                statement.execute("INSERT INTO plot VALUES (1, 0, 0, '" + OWNER + "', 'plotworld')");
                statement.execute("INSERT INTO plot VALUES (2, 1, 0, '*', 'plotworld')");
                statement.execute("INSERT INTO plot_helpers VALUES (1, '" + TRUSTED.toString().replace("-", "") + "')");
                statement.execute("INSERT INTO plot_trusted VALUES (1, '" + MEMBER + "')");
                statement.execute("INSERT INTO plot_denied VALUES (1, '" + DENIED + "')");
                statement.execute("INSERT INTO plot_settings VALUES (1, 'Home', 1, 'explosion:true,pvp:false,mob-cap:5')");
                statement.execute("INSERT INTO plot_flags VALUES (1, 'pvp', 'true')");
                statement.execute("INSERT INTO plot_flags VALUES (1, 'break', 'true')");
                statement.execute("INSERT INTO plot_flags VALUES (1, 'place', 'true')");
            }

            Map<String, PlotSquaredClaims.Area> areas = Map.of(
                    "plotworld", new PlotSquaredClaims.Area(42, 7, true));
            List<PlotSquaredClaims.ImportedPlot> plots = PlotSquaredClaims.readDatabase(connection, "ps-bad!", areas);
            assertEquals(1, plots.size(), "non-UUID owners and a bad prefix are dropped");
            PlotSquaredClaims.ImportedPlot plot = plots.get(0);
            assertEquals(OWNER, plot.owner());
            assertEquals("plotworld", plot.world());
            assertEquals(-45, plot.minX());
            assertEquals(-4, plot.maxX());
            assertEquals("Home", plot.alias());
            assertEquals("trusted", plot.members().get(TRUSTED));
            assertEquals("member", plot.members().get(MEMBER));
            assertTrue(plot.denied().contains(DENIED));
            assertEquals(Boolean.TRUE, plot.flags().get("pvp"));
            assertEquals(Boolean.TRUE, plot.flags().get("tnt-damage"));
            assertEquals(Boolean.FALSE, plot.flags().get("build"));
            assertEquals(Boolean.FALSE, plot.flags().get("entry"));
            assertFalse(plot.flags().containsKey("mob-cap"));
            assertFalse(plot.usedDefaultGeometry());
        }
    }

    @SuppressWarnings("unchecked")
    private static Map<String, Object> loadYaml(String yaml) {
        Object loaded = new Yaml().load(yaml);
        return (Map<String, Object>) loaded;
    }
}
