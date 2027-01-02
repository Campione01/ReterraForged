package raccoonman.reterraforged.world.worldgen.hydrology.v2;

import java.util.BitSet;

/**
 * Certifies the residual dry sills of the quantized material projection. A survey of the frozen coefficients selects
 * the sites, three stages of growing panels settle them. Every site is decided with the coefficients all earlier sites
 * leave behind. Many are decided at once from the present ones, and one that an earlier site has changed under its
 * panel is decided again, so the result does not depend on the number of lanes.
 */
final class ValleyRelief {
    private static final int RADIUS = 384;
    // Tiles of a first scan, 262144 columns. The few floods that need more are scanned again in fewer lanes.
    private static final int SCAN_TILES = 1024;
    private final ValleyGradeProjection.Inputs in;
    private final ValleyGradeProjection.Counts stats;
    private final ErosionState state;
    private final ReadParameters read;
    private final TerraceDrainage.HeightSource source;
    private final int h, width, ox, oz;
    private ValleySection section;
    private ReliefCrew crew;
    private ReliefUndo undo;
    private BitSet savedNodes;
    private final BitSet candidates, extended, downstream;
    private int mandatory, additional;
    static final long JOURNAL_MARGIN = 1024;
    private int examined, expanded, dense, changes, attempted;
    private long units, floods;
    private int scanned, overflowed, proven, invalidated, rounds, scansAbreast, panelsAbreast;
    // The capture journal is optional. Its arrays and the receipt built
    // from them live in the handoff room the memo already reserved, never
    // in the workspace, and the journal is dropped when they would not fit.
    private boolean journal;
    private long journalRoom, journalBytes, journalPeak;
    private int[] queries = new int[0], firstNodes = new int[0], slots = new int[0];
    private long[] firstBits = new long[0];
    private int asked, remembered;

    // The two packs of one solve share the projection handoff. Equal digests
    // and equal recorded basin answers reproduce every decision of the first
    // pass, so its exact coefficients are applied instead of solving again.
    static void settle(ValleyGradeProjection.Inputs in, ReadParameters read, TerraceDrainage.HeightSource base,
                       int ox, int oz, ValleyGradeProjection.Counts stats) {
        var water = ValleyWater.prepare(stats.network, in, read, base, ox, oz, stats.workspace);
        var previous = stats.previous == null ? null : stats.previous.book.relief();
        var capture = stats.capture == null ? null : stats.capture.book;
        byte[] key = null;
        if (previous != null || capture != null) {
            long start = stats.log ? ValleyGradeProjection.cpu() : 0;
            stats.workspace.claim(ValleyReceipts.KEY_BYTES);
            try {
                key = ValleyReceipts.reliefKey(in, water);
            } finally {
                stats.workspace.release(ValleyReceipts.KEY_BYTES);
            }
            if (stats.log) stats.keyNs += ValleyGradeProjection.cpu() - start;
            if (previous != null && previous.replay(in, key)) {
                stats.reliefReplayed = true;
                if (stats.log) {
                    System.err.println("RTF_PITS_RELIEF origin=" + ox + "," + oz + " replay=true nodes="
                        + previous.nodes().length + " queries=" + previous.queries().length / 2
                        + " cpuNs=" + (ValleyGradeProjection.cpu() - start));
                }
                return;
            }
        }
        var relief = new ValleyRelief(in, read, water == null ? base : water, ox, oz, stats);
        if (capture != null) {
            // The margin covers the digest and the array headers the
            // journal does not count one by one.
            relief.journal = true;
            relief.journalRoom = capture.spare() - JOURNAL_MARGIN;
        }
        relief.run();
        if (capture != null) {
            var receipt = relief.receipt(key);
            stats.reliefCaptured = receipt != null;
            stats.journalPeak = relief.journalPeak;
            capture.saveRelief(receipt);
            if (stats.log) {
                System.err.println("RTF_PITS_CAPTURE origin=" + ox + "," + oz + " journal=" + (receipt != null)
                    + " kept=" + (receipt != null && capture.relief() == receipt)
                    + " nodes=" + (receipt == null ? -1 : receipt.nodes().length)
                    + " queries=" + (receipt == null ? -1 : receipt.queries().length / 2)
                    + " bytes=" + (receipt == null ? -1 : receipt.bytes()) + " peak=" + relief.journalPeak
                    + " room=" + relief.journalRoom);
            }
        }
    }

