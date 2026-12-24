package raccoonman.reterraforged.world.worldgen.hydrology.v2;

import java.io.DataOutputStream;
import java.io.IOException;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.IdentityHashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;

import raccoonman.reterraforged.world.worldgen.hydrology.v2.Round6Contracts.EpochKey;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.Round6Contracts.EventKind;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.Round6Contracts.EventReceipt;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.Round6Contracts.Span;

/** Committed events and incised-meander phases with their actual former and current geometry. */
public final class EpochHistoryFacts {
    public static final EpochHistoryFacts EMPTY = new EpochHistoryFacts(List.of());

    private static final int HEADER_BYTES = 4 * Integer.BYTES;
    private static final int RECEIPT_BYTES = Integer.BYTES + Byte.BYTES + 8 * Long.BYTES;
    private static final int PHASE_BYTES = 2 * Integer.BYTES + 2 * Long.BYTES + 4 * Double.BYTES;
    private static final int VERTEX_STRIDE = 4;
    private static final int VERTEX_BYTES = VERTEX_STRIDE * Double.BYTES;
    private static final int MIN_GEOMETRY_BYTES = Integer.BYTES + 2 * VERTEX_BYTES;
    private static final int MIN_PHASE_BYTES = PHASE_BYTES + 2 * MIN_GEOMETRY_BYTES;
    static final int MIN_BYTES = HEADER_BYTES + 1 + Math.min(RECEIPT_BYTES + MIN_GEOMETRY_BYTES, MIN_PHASE_BYTES);

    private static final Comparator<Phase> PHASE_ORDER = Comparator.comparingInt((Phase p) -> p.laterKey().epoch())
        .thenComparingLong(Phase::reach).thenComparingLong(Phase::basin).thenComparingInt(p -> p.earlierKey().epoch());

    public record Event(EventReceipt receipt, Span former, Span current) {
        public Event {
            Objects.requireNonNull(receipt, "event receipt");
            former = ArchivedSpan.copyOf(former);
            current = ArchivedSpan.copyOf(current);
        }
    }

    public record Phase(long reach, long basin, EpochKey earlierKey, Span earlier, double earlierGrade,
                        EpochKey laterKey, Span later, double laterGrade, double meanCutBlocks, double debitedCubicBlocks) {
        public Phase {
            Objects.requireNonNull(earlierKey, "earlier phase key");
            Objects.requireNonNull(laterKey, "later phase key");
            if (reach < 0 || basin < 0 || earlierKey.epoch() >= laterKey.epoch() || earlierKey.age() != laterKey.age()
                || !earlierKey.domain().equals(laterKey.domain())) {
                throw new IllegalArgumentException("invalid incised phase identity");
            }
            if (!Double.isFinite(earlierGrade) || earlierGrade < 0 || !Double.isFinite(laterGrade) || laterGrade < 0
                || !Double.isFinite(meanCutBlocks) || meanCutBlocks <= 0
                || !Double.isFinite(debitedCubicBlocks) || debitedCubicBlocks <= 0) {
                throw new IllegalArgumentException("invalid incised phase measurements");
            }
            earlier = ArchivedSpan.copyOf(earlier);
            later = ArchivedSpan.copyOf(later);
        }
    }

    private final List<Event> events;
    private final List<Phase> phases;
    private final List<ArchivedSpan> geometry;
    private final byte[] domain;
    private final int age;

    public EpochHistoryFacts(List<Event> events) {
        this(events, List.of());
    }

