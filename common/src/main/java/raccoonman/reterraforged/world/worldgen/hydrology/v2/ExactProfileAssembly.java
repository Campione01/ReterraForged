package raccoonman.reterraforged.world.worldgen.hydrology.v2;

import java.util.Arrays;
import java.util.List;

import raccoonman.reterraforged.world.worldgen.hydrology.v2.Round6Contracts.Quantizer;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.Round6Contracts.WetKind;

import static raccoonman.reterraforged.world.worldgen.hydrology.v2.Round6Contracts.NO_Y;

/** Surveys native active sections and certifies placement changes against their actual dry banks. */
final class ExactProfileAssembly {
    private ExactProfileAssembly() {}

    // Every emitted column is a channel. Keep the measured water in place of the constant kind;
    // both baselines already travel in the six-int replay row.
    record Column(int x, int z, int baselineSolidTopY, int baselineWaterTopY, int solidTopY, int waterTopY,
                  int geometrySource, BlockFacts.Section section, int station, ValleyExtent valley) {
        WetKind wet() { return WetKind.RIVER; }
        boolean placementOverride() { return solidTopY != baselineSolidTopY || waterTopY != baselineWaterTopY; }
    }

    record Result(Active columns, int surveyedColumns, int certifiedTrees, int refusedTrees) {}

    /** Stream order is the stable tie-breaker. A signed key and a permutation give the
     * assembly its original z,x order without retaining per-column Java objects. */
    static final class Active extends java.util.AbstractList<Column> implements java.util.RandomAccess, AutoCloseable {
        private final BlockCompositionAssembly.Lease lease;
        private final boolean authority;
        private Stations stations;
        private long[] keys;
        private int[] order, ids, solid, water, baseSolid, baseWater, next;
        private int size;
        private long bytes;

        Active() {
            lease = BlockCompositionAssembly.Lease.none();
            authority = false;
        }

        Active(Survey survey) {
            lease = survey.lease;
            authority = survey.authority;
            stations = survey.stations;
            int n = survey.surveyed;
            bytes = 144 + BlockCompositionAssembly.Lease.array(8L * n) + 6 * BlockCompositionAssembly.Lease.array(4L * n);
            lease.reserveRequired("profile-columns", bytes);
            try {
                keys = new long[n];
                order = new int[n];
                ids = new int[n];
                solid = new int[n];
                water = new int[n];
                baseSolid = new int[n];
                baseWater = new int[n];
                lease.allocated("profile-columns", bytes);
            } catch (RuntimeException | Error failure) {
                lease.releaseReserved("profile-columns", bytes);
                throw failure;
            }
        }

        void append(int x, int z, int station, int before, int level, int bed, int top) {
            int i = size++;
            keys[i] = BlockWindow.key(x, z);
            order[i] = i;
            ids[i] = station;
            solid[i] = bed;
            water[i] = top;
            baseSolid[i] = before;
            baseWater[i] = level;
        }

        void sortKeys(SolveControl control) {
            if (size < 2) return;
            int width = size < 2048 ? 8 : 11;
            int bins = 1 << width;
            long scratch = BlockCompositionAssembly.Lease.array(4L * size) + BlockCompositionAssembly.Lease.array(4L * bins);
            lease.reserveRequired("profile-sort", scratch);
            int[] next, counts;
            try {
                next = new int[size];
                counts = new int[bins];
                lease.allocated("profile-sort", scratch);
            } catch (RuntimeException | Error failure) {
                lease.releaseReserved("profile-sort", scratch);
                throw failure;
            }
            try {
                // Both widths use an even number of stable passes, so the result lands
                // in order. Keep the scratch permutation local even on cancellation.
                int[] from = order;
                for (int shift = 0; shift < Long.SIZE; shift += width) {
                    Arrays.fill(counts, 0);
                    for (int i = 0; i < size; i++) {
                        if ((i & 65535) == 0) control.check();
                        counts[bin(from[i], shift, bins)]++;
                    }
                    int sum = 0;
                    for (int i = 0; i < bins; i++) {
                        int length = counts[i];
                        counts[i] = sum;
                        sum += length;
                    }
                    for (int i = 0; i < size; i++) {
                        if ((i & 65535) == 0) control.check();
                        int row = from[i];
                        next[counts[bin(row, shift, bins)]++] = row;
                    }
                    int[] swap = next;
                    next = from;
                    from = swap;
                }
            } finally {
                lease.retire("profile-sort", scratch);
            }
        }

        private int bin(int row, int shift, int bins) {
            return (int) ((keys[row] ^ Long.MIN_VALUE) >>> shift) & (bins - 1);
        }

        @Override public int size() { return size; }
        long bytes() { return bytes; }
        long retainedBytes() { return stations == null ? 0 : Math.addExact(stations.bytes(), bytes); }
        long key(int index) { return keys[order[index]]; }

        int search(long key) {
            int lo = 0, hi = size - 1;
            while (lo <= hi) {
                int mid = (lo + hi) >>> 1;
                long found = key(mid);
                if (key < found) hi = mid - 1;
                else if (key > found) lo = mid + 1;
                else return mid;
            }
            return -1;
        }

        boolean containsKey(long key) { return search(key) >= 0; }

        /** The first row from this one on whose key is not below the given one. */
        int from(int index, long key) {
            int lo = index, hi = index;
            for (int step = 1; hi < size && key(hi) < key; step <<= 1) {
                lo = hi + 1;
                hi = step < size - lo ? lo + step : size;
            }
            while (lo < hi) {
                int mid = (lo + hi) >>> 1;
                if (key(mid) < key) lo = mid + 1;
                else hi = mid;
            }
            return lo;
        }

        /** Whether every block() has a section. */
        boolean sectioned() { return size == 0 || authority; }

        private int rawIndex(long key) {
            int index = search(key);
            return index < 0 ? -1 : order[index];
        }

        boolean overridesPlacement(int index) {
            int i = order[index];
            return solid[i] != baseSolid[i] || water[i] != baseWater[i];
        }

        private void linkStations(SolveControl control) {
            if (next != null) return;
            long charge = BlockCompositionAssembly.Lease.array(4L * size);
            long total = Math.addExact(bytes, charge);
            lease.reserveRequired("profile-columns", charge);
            int[] links;
            try {
                links = new int[size];
                lease.allocated("profile-columns", charge);
            } catch (RuntimeException | Error failure) {
                lease.releaseReserved("profile-columns", charge);
                throw failure;
            }
            next = links;
            bytes = total;
            for (int i = 0; i < stations.size; i++) stations.set(i, RANK, -1);
            for (int i = size - 1; i >= 0; i--) {
                if ((i & 8191) == 0) control.check();
                int s = stations.slot(ids[order[i]]);
                next[i] = stations.get(s, RANK);
                stations.set(s, RANK, i);
            }
        }

        private BlockFacts.Section section(int s) {
            int bank = stations.get(s, BANK);
            if (!authority && bank == NO_Y) return null;
            return new BlockFacts.Section(bank, authority ? stations.get(s, FLOOR) : bank,
                stations.value(s, LEFT), stations.value(s, RIGHT));
        }