    private boolean borrow(long bytes) {
        if (bytes > journalRoom - journalBytes) return false;
        journalBytes += bytes;
        journalPeak = Math.max(journalPeak, journalBytes);
        return true;
    }

    private void giveBack(long bytes) { journalBytes -= bytes; }

    private void drop() {
        journalBytes = 0;
        journal = false;
        queries = firstNodes = slots = new int[0];
        firstBits = new long[0];
        asked = remembered = 0;
    }

    // The answer is stored in the sign of the second index.
    private void asked(int anchor, int node, boolean answer) {
        if (2 * asked + 2 > queries.length) {
            int old = queries.length, grown = Math.max(64, 2 * old);
            if (!borrow(4L * grown + 16)) {
                drop();
                return;
            }
            queries = java.util.Arrays.copyOf(queries, grown);
            if (old > 0) giveBack(4L * old + 16);
        }
        queries[2 * asked] = anchor;
        queries[2 * asked + 1] = answer ? node : ~node;
        asked++;
    }

    private void remember(int node, int dz, int floor) {
        if (seen(node)) return;
        if (remembered == firstNodes.length) {
            int old = firstNodes.length, grown = Math.max(64, 2 * old);
            if (!borrow(20L * grown + 48)) {
                drop();
                return;
            }
            firstNodes = java.util.Arrays.copyOf(firstNodes, grown);
            firstBits = java.util.Arrays.copyOf(firstBits, grown);
            slots = new int[2 * grown];
            java.util.Arrays.fill(slots, -1);
            for (int j = 0; j < remembered; j++) slots[slot(firstNodes[j])] = firstNodes[j];
            if (old > 0) giveBack(20L * old + 48);
        }
        slots[slot(node)] = node;
        firstNodes[remembered] = node;
        firstBits[remembered++] = (long) dz << 32 | Integer.toUnsignedLong(floor);
    }

    // Trials can revisit a control. Cancellation must also work when the
    // optional replay journal is unavailable or runs out of room.
    private void write(int node, float dz, float floor) {
        if (savedNodes == null) {
            crew.borrow(128L + 8L * Math.ceilDiv(state.lattice.size, 64));
            savedNodes = new BitSet(state.lattice.size);
        }
        if (!savedNodes.get(node)) {
            if (undo == null || undo.size == undo.nodes.length) {
                crew.borrow(128L + 256 * 12);
                undo = new ReliefUndo(undo);
            }
            int p = undo.size++;
            undo.nodes[p] = node;
            undo.delta[p] = in.dz()[node];
            undo.floor[p] = in.floor()[node];
            savedNodes.set(node);
        }
        in.dz()[node] = dz;
        in.floor()[node] = floor;
    }

    // Open addressing at most half full. Node indices are never negative.
    private int slot(int node) {
        int mask = slots.length - 1, s = (node * 0x9E3779B1 >>> 7) & mask;
        while (slots[s] >= 0 && slots[s] != node) s = (s + 1) & mask;
        return s;
    }

    private boolean seen(int node) { return slots.length > 0 && slots[slot(node)] == node; }

    // Only nodes whose final bits differ are replayed, in first-seen order.
    private ValleyReceipts.Relief receipt(byte[] key) {
        if (!journal) return null;
        int count = 0;
        for (int j = 0; j < remembered; j++) if (changed(firstNodes[j], firstBits[j])) count++;
        if (!borrow(ValleyReceipts.Relief.bound(count, asked))) {
            drop();
            return null;
        }
        int[] list = new int[count], before = new int[2 * count], after = new int[2 * count];
        int c = 0;
        for (int j = 0; j < remembered; j++) {
            int node = firstNodes[j];
            long old = firstBits[j];
            if (!changed(node, old)) continue;
            list[c] = node;
            before[2 * c] = (int) (old >>> 32);
            before[2 * c + 1] = (int) old;
            after[2 * c] = Float.floatToRawIntBits(in.dz()[node]);
            after[2 * c + 1] = Float.floatToRawIntBits(in.floor()[node]);
            c++;
        }
        var receipt = new ValleyReceipts.Relief(key, list, before, after, java.util.Arrays.copyOf(queries, 2 * asked));
        drop();
        return receipt;
    }

