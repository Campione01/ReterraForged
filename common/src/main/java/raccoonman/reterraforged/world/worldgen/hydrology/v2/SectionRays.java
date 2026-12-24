package raccoonman.reterraforged.world.worldgen.hydrology.v2;

import java.util.Arrays;
import java.util.List;
import java.util.concurrent.CancellationException;

/**
 * Walks both valley rays of the station rows. A row reads only the immutable form, its own station and the finiteness
 * of its columns, so workers can measure rows whose every column is proved finite. All others stay with the caller,
 * who asks for the rows in station order: the first refusal and the reads before it do not move.
 */
final class SectionRays implements AutoCloseable {
    /** Station ids measured together, and the caller's interval between cancellation checks. */
    static final int BLOCK = 8192;
    /** Stations of one task. The longest rows of a wide valley stay within a few milliseconds each. */
    private static final int ROWS = 16;
    private static final byte ORDERED = 0, PENDING = 1, PLAIN = 2, VALLEY = 3;

    @FunctionalInterface
    interface Columns {
        boolean finite(int x, int z);
    }

    /** Fills the inputs of a station's row. False when the station has none. Called from any worker. */
    @FunctionalInterface
    interface Stations {
        boolean load(int station, Row row);
    }

    /** Block coordinates of the station and, after a walk, the two extents in blocks to its left and right. */
    static final class Row {
        LandformFacts.ActivePiece piece;
        int segment, x, z;
        double left, right;
    }

    private final ChannelVectors vectors;
    private final FluvialReader reader;
    private final List<LandformFacts.ValleyRun> valleys;
    private final PointMembershipIndex.Valleys index;
    private final Stations stations;
    private final Columns columns;
    private final SolveControl control;
    private final Thread coordinator = Thread.currentThread();
    private final Row row = new Row();
    /** Null without evidence and after withdraw(), like the lanes and the three columns then. */
    private PublicationSurvey.RayEvidence evidence;
    private Lane[] lanes;
    private byte[] state;
    private double[] left, right;
    private int first, count;
    private int opened;
    private long ordered;

    /** The columns answer in order on the coordinator. A null survey, or one without evidence, leaves every row to it. */
    SectionRays(ChannelVectors vectors, FluvialReader reader, List<LandformFacts.ValleyRun> valleys,
                PointMembershipIndex.Valleys index, Stations stations, Columns columns, PublicationSurvey survey,
                SolveControl control) {
        this.vectors = vectors;
        this.reader = reader;
        this.valleys = valleys;
        this.index = index;
        this.stations = stations;
        this.columns = columns;
        this.control = control;
        long fixed = 256 + BlockCompositionAssembly.Lease.array(BLOCK) + 2 * BlockCompositionAssembly.Lease.array(8L * BLOCK);
        long lane = 256 + PointMembershipIndex.Detail.peak(index.index.widestCell());
        evidence = survey == null ? null : survey.rayEvidence(fixed, lane, this::withdraw);
        if (evidence == null) return;
        opened = evidence.lanes();
        lanes = new Lane[opened];
        for (int i = 0; i < opened; i++) lanes[i] = new Lane(i);
        state = new byte[BLOCK];
        left = new double[BLOCK];
        right = new double[BLOCK];
    }

    /** Within the ordered walk of find(), which uses none of this. The rest of the block is walked in order as well. */
    private void withdraw() {
        evidence = null;
        lanes = null;
        state = null;
        left = right = null;
        count = 0;
    }

    /** Measures the rows of up to BLOCK stations that need no ordered read. */
    void prepare(int from, int size) {
        if (evidence == null) return;
        first = from;
        count = 0;
        if (!evidence.ready()) return;
        count = size;
        Arrays.fill(state, 0, size, PENDING);
        measure();
        evidence.settle();
        for (int i = 0; i < size; i++) {
            if (state[i] != PENDING) continue;
            // These rows were the first to reach a column. One that is still pending after this is walked in order.
            measure();
            return;
        }
    }

    /** The station's row in canonical order. False when no valley of its own reach covers it. */
    boolean find(int station) {
        int at = station - first;
        if (at >= 0 && at < count && state[at] >= PLAIN) {
            row.left = left[at];
            row.right = right[at];
            return state[at] == VALLEY;
        }
        ordered++;
        return stations.load(station, row) && walk(row, index.detail, columns, control::check);
    }

    double left() { return row.left; }
    double right() { return row.right; }

