package raccoonman.reterraforged.world.worldgen.cell.terrain.region;

import raccoonman.reterraforged.world.worldgen.cell.Cell;
import raccoonman.reterraforged.world.worldgen.cell.CellPopulator;
import raccoonman.reterraforged.world.worldgen.cell.terrain.TerrainType;
import raccoonman.reterraforged.world.worldgen.noise.function.DistanceFunction;

/** Composes the recipes of nearby terrain-region sites while retaining the original nearest region's tag. */
public final class RegionCrossFade implements CellPopulator {
    static final float MAX_GAP = 0.65F;
    // The legacy edge reaches 1 when the distance ratio is about 0.37004.
    private static final float MIN_DISTANCE_RATIO = 0.38F;
    static final float MAX_RELATIVE_GAP = 1.0F / MIN_DISTANCE_RATIO - 1.0F;
    static final float OUTSIDE_LEGACY_SCAN = 2.0F;

    private final RegionModule regions;
    private final RegionSelector selector;
    private final CellPopulator legacy;
    private final ThreadLocal<Sample> samples = ThreadLocal.withInitial(Sample::new);

    public RegionCrossFade(RegionModule regions, RegionSelector selector, CellPopulator legacy) {
        this.regions = regions;
        this.selector = selector;
        this.legacy = legacy;
    }

    public RegionModule regions() { return this.regions; }
    public RegionSelector selector() { return this.selector; }

    public void locate(Cell cell, float x, float z) {
        Sample sample = this.samples.get();
        sample.cell = null;
        this.regions.apply(cell, x, z, sample);
    }

    /** Locates a column for the fade that shapes it next on the same thread. */
    public CellPopulator locator() {
        return new Locator(this);
    }

    public CellPopulator finishWith(CellPopulator terrain) {
        return new Finished(this, terrain);
    }

    public record Locator(RegionCrossFade fade) implements CellPopulator {
        @Override
        public void apply(Cell cell, float x, float z) {
            this.fade.locate(cell, x, z);
        }
    }

    /** A terrain with the fade in it. Lets go of the located cell when the column is done. */
    public record Finished(RegionCrossFade fade, CellPopulator terrain) implements CellPopulator {
        @Override
        public void apply(Cell cell, float x, float z) {
            try {
                this.terrain.apply(cell, x, z);
            } finally {
                this.fade.samples.get().cell = null;
            }
        }
    }

    @Override
    public void apply(Cell cell, float x, float z) {
        Sample sample = this.samples.get();
        if (sample.cell != cell) {
            this.legacy.apply(cell, x, z);
            return;
        }

        if (cell.terrainRegionEdge == 1.0F) {
            this.selector.apply(cell, x, z);
            return;
        }

        // The original lower recipe leaves FLATS as the input tag for the upper recipe,
        // which matters when the volcano recipe does not assign its own tag.
        cell.terrain = TerrainType.FLATS;
        int others = this.weigh(sample);
        boolean geometry = cell instanceof Cell.GeometrySample;
        double total = 0.0D;
        double height = 0.0D;
        double erosion = 0.0D;
        double weirdness = 0.0D;
        for (int i = 0; i < others; ++i) {
            double weight = sample.weights[i];
            Cell neighbor = sample.neighbor(cell, i);
            this.selector.apply(neighbor, x, z);
            total += weight;
            height += weight * neighbor.height;
            erosion += weight * neighbor.erosion;
            weirdness += weight * neighbor.weirdness;
        }

        this.selector.apply(cell, x, z);
        if (total > 0.0D) {
            double weight = sample.nearestWeight;
            double sum = total + weight;
            cell.height = (float) ((height + weight * cell.height) / sum);
            if (!geometry) {
                cell.erosion = (float) ((erosion + weight * cell.erosion) / sum);
                cell.weirdness = (float) ((weirdness + weight * cell.weirdness) / sum);
            }
        }
    }

