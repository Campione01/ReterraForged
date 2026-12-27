package raccoonman.reterraforged.world.worldgen.hydrology.v2;

import java.util.Arrays;

/** Q5d-4: the phase boundaries, the flat hash, and a flume with two incision fronts. */
public final class ClimatePulseFixtures {
    private static final int WIDTH = 65, HEIGHT = 13, SPACING = 16;
    private static int passed, failed;

    public static void main(String[] args) {
        parameters();
        flatPin();
        fillCut();
        System.out.printf("%d passed, %d failed%n", passed, failed);
        if (failed != 0) System.exit(1);
    }

    private static void parameters() {
        ErosionParameters p = ErosionParameters.builder().set("streamPowerThreshold", "10").build();
        check("climate pulse defaults to an omitted zero", p.climatePulse == 0.0 && !p.asMap().containsKey("climatePulse"), "");
        int refused = 0;
        for (String value : new String[] {"-0.001", "1.001", "NaN", "Infinity"}) {
            try {
                p.toBuilder().set("climatePulse", value).build();
            } catch (IllegalArgumentException expected) {
                refused++;
            }
        }
        check("climate pulse rejects invalid strengths", refused == 4, "refused " + refused);
        ErosionParameters full = p.toBuilder().set("climatePulse", "1").build();
        ClimatePulse pulse = new ClimatePulse(full);
        check("climate pulse retains the setting in a builder copy", full.toBuilder().build().climatePulse == 1.0, "");
        check("climate pulse dry endpoints and factors", factors(pulse.at(16), 0.7, 13) && factors(pulse.at(22), 0.7, 13), "");
        check("climate pulse wet endpoints and factors", factors(pulse.at(23), 1.4, 8) && factors(pulse.at(27), 1.4, 8), "");
        check("climate pulse outside steps 16 to 27 is flat", factors(pulse.at(15), 1, 10) && factors(pulse.at(28), 1, 10), "");
        ClimatePulse half = new ClimatePulse(p.toBuilder().set("climatePulse", "0.5").build());
        check("climate pulse interpolates both factors", factors(half.at(18), 0.85, 11.5) && factors(half.at(25), 1.2, 9), "");
    }

    private static boolean factors(ClimatePulse.Step step, double rain, double threshold) {
        return Math.abs(step.rain() - rain) < 1e-12 && Math.abs(step.erosion().streamPowerThreshold - threshold) < 1e-12;
    }

    private static void flatPin() {
        var island = new SyntheticIsland(7, GateFixtures.SEA, 3072, 3072, 2700);
        var in = GateFixtures.input(island, 1, false, null, null);
        var p = in.erosion.toBuilder().set("climatePulse", "0").build();
        var explicit = new HydrologyInput(in.originX, in.originZ, in.spacing, in.width, in.height, in.seaLevel,
            in.baseElevation, in.nodeKind, in.owned, in.erodibility, in.rain, p, in.network, in.read,
            in.control, in.threadFactory, in.boundaryMode);
        String hash = GateFixtures.legacyHash(HydrologySolver.solve(explicit).stored);
        check("explicit flat climate retains the island hash", GateFixtures.PINNED_ISLAND.equals(hash), hash);
    }

    private static void fillCut() {
        var flat = flume("0");
        var pulse = flume("1");
        int[] untreated = treads(flat), cut = treads(pulse);
        check("two-incision pulse leaves two tread levels", untreated[0] == 0 && untreated[1] == 0
            && cut[0] >= 3 && cut[1] >= 3,
            "flat " + untreated[0] + "/" + untreated[1] + " pulse " + cut[0] + "/" + cut[1]);
        check("dry phase lays a floor the wet cut leaves behind", cut[2] >= 3, "dry-phase paid and filled tread nodes " + cut[2]);
    }

    private static int[] treads(HydrologySolver.Detailed run) {
        int[] counts = new int[3];
        var s = run.state;
        var t = run.network.terraces;
        if (t == null || t.levels == null) return counts;
        for (int i = 0; i < t.levels.length; i++) {
            int level = t.levels[i];
            if (level == 0) continue;
            counts[level - 1]++;
            int age = s.floorRecord.step(i);
            if (age >= 16 && age <= 22 && s.floorRecord.height(i) > s.z0[i] && s.deposited.get(i) > 0.01f) counts[2]++;
        }
        return counts;
    }

    private static HydrologySolver.Detailed flume(String pulse) {
        int size = WIDTH * HEIGHT;
        float[] base = new float[size], units = new float[size];
        byte[] kind = new byte[size], owned = new byte[size];
        Arrays.fill(units, 1f);
        Arrays.fill(owned, (byte) 1);
        for (int z = 0; z < HEIGHT; z++) for (int x = 0; x < WIDTH; x++) {
            int i = z * WIDTH + x;
            int bank = Math.abs(z - HEIGHT / 2);
            double bankHeight = 0.2 * Math.min(bank, 2) + 2 * Math.max(0, bank - 2);
            base[i] = (float) (80 + 0.9 * x + bankHeight);
            if (x > 34) base[i] += 5;
            kind[i] = x == 0 ? HydrologyInput.OCEAN : HydrologyInput.LAND;
        }
        ErosionParameters p = ErosionParameters.builder().set("seaLevel", "63")
            .set("strength", "3.6").set("climatePulse", pulse).set("terraces", "true")
            .set("streamPowerThreshold", "8").set("channelHeadArea", "2000")
            .set("captureBudget", "0").set("lakeSettleRounds", "0").set("diffusion", "0").set("hillslopeRhoMax", "0")
            .set("areaChannel", "2500").set("areaFloodplain", "6000").set("channelWidthCoefficient", "0.075")
            .set("floodplainWidthFactor", "3").set("floodplainWidthVariation", "0").set("reachHeight", "3.0")
            .set("gradedDrop", "0.1").set("floodplainRise", "0.03").set("alluvialSlope", "0.035")
            .set("transportCoefficient", "0.05").set("seaDepositShare", "0").build();
        var network = new ChannelNetwork.Parameters();
        network.areaChannel = 2500;
        network.widthCoefficient = 0.075;
        network.wiggle = network.meanderAmplitudeWavelengths = 0;
        return HydrologySolver.solveDetailed(new HydrologyInput(0, 0, SPACING, WIDTH, HEIGHT, 63,
            base, kind, owned, units, units, p, network, new ReadParameters(), SolveControl.NONE, null), false);
    }

    private static void check(String name, boolean ok, String detail) {
        if (ok) passed++; else failed++;
        System.out.printf("%s %s [%s]%n", ok ? "PASS" : "FAIL", name, detail);
    }
}
