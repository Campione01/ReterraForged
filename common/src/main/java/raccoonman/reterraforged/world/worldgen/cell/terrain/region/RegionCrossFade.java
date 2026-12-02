package raccoonman.reterraforged.world.worldgen.cell.terrain.region;

import raccoonman.reterraforged.world.worldgen.cell.Cell;
import raccoonman.reterraforged.world.worldgen.cell.CellPopulator;
import raccoonman.reterraforged.world.worldgen.cell.terrain.TerrainType;
import raccoonman.reterraforged.world.worldgen.noise.function.DistanceFunction;

/** Composes the recipes of nearby terrain-region sites while retaining the original nearest region's tag. */
public final class RegionCrossFade implements CellPopulator {
    private static final float MAX_GAP = 0.65F;
    // The legacy edge reaches 1 when the distance ratio is about 0.37004.
    private static final float MIN_DISTANCE_RATIO = 0.38F;
    private static final float MAX_RELATIVE_GAP = 1.0F / MIN_DISTANCE_RATIO - 1.0F;
    private static final float OUTSIDE_LEGACY_SCAN = 2.0F;

    private final RegionModule regions;
    private final RegionSelector selector;
    private final CellPopulator legacy;
    private final ThreadLocal<Sample> samples = ThreadLocal.withInitial(Sample::new);

    public RegionCrossFade(RegionModule regions, RegionSelector selector, CellPopulator legacy) {
        this.regions = regions;
        this.selector = selector;
        this.legacy = legacy;
    }

    public void locate(Cell cell, float x, float z) {
        Sample sample = this.samples.get();
        sample.cell = null;
        this.regions.apply(cell, x, z, sample);
    }

    public CellPopulator finishWith(CellPopulator terrain) {
        return (cell, x, z) -> {
            try {
                terrain.apply(cell, x, z);
            } finally {
                this.samples.get().cell = null;
            }
        };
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
        float support = sample.distance + span(sample.distance);
        int radius = support > OUTSIDE_LEGACY_SCAN ? 2 : 1;
        if (radius == 1 && sample.secondDistance >= support) {
            this.selector.apply(cell, x, z);
            return;
        }

        // The locator already measured the central 3x3 in this sample.
        // An outer challenger may lower the minimum while the legacy nearest keeps the output identity.
        float minimum = sample.distance;
        if (radius == 2) {
            this.regions.prepareOuterSites(sample);
            minimum = sample.measureOuterRing();
        }
        float width = span(minimum);
        if (!(width > 0.0F)) {
            this.selector.apply(cell, x, z);
            return;
        }

        double total = 0.0D;
        double height = 0.0D;
        double erosion = 0.0D;
        double weirdness = 0.0D;
        int first = Sample.CENTER - radius;
        int last = Sample.CENTER + radius;
        for (int row = first; row <= last; ++row) {
            for (int column = first; column <= last; ++column) {
                int index = Sample.index(row, column);
                float distance = sample.distances[index];
                if (distance - minimum >= width || index == sample.nearestIndex) {
                    continue;
                }
                double weight = weight(distance, minimum, width);
                Cell neighbor = sample.neighbor;
                neighbor.copyFrom(cell);
                sample.applySite(neighbor, index);
                this.selector.apply(neighbor, x, z);
                total += weight;
                height += weight * neighbor.height;
                erosion += weight * neighbor.erosion;
                weirdness += weight * neighbor.weirdness;
            }
        }

        this.selector.apply(cell, x, z);
        if (total > 0.0D) {
            double weight = weight(sample.distance, minimum, width);
            double sum = total + weight;
            cell.height = (float) ((height + weight * cell.height) / sum);
            cell.erosion = (float) ((erosion + weight * cell.erosion) / sum);
            cell.weirdness = (float) ((weirdness + weight * cell.weirdness) / sum);
        }
    }

    private static float span(float distance) {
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

        final float[] distances = new float[SITE_COUNT];
        final Cell neighbor = new Cell();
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

        void set(Cell cell, float px, float pz, int nearestIndex, float distance, float secondDistance) {
            this.cell = cell;
            this.px = px;
            this.pz = pz;
            this.nearestIndex = nearestIndex;
            this.distance = distance;
            this.secondDistance = secondDistance;
        }
    }
}
