package raccoonman.reterraforged.world.worldgen.hydrology.v2;

import java.util.function.LongConsumer;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.AdaptiveDrainage.Crossing;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.AdaptiveDrainage.GraphAdmission;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.AdaptiveDrainage.Leaf;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.AdaptiveDrainage.Reason;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.AdaptiveDrainage.Refusal;

/** Directed arcs in contact order. The smaller endpoint owns a contiguous range of arc IDs. */
final class CompactAdaptiveGraph {
    static final int END = Integer.MAX_VALUE;
    // The graph also holds eleven scalar counters. Allow for their aligned storage
    // and the twelve counts and two byte totals published together at graphReady.
    private static final int GRAPH_BYTES = 160 + 48 + 64;
    private static final int MAX_EDGES = Integer.MAX_VALUE - 8;
    private static final int MAX_PAGE_SIZE = 1 << 15;
    static final int CHECKPOINT_SHIFT = 6;
    private static final int IRREGULAR_DIRECTIONS = 1 << 30;
    static final int CHECKPOINT_ANCHOR = IRREGULAR_DIRECTIONS - 1;
    private static final int FIXED_BIT = 1 << 20;
    private static final int PORT_BIT = 1 << 21;
    static final int CROSS_BITS = 22;
    static final int CROSS_MASK = (1 << CROSS_BITS) - 1;
    static final int WIDE_ANCHOR = (1 << (32 - CROSS_BITS)) - 1;
    private static final int OTHER = 0, GEOMETRY = 1, ELEVATION = 2;

    private final AdaptiveLeaves leaves;
    private final AdaptiveArcStorage storage;
    private final long storageBytes;
    private final int pageShift;
    private final int pageMask;
    private final boolean directionHints;
    private final Page[] pages;
    private final AdaptiveOffsetPages anchorStart;
    private final AdaptiveOffsetPages largerInStart;
    private final AdaptiveOffsetPages largerOutStart;
    private AdaptiveIntPages largerIn;
    private AdaptiveIntPages largerOut;
    private AdaptiveIncidenceIndex sharedIncidence;
    private ArcWindow window;
    private int pageCount;
    private int spilledPages;
    private int edges;
    private int ownedLeaves, seaTerminals, foreignTerminals, unownedTerminals, partitionTerminals;
    private int terminalSources, ownedPairs, portSources, mutableEdges, mutablePortEdges, donorPairs;
    private int floodPages;
    private long floodPageBytes, floodPagePayload;
    private int crossingPages;
    private long crossingPageBytes;

    private CompactAdaptiveGraph(AdaptiveLeaves leaves, AdaptiveArcStorage storage, long storageBytes, boolean shared) {
        this.leaves = leaves;
        this.storage = storage;
        this.storageBytes = storageBytes;
        int nodes = leaves.size();
        directionHints = nodes <= IRREGULAR_DIRECTIONS;
        pageShift = pageShift(nodes);
        pageMask = (1 << pageShift) - 1;
        pages = new Page[directoryLength(nodes, pageShift)];
        anchorStart = new AdaptiveOffsetPages(nodes + 1L);
        largerInStart = new AdaptiveOffsetPages(nodes + 1L);
        largerOutStart = shared ? null : new AdaptiveOffsetPages(nodes + 1L);
    }

    private static int pageShift(int nodes) {
        return 31 - Integer.numberOfLeadingZeros(Math.max(1, Math.min(MAX_PAGE_SIZE, nodes)));
    }

    static int pageSize(int nodes) {
        return 1 << pageShift(nodes);
    }

    private static int pageCount(long slots, int shift) {
        return (int) ((slots + (1L << shift) - 1) >>> shift);
    }

    private static int directoryLength(int nodes, int shift) {
        // Each contact includes at least one rectangle corner. At most three other rectangles
        // meet at each of a leaf's four corners, with at most two directed arcs per contact.
        long limit = Math.min((long) nodes * (nodes - 1), 24L * nodes);
        return pageCount(Math.min(limit, MAX_EDGES), shift);
    }

    private static final class Page {
        AdaptiveContactWindow contacts;
        AdaptiveFloodPage flood;
        AdaptiveCrossingPalette crossings;
        int[] other;       // The sign marks a larger -> smaller arc.
        int[] geometry;    // Lower bits describe the crossing, upper bits identify the smaller leaf.
        float[] elevation;
        final int[] anchorBase;

        Page(int size, Page reusable) {
            anchorBase = new int[pageCount(size, CHECKPOINT_SHIFT)];
            if (reusable == null) {
                other = new int[size];
                geometry = new int[size];
                elevation = new float[size];
            } else {
                other = reusable.other;
                geometry = reusable.geometry;
                elevation = reusable.elevation;
                reusable.releaseColumns();
            }
        }

        void releaseColumns() {
            other = null;
            geometry = null;
            elevation = null;
        }
    }

    interface ArcWindow {
        long retainedBytes();
        long payloadBytes();
        int word(int edge, int column);
        default long pair(int edge, int first, int second) {
            return ((long) word(edge, first) << 32) | Integer.toUnsignedLong(word(edge, second));
        }
    }

    /** Compatibility window for column-oriented adapters. Each scalar is copied under its stripe lock. */
    private static final class ReadWindow implements ArcWindow {
        private static final int MAX_CACHED_EDGES = 4096 * AdaptiveArcStorage.READ_BLOCK_EDGES;
        private static final int MAX_STRIPES = 16;
        private final AdaptiveArcStorage storage;
        private final Stripe[] stripes;
        private final int shift, mask, stripeShift;
        private final int[] other, geometry;
        private final float[] elevation;
        private final long retainedBytes, payloadBytes;