    /**
     * Lists the sites with a weight beside the nearest one, in the order of the grid, for a sample that has measured its
     * central 3x3. The nearest site keeps the identity of the column even when an outer site is closer.
     * @return how many there are. With none the recipe of the nearest site stands alone.
     */
    int weigh(Sample sample) {
        float support = sample.distance + span(sample.distance);
        int radius = support > OUTSIDE_LEGACY_SCAN ? 2 : 1;
        if (radius == 1 && sample.secondDistance >= support) return 0;
        float minimum = sample.distance;
        if (radius == 2) {
            this.regions.prepareOuterSites(sample);
            minimum = sample.measureOuterRing();
        }
        float width = span(minimum);
        if (!(width > 0.0F)) return 0;

        int others = 0;
        int first = Sample.CENTER - radius;
        int last = Sample.CENTER + radius;
        for (int row = first; row <= last; ++row) {
            for (int column = first; column <= last; ++column) {
                int index = Sample.index(row, column);
                float distance = sample.distances[index];
                if (distance - minimum >= width || index == sample.nearestIndex) {
                    continue;
                }
                sample.chosen[others] = index;
                sample.weights[others++] = weight(distance, minimum, width);
            }
        }
        sample.nearestWeight = weight(sample.distance, minimum, width);
        return others;
    }

    /** How much farther away than the nearest site, at this distance, a site still has a weight. */
    static float span(float distance) {
        return Math.min(MAX_GAP, distance * MAX_RELATIVE_GAP);
    }

    private static double weight(float distance, float minimum, float width) {
        double t = Math.max(0.0D, 1.0D - (distance - minimum) / (double) width);
        return t * t * (3.0D - 2.0D * t);
    }

    static final class Sample {
        static final int GRID = 5;
        static final int CENTER = 2;
        private static final int SITE_COUNT = GRID * GRID;

        /** The most entries weigh can list. */
        static final int OTHERS = SITE_COUNT - 1;

        final float[] distances = new float[SITE_COUNT];
        final int[] chosen = new int[SITE_COUNT];
        final double[] weights = new double[SITE_COUNT];
        private final Cell neighbor = new Cell(), geometryNeighbor = new Cell.GeometrySample();
        private final float[] siteX = new float[SITE_COUNT];
        private final float[] siteZ = new float[SITE_COUNT];
        private final float[] ids = new float[SITE_COUNT];
        private final float[] centersX = new float[SITE_COUNT];
        private final float[] centersZ = new float[SITE_COUNT];
        Cell cell;
        float px;
        float pz;
        int xi;
        int zi;
        boolean innerSitesReady;
        boolean outerSitesReady;
        int nearestIndex;
        float distance;
        float secondDistance;
        double nearestWeight;

        static int index(int row, int column) {
            return row * GRID + column;
        }

        void putSite(int index, float siteX, float siteZ, float id, float centerX, float centerZ) {
            this.siteX[index] = siteX;
            this.siteZ[index] = siteZ;
            this.ids[index] = id;
            this.centersX[index] = centerX;
            this.centersZ[index] = centerZ;
        }

        float measure(int index, float px, float pz) {
            float distance = DistanceFunction.NATURAL.apply(this.siteX[index] - px, this.siteZ[index] - pz);
            this.distances[index] = distance;
            return distance;
        }

        float measureOuterRing() {
            float minimum = this.distance;
            int last = GRID - 1;
            for (int row = 0; row <= last; ++row) {
                int stride = row == 0 || row == last ? 1 : last;
                for (int column = 0; column <= last; column += stride) {
                    minimum = Math.min(minimum, this.measure(index(row, column), this.px, this.pz));
                }
            }
            return minimum;
        }

        void applySite(Cell cell, int index) {
            cell.terrainRegionId = this.ids[index];
            cell.terrainRegionCenterX = this.centersX[index];
            cell.terrainRegionCenterZ = this.centersZ[index];
        }

        /** The column as the recipe of the listed site finds it. Like the column it leaves out what a geometry sample does not keep. */
        Cell neighbor(Cell column, int listed) {
            Cell cell = column instanceof Cell.GeometrySample ? this.geometryNeighbor : this.neighbor;
            cell.copyFrom(column);
            this.applySite(cell, this.chosen[listed]);
            return cell;
        }

        float id(int listed) {
            return this.ids[this.chosen[listed]];
        }

        void set(float px, float pz, int nearestIndex, float distance, float secondDistance) {
            this.px = px;
            this.pz = pz;
            this.nearestIndex = nearestIndex;
            this.distance = distance;
            this.secondDistance = secondDistance;
        }
    }
}
