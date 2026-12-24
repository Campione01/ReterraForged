package raccoonman.reterraforged.world.worldgen.hydrology.v2;

import java.io.DataOutputStream;
import java.io.IOException;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Objects;
import java.util.function.ToIntFunction;

import raccoonman.reterraforged.world.worldgen.hydrology.v2.CaptureTraceCompiler.Receipt;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.CaptureTraceCompiler.Trace;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.PointMembershipIndex.Band;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.PointMembershipIndex.Entry;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.PointMembershipIndex.Rectangle;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.Round6Contracts.EventKind;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.Round6Contracts.Membership;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.Round6Contracts.Span;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.Round6Contracts.Valley;

/** Immutable portable descriptors for the detailed point query and the historical geometry it references. */
public final class LandformFacts {
    public static final LandformFacts EMPTY = new LandformFacts(List.of(), List.of(), List.of(), List.of(), List.of(), List.of());

    private static final int COUNTS_BYTES = 6 * Integer.BYTES;
    private static final int TRACE_BYTES = Byte.BYTES + Long.BYTES + 2 * Integer.BYTES;
    private static final int CAPTURE_HEADER_BYTES = Long.BYTES + Integer.BYTES;
    private static final int MIN_CAPTURE_BYTES = CAPTURE_HEADER_BYTES + TRACE_BYTES;
    private static final int VALLEY_BYTES = 3 * Long.BYTES + 2 * Double.BYTES + Byte.BYTES;
    private static final int ENTRY_HEADER_BYTES = 2 * Byte.BYTES + Long.BYTES + Integer.BYTES;
    private static final int RECTANGLE_BYTES = 4 * Integer.BYTES;
    private static final int BAND_BYTES = 6 * Double.BYTES;
    private static final int MIN_ENTRY_BYTES = ENTRY_HEADER_BYTES + RECTANGLE_BYTES;
    private static final int ACTIVE_BYTES = 3 * Long.BYTES + 2 * Integer.BYTES + 4 * Double.BYTES;
    private static final int RELICT_BYTES = 4 * Long.BYTES + 3 * Integer.BYTES + 2 * Byte.BYTES + 2 * Double.BYTES;
    private static final int TREAD_HEADER_BYTES = 3 * Long.BYTES + 4 * Integer.BYTES;
    private static final int TREAD_STATION_BYTES = 2 * Integer.BYTES + Double.BYTES;
    private static final int MIN_TREAD_BYTES = TREAD_HEADER_BYTES + 3 * TREAD_STATION_BYTES;
    static final int MIN_BYTES = COUNTS_BYTES + Math.min(MIN_CAPTURE_BYTES, MIN_ENTRY_BYTES);

    private static final Comparator<Receipt> CAPTURE_ORDER = Comparator.comparingLong(r -> r.event().id());
    private static final Comparator<ValleyRun> VALLEY_ORDER = Comparator.comparingLong(ValleyRun::id);
    private static final Comparator<Entry> ENTRY_ORDER = Comparator.comparingInt((Entry e) -> e.kind().code)
        .thenComparingLong(Entry::id).thenComparingInt(Entry::piece);
    private static final Comparator<ActivePiece> ACTIVE_ORDER = Comparator.comparingInt(ActivePiece::segment)
        .thenComparingDouble(ActivePiece::from);
    private static final Comparator<Relict> RELICT_ORDER = Comparator.comparingLong(Relict::id);
    private static final Comparator<Tread> TREAD_ORDER = Comparator.comparingLong(Tread::surface);
    private static final CaptureTraceCompiler.Kind[] TRACE_KINDS = CaptureTraceCompiler.Kind.values();
    private static final Membership[] MEMBERSHIPS = Membership.values();
    private static final Valley[] VALLEYS = Valley.values();
    private static final RelictCompiler.Kind[] RELICT_KINDS = RelictCompiler.Kind.values();

    public record ValleyRun(long id, long reach, long basin, double start, double end, Valley kind) {
        public ValleyRun {
            if (id < 0 || reach < 0 || basin < 0 || !Double.isFinite(start) || !Double.isFinite(end)
                || start < 0 || end <= start || kind == null || kind == Valley.NONE) {
                throw new IllegalArgumentException("invalid valley run");
            }
        }
    }

