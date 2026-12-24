package raccoonman.reterraforged.world.worldgen.hydrology.v2;

import java.util.Arrays;
import java.util.List;

import static raccoonman.reterraforged.world.worldgen.hydrology.v2.D288BDriversFixtures.require;
import static raccoonman.reterraforged.world.worldgen.hydrology.v2.Round6Contracts.MaterialTransfer;

public final class D288BRefundFixtures {
    private static final int SEA = 44, DRAIN = 43, OUTLET = 42, ANCHOR = 41, WET = 40, INLET = 39, DONOR = 38;

    public static void main(String[] args) {
        exactOrdinaryRefunds();
        heldInlet();
    }

    private static void exactOrdinaryRefunds() {
        var fixture = new Fixture();
        var refunds = fixture.kernel.ordinaryRefunds(fixture.state, fixture.routing, fixture.params, fixture.grid, fixture.scope);
        var trial = refunds.trial(WET, 16);
        require(trial.placed() > 0 && fixture.state.lakeBedFill.get(WET) == 0, "refund trial does not write the wet bed");
        require(trial.writes().stream().noneMatch(w -> w.node() == ANCHOR), "wet anchor is protected");
        int[] exits = {0};
        double[] exported = {0};
        double offered = 80.1234567890123;
        var outcome = SedimentTransport.resumeRingRefunds(fixture.grid,
            List.of(new LateralPlanation.RingRefund(DONOR, INLET, offered)), fixture::rank,
            (node, volume) -> refunds.settle(refunds.trial(node, volume)), (node, terminal, volume) -> {
                require(node == SEA && terminal == Round6Contracts.Terminal.SEA, "checked sea terminal");
                exits[0]++;
                exported[0] += volume;
            });
        require(outcome.channel() > 0 && outcome.lake() > 0 && outcome.sea() > 0 && outcome.exported() > 0 &&
            outcome.visited() == 6, "ordinary refund has land, wet fan, shoal and export");
        require(outcome.delivered() == offered && exits[0] == 1 && exported[0] == outcome.exported() &&
            Math.abs(outcome.settled() + outcome.exported() - offered) < 1e-12, "refund closes in exact cubic blocks");
        require(Arrays.stream(fixture.grid.mobile).allMatch(v -> v == 0), "wet transit and sea never store float mobile");
        require(fixture.state.z[INLET] > 21 && fixture.state.z[INLET] < fixture.state.z[DONOR] &&
            fixture.state.z[OUTLET] == 19 && fixture.state.lakeBedFill.get(ANCHOR) == 0 &&
            fixture.state.lakeBedFill.get(WET) * 4 == outcome.lake(), "donor height, lake depth and outlet kept");
        require(fixture.state.z[SEA] == 10 && fixture.state.z0[SEA] + fixture.state.seaFill.get(SEA) < 10,
            "sea surface and shoreline unchanged");
        try {
            refunds.settle(trial);
            throw new AssertionError("stale wet trial placed twice");
        } catch (IllegalStateException expected) {
            require(expected.getMessage().contains("Stale"), "stale wet trial rejected before edits");
        }
        System.out.println("PASS B R5 exact ordinary refunds cross dry wet and sea nodes | offered=" + offered +
            " settled=" + outcome.settled() + " exported=" + outcome.exported());
    }

