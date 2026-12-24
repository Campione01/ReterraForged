package raccoonman.reterraforged.world.worldgen.hydrology.v2;

/**
 * The two driver fields from RTF's own cell values, as used in the lab on the real exports. Terrain type ids are RTF's
 * {@code cell.terrain.getId()} (after {@code Heightmap.apply(cell, x, z, true)}); moisture is {@code cell.moisture}.
 */
public final class Drivers {
    /** Erodibility of mountains and volcanoes: hard rock. */
    public static final float MOUNTAIN = 0.25f;
    /** RTF moisture range seen on real exports (about -0.7 .. 0.65). */
    public static final float MOISTURE_LOW = -0.7f;
    public static final float MOISTURE_HIGH = 0.65f;

    /**
     * RTF terrain type names by id, as the erodibility table assumes them ({@code cell.terrain.getId()} and the type's
     * name). The mod must check at start that RTF's terrain types still carry these ids and names (gate), and refuse
     * REALISTIC otherwise, because a shifted id would silently change every erodibility.
     */
    public static final String[] TERRAIN_TYPES = {
        "none", "deep_ocean", "ocean", "coast", "beach", "river", "lake", "wetland", "flats", "badlands", "steppe", "plateau",
        "hills", "mountains_1", "mountains_2", "mountains_3", "mountain_chain", "volcano", "volcano_pipe", "remote_islands",
        "lagoon", "deep_lagoon", "archipelago", "mushroom_archipelago", "mushroom_fields", "island", "island_beach",
        "island_mountains", "flats-steppe", "steppe-hills", "steppe-plateau", "badlands-steppe", "flats-hills", "flats-plateau",
        "flats-badlands", "plateau-hills", "badlands-hills", "badlands-plateau",
    };

    private Drivers() {
    }

    /** True when the given id-to-name table (RTF's, at run time) equals {@link #TERRAIN_TYPES}. */
    public static boolean terrainTableMatches(String[] namesById) {
        return java.util.Arrays.equals(namesById, TERRAIN_TYPES);
    }

    /**
     * Relative erodibility by RTF terrain type: mountains_1..3, mountain_chain, volcano, volcano_pipe 0.25; island_mountains,
     * plateau, steppe-plateau, flats-plateau, plateau-hills 0.6; hills, steppe-hills, flats-hills, badlands-hills 1.0; flats,
     * steppe, flats-steppe 1.3; badlands and its blends with steppe, flats, plateau 2.2; coast, beach, river, lake, wetland,
     * lagoon, deep_lagoon, island_beach 1.6; anything else 1.0.
     */
    public static float erodibility(int terrainType) {
        switch (terrainType) {
            case 13, 14, 15, 16, 17, 18: return MOUNTAIN;
            case 27, 11, 30, 33, 35: return 0.6f;
            case 12, 29, 32, 36: return 1.0f;
            case 8, 10, 28: return 1.3f;
            case 9, 31, 34, 37: return 2.2f;
            case 3, 4, 5, 6, 7, 20, 21, 26: return 1.6f;
            default: return 1.0f;
        }
    }

    /** Revision 5a. Erodibility from which a valley side is a soil slope whatever the rain (hills), and up to which the rock
     * is hard enough to stand as a cliff (plateau rock; mountain rock is harder still). */
    public static final float CLIFF_SOFT = 1.0f;
    public static final float CLIFF_ROCK = 0.6f;
    /** Relative rain up to which hard rock stands as a full cliff beside a channel (an arid sky), and from which its sides
     * are soil slopes (a humid one). Between them the cliff share falls evenly. */
    public static final float CLIFF_RAIN_DRY = 0.3f;
    public static final float CLIFF_RAIN_HUMID = 1.4f;
    /** Mean slope of the ground around (blocks per block) up to which the country is flat enough for a canyon, and from
     * which it is mountain country, where a valley is a V and its sides are slopes whatever the rock. */
    public static final float CLIFF_FLAT = 0.25f;
    public static final float CLIFF_STEEP = 0.4f;

    /**
     * Revision 5a. How far a valley side stands as a cliff: 0 a soil slope, 1 a cliff behind a talus apron. A cliff
     * stands only in canyon country: hard rock (erodibility CLIFF_ROCK and below 1, CLIFF_SOFT and above 0, linear between)
     * under a dry sky (rain up to CLIFF_RAIN_DRY 1, from CLIFF_RAIN_HUMID 0) in flat country (mean slope of the base around
     * up to CLIFF_FLAT 1, from CLIFF_STEEP 0): a river cut into a plateau keeps its rim, a mountain valley is a V.
     */
    public static float sideHardness(float erodibility, float rain, float slope) {
        float rock = (CLIFF_SOFT - erodibility) / (CLIFF_SOFT - CLIFF_ROCK);
        float dry = (CLIFF_RAIN_HUMID - rain) / (CLIFF_RAIN_HUMID - CLIFF_RAIN_DRY);
        float flat = (CLIFF_STEEP - slope) / (CLIFF_STEEP - CLIFF_FLAT);
        return Math.max(0f, Math.min(1f, rock)) * Math.max(0f, Math.min(1f, dry)) * Math.max(0f, Math.min(1f, flat));
    }

