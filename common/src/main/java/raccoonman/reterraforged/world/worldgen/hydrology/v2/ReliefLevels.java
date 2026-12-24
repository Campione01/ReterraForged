package raccoonman.reterraforged.world.worldgen.hydrology.v2;

/**
 * Labels both layers of some panels. With lanes to spare it cuts every layer into strips of rows. Each strip goes as far
 * as it can without the others. Then the coordinator lets them drain through each other along their borders, and those
 * in which a level has fallen go on, until there are none. {@link LevelRaster} says why the levels stay the same.
 */
final class ReliefLevels {
    // Narrower strips have more border than they save work.
    private static final int ROWS = 96;

    private interface Border { void cross(LevelRaster above, LevelRaster below); }

    /** Gives the sampled panels their levels and native depths. Belongs to the coordinator. */
    static void label(ReliefPanel[] panels, int count, ReliefCrew crew) {
        int edge = panels[0].edge, parts = Math.clamp(crew.lanes / (2 * count), 1, Math.max(1, edge / ROWS));
        var strips = new LevelRaster[2 * count * parts];
        for (int i = 0; i < strips.length; i++) {
            int part = i % parts;
            strips[i] = panels[i / parts / 2].raster(i / parts % 2, edge * part / parts, edge * (part + 1) / parts);
        }
        settle(strips, parts, crew);
        crew.run(crew.lanes, count * parts, (lane, i) -> {
            int part = i % parts;
            panels[i / parts].depths(edge * part / parts, edge * (part + 1) / parts);
            return true;
        });
    }

    /** Labels some layers of one size. Each of them has so many strips, one after the other. */
    static void settle(LevelRaster[] strips, int parts, ReliefCrew crew) {
        if (parts == 1) {
            crew.run(crew.lanes, strips.length, (lane, i) -> {
                strips[i].run();
                return true;
            });
            return;
        }
        for (int left = strips[0].pairs(), begun = left; left > 0; left--) {
            boolean begin = left == begun, end = left == 1;
            crew.run(crew.lanes, strips.length, (lane, i) -> {
                if (begin) strips[i].begin();
                strips[i].pass();
                if (end) strips[i].finish();
                return true;
            });
            if (!end) borders(strips, parts, LevelRaster::share);
        }
        int[] open = new int[strips.length];
        while (true) {
            borders(strips, parts, LevelRaster::meet);
            int n = 0;
            for (int i = 0; i < strips.length; i++) if (strips[i].waits()) open[n++] = i;
            if (n == 0) return;
            crew.run(crew.lanes, n, (lane, i) -> {
                strips[open[i]].relax();
                return true;
            });
        }
    }

    private static void borders(LevelRaster[] strips, int parts, Border border) {
        for (int i = 1; i < strips.length; i++) if (i % parts > 0) border.cross(strips[i - 1], strips[i]);
    }
}
