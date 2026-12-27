package raccoonman.reterraforged.world.worldgen.hydrology.v2;

import java.util.BitSet;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * The frozen survey in lanes. Every examined site is measured on its own. The route of a shallow one to an outlet
 * depends on the certified routes of all sites before it, so the routes run in site order. That one lane works on the
 * part measured last while the others measure the next part.
 *
 * <p>Nearly all time of a route goes into the heights it reads. So the lane that measures a site also searches ahead for
 * its route and leaves the heights on a tape. The search that decides takes the same steps and hardly samples.
 */
final class ReliefSurvey {
    // For each lane: the sites of a part, and the heights on its tape.
    private static final int SITES = 512, HEIGHTS = 1 << 15;
    // The nodes one search ahead may visit, and the heights it may keep.
    private static final int AHEAD = 2048, KEPT = 8192;
    // An even power of two.
    private static final int FINE_TILES = 64, ROUTE_TILES = 256;
    // A measured site is shut off by wet ground, deep, or the packed column its route starts from.
    private static final long SHUT = -1, DEEP = -2;

    private final ReliefCrew crew;
    private final BitSet candidates;
    private final int h, width;
    private final ValleySection[] sections;
    private final ValleyPaths.Scout[] scouts;
    private final ValleySection routeSection;
    private final ValleyPaths routes;
    private final long borrowed;
    private Part open, measured;
    private final SiteRuns runs;
    private int most, routed;
    // For the log only.
    private int parts, sitesAlone;
    private long ahead, lost;

    static final class Part {
        final int[] sites, from, count;
        final long[] lows;
        final float[] tape;
        final AtomicInteger taken = new AtomicInteger();
        int size;

        static long bytes(int sites, int heights) { return 256 + 20L * sites + 4L * heights; }

        Part(int sites, int heights) {
            this.sites = new int[sites];
            from = new int[sites];
            count = new int[sites];
            lows = new long[sites];
            tape = new float[heights];
        }

        // What does not fit is sampled again.
        void keep(int i, float[] heights, int size) {
            int at = taken.getAndAdd(size);
            from[i] = Math.min(at, tape.length);
            count[i] = Math.min(size, tape.length - from[i]);
            System.arraycopy(heights, 0, tape, from[i], count[i]);
        }
    }

    ReliefSurvey(ReliefCrew crew, ValleySection section, ValleyGradeProjection.Inputs in,
                 ValleyGradeProjection.Workspace workspace, BitSet candidates) {
        this(crew, section, in, workspace, candidates, crew.lanes * SITES, crew.lanes * HEIGHTS, AHEAD);
    }

    /**
     * Adds every site to {@code candidates} that is deep or has no route to an outlet. The sites of a part, the heights
     * on its tape and the nodes of a search ahead change only the time this takes.
     */
    ReliefSurvey(ReliefCrew crew, ValleySection section, ValleyGradeProjection.Inputs in,
                 ValleyGradeProjection.Workspace workspace, BitSet candidates, int sites, int heights, int ahead) {
        this.crew = crew;
        this.candidates = candidates;
        h = (int) in.state().lattice.spacing;
        width = in.state().lattice.width;
        int size = Math.min(sites, in.state().lattice.size), shared = ValleyPaths.capacity(in.state().lattice.size);
        // One SiteRuns square has 16 sites on an axis. At pitch h/4 their centres span
        // [0,60] and the search adds 32 either way. Tiles -2 through 5 fit without a collision.
        // Spend the freed cache space on longer prefixes for the ordered lane of the next turn.
        boolean longer = h % 4 == 0 && ahead == AHEAD && crew.terrain(0) instanceof HeightColumns;
        int tiles = longer ? 64 : ROUTE_TILES;
        int kept = longer ? 4 * KEPT : KEPT;
        if (longer) ahead *= 4;
        long before = workspace.used();
        workspace.claim(4096 + 2 * Part.bytes(size, heights) + SiteRuns.bytes(size) + ValleyPaths.Scout.hintBytes(shared)
            + ValleySection.surveyorBytes(h, FINE_TILES, ROUTE_TILES)
            + crew.lanes * (ValleySection.surveyorBytes(h, FINE_TILES, tiles) + ValleyPaths.Scout.bytes(ahead, kept)));
        open = new Part(size, heights);
        measured = new Part(size, heights);
        // The first part only shows how many heights a site needs here.
        most = Math.min(size, 64 * crew.lanes);
        runs = new SiteRuns(crew, width, size);
        var lane = new ValleyGradeProjection.Inputs(in.state(), in.flow(), in.dz(), in.floor(), in.flags(), in.extra(),
            crew.control, in.blocked());
        routeSection = section.surveyor(FINE_TILES, ROUTE_TILES);
        routes = new ValleyPaths(routeSection, null, lane, workspace);
        var hints = ValleyPaths.Scout.hints(shared);
        sections = new ValleySection[crew.lanes];
        scouts = new ValleyPaths.Scout[crew.lanes];
        for (int i = 0; i < sections.length; i++) {
            sections[i] = section.surveyor(FINE_TILES, tiles);
            scouts[i] = new ValleyPaths.Scout(lane, ahead, kept, hints);
        }
        borrowed = workspace.used() - before;
    }