    private boolean changed(int node, long old) {
        return Float.floatToRawIntBits(in.dz()[node]) != (int) (old >>> 32)
            || Float.floatToRawIntBits(in.floor()[node]) != (int) old;
    }

    ValleyRelief(ValleyGradeProjection.Inputs in, ReadParameters read, TerraceDrainage.HeightSource base,
                 int ox, int oz, ValleyGradeProjection.Counts stats) {
        this.in = in;
        this.stats = stats;
        state = in.state();
        source = base;
        this.ox = ox;
        this.oz = oz;
        h = (int) state.lattice.spacing;
        width = state.lattice.width;
        this.read = read;
        // The section and the coarse search are charged when a site needs
        // them. A pass without an eligible deep site allocates neither.
        stats.workspace.claim(16384L + 24L * Math.ceilDiv(state.lattice.size, 64));
        candidates = new BitSet(state.lattice.size);
        extended = new BitSet(state.lattice.size);
        downstream = new BitSet(state.lattice.size);
    }

    private void open() {
        crew = new ReliefCrew(source, in.control(), stats);
        boolean lanes = crew.lanes > 1;
        int side = lanes ? 0 : Math.max(16 * h, Math.min(48 * h, RADIUS * 2)) + 1;
        stats.workspace.claim(16L * side * side);
        byte[] materialFlags = source instanceof ValleyWater water
            ? water.materialFlags(in.flags(), stats.workspace, in.control()) : in.flags();
        section = new ValleySection(state, ox, oz, in.dz(), in.floor(), materialFlags, in.extra(), read, side);
        if (!lanes) section.begin(stats);
    }

    private String origin() { return ox + "," + oz; }

    private static final class ReliefUndo {
        final ReliefUndo previous;
        final int[] nodes = new int[256];
        final float[] delta = new float[256], floor = new float[256];
        int size;
        ReliefUndo(ReliefUndo previous) { this.previous = previous; }
    }

    void run() {
        try {
            execute();
            in.control().check();
        } catch (RuntimeException | Error failure) {
            for (var block = undo; block != null; block = block.previous) {
                for (int i = 0; i < block.size; i++) {
                    in.dz()[block.nodes[i]] = block.delta[i];
                    in.floor()[block.nodes[i]] = block.floor[i];
                }
            }
            throw failure;
        } finally {
            undo = null;
            savedNodes = null;
            if (crew != null) crew.close();
        }
    }

    // The survey is frozen until every candidate has been discovered. Its scratch must not outlive this method, the
    // panels need the room.
    private void discover() {
        ReliefSurvey survey = null;
        ValleyPaths routes = null;
        for (int i = 0; i < state.lattice.size; i++) {
            if ((i & 4095) == 0) {
                in.control().check();
                PublicationProgress.report(in.control(), PublicationProgress.Step.RELIEF, i, state.lattice.size);
            }
            if (in.dz()[i] > -4 || !eligible(i)) continue;
            if (!state.epochWriteMask.containsCommittedLand(i)) mandatory++;
            examined++;
            if (crew == null) {
                open();
                if (crew.lanes > 1) survey = new ReliefSurvey(crew, section, in, stats.workspace, candidates);
            }
            if (survey != null) {
                survey.add(i);
                continue;
            }
            double near = section.measure(i, false, source, false, ReliefPanel.TARGET);
            if (near < ReliefPanel.TARGET) {
                // A finite exit on a local rim is only a lower bound.
                // A survey interrupted by wet contact need not have set lowKey.
                long low = near == 0 ? ReliefSurvey.low(i, width, h, section, source) : section.lowKey();
                if (low == -1) continue;
                if (routes == null) routes = new ValleyPaths(section, source, in, stats.workspace);
                if (routes.drains(low, ReliefPanel.TARGET)) continue;
            }
            candidates.set(i);
        }
        if (survey != null) {
            survey.finish();
            stats.workspace.release(survey.borrowed());
            if (stats.log) System.err.println("RTF_RELIEF_SURVEY " + survey.cost());
        }
        if (routes != null) stats.workspace.release(ValleyPaths.bytes(ValleyPaths.capacity(state.lattice.size)));
    }