    /**
     * Mean slope (blocks per block) of the base elevation over the 5 x 5 lattice nodes around a node: at each of them the
     * length of the gradient by central differences (one-sided at the lattice edge). The base is RTF's ground before the
     * rivers cut it, so in a plateau the country around a canyon is flat here.
     */
    public static float meanSlope(float[] base, int width, int height, double spacing, int node) {
        int ci = node % width;
        int cj = node / width;
        double sum = 0.0;
        int count = 0;
        for (int j = Math.max(0, cj - 2); j <= Math.min(height - 1, cj + 2); j++) {
            for (int i = Math.max(0, ci - 2); i <= Math.min(width - 1, ci + 2); i++) {
                int a = i > 0 ? i - 1 : i;
                int b = i < width - 1 ? i + 1 : i;
                int c = j > 0 ? j - 1 : j;
                int d = j < height - 1 ? j + 1 : j;
                double dx = b > a ? ((double) base[j * width + b] - base[j * width + a]) / ((b - a) * spacing) : 0.0;
                double dz = d > c ? ((double) base[d * width + i] - base[c * width + i]) / ((d - c) * spacing) : 0.0;
                sum += Math.sqrt(dx * dx + dz * dz);
                count++;
            }
        }
        return (float) (sum / count);
    }

    /** The stored rock value of a node, 0 .. 255: 255 x sideHardness of its drivers and of the mean slope around it. */
    public static int rockValue(float[] base, float[] erodibility, float[] rain, int width, int height, double spacing, int node) {
        if (sideHardness(erodibility[node], rain[node], 0f) == 0f) return 0;
        return Math.round(255f * sideHardness(erodibility[node], rain[node], meanSlope(base, width, height, spacing, node)));
    }

    /** Relative rain 0.25 .. 2: moisture normalised over [low, high], clamped. */
    public static float rain(float moisture, float low, float high) {
        float t = (moisture - low) / (high - low);
        t = Math.max(0f, Math.min(1f, t));
        return 0.25f + 1.75f * t;
    }

    /** Immutable controls from a single raw RTF sampling pass, in world-aligned 64-block cells. */
    public static final class Controls {
        private static final int SPACING = 64;
        private final int x0, z0, width, height;
        private final float[] erodibility;
        private final float[] moisture;
        private final java.util.BitSet owned;

        public Controls(int x0, int z0, int width, int height, int[] terrain, float[] moisture, java.util.BitSet owned) {
            int size = Math.multiplyExact(width, height);
            if (width < 2 || height < 2 || Math.floorMod(x0, SPACING) != 0 || Math.floorMod(z0, SPACING) != 0
                || terrain.length != size || moisture.length != size || owned.length() > size || owned.isEmpty()) {
                throw new IllegalArgumentException("Invalid owned driver controls");
            }
            this.x0 = x0;
            this.z0 = z0;
            this.width = width;
            this.height = height;
            this.owned = (java.util.BitSet) owned.clone();
            this.moisture = moisture.clone();
            erodibility = new float[size];
            for (int i = this.owned.nextSetBit(0); i >= 0; i = this.owned.nextSetBit(i + 1)) {
                if (!Float.isFinite(this.moisture[i]) || terrain[i] < 0 || terrain[i] >= TERRAIN_TYPES.length) {
                    throw new IllegalArgumentException("Invalid driver sample at " + i);
                }
                erodibility[i] = Drivers.erodibility(terrain[i]);
                this.moisture[i] = Math.max(MOISTURE_LOW, Math.min(MOISTURE_HIGH, this.moisture[i]));
            }
        }

        /** Reuses one interpolation sample for a single caller's block traversal. */
        public RunoffSampler runoffSampler() {
            Sample sample = new Sample();
            return (x, z) -> {
                sample(x, z, sample);
                return rain(sample.moisture, MOISTURE_LOW, MOISTURE_HIGH);
            };
        }

        private void sample(int x, int z, Sample out) {
            long dx = (long) x - x0, dz = (long) z - z0;
            int column = (int) Math.clamp(dx / SPACING, 0, width - 2);
            int row = (int) Math.clamp(dz / SPACING, 0, height - 2);
            int u = (int) Math.clamp(dx - (long) column * SPACING, 0, SPACING);
            int v = (int) Math.clamp(dz - (long) row * SPACING, 0, SPACING);
            int at = row * width + column;
            double rock = 0.0, humidity = 0.0;
            int total = 0;
            for (int corner = 0; corner < 4; corner++) {
                int i = at + ((corner & 1) == 0 ? 0 : 1) + (corner < 2 ? 0 : width);
                if (!owned.get(i)) continue;
                int weight = ((corner & 1) == 0 ? SPACING - u : u) * (corner < 2 ? SPACING - v : v);
                total += weight;
                rock += (double) weight * erodibility[i];
                humidity += (double) weight * moisture[i];
            }
            if (total == 0) {
                int nearest = nearestOwned(dx, dz);
                out.erodibility = erodibility[nearest];
                out.moisture = moisture[nearest];
            } else {
                out.erodibility = (float) (rock / total);
                out.moisture = (float) (humidity / total);
            }
        }