    public record ActivePiece(long reach, long basin, long outlet, int stream, int segment,
                              double from, double to, double stationFrom, double stationTo) {
        public ActivePiece {
            if (reach < 0 || basin < 0 || outlet < 0 || stream < 0 || segment < 0 || !(0 <= from && from < to && to <= 1)
                || !(0 <= stationFrom && stationFrom <= stationTo) || !Double.isFinite(stationTo)) {
                throw new IllegalArgumentException("invalid active reach piece");
            }
        }
    }

    public record Relict(long id, long event, long formerSpan, int first, int last, long basin, int epoch,
                         int plugs, RelictCompiler.Kind kind, double waterLevel, double retainedInfill) {
        public Relict {
            if (id < 0 || event < 0 || formerSpan < 0 || first < 0 || last <= first || basin < 0
                || epoch <= 0 || plugs < 0 || plugs > 3 || kind == null || Double.isInfinite(waterLevel)
                || !(retainedInfill >= 0) || !Double.isFinite(retainedInfill)) {
                throw new IllegalArgumentException("invalid relict");
            }
        }
    }

    public record TreadStation(int node, int station, double height) {
        public TreadStation {
            if (node < 0 || station < 0 || !Double.isFinite(height)) throw new IllegalArgumentException("invalid tread station");
        }
    }

    public record Tread(long surface, long basin, long reach, int bank, int epoch, int level, List<TreadStation> profile) {
        public Tread {
            profile = List.copyOf(profile);
            if (surface < 0 || basin < 0 || reach < 0 || (bank != -1 && bank != 1) || epoch <= 0
                || (level != 1 && level != 2) || profile.size() < 3 || profile.getFirst().node() != surface) {
                throw new IllegalArgumentException("invalid terrace tread");
            }
            int prior = -1;
            for (var station : profile) {
                if (station.node() <= prior) throw new IllegalArgumentException("noncanonical tread node order");
                prior = station.node();
            }
        }

        public static Tread of(TerraceCompiler.Tread source) {
            var profile = new ArrayList<TreadStation>(source.size());
            for (int i = 0; i < source.size(); i++) {
                profile.add(new TreadStation(source.node(i), source.station(i), source.height(i)));
            }
            return new Tread(source.surface, source.basin, source.reach, source.bank, source.epoch, source.level, profile);
        }

        public int size() { return profile.size(); }
        public int node(int index) { return profile.get(index).node(); }
        public int station(int index) { return profile.get(index).station(); }
        public double height(int index) { return profile.get(index).height(); }
    }

    private final List<Receipt> captures;
    private final List<ValleyRun> valleys;
    private final List<Entry> entries;
    private final List<ActivePiece> activePieces;
    private final List<Relict> relicts;
    private final List<Tread> treads;

    private LandformFacts(List<Receipt> captures, List<ValleyRun> valleys, List<Entry> entries,
                          List<ActivePiece> activePieces, List<Relict> relicts, List<Tread> treads) {
        this.captures = captures.stream().map(LandformFacts::copyCapture).toList();
        this.valleys = List.copyOf(valleys);
        this.entries = List.copyOf(entries);
        this.activePieces = List.copyOf(activePieces);
        this.relicts = List.copyOf(relicts);
        this.treads = List.copyOf(treads);
        requireOrder(this.captures, CAPTURE_ORDER);
        requireOrder(this.valleys, VALLEY_ORDER);
        requireOrder(this.entries, ENTRY_ORDER);
        requireOrder(this.activePieces, ACTIVE_ORDER);
        requireOrder(this.relicts, RELICT_ORDER);
        requireOrder(this.treads, TREAD_ORDER);
        ActivePiece prior = null;
        for (var piece : this.activePieces) {
            if (prior != null && prior.segment() == piece.segment() && prior.to() > piece.from()) {
                throw new IllegalArgumentException("overlapping active reach pieces");
            }
            prior = piece;
        }
    }

    private static <T> void requireOrder(List<T> rows, Comparator<T> order) {
        for (int i = 1; i < rows.size(); i++) {
            if (order.compare(rows.get(i - 1), rows.get(i)) >= 0) {
                throw new IllegalArgumentException("noncanonical landform fact order or duplicate key");
            }
        }
    }

