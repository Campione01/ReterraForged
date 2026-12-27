package raccoonman.reterraforged.world.worldgen.hydrology.v2;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.util.ArrayDeque;
import java.util.List;
import java.util.Objects;

/**
 * Reads the payload of AdaptiveFacts.readFrom from pieces that several threads bring in at once. Leaves and stored block rows go
 * straight to where the facts keep them. The sections behind the leaves are held until they have arrived. Everything is checked as in
 * readFrom.
 *
 * One coordinator calls all methods but put() and the steps, and hands the results of other threads over before it goes on.
 */
public final class AdaptiveFactsAssembly {
    /** So many bytes at the start of the payload are enough for begin(). */
    public static final int HEAD_BYTES = AdaptiveFacts.Head.CURRENT_BYTES;

    /** A part of the check. Any thread can run it, each once. */
    @FunctionalInterface
    public interface Step {
        void run() throws IOException;
    }

    private final AdaptiveFacts.Head head;
    private final long total, headEnd, leavesStart, middleStart;
    private final StoredForm.Header lattice;
    private final StoredPages frame, middle;
    private final FactsInput.Ints leaves;
    private final ArrayDeque<Step> steps = new ArrayDeque<>();
    private long arrived;
    private long corridorsEnd; // Within the middle, of the corridors seen so far.
    private int corridors, sections, batches;
    private long blocksStart; // The end of a payload without blocks. Zero until all corridors have been seen.
    private volatile BlockSection blocks; // Null until the place of the blocks is known, which is written before, and without blocks.

    private AdaptiveCoverage coverage;
    private LakeShoreRefinement shore;
    private List<FineCorridor.Span> spans;
    private EpochHistoryFacts history;
    private LandformFacts landforms;

    private AdaptiveFactsAssembly(AdaptiveFacts.Head head, long total, StoredForm.Header lattice) {
        this.head = head;
        this.total = total;
        this.lattice = lattice;
        boolean covered = head.leaves() != 0;
        headEnd = AdaptiveFacts.Head.bytes(head.version());
        leavesStart = headEnd + (covered ? AdaptiveCoverage.Frame.BYTES : 0);
        middleStart = headEnd + AdaptiveCoverage.encodedBytes(head.leaves());
        frame = new StoredPages(leavesStart - headEnd);
        leaves = covered ? new FactsInput.Ints(Math.multiplyExact(head.leaves(), AdaptiveCoverage.STRIDE)) : null;
        middle = new StoredPages(total - middleStart);
        corridorsEnd = head.shoreBytes();
        findBlocks(0);
    }

    /**
     * Takes the first HEAD_BYTES of a payload, or all of a shorter one. Null for a version that only readFrom reads. The lattice, or
     * null, is that of readFrom.
     */
    public static AdaptiveFactsAssembly begin(byte[] start, long total, StoredForm.Header lattice) throws IOException {
        if (total < 0 || total > Integer.MAX_VALUE) throw new IllegalArgumentException("invalid adaptive facts length");
        long given = Math.min(total, HEAD_BYTES);
        var head = AdaptiveFacts.Head.read(FactsInput.open(new ByteArrayInputStream(start), given), total - given);
        return head.version() >= AdaptiveFacts.LANDFORM_VERSION ? new AdaptiveFactsAssembly(head, total, lattice) : null;
    }

    /**
     * Bytes in front of this position can be put in any order and at once. Those behind it only in ascending order by one thread, with
     * arrived() after each piece. The position grows while the sections in front of the blocks arrive.
     */
    public long placeable() { return blocks == null && head.hasBlocks() ? middleStart + leastMiddle() : total; }

    /** Bytes that are held here and are no part of the finished facts. Final once everything is placeable. */
    public long scratchBytes() { return head.hasBlocks() ? leastMiddle() : total - middleStart; }

    /**
     * Bytes of block rows that are here until their steps are done, and of the runs behind them, which stay. Always 0 without a lattice,
     * where the facts keep both.
     */
    public long passingBytes() { return blocks == null ? 0 : blocks.passingBytes(); }

    private long leastMiddle() {
        return corridorsEnd + (long) (head.spans() - corridors) * AdaptiveFacts.MIN_SPAN_BYTES + head.historyBytes() + head.landformBytes();
    }

