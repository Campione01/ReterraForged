package raccoonman.reterraforged.world.worldgen.hydrology.v2;

import java.util.Arrays;

/**
 * Settles the dry border columns at which the read set ends. A search on each surface finds the exact level of such a column
 * beyond the border, or asks for the panels there.
 */
final class SeamCuts {
    /** Panels between two updates of the upper bounds. Fixed, so no count depends on the number of workers. */
    static final int PANELS_PER_WAVE = 64;
    /** 0.25 to 0.4 s at 0.46 to 0.70 microseconds a step. A running game can lower the number of workers only between two tasks. */
    private static final long STEPS_PER_TASK = 1L << 19;

    /**
     * The cut columns that one panel owns on one surface, without the locked ones, whose level is their own ground. They
     * face panels without a plate, so these arrays fit in the plate budget of those panels. The next task of the same panel
     * and surface goes on at the next port. There is none after the last port.
     */
    private record Answers(int[] ids, float[] levels, int next, int locked, long probes, long popped, long memoHits) {}

    private final RegionalSpill spill;
    private final RegionalSpill.Grid grid;
    private final RegionalSpill.Workers workers;
    private final SeamProof proof;
    /** By surface: the cuts that {@link #certify} lowered, each once. */
    final RegionalSpill.IntList[] lowered = {new RegionalSpill.IntList(), new RegionalSpill.IntList()};

    SeamCuts(RegionalSpill spill, SeamProof proof) {
        this.spill = spill;
        this.proof = proof;
        grid = spill.grid();
        workers = spill.workers;
    }

    /**
     * Coordinator only. Lowers the levels of the cuts to their exact values, and marks in proof.add the panels at each cut
     * that no search could settle. A search takes any valid upper bound, so those of the solve before are good enough.
     */
    void certify() {
        var stats = proof.stats;
        stats.rounds++;
        Arrays.fill(proof.add, false);
        int size = 0;
        for (int p = 0; p < spill.inSet.length; p++) {
            if (spill.inSet[p]) proof.panels[size++] = p;
        }
        var sides = new int[2 * PANELS_PER_WAVE];
        var ports = new int[2 * PANELS_PER_WAVE];
        for (int first = 0; first < size; first += PANELS_PER_WAVE) {
            int n = 0;
            for (int i = first; i < Math.min(size, first + PANELS_PER_WAVE); i++) {
                for (int s = 0; s < 2; s++) {
                    // Without a dry column there is no cut.
                    if (spill.plate[s][proof.panels[i]] == RegionalSpill.Plate.NONE) continue;
                    sides[n] = 2 * proof.panels[i] + s;
                    ports[n++] = 0;
                }
            }
            while (n != 0) n = dispatch(sides, ports, n);
        }
        if (stats.rounds == 1) {
            stats.initialLocked = stats.locked;
            stats.initialSearched = stats.searched;
            stats.initialExhausted = stats.exhausted;
        }
    }

    /**
     * One task for each of the first n sides (twice the panel, plus the surface) from its port on. Keeps the sides that are
     * not finished, in the same order, and returns their number. No search reads a concurrently modified upper bound: only
     * the coordinator lowers them, in canonical order after the last task.
     */
    private int dispatch(int[] sides, int[] ports, int n) {
        workers.control().check();
        int lanes = proof.reserve(Math.min(n, workers.pool().threads()), 0);
        var answers = new Answers[n];
        int[] left = new int[1];
        SeamTasks.run(workers.pool(), lanes, n, i -> answers[i] = search(sides[i] / 2, sides[i] % 2, ports[i]), i -> {
            apply(answers[i], sides[i] % 2);
            if (answers[i].next == spill.ports) return;
            sides[left[0]] = sides[i];
            ports[left[0]++] = answers[i].next;
        });
        return left[0];
    }