    private EpochHistoryFacts(List<Event> events, List<Phase> phases) {
        var committed = List.copyOf(events);
        this.phases = List.copyOf(phases);
        if (committed.isEmpty() && this.phases.isEmpty()) {
            this.events = committed;
            geometry = List.of();
            domain = new byte[0];
            age = 0;
            return;
        }
        EpochKey first = committed.isEmpty() ? this.phases.getFirst().earlierKey() : committed.getFirst().receipt().key();
        if (!StandardCharsets.UTF_8.newEncoder().canEncode(first.domain())) {
            throw new IllegalArgumentException("invalid event history domain");
        }
        domain = first.domain().getBytes(StandardCharsets.UTF_8);
        age = first.age();
        var byKey = new LinkedHashMap<Long, ArchivedSpan>();
        ArrayList<Event> shared = null;
        int previousEpoch = 0;
        EventKind previousKind = EventKind.CAPTURE;
        for (int ordinal = 0; ordinal < committed.size(); ordinal++) {
            var event = committed.get(ordinal);
            var receipt = event.receipt();
            var key = receipt.key();
            if (!key.domain().equals(first.domain()) || key.age() != age || receipt.id() != ordinal
                || key.epoch() < previousEpoch || (key.epoch() == previousEpoch
                    && previousKind == EventKind.CUTOFF && receipt.kind() == EventKind.CAPTURE)) {
                throw new IllegalArgumentException("noncanonical event history order or identity");
            }
            var former = addGeometry(byKey, receipt.formerSpan(), (ArchivedSpan) event.former());
            var current = addGeometry(byKey, receipt.currentSpan(), (ArchivedSpan) event.current());
            // The wire already stores each key once. Keep that same sharing in the event rows.
            if (former != event.former() || current != event.current()) {
                if (shared == null) shared = new ArrayList<>(committed);
                shared.set(ordinal, new Event(receipt, former, current));
            }
            previousEpoch = key.epoch();
            previousKind = receipt.kind();
        }
        this.events = shared == null ? committed : List.copyOf(shared);
        geometry = List.copyOf(byKey.values());
        Phase previous = null;
        for (var phase : this.phases) {
            var key = phase.earlierKey();
            if (!key.domain().equals(first.domain()) || key.age() != age
                || (previous != null && PHASE_ORDER.compare(previous, phase) >= 0)) {
                throw new IllegalArgumentException("noncanonical incised phase order or identity");
            }
            previous = phase;
        }
    }

    private static ArchivedSpan addGeometry(Map<Long, ArchivedSpan> byKey, long key, ArchivedSpan span) {
        ArchivedSpan previous = byKey.putIfAbsent(key, span);
        if (previous != null && previous != span && !Arrays.equals(previous.vertices, span.vertices)) {
            throw new IllegalArgumentException("event history span key has conflicting geometry");
        }
        return previous == null ? span : previous;
    }

    public List<Event> events() {
        return events;
    }

    public List<Phase> phases() {
        return phases;
    }

    public EpochHistoryFacts withPhases(List<Phase> phases) {
        if (phases.isEmpty() && this.phases.isEmpty()) return this;
        return new EpochHistoryFacts(events, phases.stream().sorted(PHASE_ORDER).toList());
    }

    public boolean isEmpty() {
        return events.isEmpty() && phases.isEmpty();
    }

    /**
     * Committed native history only. EpochEventHistory permits 64 cutoff attempts per epoch
     * and five captures over the solve. A capture can follow the entire coarse receiver path.
     * EpochPlanform can end or keep at most one new lineage per owned support per epoch.
     * Rebinding the finishing flow does not start a new lineage.
     */
    public static long aprioriHistoryBytes(int ownedLeaves, AdaptiveDrainage.Profile profile, int latticeNodes,
                                           int epochs, String domain) {
        if (ownedLeaves < 0 || latticeNodes < 1 || epochs < 1 || epochs > 60 || domain.isEmpty()) {
            throw new IllegalArgumentException("invalid native history limits");
        }
        int cutoffs = Math.multiplyExact(64, epochs);
        int captures = 5;
        int events = Math.addExact(cutoffs, captures);
        int phases = Math.toIntExact(Math.min(Integer.MAX_VALUE, Math.multiplyExact((long) ownedLeaves, epochs)));
        long stations = Math.addExact(1L, profile.coarse() / 2);
        long captureStations = Math.min(Integer.MAX_VALUE / VERTEX_STRIDE, Math.addExact(1L, latticeNodes));
        // ErosionSolver uses one domain String for every epoch. Each UTF-16 unit needs at most
        // three UTF-8 bytes. Charge separate keys even when a phase borrows a receipt's key.
        long utf8 = Math.min(Integer.MAX_VALUE, Math.multiplyExact(3L, domain.length()));
        long bytes = Math.addExact(64L, Math.addExact(AdaptiveLeaves.arrayBytes(utf8), stringBytes(domain)));
        bytes = Math.addExact(bytes, AdaptiveFacts.listBytes(events));
        bytes = Math.addExact(bytes, AdaptiveFacts.listBytes(phases));
        bytes = Math.addExact(bytes, AdaptiveFacts.listBytes(Math.multiplyExact(2, events)));
        bytes = Math.addExact(bytes, Math.multiplyExact(48L + 96 + 32, events));
        bytes = Math.addExact(bytes, Math.multiplyExact(96L + 2 * 32, phases));
        long pairs = Math.addExact((long) phases, cutoffs);
        bytes = Math.addExact(bytes, Math.multiplyExact(pairs, geometryPairBytes(stations)));
        return Math.addExact(bytes, Math.multiplyExact(captures, geometryPairBytes(captureStations)));
    }

