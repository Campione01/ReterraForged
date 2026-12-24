package raccoonman.reterraforged.world.worldgen.hydrology.v2;

import java.util.Arrays;
import java.util.Map;

public final class D278PairedSlopeFixture {
    public static void main(String[] args) {
        var before = solve(1, "0");
        var one = solve(1, "0.06");
        var many = solve(16, "0.06");
        if (!one.stepReport.equals(many.stepReport) || !Arrays.equals(one.state.z, many.state.z)
            || !Arrays.equals(one.state.alluvium, many.state.alluvium)
            || !Arrays.equals(SparseColumns.plain(one.state.supply), SparseColumns.plain(many.state.supply))) {
            throw new AssertionError("paired epoch depends on worker count");
        }
        var first = one.stepReport.get(0);
        var second = one.stepReport.get(1);
        double carry = number(first, "slopeCarryOut");
        double firstRelease = number(first, "transportRelease");
        double secondRelease = number(second, "transportRelease");
        if (!(number(first, "slopeTransferred") > 0.0) || !(carry > 0.0)
            || number(first, "slopeCarryIn") != 0.0
            || firstRelease != number(before.stepReport.get(0), "transportRelease")) {
            throw new AssertionError("current transport consumed the late paired credit");
        }
        if (number(second, "slopeCarryIn") != carry
            || Math.abs(secondRelease - number(before.stepReport.get(1), "transportRelease") - carry) > 2e-6) {
            throw new AssertionError("next transport did not consume the represented late credit once");
        }

        double pairedCarry = 0.0;
        for (var epoch : one.stepReport) pairedCarry += number(epoch, "slopeCarryOut");
        double released = (one.sediment.exported - before.sediment.exported + one.sediment.looseAtEnd)
            * one.state.lattice.cellArea();
        if (Math.abs(pairedCarry - released) > 2e-5 || one.pits.localPits != 0
            || one.pits.floodRaised != 0 || !Round6Contracts.FIXED_AGE_COMPLETE.equals(one.stopReason)) {
            throw new AssertionError("paired credit does not match export and the final mobile balance");
        }
        System.out.println("PASS D278 R2 paired slope credits enter the next committed epoch");
        System.out.printf(java.util.Locale.ROOT,
            "D278 R2 carryOut=%.9f nextTransport=%.9f firstTransport=%.9f booked=%.9f exportedAndCarried=%.9f%n",
            carry, secondRelease, firstRelease, pairedCarry, released);
    }

    private static double number(Map<String, Object> epoch, String key) {
        return ((Number) epoch.get(key)).doubleValue();
    }

    private static ErosionSolver.Result solve(int threads, String diffusion) {
        var lattice = new Lattice(7, 7, 2);
        int donor = 3 * lattice.width + 2;
        int channel = donor + 1;
        int terminal = channel + 1;
        byte[] land = new byte[lattice.size];
        float[] ground = new float[lattice.size];
        float[] driver = new float[lattice.size];
        Arrays.fill(driver, 1f);
        land[donor] = land[channel] = 1;
        ground[donor] = 12f;
        ground[channel] = 8f;
        var state = new ErosionState(lattice, ground, land, driver, driver, 0);
        for (int i = 0; i < lattice.size; i++) {
            if (!state.active(i) && i != terminal) state.makeWall(i);
        }
        var p = ErosionParameters.builder().set("epochFlow", "true").set("steps", "15")
            .set("strength", "0.05").set("alluviumMax", "12").set("sediment", "true")
            .set("channelHeadArea", "6").set("areaChannel", "6").set("areaHillslopeMax", "6")
            .set("areaFloodplain", "100000").set("transportCoefficient", "100000")
            .set("streamPowerThreshold", "0").set("seaDepositShare", "0").set("lakeSettleRounds", "0")
            .set("captureBudget", "0").set("diffusion", diffusion).set("threads", Integer.toString(threads)).build();
        state.epochDrivers = new Round6Contracts.DriverFields() {
            @Override public float erodibility(int node) { return 1f; }
            @Override public float runoff(int node) { return 1f; }
            @Override public float bankResistance(int node) { return 0.4f; }
            @Override public float sedimentSupply(int node) { return 1f; }
            @Override public Round6Contracts.ReliefHistory baseLevelHistory() {
                return new Round6Contracts.ReliefHistory(1.0, 0, false);
            }
            @Override public double upliftRate() { return 0.0; }
            @Override public double climatePulse() { return 0.0; }
        };
        return ErosionSolver.run(state, p, null);
    }
}
