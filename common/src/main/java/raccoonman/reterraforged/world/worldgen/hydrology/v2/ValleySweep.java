package raccoonman.reterraforged.world.worldgen.hydrology.v2;

import java.util.TreeSet;

/**
 * Finds the seeds of the joint solve: dry cuts whose packed low has to climb before it leaves its surroundings. Every
 * site is examined on the frozen coefficients, many at once, and entered in the order of the receiver stack.
 */
final class ValleySweep {
    static final int PART = 1 << 16;
    private static final byte OUTLET = 1, KNOWN = 2, SEED = 4, WIDE = 8;

    private final ReliefCrew crew;
    private final ValleySection section;
    private final ValleyGradeProjection.Counts stats;
    private final ValleyGradeProjection.Inputs in;
    private final ErosionState state;
    private final int h;
    private final int[] sites, reaches;
    private final long[] lows;
    private final byte[] marks;
    private final SiteRuns runs;
    private final ValleySection.FineTiles[] fineTiles;
    private long tileGrant;
    private final long borrowed;
    private int size;

    /**
     * With one lane every search uses the given section, with more each lane has its own. The sites are examined in
     * parts of the given size.
     */
    ValleySweep(ReliefCrew crew, ValleySection section, ValleyGradeProjection.Counts stats, int partSize) {
        this.crew = crew;
        this.section = section;
        this.stats = stats;
        var own = stats.inputs;
        in = new ValleyGradeProjection.Inputs(own.state(), own.flow(), own.dz(), own.floor(), own.flags(), own.extra(),
            crew.control, own.blocked());
        state = in.state();
        h = (int) state.lattice.spacing;
        int part = Math.min(partSize, in.flow().stackSize);
        borrowed = 1024 + 17L * part + SiteRuns.bytes(part);
        crew.borrow(borrowed);
        sites = new int[part];
        reaches = new int[part];
        lows = new long[part];
        marks = new byte[part];
        runs = new SiteRuns(crew, state.lattice.width, part);
        fineTiles = new ValleySection.FineTiles[crew.lanes];
    }

    void collect(TreeSet<Integer> seeds) {
        var flow = in.flow();
        // Freeze the entire input during discovery. No upstream decision observes
        // another seed's trial solution, even when the receiver stack is reversed.
        for (int k = 0; k < flow.stackSize; k++) {
            if ((k & 4095) == 0) stats.inputs.control().check();
            int i = flow.stack[k];
            if (!candidate(i)) continue;
            stats.profiles++;
            sites[size++] = i;
            if (size < sites.length) continue;
            examine(seeds);
            PublicationProgress.report(stats.inputs.control(), PublicationProgress.Step.SWEEP, k + 1, flow.stackSize);
        }
        if (size > 0) examine(seeds);
        PublicationProgress.report(stats.inputs.control(), PublicationProgress.Step.SWEEP, 1, 1);
        crew.giveBack(borrowed);
    }

    private boolean candidate(int i) {
        if (in.dz()[i] > (breach(i) || stats.sections ? -4 : -6)
                || !ValleyGradeProjection.eligible(state, in.flags(), in.extra(), in.blocked(), i, stats.sections)) return false;
        int receiver = in.flow().receiver[i];
        return receiver >= 0 && (stats.sections || !in.blocked().get(receiver)) && state.sameEpochBasin(i, receiver);
    }

    private boolean breach(int i) { return (state.flags[i] & NodeFlags.BREACHED) != 0; }

    private boolean plain(int i) { return stats.sections && (in.flags()[i] & StoredForm.FLOODPLAIN) != 0; }

    // A search that ends on a broad level floor is repeated on a wider square. Few sites need that, so these searches
    // run on their own. A second pack that knows every site makes no search on the terrain and no room for one.
    private void examine(TreeSet<Integer> seeds) {
        runs.clear();
        for (int j = 0; j < size; j++) runs.add(sites[j], j);
        search(false, false, (j, lane, terrain) -> drains(j, false, lane));
        runs.clear();
        for (int j = 0; j < size; j++) if (marks[j] == WIDE) runs.add(sites[j], j);
        search(false, true, (j, lane, terrain) -> drains(j, true, lane));
        runs.clear();
        for (int j = 0; j < size; j++) {
            if (marks[j] == 0) continue;
            stats.actual++;
            var saved = stats.previous == null ? null : stats.previous.book.profile(stats.inputs, sites[j]);
            reaches[j] = 0;
            lows[j] = 0;
            if (saved == null) runs.add(sites[j], j);
            else {
                stats.hits++;
                lows[j] = saved.low();
                marks[j] = (byte) (KNOWN | (saved.seed() ? SEED : 0) | (saved.wide() ? WIDE : 0));
            }
        }
        search(true, false, (j, lane, terrain) -> measure(j, false, lane, terrain));
        runs.clear();
        for (int j = 0; j < size; j++) if (marks[j] == (OUTLET | WIDE)) runs.add(sites[j], j);
        search(true, true, (j, lane, terrain) -> measure(j, true, lane, terrain));
        for (int j = 0; j < size; j++) if (marks[j] != 0) enter(j, seeds);
        size = 0;
    }

    private interface Search {
        /** False when the search has paused. */
        boolean run(int j, ValleySection section, TerraceDrainage.HeightSource terrain);
    }

