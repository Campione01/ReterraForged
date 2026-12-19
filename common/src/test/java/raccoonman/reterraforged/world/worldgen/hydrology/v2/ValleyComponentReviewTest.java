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
    private final ValleyComponent.Flood flood = new ValleyComponent.Flood(EDGE, control);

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
        var component = new ValleyComponent(state, section, source, dz, floor, flags, extra, new BitSet(), control, stats);
        return new Terrain(section, component);
    }

    // Keep a reference across finish() to inspect the retired window without relying on GC timing.
    private static Object field(Object owner, String name) throws ReflectiveOperationException {
        var field = owner.getClass().getDeclaredField(name);
        field.setAccessible(true);
        return field.get(owner);
    }

    @SuppressWarnings("unchecked")
    private static Object addWindow(ValleyComponent joint, int radius) throws ReflectiveOperationException {
        var type = Class.forName(ValleyComponent.class.getName() + "$Window");
        var constructor = type.getDeclaredConstructor(ValleyComponent.class, int.class);
        constructor.setAccessible(true);
        Object window = constructor.newInstance(joint, radius);
        ((List<Object>) field(joint, "windows")).add(window);
        return window;
    }

    @Test void retirementDropsAllThreeChargedMasks() throws ReflectiveOperationException {
        var joint = terrain(null).component();
        Object window = addWindow(joint, EDGE / 2);
        String[] masks = {"hot", "visited", "deep"};
        long maskBytes = 0;
        for (String name : masks) {
            BitSet mask = (BitSet) field(window, name);
            assertTrue(mask.size() >= SIZE, name);
            maskBytes += mask.size() / Byte.SIZE;
        }
        long active = stats.workspace.used();
        joint.solve(new TreeSet<>());
        assertEquals(1, stats.groupMiss);
        for (String name : masks) assertNull(field(window, name), name);
        assertEquals(1024L + 16L * SIZE + maskBytes, active - stats.workspace.used());
        assertEquals(1024L + 20L * SIZE, stats.workspace.used()); // only the shared flood
    }

    @Test void groupingCanStopInsideOneConnectedGroup() throws ReflectiveOperationException {
        var joint = terrain(null).component();
        stats.sections = true;
        for (int i = 0; i < 129; i++) addWindow(joint, 3);
        control.stop = () -> control.polls == 2;
        assertThrows(CancellationException.class, () -> joint.solve(new TreeSet<>()));
        assertEquals(0, stats.groupMiss);
    }

    @Test void aSingleConstraintSweepCanStopBeforeTheLastRow() {
        var rows = new ValleyComponent.Constraint[8193];
        var vars = new ValleyComponent.Variable[rows.length];
        for (int i = 0; i < rows.length; i++) {
            vars[i] = new ValleyComponent.Variable(i, -2, 100, 1);
            rows[i] = new ValleyComponent.Constraint();
            rows[i].add(vars[i], 1);
            rows[i].finish(1);
        }
        control.stop = () -> vars[0].dual > 0;
        assertThrows(CancellationException.class, () -> ValleyComponent.sweep(rows, control));
        assertEquals(0, vars[rows.length - 1].dual);
    }

    private static boolean rim(int k) {
        return k < EDGE || k >= SIZE - EDGE || k % EDGE == 0 || k % EDGE == EDGE - 1;
    }

    // One outlet below the leftmost column. The reverse pass opens that column,
    // then FIFO propagation must cross the remaining interior from left to right.
    private static float[] bowl() {
        float[] ground = new float[SIZE];
        for (int k = 0; k < SIZE; k++) if (rim(k)) ground[k] = 10;
        ground[SIZE - EDGE + 1] = 0;
        return ground;
    }

    @Test void forwardScanStopsWhileTheLowerRowsAreUnvisited() {
        control.stop = () -> flood.level[FIRST] == 10 && flood.level[LAST] == 0;
        assertThrows(CancellationException.class, () -> flood.levels(bowl()));
    }

    @Test void backwardScanStopsWhileTheOutletColumnIsPartlyOpen() {
        int bottomLeft = SIZE - 2 * EDGE + 1;
        control.stop = () -> flood.level[FIRST] == 10 && flood.level[bottomLeft] == 0 && flood.level[LAST] == 10;
        assertThrows(CancellationException.class, () -> flood.levels(bowl()));
    }

    @Test void relaxationStopsBeforeTheOutletReachesTheFarSide() {
        control.stop = () -> flood.level[FIRST + 1] == 0 && flood.level[LAST] == 10;
        assertThrows(CancellationException.class, () -> flood.levels(bowl()));
    }

    @Test void denseScanStopsBeforeTheLastSeed() {
        control.stop = () -> flood.outlet[0] == 0 && flood.outlet[SIZE - 1] == -1;
        assertThrows(CancellationException.class, () -> flood.compute(new float[SIZE]));
    }

    @Test void sparseScanStopsBeforeTheLastSeed() {
        int[] domain = new int[SIZE];
        for (int k = 0; k < SIZE; k++) domain[k] = rim(k) ? ~k : k;
        control.stop = () -> flood.outlet[0] == 0 && flood.outlet[SIZE - 1] == -2;
        assertThrows(CancellationException.class, () -> flood.project(new float[SIZE], domain));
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

    @Test void productionTrialMatchesTheFloatHeightSurvey() throws ReflectiveOperationException {
        var joint = terrain((x, z) -> 160 + x / 3f).component();
        Object window = addWindow(joint, 3);
        var open = window.getClass().getDeclaredMethod("open", int.class, window.getClass());
        open.setAccessible(true);
        open.invoke(window, 3 * 9 + 3, null);
        var sample = window.getClass().getDeclaredMethod("sample", int.class);
        sample.setAccessible(true);
        int point = 3 * 7 + 4; // (10, 9), one block east of the centre
        float survey = ((float[]) field(window, "initial"))[point];
        float trial = ((Double) sample.invoke(window, point)).floatValue();
        assertEquals(160 + 10 / 3f - 128, survey);
        assertEquals(Float.floatToRawIntBits(survey), Float.floatToRawIntBits(trial));
    }
}