    /** Several threads can bring in different pieces at once. Each begins and ends at a multiple of four bytes or at the end. */
    public void put(long position, byte[] piece, int offset, int size) {
        Objects.checkFromIndexSize(offset, size, piece.length);
        long end = position + size;
        if (position < 0 || (position & 3) != 0 || end > total || (end & 3) != 0 && end != total) {
            throw new IllegalArgumentException("misplaced adaptive facts piece");
        }
        // While nobody knows where the blocks begin, their first bytes wait with the sections in front of them.
        long middleEnd = blocks == null ? total : blocksStart;
        long at = Math.max(position, headEnd), n = Math.min(end, leavesStart) - at;
        if (n > 0) {
            frame.put(at - headEnd, piece, offset + (int) (at - position), (int) n);
            at += n;
        }
        n = Math.min(end, middleStart) - at;
        if (n > 0) {
            leaves.put((int) ((at - leavesStart) / Integer.BYTES), piece, offset + (int) (at - position), (int) n / Integer.BYTES);
            at += n;
        }
        n = Math.min(end, middleEnd) - at;
        if (n > 0) {
            middle.put(at - middleStart, piece, offset + (int) (at - position), (int) n);
            at += n;
        }
        if (at < end) blocks.put(at - blocksStart, piece, offset + (int) (at - position), (int) (end - at));
    }

    /** All bytes in front of the end have been put. */
    public void arrived(long end) {
        if (end <= arrived) return;
        arrived = end;
        long there = end - middleStart;
        if (blocksStart == 0) findBlocks(there);
        if (sections == 0 && there >= 0) {
            sections = 1;
            if (leaves != null) steps.add(this::readCoverage);
        }
        if (sections == 1 && there >= head.shoreBytes()) {
            sections = 2;
            steps.add(() -> shore = AdaptiveFacts.readShore(middle.input(0, head.shoreBytes()), head));
        }
        if (blocksStart == 0) return;
        if (sections == 2 && there >= corridorsEnd) {
            sections = 3;
            steps.add(() -> spans = AdaptiveFacts.readCorridors(middle.input(head.shoreBytes(), corridorsEnd), head,
                total - middleStart - corridorsEnd));
        }
        if (sections == 3 && end >= blocksStart) {
            sections = 4;
            steps.add(this::readTerrain);
        }
        if (end <= blocksStart) return;
        blocks.arrived(end - blocksStart);
        for (int ready = blocks.ready(), size = blocks.stepBatches(); batches + size <= ready || end == total && batches < ready;) {
            int from = batches, to = Math.min(ready, from + size);
            steps.add(() -> {
                for (int batch = from; batch < to; batch++) blocks.check(batch);
            });
            batches = to;
        }
    }

    /** Only the corridors do not state their length. Goes from header to header as far as they have arrived. */
    private void findBlocks(long there) {
        while (corridors < head.spans()) {
            long body = corridorsEnd + AdaptiveFacts.SPAN_HEADER_BYTES;
            if (there < body) return;
            int stations = BlockFacts.integer(middle.pages, body - Integer.BYTES);
            corridorsEnd = body + head.corridorBytes(corridors, stations, total - middleStart - body);
            corridors++;
        }
        if (!head.hasBlocks()) {
            blocksStart = total;
            return;
        }
        long start = leastMiddle();
        var section = new BlockSection(total - middleStart - start, lattice);
        if (there > start) {
            byte[] early = new byte[Math.toIntExact(there - start)];
            for (int i = 0; i < early.length; i++) early[i] = (byte) BlockFacts.octet(middle.pages, start + i);
            section.put(0, early, 0, early.length);
        }
        blocksStart = middleStart + start;
        blocks = section;
    }

    private void readCoverage() throws IOException {
        coverage = AdaptiveCoverage.Frame.read(frame.input(0, AdaptiveCoverage.Frame.BYTES), head.leaves()).coverage(leaves);
    }

    private void readTerrain() throws IOException {
        var input = middle.input(corridorsEnd, blocksStart - middleStart);
        history = AdaptiveFacts.readHistory(input, head);
        landforms = AdaptiveFacts.readLandforms(input, head, history);
        if (input.hasRemaining()) throw AdaptiveFacts.trailing();
    }

    /** The next part that can be checked, in the order of the payload, or null while none can. */
    public Step nextStep() { return steps.poll(); }

    /** After all bytes have arrived and all steps are done. */
    public AdaptiveFacts finish() {
        if (arrived != total || !steps.isEmpty()) throw new IllegalStateException("unfinished adaptive facts");
        return AdaptiveFacts.of(shore, spans, coverage, history, landforms, blocks == null ? BlockFacts.EMPTY : blocks.finish());
    }
}