    private static void heldInlet() {
        var fixture = new Fixture();
        fixture.state.supply.set(DONOR, 30);
        SedimentTransport.TransportTrial trial;
        int[] calls = {0};
        try (var workers = new RowParallel(2)) {
            trial = fixture.kernel.transportTrial(fixture.state, fixture.routing, fixture.params, workers, null,
                (inlet, wet, lake, available) -> {
                    require(inlet == INLET && wet == WET && lake == 0 && available >= 8 &&
                        fixture.state.z[inlet] > 21, "hold observes the actual previously settled dry inlet");
                    ++calls[0];
                    return 8;
                });
        }
        require(calls[0] == 1 && trial.dryHeadOffered() == 8 && trial.ringOffered() == 0, "exact real inlet hold");
        var report = new SedimentTransport.Report();
        var missing = new SedimentTransport.RefundTransit(0, 0, 0, 0, 0, 0, 0);
        try {
            trial.post(report, 0, 0, missing, 0);
            throw new AssertionError("unaccounted held inlet was posted");
        } catch (IllegalStateException expected) {
            require(report.steps == 0, "missing hold did not post");
        }
        var receiver = fixture.kernel.ordinaryRefunds(fixture.state, fixture.routing, fixture.params,
            fixture.grid, fixture.scope);
        var refunds = SedimentTransport.resumeRingRefunds(fixture.grid,
            List.of(new LateralPlanation.RingRefund(INLET, WET, 8)), fixture::rank,
            (node, volume) -> receiver.settle(receiver.trial(node, volume)), (node, kind, volume) -> {});
        trial.post(report, 0, 0, refunds, 0);
        require(report.steps == 1 && report.dryHeadOfferedCubicBlocks == 8 &&
            Math.abs(report.released - report.deposited - report.lakeFill - report.exported - report.unresolvedCarried)
                < 1e-5, "whole transport stages post once with refunded inlet volume");
        System.out.println("PASS B Q4 the upstream trial holds real load at the dry wet edge | held=8 refunded=8");
    }

    private static final class Fixture {
        final D288BMaterialGrid grid = new D288BMaterialGrid(9, 9, 2);
        final ErosionParameters params = ErosionParameters.builder().set("alluviumMax", "2").set("sediment", "true")
            .set("transportCoefficient", "0.001").set("depositionLength", "0.2").set("areaChannel", "1")
            .set("seaDepositShare", "0.4").set("seaShoalNodes", "4").set("alluvialSlope", "2").build();
        final ErosionState state;
        final FlowRouting routing;
        final SedimentTransport kernel = new SedimentTransport(grid.lattice);
        final SedimentTransport.RefundScope scope = new SedimentTransport.RefundScope() {
            @Override public boolean allows(MaterialTransfer kind, int node) { return node != ANCHOR && node != OUTLET; }
            @Override public double lakeRemaining(int lake) { return 12; }
        };

        Fixture() {
            int n = grid.nodeCount();
            float[] bed = new float[n], rock = new float[n], rain = new float[n];
            byte[] land = new byte[n];
            Arrays.fill(bed, 4);
            Arrays.fill(rock, 1);
            Arrays.fill(rain, 1);
            for (int i = DONOR; i < SEA; i++) land[i] = 1;
            bed[DONOR] = 22; bed[INLET] = 21; bed[OUTLET] = 19; bed[DRAIN] = 18;
            state = new ErosionState(grid.lattice, bed, land, rock, rain, 10);
            int lake = state.addLake(20, OUTLET);
            for (int wet : new int[]{WET, ANCHOR}) {
                state.lakeId.set(wet, lake);
                state.flags[wet] = NodeFlags.LAKE;
                state.z[wet] = 20;
            }
            state.flags[OUTLET] |= NodeFlags.LAKE_OUTLET;
            SedimentTransport.init(state, params);
            routing = new FlowRouting(grid.lattice);
            grid.stage = Round6Contracts.Stage.SETTLEMENT;
            grid.order = new int[]{SEA, DRAIN, OUTLET, ANCHOR, WET, INLET, DONOR};
            Arrays.fill(routing.receiver, -1);
            for (int i = DONOR; i <= SEA; i++) {
                if (i != SEA) grid.receiver[i] = routing.receiver[i] = i + 1;
                grid.area[i] = routing.area[i] = 128;
            }
            routing.stackSize = grid.order.length;
            System.arraycopy(grid.order, 0, routing.stack, 0, grid.order.length);
            routing.chunkCount = 1;
            routing.chunkStart[1] = routing.stackSize;
        }

        int rank(int node) { return SEA - node; }
    }
}