    // Keep only heights between the two fine searches. No search state or lane survives the part.
    private void search(boolean fine, boolean wide, Search search) {
        runs.cut();
        if (runs.count == 0) {
            if (fine && wide) releaseTiles();
            return;
        }
        var sections = new ValleySection[crew.lanes];
        int lanes = 1;
        long bytes = 0;
        // Even powers of two, for a run of neighbours and the searches around them.
        int tiles = fine ? 1024 : wide ? 256 : 64;
        if (crew.lanes == 1) {
            sections[0] = section;
            section.watch(crew.control, () -> false);
        } else {
            long each = ValleySection.sweeperBytes(h, fine, wide, tiles);
            long room = ValleyRelief.laneRoom(h, crew.lanes) - stats.workspace.used() + tileGrant;
            int most = wide && !fine ? Math.min(6, crew.lanes) : crew.lanes;
            lanes = (int) Math.clamp(room / each, 1, Math.min(most, runs.count));
            bytes = lanes * each;
        }
        if (fine && wide) {
            java.util.Arrays.fill(fineTiles, lanes, fineTiles.length, null);
            long kept = Math.min(tileGrant, lanes * ValleySection.FineTiles.bytes(tiles));
            crew.giveBack(tileGrant - kept);
            tileGrant = kept;
        }
        crew.borrow(bytes - tileGrant);
        runs.run(lanes, (lane, j) -> {
            if (sections[lane] == null) {
                if (fine && fineTiles[lane] == null) fineTiles[lane] = new ValleySection.FineTiles(tiles);
                sections[lane] = section.sweeper(fine, wide, tiles, fineTiles[lane]);
                sections[lane].watch(crew.control, () -> crew.late(lane));
            }
            return search.run(j, sections[lane], fine ? crew.terrain(lane) : null);
        });
        tileGrant = fine && !wide && crew.lanes > 1 ? lanes * ValleySection.FineTiles.bytes(tiles) : 0;
        if (fine && wide) java.util.Arrays.fill(fineTiles, null);
        crew.giveBack(bytes - tileGrant);
    }

    private void releaseTiles() {
        java.util.Arrays.fill(fineTiles, null);
        crew.giveBack(tileGrant);
        tileGrant = 0;
    }

    private void enter(int j, TreeSet<Integer> seeds) {
        boolean seed = (marks[j] & SEED) != 0, wide = (marks[j] & WIDE) != 0;
        if (stats.capture != null && (marks[j] & KNOWN) == 0) {
            stats.capture.book.deferProfile(sites[j], reaches[j], lows[j], seed, wide);
        }
        if (!seed) return;
        stats.workspace.claim(512);
        seeds.add(sites[j]);
        stats.lows.put(sites[j], lows[j]);
        if (wide) stats.wide.add(sites[j]);
    }

    // The search on the coarse surface of the lattice discards most sites. WIDE alone asks for the wide one.
    private boolean drains(int j, boolean wide, ValleySection section) {
        int i = sites[j];
        boolean breach = breach(i);
        marks[j] = 0;
        if (!(breach || stats.sections) || fullySupported(i)) {
            int decide = !wide && plain(i) ? 4 : breach ? 1 : stats.sections ? 2 : 3;
            double coarse = section.paused() ? section.resume() : section.measure(i, false, null, wide, decide);
            if (section.paused()) return false;
            if (!wide && plain(i) && coarse < 4 && section.shelf()) {
                marks[j] = WIDE;
                return true;
            }
            if (coarse < (breach ? 1 : stats.sections ? 2 : 3)) return true;
        }
        if (hasOutlet(i)) marks[j] = OUTLET;
        return true;
    }

    private boolean measure(int j, boolean wide, ValleySection section, TerraceDrainage.HeightSource terrain) {
        // Only a recording consumes the exact reach. A narrow floodplain can still widen up to a rise of five.
        double decide = stats.capture != null ? Double.POSITIVE_INFINITY
            : !wide && plain(sites[j]) ? 5 : stats.sections ? 4 : 5;
        double rise = section.paused() ? section.resume() : section.measure(sites[j], true, terrain, wide, decide);
        if (section.paused()) return false;
        reaches[j] = Math.max(reaches[j], section.reach());
        if (!wide && plain(sites[j]) && rise < 5 && section.shelf()) marks[j] |= WIDE;
        else if (rise >= (stats.sections ? 4 : 5)) {
            marks[j] |= SEED;
            lows[j] = section.lowKey();
        }
        return true;
    }

    private boolean fullySupported(int i) {
        for (int offset : state.lattice.offset) {
            if ((in.extra()[i + offset] & StoredForm.WRITE_SUPPORT) == 0) return false;
        }
        return true;
    }

    // The packed input has a certified acyclic receiver forest. Also bound malformed fixture walks.
    private boolean hasOutlet(int node) {
        for (int steps = 0; steps < state.lattice.size; steps++) {
            if ((steps & 4095) == 0) in.control().check();
            if ((in.flags()[node] & StoredForm.OCEAN) != 0) return true;
            if (!state.active(node)) return state.terminal(node) != Round6Contracts.Terminal.NONE;
            int r = in.flow().receiver[node];
            if (r < 0 || r == node) return false;
            if (state.lakeId.get(r) >= 0) return state.lakeLevel[state.lakeId.get(r)] <= state.z[node];
            if (state.z[r] > state.z[node]) return false;
            node = r;
        }
        return false;
    }
}