        static int slots(int edges, int shift) {
            return Integer.highestOneBit(Math.min(MAX_CACHED_EDGES, edges) >>> shift);
        }

        private static int stripes(int slots) { return Math.min(MAX_STRIPES, Math.max(1, slots / 4)); }

        static long bytes(int slots, int shift) {
            int stripes = stripes(slots), lines = slots / stripes, sets = Math.max(1, lines / 4);
            return 256 + AdaptiveLeaves.arrayBytes(8L * stripes) + 3 * AdaptiveLeaves.arrayBytes(4L << shift)
                + stripes * (128 + AdaptiveLeaves.arrayBytes(4L * lines) + AdaptiveLeaves.arrayBytes(sets)
                    + 3 * AdaptiveLeaves.arrayBytes((4L * lines) << shift));
        }

        ReadWindow(AdaptiveArcStorage storage, int slots, int shift, SolveControl control) {
            this.storage = storage;
            this.shift = shift;
            int size = 1 << shift;
            mask = size - 1;
            stripes = new Stripe[stripes(slots)];
            stripeShift = Integer.numberOfTrailingZeros(stripes.length);
            int lines = slots / stripes.length;
            retainedBytes = bytes(slots, shift);
            payloadBytes = 12L * size * (slots + 1) + 4L * slots + stripes.length * Math.max(1, lines / 4);
            other = new int[size];
            geometry = new int[size];
            elevation = new float[size];
            for (int i = 0; i < stripes.length; i++) {
                control.check();
                stripes[i] = new Stripe(lines, size);
            }
        }

        @Override public long retainedBytes() { return retainedBytes; }
        @Override public long payloadBytes() { return payloadBytes; }

        @Override public int word(int edge, int column) {
            int block = edge >>> shift;
            int hash = block ^ (block >>> 10);
            return stripes[hash & (stripes.length - 1)].word(block, hash >>> stripeShift, edge & mask, column);
        }

        private final class Stripe {
            final int[] blocks, others, geometries;
            final float[] elevations;
            final byte[] nextWay;
            final int ways;
            int hotBlock = -1, hotOffset;

            Stripe(int lines, int size) {
                ways = Math.min(4, lines);
                blocks = new int[lines];
                java.util.Arrays.fill(blocks, -1);
                nextWay = new byte[lines / ways];
                others = new int[lines * size];
                geometries = new int[lines * size];
                elevations = new float[lines * size];
            }

            synchronized int word(int block, int hash, int within, int column) {
                if (hotBlock != block) {
                    hotOffset = load(block, hash & (nextWay.length - 1)) << shift;
                    hotBlock = block;
                }
                int at = hotOffset + within;
                return switch (column) {
                    case OTHER -> others[at];
                    case GEOMETRY -> geometries[at];
                    default -> Float.floatToRawIntBits(elevations[at]);
                };
            }

            private int load(int block, int set) {
                int first = set * ways;
                for (int i = first; i < first + ways; i++) {
                    if (blocks[i] == block) return i;
                }
                int way = nextWay[set], line = first + way;
                int offset = line << shift;
                synchronized (ReadWindow.this) {
                    storage.read(block << shift, other, geometry, elevation);
                    System.arraycopy(other, 0, others, offset, other.length);
                    System.arraycopy(geometry, 0, geometries, offset, geometry.length);
                    System.arraycopy(elevation, 0, elevations, offset, elevation.length);
                }
                blocks[line] = block;
                nextWay[set] = (byte) ((way + 1) & (ways - 1));
                return line;
            }
        }
    }

    static final class Builder {
        private static final int DIRECT = 1, PORT = 2;
        private final CompactAdaptiveGraph graph;
        private final LongConsumer admission;
        private final long contactBytes;
        private final long contactPayload;
        private boolean accepting;
        private int incomingEdges, previousForward = -1, sourceFlags;

        Builder(AdaptiveLeaves leaves, AdaptiveArcStorage storage, LongConsumer admission, long contactBytes, long contactPayload) {
            this.admission = admission;
            this.contactBytes = contactBytes;
            this.contactPayload = contactPayload;
            long storageBytes = storage == null ? 0 : storage.workspaceBytes();
            if (storageBytes < 0) throw new IllegalArgumentException("negative adaptive arc storage workspace");
            boolean shared = storage instanceof AdaptiveArcStorage.Packed && AdaptiveIncidenceIndex.fitsLegacyIndex(leaves.size());
            GraphAdmission.reserve(admission, Math.addExact(contactBytes + initialBytes(leaves.size(), shared), storageBytes), contactPayload);
            graph = new CompactAdaptiveGraph(leaves, storage, storageBytes, shared);
            accepting = storage != null;
        }

        boolean beginLeaf(int node) {
            // Earlier contacts could already have certified reverse arcs from this leaf.
            // Take its two flags before the anchor slot becomes a permanent edge offset.
            sourceFlags = graph.anchorStart.get(node);
            graph.anchorStart.set(node, graph.edges);
            previousForward = -1;
            if (graph.leaves.owned(node) != 0) graph.ownedLeaves++;
            else switch (graph.leaves.terminal(node)) {
                case NONE -> { return false; }
                case SEA -> graph.seaTerminals++;
                case FOREIGN_FIXED -> graph.foreignTerminals++;
                case UNOWNED_FIXED -> graph.unownedTerminals++;
                case AUTHORIZED_PARTITION -> graph.partitionTerminals++;
            }
            return true;
        }

        void ownedPair(boolean donor) {
            graph.ownedPairs++;
            if (donor) graph.donorPairs++;
        }