    private void execute() {
        long start = time();
        long worker = stats.workerNs;
        discover();
        for (int i = candidates.nextSetBit(0); i >= 0; i = candidates.nextSetBit(i + 1)) if (exposed(i)) extended.set(i);
        long surveyed = time();
        int candidateCount = stats.log ? candidates.cardinality() : 0;
        if (!candidates.isEmpty()) {
            solve(Math.min(RADIUS, 8 * h), candidates, PublicationProgress.Step.PANELS);
            solve(RADIUS, extended, PublicationProgress.Step.PANELS_WIDE);
            // A finite end on an artificial boundary is not a discharge
            // certificate. Follow the low across the adjoining panel, after
            // the projection at every nearer outlet is known.
            solve(2 * RADIUS, downstream, PublicationProgress.Step.PANELS_FAR);
        }
        if (stats.log) {
            System.err.println("RTF_RELIEF_BATCH scansAbreast=" + scansAbreast + " panelsAbreast=" + panelsAbreast
                + " rounds=" + rounds + " scanned=" + scanned + " overflowed=" + overflowed + " proven=" + proven
                + " invalidated=" + invalidated);
            System.err.println("RTF_PITS_RELIEF origin=" + origin() + " examined=" + examined
                + " committedGrade=" + mandatory + " downstream=" + downstream.cardinality()
                + " extraDense=" + additional + " dense=" + dense + " panels=" + candidateCount + " wide=" + expanded + " attempts=" + attempted
                + " changes=" + changes + " returnedUnits=" + units + " surveyNs=" + (surveyed - start)
                + " workerNs=" + (stats.workerNs - worker) + " cpuNs=" + (time() - start));
        }
    }

    private long time() { return stats.log ? ValleyGradeProjection.cpu() + stats.workerNs : 0; }

    private boolean eligible(int i) {
        return ValleyGradeProjection.dryBasis(in, i);
    }

    private boolean exposed(int i) {
        for (int z = -2; z <= 2; z++) {
            for (int x = -2; x <= 2; x++) {
                if ((in.extra()[i + z * width + x] & StoredForm.WRITE_SUPPORT) == 0) return true;
            }
        }
        return false;
    }

    private ReliefWindow window;
    private static final int EVENTS = 1 << 14;
    private int eventRoom = EVENTS;
    private PublicationProgress.Step stage;
    // Sites of this stage, all of them and those put into a window so far.
    private int planned, stageSites;

    private void solve(int radius, BitSet sites, PublicationProgress.Step step) {
        long stageStart = time(), stageWorker = stats.workerNs, stageFloods = floods;
        int stageDense = dense, stageChanges = changes;
        stage = step;
        stageSites = 0;
        planned = sites.cardinality() - (sites == candidates ? extended.cardinality() : 0);
        if (window == null) {
            crew.borrow(ReliefWindow.BYTES);
            window = new ReliefWindow(width);
        }
        for (int i = sites.nextSetBit(0); i >= 0; i = sites.nextSetBit(i + 1)) {
            if (sites == candidates && extended.get(i)) continue;
            if (sites == extended) expanded++;
            stageSites++;
            window.anchors[window.size++] = i;
            if (window.size == ReliefWindow.SIZE) settle(radius, sites);
        }
        if (window.size > 0) settle(radius, sites);
        if (stats.log) {
            System.err.println("RTF_PITS_STAGE origin=" + origin() + " radius=" + radius + " sites=" + stageSites
                + " dense=" + (dense - stageDense) + " changes=" + (changes - stageChanges)
                + " floods=" + (floods - stageFloods) + " cpuNs=" + (time() - stageStart)
                + " workerNs=" + (stats.workerNs - stageWorker));
        }
    }