    private void measure() {
        int size = count;
        evidence.rows().forLanes(lanes.length, Math.ceilDiv(size, ROWS), (lane, task) -> {
            int from = task * ROWS, to = Math.min(size, from + ROWS);
            for (int at = from; at < to; at++) if (state[at] == PENDING) lanes[lane].measure(at);
        });
    }

    /** Within a task. A pause waits for its end, on whichever thread it runs. */
    private void checkTask() {
        if (Thread.currentThread().isInterrupted()) throw new CancellationException("Section rays interrupted");
        if (control instanceof LiveSolveControl live) live.checkpoint(false);
        else if (Thread.currentThread() == coordinator) control.check();
    }

    /** Until a column needs its ordered read, an undecided one counts as finite: the ray then registers its whole length. */
    private final class Lane implements Columns {
        private final int id;
        private final Row row = new Row();
        private final PointMembershipIndex.Detail detail = new PointMembershipIndex.Detail();
        private boolean refused, pending;

        Lane(int id) { this.id = id; }

        @Override public boolean finite(int x, int z) {
            if (refused) return false;
            var known = evidence.probe(id, x, z);
            if (known == PublicationSurvey.Finite.UNKNOWN) pending = true;
            refused = known == PublicationSurvey.Finite.UNPROVEN;
            return !refused;
        }

        void measure(int at) {
            refused = pending = false;
            boolean found = false;
            try {
                found = stations.load(first + at, row) && walk(row, detail, this, SectionRays.this::checkTask);
            } catch (CancellationException cancelled) {
                throw cancelled;
            } catch (RuntimeException repeated) {
                // The coordinator walks this row again and meets the same failure in its turn.
                refused = true;
            }
            evidence.row(id, !refused && !pending);
            left[at] = row.left;
            right[at] = row.right;
            state[at] = refused ? ORDERED : pending ? PENDING : found ? VALLEY : PLAIN;
        }
    }

    private boolean walk(Row row, PointMembershipIndex.Detail detail, Columns columns, Runnable check) {
        long valleyId = -1;
        double edge = Double.POSITIVE_INFINITY, radius = 0;
        index.index.collect(row.x, row.z, detail);
        for (int i = 0; i < detail.count(); i++) {
            var valley = valley(detail.id(i));
            if (valley == null || valley.reach() != row.piece.reach() || valley.basin() != row.piece.basin()
                    || !(detail.edge(i) < edge)) continue;
            edge = detail.edge(i);
            radius = detail.radius(i);
            valleyId = valley.id();
        }
        if (valleyId < 0 || !(radius > 0) || !Double.isFinite(radius)) return false;
        var transverse = ExactProfileAssembly.Axis.at(vectors, row.segment);
        int limit = (int) Math.ceil(2 * radius + 2);
        row.left = side(row, detail, columns, check, transverse, valleyId, limit, 1);
        row.right = side(row, detail, columns, check, transverse, valleyId, limit, -1);
        return true;
    }

    private double side(Row row, PointMembershipIndex.Detail detail, Columns columns, Runnable check,
                        ExactProfileAssembly.Axis transverse, long valleyId, int limit, int side) {
        double extent = Math.max(0, side * transverse.offset(row.x, row.z));
        double nx = transverse.nx(), nz = transverse.nz();
        double step = side / Math.max(Math.abs(nx), Math.abs(nz));
        for (int distance = 1; distance < limit; distance++) {
            if ((distance & 63) == 0) check.run();
            int x = (int) Math.round(row.x + distance * step * nx);
            int z = (int) Math.round(row.z + distance * step * nz);
            if (!reader.owned(x, z)) break;
            index.index.collect(x, z, detail);
            boolean inside = false;
            for (int i = 0; i < detail.count(); i++) inside |= detail.id(i) == valleyId;
            if (!inside || !columns.finite(x, z)) break;
            extent = Math.max(extent, side * transverse.offset(x, z));
        }
        return extent;
    }

    private LandformFacts.ValleyRun valley(long id) {
        int lo = 0, hi = valleys.size() - 1;
        while (lo <= hi) {
            int mid = (lo + hi) >>> 1;
            var value = valleys.get(mid);
            if (value.id() == id) return value;
            if (value.id() < id) lo = mid + 1;
            else hi = mid - 1;
        }
        return null;
    }

    @Override public void close() {
        boolean withdrawn = evidence == null;
        if (!withdrawn) evidence.close();
        if (opened > 0 && Boolean.getBoolean("rtf.fluvial.publicationMetrics")) {
            System.err.println("RTF_SECTION_RAYS lanes=" + opened + " orderedRows=" + ordered + " withdrawn=" + withdrawn);
        }
    }
}
