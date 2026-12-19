package raccoonman.reterraforged.world.worldgen.hydrology.v2;

import raccoonman.reterraforged.world.worldgen.hydrology.v2.AdaptiveDrainage.Reason;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.AdaptiveDrainage.Refusal;

/** Stable Kahn accumulation. Each bucket owns whole outlet trees. Projecting the
 * original FIFO onto any union of such trees commutes with both dequeue and
 * release: no donor can ever append work to a different bucket. */
final class RegularAccumulation {
    private static final int BUCKETS = 64;
    private static final int UNKNOWN = Integer.MIN_VALUE;
    private static final int OUTLET = -2;

    static long scratchBytes(int workers) {
        return 1024L + 2L * AdaptiveLeaves.arrayBytes(4L * workers * BUCKETS)
            + AdaptiveLeaves.arrayBytes(4L * workers) + 2L * AdaptiveLeaves.arrayBytes(4L * (BUCKETS + 1));
    }
    private final RegularFlow f;
    private final RegularGrid grid;
    private final RegularPoll poll;
    private final int n, bands;
    // The temporary prefixes are bounded by 2 * 64 ints per band. The flood has
    // returned all three work columns and port publication has not begun.
    private final int[] links, roots, queue, sources, recv;
    private final int[] lengths, seeds, cuts, offsets, endSeeds;

    static void apply(RegularFlow flow) {
        new RegularAccumulation(flow).run();
    }

    private RegularAccumulation(RegularFlow flow) {
        f = flow;
        grid = f.mesh.grid;
        poll = new RegularPoll(grid.control);
        n = f.n;
        bands = Math.min(grid.workers(), n);
        recv = f.recv;
        roots = f.basin;
        links = f.selected;
        queue = f.portNodes;
        sources = f.order;
        lengths = new int[bands * BUCKETS];
        seeds = new int[lengths.length];
        cuts = new int[bands];
        offsets = new int[BUCKETS + 1];
        endSeeds = new int[BUCKETS];
    }

    private int start(int band) { return (int) ((long) n * band / bands); }
    private static int bucket(int id) { return (id * 0x9e3779b9) >>> 26; }

    private void run() {
        grid.forRange(bands, this::local);
        stitch();
        grid.forRange(bands, this::group);
        int at = 0;
        for (int b = 0; b < BUCKETS; b++) {
            int seed = offsets[b] = at;
            for (int k = b; k < seeds.length; k += BUCKETS) {
                int size = seeds[k];
                seeds[k] = seed;
                seed += size;
                at += lengths[k];
            }
            endSeeds[b] = seed;
        }
        grid.forRange(bands, this::scatter);
        double runoff = 0;
        for (int i = 0; i < n; i++) {
            if ((i & 1023) == 0) grid.control.check();
            runoff += f.weight[i];
        }
        offsets[BUCKETS] = n;
        grid.forRange(BUCKETS, this::trees);
        finish(runoff);
    }

    // The strict (spill, rank) descent proved in the flood permits path
    // compression within each band. Negative labels refer to first exits.
    private void local(int lo, int hi) {
        int visits = 0;
        for (int band = lo; band < hi; band++) {
            int begin = start(band), end = start(band + 1);
            for (int i = begin; i < end; i++) {
                if ((i & 1023) == 0) poll.check();
                roots[i] = UNKNOWN;
                links[i] = 0;
            }
            int cut = begin;
            for (int i = begin; i < end; i++) {
                if ((visits++ & 1023) == 0) poll.check();
                int j = recv[i];
                if (j < 0) roots[i] = f.mesh.anchor[i];
                else if (j < begin || j >= end) queue[cut++] = j;
                else links[j]++;
                if (roots[i] != UNKNOWN) continue;
                int q = i;
                while (q >= begin && q < end && roots[q] == UNKNOWN && recv[q] >= 0) {
                    if ((visits++ & 1023) == 0) poll.check();
                    q = recv[q];
                }
                int root = q < begin || q >= end ? ~q : roots[q] != UNKNOWN ? roots[q] : f.mesh.anchor[q];
                for (int p = i; p != q; p = recv[p]) {
                    if ((visits++ & 1023) == 0) poll.check();
                    roots[p] = root;
                }
            }
            cuts[band] = cut;
        }
    }

