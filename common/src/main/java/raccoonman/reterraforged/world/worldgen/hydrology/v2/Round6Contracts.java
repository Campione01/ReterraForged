package raccoonman.reterraforged.world.worldgen.hydrology.v2;

import java.util.Arrays;
import java.util.Objects;

/** Source contract for round-6 lab packages. Actual work stays in its owning delta. */
public final class Round6Contracts {
    public static final int VERSION = 1;
    public static final int NO_NODE = -1;
    public static final int NO_Y = Integer.MIN_VALUE;
    public static final long NO_KEY = -1L;
    public static final String FIXED_AGE_COMPLETE = "FIXED_AGE_COMPLETE";

    private Round6Contracts() {}

    public record EpochKey(String domain, int age, int epoch) {
        public EpochKey {
            Objects.requireNonNull(domain, "domain");
            if (domain.isBlank() || !validAge(age) || epoch < 0 || epoch > age) {
                throw new IllegalArgumentException("Invalid domain or epoch");
            }
        }
    }

    public enum Terminal {
        NONE, SEA, AUTHORIZED_PARTITION, FOREIGN_FIXED, UNOWNED_FIXED
    }

    public record Saddle(long firstBasin, long secondBasin, long firstNode, long secondNode,
                         float passHeight) {
        public Saddle {
            if (firstBasin < 0 || secondBasin <= firstBasin || firstNode < 0 || secondNode < 0
                || !Float.isFinite(passHeight)) {
                throw new IllegalArgumentException("Invalid saddle");
            }
        }
    }

    /** A borrowed read-only view. Node indexes are dense slots in this layout. */
    public interface Topology {
        EpochKey key();
        int nodeCount();
        long nodeKey(int node);
        double x(int node);
        double z(int node);
        double ownedArea(int node);
        boolean owned(int node);
        int receiver(int node);
        Terminal terminal(int node);
        long basinKey(int node);
        float spill(int node);
        int flatRank(int node);
        double geometricArea(int node);
        double weightedArea(int node);
        int orderedCount();
        int downstreamFirst(int at);
        int saddleCount();
        Saddle saddle(int at);
    }

    public enum Stage {
        INCISION, TRANSPORT, SETTLEMENT, SLOPE_RELAXATION, FLOW, CAPTURE, FINE_HISTORY, VALIDATION
    }

    public enum MaterialTransfer {
        BEDROCK_TO_MOBILE, COVER_TO_MOBILE, PAIRED_SLOPE, CHANNEL, RING, LAKE, SEA, RELICT,
        FINISHING, EXPORT
    }

    /** Transfers use positive cubic blocks. An allowance must be settled before commit. */
    public interface Ledger {
        void transfer(MaterialTransfer kind, long from, long to, double cubicBlocks);
        boolean reserve(long allowance, long source, double cubicBlocks);
        void settle(long allowance, double spentCubicBlocks);
    }

    /** Writable stage state is private to the epoch proposal. */
    public interface Proposal {
        EpochKey key();
        Stage stage();
        Topology entryFlow();
        Settings settings();
        DriverFields drivers();
        boolean writeAllowed(int node);
        float ground(int node);
        float bedrock(int node);
        float cover(int node);
        double mobileCubicBlocks(int node);
        void putLayers(int node, float bedrockY, float coverBlocks);
        void adjustMobile(int node, double cubicBlocks);
        Ledger ledger();
        void checkCancelled();
    }

    public interface DriverFields {
        float erodibility(int node);
        float runoff(int node);
        float bankResistance(int node);
        /** Loose material at the start of an epoch, in blocks. Only while {@link #hasSedimentSupply}. */
        float sedimentSupply(int node);
        /** False once a publication has committed its last epoch. */
        default boolean hasSedimentSupply() { return true; }
        /** Heap bytes of layers that only these fields hold. Zero when their values belong to the input or to the state. */
        default long heldBytes() { return 0L; }
        ReliefHistory baseLevelHistory();
        double upliftRate();
        double climatePulse();
    }

    public record ReliefHistory(double initialFactor, int returnSteps, boolean additive) {
        public ReliefHistory {
            if (!Double.isFinite(initialFactor) || initialFactor <= 0.0 || initialFactor > 1.0
                || returnSteps < 0 || (initialFactor < 1.0 && returnSteps == 0)) {
                throw new IllegalArgumentException("Invalid relief history");
            }
        }

        public double scaleAt(int elapsedEpochs) {
            if (elapsedEpochs < 0) throw new IllegalArgumentException("Negative elapsed epoch");
            if (elapsedEpochs >= returnSteps) return 1.0;
            return initialFactor + (1.0 - initialFactor) * elapsedEpochs / returnSteps;
        }
    }