        private void countSource(int from, int to, boolean terminal, boolean port) {
            if (!terminal && !port) return;
            // The smaller endpoint is the current anchor. Larger sources have no
            // offset yet, so their pending flags can use the existing directory.
            int prior = from < to ? sourceFlags : graph.anchorStart.get(from);
            int flags = prior | (terminal ? DIRECT : 0) | (port ? PORT : 0);
            if (prior == flags) return;
            if (from < to) sourceFlags = flags;
            else graph.anchorStart.set(from, flags);
            if (terminal && (prior & DIRECT) == 0) graph.terminalSources++;
            if (port && (prior & PORT) == 0) graph.portSources++;
        }

        void add(int from, int to, Leaf fromLeaf, Crossing crossing, boolean port) {
            add(from, to, fromLeaf, crossing, port, graph.leaves.owned(to) == 0);
        }

        void add(int from, int to, Leaf fromLeaf, Crossing crossing, boolean port, boolean terminal) {
            int edge = graph.edges;
            if (edge == MAX_EDGES) throw new Refusal(Reason.NODE_LIMIT, "too many directed adaptive contacts");
            int slot = edge & graph.pageMask;
            if (slot == 0) {
                Page reusable = appendLastPage();
                long growth = graph.pageHeaderBytes() + (reusable == null ? graph.columnBytes() : 0);
                GraphAdmission.reserve(admission, contactBytes + graph.retainedBytes() + growth,
                    contactPayload + graph.payloadBytes());
                graph.pages[graph.pageCount++] = new Page(graph.pageMask + 1, reusable);
                if (reusable != null) graph.spilledPages++;
            }
            Page page = graph.pages[edge >>> graph.pageShift];
            int checkpoint = slot >>> CHECKPOINT_SHIFT;
            int anchor = Math.min(from, to);
            boolean incoming = from > to;
            if ((slot & ((1 << CHECKPOINT_SHIFT) - 1)) == 0) {
                page.anchorBase[checkpoint] = anchor | (graph.directionHints && incoming ? Integer.MIN_VALUE : 0);
            } else if (graph.directionHints && (((page.anchorBase[checkpoint] < 0) ^ ((slot & 1) != 0)) != incoming)) {
                page.anchorBase[checkpoint] |= IRREGULAR_DIRECTIONS;
            }
            // A long run of inactive leaves can make this delta wide. The exact owner is still in anchorStart.
            int base = page.anchorBase[checkpoint];
            int delta = Math.min(WIDE_ANCHOR, anchor - (graph.directionHints ? base & CHECKPOINT_ANCHOR : base));
            page.geometry[slot] = packCrossing(fromLeaf, crossing, port) | (delta << CROSS_BITS);
            page.elevation[slot] = crossing.elevation();
            countSource(from, to, terminal, port);
            if (!crossing.fixed()) {
                graph.mutableEdges++;
                if (port) graph.mutablePortEdges++;
            }
            if (from < to) {
                page.other[slot] = to;
                increment(graph.largerInStart, to + 1);
                incomingEdges++;
                previousForward = to;
            } else {
                page.other[slot] = ~from;
                if (graph.largerOutStart != null) increment(graph.largerOutStart, from + 1);
                else if (previousForward != from) increment(graph.largerInStart, from + 1);
                previousForward = -1;
            }
            graph.edges++;
        }

        /** A declined append leaves the last page in heap and all previous acknowledgements intact. */
        private Page appendLastPage() {
            if (!accepting || graph.pageCount == 0) return null;
            int last = graph.pageCount - 1;
            Page page = graph.pages[last];
            accepting = graph.storage.append(last << graph.pageShift, page.other, page.geometry, page.elevation);
            return accepting ? page : null;
        }

        CompactAdaptiveGraph finish(SolveControl control) {
            if ((graph.edges & graph.pageMask) == 0) {
                Page last = appendLastPage();
                if (last != null) {
                    last.releaseColumns();
                    graph.spilledPages++;
                }
            }
            int nodes = graph.leaves.size();
            graph.anchorStart.set(nodes, graph.edges);
            boolean shared = graph.largerOutStart == null;
            for (int node = 0; node < nodes; node++) {
                if ((node & 4095) == 0) control.check();
                graph.largerInStart.set(node + 1, graph.largerInStart.get(node + 1) + graph.largerInStart.get(node));
                if (!shared) graph.largerOutStart.set(node + 1, graph.largerOutStart.get(node + 1) + graph.largerOutStart.get(node));
            }
            int entries = graph.largerInStart.get(nodes);
            int outgoing = graph.edges - incomingEdges;
            // Point location and perimeter scratch have been released. Only the larger endpoint
            // needs an explicit incidence, even if only one of the two directions was certified.
            long indexBytes = shared ? AdaptiveIncidenceIndex.directoryBytes(entries)
                : AdaptiveIntPages.bytes(entries) + AdaptiveIntPages.bytes(outgoing);
            int readSize = graph.storage == null ? AdaptiveArcStorage.READ_BLOCK_EDGES : graph.storage.readBlockEdges();
            if (readSize <= 0 || Integer.bitCount(readSize) != 1) throw new IllegalArgumentException("invalid adaptive arc read unit");
            int readShift = Math.min(graph.pageShift, Integer.numberOfTrailingZeros(readSize));
            AdaptiveArcStorage.Packed packed = graph.storage instanceof AdaptiveArcStorage.Packed p ? p : null;
            if (packed != null) readShift = AdaptivePackedArcWindow.sectorShift(graph.pageShift, readShift);
            int stored = graph.spilledPages << graph.pageShift;
            int slots = ReadWindow.slots(stored, readShift);
            long windowBytes = slots == 0 ? 0 : packed == null ? ReadWindow.bytes(slots, readShift) : AdaptivePackedArcWindow.bytes(slots, readShift);
            GraphAdmission.reserve(admission, 64 + graph.leaves.retainedBytes() + graph.retainedBytes() + indexBytes + windowBytes,
                graph.leaves.payloadBytes() + graph.payloadBytes());
            if (slots != 0) graph.window = packed == null ? new ReadWindow(graph.storage, slots, readShift, control)
                : new AdaptivePackedArcWindow(packed, stored, slots, readShift, control);
            if (shared) {
                graph.sharedIncidence = new AdaptiveIncidenceIndex(entries);
                sharedContacts(nodes, true, control);
                rewindOffsets(nodes, control);
                long wordCount = graph.sharedIncidence.layout(control);
                GraphAdmission.reserve(admission, 64 + graph.leaves.retainedBytes() + graph.retainedBytes() + AdaptiveIntPages.bytes(wordCount),
                    graph.leaves.payloadBytes() + graph.payloadBytes());
                graph.sharedIncidence.allocate(wordCount);
                sharedContacts(nodes, false, control);
            } else {
                graph.largerIn = new AdaptiveIntPages(entries);
                graph.largerOut = new AdaptiveIntPages(outgoing);
                for (int edge = 0; edge < graph.edges; edge++) {
                    if ((edge & 4095) == 0) {
                        control.check();
                        AdaptiveBootstrapProgress.advance(control, 55, 61, edge, graph.edges);
                    }
                    int other = graph.taggedOther(edge);
                    if (other < 0) graph.largerOut.set(increment(graph.largerOutStart, ~other), edge);
                    else graph.largerIn.set(increment(graph.largerInStart, other), edge);
                }
            }
            rewindOffsets(nodes, control);
            AdaptiveBootstrapProgress.complete(control, 61);
            if (packed != null && graph.spilledPages != 0) {
                AdaptiveOffsetPages.seal(graph.anchorStart, graph.largerInStart, graph.indexAllowance(incomingEdges),
                    workspace -> graph.admitProjection(packed, control, admission, workspace, 0), control);
                graph.installFloodPages(control, admission, incomingEdges);
            }
            return graph;
        }