    private static Receipt copyCapture(Receipt receipt) {
        var event = Objects.requireNonNull(receipt.event(), "capture event");
        var traces = List.copyOf(receipt.traces());
        if (event.kind() != EventKind.CAPTURE || traces.isEmpty() || traces.size() > TRACE_KINDS.length) {
            throw new IllegalArgumentException("invalid capture trace receipt");
        }
        int previousCode = 0;
        for (var trace : traces) {
            if (trace.kind() == null || trace.kind().code <= previousCode || trace.first() < 0 || trace.last() < trace.first()) {
                throw new IllegalArgumentException("invalid capture trace range or kind order");
            }
            previousCode = trace.kind().code;
        }
        return new Receipt(event, traces);
    }

    public static LandformFacts of(List<Receipt> captures, List<ValleyRun> valleys, List<Entry> entries) {
        return of(captures, valleys, entries, List.of());
    }

    public static LandformFacts of(List<Receipt> captures, List<ValleyRun> valleys, List<Entry> entries,
                                   List<ActivePiece> activePieces) {
        if (captures.isEmpty() && valleys.isEmpty() && entries.isEmpty() && activePieces.isEmpty()) return EMPTY;
        return new LandformFacts(captures.stream().sorted(CAPTURE_ORDER).toList(), valleys.stream().sorted(VALLEY_ORDER).toList(),
            entries.stream().sorted(ENTRY_ORDER).toList(), activePieces.stream().sorted(ACTIVE_ORDER).toList(), List.of(), List.of());
    }

    public LandformFacts withHistoryFeatures(List<Relict> relicts, List<Tread> treads) {
        if (relicts.isEmpty() && treads.isEmpty() && this.relicts.isEmpty() && this.treads.isEmpty()) return this;
        return new LandformFacts(captures, valleys, entries, activePieces, relicts.stream().sorted(RELICT_ORDER).toList(),
            treads.stream().sorted(TREAD_ORDER).toList());
    }

    public List<Receipt> captures() { return captures; }
    public List<ValleyRun> valleys() { return valleys; }
    public List<Entry> entries() { return entries; }
    public List<ActivePiece> activePieces() { return activePieces; }
    public List<Relict> relicts() { return relicts; }
    public List<Tread> treads() { return treads; }

    public boolean isEmpty() {
        return captures.isEmpty() && valleys.isEmpty() && entries.isEmpty() && activePieces.isEmpty() && relicts.isEmpty() && treads.isEmpty();
    }

    void requireCompatible(EpochHistoryFacts history, StoredForm.Header header, ChannelVectors vectors) {
        requireHistory(history);
        for (var piece : activePieces) {
            int stream = piece.stream(), segment = piece.segment();
            if (stream >= vectors.start.length - 1 || segment < vectors.start[stream] || segment >= vectors.start[stream + 1] - 1) {
                throw new IllegalArgumentException("active reach outside its stored vector");
            }
        }
        long cells = (long) header.width * header.height;
        for (var tread : treads) {
            if (tread.node(tread.size() - 1) >= cells) throw new IllegalArgumentException("tread node outside the stored lattice");
        }
    }

    private void requireHistory(EpochHistoryFacts history) {
        for (var receipt : captures) {
            var archived = event(history, receipt.event().id());
            if (!archived.receipt().equals(receipt.event())) throw new IllegalArgumentException("capture event differs from its archive");
            for (var trace : receipt.traces()) {
                Span span = switch (trace.kind()) {
                    case EVENT, ACCEPTED_PASS, ELBOW -> trace.spanKey() == receipt.event().currentSpan() ? archived.current() : null;
                    case WIND_GAP, BEHEADED, FORMER_DRAINAGE -> trace.spanKey() == receipt.event().formerSpan() ? archived.former() : null;
                };
                if (span == null || trace.last() >= span.size() || (trace.first() == trace.last()) !=
                    (trace.kind() == CaptureTraceCompiler.Kind.EVENT)) {
                    throw new IllegalArgumentException("capture trace outside its archived span");
                }
            }
        }
        for (var piece : relicts) {
            var archived = event(history, piece.event());
            var receipt = archived.receipt();
            if (receipt.kind() != EventKind.CUTOFF || receipt.formerSpan() != piece.formerSpan()
                || piece.last() >= archived.former().size() || piece.epoch() < receipt.key().epoch() || piece.epoch() > receipt.key().age()) {
                throw new IllegalArgumentException("relict outside its archived cutoff");
            }
        }
    }

