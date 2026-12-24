package raccoonman.reterraforged.world.worldgen.hydrology.v2;

import java.util.Arrays;

import static raccoonman.reterraforged.world.worldgen.hydrology.v2.D288BDriversFixtures.require;

public final class D288BCoverFixtures {
    public static void main(String[] args) {
        var grid = new D288BMaterialGrid(70, 70, 12);
        int baseline = 71, large = 72, supplied = 73, both = 74, filled = 75, lake = 76, foreign = 77;
        int n = grid.nodeCount();
        Arrays.fill(grid.area, 100);
        Arrays.fill(grid.supply, .1f);
        grid.area[large] = grid.area[both] = 640_000;
        grid.supply[supplied] = grid.supply[both] = .9f;
        grid.owned[foreign] = false;
        float[] z0 = new float[n], resistance = new float[n], rain = new float[n];
        byte[] land = new byte[n];
        Arrays.fill(z0, 50);
        Arrays.fill(resistance, 1f);
        Arrays.fill(rain, 1f);
        Arrays.fill(land, (byte) 1);
        var params = ErosionParameters.builder().set("alluviumMax", "3").set("sediment", "true").build();
        var one = new ErosionState(grid.lattice, z0, land, resistance, rain, 40);
        var many = new ErosionState(grid.lattice, z0, land, resistance, rain, 40);
        for (var state : new ErosionState[]{one, many}) {
            Arrays.fill(state.baseSlope, .01f);
            state.flags[filled] = NodeFlags.FILLED;
            state.z[filled] = 52;
            state.flags[lake] = NodeFlags.LAKE;
        }
        var before = one.z.clone();
        SedimentTransport.OpeningCover a, b;
        try (var serial = new RowParallel(1); var parallel = new RowParallel(8)) {
            a = SedimentTransport.initAfterBootstrap(one, params, grid, grid, serial);
            b = SedimentTransport.initAfterBootstrap(many, params, grid, grid, parallel);
        }
        float[] h = one.alluvium;
        require(a.equals(b) && Arrays.equals(h, many.alluvium), "opening layer 1/N");
        require(h[large] > h[baseline] && h[both] > h[supplied], "area monotonic at fixed supply");
        require(h[supplied] > h[baseline] && h[both] > h[large], "supply monotonic at fixed area");
        require(h[both] <= 3 && h[baseline] > 0 && h[foreign] == 0 && h[lake] == 0, "cover bounds and eligibility");
        require(Math.abs(h[filled] - h[baseline] - 2) < 1e-6 && a.conditionedCubicBlocks() == 288,
            "conditioned flat credit has a separate opening balance");
        require(Arrays.equals(before, one.z) && Arrays.equals(before, many.z), "opening cover preserves surface bits");
        double sum = 0;
        for (int i = 0; i < n; i++) {
            sum += h[i] * grid.ownedArea(i);
            require(one.deposited.get(i) == 0f && one.supply.get(i) == 0f, "opening cover is not a deposit");
        }
        require(Math.abs(sum - a.totalCubicBlocks()) < 1e-6, "opening measured by owned support");
        System.out.println("PASS REV6 R6 drainage and supply shape initial cover without raising ground | matching workers=1,8");
    }
}