    long borrowed() { return borrowed; }

    /** Heights the lanes have left for the ordered search, and those it has sampled itself. */
    long ahead() { return ahead; }
    long alone() { return routes.sampled(); }

    String cost() {
        return "parts=" + parts + " ahead=" + ahead + " lost=" + lost + " alone=" + alone() + " sitesAlone=" + sitesAlone;
    }

    /** Sites come in ascending order. */
    void add(int site) {
        open.sites[open.size++] = site;
        if (open.size == most) advance();
    }

    void finish() {
        if (open.size > 0) advance();
        if (measured.size > 0) advance();
    }

    private void advance() {
        var ready = measured;
        var part = open;
        runs.clear();
        for (int i = 0; i < part.size; i++) runs.add(part.sites[i], i);
        runs.cut();
        int first = ready.size > 0 ? 1 : 0;
        crew.run(crew.lanes, first + runs.count, (lane, unit) -> unit < first ? route(ready, lane)
            : runs.turn(lane, unit - first, (own, i) -> {
                part.lows[i] = trough(part, i, own);
                return true;
            }));
        int taken = part.taken.get();
        parts++;
        ahead += taken;
        lost += Math.max(0, taken - part.tape.length);
        // As many sites as fill three quarters of the tape if they need as much as these.
        most = (int) Math.clamp((long) part.size * part.tape.length * 3 / 4 / Math.max(1, taken),
            Math.min(crew.lanes, part.sites.length), part.sites.length);
        routed = 0;
        ready.size = 0;
        ready.taken.set(0);
        measured = part;
        open = ready;
    }

    private long trough(Part part, int i, int lane) {
        int site = part.sites[i];
        var section = sections[lane];
        var terrain = crew.terrain(lane);
        double near = section.measure(site, false, terrain, false, ReliefPanel.TARGET);
        if (!(near < ReliefPanel.TARGET)) return DEEP;
        long low = near == 0 ? low(site, width, h, section, terrain) : section.lowKey();
        if (low == SHUT) return SHUT;
        low = ValleyPaths.descend(low, h, section, terrain);
        var scout = scouts[lane];
        scout.search(site, low, ReliefPanel.TARGET, section, terrain);
        part.keep(i, scout.heights, scout.size);
        return low;
    }

    private boolean route(Part part, int lane) {
        while (routed < part.size) {
            int i = routed++;
            long low = part.lows[i];
            if (low == SHUT) continue;
            if (low == DEEP) {
                candidates.set(part.sites[i]);
                continue;
            }
            long before = routes.sampled();
            if (!routes.drainsAt(low, ReliefPanel.TARGET, routeSection, crew.terrain(lane), part.tape, part.from[i],
                part.from[i] + part.count[i])) candidates.set(part.sites[i]);
            if (routes.sampled() > before) sitesAlone++;
            crew.control.check();
            if (crew.late(lane)) return routed == part.size;
        }
        return true;
    }

    /** The lowest dry column of the search pitch around a site, packed as z and x, or -1 without one. */
    static long low(int site, int width, int h, ValleySection section, TerraceDrainage.HeightSource terrain) {
        int cx = site % width * h, cz = site / width * h;
        int pitch = Math.max(1, h / 4);
        int half = h / (2 * pitch) * pitch;
        long low = -1;
        double best = Double.POSITIVE_INFINITY;
        for (int z = cz - half; z <= cz + half; z += pitch) {
            for (int x = cx - half; x <= cx + half; x += pitch) {
                double value = section.survey(x, z, terrain);
                if (Double.isFinite(value) && value < best) {
                    low = ((long) z << 32) | Integer.toUnsignedLong(x);
                    best = value;
                }
            }
        }
        return low;
    }
}
