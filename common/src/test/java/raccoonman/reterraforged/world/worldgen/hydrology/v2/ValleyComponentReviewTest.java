package raccoonman.reterraforged.world.worldgen.hydrology.v2;

import java.util.Arrays;
import java.util.BitSet;
import java.util.List;
import java.util.TreeSet;
import java.util.concurrent.CancellationException;
import java.util.function.BooleanSupplier;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class ValleyComponentReviewTest {
    private static final int EDGE = 129, SIZE = EDGE * EDGE;
    private static final int FIRST = EDGE + 1, LAST = SIZE - EDGE - 2;
    private final ValleyGradeProjection.Counts stats = new ValleyGradeProjection.Counts();
    private final Probe control = new Probe();
    private final ValleyFlood flood = new ValleyFlood(EDGE, control);

    private static final class Probe implements SolveControl {
        BooleanSupplier stop = () -> false;
        int polls;

        @Override public boolean cancelled() {
            polls++;
            return stop.getAsBoolean();
        }

        @Override public void progress(String stage, double fraction) {}
    }

    private record Terrain(ValleySection section, ValleyComponent component) {}

    private Terrain terrain(TerraceDrainage.HeightSource source) {
        var lattice = new Lattice(9, 9, 3);
        float[] base = new float[lattice.size], dz = new float[lattice.size], ones = new float[lattice.size];
        for (int i = 0; i < base.length; i++) base[i] = 160 + i % lattice.width;
        Arrays.fill(dz, -128);
        Arrays.fill(ones, 1);
        byte[] flags = new byte[lattice.size], extra = new byte[lattice.size];
        Arrays.fill(flags, (byte) StoredForm.OWNED);
        Arrays.fill(extra, (byte) StoredForm.WRITE_SUPPORT);
        var state = new ErosionState(lattice, base, flags, ones, ones, 62);
        float[] floor = state.finalElevation();
        var section = new ValleySection(state, 0, 0, dz, floor, flags, extra, new ReadParameters());
        stats.inputs = new ValleyGradeProjection.Inputs(state, new FlowRouting(lattice), dz, floor, flags, extra, control, new BitSet());
        var component = new ValleyComponent(new ReliefCrew(source, control, stats), section, stats);
        return new Terrain(section, component);
    }

    // Keep a reference across finish() to inspect the retired window without relying on GC timing.
    private static Object field(Object owner, String name) throws ReflectiveOperationException {
        var field = owner.getClass().getDeclaredField(name);
        field.setAccessible(true);
        return field.get(owner);
    }

    /** A window around the first corner whose hollow is its last column. */
    @SuppressWarnings("unchecked")
    private ValleyGroup.Window addWindow(ValleyComponent joint, int anchor, int radius) throws ReflectiveOperationException {
        var hot = new BitSet();
        hot.set((2 * radius + 1) * (2 * radius + 1) - 1);
        var find = new ValleyDiscovery.Find(radius, false, false, false, hot, new int[0], null, null);
        stats.workspace.claim(find.bytes());
        var window = new ValleyGroup.Window(anchor, find, 0, 9, 3);
        ((List<ValleyGroup.Window>) field(joint, "windows")).add(window);
        return window;
    }

    // The windows are kept by hand, so what they still hold after their group is no question of GC timing.
    @Test void aSolvedGroupGivesBackEverything() throws ReflectiveOperationException {
        var joint = terrain((x, z) -> 160 + x / 3f).component();
        stats.sections = true;
        var window = addWindow(joint, 3 * 9 + 3, 9);
        assertTrue(stats.workspace.used() > 0);
        joint.solve(new TreeSet<>());
        assertEquals(1, stats.groupMiss);
        assertNull(window.hot);
        assertNull(window.cells);
        assertEquals(0, stats.workspace.used());
    }

    @Test void groupingCanStopInsideOneConnectedGroup() throws ReflectiveOperationException {
        var joint = terrain(null).component();
        stats.sections = true;
        for (int i = 0; i < 129; i++) addWindow(joint, 0, 3);
        control.stop = () -> control.polls == 2;
        assertThrows(CancellationException.class, () -> joint.solve(new TreeSet<>()));
        assertEquals(0, stats.groupMiss);
    }

    @Test void aSingleConstraintSweepCanStopBeforeTheLastRow() {
        int n = 8193;
        double[] limits = new double[n];
        Arrays.fill(limits, 1);
        var rows = new ValleyRows(java.util.stream.IntStream.range(0, n).toArray(), limits);
        rows.grow(n);
        for (int i = 0; i < n; i++) {
            rows.open();
            rows.add(i, 1, false);
            rows.close(i, n, 1);
        }
        rows.merge();
        control.stop = () -> rows.amount(0) > 0;
        assertThrows(CancellationException.class, () -> rows.relax(control));
        assertEquals(0, rows.amount(n - 1));
    }

    private static boolean rim(int k) {
        return k < EDGE || k >= SIZE - EDGE || k % EDGE == 0 || k % EDGE == EDGE - 1;
    }

    // One outlet below the leftmost column. The reverse pass opens that column,
    // and the next step must cross the remaining interior from left to right.
    private static float[] bowl() {
        float[] ground = new float[SIZE];
        for (int k = 0; k < SIZE; k++) if (rim(k)) ground[k] = 10;
        ground[SIZE - EDGE + 1] = 0;
        return ground;
    }

    // During the passes the links hold the labels.
    private float label(int k) { return ValleyFlood.height(flood.outlet[k]); }

    @Test void forwardScanStopsWhileTheLowerRowsAreUnvisited() {
        control.stop = () -> label(FIRST) == 10 && flood.outlet[LAST] == Integer.MAX_VALUE;
        assertThrows(CancellationException.class, () -> flood.levels(bowl()));
    }

    @Test void backwardScanStopsWhileTheOutletColumnIsPartlyOpen() {
        int bottomLeft = SIZE - 2 * EDGE + 1;
        control.stop = () -> label(FIRST) == 10 && label(bottomLeft) == 0 && label(LAST) == 10;
        assertThrows(CancellationException.class, () -> flood.levels(bowl()));
    }

    // One channel winds up from the outlet. Each pair of passes gets it past two bends, the queue has to follow the rest.
    @Test void relaxationStopsBeforeTheOutletReachesTheFarSide() {
        float[] ground = new float[SIZE];
        Arrays.fill(ground, 10);
        for (int row = 1; row < EDGE - 1; row += 2) {
            Arrays.fill(ground, row * EDGE + 1, row * EDGE + EDGE - 1, 0);
            ground[(row + 1) * EDGE + (row % 4 == 1 ? EDGE - 2 : 1)] = 0;
        }
        int near = SIZE - 18 * EDGE + 64;
        control.stop = () -> flood.level[near] == 0 && flood.level[FIRST] == 10;
        assertThrows(CancellationException.class, () -> flood.levels(ground));
        control.stop = () -> false;
        flood.levels(ground);
        assertEquals(0, flood.level[FIRST]);
    }

    @Test void denseScanStopsBeforeTheLastSeed() {
        control.stop = () -> flood.outlet[0] == 0 && flood.outlet[SIZE - 1] == -1;
        assertThrows(CancellationException.class, () -> flood.compute(new float[SIZE]));
    }

    @Test void thePassesOverAPartOfAPanelStopBetweenTheirRows() {
        int[] domain = new int[SIZE];
        for (int k = 0; k < SIZE; k++) domain[k] = rim(k) ? ~k : k;
        control.stop = () -> flood.level[FIRST] == 10 && flood.level[LAST] == 0;
        assertThrows(CancellationException.class, () -> flood.levels(bowl(), domain, SIZE));
        control.stop = () -> flood.level[FIRST] == 10 && flood.level[SIZE - 2 * EDGE + 1] == 0 && flood.level[LAST] == 10;
        assertThrows(CancellationException.class, () -> flood.levels(bowl(), domain, SIZE));
        control.stop = () -> flood.level[FIRST + 1] == 0 && flood.level[LAST] == 10;
        assertThrows(CancellationException.class, () -> flood.levels(bowl(), domain, SIZE));
    }

    @Test void drainStopsAfterTheFirstInteriorCellAndBeforeTheLast() {
        control.stop = () -> flood.outlet[FIRST] >= 0 && flood.outlet[LAST] == -1;
        assertThrows(CancellationException.class, () -> flood.compute(new float[SIZE]));
    }

    @Test void syntheticSurveyCanLoseABitWhenItsBaseIsRoundedFirst() {
        var section = terrain(null).section();
        float survey = (float) section.sample(10, 9, null);
        float rounded = (float) section.raw();
        float roundedFirst = (float) section.sample(10, 9, (x, z) -> rounded);
        assertEquals(106f / 3, survey);
        assertNotEquals(survey, roundedFirst);
    }

    /** What a panel keeps of its native surface gives the survey again when a trial composes it. */
    @Test void aTrialComposesTheSurveyFromTheKeptHeights() {
        TerraceDrainage.HeightSource source = (x, z) -> 160 + x / 3f;
        var section = terrain(source).section();
        var window = new ValleyWindow(6, stats, control);
        window.open(4 * 9 + 4);
        for (int strip = window.strips(section) - 1; strip >= 0; strip--) window.sample(strip, section, source);
        float[] survey = window.initial.clone();
        int point = 7 * 13 + 5; // (11, 13), one block south-west of the centre
        assertEquals(160 + 11 / 3f - 128, survey[point]);
        Arrays.fill(window.initial, Float.NaN);
        window.compose(section, new int[]{4 * 9 + 4}, new int[]{1});
        for (int k = 0; k < survey.length; k++) {
            int dx = Math.abs(k % 13 - 6), dz = Math.abs(k / 13 - 6);
            if (dx < 6 && dz < 6) assertEquals(Float.floatToRawIntBits(survey[k]), Float.floatToRawIntBits(window.initial[k]));
            else assertTrue(Float.isNaN(window.initial[k]), "no control bears on column " + k);
        }
    }
}