    private void settle(int radius, BitSet sites) {
        window.begin(ReliefPanel.reach(radius, h));
        while (!window.done()) {
            rounds++;
            scan(radius, sites);
            report();
            panels(radius);
            commit(radius, sites);
            report();
        }
        window.size = 0;
    }

    // The first scan of a window takes about as long as all the rest of it.
    private void report() {
        PublicationProgress.report(in.control(), stage, 2 * stageSites - window.open(), 2 * planned);
    }

    private long room() {
        long spare = ValleyGradeProjection.Workspace.LIMIT - stats.workspace.used() - (16L << 20) - 16L * state.lattice.size;
        return Math.min(spare, laneRoom(h, crew.lanes, eventRoom));
    }

    /** Bytes the lanes of a pass may share. Other steps of the projection that stay below them do not raise its peak. */
    static long laneRoom(int h, int lanes) { return laneRoom(h, lanes, EVENTS); }

    // The widest dense panel or four of the middle ones. Any number of scans has to share as much.
    private static long laneRoom(int h, int lanes, int events) {
        long panels = Math.max(ReliefPanel.bytes(2 * RADIUS, h, events), 4 * ReliefPanel.bytes(RADIUS, h, events));
        return panels + lanes * ValleySection.readerBytes();
    }

    // The coefficients stay as they are during a scan and during the panels. A turn on a run of sites ends between two
    // of them or inside the flood of a wide one. The sites behind one that turned out shallow follow in the next pass.
    private void scan(int radius, BitSet sites) {
        int whole = ReliefScan.tiles(radius);
        long fixed = ReliefScan.bytes(0, radius, h) + ValleySection.readerBytes();
        long tile = Math.ceilDiv(ReliefScan.bytes(whole, radius, h) - ReliefScan.bytes(0, radius, h), whole);
        // Passes in a row in which a site did not fit. They get fewer lanes, and a single one all tiles, so every site
        // is decided in the end.
        int tight = 0, tiles = 0;
        long room = room(), bytes = 0;
        ReliefScan[] scans = {};
        for (int runs; (runs = window.split()) > 0; ) {
            scanned += window.runs[runs];
            int most = tight == 0 && crew.lanes > 1 ? Math.min(whole, SCAN_TILES) : whole;
            int count = (int) Math.clamp(room / (fixed + tile * Math.min(most, 256)), 1,
                Math.min(runs, tight == 0 ? crew.lanes : tight == 1 ? Math.min(crew.lanes, 4) : 1));
            // Enough lanes of the last pass go on with the tiles they have.
            if (tight > 0 || count > scans.length) {
                crew.giveBack(bytes);
                tiles = count == 1 && tight > 0 ? whole
                    : (int) Math.clamp((room / count - fixed) / tile, Math.min(most, 256), most);
                bytes = count * (ReliefScan.bytes(tiles, radius, h) + ValleySection.readerBytes());
                crew.borrow(bytes);
                scans = new ReliefScan[count];
            }
            int full = scan(radius, tiles, sites, scans, count, runs);
            overflowed += full;
            tight = full > 0 ? tight + 1 : 0;
            scansAbreast = Math.max(scansAbreast, count);
        }
        crew.giveBack(bytes);
    }

    // Returns the number of sites that did not fit.
    private int scan(int radius, int tiles, BitSet sites, ReliefScan[] scans, int count, int runs) {
        int[] done = new int[count], full = new int[count];
        crew.run(count, runs, (lane, run) -> {
            if (scans[lane] == null) scans[lane] = new ReliefScan(new Tiles(section.reader(), crew.terrain(lane)),
                h, radius, tiles, ReliefScan.NATIVE_BUDGET, crew.control, () -> crew.late(lane));
            var scan = scans[lane];
            for (int j = window.runs[run] + done[lane]; j < window.runs[run + 1]; j++) {
                crew.control.check();
                if (crew.late(lane)) return false;
                int i = (int) window.order[j], anchor = window.anchors[i];
                int answer = scan.paused() ? scan.resume()
                    : scan.decide(anchor % width * h - radius + Math.floorMod(ox, ReliefScan.EDGE),
                        anchor / width * h - radius + Math.floorMod(oz, ReliefScan.EDGE), radius,
                        sites != extended, sites != downstream);
                if (answer == ReliefScan.PAUSED) return false;
                done[lane]++;
                if (answer == ReliefScan.FULL) full[lane]++;
                else window.scanned(i, scan.reason, scan.dry, answer == ReliefScan.DENSE);
            }
            done[lane] = 0;
            return true;
        });
        return java.util.Arrays.stream(full).sum();
    }