    private void apply(Answers answers, int surface) {
        float[] level = spill.level[surface];
        var stats = proof.stats;
        stats.tasks++;
        stats.probes += answers.probes;
        stats.popped += answers.popped;
        stats.memoHits += answers.memoHits;
        stats.locked += answers.locked;
        stats.searched += answers.ids.length;
        for (int i = 0; i < answers.ids.length; i++) {
            int id = answers.ids[i];
            if (Float.isNaN(answers.levels[i])) {
                stats.exhausted++;
                addNeighbours(grid.portX(id), grid.portZ(id));
            } else if (answers.levels[i] < level[id]) {
                level[id] = answers.levels[i];
                lowered[surface].add(id);
            }
        }
    }

    private Answers search(int p, int surface, int port) {
        float[] rim = spill.plate[surface][p].rim();
        var slot = proof.take();
        slot.probes = slot.popped = slot.memoHits = 0;
        float[] level = spill.level[surface];
        int ox = p % grid.tilesX() * grid.stride(), oz = p / grid.tilesX() * grid.stride();
        int size = 0, locked = 0, j = port;
        RegionalSpill.Scratch work = null;
        try {
            SeamSearch search = null;
            for (; j < rim.length; j++) {
                float ground = rim[j];
                if (Float.isNaN(ground)) continue;
                int x = ox + spill.portX[j], z = oz + spill.portZ[j];
                if (!ownsCut(p, x, z)) continue;
                int id = grid.id(x, z);
                if (Float.floatToRawIntBits(level[id]) == Float.floatToRawIntBits(ground)) {
                    locked++;
                    continue;
                }
                // A full table is about to forget its columns anyway, so nothing is read twice because the task ends.
                if (search != null && (search.full() || slot.popped >= STEPS_PER_TASK)) break;
                if (search == null) {
                    work = spill.take();
                    var source = workers.base() == null ? null
                        : ((TerraceDrainage.ParallelHeightSource) workers.base()).pointSampler();
                    if (source != null && workers.demand() != null)
                        source = workers.demand().points(source, surface == 0
                            ? SeamDemand.Reason.BEFORE_CUT : SeamDemand.Reason.AFTER_CUT);
                    search = work.compress.search(grid, work.sampler[surface], source, workers.control(),
                        slot, level, work.parent, work.panel);
                }
                var trace = workers.demand();
                long popped = slot.popped, start = trace == null ? 0 : trace.probeCpu();
                slot.levels[size] = search.escape(x, z, ground);
                slot.ids[size++] = id;
                if (trace != null) trace.searched(id, slot.popped - popped, start < 0 ? -1 : trace.probeCpu() - start);
            }
            return new Answers(Arrays.copyOf(slot.ids, size), Arrays.copyOf(slot.levels, size), j, locked,
                slot.probes, slot.popped, slot.memoHits);
        } finally {
            if (work != null) spill.give(work);
            proof.give(slot);
        }
    }

    /** Shared corners use the lowest included panel index exactly once. */
    private boolean ownsCut(int panel, int x, int z) {
        boolean open = false;
        int stride = grid.stride();
        for (int b = Math.max(0, (z - 1) / stride); b <= Math.min(grid.tilesZ() - 1, z / stride); b++) {
            for (int a = Math.max(0, (x - 1) / stride); a <= Math.min(grid.tilesX() - 1, x / stride); a++) {
                int p = b * grid.tilesX() + a;
                if (!spill.inSet[p]) open = true;
                else if (p < panel) return false;
            }
        }
        return open;
    }

    private void addNeighbours(int x, int z) {
        int stride = grid.stride();
        for (int b = Math.max(0, (z - 1) / stride); b <= Math.min(grid.tilesZ() - 1, z / stride); b++) {
            for (int a = Math.max(0, (x - 1) / stride); a <= Math.min(grid.tilesX() - 1, x / stride); a++) {
                proof.add[b * grid.tilesX() + a] = true;
            }
        }
    }
}