        private void sharedContacts(int nodes, boolean measure, SolveControl control) {
            for (int node = 0; node < nodes; node++) {
                if ((node & 4095) == 0) {
                    control.check();
                    AdaptiveBootstrapProgress.advance(control, measure ? 55 : 58, measure ? 58 : 61, node, nodes);
                }
                int edge = graph.anchorStart.get(node), end = graph.anchorStart.get(node + 1);
                while (edge < end) {
                    if ((edge & 4094) == 0) control.check();
                    int firstEdge = edge++, other = graph.taggedOther(firstEdge);
                    int direction;
                    if (other < 0) {
                        other = ~other;
                        direction = AdaptiveIncidenceIndex.OUT_ONLY;
                    } else if (edge < end && graph.taggedOther(edge) == ~other) {
                        edge++;
                        direction = AdaptiveIncidenceIndex.BOTH;
                    } else {
                        direction = AdaptiveIncidenceIndex.IN_ONLY;
                    }
                    int at = increment(graph.largerInStart, other);
                    if (measure) graph.sharedIncidence.measure(at, firstEdge, direction);
                    else graph.sharedIncidence.put(at, firstEdge, direction);
                }
            }
        }

        private void rewindOffsets(int nodes, SolveControl control) {
            // Reuse prefix offsets as insertion cursors, then recover the start of every slice.
            for (int i = nodes; i > 0; i--) {
                if ((i & 4095) == 0) control.check();
                graph.largerInStart.set(i, graph.largerInStart.get(i - 1));
                if (graph.largerOutStart != null) graph.largerOutStart.set(i, graph.largerOutStart.get(i - 1));
            }
            graph.largerInStart.set(0, 0);
            if (graph.largerOutStart != null) graph.largerOutStart.set(0, 0);
        }

        private static int increment(AdaptiveOffsetPages table, int slot) {
            int previous = table.get(slot);
            table.set(slot, previous + 1);
            return previous;
        }
    }

    int edgeCount() {
        return edges;
    }

    int ownedLeaves() { return ownedLeaves; }
    int seaTerminals() { return seaTerminals; }
    int foreignTerminals() { return foreignTerminals; }
    int unownedTerminals() { return unownedTerminals; }
    int partitionTerminals() { return partitionTerminals; }
    int terminalSources() { return terminalSources; }
    int ownedPairs() { return ownedPairs; }
    int portSources() { return portSources; }
    int mutableEdges() { return mutableEdges; }
    int mutablePortEdges() { return mutablePortEdges; }
    int donorPairs() { return donorPairs; }

    boolean residentContacts() { return crossingPages == spilledPages; }

    // Once every stored page has both projections, no arc access needs the transfer window again.
    AdaptivePackedArcWindow routeWindow() {
        return residentContacts() && window instanceof AdaptivePackedArcWindow packed
            && packed.fitsRoutes(edges) ? packed : null;
    }

