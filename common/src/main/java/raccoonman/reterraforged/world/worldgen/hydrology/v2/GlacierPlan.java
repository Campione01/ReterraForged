package raccoonman.reterraforged.world.worldgen.hydrology.v2;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import raccoonman.reterraforged.world.worldgen.biome.Temperature;

// Supply and siting adapted from Glaciers.java, 3027b503, MIT, FreeTerraForged Contributors.
/** The square elects a snow source. Only the drainage divide and the flow of ice determine the outline. */
public final class GlacierPlan {
    private static final int SQUARE = 6144, STRIDE = 128;
    private static final int SITES = SQUARE / STRIDE;

    public record Settings(int count, double cold, double mountains, double reach, double thickness,
                           double crevasses, boolean tunnels, boolean meltwater) {}

    /** All positions are world blocks. A site outside the owned land returns sea level. */
    public interface Ground {
        float height(int x, int z);
        Climate climate(int x, int z);
        float regionalTemperature(int x, int z);
    }

    public record Climate(boolean alpine, boolean volcanic, float temperature, float moisture, float erosion) {}

    public record Domain(int x, int z, int width, int height, int step, double sea, int seed) {
        int lastX() { return x + (width - 1) * step; }
        int lastZ() { return z + (height - 1) * step; }
        int east(int worldX) { return x + Math.floorDiv(worldX - x + step / 2, step) * step; }
        int south(int worldZ) { return z + Math.floorDiv(worldZ - z + step / 2, step) * step; }
    }

    /** The two interfaces are independent of the original heights, which the water solve still owns. */
    public record Valley(int x, int z, int width, int height, int step, float[] rock, float[] bed, float[] roof,
                         int[] axis, int branches, double supply, int moraine) {
        public int worldX(int i) { return x + i % width * step; }
        public int worldZ(int i) { return z + i / width * step; }

        public long area() {
            long count = 0;
            for (int i = 0; i < bed.length; ++i) if (roof[i] - bed[i] >= 1) ++count;
            return count * step * step;
        }
    }

    record Head(int x, int z, double line, double rank) {}

    private GlacierPlan() {}

    public static List<Valley> choose(Domain grid, Ground land, Settings settings, CraterReserve craters, SolveControl control) {
        var choices = new ArrayList<Head>();
        for (int sz = Math.floorDiv(grid.z, SQUARE); sz <= Math.floorDiv(grid.lastZ(), SQUARE); ++sz) {
            for (int sx = Math.floorDiv(grid.x, SQUARE); sx <= Math.floorDiv(grid.lastX(), SQUARE); ++sx) {
                control.check();
                if (ValueNoise.corner(grid.seed ^ 0x37c125, sx, sz) >= 0.25) continue;
                nominate(grid, land, settings, sx, sz, choices);
            }
        }
        choices.sort(Comparator.comparingDouble(Head::rank).reversed().thenComparingInt(Head::z).thenComparingInt(Head::x));
        var results = new ArrayList<Valley>();
        for (Head head : choices) {
            control.check();
            if (nearby(results, head.x, head.z) || !admits(land.regionalTemperature(head.x, head.z), settings.cold)) continue;
            Valley valley = IceCatchment.solve(grid, land, settings, head, control);
            if (valley == null) continue;
            // The routed feeder can start in a different region from the square's nominee.
            int first = valley.axis[0], last = valley.axis[valley.axis.length - 1];
            if (!admits(land.regionalTemperature(valley.worldX(first), valley.worldZ(first)), settings.cold)
                    || !admits(land.regionalTemperature(valley.worldX(last), valley.worldZ(last)), settings.cold)) continue;
            if (crossesExcludedGround(valley, land, craters, grid.seed, settings)) continue;
            if (results.stream().noneMatch(previous -> overlaps(valley, previous))) results.add(valley);
        }
        return List.copyOf(results);
    }