        /** The solidTopY of block(). */
        int solidTop(int index) { return solid[order[index]]; }

        BlockFacts.Column block(int index) {
            int i = order[index], s = stations.slot(ids[i]);
            return new BlockFacts.Column(BlockWindow.x(keys[i]), BlockWindow.z(keys[i]), solid[i], water[i], WetKind.RIVER,
                Round6Contracts.Material.BASE, 0, Round6Contracts.NO_KEY, false, stations.get(s, SEGMENT), section(s),
                List.of(), solid[i] == baseSolid[i] && water[i] == baseWater[i]);
        }

        @Override public Column get(int index) {
            int i = order[java.util.Objects.checkIndex(index, size)];
            int s = stations.slot(ids[i]);
            var valley = stations.has(s, VALLEY) ? new ValleyExtent(stations.value(s, VALLEY_LEFT), stations.value(s, VALLEY_RIGHT)) : null;
            return new Column(BlockWindow.x(keys[i]), BlockWindow.z(keys[i]), baseSolid[i], baseWater[i], solid[i], water[i],
                stations.get(s, SEGMENT), section(s), ids[i], valley);
        }

        @Override public void close() {
            if (stations == null) return;
            stations.close();
            stations = null;
            keys = null;
            order = ids = solid = water = baseSolid = baseWater = next = null;
            lease.retire("profile-columns", bytes);
            bytes = 0;
        }
    }

    record FrontierColumn(int solidTopY, int waterTopY, WetKind wet) {}

    @FunctionalInterface
    interface FrontierReader {
        FrontierColumn at(long key);
    }

    static final int[] DX = {0, -1, 1, 0};
    static final int[] DZ = {-1, 0, 0, 1};

    static Result compile(StoredForm form, AdaptiveLakeShore.OwnedBase base, Quantizer quantizer, SolveControl control) {
        if (base == null || quantizer == null || form.landformFacts().activePieces().isEmpty()) {
            if (base instanceof PublicationSurvey source) source.stage("COMPOSE");
            return new Result(new Active(), 0, 0, 0);
        }
        try (var reader = FluvialReader.open(form, BlockCompositionAssembly.Lease.of(base));
             var survey = new Survey(form, base, quantizer, control, reader)) {
            var publication = survey.publication;
            if (publication != null) {
                publication.stage("PLAN");
                survey.candidates((q, x, z) -> publication.request(x, z));
                control.check();
                publication.prepare();
                publication.stage("MEASURE");
            }
            int certified;
            Active result = null;
            try {
                survey.measureColumns();
                if (publication != null) publication.stage("RESOLVE");
                certified = survey.resolve();
                boolean any = survey.authority ? survey.measureSections() : certified != 0;
                if (publication != null) publication.stage("REPLAY");
                if (any) {
                    if (survey.output == null) {
                        survey.output = result = new Active(survey);
                        survey.replay(result, false);
                        result.sortKeys(control);
                    } else {
                        result = survey.output;
                        survey.emitChecked(result);
                    }
                }
            } finally {
                survey.releaseReplay();
            }
            if (publication != null) publication.stage("COMPOSE");
            survey.transferred = result != null;
            return new Result(result == null ? new Active() : result, survey.surveyed, certified, survey.refused);
        }
    }

    /** Rechecks both banks of every station touched by a registered, finalized open-branch mouth. */
    static boolean reconcileMouthSections(StoredForm form, Active active, BlockCompositionAssembly.Rows rows,
                                          BlockCompositionAssembly.Ordered mouths, FrontierReader finalReader, SolveControl control) {
        if (!form.header.read.c4Hydraulics) return true;
        try (var affected = new BlockCompositionAssembly.Ordered(active.lease, "mouth-stations")) {
            for (int i = mouths.first(); i >= 0; i = mouths.next(i)) {
                long key = mouths.key(i);
                int x = BlockWindow.x(key), z = BlockWindow.z(key);
                var mouth = rows.get(key);
                if (mouth == null || mouth.wet() != WetKind.OPEN_BRANCH) return false;
                for (int side = 0; side < 4; side++) {
                    int at = active.search(BlockWindow.key(x + DX[side], z + DZ[side]));
                    if (at < 0) continue;
                    int raw = active.order[at];
                    if (active.water[raw] != mouth.waterTopY()) return false;
                    affected.put(active.ids[raw], 1);
                }
            }
            if (affected.size() == 0) return true;
            active.linkStations(control);
            var table = active.stations;
            for (int i = affected.first(); i >= 0; i = affected.next(i)) {
                control.check();
                int slot = table.slot((int) affected.key(i));
                int head = table.get(slot, RANK);
                var axis = Axis.at(form.vectors, table.get(slot, SEGMENT));
                var frontier = new ActiveBankFrontier.SectionSurvey();
                int floor = Integer.MAX_VALUE;
                for (int at = head; at >= 0; at = active.next[at]) {
                    int raw = active.order[at];
                    long key = active.keys[raw];
                    int cx = BlockWindow.x(key), cz = BlockWindow.z(key);
                    var resolved = rows.get(key);
                    if (resolved == null || resolved.wet() != WetKind.RIVER || resolved.waterTopY() != active.water[raw]
                            || resolved.solidTopY() != active.solid[raw]) return false;
                    floor = Math.min(floor, resolved.solidTopY());
                    frontier.observe(axis.offset(cx, cz));
                    for (int side = 0; side < 4; side++) {
                        int x = cx + DX[side], z = cz + DZ[side];
                        long neighborKey = BlockWindow.key(x, z);
                        var neighbor = finalReader.at(neighborKey);
                        if (neighbor == null || neighbor.solidTopY() == NO_Y) return false;
                        if (neighbor.wet() == WetKind.DRY) frontier.dry(neighbor.solidTopY(), axis.offset(x, z));
                        if (neighbor.wet() == WetKind.OPEN_BRANCH) {
                            if (!mouths.contains(neighborKey) || neighbor.waterTopY() != active.water[raw]) return false;
                            frontier.observe(axis.offset(x, z));
                        }
                    }
                }
                for (int at = head; at >= 0; at = active.next[at]) {
                    int raw = active.order[at];
                    if (!ActiveBankFrontier.containsWater(active.solid[raw], active.water[raw], frontier.bank())) return false;
                }
                if (table.has(slot, VALLEY)) {
                    frontier.observe(table.value(slot, VALLEY_LEFT));
                    frontier.observe(-table.value(slot, VALLEY_RIGHT));
                }
                // The solve is complete. Its pin, target and centre scratch hold proposals
                // until every affected station passes, so rejection changes no output.
                var section = frontier.section(floor);
                table.set(slot, PIN, section.bankY());
                table.set(slot, TARGET, section.valleyFloorY());
                table.put(slot, PARAM, section.leftExtent());
                table.put(slot, DISTANCE, section.rightExtent());
            }
            for (int i = affected.first(); i >= 0; i = affected.next(i)) {
                int slot = table.slot((int) affected.key(i));
                table.set(slot, BANK, table.get(slot, PIN));
                table.set(slot, FLOOR, table.get(slot, TARGET));
                table.put(slot, LEFT, table.value(slot, PARAM));
                table.put(slot, RIGHT, table.value(slot, DISTANCE));
            }
            return true;
        }
    }