    private static EpochHistoryFacts.Event event(EpochHistoryFacts history, long id) {
        if (id < 0 || id >= history.events().size()) throw new IllegalArgumentException("landform fact references a missing event");
        return history.events().get((int) id);
    }

    /**
     * Native retention before a wire length is known. The list limits are deliberately loose:
     * the graph does not give the simplified segment or membership counts. RelictTerraceAssembly
     * emits one membership per tread station and at least three stations per tread. The five
     * possible captures borrow committed receipts and have at most one trace of each kind.
     */
    public static long aprioriLandformBytes() {
        int limit = Integer.MAX_VALUE;
        long bytes = Math.addExact(64L + 32, AdaptiveLeaves.arrayBytes(5L * Long.BYTES));
        long capture = Math.addExact(32L, rows(TRACE_KINDS.length, 48L));
        bytes = Math.addExact(bytes, Math.multiplyExact(5L, capture));
        bytes = Math.addExact(bytes, rows(limit, 64L)); // Valleys.
        bytes = Math.addExact(bytes, rows(limit, 48L + 64)); // Entries with the larger band coverage.
        bytes = Math.addExact(bytes, rows(limit, 80L)); // Active pieces.
        bytes = Math.addExact(bytes, rows(limit, 96L)); // Relicts.
        bytes = Math.addExact(bytes, rows(limit / 3, 64L));
        return Math.addExact(bytes, Math.multiplyExact(32L + 32, limit)); // Stations and profile slots.
    }

    /** Call again after post-composition capture traces have been merged into the landform facts. */
    public static long actualLandformBytes(LandformFacts facts, EpochHistoryFacts history) {
        return facts.bytes(history);
    }

    /** Includes the entries and coverage borrowed by the reader's membership index. */
    long bytes(EpochHistoryFacts history) {
        if (this == EMPTY) return 0;
        long bytes = 64L;
        // Stream.toList retains a reference array even for a singleton capture.
        if (!captures.isEmpty()) {
            bytes = Math.addExact(bytes, Math.addExact(32L, AdaptiveLeaves.arrayBytes(Math.multiplyExact(8L, captures.size()))));
        }
        for (var capture : captures) {
            bytes = Math.addExact(bytes, Math.addExact(32L, rows(capture.traces().size(), 48L)));
            var event = capture.event();
            var archived = event.id() < history.events().size() ? history.events().get((int) event.id()).receipt() : null;
            // Decoding borrows the archive receipt. Independently assembled, equal records may be distinct.
            if (archived != event) {
                bytes = Math.addExact(bytes, 96L);
                if (archived == null || archived.key() != event.key()) bytes = Math.addExact(bytes, 32L);
                if (archived == null || archived.key().domain() != event.key().domain()) {
                    bytes = Math.addExact(bytes, EpochHistoryFacts.stringBytes(event.key().domain()));
                }
            }
        }
        bytes = Math.addExact(bytes, rows(valleys.size(), 64L));
        bytes = Math.addExact(bytes, rows(entries.size(), 48L));
        for (var entry : entries) bytes = Math.addExact(bytes, entry.coverage() instanceof Band ? 64L : 32L);
        bytes = Math.addExact(bytes, rows(activePieces.size(), 80L));
        bytes = Math.addExact(bytes, rows(relicts.size(), 96L));
        bytes = Math.addExact(bytes, rows(treads.size(), 64L));
        for (var tread : treads) bytes = Math.addExact(bytes, rows(tread.size(), 32L));
        return bytes;
    }

    private static long rows(int count, long rowBytes) {
        return Math.addExact(AdaptiveFacts.listBytes(count), Math.multiplyExact(rowBytes, count));
    }

    long encodedBytes() {
        long bytes = COUNTS_BYTES + (long) valleys.size() * VALLEY_BYTES + (long) activePieces.size() * ACTIVE_BYTES
            + (long) relicts.size() * RELICT_BYTES;
        for (var capture : captures) bytes = Math.addExact(bytes, CAPTURE_HEADER_BYTES + (long) capture.traces().size() * TRACE_BYTES);
        for (var entry : entries) bytes = Math.addExact(bytes, ENTRY_HEADER_BYTES + (entry.coverage() instanceof Band ? BAND_BYTES : RECTANGLE_BYTES));
        for (var tread : treads) bytes = Math.addExact(bytes, TREAD_HEADER_BYTES + (long) tread.size() * TREAD_STATION_BYTES);
        return bytes;
    }

