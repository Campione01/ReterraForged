package raccoonman.reterraforged.world.worldgen.hydrology.v2;

import java.util.BitSet;

import static raccoonman.reterraforged.world.worldgen.hydrology.v2.D288BDriversFixtures.require;

public final class D288BOrderFixture {
    public static void main(String[] args) {
        holdRealLowEnergyOffer();
        lateSlopeCarry(args.length == 1 && args[0].equals("reordered"));
    }

    private static void holdRealLowEnergyOffer() {
        var lattice = new Lattice(5, 5, 2);
        int outlet = 14, donor = 12, source = 13;
        float[] bottom = new float[25], rock = new float[25], rain = new float[25];
        java.util.Arrays.fill(bottom, 19);
        java.util.Arrays.fill(rock, 1);
        java.util.Arrays.fill(rain, 1);
        bottom[donor] = 28;
        bottom[source] = 20;
        byte[] owned = new byte[25];
        owned[donor] = owned[source] = 1;
        var state = new ErosionState(lattice, bottom, owned, rock, rain, 19);
        var params = ErosionParameters.builder().set("alluviumMax", "3").set("sediment", "true")
            .set("transportCoefficient", "0.001").set("depositionLength", "0.2").build();
        SedimentTransport.init(state, params);
        state.supply.set(donor, 30);
        var routing = new FlowRouting(lattice);
        routing.receiver[donor] = source;
        routing.receiver[source] = outlet;
        routing.receiver[outlet] = -1;
        routing.area[source] = 128;
        routing.area[donor] = 32;
        routing.stack[0] = outlet;
        routing.stack[1] = source;
        routing.stack[2] = donor;
        routing.chunkCount = 1;
        routing.chunkStart[1] = 3;
        var receipt = new SedimentTransport.Report();
        double[] held = {0};
        try (var workers = new RowParallel(1)) {
            new SedimentTransport(lattice).apply(state, routing, params, receipt, workers, (slot, available) -> {
                require(slot == source && held[0] == 0 && available > 0.0, "source is offered its legal remaining volume once");
                return held[0] = available;
            });
        }
        require(held[0] > 0 && receipt.ringOfferedCubicBlocks == held[0] && state.deposited.get(source) == 0 &&
            Math.abs((receipt.released - receipt.exported) * 4 - held[0]) < 1e-5, "withheld volume is not laid or exported");
    }

    private static void lateSlopeCarry(boolean reordered) {
        var grid = new D288BMaterialGrid(9, 7, 2);
        int slope = 31, channel = 32;
        grid.receiver[slope] = channel;
        grid.mask[slope] = grid.mask[channel] = true;
        grid.rock[slope] = 20;
        grid.loose[slope] = 2;
        grid.rock[channel] = 10;
        var channels = new BitSet();
        channels.set(channel);
        var engine = new CorrectionDiffusion.Paired(grid.lattice);
        var params = ErosionParameters.builder().set("diffusion", "0.06").build();
        grid.epoch = 1;
        try (var workers = new RowParallel(1)) {
            if (reordered) {
                grid.stage = Round6Contracts.Stage.SLOPE_RELAXATION;
                engine.apply(grid, new int[]{slope, channel}, new BitSet(), channels, params, workers, null);
            }
            grid.stage = Round6Contracts.Stage.TRANSPORT;
            require(grid.mobile[channel] == 0, "late slope material is absent from current transport");
            grid.stage = Round6Contracts.Stage.SETTLEMENT;
            require(grid.loose[channel] == 0 && grid.mobile[channel] == 0, "current settlement remains empty");
            grid.stage = Round6Contracts.Stage.SLOPE_RELAXATION;
            var movement = engine.apply(grid, new int[]{slope, channel}, new BitSet(), channels, params, workers, null);
            double carried = movement.carriedCubicBlocks();
            require(carried > 0 && carried == grid.mobile[channel], "slopes credit real material after settlement");
            grid.epoch = 2;
            grid.stage = Round6Contracts.Stage.TRANSPORT;
            require(carried == grid.mobile[channel], "next epoch reads the full carried amount");
            grid.stage = Round6Contracts.Stage.SETTLEMENT;
            var source = SourceLedger.Allowance.reserve(grid, 0, channel, carried);
            float cover = SourceLedger.payableCover(0, grid.rock[channel], 4, carried, 12);
            double accepted = 4.0 * cover;
            source.spend(Round6Contracts.MaterialTransfer.CHANNEL, channel, accepted);
            grid.putLayers(channel, grid.rock[channel], cover);
            require(Math.abs(carried - accepted - source.settle()) < 1e-12 &&
                Math.abs(carried - accepted - grid.mobile[channel]) < 1e-12,
                "next settlement debits carry once and returns actual remainder");
        }
        System.out.println("PASS B local R2 late paired slope material survives into the next proposal epoch");
    }
}