    private record ValleyExtent(double left, double right) {}

    record Axis(double x, double z, double dx, double dz, double length) {
        static Axis at(ChannelVectors vectors, int segment) {
            double x = vectors.x[segment], z = vectors.z[segment];
            double dx = vectors.x[segment + 1] - x, dz = vectors.z[segment + 1] - z;
            return new Axis(x, z, dx, dz, Math.hypot(dx, dz));
        }

        double offset(int columnX, int columnZ) {
            return ((columnZ - z) * dx - (columnX - x) * dz) / length;
        }

        double nx() { return -dz / length; }
        double nz() { return dx / length; }
    }

    @FunctionalInterface
    private interface Candidate {
        void visit(int segment, int x, int z);
    }

    @FunctionalInterface
    private interface WetColumn {
        void visit(int segment, int x, int z, BlockSample sample);
    }

    /** A station belongs to exactly one segment. Keep its id and the five other placement inputs. */
    private static final class ReplayPage {
        static final int STRIDE = 6;
        static final int ROWS = 1024;
        static final int INTS = ROWS * STRIDE;
        // No resizable directory or payload copies. Include both object headers, links and alignment.
        static final long PAYLOAD = INTS * (long) Integer.BYTES;
        static final long BYTES = PAYLOAD + 512;
        final int[] data = new int[INTS];
        int used;
        ReplayPage next;
    }

    static long replayBytes(long columns) {
        return Math.multiplyExact(Math.ceilDiv(columns, ReplayPage.ROWS), ReplayPage.BYTES);
    }

    private static final int STREAM = 0, SEGMENT = 1, LOWEST = 2, ENVELOPE = 3, CUT = 4, FLOOR = 5,
        HIGH_WATER = 6, X = 7, Z = 8, TARGET = 9, PIN = 10, RECEIVER = 11, WATER = 12, BED = 13,
        FLAGS = 14, BANK = 15, RANK = 16, ORDER = 17;
    private static final int REJECT = 1, INVALID = 2, SECTION = 4, VALLEY = 8;
    private static final int PARAM = 0, DISTANCE = 1, LEFT = 2, RIGHT = 3, VALLEY_LEFT = 4, VALLEY_RIGHT = 5;

    /** Zero means an empty original station. Compact slots are assigned on first wet contact,
     * never used as the station id, receiver distance or tree visitation order. */
    static final class Stations implements AutoCloseable {
        private static final int SHIFT = 11, ROWS = 1 << SHIFT, MASK = ROWS - 1;
        private record Page(int[] fields, double[] values, long[] downstream) {}
        private final BlockCompositionAssembly.Lease lease;
        private final int[] slots;
        private final Page[] pages;
        private int size;
        private long held;

        Stations(int h, BlockCompositionAssembly.Lease lease) {
            this.lease = lease;
            int count = Math.ceilDiv(h, ROWS);
            held = bytes(h, 0);
            lease.reserveRequired("stations", held);
            try {
                slots = new int[h];
                pages = new Page[count];
                lease.allocated("stations", held);
            } catch (RuntimeException | Error failure) {
                lease.releaseReserved("stations", held);
                throw failure;
            }
        }

        static long bytes(int h, int used) {
            if (used < 0 || used > h) throw new IllegalArgumentException("Invalid station occupancy");
            int count = Math.ceilDiv(h, ROWS), allocated = Math.ceilDiv(used, ROWS);
            long directory = 128 + BlockCompositionAssembly.Lease.array(4L * h) + BlockCompositionAssembly.Lease.array(8L * count);
            if (allocated == 0) return directory;
            long whole = Math.multiplyExact((long) allocated - 1, pageBytes(ROWS));
            int last = Math.min(ROWS, h - (allocated - 1) * ROWS);
            return Math.addExact(directory, Math.addExact(whole, pageBytes(last)));
        }

        private static long pageBytes(int rows) {
            return 48L + BlockCompositionAssembly.Lease.array(72L * rows) + BlockCompositionAssembly.Lease.array(48L * rows)
                + BlockCompositionAssembly.Lease.array(8L * rows);
        }

        long bytes() { return held; }
        @Override public void close() { lease.retire("stations", held); }

        int slot(int id) { return slots[id] - 1; }

        int intern(int id, int stream, int segment) {
            int slot = slot(id);
            if (slot >= 0) return slot;
            slot = size++;
            if ((slot & MASK) == 0) {
                int n = Math.min(ROWS, slots.length - slot);
                long bytes = pageBytes(n);
                lease.reserveRequired("stations", bytes);
                pages[slot >>> SHIFT] = new Page(new int[18 * n], new double[6 * n], new long[n]);
                held = Math.addExact(held, bytes);
                lease.allocated("stations", bytes);
            }
            slots[id] = slot + 1;
            set(slot, STREAM, stream);
            set(slot, SEGMENT, segment);
            set(slot, LOWEST, NO_Y);
            set(slot, ENVELOPE, Integer.MAX_VALUE);
            set(slot, CUT, NO_Y);
            set(slot, FLOOR, Integer.MAX_VALUE);
            set(slot, HIGH_WATER, NO_Y);
            set(slot, TARGET, Integer.MAX_VALUE);
            set(slot, PIN, NO_Y);
            set(slot, RECEIVER, -1);
            set(slot, WATER, NO_Y);
            set(slot, BED, NO_Y);
            set(slot, BANK, NO_Y);
            set(slot, RANK, -1);
            put(slot, DISTANCE, Double.POSITIVE_INFINITY);
            return slot;
        }

        int get(int s, int field) { return pages[s >>> SHIFT].fields[18 * (s & MASK) + field]; }
        void set(int s, int field, int value) { pages[s >>> SHIFT].fields[18 * (s & MASK) + field] = value; }
        double value(int s, int field) { return pages[s >>> SHIFT].values[6 * (s & MASK) + field]; }
        void put(int s, int field, double value) { pages[s >>> SHIFT].values[6 * (s & MASK) + field] = value; }
        void mark(int s, int flag) { set(s, FLAGS, get(s, FLAGS) | flag); }
        boolean has(int s, int flag) { return (get(s, FLAGS) & flag) != 0; }

        void observe(int s, double offset) {
            put(s, LEFT, Math.max(value(s, LEFT), offset));
            put(s, RIGHT, Math.max(value(s, RIGHT), -offset));
        }

        void pin(int s, int level) {
            if (level == NO_Y) {
                mark(s, REJECT);
                return;
            }
            if (get(s, PIN) != NO_Y && get(s, PIN) != level) mark(s, REJECT);
            set(s, PIN, level);
        }

