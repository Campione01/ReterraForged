package raccoonman.reterraforged.world.worldgen.hydrology.v2;

/** Compares the crossing guard with the retained vertices and the coarse retained chord. */
public final class D223PlanformCrossingCases {
    public static void main(String[] args) throws ReflectiveOperationException {
        if (args.length != 1 || !(args[0].equals("legacy") || args[0].equals("fixed"))) {
            throw new IllegalArgumentException("expected legacy or fixed");
        }
        boolean legacy = args[0].equals("legacy");
        double[] noCrossX = {19.5, 30.5, 41.1, 31, 30.1};
        double[] noCrossZ = {10, 10, 11, 9.98, 9.98};
        double[] crossX = {19.5, 30.5, 41.1, 28, 30.1};
        double[] crossZ = {10, 10, 11, 9, 11};
        check("false retained chord", noCrossX, noCrossZ, 2, true, 0, legacy);
        check("missed retained edge", crossX, crossZ, 2, false, 1, legacy);
        check("shared anchor", noCrossX, noCrossZ, 1, false, 0, legacy);
        check("crossing beyond a shared anchor", crossX, crossZ, 1, false, 1, legacy);
    }

    private static void check(String name, double[] x, double[] z, int retainedStart,
                              boolean expectedChord, int expectedCrossings, boolean legacy) throws ReflectiveOperationException {
        int last = x.length - 1;
        boolean chord = crosses(x, z, 0, 1, retainedStart, last);
        int crossings = 0;
        for (int i = 0; i < last; i++) {
            for (int j = i + 2; j < last; j++) {
                if (crosses(x, z, i, i + 1, j, j + 1)) crossings++;
            }
        }
        if (chord != expectedChord || crossings != expectedCrossings) throw new AssertionError(name + " geometry");

        double[][] drawn = {x, z, new double[x.length], new double[x.length], new double[x.length], new double[x.length]};
        var run = new PlanformFixtures.Ground(64, 64, 101f).open().run(PlanformFixtures.on(), 1, null);
        var stage = new PlanformStream(run, 0, 1, drawn, drawn, new Planform.StreamResult());
        double cell = stage.pairHold(10, 10);
        stage.inWindow = new boolean[x.length];
        stage.inWindow[0] = true;
        for (int q = retainedStart; q < last; q++) stage.inWindow[q] = true;
        stage.lines.add(chord(x, z, 0, 1, false));
        stage.lines.add(chord(x, z, retainedStart, last, true));

        var guard = PlanformStream.class.getDeclaredMethod("crosses", double.class);
        guard.setAccessible(true);
        boolean actual = (boolean) guard.invoke(stage, cell);
        System.out.printf("N2 %s | chord=%b retained=%d guard=%b%n", name, chord, crossings, actual);
        if (actual != (legacy ? chord : crossings > 0)) throw new AssertionError(name + " guard");
    }

    private static PlanformGeometry.Line chord(double[] x, double[] z, int first, int last, boolean retained) {
        var line = new PlanformGeometry.Line();
        line.a = first;
        line.b = last;
        line.m = 2;
        line.x = new double[]{x[first], x[last]};
        line.z = new double[]{z[first], z[last]};
        line.asDrawn = retained;
        return line;
    }

    private static boolean crosses(double[] x, double[] z, int a, int b, int c, int d) {
        return PlanformGeometry.segmentsCross(x[a], z[a], x[b], z[b], x[c], z[c], x[d], z[d]);
    }
}
