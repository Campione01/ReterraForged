package raccoonman.reterraforged.world.worldgen.hydrology.v2;

import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Locale;

/** Regression witnesses for the cutoff, coarse crossing and relict finalization findings. */
public final class D210PlanformFixtures {
    public static void main(String[] args) throws ReflectiveOperationException {
        boolean passed = shortcutFloor();
        passed &= coveredCrossing();
        passed &= hardRelictClip();
        System.exit(passed ? 0 : 1);
    }

    private static boolean shortcutFloor() throws ReflectiveOperationException {
        var run = new PlanformFixtures.Ground(64, 64, 101f).open().run(PlanformFixtures.on(), 2, null);
        var drawn = PlanformFixtures.rows(new double[]{20, 80, 200, 80}, 10, 100, 0);
        var stage = new PlanformStream(run, 0, 1, drawn, drawn, new Planform.StreamResult());
        stage.act = new double[]{1, 1, 1, 1};
        var neck = new PlanformGeometry.Line();
        neck.m = 4;
        neck.x = new double[]{45, 66, 66, 45};
        neck.z = new double[]{34, 24, 58, 44.5};
        neck.v = new int[]{0, 1, 2, 3};
        neck.lv = new double[]{100, 100, 100, 100};

        int start = run.nodeAt(45, 34);
        int end = run.nodeAt(45, 44.5);
        int midpoint = run.nodeAt(45, 39.25);
        boolean endpoints = run.owner[start] == 0 && run.clear[start] > 0f
            && run.owner[end] == 0 && run.clear[end] > 0f && midpoint != start && midpoint != end;
        Method check = PlanformStream.class.getDeclaredMethod("cuttable", PlanformGeometry.Line.class, int.class, int.class);
        check.setAccessible(true);
        float midpointClearance = run.clear[midpoint];
        boolean ownedMidpoint = run.owner[midpoint] == 0 && midpointClearance > 0f;
        boolean ownedFloor = (boolean) check.invoke(stage, neck, 0, 3);
        run.clear[midpoint] = 0f;
        boolean ownedNonFloor = (boolean) check.invoke(stage, neck, 0, 3);
        run.clear[midpoint] = midpointClearance;
        run.owner[midpoint] = 1;
        double interpolatedClearance = run.clearance(0, 45, 39.25);
        boolean foreignFloor = (boolean) check.invoke(stage, neck, 0, 3);
        return report("R4 D100 midpoint must be owned floor",
            endpoints && ownedMidpoint && interpolatedClearance > 0.0 && ownedFloor && !ownedNonFloor && !foreignFloor,
            String.format(Locale.ROOT, "midpoint owner=%d raw clearance=%.7f interpolated clearance=%.7f | owned floor=%b owned non-floor=%b foreign=%b",
                run.owner[midpoint], run.clear[midpoint], interpolatedClearance, ownedFloor, ownedNonFloor, foreignFloor));
    }

    private static boolean coveredCrossing() throws ReflectiveOperationException {
        var run = new PlanformFixtures.Ground(64, 64, 101f).open().run(PlanformFixtures.on(), 1, null);
        Method check = PlanformStream.class.getDeclaredMethod("crosses", double.class);
        check.setAccessible(true);

        var drawn = PlanformFixtures.rows(new double[]{20, 80, 200, 80}, 10, 100, 0);
        var windows = crossingStage(run, drawn, new boolean[drawn[0].length]);
        double cell = windows.pairHold(10, 10);
        var a = segment(19.5, 10, 30.5, 10);
        var b = segment(41.1, 11, 30.1, 9.98);
        windows.lines.add(a);
        windows.lines.add(b);
        boolean exact = properCrossing(a, b);
        boolean twoWindows = (boolean) check.invoke(windows, cell);

        var evolving = segment(3, -100.5, 3, 100.5);
        evolving.b = 1;
        var fixed = segment(-100.5, 8, 100.5, 8);
        double[][] withFixed = {{3, 3, fixed.x[0], fixed.x[1]}, {-100.5, 100.5, fixed.z[0], fixed.z[1]}};
        var fixedStage = crossingStage(run, withFixed, new boolean[]{true, false, false, false});
        fixedStage.lines.add(evolving);
        boolean fixedExact = properCrossing(evolving, fixed);
        boolean fixedLine = (boolean) check.invoke(fixedStage, cell);

        windows.lines.clear();
        windows.lines.add(a);
        windows.lines.add(segment(30.5, 10, 34, 18));
        boolean sharedEndpoint = (boolean) check.invoke(windows, cell);
        return report("R5 D101 covered segment extents",
            exact && twoWindows && fixedExact && fixedLine && !sharedEndpoint,
            String.format(Locale.ROOT, "cell=%.1f starts=%d,%d exact=%b windows=%b fixed exact=%b fixed=%b shared endpoint=%b",
                cell, windows.fixed.cellOf(a.x[0]), windows.fixed.cellOf(b.x[0]), exact, twoWindows, fixedExact, fixedLine, sharedEndpoint));
    }