        void contact(int s, int delta) {
            if (delta > 0 && delta < Long.SIZE) pages[s >>> SHIFT].downstream[s & MASK] |= 1L << delta;
        }

        void joined(int s) { pages[s >>> SHIFT].downstream[s & MASK] |= 1L; }

        boolean connects(int s, int delta, boolean sameStream) {
            long bits = pages[s >>> SHIFT].downstream[s & MASK];
            return sameStream ? delta > 0 && delta < Long.SIZE && (bits & (1L << delta)) != 0 : (bits & 1L) != 0;
        }

        int floor(int s) {
            if (has(s, REJECT)) return NO_Y;
            int floor = get(s, FLOOR), water = get(s, WATER), bank = get(s, BANK), pin = get(s, PIN);
            if (water != NO_Y) return Math.min(floor, Math.min(water - 1, get(s, BED)));
            return !has(s, INVALID) && (bank == NO_Y || get(s, HIGH_WATER) < bank)
                    && (pin == NO_Y || pin == get(s, TARGET) && pin == get(s, HIGH_WATER)) ? floor : NO_Y;
        }
    }

    /** Public vectors need not put receiving streams first. Each cardinal observation in
     * that case stores one pair until the actual nonempty receiving station is known. */
    private static final class Contacts {
        static final int PAIRS = 4096;
        final long[] pairs = new long[PAIRS];
        int size;
        Contacts next;
        static long bytes() { return 48 + BlockCompositionAssembly.Lease.array(8L * PAIRS); }
    }

    // Conditional bound, only when these counts have been established. The deferred
    // contacts are retired before the largest whole-tree solve.
    static long stationBytes(int v, int streams, int h, int used, int tree, long deferred) {
        long contacts = Math.multiplyExact(Math.ceilDiv(deferred, Contacts.PAIRS), Contacts.bytes());
        long solve = tree == 0 ? 0 : ExactChannelProfile.Workspace.bytes(tree);
        return Math.addExact(Math.addExact(Survey.indexBytes(v, streams), Stations.bytes(h, used)), Math.max(contacts, solve));
    }

    /** A candidate is visited again as the bank or bed of several adjacent candidates.
     * During MEASURE all reads share one immutable form and the same point-detail mode.
     * Keep only the fields used by visitWet, measure and registered. */
    static final class MeasuredColumns {
        private static final int N = 64 * 64;
        static final long BYTES = 128L + 5 * BlockCompositionAssembly.Lease.array(8L * N)
            + 3 * BlockCompositionAssembly.Lease.array(4L * N) + 2 * BlockCompositionAssembly.Lease.array(N);
        private final long[] keys = new long[N];
        private final double[] pending = new double[N];
        private final double[] height = new double[N], water = new double[N], parameter = new double[N];
        private final int[] segment = new int[N], stream = new int[N], lake = new int[N];
        private final byte[] landform = new byte[N], valid = new byte[N];
        private long hits;

        private static int slot(int x, int z) { return (z & 63) * 64 + (x & 63); }

        boolean get(int x, int z, BlockSample out, PublicationSurvey.Probe probe) {
            int i = slot(x, z);
            if (valid[i] == 0 || keys[i] != BlockWindow.key(x, z)) return false;
            hits++;
            probe.pending = pending[i];
            out.owned = true;
            out.height = height[i];
            out.water = water[i];
            out.geometryParameter = parameter[i];
            out.geometrySegment = segment[i];
            out.stream = stream[i];
            out.lake = lake[i];
            out.landform = landform[i];
            return true;
        }

        void save(int x, int z, BlockSample sample, PublicationSurvey.Probe probe) {
            int i = slot(x, z);
            pending[i] = probe.pending;
            keys[i] = BlockWindow.key(x, z);
            height[i] = sample.height;
            water[i] = sample.water;
            parameter[i] = sample.geometryParameter;
            segment[i] = sample.geometrySegment;
            stream[i] = sample.stream;
            lake[i] = sample.lake;
            landform[i] = sample.landform;
            valid[i] = 1;
        }
    }

    private static final class Survey implements AutoCloseable, SampleAhead.Walk {
        final ChannelVectors vectors;
        final FluvialReader reader;
        final AdaptiveLakeShore.OwnedBase base;
        final PublicationSurvey publication;
        final Quantizer quantizer;
        final SolveControl control;
        final boolean authority;
        final BlockSample wet = new BlockSample();
        final BlockSample neighbor = new BlockSample();
        final BlockSample contact = new BlockSample();
        final int[] offsets, counts, streamFirst, roots, joins, treeEnds, pieceOffsets;
        final Stations stations;
        final BlockCompositionAssembly.Geometry geometry;
        final BlockCompositionAssembly.Lease lease;
        private Contacts contacts;
        private PublicationContacts gate;
        private Active output;
        private boolean transferred;
        private long contactBytes;
        final List<LandformFacts.ActivePiece> pieces;
        final List<LandformFacts.ValleyRun> valleys;
        private PointMembershipIndex.Valleys valleyLease;
        private ReplayPage head, tail;
        private boolean denied, replayReserved;
        private Batch batch;
        Axis axis;
        int surveyed, refused;

        Survey(StoredForm form, AdaptiveLakeShore.OwnedBase base, Quantizer quantizer, SolveControl control,
               FluvialReader reader) {
            vectors = form.vectors;
            this.reader = reader;
            authority = form.header.read.c4Hydraulics;
            this.base = base;
            publication = base instanceof PublicationSurvey source ? source : null;
            this.quantizer = quantizer;
            this.control = control;
            wet.pointDetail = true;
            neighbor.pointDetail = true;
            var facts = form.landformFacts();
            pieces = facts.activePieces();
            lease = BlockCompositionAssembly.Lease.of(base);
            long bytes = indexBytes(vectors.x.length, vectors.streamCount);
            lease.reserveRequired("profile-index", bytes);
            boolean allocated = false;
            try {
                pieceOffsets = new int[Math.addExact(vectors.x.length, 1)];
                offsets = new int[vectors.x.length];
                counts = new int[vectors.x.length];
                streamFirst = new int[Math.addExact(vectors.streamCount, 1)];
                treeEnds = new int[vectors.streamCount];
                joins = new int[vectors.streamCount];
                roots = new int[vectors.streamCount];
                lease.allocated("profile-index", bytes);
                allocated = true;

                int next = 0;
                for (int q = 0; q < vectors.x.length; q++) {
                    pieceOffsets[q] = next;
                    while (next < pieces.size() && pieces.get(next).segment() == q) next++;
                }
                pieceOffsets[vectors.x.length] = next;
                valleys = authority ? facts.valleys() : List.of();
                valleyLease = PointMembershipIndex.valleys(form, lease);
                int size = indexStations();
                geometry = new BlockCompositionAssembly.Geometry(vectors.x.length, vectors.streamCount, size);
                lease.outputCounts(geometry);
                stations = new Stations(size, lease);
            } catch (RuntimeException | Error failure) {
                if (valleyLease != null) valleyLease.close();
                if (allocated) lease.retire("profile-index", bytes);
                else lease.releaseReserved("profile-index", bytes);
                throw failure;
            }
        }