    /** The blocks of the section, shifted so that sixteen of them never cross a page of the world. */
    private final class Tiles implements ReliefScan.SplitGround {
        private final ValleySection reader;
        private final TerraceDrainage.HeightSource terrain;
        private final int shiftX = Math.floorMod(ox, ReliefScan.EDGE), shiftZ = Math.floorMod(oz, ReliefScan.EDGE);

        Tiles(ValleySection reader, TerraceDrainage.HeightSource terrain) {
            this.reader = reader;
            this.terrain = terrain;
        }

        @Override public void load(int x, int z, float[] base, float[] surface, int offset) {
            reader.load(x - shiftX, z - shiftZ, ReliefScan.EDGE, ReliefScan.EDGE, terrain, base, surface, offset, ReliefScan.EDGE);
        }

        @Override public boolean divides(int x, int z) {
            return terrain instanceof HeightColumns && reader.representable(x - shiftX, z - shiftZ, ReliefScan.EDGE);
        }

        @Override public void part(int x, int z, int width, int height, float[] base, float[] surface, int offset) {
            reader.load(x - shiftX, z - shiftZ, width, height, terrain, base, surface, offset, ReliefScan.EDGE);
        }

        @Override public void change(int x, int z, float base, double[] splineAndFade) {
            reader.compose(x - shiftX, z - shiftZ, base);
            splineAndFade[0] = reader.spline();
            splineAndFade[1] = reader.fade();
        }
    }

    private void panels(int radius) {
        int n = window.pick();
        if (n == 0) return;
        int events = journal ? eventRoom : 0;
        long each = ReliefPanel.bytes(radius, h, events), readers = crew.lanes * ValleySection.readerBytes(), room = room();
        int count = (int) Math.clamp((room - readers) / each, 1, Math.min(n, crew.lanes));
        panelsAbreast = Math.max(panelsAbreast, count);
        crew.borrow(count * each + readers);
        var sections = new ValleySection[crew.lanes];
        for (int i = 0; i < sections.length; i++) sections[i] = section.reader();
        var panels = new ReliefPanel[count];
        for (int i = 0; i < count; i++) {
            panels[i] = new ReliefPanel(in, section, radius, events, stats.log, stats.panelTrials, crew.control);
        }
        long kept = 0;
        boolean cramped = false;
        int[] strips = new int[count + 1];
        ReliefRow[] spareRows = null;
        // A private decision which needs more labels is still DEEP and is picked by the normal pass below.
        if (radius >= RADIUS && h <= 16 && crew.terrain(0) instanceof HeightColumns) {
            for (int from = 0; from < n; from += count) {
                int first = from, group = Math.min(count, n - from);
                crew.run(group, group, (lane, g) -> {
                    int i = window.picked[first + g];
                    // At the last stage there is no wider panel to promote to. The exit flag is unused.
                    panels[g].open(window.anchors[i], window.exit[i]);
                    panels[g].local(sections[lane], crew.terrain(lane), radius <= RADIUS);
                    return true;
                });
                ReliefRows.solve(panels, group, section, h, ReliefRows.parts(radius), crew,
                    count * ReliefPanel.rowBytes(radius), room - readers - count * each);
                for (int g = 0; g < group; g++) {
                    if (panels[g].outside || panels[g].truncated()) continue;
                    int i = window.picked[first + g];
                    window.outcome[i] = panels[g].outcome();
                    window.state[i] = ReliefWindow.READY;
                    kept += window.outcome[i].bytes();
                    dense++;
                    if (radius > RADIUS) additional++;
                }
            }
            n = window.pick();
        }
        for (int from = 0; from < n; from += count) {
            int first = from, group = Math.min(count, n - from);
            for (int g = 0; g < group; g++) {
                int i = window.picked[first + g];
                panels[g].open(window.anchors[i], window.exit[i]);
                strips[g + 1] = strips[g] + panels[g].rows();
            }
            crew.run(crew.lanes, strips[group], (lane, strip) -> {
                int g = 0;
                while (strips[g + 1] <= strip) g++;
                panels[g].sample(strip - strips[g], sections[lane], crew.terrain(lane));
                return true;
            });
            ReliefLevels.label(panels, group, crew);
            crew.run(crew.lanes, group, (lane, g) -> {
                panels[g].select();
                return true;
            });
            spareRows = ReliefRows.solve(panels, group, section, h, ReliefRows.parts(radius), crew,
                count * ReliefPanel.rowBytes(radius), room - readers - count * each, spareRows);
            for (int g = 0; g < group; g++) {
                int i = window.picked[first + g];
                window.outcome[i] = panels[g].outcome();
                if (panels[g].truncated() && events < journalRoom / 4 + 3L * panels[g].knots()) {
                    window.outcome[i] = null;
                    cramped = true;
                    continue;
                }
                window.state[i] = ReliefWindow.READY;
                kept += window.outcome[i].bytes();
            }
            dense += group;
            if (radius > RADIUS) additional += group;
        }
        if (cramped) eventRoom *= 4;
        crew.giveBack(count * each + readers);
        crew.borrow(kept);
    }

