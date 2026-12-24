package raccoonman.reterraforged.world.worldgen.hydrology.v2;

import java.util.List;
import java.util.concurrent.CancellationException;

import raccoonman.reterraforged.world.worldgen.hydrology.v2.BlockCompositionAssembly.DryBatch;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.BlockCompositionAssembly.Lease;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.Round6Contracts.Quantizer;

import static raccoonman.reterraforged.world.worldgen.hydrology.v2.Round6Contracts.NO_Y;

/**
 * Samples, contact levels and deposit layers of one dry batch, computed by workers from heights that the survey already holds. The
 * ordered pass still does every read and every lookup of an accepted row, and takes a value from here only when its own read
 * returned the same bits.
 */
final class DryAhead implements AutoCloseable {
    /** The points of a candidate: its own column, then its contacts in the order of SurfaceMaterial's sides. */
    static final int CENTRE = 0;
    private static final int POINTS = 5, CLAIM = 32;
    /** ABSENT: no dry ground of the island at the candidate, or no owned contact. */
    private static final byte UNKNOWN = 0, ABSENT = 1, PRESENT = 2;
    // At most two deposit layers in a list of two.
    private static final long LAYERS = 24 + 32 + 2 * 40;
    private static final long LANE_BYTES = 4096;

    static int contact(int side) { return 1 + side; }

    private static final class Lane {
        final FluvialReader.PointDetail detail = FluvialReader.PointDetail.open(Lease.none());
        final BlockSample contact = new BlockSample();
    }

    private final FluvialReader reader;
    private final ErosionState state;
    private final Quantizer quantizer;
    private final int columns;
    /** Null after withdraw(), like the lanes and all samples then. */
    private PublicationSurvey.HeldHeights heights;
    private Lane[] lanes;
    private double[] raw;
    private int[] top;
    private byte[] known;
    private List<SurfaceMaterial.Layer>[] layers;

    static long fixedBytes(int columns) {
        return 256 + Lease.array(8L * POINTS * columns) + Lease.array(4L * POINTS * columns) + Lease.array((long) POINTS * columns)
            + Lease.array(8L * columns) + LAYERS * columns;
    }

    /** Within the callback of the material batch. Null when the survey holds no heights that may be read out of order. */
    static DryAhead open(PublicationSurvey survey, int columns, FluvialReader reader, ErosionState state, Quantizer quantizer) {
        var ahead = new DryAhead(columns, reader, state, quantizer);
        var heights = survey.heldHeights(fixedBytes(columns), LANE_BYTES, ahead::withdraw);
        if (heights == null) return null;
        ahead.hold(heights);
        return ahead;
    }

    private DryAhead(int columns, FluvialReader reader, ErosionState state, Quantizer quantizer) {
        this.columns = columns;
        this.reader = reader;
        this.state = state;
        this.quantizer = quantizer;
    }

    @SuppressWarnings("unchecked")
    private void hold(PublicationSurvey.HeldHeights held) {
        heights = held;
        raw = new double[POINTS * columns];
        top = new int[POINTS * columns];
        known = new byte[POINTS * columns];
        layers = new List[columns];
        lanes = new Lane[held.lanes()];
        for (int i = 0; i < lanes.length; i++) lanes[i] = new Lane();
    }

    /** Within a request of the ordered pass, which samples the rest of the batch itself. */
    private void withdraw() {
        heights = null;
        lanes = null;
        raw = null;
        top = null;
        known = null;
        layers = null;
    }

    /** Coordinator, once. The x, z pairs of the candidates. */
    void fill(int[] coordinates) {
        heights.rows().forLanes(lanes.length, Math.ceilDiv(columns, CLAIM), (lane, task) -> {
            for (int i = task * CLAIM; i < Math.min(columns, (task + 1) * CLAIM); i++) {
                sample(lanes[lane], i, coordinates[2 * i], coordinates[2 * i + 1]);
            }
        });
    }

    /** Coordinator. Whether this point of a candidate was sampled over exactly these blocks. */
    boolean holds(int candidate, int point, double blocks) {
        int at = POINTS * candidate + point;
        return heights != null && known[at] != UNKNOWN && Double.doubleToRawLongBits(raw[at]) == Double.doubleToRawLongBits(blocks);
    }

    /** Coordinator, after holds(). */
    boolean present(int candidate, int point) { return known[POINTS * candidate + point] == PRESENT; }
    int solidTop(int candidate, int point) { return present(candidate, point) ? top[POINTS * candidate + point] : NO_Y; }
    /** Coordinator, after holds() of the candidate's own column. */
    List<SurfaceMaterial.Layer> layers(int candidate) { return layers[candidate]; }

    private void sample(Lane lane, int i, int x, int z) {
        double blocks = heights.peek(x, z);
        if (!Double.isFinite(blocks)) return;
        int at = POINTS * i + CENTRE;
        try {
            var point = lane.detail.point();
            reader.sampleCover(x, z, blocks, lane.detail, quantizer);
            raw[at] = blocks;
            if (!DryBatch.dry(point)) {
                known[at] = ABSENT;
                return;
            }
            top[at] = point.solidTopY;
            layers[i] = SurfaceMaterial.dryLayers(state, x, z, point, lane.detail);
            known[at] = PRESENT;
            for (int side = 0; side < 4; side++) {
                contact(lane.contact, POINTS * i + contact(side), (long) x + SurfaceMaterial.SIDE_X[side],
                    (long) z + SurfaceMaterial.SIDE_Z[side]);
            }
        } catch (CancellationException cancelled) {
            throw cancelled;
        } catch (RuntimeException repeated) {
            // The ordered pass samples this column itself and meets the same failure in its turn.
        }
    }

    private void contact(BlockSample sample, int at, long x, long z) {
        if (x != (int) x || z != (int) z) return;
        double blocks = heights.peek((int) x, (int) z);
        if (!Double.isFinite(blocks)) return;
        reader.sample((int) x, (int) z, blocks, sample);
        raw[at] = blocks;
        if (sample.owned) top[at] = quantizer.solidTopY(sample.height);
        known[at] = sample.owned ? PRESENT : ABSENT;
    }

    /** Coordinator. Returns the credit, which withdraw() may have done before. */
    @Override public void close() {
        var held = heights;
        withdraw();
        if (held != null) held.close();
    }
}