    /** Reinvest only storage removed from the old incidence tables. Both the bound and the live
     * payload must fit, including the single checked transfer buffer during construction. */
    private void installFloodPages(SolveControl control, LongConsumer admission, int incomingEdges) {
        if (!(storage instanceof AdaptiveArcStorage.Packed packed) || spilledPages == 0
                || !directionHints || pageShift < CHECKPOINT_SHIFT) return;
        int size = pageMask + 1;
        if (packed instanceof AdaptiveArcStorage.Windowed mapped && installWindows(mapped, control, admission, incomingEdges)) return;
        long bufferSize = AdaptiveLeaves.arrayBytes(12L * size);
        long allowance = indexAllowance(incomingEdges) - bufferSize;
        if (allowance <= 0) return;

        byte[] raw = null;
        for (int i = 0; i < spilledPages; i++) {
            control.check();
            AdaptiveBootstrapProgress.advance(control, 61, 63, i, spilledPages);
            long room = Math.min(allowance - floodPageBytes, AdaptiveFloodPage.limitBytes(size));
            if (room <= 0) break;
            if (!admitProjection(packed, control, admission, bufferSize + room, raw == null ? 0L : raw.length)) break;
            if (raw == null) raw = new byte[12 * size];
            packed.readPacked(i << pageShift, size, raw);
            Page page = pages[i];
            AdaptiveFloodPage flood = AdaptiveFloodPage.encode(raw, page.anchorBase, room);
            if (flood == null) break;
            page.flood = flood;
            floodPageBytes += flood.bytes();
            floodPagePayload += flood.payload();
            floodPages++;
        }
        // Random flood reads have priority. With a complete flood projection use any remaining
        // index savings for pass proofs, selected donor ports and their exact crossing coordinates.
        if (raw != null && floodPages == spilledPages) installCrossings(packed, raw, allowance, control, admission);
    }

    private boolean installWindows(AdaptiveArcStorage.Windowed storage, SolveControl control, LongConsumer admission,
                                   int incomingEdges) {
        int size = pageMask + 1;
        long bytes = AdaptiveContactWindow.bytes(size);
        long total = Math.multiplyExact(bytes, spilledPages);
        if (total > indexAllowance(incomingEdges) || !admitProjection(storage, control, admission, total, 0)) return false;
        for (int i = 0; i < spilledPages; i++) {
            control.check();
            AdaptiveBootstrapProgress.advance(control, 61, 65, i, spilledPages);
            var data = storage.verifiedWindow(i << pageShift, size);
            if (data == null && i == 0) return false;
            pages[i].contacts = AdaptiveContactWindow.open(data, size);
        }
        floodPages = crossingPages = spilledPages;
        floodPageBytes = total;
        floodPagePayload = Math.multiplyExact(AdaptiveContactWindow.payload(size), spilledPages);
        return true;
    }

    private void installCrossings(AdaptiveArcStorage.Packed packed, byte[] raw, long allowance,
                                  SolveControl control, LongConsumer admission) {
        int size = pageMask + 1;
        long encoderBytes = AdaptiveCrossingPalette.Encoder.workspaceBytes(size);
        long workspace = AdaptiveLeaves.arrayBytes(raw.length) + encoderBytes;
        if (allowance - floodPageBytes < encoderBytes || !admitProjection(packed, control, admission, workspace, raw.length)) return;
        var encoder = new AdaptiveCrossingPalette.Encoder(size);
        for (int i = 0; i < floodPages; i++) {
            control.check();
            AdaptiveBootstrapProgress.advance(control, 63, 65, i, floodPages);
            packed.readPacked(i << pageShift, size, raw);
            long bytes = encoder.index(raw);
            if (encoderBytes + bytes > allowance - floodPageBytes
                    || !admitProjection(packed, control, admission, workspace + bytes, raw.length + encoder.payload())) break;
            var projection = encoder.finish();
            pages[i].crossings = projection;
            floodPageBytes += bytes;
            floodPagePayload += projection.payload();
            crossingPageBytes += bytes;
            crossingPages++;
        }
    }

    private boolean admitProjection(AdaptiveArcStorage.Packed packed, SolveControl control, LongConsumer admission,
                                    long workspace, long liveScratch) {
        try {
            AdaptiveDrainage.AllocationAdmission.optional(admission, 64 + leaves.retainedBytes() + retainedBytes() + workspace,
                leaves.payloadBytes() + payloadBytes() + liveScratch);
            return true;
        } catch (RuntimeException failure) {
            if (!packed.projectionShortage(failure)) throw failure;
            control.check();
            return false;
        }
    }

    private int checkpointAnchor(Page page, int slot) { return page.anchorBase[slot >>> CHECKPOINT_SHIFT] & CHECKPOINT_ANCHOR; }

    private int floodAnchor(int edge, Page page, int slot) {
        if (page.contacts != null) return anchor(edge, page.contacts.geometry(slot));
        int first = checkpointAnchor(page, slot);
        int delta = page.flood.anchorDelta(slot);
        if (delta >= 0) return first + delta;
        int nextGroup = (slot >>> CHECKPOINT_SHIFT) + 1;
        int high = nextGroup < page.anchorBase.length
            ? (page.anchorBase[nextGroup] & CHECKPOINT_ANCHOR) + 1 : leaves.size();
        return searchAnchor(edge, first, high);
    }

    private int taggedOther(int edge) {
        Page page = pages[edge >>> pageShift];
        int slot = edge & pageMask;
        if (page.contacts != null) return page.contacts.taggedOther(slot);
        if (page.flood != null) {
            int other = checkpointAnchor(page, slot) + (int) (page.flood.otherAndPass(slot) >>> 32);
            return page.flood.incoming(slot) ? ~other : other;
        }
        return page.other != null ? page.other[slot] : window.word(edge, OTHER);
    }

    private int geometry(int edge) {
        Page page = pages[edge >>> pageShift];
        if (page.contacts != null) return page.contacts.geometry(edge & pageMask);
        int[] geometry = page.geometry;
        return geometry != null ? geometry[edge & pageMask] : window.word(edge, GEOMETRY);
    }

    private int anchor(int edge, int geometry) {
        Page page = pages[edge >>> pageShift];
        int slot = edge & pageMask;
        int base = page.anchorBase[slot >>> CHECKPOINT_SHIFT];
        if (directionHints) base &= CHECKPOINT_ANCHOR;
        int delta = geometry >>> CROSS_BITS;
        if (delta != WIDE_ANCHOR) return base + delta;
        return searchAnchor(edge, base + WIDE_ANCHOR, leaves.size());
    }