    private void commit(int radius, BitSet sites) {
        window.commit(new ReliefWindow.Owner() {
            @Override public void settle(int i) {
                int anchor = window.anchors[i];
                var outcome = window.outcome[i];
                boolean exit = window.exit[i];
                if (outcome == null && window.reason[i] != 0) proven++;
                if (outcome != null) {
                    exit = outcome.dry;
                    for (int j = 0; j < outcome.nodes.length; j++) {
                        write(outcome.nodes[j], outcome.dz[j], outcome.floor[j]);
                        window.changed(i, outcome.nodes[j], this);
                    }
                }
                if (exit && sites == candidates) extended.set(anchor);
                else if (exit && sites == extended) downstream.set(anchor);
                if (outcome != null || (i & 63) == 0) in.control().check();
            }

            @Override public void withdraw(int i) {
                if (window.outcome[i] != null) crew.giveBack(window.outcome[i].bytes());
                window.outcome[i] = null;
                invalidated++;
            }

            @Override public void settled(int i) {
                var outcome = window.outcome[i];
                if (outcome == null) return;
                report(radius, i, outcome);
                window.outcome[i] = null;
                crew.giveBack(outcome.bytes());
            }
        });
    }

    private void report(int radius, int site, ReliefPanel.Outcome outcome) {
        int anchor = window.anchors[site], x = ox + anchor % width * h, z = oz + anchor / width * h;
        for (int e = 0; journal && e < outcome.events.length; e++) {
            int node = outcome.events[e] >> 2, kind = outcome.events[e] & 3;
            if (kind != ReliefPanel.VISITED) asked(anchor, node, kind == ReliefPanel.GRANTED);
            else if (e + 2 < outcome.events.length) remember(node, outcome.events[++e], outcome.events[++e]);
        }
        changes += outcome.changes;
        attempted += outcome.attempted;
        units += outcome.units;
        floods += outcome.floods;
        if (outcome.stopped) {
            org.apache.logging.log4j.LogManager.getLogger("ReTerraForged").debug(
                "Relief panel ended by the limit of trials: landmass={} x={} z={} radius={} trials={}",
                origin(), x, z, radius, outcome.floods);
        }
        if (!stats.log) return;
        if (outcome.residual != null) System.err.println(outcome.residual);
        System.err.println("RTF_PITS_PANEL origin=" + origin() + " anchor=" + anchor
            + " x=" + x + " z=" + z
            + " radius=" + radius + " reason=" + window.reason[site] + " outcome=" + outcome.result + outcome.spans
            + (radius > RADIUS ? "" : " probeExit=" + window.exit[site] + " exit=" + outcome.dry)
            + " floods=" + outcome.floods);
    }
}