        /** At most two nearest horizontal candidates per row can minimize distance. Ties use the canonical slot. */
        private int nearestOwned(long dx, long dz) {
            int nearest = -1;
            double best = Double.POSITIVE_INFINITY;
            int middle = (int) Math.clamp(Math.floorDiv(dx, SPACING), 0, width - 1);
            for (int row = 0; row < height; row++) {
                double vertical = dz - (long) row * SPACING;
                double verticalSquared = vertical * vertical;
                if (verticalSquared > best) continue;
                int start = row * width;
                int left = owned.previousSetBit(start + middle);
                int right = owned.nextSetBit(start + middle + 1);
                for (int i = 0; i < 2; i++) {
                    int candidate = i == 0 ? left : right;
                    if (candidate < start || candidate >= start + width) continue;
                    double horizontal = dx - (long) (candidate - start) * SPACING;
                    double distance = verticalSquared + horizontal * horizontal;
                    if (distance < best || (distance == best && candidate < nearest)) {
                        nearest = candidate;
                        best = distance;
                    }
                }
            }
            return nearest;
        }
    }

    private static final class Sample {
        float erodibility, moisture;
    }

    @FunctionalInterface
    public interface RunoffSampler {
        float at(int x, int z);
    }

    /** Coordinates and original slopes come from the checked, immutable input in the current layout. */
    public interface DriverNodes {
        int size();
        int x(int slot);
        int z(int slot);
        float baseSlope(int slot);
        boolean owned(int slot);
    }

    /** Derive all epoch drivers once. No raw terrain sampling occurs inside an epoch. */
    public static Round6Contracts.DriverFields continuous(Controls controls, DriverNodes nodes,
            Round6Contracts.Settings settings, Round6Contracts.ReliefHistory history, RowParallel parallel) {
        Field field = new Field(nodes.size(), history);
        fill(controls, nodes, settings, parallel, field.erodibility, field.runoff, field.bank, field.supply);
        return field;
    }

    /** As {@link #continuous}, into the caller's columns. Slots that are not owned keep their values. */
    static void fill(Controls controls, DriverNodes nodes, Round6Contracts.Settings settings, RowParallel parallel,
            float[] erodibility, float[] runoff, SparseColumn bank, SparseColumn supply) {
        int blockSize = 2048;
        parallel.forTasks(Math.ceilDiv(nodes.size(), blockSize), block -> {
            Sample sample = new Sample();
            int first = block * blockSize;
            int end = first + Math.min(blockSize, nodes.size() - first);
            for (int i = first; i < end; i++) {
                if (!nodes.owned(i)) continue;
                float slope = nodes.baseSlope(i);
                if (!Float.isFinite(slope) || slope < 0f) throw new IllegalArgumentException("Invalid base slope at " + i);
                controls.sample(nodes.x(i), nodes.z(i), sample);
                double wetness = (sample.moisture - MOISTURE_LOW) / (MOISTURE_HIGH - MOISTURE_LOW);
                double hardness = Math.clamp((2.2f - sample.erodibility) / (2.2f - MOUNTAIN), 0.0, 1.0);
                double delivery = slope / (slope + 0.05);
                erodibility[i] = sample.erodibility;
                runoff[i] = rain(sample.moisture, MOISTURE_LOW, MOISTURE_HIGH);
                bank.set(i, (float) Math.clamp(0.2 + 0.6 * hardness + 0.2 * (1.0 - wetness), 0.0, 1.0));
                supply.set(i, (float) Math.clamp(settings.sediment() * wetness * (1.0 - hardness) *
                    (0.25 + 0.75 * delivery), 0.0, 1.0));
            }
        });
    }

    private static final class Field implements Round6Contracts.DriverFields {
        final float[] erodibility, runoff;
        final SparseColumn bank, supply;
        final Round6Contracts.ReliefHistory baseLevelHistory;

        Field(int size, Round6Contracts.ReliefHistory baseLevelHistory) {
            erodibility = new float[size];
            runoff = new float[size];
            bank = new SparseColumn(size, 0f);
            supply = new SparseColumn(size, 0f);
            this.baseLevelHistory = java.util.Objects.requireNonNull(baseLevelHistory);
        }

        @Override public float erodibility(int i) { return erodibility[i]; }
        @Override public float runoff(int i) { return runoff[i]; }
        @Override public float bankResistance(int i) { return bank.get(i); }
        @Override public float sedimentSupply(int i) { return supply.get(i); }
        @Override public Round6Contracts.ReliefHistory baseLevelHistory() { return baseLevelHistory; }
        @Override public double upliftRate() { return 0.0; }
        @Override public double climatePulse() { return 0.0; }
    }
}