    public record Settings(int landscapeAge, int sedimentTicks, int meanderTicks, int historyTicks,
                           int densityTicks) {
        public static final int MAPPING_VERSION = 3;

        public Settings {
            if (!validAge(landscapeAge) || !between(sedimentTicks, 50, 200)
                || !between(meanderTicks, 50, 150) || !between(historyTicks, 50, 150)
                || !between(densityTicks, 50, 200)) {
                throw new IllegalArgumentException("Settings outside the v1 lab profile");
            }
        }

        public static Settings defaults() { return new Settings(30, 100, 100, 100, 100); }
        public double sediment() { return sedimentTicks / 100.0; }
        public double meander() { return meanderTicks / 100.0; }
        public double history() { return historyTicks / 100.0; }
        public double density() { return densityTicks / 100.0; }
        public double channelAreaThreshold() { return 400_000.0 / density(); }
        public int terraceAbandonmentSteps() { return Math.max(5, (500 + historyTicks - 1) / historyTicks); }
        public ReliefHistory b85() { return new ReliefHistory(.85, landscapeAge * 2 / 3, true); }
        public ReliefHistory controlA() { return new ReliefHistory(1.0, 0, false); }

        private static boolean between(int value, int lower, int upper) {
            return value >= lower && value <= upper;
        }
    }

    private static boolean validAge(int age) {
        return age == 15 || age == 30 || age == 45 || age == 60;
    }

    public enum EventKind { CAPTURE, CUTOFF }

    public record EventLimits(int shared, int captureSubCap) {
        public EventLimits {
            if (shared < 0 || captureSubCap < 0 || captureSubCap > shared) {
                throw new IllegalArgumentException("Invalid event limits");
            }
        }

        public static EventLimits fromEligibleLength(double blocks, int captureSubCap) {
            if (!Double.isFinite(blocks) || blocks < 0.0 || captureSubCap < 0) {
                throw new IllegalArgumentException("Invalid eligible length");
            }
            long rounded = Math.round(blocks / 3500.0);
            if (rounded > Integer.MAX_VALUE - (long) captureSubCap) {
                throw new IllegalArgumentException("Event budget overflow");
            }
            return new EventLimits((int) rounded + captureSubCap, captureSubCap);
        }
    }

    public record EventReceipt(EpochKey key, long id, EventKind kind, long reachKey,
                               long oldBasin, long newBasin, long oldOutlet, long newOutlet,
                               long formerSpan, long currentSpan) {
        public EventReceipt {
            Objects.requireNonNull(key, "key");
            Objects.requireNonNull(kind, "kind");
            if (key.epoch() == 0 || id < 0 || reachKey < 0 || formerSpan < 0 || currentSpan < 0
                || (kind == EventKind.CAPTURE && (oldBasin < 0 || newBasin < 0 || oldOutlet < 0
                || newOutlet < 0 || oldBasin == newBasin || oldOutlet == newOutlet))) {
                throw new IllegalArgumentException("Invalid committed event");
            }
        }
    }

    /** Commit is serialized in canonical capture then cutoff order. */
    public interface History {
        EventLimits limits();
        int committedCount();
        int committedCaptures();
        int attempts(EventKind kind);
        boolean recordAttempt(EventKind kind);
        boolean commit(EventReceipt event);
        EventReceipt event(int ordinal);
        Span geometry(long spanKey);
    }

    public interface Span {
        int size();
        double x(int vertex);
        double z(int vertex);
        double ground(int vertex);
        double water(int vertex);
    }

    public enum WetKind {
        DRY(0), RIVER(1), LAKE(2), SEA(3), OPEN_BRANCH(4), OXBOW(5), WETLAND(6);

        public final int code;
        WetKind(int code) { this.code = code; }
    }

    public enum Material {
        BASE(0), BED_GRAVEL(1), BEDROCK_GORGE_WALL(2), COLLUVIAL_SLOPE(3), ALLUVIAL_PLAIN(4),
        TERRACE_GRAVEL(5), OXBOW_WETLAND(6), WETLAND_MUD(7), DRY_PALEOCHANNEL(8), TALUS(9);

        public final int code;
        Material(int code) { this.code = code; }
    }

    public enum Valley {
        NONE(0), V_VALLEY(1), CANYON(2), ALLUVIAL_VALLEY(3), INCISED_MEANDER(4);

        public final int code;
        Valley(int code) { this.code = code; }
    }

    public enum Membership {
        ACTIVE(1), BASIN(2), VALLEY(3), DEPOSIT(4), TERRACE(5), RELICT(6), CAPTURE(7), LAKE(8),
        FORMER_COURSE(9), WIND_GAP(10), BEHEADED(11), ELBOW(12), ACCEPTED_PASS(13), CAPTURE_EVENT(14),
        FLOODPLAIN(15), OPEN_BRANCH(16), OXBOW(17), WETLAND(18), DRY_PALEOCHANNEL(19);

        public final int code;
        Membership(int code) { this.code = code; }
    }

    public interface Quantizer {
        int solidTopY(double groundBlocks);
        int waterTopY(double waterBlocks);
    }

    public interface PointQuery {
        void sample(int x, int z, double rawPostFilterGround, PointFacts out);
    }

    /** Per-worker inspection of archived paths and retained raster contributions, independent of material placement. */
    public static final class InspectionQuery implements PointQuery {
        private final FluvialReader reader;
        private final TileSource tiles;
        private final Quantizer quantizer;
        private final FluvialReader.PointDetail detail = new FluvialReader.PointDetail();
        private final PointMembershipIndex.Detail members = detail.memberships();
        private final PointMembershipIndex index;

