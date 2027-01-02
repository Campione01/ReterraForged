package raccoonman.reterraforged.world.worldgen.cell.terrain;

import raccoonman.reterraforged.world.worldgen.biome.Temperature;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.ValueNoise;
import raccoonman.reterraforged.world.worldgen.noise.NoiseUtil;

/** A dry flank keeps the volcano's terrain answers and ID. Tiles retain only the variants they
 * encounter, never the vent, its drainage arrays or a separate field for each block. */
public final class ConeTerrain extends Terrain {
    private static final int GROVE = 3;
    public enum Surface { ASH, OLD_FLOW, MARGIN, ROCK, SCREE, FAN, FRESH_FLOW, LEVEE }

    public static final ConeTerrain FOOT = new ConeTerrain(0, Surface.ASH, 0, 0);
    private final int seed;
    private final Surface surface;
    private final int heightBand;
    private final int bearing;

    private ConeTerrain(int seed, Surface surface, int heightBand, int bearing) {
        super(TerrainType.VOLCANO.getId(), TerrainType.VOLCANO.getName(), TerrainType.VOLCANO);
        this.seed = seed;
        this.surface = surface;
        this.heightBand = heightBand;
        this.bearing = bearing;
    }

    // Evicting a vent and building its palette again must give the same terrain.
    @Override
    public boolean equals(Object other) {
        return this == other || other instanceof ConeTerrain cone && this.seed == cone.seed
                && this.surface == cone.surface && this.heightBand == cone.heightBand && this.bearing == cone.bearing;
    }

    @Override
    public int hashCode() {
        return ((31 * this.seed + this.surface.ordinal()) * 31 + this.heightBand) * 31 + this.bearing;
    }

    public boolean fresh() {
        return this.surface == Surface.FRESH_FLOW || this.surface == Surface.LEVEE;
    }

    public float east() { return Palette.EAST[this.bearing]; }
    public float south() { return Palette.SOUTH[this.bearing]; }

    public int seed() {
        return this.seed;
    }

    public Surface surface() {
        return this.surface;
    }

    public boolean foot() {
        return this.heightBand == 0;
    }

    public boolean aboveTrees(float temperature) {
        if (temperature < Temperature.LEVEL_1.max()) return this.heightBand >= 2;
        return this.heightBand >= (temperature < Temperature.LEVEL_2.max() ? GROVE : 5);
    }

    /** The last groves affect trunk placement only. Keep the crown biome and its snow. */
    public boolean excludesTrees(float temperature) {
        if (this.heightBand == GROVE && temperature >= Temperature.LEVEL_1.max()) return false;
        return this.aboveTrees(temperature);
    }

    /** One palette per routed flank. Use the same warped lattice position for erosion and lava. */
    public static final class Palette {
        private static final int BANDS = 6;
        // A slab is unchanged by a half turn. Only the two young surfaces need bearings.
        private static final int AXES = 12;
        private static final float[] EAST = new float[AXES], SOUTH = new float[AXES];
        static {
            for (int i = 0; i < AXES; i++) {
                EAST[i] = (float) StrictMath.cos(i * Math.PI / AXES);
                SOUTH[i] = (float) StrictMath.sin(i * Math.PI / AXES);
            }
        }
        private final ConeTerrain[] variants = new ConeTerrain[(Surface.values().length + 2 * (AXES - 1)) * BANDS];
        private final int seed;
        private final float block;

        public Palette(int seed, float peak) {
            this.seed = seed;
            // On a small cone reduce the excursions in proportion to its relief.
            this.block = 1 / Math.max(800F, peak);
            for (Surface stone : Surface.values()) {
                int axes = stone == Surface.FRESH_FLOW || stone == Surface.LEVEE ? AXES : 1;
                for (int i = 0; i < axes; i++) {
                    for (int band = 0; band < BANDS; band++) {
                        if (band == GROVE && stone != Surface.ASH && stone != Surface.OLD_FLOW) continue;
                        this.variants[index(stone, i, band)] = new ConeTerrain(seed, stone, band, i);
                    }
                }
            }
        }

        private static int index(Surface stone, int bearing, int band) {
            return (stone.ordinal() + bearing * 2) * BANDS + band;
        }

        private int band(float rise, float weathering, float change, Surface stone) {
            // The foot belongs to native land. Above it, old sectors recover before
            // the young ones. Intact ribs carry soil above the cuts on either side.
            float exposure = .10F * (.5F - weathering) + Math.clamp(change / 600, -.05F, .05F);
            if (rise + exposure < .14F) return 0;
            float sector = Math.clamp(160 * (weathering - .30F), -40, 40);
            float soil = switch (stone) {
                case OLD_FLOW, FAN -> 24;
                case ASH -> Math.max(-24, 24 - 4 * Math.abs(change));
                case ROCK -> -6;
                default -> -24;
            };
            float height = rise - (sector + soil) * this.block;
            if (height < .49F) return height < .30F ? 1 : 2;
            if (height < .49F + 24 * this.block && weathering > .45F
                    && (stone == Surface.OLD_FLOW || stone == Surface.ASH && Math.abs(change) < 3)) return GROVE;
            return height < .55F ? 4 : 5;
        }

        /** Outside the youngest tongue, only a surviving layer of lava distinguishes old flow from ash. */
        public ConeTerrain cooled(float rise, float weathering, float change, float lava) {
            return this.at(rise, weathering, change, lava < .55F ? Surface.ASH : Surface.OLD_FLOW);
        }

        public ConeTerrain at(float rise, float weathering, float change, Surface stone) {
            return this.variants[index(stone, 0, band(rise, weathering, change, stone))];
        }

        /** Distance into the youngest lobe in blocks. Turn the fall line along the sides of
         * the tongue. At its nose the fall line and the inward normal are parallel. */
        public ConeTerrain tongue(float rise, float weathering, float change, float lava, float inside,
                int x, int z, float dx, float dz, float nx, float nz) {
            if (inside < 3) {
                float grain = (NoiseUtil.hash2D(this.seed, x, z) & 255) / 256F - .5F;
                double edge = .5 + ValueNoise.at(this.seed + 29, x / 7.0, z / 7.0);
                if (inside + grain < -edge) return this.cooled(rise, weathering, change, lava);
                if (inside + grain < 1 + edge) return this.at(rise, weathering, change, Surface.MARGIN);
            }
            float across = (dx * nx + dz * nz) / (.0001F + nx * nx + nz * nz);
            float u = dx - .76F * across * nx, v = dz - .76F * across * nz;
            float best = -1;
            int axis = 0;
            for (int i = 0; i < AXES; i++) {
                float dot = Math.abs(u * EAST[i] + v * SOUTH[i]);
                if (dot > best) {
                    axis = i;
                    best = dot;
                }
            }
            Surface stone = inside < 9 || lava >= 13 ? Surface.LEVEE : Surface.FRESH_FLOW;
            return this.variants[index(stone, axis, band(rise, weathering, change, stone))];
        }
    }
}