    void write(DataOutputStream output) throws IOException {
        output.writeInt(captures.size());
        output.writeInt(valleys.size());
        output.writeInt(entries.size());
        output.writeInt(activePieces.size());
        output.writeInt(relicts.size());
        output.writeInt(treads.size());
        for (var capture : captures) {
            output.writeLong(capture.event().id());
            output.writeInt(capture.traces().size());
            for (var trace : capture.traces()) {
                output.writeByte(trace.kind().code);
                output.writeLong(trace.spanKey());
                output.writeInt(trace.first());
                output.writeInt(trace.last());
            }
        }
        for (var valley : valleys) {
            output.writeLong(valley.id());
            output.writeLong(valley.reach());
            output.writeLong(valley.basin());
            output.writeDouble(valley.start());
            output.writeDouble(valley.end());
            output.writeByte(valley.kind().code);
        }
        for (var entry : entries) {
            output.writeByte(entry.kind().code);
            output.writeLong(entry.id());
            output.writeInt(entry.piece());
            switch (entry.coverage()) {
                case Rectangle box -> {
                    output.writeByte(0);
                    output.writeInt(box.minX());
                    output.writeInt(box.minZ());
                    output.writeInt(box.maxX());
                    output.writeInt(box.maxZ());
                }
                case Band band -> {
                    output.writeByte(1);
                    output.writeDouble(band.x0());
                    output.writeDouble(band.z0());
                    output.writeDouble(band.x1());
                    output.writeDouble(band.z1());
                    output.writeDouble(band.r0());
                    output.writeDouble(band.r1());
                }
            }
        }
        for (var piece : activePieces) {
            output.writeLong(piece.reach());
            output.writeLong(piece.basin());
            output.writeLong(piece.outlet());
            output.writeInt(piece.stream());
            output.writeInt(piece.segment());
            output.writeDouble(piece.from());
            output.writeDouble(piece.to());
            output.writeDouble(piece.stationFrom());
            output.writeDouble(piece.stationTo());
        }
        for (var relict : relicts) {
            output.writeLong(relict.id());
            output.writeLong(relict.event());
            output.writeLong(relict.formerSpan());
            output.writeInt(relict.first());
            output.writeInt(relict.last());
            output.writeLong(relict.basin());
            output.writeInt(relict.epoch());
            output.writeByte(relict.plugs());
            output.writeByte(relict.kind().code);
            output.writeDouble(relict.waterLevel());
            output.writeDouble(relict.retainedInfill());
        }
        for (var tread : treads) {
            output.writeLong(tread.surface());
            output.writeLong(tread.basin());
            output.writeLong(tread.reach());
            output.writeInt(tread.bank());
            output.writeInt(tread.epoch());
            output.writeInt(tread.level());
            output.writeInt(tread.size());
            for (var station : tread.profile()) {
                output.writeInt(station.node());
                output.writeInt(station.station());
                output.writeDouble(station.height());
            }
        }
    }

