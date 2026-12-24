package raccoonman.reterraforged.world.worldgen.hydrology.v2;

import java.util.BitSet;

public final class D288BDriversFixtures {
    private D288BDriversFixtures() {}

    public static void main(String[] args) {
        int[] terrain = {13, 8, 12, 9, 11, 7};
        float[] humidity = {-0.7f, 0.65f, 0.0f, 0.2f, -0.3f, 0.6f};
        BitSet six = new BitSet();
        six.set(0, 6);
        Drivers.Controls all = new Drivers.Controls(-64, -128, 3, 2, terrain, humidity, six);
        var b85 = Round6Contracts.Settings.defaults().b85();
        var a = Round6Contracts.Settings.defaults().controlA();
        var full = values(all, b85, 1);
        near(full.erodibility(0), (.25 + 1.3 + 2.2 + .6) / 4, "four-weight interpolation");
        near(full.runoff(0), Drivers.rain((-.7f + .65f + .2f - .3f) / 4, -.7f, .65f), "moisture interpolation");
        near(full.erodibility(1), (1.3 + .6) / 2, "negative-coordinate shared seam");

        // The same seam from the left crop uses its east edge, from the right its west edge.
        BitSet four = new BitSet();
        four.set(0, 4);
        var western = new Drivers.Controls(-64, -128, 2, 2, new int[]{13, 8, 9, 11},
            new float[]{-.7f, .65f, .2f, -.3f}, four);
        var eastern = new Drivers.Controls(0, -128, 2, 2, new int[]{8, 12, 11, 7},
            new float[]{.65f, 0f, -.3f, .6f}, four);
        var west = values(western, b85, 1);
        var east = values(eastern, b85, 1);
        require(west.erodibility(1) == east.erodibility(1) && west.runoff(1) == east.runoff(1),
            "bit-identical seam in separately cropped controls");

        six.clear(4);
        Drivers.Controls edge = new Drivers.Controls(-64, -128, 3, 2, terrain, humidity, six);
        var one = values(edge, b85, 1);
        var many = values(edge, b85, 8);
        var control = values(edge, a, 3);
        near(one.erodibility(0), (.25 + 1.3 + 2.2) / 3, "foreign-corner renormalization");
        near(one.erodibility(1), 1.3, "only owned seam corner contributes");
        near(one.erodibility(2), 1.3, "nearest-valid tie selects lower canonical key");
        require(one.baseLevelHistory().scaleAt(0) == .85 && one.baseLevelHistory().scaleAt(20) == 1
            && one.baseLevelHistory().additive() && control.baseLevelHistory().scaleAt(0) == 1
            && one.upliftRate() == 0 && one.climatePulse() == 0, "separate forcing, uplift and climate");
        var far = values(new Drivers.Controls(-30_000_064, 29_999_872, 3, 2, terrain, humidity, six),
            b85, 2, -30_000_000, 30_000_000);
        for (int i = 0; i < 4099; i++) {
            float supply = one.sedimentSupply(i);
            require(supply >= 0 && supply <= 1 && supply == many.sedimentSupply(i)
                && one.erodibility(i) == many.erodibility(i) && one.bankResistance(i) == many.bankResistance(i)
                && one.runoff(i) == many.runoff(i) && one.runoff(i) == control.runoff(i) &&
                one.runoff(i) == far.runoff(i) && one.erodibility(i) == far.erodibility(i), "bounded deterministic drivers");
        }
        System.out.println("PASS REV6 R18 continuous drivers share deterministic boundary samples | slots=4099 workers=1,8");
    }

    private static Round6Contracts.DriverFields values(Drivers.Controls controls,
            Round6Contracts.ReliefHistory history, int workers) {
        return values(controls, history, workers, 0, 0);
    }

    private static Round6Contracts.DriverFields values(Drivers.Controls controls,
            Round6Contracts.ReliefHistory history, int workers, int dx, int dz) {
        try (RowParallel parallel = new RowParallel(workers)) {
            return Drivers.continuous(controls, new Drivers.DriverNodes() {
                @Override public int size() { return 4099; }
                @Override public int x(int i) { return dx + (i % 3 == 0 ? -32 : 0); }
                @Override public int z(int i) { return dz + (i % 3 == 2 ? -64 : -96); }
                @Override public float baseSlope(int i) { return (i % 5) * .03f; }
                @Override public boolean owned(int i) { return true; }
            }, Round6Contracts.Settings.defaults(), history, parallel);
        }
    }

    private static void near(double actual, double expected, String message) {
        require(Math.abs(actual - expected) <= 1e-6, message + " | " + actual + " vs " + expected);
    }

    static void require(boolean pass, String message) {
        if (!pass) throw new AssertionError(message);
    }
}