    private int searchAnchor(int edge, int low, int high) {
        while (low + 1 < high) {
            int middle = low + ((high - low) >>> 1);
            if (anchorStart.get(middle) <= edge) low = middle;
            else high = middle;
        }
        return low;
    }

    int from(int edge) {
        int other = taggedOther(edge);
        return other < 0 ? ~other : smaller(edge);
    }

    int to(int edge) {
        int other = taggedOther(edge);
        return other < 0 ? smaller(edge) : other;
    }

    private int smaller(int edge) {
        Page page = pages[edge >>> pageShift];
        return page.flood != null ? floodAnchor(edge, page, edge & pageMask) : anchor(edge, geometry(edge));
    }

    /** High word is the logical source, low word the logical target. */
    long endpoints(int edge) {
        Page page = pages[edge >>> pageShift];
        int at = edge & pageMask;
        if (page.contacts != null) {
            int other = page.contacts.taggedOther(at), smaller = anchor(edge, page.contacts.geometry(at));
            return other < 0 ? pack(~other, smaller) : pack(smaller, other);
        }
        if (page.flood != null) {
            int other = taggedOther(edge), smaller = floodAnchor(edge, page, at);
            return other < 0 ? pack(~other, smaller) : pack(smaller, other);
        }
        long words = page.other == null ? window.pair(edge, OTHER, GEOMETRY) : pack(page.other[at], page.geometry[at]);
        int other = (int) (words >>> 32), smaller = anchor(edge, (int) words);
        return other < 0 ? pack(~other, smaller) : pack(smaller, other);
    }

    /** In an incidence traversal the cursor sign identifies which endpoint the caller already knows. */
    long adjacentPass(int edge, int cursor) {
        Page page = pages[edge >>> pageShift];
        int at = edge & pageMask;
        if (page.contacts != null) {
            int tagged = page.contacts.taggedOther(at);
            int neighbor = cursor < 0 ? anchor(edge, page.contacts.geometry(at)) : tagged ^ (tagged >> 31);
            return pack(neighbor, page.contacts.passBits(at));
        }
        if (page.flood != null) {
            long words = page.flood.otherAndPass(at);
            int neighbor = cursor < 0 ? floodAnchor(edge, page, at) : checkpointAnchor(page, at) + (int) (words >>> 32);
            return pack(neighbor, (int) words);
        }
        long words = page.other == null ? window.pair(edge, cursor < 0 ? GEOMETRY : OTHER, ELEVATION)
            : pack(cursor < 0 ? page.geometry[at] : page.other[at], Float.floatToRawIntBits(page.elevation[at]));
        int tagged = (int) (words >>> 32);
        int adjacent = cursor < 0 ? anchor(edge, tagged) : tagged ^ (tagged >> 31);
        return pack(adjacent, (int) words);
    }

    long crossingElevation(int edge) {
        Page page = pages[edge >>> pageShift];
        int at = edge & pageMask;
        if (page.contacts != null) return page.contacts.profile(at);
        if (page.crossings != null) return pack(page.crossings.get(at), (int) page.flood.otherAndPass(at));
        long words = page.other == null ? window.pair(edge, GEOMETRY, ELEVATION)
            : pack(page.geometry[at], Float.floatToRawIntBits(page.elevation[at]));
        return words & (((long) CROSS_MASK << 32) | 0xffff_ffffL);
    }

    /** Same unordered endpoints and raw height as the preceding arc, with its own non-fixed crossing. */
    boolean repeatsMutableContact(int edge) {
        Page page = pages[edge >>> pageShift];
        int at = edge & pageMask;
        if (page.contacts != null) return page.contacts.repeatsContact(at) && !packedFixed(page.contacts.geometry(at));
        return page.crossings != null && page.flood.repeatsContact(at) && !packedFixed(page.crossings.get(at));
    }

    /** Copy the certified profile and return both endpoints of a mutable contact. Fixed contacts need neither endpoint. */
    long proofContact(int edge, int[] geometry, int[] heights, int out) {
        Page page = pages[edge >>> pageShift];
        if (page.contacts != null) {
            int at = edge & pageMask;
            int raw = page.contacts.geometry(at);
            geometry[out] = raw & CROSS_MASK;
            heights[out] = page.contacts.passBits(at);
            if (packedFixed(raw)) return -1L;
            int tagged = page.contacts.taggedOther(at), smaller = anchor(edge, raw);
            return tagged < 0 ? pack(~tagged, smaller) : pack(smaller, tagged);
        }
        if (page.crossings == null) {
            long profile = crossingElevation(edge);
            geometry[out] = (int) (profile >>> 32);
            heights[out] = (int) profile;
            return packedFixed(geometry[out]) ? -1L : endpoints(edge);
        }
        int at = edge & pageMask;
        int packed = page.crossings.get(at);
        long words = page.flood.otherAndPass(at);
        geometry[out] = packed;
        heights[out] = (int) words;
        if (packedFixed(packed)) return -1L;
        int larger = checkpointAnchor(page, at) + (int) (words >>> 32);
        int smaller = floodAnchor(edge, page, at);
        return page.flood.incoming(at) ? pack(larger, smaller) : pack(smaller, larger);
    }

    private static long pack(int high, int low) { return ((long) high << 32) | Integer.toUnsignedLong(low); }

    double distance(int edge) {
        return distance(from(edge), to(edge));
    }

    double distance(int from, int to) {
        return Math.hypot((double) leaves.siteX(from) - leaves.siteX(to), (double) leaves.siteZ(from) - leaves.siteZ(to));
    }

