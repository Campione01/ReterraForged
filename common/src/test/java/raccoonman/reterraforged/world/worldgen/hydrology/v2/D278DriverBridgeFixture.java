package raccoonman.reterraforged.world.worldgen.hydrology.v2;

import java.util.Arrays;
import java.util.BitSet;

public final class D278DriverBridgeFixture {
    public static void main(String[] args) {
        int width = 9;
        int size = width * width;
        float[] base = new float[size];
        float[] baked = new float[size];
        Arrays.fill(baked, 1f);
        byte[] kind = new byte[size];
        byte[] owned = new byte[size];
        for (int z = 1; z < width - 1; z++) {
            for (int x = 1; x < width - 1; x++) {
                int i = z * width + x;
                kind[i] = HydrologyInput.LAND;
                owned[i] = 1;
                base[i] = 10f + x;
            }
        }
        var p = ErosionParameters.builder().set("epochFlow", "true").set("steps", "15")
            .set("strength", "0").set("diffusion", "0").set("alluviumMax", "4").set("threads", "1").build();
        var input = new HydrologyInput(-64, -64, 8, width, width, 0, base, kind, owned, baked, baked,
            p, new ChannelNetwork.Parameters(), new ReadParameters(), SolveControl.NONE);
        var mask = new BitSet();
        mask.set(0, 4);
        var controls = new Drivers.Controls(-64, -64, 2, 2, new int[]{13, 13, 13, 13},
            new float[]{0.65f, 0.65f, 0.65f, 0.65f}, mask);
        String identity = "a".repeat(64);
        var source = new HydrologyInput.DriverControlSource(controls, identity);
        var checked = HydrologySolver.solveDetailed(input.withDriverControls(source), false);
        int point = 2 * width + 2;
        if (checked.result.empty || checked.state.kRock[point] != 0.25f || checked.state.rain[point] != 2.0f
            || baked[point] != 1.0f || !identity.equals(checked.result.statistics.get("driverControlSource"))
            || checked.solve.openingCover == null || !(checked.solve.openingCover.nativeCubicBlocks() > 0.0)) {
            throw new AssertionError("raw controls did not reach the epoch solver and opening cover");
        }
        var control = HydrologySolver.solveDetailed(input, false);
        if (control.state.kRock[point] != 1.0f || control.state.rain[point] != 1.0f || control.solve.openingCover != null) {
            throw new AssertionError("the preserved epoch profile changed driver sources");
        }
        System.out.println("PASS D278 B7 raw controls and opening cover reach the production entry");
    }
}