    private static long geometryPairBytes(long stations) {
        long vertices = AdaptiveLeaves.arrayBytes(Math.multiplyExact(stations, VERTEX_BYTES));
        return Math.multiplyExact(2L, Math.addExact(32L, vertices));
    }

    /**
     * Scratch per concurrent retained-size scan. Each event contributes a key, domain
     * and at most two archived spans. Each phase contributes two of each. Use zero
     * owned leaves for an event-only scan before the lineage pass. The scanner
     * still visits every reference once, including aliases across phases.
     */
    public static long aprioriHistoryIdentityBytes(int ownedLeaves, int epochs) {
        if (ownedLeaves < 0 || epochs < 1 || epochs > 60) throw new IllegalArgumentException("invalid history counts");
        long events = Math.addExact(Math.multiplyExact((long) EpochEventHistory.CUTOFF_ATTEMPTS, epochs),
            EpochEventHistory.MAX_CAPTURES);
        long phases = Math.multiplyExact((long) ownedLeaves, epochs);
        return identityBytes(Math.addExact(Math.multiplyExact(4L, events), Math.multiplyExact(6L, phases)));
    }

    public static long actualHistoryIdentityBytes(EpochHistoryFacts history) {
        return identityBytes(history.identityReferences());
    }

    private long identityReferences() {
        long keysAndSpans = Math.addExact(Math.multiplyExact(2L, events.size()), geometry.size());
        return Math.addExact(keysAndSpans, Math.multiplyExact(6L, phases.size()));
    }

    // JDK 21 default IdentityHashMap: the key and value share a paired table.
    // Insertion grows before 3 * size exceeds the array length. At the JDK
    // maximum the table cannot grow again. Include the old array during resize.
    private static long identityBytes(long count) {
        if (count == 0) return 0;
        long slots = 64;
        long needed = Math.min(1L << 30, Math.multiplyExact(3L, count));
        while (slots < needed) slots *= 2;
        long old = slots == 64 ? 0 : AdaptiveLeaves.arrayBytes(4 * slots);
        return Math.addExact(80 + old, AdaptiveLeaves.arrayBytes(8 * slots));
    }

    /** Count the frozen event and phase identities without changing the product or its lazy cache. */
    public static long actualHistoryBytes(EpochHistoryFacts history) { return history.bytes(); }

    long bytes() {
        if (this == EMPTY) return 0;
        long bytes = Math.addExact(64L, AdaptiveLeaves.arrayBytes(domain.length));
        bytes = Math.addExact(bytes, AdaptiveFacts.listBytes(events.size()));
        bytes = Math.addExact(bytes, AdaptiveFacts.listBytes(phases.size()));
        bytes = Math.addExact(bytes, AdaptiveFacts.listBytes(geometry.size()));
        // Event and EventReceipt, then Phase. Their keys, strings and archived spans can alias.
        bytes = Math.addExact(bytes, Math.multiplyExact(48L + 96, events.size()));
        bytes = Math.addExact(bytes, Math.multiplyExact(96L, phases.size()));
        if (isEmpty()) return bytes;
        // All three lists are frozen with List.copyOf. Keep the identity table as the only scan scratch.
        var seen = new IdentityHashMap<Object, Boolean>();
        for (int i = 0; i < events.size(); i++) {
            bytes = Math.addExact(bytes, keyBytes(seen, events.get(i).receipt().key()));
        }
        for (int i = 0; i < geometry.size(); i++) {
            bytes = Math.addExact(bytes, spanBytes(seen, geometry.get(i)));
        }
        for (int i = 0; i < phases.size(); i++) {
            var phase = phases.get(i);
            bytes = Math.addExact(bytes, keyBytes(seen, phase.earlierKey()));
            bytes = Math.addExact(bytes, keyBytes(seen, phase.laterKey()));
            bytes = Math.addExact(bytes, spanBytes(seen, (ArchivedSpan) phase.earlier()));
            bytes = Math.addExact(bytes, spanBytes(seen, (ArchivedSpan) phase.later()));
        }
        return bytes;
    }