        private int indexStations() {
            Arrays.fill(joins, -2);
            int size = 0;
            for (int stream = 0; stream < vectors.streamCount; stream++) {
                streamFirst[stream] = size;
                for (int q = vectors.start[stream]; q + 1 < vectors.start[stream + 1]; q++) {
                    if (pieceCount(q) == 0) continue;
                    double length = Math.hypot((double) vectors.x[q + 1] - vectors.x[q], (double) vectors.z[q + 1] - vectors.z[q]);
                    offsets[q] = size;
                    counts[q] = Math.max(1, (int) Math.ceil(length));
                    size = Math.addExact(size, counts[q]);
                }
                streamFirst[stream + 1] = size;
                int receiver = vectors.receiving[stream];
                roots[stream] = receiver < 0 ? stream : roots[receiver];
            }
            return size;
        }

        static long indexBytes(int vertices, int streams) {
            return 2 * BlockCompositionAssembly.Lease.array(4L * vertices) + BlockCompositionAssembly.Lease.array(4L * vertices + 4)
                + 3 * BlockCompositionAssembly.Lease.array(4L * streams) + BlockCompositionAssembly.Lease.array(4L * streams + 4);
        }

        @Override public void close() {
            releaseContacts();
            if (!transferred) {
                if (output != null) output.close();
                else stations.close();
            }
            if (valleyLease != null) valleyLease.close();
            lease.retire("profile-index", indexBytes(vectors.x.length, vectors.streamCount));
        }

        long bytes() {
            long index = Math.addExact(indexBytes(vectors.x.length, vectors.streamCount), valleyLease == null ? 0 : valleyLease.bytes());
            return Math.addExact(Math.addExact(index, stations.bytes()), contactBytes);
        }

        int station(int segment, double parameter) {
            return offsets[segment] + Math.min(counts[segment] - 1, (int) (parameter * counts[segment]));
        }

        private int pieceCount(int segment) {
            return pieceOffsets[segment + 1] - pieceOffsets[segment];
        }

        private LandformFacts.ActivePiece pieceAt(int segment, double parameter) {
            for (int i = pieceOffsets[segment + 1] - 1; i >= pieceOffsets[segment]; i--) {
                var piece = pieces.get(i);
                if (parameter >= piece.from()) return parameter <= piece.to() ? piece : null;
            }
            return null;
        }

        private MeasuredColumns measurements;
        private SampleAhead ahead;
        /** The queued candidate that the walk visits now. */
        private int candidate;
        private final PublicationSurvey.Probe probe = new PublicationSurvey.Probe();

        void measureColumns() {
            if (publication == null || !publication.hybrid()) {
                walk(this::measure);
                return;
            }
            String part = "profile-measure";
            lease.reserveRequired(part, MeasuredColumns.BYTES);
            try {
                measurements = new MeasuredColumns();
                lease.allocated(part, MeasuredColumns.BYTES);
            } catch (RuntimeException | Error failure) {
                lease.releaseReserved(part, MeasuredColumns.BYTES);
                throw failure;
            }
            try {
                ahead = SampleAhead.open(publication, this, control);
                walk(this::measure);
                if (Boolean.getBoolean("rtf.fluvial.publicationMetrics")) {
                    System.err.println("RTF_MEASURE reused=" + measurements.hits);
                }
            } finally {
                if (ahead != null) ahead.close();
                ahead = null;
                measurements = null;
                lease.retire(part, MeasuredColumns.BYTES);
            }
        }

        private static final int NOT_QUEUED = -1;

        /** The point names the column within the visited candidate: zero for itself, then its contacts. */
        boolean read(int x, int z, BlockSample out, int point) {
            boolean cacheable = measurements != null && out != contact;
            if (cacheable && measurements.get(x, z, out, probe)) {
                // A packet sampled ahead has checked for all its reads from the window, a few milliseconds at most.
                if (ahead == null || ahead.withdrawn()) control.check();
                if (out == neighbor && Double.isFinite(probe.pending)) publication.consumeCandidate(x, z, probe.pending);
                return true;
            }
            probe.pending = Double.NaN;
            double raw = out == wet && publication != null && publication.hybrid()
                ? publication.candidateHeight(x, z, probe) : base.height(x, z);
            if (!Double.isFinite(raw)) return false;
            boolean valid = ahead != null && point != NOT_QUEUED && ahead.holds(candidate, point, raw) ? ahead.take(candidate, point, out)
                : sample(x, z, raw, out);
            if (valid && cacheable) measurements.save(x, z, out, probe);
            return valid;
        }

        @Override public boolean sample(int x, int z, double raw, BlockSample out) {
            if (authority) reader.sampleWithoutBlockOverrides(x, z, raw, out);
            else reader.sample(x, z, raw, out);
            return out.owned && (!authority || Double.isFinite(out.height));
        }

        @Override public boolean wet(int q, BlockSample sample) {
            return sample.landform == BlockSample.CHANNEL && sample.geometrySegment == q && Double.isFinite(sample.water)
                && (!authority || pieceAt(q, sample.geometryParameter) != null);
        }

        void walk(WetColumn consumer) {
            if (publication != null && publication.batchProfiles()) {
                if (batch == null) batch = new Batch();
                batch.consumer = consumer;
                candidates(batch);
                batch.flush();
                batch.consumer = null;
            } else if (ahead != null) {
                candidates((q, x, z) -> {
                    if (ahead.add(q, x, z)) visitQueued(consumer);
                });
                visitQueued(consumer);
            } else candidates((q, x, z) -> visitWet(consumer, q, x, z));
        }

        private void visitQueued(WetColumn consumer) {
            control.check();
            ahead.fill();
            for (int i = 0; i < ahead.count(); i++) {
                int q = ahead.segment(i);
                if (i == 0 || q != ahead.segment(i - 1)) axis = Axis.at(vectors, q);
                candidate = i;
                visitWet(consumer, q, ahead.x(i), ahead.z(i));
            }
            ahead.clear();
        }

        private void visitWet(WetColumn consumer, int q, int x, int z) {
            if (!read(x, z, wet, 0)) return;
            if (wet(q, wet)) {
                if (Double.isFinite(probe.pending)) publication.consumeCandidate(x, z, probe.pending);
                consumer.visit(q, x, z, wet);
            }
        }

        /** Only the pure tile work can run out of order. A packet may cross segment boundaries,
         * so restore each axis before consuming its first coordinate in the original q,z,x order. */
        private final class Batch implements Candidate, Runnable {
            final int[] segment = new int[PublicationSurvey.PROFILE_BATCH];
            final int[] coordinates = new int[2 * PublicationSurvey.PROFILE_BATCH];
            int count;
            WetColumn consumer;

            @Override public void visit(int q, int x, int z) {
                segment[count] = q;
                coordinates[2 * count] = x;
                coordinates[2 * count + 1] = z;
                if (++count == segment.length) flush();
            }