    static LandformFacts read(FactsInput input, EpochHistoryFacts history) throws IOException {
        requireBytes(input, COUNTS_BYTES);
        int captureCount = input.getInt(), valleyCount = input.getInt(), entryCount = input.getInt();
        int activeCount = input.getInt(), relictCount = input.getInt(), treadCount = input.getInt();
        long minimumTail = (long) activeCount * ACTIVE_BYTES + (long) relictCount * RELICT_BYTES + (long) treadCount * MIN_TREAD_BYTES;
        long afterCaptures = minimumTail + (long) valleyCount * VALLEY_BYTES + (long) entryCount * MIN_ENTRY_BYTES;
        if (captureCount < 0 || valleyCount < 0 || entryCount < 0 || activeCount < 0 || relictCount < 0 || treadCount < 0
            || (captureCount == 0 && afterCaptures == 0)) {
            throw new IllegalArgumentException("invalid landform fact counts");
        }
        requireBytes(input, (long) captureCount * MIN_CAPTURE_BYTES + afterCaptures);
        var captures = new ArrayList<Receipt>(FactsInput.initialSize(captureCount));
        for (int i = 0; i < captureCount; i++) {
            var archived = event(history, input.getLong());
            int count = input.getInt();
            if (count <= 0 || count > TRACE_KINDS.length) throw new IllegalArgumentException("invalid capture trace count");
            requireBytes(input, (long) count * TRACE_BYTES + (long) (captureCount - i - 1) * MIN_CAPTURE_BYTES + afterCaptures);
            var traces = new ArrayList<Trace>(count);
            for (int j = 0; j < count; j++) {
                var kind = code(input, TRACE_KINDS, k -> k.code);
                traces.add(new Trace(kind, input.getLong(), input.getInt(), input.getInt()));
            }
            captures.add(new Receipt(archived.receipt(), traces));
        }
        var valleys = new ArrayList<ValleyRun>(FactsInput.initialSize(valleyCount));
        for (int i = 0; i < valleyCount; i++) {
            valleys.add(new ValleyRun(input.getLong(), input.getLong(), input.getLong(), input.getDouble(), input.getDouble(),
                code(input, VALLEYS, k -> k.code)));
        }
        var entries = new ArrayList<Entry>(FactsInput.initialSize(entryCount));
        for (int i = 0; i < entryCount; i++) {
            var kind = code(input, MEMBERSHIPS, k -> k.code);
            long id = input.getLong();
            int piece = input.getInt(), type = input.get();
            long remaining = (long) (entryCount - i - 1) * MIN_ENTRY_BYTES + minimumTail;
            var coverage = switch (type) {
                case 0 -> new Rectangle(input.getInt(), input.getInt(), input.getInt(), input.getInt());
                case 1 -> {
                    requireBytes(input, BAND_BYTES + remaining);
                    yield new Band(input.getDouble(), input.getDouble(), input.getDouble(), input.getDouble(),
                        input.getDouble(), input.getDouble());
                }
                default -> throw new IllegalArgumentException("invalid landform coverage kind");
            };
            entries.add(new Entry(kind, id, piece, coverage));
        }
        var active = new ArrayList<ActivePiece>(FactsInput.initialSize(activeCount));
        for (int i = 0; i < activeCount; i++) {
            active.add(new ActivePiece(input.getLong(), input.getLong(), input.getLong(), input.getInt(), input.getInt(),
                input.getDouble(), input.getDouble(), input.getDouble(), input.getDouble()));
        }
        var relicts = new ArrayList<Relict>(FactsInput.initialSize(relictCount));
        for (int i = 0; i < relictCount; i++) {
            relicts.add(new Relict(input.getLong(), input.getLong(), input.getLong(), input.getInt(), input.getInt(),
                input.getLong(), input.getInt(), input.get(), code(input, RELICT_KINDS, k -> k.code), input.getDouble(), input.getDouble()));
        }
        var treads = new ArrayList<Tread>(FactsInput.initialSize(treadCount));
        for (int i = 0; i < treadCount; i++) {
            long surface = input.getLong(), basin = input.getLong(), reach = input.getLong();
            int bank = input.getInt(), epoch = input.getInt(), level = input.getInt(), count = input.getInt();
            if (count < 3) throw new IllegalArgumentException("invalid terrace tread profile count");
            requireBytes(input, (long) count * TREAD_STATION_BYTES + (long) (treadCount - i - 1) * MIN_TREAD_BYTES);
            var profile = new ArrayList<TreadStation>(FactsInput.initialSize(count));
            for (int j = 0; j < count; j++) profile.add(new TreadStation(input.getInt(), input.getInt(), input.getDouble()));
            treads.add(new Tread(surface, basin, reach, bank, epoch, level, profile));
        }
        var facts = new LandformFacts(captures, valleys, entries, active, relicts, treads);
        facts.requireHistory(history);
        return facts;
    }

    private static void requireBytes(FactsInput input, long bytes) {
        if (bytes > input.remaining()) throw new IllegalArgumentException("truncated landform facts");
    }

    private static <T> T code(FactsInput input, T[] values, ToIntFunction<T> code) throws IOException {
        int found = input.get();
        for (T value : values) {
            if (code.applyAsInt(value) == found) return value;
        }
        throw new IllegalArgumentException("invalid landform fact code " + found);
    }
}
