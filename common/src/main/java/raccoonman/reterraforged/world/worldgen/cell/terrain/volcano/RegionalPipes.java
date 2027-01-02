package raccoonman.reterraforged.world.worldgen.cell.terrain.volcano;

import raccoonman.reterraforged.world.worldgen.cell.terrain.populator.VolcanoPopulator;
import raccoonman.reterraforged.world.worldgen.cell.terrain.region.RegionModule;
import raccoonman.reterraforged.world.worldgen.cell.terrain.region.RegionSelector;
import raccoonman.reterraforged.world.worldgen.noise.NoiseUtil;

/** Water exclusion for centred regional cones. This does not create a vent or a lava pool. */
public record RegionalPipes(RegionModule regions, RegionSelector selector, float width) {
    private static final float WIDTH_FOR_DISTANCE = 1.4f;

    public boolean reserved(int x, int z, int padding) {
        return touches(x, z, x, z, padding);
    }

    /** Whether a regularly sampled rectangle can meet a pipe. */
    public boolean nearby(double x, double z, int columns, int rows, double spacing, int padding) {
        // Do not walk unrepresented regions when a coarse step spans several of them.
        if (spacing * regions.censusFrequency() > 1) return true;
        int east = (int) Math.round(x + (columns - 1) * spacing);
        int south = (int) Math.round(z + (rows - 1) * spacing);
        return touches((int) Math.round(x), (int) Math.round(z), east, south, padding);
    }

    private boolean touches(int x0, int z0, int x1, int z1, int padding) {
        float f = regions.censusFrequency();
        // The site one cell east is at most 1.7 by 0.7 cells away, hence less than two.
        // Include the widest possible shifted rim as well as the cubic support.
        float maxSpan = Math.min(width, WIDTH_FOR_DISTANCE * 2) / f;
        double reach = VolcanoPopulator.reserveReach(maxSpan, padding);
        boolean wide = reach * f > 1 && Float.isFinite(f);
        int west = wide ? (int) Math.floor((x0 - reach) * f) : (int) Math.floor(x0 * f) - 1;
        int east = wide ? (int) Math.floor((x1 + reach) * f) : (int) Math.floor(x1 * f) + 1;
        int north = wide ? (int) Math.floor((z0 - reach) * f) : (int) Math.floor(z0 * f) - 1;
        int south = wide ? (int) Math.floor((z1 + reach) * f) : (int) Math.floor(z1 * f) + 1;
        for (int j = north; j <= south; j++) {
            for (int i = west; i <= east; i++) {
                if (!(selector.get(regions.censusIdentity(i, j)) instanceof VolcanoPopulator cone)) continue;
                var site = NoiseUtil.cell(regions.censusSeed(), i, j);
                float cx = (i + .7f * site.x()) / f, cz = (j + .7f * site.y()) / f;
                float span = Math.min(width, WIDTH_FOR_DISTANCE * regions.distanceToNextSite(cx, cz)) / f;
                if (x0 == x1 && z0 == z1) {
                    if (cone.reserves(cx, cz, x0 - cx, z0 - cz, span, padding)) return true;
                } else {
                    float radius = VolcanoPopulator.reserveReach(span, padding);
                    if (cx + radius >= x0 && cx - radius <= x1 && cz + radius >= z0 && cz - radius <= z1) return true;
                }
            }
        }
        return false;
    }
}