    // The connected footprint includes the feeders. Neither a warm crossing nor a vent may split it.
    static boolean crossesExcludedGround(Valley valley, Ground land, CraterReserve craters, int seed, Settings settings) {
        int reach = CraterReserve.support(valley.step);
        var surface = new GlacierSurface(valley, seed, settings.crevasses);
        for (int i = 0; i < valley.bed.length; i++) {
            boolean connected = valley.roof[i] > valley.bed[i] || valley.rock[i] > valley.bed[i];
            if (!connected) {
                // At an integer node the cubic reaches one more ring. Use the survey's interior and cutoff.
                int a = i % valley.width, b = i / valley.width;
                if (a < 1 || b < 1 || a >= valley.width - 2 || b >= valley.height - 2
                        || !surface.needsFloor(a * valley.step, b * valley.step)) continue;
            }
            int x = valley.worldX(i), z = valley.worldZ(i);
            // The slider selects the source and toe. A warm belt vetoes even a high, snowy bend.
            if (land.regionalTemperature(x, z) >= Temperature.LEVEL_3.min()) return true;
            if (connected && craters != null && craters.reserved(x, z, reach)) return true;
        }
        return false;
    }

    /** The default includes the temperate midpoint. A higher snow supply never admits the warm belt. */
    static boolean admits(float temperature, double cold) {
        var mild = Temperature.LEVEL_2;
        double limit = (1 - cold) * mild.min() + cold * mild.max();
        return temperature < Temperature.LEVEL_3.min() && temperature <= limit;
    }

    private static boolean nearby(List<Valley> valleys, int x, int z) {
        for (Valley v : valleys) {
            if (x >= v.x - 512 && x < v.x + v.step * v.width + 512
                && z >= v.z - 512 && z < v.z + v.step * v.height + 512) return true;
        }
        return false;
    }

    private static boolean overlaps(Valley a, Valley b) {
        return a.x < b.x + b.step * b.width && a.z < b.z + b.step * b.height
            && b.x < a.x + a.step * a.width && b.z < a.z + a.step * a.height;
    }

    static double line(Domain d, Settings settings, Climate c) {
        double warmth = Math.clamp((c.temperature + 0.45) / 1.45, 0, 1);
        double snow = c.alpine ? 187 + 250 * warmth : Math.max(310, 247 + 400 * warmth);
        return d.sea + (snow + (0.5 - settings.cold) * 180) * Math.sqrt(0.7 / settings.mountains);
    }

    private static void nominate(Domain d, Ground land, Settings settings, int sx, int sz, List<Head> heads) {
        var local = new ArrayList<Head>();
        for (int j = 0; j < SITES; j++) {
            int z = d.south(sz * SQUARE + j * STRIDE + STRIDE / 2);
            if (z < d.z || z > d.lastZ()) continue;
            for (int i = 0; i < SITES; i++) {
                int x = d.east(sx * SQUARE + i * STRIDE + STRIDE / 2);
                if (x < d.x || x > d.lastX()) continue;
                float high = land.height(x, z);
                if (high < d.sea + 100) continue;
                Climate weather = land.climate(x, z);
                double line = line(d, settings, weather);
                if (weather.volcanic || high < line + 45) continue;
                double rank = (high - line) * (1 + 0.28 * weather.moisture)
                    * (0.8 + 0.4 * ValueNoise.corner(d.seed, x, z));
                local.add(new Head(x, z, line, rank));
            }
        }
        if (local.size() < 12) return;
        local.sort(Comparator.comparingDouble(Head::rank).reversed());
        int first = heads.size();
        for (Head head : local) {
            boolean close = false;
            for (int i = first; i < heads.size(); ++i) {
                Head other = heads.get(i);
                if (Math.hypot(head.x - other.x, head.z - other.z) < 1800) close = true;
            }
            if (!close) heads.add(head);
            if (heads.size() - first == settings.count) break;
        }
    }
}