    private void stitch() {
        int visits = 0;
        for (int band = 0; band < bands; band++) {
            for (int k = start(band); k < cuts[band]; k++) {
                if ((visits++ & 1023) == 0) grid.control.check();
                int i = queue[k], j = i;
                links[i]++;
                while (roots[j] < 0) {
                    if ((visits++ & 1023) == 0) grid.control.check();
                    j = ~roots[j];
                }
                int root = roots[j];
                for (int p = i; p != j; ) {
                    if ((visits++ & 1023) == 0) grid.control.check();
                    int next = ~roots[p];
                    roots[p] = root;
                    p = next;
                }
            }
        }
    }

    private void group(int lo, int hi) {
        for (int band = lo; band < hi; band++) {
            int begin = start(band), end = start(band + 1), tail = begin;
            for (int i = begin; i < end; i++) {
                if ((i & 1023) == 0) poll.check();
                // All cross-band targets are already final and never written here.
                int root = roots[i];
                if (root < 0) root = roots[i] = roots[~root];
                int k = band * BUCKETS + bucket(root);
                lengths[k]++;
                if (links[i] == 0) {
                    sources[tail++] = i;
                    seeds[k]++;
                }
            }
            cuts[band] = tail;
        }
    }

    private void scatter(int lo, int hi) {
        for (int band = lo; band < hi; band++) {
            for (int p = start(band); p < cuts[band]; p++) {
                if ((p & 1023) == 0) poll.check();
                int i = sources[p];
                queue[seeds[band * BUCKETS + bucket(roots[i])]++] = i;
            }
        }
    }

    private void trees(int lo, int hi) {
        int dequeued = 0;
        for (int b = lo; b < hi; b++) {
            int tail = endSeeds[b];
            for (int p = offsets[b]; p < tail; p++) {
                if ((dequeued++ & 1023) == 0) poll.check();
                int i = queue[p], j = recv[i];
                if (j < 0) {
                    links[i] = OUTLET;
                    continue;
                }
                f.area[j] += f.area[i];
                f.weight[j] += f.weight[i];
                // Once i has been dequeued its indegree is dead. Save the
                // successor it released to replay the original global order.
                if (--links[j] == 0) {
                    queue[tail++] = j;
                    links[i] = j;
                } else links[i] = -1;
            }
            if (tail != offsets[b + 1]) throw new Refusal(Reason.NO_LEGAL_ROUTE, "cyclic regular flow");
        }
    }

    private void finish(double runoff) {
        int tail = 0, outlets = 0;
        for (int band = 0; band < bands; band++) {
            for (int at = start(band); at < cuts[band]; ) {
                grid.control.check();
                int count = Math.min(1024, cuts[band] - at);
                System.arraycopy(sources, at, sources, tail, count);
                at += count;
                tail += count;
            }
        }
        // Reconstruct inter-tree ordering as well. Only indices move, no
        // further floating-point reductions are performed on the interiors.
        for (int k = 0; k < tail; k++) {
            if ((k & 1023) == 0) grid.control.check();
            int i = sources[k], next = links[i];
            if (next >= 0) sources[tail++] = next;
            else if (next == OUTLET) queue[outlets++] = i;
        }
        if (tail != n) throw new Refusal(Reason.NO_LEGAL_ROUTE, "incomplete regular donor order");
        long exported = 0;
        double discharge = 0;
        for (int k = outlets - 1; k >= 0; k--) {
            if ((k & 1023) == 0) grid.control.check();
            int i = queue[k];
            exported += f.area[i];
            discharge += f.weight[i];
        }
        f.checkDischarge(runoff, exported, discharge);
    }
}
