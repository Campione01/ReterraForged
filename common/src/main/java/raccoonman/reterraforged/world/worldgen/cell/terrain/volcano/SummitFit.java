package raccoonman.reterraforged.world.worldgen.cell.terrain.volcano;

import org.jetbrains.annotations.Nullable;

import raccoonman.reterraforged.world.worldgen.cell.Cell;
import raccoonman.reterraforged.world.worldgen.cell.terrain.ConeTerrain;

/** One similarity transform about the vent, before exposing its position to any consumer. */
final class SummitFit {
    private static final int CLEAR = 9;
    private static final float MIN_SCALE = .45f;

    private SummitFit() {}

    @Nullable
    static Massif fit(VolcanoField field, Massif model, int ceiling) {
        // Heights here are relative to waterY. The first forbidden block is ceiling - CLEAR.
        int limit = ceiling - CLEAR;
        float base = foundation(field, model, limit);
        if (!Float.isFinite(base) || base >= limit) return null;
        Massif site = model;
        // A narrower mountain can put a previously fractional crest exactly on a block.
        // Resolve that rounding here, before publishing a single scale to all readers.
        while (true) {
            float highest = crest(field, site, limit);
            if (highest < limit) return site;
            float scale = site.scale * (limit - 1) / highest;
            if (!(scale >= MIN_SCALE && scale < site.scale)) return null;
            site = new Massif(model, scale);
        }
    }

    // The cone buries the older surface. Adding the full rise to the old ground would
    // shrink even mountains with plenty of clearance. Keep old ridges at their own Y.
    private static float foundation(VolcanoField field, Massif m, int limit) {
        Cell scratch = new Cell();
        float centre = field.sampleNative(m, scratch, 0, 0);
        if (!Float.isFinite(centre)) return centre;
        float high = Math.max(0, centre);
        int radius = (int) Math.ceil(1.6 * m.vent.rim()) + 4;
        int step = (radius + 11) / 12;
        int x = 0, z = 0;
        // Follow the highest part of the old range down to individual blocks.
        int reach = radius;
        while (high < limit) {
            int cx = x, cz = z;
            for (int dz = cz - reach; dz <= cz + reach; dz += step) {
                for (int dx = cx - reach; dx <= cx + reach; dx += step) {
                    if (dx * dx + dz * dz > radius * radius) continue;
                    float y = field.sampleNative(m, scratch, dx, dz);
                    if (!Float.isFinite(y)) return y;
                    if (y > high) {
                        high = y;
                        x = dx;
                        z = dz;
                    }
                }
            }
            if (step == 1) break;
            step = (step + 1) / 2;
            reach = step;
        }
        return high;
    }

    private static float crest(VolcanoField field, Massif site, int limit) {
        Massif m = site.model;
        float scale = site.scale;
        if (m.crestBound(0) * scale < limit) return 0;
        Cell scratch = new Cell();
        ConeTerrain.Palette palette = null;
        int edge = (int) Math.ceil(1.6 * m.vent.rim() * scale);
        float high = 0;
        for (int z = -edge; z <= edge; z++) {
            if (m.crestBound(Math.abs(z) / scale) * scale < limit) continue;
            for (int x = -edge; x <= edge; x++) {
                float d = Massif.distance(x, z) / scale;
                if (d > 1.6f * m.vent.rim() || m.crestBound(d) * scale < limit) continue;
                float dx = x / scale, dz = z / scale;
                float y = scale * m.surface(dx, dz);
                if (y < limit && (y < limit - 40 || m.transition(dx, dz, d) == 0)) continue;
                if (palette == null) palette = new ConeTerrain.Palette(site.vent.seed(), site.peak);
                high = Math.max(high, field.crestHeight(site, scratch, palette, x, z));
            }
        }
        return high;
    }
}