            void flush() {
                if (count == 0) return;
                control.check();
                publication.materialBatch(coordinates, 2 * count, this);
                count = 0;
            }

            @Override public void run() {
                for (int i = 0; i < count; i++) {
                    int q = segment[i];
                    if (i == 0 || q != segment[i - 1]) axis = Axis.at(vectors, q);
                    visitWet(consumer, q, coordinates[2 * i], coordinates[2 * i + 1]);
                }
            }
        }

        void candidates(Candidate consumer) {
            int scanned = 0;
            for (int q = 0; q + 1 < vectors.x.length; q++) {
                if (counts[q] == 0) continue;
                control.check();
                double ax = vectors.x[q], az = vectors.z[q], bx = vectors.x[q + 1], bz = vectors.z[q + 1];
                double dx = bx - ax, dz = bz - az, length = dx * dx + dz * dz;
                if (!(length > 0)) continue;
                axis = Axis.at(vectors, q);
                double radius = Math.max(reader.header().read.minHalfWidth, 0.5 * Math.max(vectors.width[q], vectors.width[q + 1]));
                int x0 = (int) Math.floor(Math.min(ax, bx) - radius), x1 = (int) Math.ceil(Math.max(ax, bx) + radius);
                int z0 = (int) Math.floor(Math.min(az, bz) - radius), z1 = (int) Math.ceil(Math.max(az, bz) + radius);
                for (int z = z0; z <= z1; z++) {
                    for (int x = x0; x <= x1; x++) {
                        if (publication != null && (++scanned & 4095) == 0) control.check();
                        double t = ChannelNetwork.clamp01(((x - ax) * dx + (z - az) * dz) / length);
                        double px = x - ax - t * dx, pz = z - az - t * dz;
                        if (px * px + pz * pz > radius * radius) continue;
                        consumer.visit(q, x, z);
                    }
                }
            }
        }

        int lowest(int q, BlockSample sample) {
            double depth = vectors.depth[q] + sample.geometryParameter * (vectors.depth[q + 1] - vectors.depth[q]);
            return Math.min(quantizer.solidTopY(sample.height), quantizer.solidTopY(sample.water - depth));
        }

        void measure(int q, int x, int z, BlockSample sample) {
            surveyed++;
            int station = station(q, sample.geometryParameter);
            int s = stations.intern(station, sample.stream, q);
            int before = quantizer.solidTopY(sample.height), water = quantizer.waterTopY(sample.water);
            if (before == NO_Y || water == NO_Y) {
                if (publication != null && !denied) remember(station, x, z, before, water, NO_Y);
                stations.mark(s, REJECT);
                return;
            }
            int lowest = lowest(q, sample);
            if (publication != null && !denied) remember(station, x, z, before, water, lowest);
            stations.set(s, CUT, Math.max(stations.get(s, CUT), lowest));
            stations.set(s, FLOOR, Math.min(stations.get(s, FLOOR), before));
            stations.set(s, HIGH_WATER, Math.max(stations.get(s, HIGH_WATER), water));
            if (before >= water) stations.mark(s, INVALID);
            if (authority) stations.observe(s, axis.offset(x, z));
            double t = sample.geometryParameter;
            double dx = x - (vectors.x[q] + t * (vectors.x[q + 1] - vectors.x[q]));
            double dz = z - (vectors.z[q] + t * (vectors.z[q + 1] - vectors.z[q]));
            double distance = dx * dx + dz * dz;
            if (distance < stations.value(s, DISTANCE)) {
                stations.put(s, DISTANCE, distance);
                stations.set(s, X, x);
                stations.set(s, Z, z);
                stations.put(s, PARAM, t);
                stations.set(s, LOWEST, lowest);
                stations.set(s, ENVELOPE, before);
            }
            stations.set(s, TARGET, Math.min(stations.get(s, TARGET), water));
            int stream = stations.get(s, STREAM);
            for (int side = 0; side < 4; side++) {
                int nx = x + DX[side], nz = z + DZ[side];
                if (!read(nx, nz, neighbor, 1 + side)) {
                    stations.mark(s, REJECT);
                    continue;
                }
                if (!Double.isFinite(neighbor.water)) {
                    int bank = quantizer.solidTopY(neighbor.height);
                    if (bank == NO_Y) stations.mark(s, REJECT);
                    else {
                        stations.set(s, BANK, ActiveBankFrontier.includeDryBank(stations.get(s, BANK), bank));
                        stations.observe(s, axis.offset(nx, nz));
                    }
                } else if (neighbor.landform == BlockSample.CHANNEL) {
                    int segment = neighbor.geometrySegment;
                    if (neighbor.stream < 0 || roots[neighbor.stream] != roots[stream]
                            || segment < 0 || counts[segment] == 0
                            || authority && pieceAt(segment, neighbor.geometryParameter) == null) {
                        stations.mark(s, REJECT);
                    } else if (neighbor.stream == stream) {
                        stations.contact(s, station(segment, neighbor.geometryParameter) - station);
                    } else if (neighbor.stream == vectors.receiving[stream]) {
                        crossing(s, stream, station(segment, neighbor.geometryParameter));
                    }
                } else if (registered(stream, q, nx, nz, neighbor)) {
                    stations.pin(s, quantizer.waterTopY(neighbor.water));
                } else stations.mark(s, REJECT);
            }
        }

        private void crossing(int s, int stream, int target) {
            if (vectors.receiving[stream] < stream) {
                if (join(stream) == target) stations.joined(s);
                return;
            }
            if (contacts == null || contacts.size == Contacts.PAIRS) {
                lease.reserveRequired("profile-contacts", Contacts.bytes());
                var page = new Contacts();
                page.next = contacts;
                contacts = page;
                contactBytes = Math.addExact(contactBytes, Contacts.bytes());
                lease.allocated("profile-contacts", Contacts.bytes());
            }
            contacts.pairs[contacts.size++] = ((long) s << 32) | Integer.toUnsignedLong(target);
        }

        private void releaseContacts() {
            contacts = null;
            if (contactBytes != 0) {
                lease.retire("profile-contacts", contactBytes);
                contactBytes = 0;
            }
        }

        private void remember(int station, int x, int z, int before, int water, int lowest) {
            if (tail == null || tail.used == ReplayPage.INTS) {
                var replay = publication instanceof BlockCompositionAssembly.Replay source ? source : null;
                if (!(replay == null ? publication.reserve(ReplayPage.BYTES) : replay.reserveReplay(ReplayPage.BYTES))) {
                    // A partial recording must never be emitted alongside a complete second walk.
                    denied = true;
                    releaseReplay();
                    return;
                }
                replayReserved = true;
                control.check();
                var page = new ReplayPage();
                if (tail == null) head = page;
                else tail.next = page;
                tail = page;
                if (replay != null) replay.replayAllocated(ReplayPage.PAYLOAD);
            }
            int i = tail.used;
            tail.data[i] = station;
            tail.data[i + 1] = x;
            tail.data[i + 2] = z;
            tail.data[i + 3] = before;
            tail.data[i + 4] = water;
            tail.data[i + 5] = lowest;
            tail.used += ReplayPage.STRIDE;
        }