    private static PlanformStream crossingStage(Planform.Run run, double[][] drawn, boolean[] inWindow) {
        var stage = new PlanformStream(run, 0, 1, drawn, drawn, new Planform.StreamResult());
        stage.fixed = new PlanformGeometry.Grid(stage.pairHold(10, 10), drawn[0].length);
        stage.inWindow = inWindow;
        for (int q = 0; q < drawn[0].length; q++) {
            stage.fixed.add(drawn[0][q], drawn[1][q], -1, q);
        }
        return stage;
    }

    private static PlanformGeometry.Line segment(double x0, double z0, double x1, double z1) {
        var line = new PlanformGeometry.Line();
        line.m = 2;
        line.x = new double[]{x0, x1};
        line.z = new double[]{z0, z1};
        return line;
    }

    private static boolean properCrossing(PlanformGeometry.Line a, PlanformGeometry.Line b) {
        return PlanformGeometry.segmentsCross(a.x[0], a.z[0], a.x[1], a.z[1], b.x[0], b.z[0], b.x[1], b.z[1]);
    }

    private static boolean hardRelictClip() {
        var run = new PlanformFixtures.Ground(64, 64, 101f).open().run(PlanformFixtures.on(), 1, null);
        var result = new Planform.StreamResult();
        result.line = PlanformFixtures.rows(new double[]{20, 120, 320, 120}, 10, 100, 0);
        result.relictWidths = new double[result.line[0].length];
        Arrays.fill(result.relictWidths, 10);
        result.cutoffs.add(cutoff(0, 468, new double[]{174, 120, 100, 120, 100, 225, 180, 225, 180, 121}));
        result.cutoffs.add(cutoff(1, 476, new double[]{145, 155, 235, 155, 235, 185, 145, 185, 145, 164}));
        PlanformRelicts.finishRelicts(run, 0, result);

        int olderOpen = 0, olderOxbows = 0, youngerOxbows = 0;
        for (var relict : result.relicts) {
            if (relict.cutoff == 0 && relict.kind == ChannelVectors.KIND_OPEN_BRANCH) olderOpen++;
            if (relict.cutoff == 0 && relict.kind == ChannelVectors.KIND_OXBOW) olderOxbows++;
            if (relict.cutoff == 1 && relict.kind == ChannelVectors.KIND_OXBOW) youngerOxbows++;
        }
        var contacts = sampleRelictContacts(result);
        return report("R6 D185 hard relict clip",
            result.cutoffs.size() == 2 && result.relicts.size() == 2 && olderOpen == 0 && olderOxbows == 1 && youngerOxbows == 1
                && contacts.olderWet() > 0 && contacts.youngerWet() > 0 && contacts.count() == 0,
            "east/south contacts=" + contacts.count() + " first=" + contacts.first() + " | kept=" + result.relicts.size()
                + " older OPEN_BRANCH=" + olderOpen + " older OXBOW=" + olderOxbows + " younger OXBOW=" + youngerOxbows
                + " | wet columns by cutoff=" + contacts.olderWet() + "," + contacts.youngerWet());
    }

    private record Contacts(int count, String first, int olderWet, int youngerWet) {}