    int packedCrossing(int edge) {
        Page page = pages[edge >>> pageShift];
        return page.crossings != null ? page.crossings.get(edge & pageMask) : geometry(edge) & CROSS_MASK;
    }

    float baseElevation(int edge) {
        Page page = pages[edge >>> pageShift];
        int at = edge & pageMask;
        if (page.contacts != null) return Float.intBitsToFloat(page.contacts.passBits(at));
        if (page.flood != null) return Float.intBitsToFloat((int) page.flood.otherAndPass(at));
        return page.elevation != null ? page.elevation[at] : Float.intBitsToFloat(window.word(edge, ELEVATION));
    }

    static boolean packedPort(int geometry) { return (geometry & PORT_BIT) != 0; }
    boolean port(int edge) { return packedPort(packedCrossing(edge)); }

    static boolean packedFixed(int geometry) { return (geometry & FIXED_BIT) != 0; }
    boolean fixed(int edge) { return packedFixed(packedCrossing(edge)); }

    Crossing crossing(int edge) {
        int from = from(edge);
        return unpackCrossing(leaves.x0(from), leaves.z0(from), packedCrossing(edge), baseElevation(edge));
    }

    // All sampled supports have side <= 256. validateCrossing has certified the local coordinates and D8 step.
    static int packCrossing(Leaf from, Crossing crossing, boolean port) {
        int x = crossing.fromX() - from.bounds().x0(), z = crossing.fromZ() - from.bounds().z0();
        int dx = crossing.toX() - crossing.fromX() + 1, dz = crossing.toZ() - crossing.fromZ() + 1;
        return x | (z << 8) | (dx << 16) | (dz << 18) | (crossing.fixed() ? FIXED_BIT : 0) | (port ? PORT_BIT : 0);
    }

    static Crossing unpackCrossing(Leaf from, int packed, float elevation) {
        return unpackCrossing(from.bounds().x0(), from.bounds().z0(), packed, elevation);
    }

    static Crossing unpackCrossing(int x0, int z0, int packed, float elevation) {
        int x = x0 + (packed & 255), z = z0 + ((packed >>> 8) & 255);
        int dx = ((packed >>> 16) & 3) - 1, dz = ((packed >>> 18) & 3) - 1;
        return new Crossing(x, z, x + dx, z + dz, elevation, (packed & FIXED_BIT) != 0);
    }

    // Neighbors smaller than the node come first in contact order. A negative cursor indexes
    // these explicit incidences. Nonnegative cursors are arc IDs in the node's own ordered range.
    /** One solve-local incoming traversal. Decode each CSR endpoint once per settled node.
     * Full projected pages have certified 64-arc direction masks; fall back to the stored
     * direction on raw or unprojected pages. Both spans use their original ascending IDs. */
    final class Incoming {
        private int contact, contactEnd, owned, ownedEnd, maskBase;
        private long directions;
        private boolean deferred;
        private int pass;

        /** Read the anchor first for incoming CSR entries. A settled predecessor needs no pass. */
        int predecessor(int edge, int cursor) {
            // Flood projections are installed in page order and stop at the first page that cannot fit.
            int page = edge >>> pageShift;
            deferred = cursor < 0 && page < floodPages;
            if (deferred) return floodAnchor(edge, pages[page], edge & pageMask);
            long pair = adjacentPass(edge, cursor);
            pass = (int) pair;
            return (int) (pair >>> 32);
        }

        int passBits(int edge) {
            if (!deferred) return pass;
            Page page = pages[edge >>> pageShift];
            return page.contacts != null ? page.contacts.passBits(edge & pageMask) : page.flood.passBits(edge & pageMask);
        }

        void reset(int node) {
            contact = largerInStart.get(node);
            contactEnd = largerInStart.get(node + 1);
            owned = anchorStart.get(node);
            ownedEnd = anchorStart.get(node + 1);
            directions = 0;
        }

        int next() {
            if (contact < contactEnd) {
                if (sharedIncidence != null) contact = sharedIncidence.next(contact, contactEnd, true);
                if (contact < contactEnd) return ~contact++;
            }
            while (directions == 0) {
                if (owned == ownedEnd) return END;
                int first = owned, slot = first & pageMask;
                Page page = pages[first >>> pageShift];
                if (page.flood == null && page.contacts == null) {
                    owned++;
                    if (incoming(first)) return first;
                } else {
                    int length = Math.min(64 - (slot & 63), ownedEnd - first);
                    maskBase = first;
                    long mask = page.contacts == null ? page.flood.incomingMask(slot) : page.contacts.incomingMask(slot);
                    directions = (mask >>> slot) & (-1L >>> -length);
                    owned += length;
                }
            }
            int edge = maskBase + Long.numberOfTrailingZeros(directions);
            directions &= directions - 1;
            return edge;
        }
    }

    int firstIn(int node) { return first(node, largerInStart, true); }
    int firstOut(int node) { return first(node, largerOutStart == null ? largerInStart : largerOutStart, false); }
    int nextIn(int node, int cursor) { return next(node, cursor, largerInStart, true); }
    int nextOut(int node, int cursor) { return next(node, cursor, largerOutStart == null ? largerInStart : largerOutStart, false); }

    private int first(int node, AdaptiveOffsetPages offsets, boolean incoming) {
        int start = offsets.get(node), end = offsets.get(node + 1);
        if (sharedIncidence != null) start = sharedIncidence.next(start, end, incoming);
        return start < end ? ~start : nextOwned(node, anchorStart.get(node), incoming);
    }

    private int next(int node, int cursor, AdaptiveOffsetPages offsets, boolean incoming) {
        if (cursor >= 0) return nextOwned(node, cursor + 1, incoming);
        int at = ~cursor + 1, end = offsets.get(node + 1);
        if (sharedIncidence != null) at = sharedIncidence.next(at, end, incoming);
        return at < end ? ~at : nextOwned(node, anchorStart.get(node), incoming);
    }