        void releaseReplay() {
            if (!replayReserved) return;
            head = tail = null;
            replayReserved = false;
            publication.releaseReplay();
        }

        void replay(Active columns, boolean checking) {
            if (head == null) {
                if (denied) publication.replayWalk();
                walk((q, x, z, sample) -> {
                    int id = station(q, sample.geometryParameter);
                    int row = stations.slot(id);
                    if (!checking && !eligible(row)) return;
                    int before = quantizer.solidTopY(sample.height);
                    int water = quantizer.waterTopY(sample.water);
                    int low = checking ? (before == NO_Y || water == NO_Y ? NO_Y : lowest(q, sample))
                        : stations.get(row, WATER) == NO_Y ? NO_Y : lowest(q, sample);
                    replayRow(columns, checking, row, id, x, z, before, water, low);
                });
                return;
            }
            for (var page = head; page != null; page = page.next) {
                control.check();
                int[] data = page.data;
                for (int i = 0; i < page.used; i += ReplayPage.STRIDE) {
                    int id = data[i];
                    int row = stations.slot(id);
                    if (checking || eligible(row)) {
                        replayRow(columns, checking, row, id, data[i + 1], data[i + 2], data[i + 3], data[i + 4], data[i + 5]);
                    }
                }
            }
        }

        private boolean eligible(int row) {
            return row >= 0 && (authority ? stations.has(row, SECTION) : stations.get(row, WATER) != NO_Y);
        }

        private void replayRow(Active columns, boolean checking, int row, int stationId, int x, int z,
                               int before, int baselineWater, int lowest) {
            if (checking) {
                // Receiver lookup has finished. Reuse joins for the tree heads and the still
                // unplaced water column for links. Keep the cut bound until this tree is solved.
                int root = roots[stations.get(row, STREAM)];
                columns.append(x, z, stationId, before, baselineWater, lowest, joins[root]);
                joins[root] = columns.size - 1;
                return;
            }
            int bed = before, water = baselineWater;
            if (stations.get(row, WATER) != NO_Y) {
                water = stations.get(row, WATER);
                bed = placedBed(row, x, z, before, water, stations.get(row, BED));
                if (bed < lowest || !ActiveBankFrontier.containsWater(bed, water, stations.get(row, BANK))) {
                    throw new IllegalStateException("Resolved active bed escaped its exact cut envelope");
                }
            }
            boolean placementOverride = bed != before || water != baselineWater;
            if (!authority && !placementOverride) return;
            columns.append(x, z, stationId, before, baselineWater, bed, water);
        }

        private int placedBed(int row, int x, int z, int before, int water, int centre) {
            int bed = Math.min(before, water - 1);
            return x == stations.get(row, X) && z == stations.get(row, Z) ? Math.min(bed, centre) : bed;
        }

        private boolean preservesContacts(int root, ExactChannelProfile.Profile chosen) {
            if (gate == null) {
                output = new Active(this);
                Arrays.fill(joins, -1);
                replay(output, true);
                if (output.size != surveyed) throw new IllegalStateException("Incomplete profile replay");
                releaseReplay();
                output.sortKeys(control);
                gate = new PublicationContacts(lease, output.keys, output.water, output.baseSolid, output.baseWater,
                    output.solid, output::rawIndex, control);
            }
            int first = joins[root], visited = 0;
            for (int i = first; i >= 0; i = output.water[i]) {
                if ((visited++ & 8191) == 0) control.check();
                int row = stations.slot(output.ids[i]), rank = stations.get(row, RANK);
                int water = chosen.waterY(rank);
                long key = output.keys[i];
                int bed = placedBed(row, BlockWindow.x(key), BlockWindow.z(key), output.baseSolid[i],
                    water, chosen.bedY(rank));
                if (bed < output.solid[i] || !ActiveBankFrontier.containsWater(bed, water, stations.get(row, BANK))) {
                    return false;
                }
                output.solid[i] = bed;
            }
            return gate.preserves(first, i -> chosen.waterY(stations.get(stations.slot(output.ids[i]), RANK)));
        }

        // Compact the sorted permutation only. A refused tree never received a station
        // assignment, so discard every tentative bed in it, including partially checked rows.
        private void emitChecked(Active columns) {
            int size = 0;
            for (int i = 0; i < columns.size; i++) {
                if ((i & 8191) == 0) control.check();
                int at = columns.order[i], row = stations.slot(columns.ids[at]);
                if (!eligible(row)) continue;
                int water = stations.get(row, WATER);
                if (water == NO_Y) {
                    columns.solid[at] = columns.baseSolid[at];
                    water = columns.baseWater[at];
                }
                columns.water[at] = water;
                columns.order[size++] = at;
            }
            columns.size = size;
        }

        boolean measureSections() {
            boolean any = false;
            int size = stations.slots.length;
            try (var rays = valleyLease == null ? null
                    : new SectionRays(vectors, reader, valleys, valleyLease, this::ray, this::finiteHeight, publication, control)) {
                for (int i = 0; i < size; i++) {
                    if (i % SectionRays.BLOCK == 0) {
                        control.check();
                        PublicationProgress.report(control, PublicationProgress.Step.RESOLVE, i, size);
                        if (rays != null) rays.prepare(i, Math.min(SectionRays.BLOCK, size - i));
                    }
                    int row = stations.slot(i);
                    if (row < 0) continue;
                    int floor = stations.floor(row);
                    if (floor == NO_Y) continue;
                    if (rays != null && rays.find(i)) {
                        stations.mark(row, VALLEY);
                        stations.put(row, VALLEY_LEFT, rays.left());
                        stations.put(row, VALLEY_RIGHT, rays.right());
                        stations.observe(row, rays.left());
                        stations.observe(row, -rays.right());
                    }
                    stations.set(row, FLOOR, floor);
                    stations.mark(row, SECTION);
                    any = true;
                }
            }
            return any;
        }

        private boolean ray(int station, SectionRays.Row out) {
            int row = stations.slot(station);
            if (row < 0 || stations.floor(row) == NO_Y) return false;
            out.segment = stations.get(row, SEGMENT);
            out.piece = pieceAt(out.segment, stations.value(row, PARAM));
            out.x = stations.get(row, X);
            out.z = stations.get(row, Z);
            return true;
        }

        private boolean finiteHeight(int x, int z) {
            return publication != null ? publication.finiteHeight(x, z) : Double.isFinite(base.height(x, z));
        }