    private static long keyBytes(IdentityHashMap<Object, Boolean> seen, EpochKey key) {
        if (seen.put(key, Boolean.TRUE) != null) return 0;
        return seen.put(key.domain(), Boolean.TRUE) != null ? 32L : Math.addExact(32L, stringBytes(key.domain()));
    }

    static long stringBytes(String domain) {
        // UTF-16 bounds both representations of the retained String, separately from its UTF-8 frame.
        return Math.addExact(32L, AdaptiveLeaves.arrayBytes(Math.multiplyExact(2L, domain.length())));
    }

    private static long spanBytes(IdentityHashMap<Object, Boolean> seen, ArchivedSpan span) {
        if (seen.put(span, Boolean.TRUE) != null) return 0;
        return Math.addExact(32L, AdaptiveLeaves.arrayBytes(Math.multiplyExact(8L, span.vertices.length)));
    }

    long encodedBytes() {
        long bytes = HEADER_BYTES + (long) domain.length + (long) events.size() * RECEIPT_BYTES
            + (long) phases.size() * PHASE_BYTES;
        for (var span : geometry) bytes = Math.addExact(bytes, ArchivedSpan.encodedBytes(span));
        for (var phase : phases) {
            bytes = Math.addExact(bytes, ArchivedSpan.encodedBytes(phase.earlier()));
            bytes = Math.addExact(bytes, ArchivedSpan.encodedBytes(phase.later()));
        }
        return bytes;
    }

    void write(DataOutputStream output) throws IOException {
        output.writeInt(events.size());
        output.writeInt(phases.size());
        output.writeInt(domain.length);
        output.writeInt(age);
        output.write(domain);
        for (var event : events) {
            var receipt = event.receipt();
            output.writeInt(receipt.key().epoch());
            output.writeByte(receipt.kind() == EventKind.CAPTURE ? 0 : 1);
            output.writeLong(receipt.id());
            output.writeLong(receipt.reachKey());
            output.writeLong(receipt.oldBasin());
            output.writeLong(receipt.newBasin());
            output.writeLong(receipt.oldOutlet());
            output.writeLong(receipt.newOutlet());
            output.writeLong(receipt.formerSpan());
            output.writeLong(receipt.currentSpan());
        }
        // Geometry is written once per key, in the order of first reference by the receipts.
        for (var span : geometry) span.write(output);
        for (var phase : phases) {
            output.writeLong(phase.reach());
            output.writeLong(phase.basin());
            output.writeInt(phase.earlierKey().epoch());
            output.writeInt(phase.laterKey().epoch());
            output.writeDouble(phase.earlierGrade());
            output.writeDouble(phase.laterGrade());
            output.writeDouble(phase.meanCutBlocks());
            output.writeDouble(phase.debitedCubicBlocks());
            ((ArchivedSpan) phase.earlier()).write(output);
            ((ArchivedSpan) phase.later()).write(output);
        }
    }