    private int nextOwned(int node, int edge, boolean incoming) {
        int end = anchorStart.get(node + 1);
        while (edge < end && incoming(edge) != incoming) edge++;
        return edge < end ? edge : END;
    }

    private boolean incoming(int edge) {
        Page page = pages[edge >>> pageShift];
        int slot = edge & pageMask;
        if (page.contacts != null) return (page.contacts.incomingMask(slot) & (1L << slot)) != 0;
        if (page.flood != null) return page.flood.incoming(slot);
        if (page.other != null) return page.other[slot] < 0;
        int checkpoint = page.anchorBase[slot >>> CHECKPOINT_SHIFT];
        if (directionHints && (checkpoint & IRREGULAR_DIRECTIONS) == 0) {
            // Certified against every stored word while building this checkpoint.
            return (checkpoint < 0) ^ ((slot & 1) != 0);
        }
        return window.word(edge, OTHER) < 0;
    }

    int inEdge(int cursor) {
        if (cursor >= 0) return cursor;
        return sharedIncidence != null ? sharedIncidence.edge(~cursor, false) : largerIn.get(~cursor);
    }
    int outEdge(int cursor) {
        if (cursor >= 0) return cursor;
        return sharedIncidence != null ? sharedIncidence.edge(~cursor, true) : largerOut.get(~cursor);
    }

    // Bounds use 8-byte references, 16-byte alignment, a header allowance per array, and 64 per page object.
    // The pointer directory is pre-sized. Edge pages never move, and incidence pages have an exact last length.
    private static long initialBytes(int nodes, boolean shared) {
        return GRAPH_BYTES + (shared ? 2 : 3) * AdaptiveIntPages.bytes(nodes + 1L)
            + AdaptiveLeaves.arrayBytes(8L * directoryLength(nodes, pageShift(nodes)));
    }

    private long pageHeaderBytes() {
        return pageHeaderBytes(pageMask + 1);
    }

    private static long pageHeaderBytes(int size) {
        return 64 + AdaptiveLeaves.arrayBytes(4L * pageCount(size, CHECKPOINT_SHIFT));
    }

    private long columnBytes() { return columnBytes(pageMask + 1); }

    private static long columnBytes(int size) { return 3 * AdaptiveLeaves.arrayBytes(4L * size); }

    private static long incidenceBytes(int incoming, int outgoing) {
        return AdaptiveIntPages.bytes(incoming) + AdaptiveIntPages.bytes(outgoing);
    }

    static long projectedBytes(int nodes, int edges, long backedPages, long storage) {
        int shift = pageShift(nodes), size = 1 << shift;
        int pages = pageCount(edges, shift);
        long spilled = Math.min(Math.max(0, pages - 1), backedPages);
        // The projected flood windows only spend space saved against the legacy CSR.
        // Splitting its two directed arrays may introduce one additional tail page.
        long incidence = incidenceBytes(edges, 0) + 128;
        long bytes = initialBytes(nodes, false) + incidence + storage + pages * pageHeaderBytes(size)
            + (pages - spilled) * columnBytes(size);
        if (spilled == 0) return bytes;
        int sector = AdaptivePackedArcWindow.sectorShift(shift, 6);
        int slots = ReadWindow.slots((int) (spilled * size), sector);
        return bytes + AdaptivePackedArcWindow.bytes(slots, sector);
    }

    /** Committed raw arc payload. Provider quotas also account for the backing format's metadata. */
    long spilledPayloadBytes() {
        return 12L * spilledPages * (pageMask + 1);
    }

    /** The smaller of the savings against the original retained and primitive-payload index footprints. */
    private long indexAllowance(int incomingEdges) {
        long slots = leaves.size() + 1L;
        long legacy = 3 * AdaptiveIntPages.bytes(slots) + incidenceBytes(incomingEdges, edges - incomingEdges);
        return Math.min(legacy - indexBytes(), 12L * slots + 4L * edges - indexPayload());
    }

    private long indexBytes() {
        long starts = anchorStart.retainedBytes() + largerInStart.retainedBytes()
            + (largerOutStart == null ? 0 : largerOutStart.retainedBytes());
        if (sharedIncidence != null) return starts + sharedIncidence.retainedBytes();
        return largerIn == null ? starts : starts + AdaptiveIntPages.bytes(largerIn.length) + AdaptiveIntPages.bytes(largerOut.length);
    }

    private long indexPayload() {
        long starts = anchorStart.payloadBytes() + largerInStart.payloadBytes()
            + (largerOutStart == null ? 0 : largerOutStart.payloadBytes());
        if (sharedIncidence != null) return starts + sharedIncidence.payloadBytes();
        return largerIn == null ? starts : starts + largerIn.payloadBytes() + largerOut.payloadBytes();
    }

    /** Graph storage only, with conservative object and reference overhead. */
    long retainedBytes() {
        return GRAPH_BYTES + AdaptiveLeaves.arrayBytes(8L * pages.length) + indexBytes() + storageBytes + pageCount * pageHeaderBytes()
            + (pageCount - spilledPages) * columnBytes() + (window == null ? 0 : window.retainedBytes()) + floodPageBytes;
    }

    /** Allocated primitive payload already live, excluding headers, references, and leaves. */
    long payloadBytes() {
        return indexPayload() + 4L * pageCount * pageCount(pageMask + 1, CHECKPOINT_SHIFT)
            + 12L * (pageCount - spilledPages) * (pageMask + 1) + (window == null ? 0 : window.payloadBytes())
            + floodPagePayload;
    }
}