        private boolean registered(int stream, int segment, int x, int z, BlockSample adjacent) {
            int end = vectors.start[stream + 1] - 1;
            double width = vectors.width[end];
            if (Math.hypot(x - (double) vectors.x[end], z - (double) vectors.z[end]) <= 2 * width + ChannelVectors.THIN_MAX_LENGTH) {
                if (adjacent.landform == BlockSample.SEA && vectors.end[stream] == ChannelVectors.END_OCEAN) return true;
                if (adjacent.landform == BlockSample.LAKE && vectors.end[stream] == ChannelVectors.END_LAKE
                        && belongsToLakeAt(end, adjacent.lake)) return true;
            }
            int start = vectors.start[stream];
            return segment == start && adjacent.landform == BlockSample.LAKE && belongsToLakeAt(start, adjacent.lake);
        }

        private boolean belongsToLakeAt(int vertex, int lake) {
            if (lake < 0) return false;
            int x = Math.round(vectors.x[vertex]), z = Math.round(vectors.z[vertex]);
            var shore = reader.adaptiveFacts().lakeShore();
            if (shore != null) {
                var column = shore.at(x, z);
                if (column != null) return column.lake() == lake;
            }
            if (read(x, z, contact, NOT_QUEUED) && contact.landform == BlockSample.LAKE && contact.lake == lake) return true;
            for (int side = 0; side < 4; side++) {
                if (read(x + DX[side], z + DZ[side], contact, NOT_QUEUED) && contact.landform == BlockSample.LAKE
                        && contact.lake == lake) return true;
            }
            return false;
        }

        int resolve() {
            for (var page = contacts; page != null; page = page.next) {
                for (int i = 0; i < page.size; i++) {
                    long pair = page.pairs[i];
                    int s = (int) (pair >>> 32);
                    if (join(stations.get(s, STREAM)) == (int) pair) stations.joined(s);
                }
            }
            releaseContacts();
            // Counting sort by tree root. Each tree retains ascending streams and descending
            // original station ids. ORDER is indexed by position, RANK by compact slot.
            int m = vectors.streamCount;
            for (int stream = 0; stream < m; stream++) {
                int next = join(stream);
                for (int at = streamFirst[stream + 1] - 1; at >= streamFirst[stream]; at--) {
                    int s = stations.slot(at);
                    if (s < 0) continue;
                    stations.set(s, RECEIVER, next);
                    next = at;
                    treeEnds[roots[stream]]++;
                }
            }
            int total = 0, max = 0;
            for (int root = 0; root < m; root++) {
                int count = treeEnds[root];
                max = Math.max(max, count);
                treeEnds[root] = total;
                total += count;
            }
            lease.outputCounts(new BlockCompositionAssembly.Measured(geometry, total, max, surveyed));
            if (total == 0) return 0;
            for (int stream = 0; stream < m; stream++) {
                for (int at = streamFirst[stream + 1] - 1; at >= streamFirst[stream]; at--) {
                    if (stations.slot(at) >= 0) stations.set(treeEnds[roots[stream]]++, ORDER, at);
                }
            }
            int certified = 0, first = 0;
            try (var work = new ExactChannelProfile.Workspace(max, lease)) {
                for (int root = 0; root < m; root++) {
                    int end = treeEnds[root];
                    if (first == end) continue;
                    control.check();
                    if (resolveTree(root, first, end - first, work)) certified++;
                    else refused++;
                    first = end;
                }
            } finally {
                if (gate != null) {
                    gate.close();
                    gate = null;
                }
            }
            return certified;
        }

        private int join(int stream) {
            if (joins[stream] == -2) joins[stream] = findJoin(stream);
            return joins[stream];
        }

        private int findJoin(int stream) {
            int receiving = vectors.receiving[stream];
            if (receiving < 0) return -1;
            int endpoint = vectors.start[stream + 1] - 1;
            int receiverEnd = vectors.start[receiving + 1] - 1;
            for (int q = vectors.start[receiving]; q + 1 < vectors.start[receiving + 1]; q++) {
                if (counts[q] == 0 || vectors.x[q] != vectors.x[endpoint] || vectors.z[q] != vectors.z[endpoint]) continue;
                for (int i = 0; i < counts[q]; i++) if (stations.slot(offsets[q] + i) >= 0) return offsets[q] + i;
            }
            if (receiverEnd > vectors.start[receiving] && vectors.x[receiverEnd] == vectors.x[endpoint]
                    && vectors.z[receiverEnd] == vectors.z[endpoint]) {
                int q = receiverEnd - 1;
                for (int i = counts[q] - 1; i >= 0; i--) if (stations.slot(offsets[q] + i) >= 0) return offsets[q] + i;
            }
            return -1;
        }

        private boolean resolveTree(int rootStream, int first, int n, ExactChannelProfile.Workspace work) {
            var c = work.columns;
            for (int i = 0; i < n; i++) {
                int s = stations.slot(stations.get(first + i, ORDER));
                stations.set(s, RANK, i);
            }
            for (int i = 0; i < n; i++) {
                int at = stations.get(first + i, ORDER);
                int s = stations.slot(at);
                int receiver = stations.get(s, RECEIVER);
                int stream = stations.get(s, STREAM);
                int r = receiver < 0 ? -1 : stations.slot(receiver);
                int index = r < 0 ? -1 : stations.get(r, RANK);
                if (stations.has(s, REJECT) || stations.get(s, CUT) == Integer.MAX_VALUE || stations.get(s, LOWEST) == NO_Y
                        || stations.get(s, TARGET) == NO_Y || stations.get(s, ENVELOPE) == NO_Y
                        || index < 0 && stream != rootStream) return false;
                if (index >= 0 && !stations.connects(s, receiver - at, stream == stations.get(r, STREAM))) return false;
                c.receiver()[i] = index;
                c.lowestBed()[i] = stations.get(s, LOWEST);
                c.lowerEnvelopeBed()[i] = stations.get(s, ENVELOPE);
                c.minimumWater()[i] = stations.get(s, CUT) + 1;
                c.targetWater()[i] = stations.get(s, TARGET);
                c.bank()[i] = stations.get(s, BANK);
                int fixed = stations.get(s, PIN);
                if (index < 0 && fixed == NO_Y) {
                    if (vectors.end[stream] != ChannelVectors.END_JOIN) return false;
                    fixed = c.targetWater()[i];
                }
                if (index >= 0 && c.bank()[i] == NO_Y && fixed == NO_Y) fixed = c.targetWater()[i];
                c.fixedWater()[i] = fixed;
            }
            ExactChannelProfile.Profile chosen;
            try {
                chosen = work.solve(n, control);
            } catch (ExactChannelProfile.Infeasible infeasible) {
                return false;
            }
            if (authority && publication != null && publication.hybrid() && !preservesContacts(rootStream, chosen)) {
                if (Boolean.getBoolean("rtf.fluvial.publicationMetrics")) {
                    System.err.println("RTF_PROFILE rejectedByContact root=" + rootStream + " stations=" + n);
                }
                return false;
            }
            for (int i = 0; i < n; i++) {
                int s = stations.slot(stations.get(first + i, ORDER));
                stations.set(s, BED, chosen.bedY(i));
                stations.set(s, WATER, chosen.waterY(i));
            }
            return true;
        }
    }
}