    static EpochHistoryFacts read(FactsInput input) throws IOException {
        if (input.remaining() < MIN_BYTES) throw new IllegalArgumentException("truncated event history");
        int count = input.getInt();
        int phaseCount = input.getInt();
        int domainBytes = input.getInt();
        int age = input.getInt();
        long phaseBytes = (long) phaseCount * MIN_PHASE_BYTES;
        long eventBytes = (long) count * RECEIPT_BYTES + (count == 0 ? 0 : MIN_GEOMETRY_BYTES);
        if (count < 0 || phaseCount < 0 || (count == 0 && phaseCount == 0) || domainBytes <= 0
            || domainBytes + eventBytes + phaseBytes > input.remaining()) {
            throw new IllegalArgumentException("invalid event history counts");
        }
        String domain;
        try {
            domain = input.utf8(domainBytes);
        } catch (CharacterCodingException failure) {
            throw new IllegalArgumentException("invalid event history domain", failure);
        }
        var receipts = new ArrayList<EventReceipt>(FactsInput.initialSize(count));
        var byKey = new LinkedHashMap<Long, ArchivedSpan>();
        for (int i = 0; i < count; i++) {
            var key = new EpochKey(domain, age, input.getInt());
            var kind = switch (input.get()) {
                case 0 -> EventKind.CAPTURE;
                case 1 -> EventKind.CUTOFF;
                default -> throw new IllegalArgumentException("invalid event history kind");
            };
            var receipt = new EventReceipt(key, input.getLong(), kind, input.getLong(),
                input.getLong(), input.getLong(), input.getLong(), input.getLong(), input.getLong(), input.getLong());
            receipts.add(receipt);
            byKey.put(receipt.formerSpan(), null);
            byKey.put(receipt.currentSpan(), null);
        }
        int remainingSpans = byKey.size();
        if ((long) remainingSpans * MIN_GEOMETRY_BYTES + phaseBytes > input.remaining()) {
            throw new IllegalArgumentException("truncated event history geometry");
        }
        for (var entry : byKey.entrySet()) {
            remainingSpans--;
            entry.setValue(ArchivedSpan.read(input, (long) remainingSpans * MIN_GEOMETRY_BYTES + phaseBytes));
        }
        var events = new ArrayList<Event>(count);
        for (var receipt : receipts) {
            events.add(new Event(receipt, byKey.get(receipt.formerSpan()), byKey.get(receipt.currentSpan())));
        }
        var phases = new ArrayList<Phase>(FactsInput.initialSize(phaseCount));
        for (int i = 0; i < phaseCount; i++) {
            long reach = input.getLong(), basin = input.getLong();
            var earlierKey = new EpochKey(domain, age, input.getInt());
            var laterKey = new EpochKey(domain, age, input.getInt());
            double earlierGrade = input.getDouble(), laterGrade = input.getDouble();
            double meanCutBlocks = input.getDouble(), debitedCubicBlocks = input.getDouble();
            long remainingPhases = (long) (phaseCount - i - 1) * MIN_PHASE_BYTES;
            var earlier = ArchivedSpan.read(input, remainingPhases + MIN_GEOMETRY_BYTES);
            var later = ArchivedSpan.read(input, remainingPhases);
            phases.add(new Phase(reach, basin, earlierKey, earlier, earlierGrade, laterKey, later, laterGrade,
                meanCutBlocks, debitedCubicBlocks));
        }
        return new EpochHistoryFacts(events, phases);
    }

    private static final class ArchivedSpan implements Span {
        private final double[] vertices;

        private ArchivedSpan(double[] vertices) {
            for (int i = 0; i < vertices.length; i++) {
                double value = vertices[i];
                if (i % 4 == 3 && Double.isNaN(value)) {
                    vertices[i] = Double.NaN;
                } else if (!Double.isFinite(value)) {
                    throw new IllegalArgumentException("nonfinite event history vertex");
                }
            }
            this.vertices = vertices;
        }

        static long encodedBytes(Span span) {
            return Integer.BYTES + (long) span.size() * VERTEX_BYTES;
        }

        void write(DataOutputStream output) throws IOException {
            output.writeInt(size());
            for (double value : vertices) output.writeDouble(value);
        }

        static ArchivedSpan read(FactsInput input, long remainingBytes) throws IOException {
            int size = input.getInt();
            if (size < 2 || (long) size * VERTEX_BYTES + remainingBytes > input.remaining()) {
                throw new IllegalArgumentException("invalid event history vertex count");
            }
            return new ArchivedSpan(input.doubles(Math.multiplyExact(size, VERTEX_STRIDE)));
        }

        static ArchivedSpan copyOf(Span source) {
            if (source instanceof ArchivedSpan archived) return archived;
            int size = Objects.requireNonNull(source, "history span").size();
            if (size < 2) throw new IllegalArgumentException("invalid event history span size");
            double[] vertices = new double[Math.multiplyExact(size, VERTEX_STRIDE)];
            for (int i = 0; i < size; i++) {
                int at = VERTEX_STRIDE * i;
                vertices[at] = source.x(i);
                vertices[at + 1] = source.z(i);
                vertices[at + 2] = source.ground(i);
                vertices[at + 3] = source.water(i);
            }
            return new ArchivedSpan(vertices);
        }

        @Override public int size() { return vertices.length / VERTEX_STRIDE; }
        @Override public double x(int vertex) { return vertices[VERTEX_STRIDE * vertex]; }
        @Override public double z(int vertex) { return vertices[VERTEX_STRIDE * vertex + 1]; }
        @Override public double ground(int vertex) { return vertices[VERTEX_STRIDE * vertex + 2]; }
        @Override public double water(int vertex) { return vertices[VERTEX_STRIDE * vertex + 3]; }
    }
}