    /** Sample both relicts as packed vector streams with the regular reader. */
    private static Contacts sampleRelictContacts(Planform.StreamResult result) {
        int streams = result.relicts.size() + 1;
        int[] start = new int[streams + 1];
        start[1] = result.line[0].length;
        for (int s = 1; s < streams; s++) start[s + 1] = start[s] + result.relicts.get(s - 1).x.length;
        int vertices = start[streams];
        float[] x = new float[vertices], z = new float[vertices], water = new float[vertices];
        float[] depth = new float[vertices], width = new float[vertices], age = new float[streams];
        int[] order = new int[streams], receiving = new int[streams], parent = new int[streams];
        byte[] kind = new byte[streams], end = new byte[streams];
        for (int q = 0; q < start[1]; q++) {
            x[q] = (float) result.line[0][q];
            z[q] = (float) result.line[1][q];
            water[q] = (float) result.line[2][q];
            depth[q] = 2;
            width[q] = 10;
        }
        Arrays.fill(order, 1);
        Arrays.fill(receiving, -1);
        parent[0] = -1;
        end[0] = ChannelVectors.END_OCEAN;
        for (int s = 1; s < streams; s++) {
            var relict = result.relicts.get(s - 1);
            kind[s] = relict.kind;
            parent[s] = relict.stream;
            age[s] = (float) relict.age;
            boolean open = relict.kind == ChannelVectors.KIND_OPEN_BRANCH;
            if (open) receiving[s] = relict.stream;
            end[s] = open ? ChannelVectors.END_JOIN : ChannelVectors.END_CLOSED;
            for (int i = 0; i < relict.x.length; i++) {
                int q = start[s] + i;
                x[q] = (float) relict.x[i];
                z[q] = (float) relict.z[i];
                water[q] = (float) relict.level;
                depth[q] = (float) relict.depth[i];
                width[q] = (float) relict.width[i];
            }
        }

        var parameters = new ReadParameters().set("bendAsymmetry", "1").set("lakeStrip", "2");
        int cells = 16, cellSize = ChannelVectors.INDEX_CELL;
        int[] offsets = new int[cells * cells + 1];
        var segments = new ArrayList<Integer>();
        for (int cell = 0; cell < cells * cells; cell++) {
            offsets[cell] = segments.size();
            int cx = cell % cells, cz = cell / cells;
            for (int s = 0; s < streams; s++) {
                for (int q = start[s]; q + 1 < start[s + 1]; q++) {
                    double reach = ChannelVectors.reach(parameters, Math.max(width[q], width[q + 1]));
                    if (cx >= Math.floor((Math.min(x[q], x[q + 1]) - reach) / cellSize)
                        && cx <= Math.floor((Math.max(x[q], x[q + 1]) + reach) / cellSize)
                        && cz >= Math.floor((Math.min(z[q], z[q + 1]) - reach) / cellSize)
                        && cz <= Math.floor((Math.max(z[q], z[q + 1]) + reach) / cellSize)) segments.add(q);
                }
            }
        }
        offsets[cells * cells] = segments.size();
        var vectors = ChannelVectors.of(start, x, z, water, depth, width, order, receiving, end, kind, parent, age,
            new float[0], new int[0], 0, 0, cells, cells, offsets, segments.stream().mapToInt(Integer::intValue).toArray());
        var header = new StoredForm.Header(0, 0, 8, 64, 64, 0, parameters);
        var flags = new byte[StoredForm.EDGE * StoredForm.EDGE];
        Arrays.fill(flags, (byte) StoredForm.OWNED);
        var tile = new StoredForm.Tile(0, 0, new short[flags.length], null, flags, null);
        var form = new StoredForm(header, new StoredForm.Tile[]{tile}, vectors);
        var reader = new FluvialReader(header, form.source(), vectors);

        int edge = 128;
        int[] ids = new int[edge * edge];
        Arrays.fill(ids, -1);
        var sample = new BlockSample();
        int olderWet = 0, youngerWet = 0;
        for (int j = 0, q = 0; j < edge; j++) {
            for (int i = 0; i < edge; i++, q++) {
                reader.sample(115 + i, 115 + j, 101, sample);
                if (!Double.isFinite(sample.water) || sample.relict < 1) continue;
                ids[q] = sample.relict;
                int cutoff = result.relicts.get(sample.relict - 1).cutoff;
                if (cutoff == 0) olderWet++;
                if (cutoff == 1) youngerWet++;
            }
        }
        int contacts = 0;
        String first = null;
        for (int j = 0; j + 1 < edge; j++) {
            for (int i = 0; i + 1 < edge; i++) {
                int p = j * edge + i;
                if (ids[p] < 0) continue;
                for (int q : new int[]{p + 1, p + edge}) {
                    if (ids[q] < 0 || ids[q] == ids[p]) continue;
                    contacts++;
                    if (first == null) first = (115 + i) + "," + (115 + j) + " relicts " + ids[p] + "/" + ids[q];
                }
            }
        }
        return new Contacts(contacts, first, olderWet, youngerWet);
    }

    private static Planform.Cutoff cutoff(int index, int iteration, double[] geometry) {
        var cutoff = new Planform.Cutoff();
        cutoff.index = index;
        cutoff.stream = 0;
        cutoff.width = 10;
        cutoff.level = 99;
        cutoff.iteration = iteration;
        var rows = PlanformFixtures.rows(geometry, 10, 99, 0);
        cutoff.loopX = rows[0];
        cutoff.loopZ = rows[1];
        cutoff.loopT = new double[cutoff.loopX.length];
        return cutoff;
    }

    private static boolean report(String name, boolean passed, String detail) {
        System.out.println((passed ? "PASS " : "FAIL ") + name + " | " + detail);
        return passed;
    }
}