        public InspectionQuery(StoredForm form, Quantizer quantizer) {
            this(new FluvialReader(form), form.source(), quantizer);
        }

        public InspectionQuery(FluvialReader reader, TileSource tiles, Quantizer quantizer) {
            this.reader = reader;
            this.tiles = tiles;
            this.quantizer = quantizer;
            var facts = reader.adaptiveFacts().landformFacts();
            var history = reader.adaptiveFacts().epochHistory();
            var entries = new java.util.ArrayList<>(facts.entries());
            entries.addAll(CaptureTraceAssembly.localEntries(history, facts));
            entries.addAll(RelictTerraceAssembly.localEntries(history, facts));
            index = new PointMembershipIndex(entries, 1 << 24);
        }

        public double membershipSignedEdge(int at) { return members.edge(at); }
        public double membershipFraction(int at) { return members.fraction(at); }
        public FluvialReader.PointDetail detail() { return detail; }

        @Override
        public void sample(int x, int z, double raw, PointFacts out) {
            reader.samplePoint(x, z, raw, out, detail, quantizer);
            if (!out.owned) return;
            index.collect(x, z, members);
            var sample = detail.materialSample();
            if (sample.lake >= 0) members.insert(Membership.LAKE, sample.lake);
            collectRaster(x, z);
            out.size = 0;
            members.writeTo(out);
        }

        private void collectRaster(int x, int z) {
            var h = reader.header();
            double invSpacing = 1.0 / h.spacing;
            double u = (x - h.originX) * invSpacing, v0 = (z - h.originZ) * invSpacing;
            int iu = (int) Math.floor(u), iv = (int) Math.floor(v0);
            if (iu < 0 || iv < 0 || iu >= h.width || iv >= h.height) return;
            int tx = iu / StoredForm.TILE, tz = iv / StoredForm.TILE;
            var tile = tiles.tile(tx, tz);
            if (tile == null) return;
            int ox = tx * StoredForm.TILE - StoredForm.APRON_LO, oz = tz * StoredForm.TILE - StoredForm.APRON_LO;
            int nx = (int) Math.floor(u + 0.5), nz = (int) Math.floor(v0 + 0.5);
            int flags = tile.flags[(nz - oz) * StoredForm.EDGE + nx - ox];
            if ((flags & StoredForm.OWNED) == 0) return;
            if ((flags & StoredForm.FLOODPLAIN) != 0) {
                members.insert(Membership.FLOODPLAIN, (long) nz * h.width + nx);
            }
            if (detail.depositSource < 0 || tile.landLaid == null) return;
            for (int b = 0; b < 4; b++) {
                int row = (iv - 1 + b - oz) * StoredForm.EDGE + iu - 1 - ox;
                for (int a = 0; a < 4; a++) {
                    if (detail.materialSample().wu[a] * detail.materialSample().wv[b] * tile.landLaid[row + a] > 0) {
                        members.insert(Membership.DEPOSIT, (long) (iv - 1 + b) * h.width + iu - 1 + a);
                    }
                }
            }
        }
    }

    /** The caller owns this reusable result. A producer supplies sorted independent memberships. */
    public static final class PointFacts {
        public boolean owned;
        public double rawGround, ground, alluvium, retainedDeposit, valleyHalfWidth;
        public int solidTopY, bedY, waterY, bankY, valleyFloorY;
        public WetKind wet = WetKind.DRY;
        public Material material = Material.BASE;
        public Valley valley = Valley.NONE;

        private int size;
        private Membership[] kinds = new Membership[8];
        private long[] ids = new long[8];

        public PointFacts() { reset(Double.NaN); }

        public void reset(double rawPostFilterGround) {
            owned = false;
            rawGround = ground = rawPostFilterGround;
            alluvium = retainedDeposit = 0.0;
            valleyHalfWidth = Double.NaN;
            solidTopY = bedY = waterY = bankY = valleyFloorY = NO_Y;
            wet = WetKind.DRY;
            material = Material.BASE;
            valley = Valley.NONE;
            size = 0;
        }

        public double erosionDepth() { return Math.max(0.0, rawGround - ground); }
        public int count() { return size; }
        public Membership kind(int at) { return kinds[Objects.checkIndex(at, size)]; }
        public long id(int at) { return ids[Objects.checkIndex(at, size)]; }

        public void add(Membership kind, long id) {
            Objects.requireNonNull(kind, "membership");
            if (id < 0 || (size > 0 && (kinds[size - 1].code > kind.code
                || (kinds[size - 1] == kind && ids[size - 1] >= id)))) {
                throw new IllegalArgumentException("Membership keys must be unique and sorted");
            }
            if (size == ids.length) {
                kinds = Arrays.copyOf(kinds, Math.multiplyExact(size, 2));
                ids = Arrays.copyOf(ids, kinds.length);
            }
            kinds[size] = kind;
            ids[size++] = id;
        }
    }
}
