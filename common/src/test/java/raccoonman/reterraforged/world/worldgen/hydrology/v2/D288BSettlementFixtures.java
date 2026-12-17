package raccoonman.reterraforged.world.worldgen.hydrology.v2;

import java.util.Arrays;
import java.util.BitSet;

import static raccoonman.reterraforged.world.worldgen.hydrology.v2.D288BDriversFixtures.require;

public final class D288BSettlementFixtures {
    public static void main(String[] args) {
        slopes();
        rings();
        representedRingCover();
        lakeHead();
    }

    private static void slopes() {
        var one = new D288BMaterialGrid(50, 42, 4);
        var many = new D288BMaterialGrid(50, 42, 4);
        var report1 = slopes(one, 1);
        var reportN = slopes(many, 8);
        require(report1.equals(reportN) && Arrays.equals(one.loose, many.loose) &&
            Arrays.equals(one.mobile, many.mobile) && one.book.transfers.equals(many.book.transfers), "paired result 1/N");
        require(report1.pairedCubicBlocks() > report1.carriedCubicBlocks() && report1.carriedCubicBlocks() > 0,
            "paired valley deposits and late carry each occur");
        System.out.println("PASS REV6 R7 valley slope transfers conserve material inside the common mask | paired=" +
            report1.pairedCubicBlocks() + " lateCarry=" + report1.carriedCubicBlocks());
    }

    private static CorrectionDiffusion.Paired.Report slopes(D288BMaterialGrid grid, int threads) {
        int n = grid.nodeCount(), width = grid.lattice.width;
        int soft = 6 * width + 6, channel = soft + width, foot = soft + 1, hard = soft - 1;
        int water = soft - width, outside = foot + 1, foreign = channel + 1;
        for (int i = 0; i < n; i++) {
            grid.rock[i] = 40;
            grid.basin[i] = i;
            grid.mask[i] = !grid.lattice.onBorder(i);
        }
        for (int i : new int[]{soft, channel, foot, hard, water, outside}) grid.basin[i] = soft;
        grid.rock[soft] = 56;
        grid.loose[soft] = 2;
        grid.rock[hard] = 70;
        grid.rock[water] = 20;
        grid.rock[outside] = 23;
        grid.rock[foreign] = 30;
        grid.mask[water] = grid.mask[outside] = false;
        grid.support[soft] = 8;
        grid.receiver[soft] = channel;
        grid.receiver[hard] = soft;
        grid.receiver[foot] = outside;
        grid.stage = Round6Contracts.Stage.SLOPE_RELAXATION;
        var channels = new BitSet();
        channels.set(channel);
        var banks = new BitSet();
        banks.set(water);
        var params = ErosionParameters.builder().set("diffusion", "0.06").build();
        int[] slots = java.util.stream.IntStream.range(0, n).filter(grid::writeAllowed).toArray();
        float[] before = grid.loose.clone();
        var engine = new CorrectionDiffusion.Paired(grid.lattice);
        CorrectionDiffusion.Paired.Report report;
        try (var parallel = new RowParallel(threads)) {
            report = engine.apply(grid, slots, banks, channels, params, parallel, null);
        }
        require(grid.ground(soft) > grid.ground(channel) && grid.ground(hard) > grid.ground(soft) &&
            grid.ground(foot) > grid.ground(outside), "no receiver rises uphill");
        require(grid.loose[foot] > 0 && grid.mobile[channel] > 0 && grid.loose[channel] == 0f, "recipient credit and channel carry");
        require(grid.loose[water] == 0 && grid.loose[outside] == 0 && grid.loose[foreign] == 0 &&
            grid.loose[hard] == 0 && grid.ground(hard) == 70, "water, outside, divide and bare wall stay exact");
        double actual = 0;
        for (int i = 0; i < n; i++) {
            require(grid.loose[i] >= 0, "nonnegative donor cover");
            actual += ((double) grid.loose[i] - before[i]) * grid.ownedArea(i) + grid.mobile[i];
        }
        require(Math.abs(actual - report.discretizationResidual()) < 1e-10 && Math.abs(actual) < 1e-5, "paired mass");
        return report;
    }

    private static void rings() {
        var grid = new D288BMaterialGrid(9, 7, 2);
        int first = 12, cell = 13, second = 14, ocean = 4;
        grid.stage = Round6Contracts.Stage.SETTLEMENT;
        for (int slot : new int[]{first, cell, second}) grid.mask[slot] = true;
        grid.rock[first] = grid.rock[second] = 12;
        grid.rock[cell] = 10;
        grid.rock[ocean] = 8;
        grid.receiver[first] = grid.receiver[second] = cell;
        grid.receiver[cell] = ocean;
        grid.mobile[first] = 10;
        grid.mobile[second] = 8;
        var target = new LateralPlanation.RingTarget(cell, 11.5f, 12);
        var a = new LateralPlanation.RingSource(31, first, 10, new LateralPlanation.RingTarget[]{target});
        var b = new LateralPlanation.RingSource(32, second, 8, new LateralPlanation.RingTarget[]{target});
        var placed = LateralPlanation.settleRings(grid, grid.lattice, new LateralPlanation.RingSource[]{b, a},
            new BitSet(), 2, .1);
        require(placed.offered() == 18 && placed.spent() == 6 && placed.carried() == 0 && placed.credits().size() == 1 &&
            placed.credits().getFirst().source() == first, "tie charges only canonical source");
        require(grid.ground(cell) == 11.5f && grid.ground(cell) < grid.ground(first) &&
            grid.ground(cell) > grid.ground(ocean), "ring preserves grade");
        require(grid.mobile[first] == 0 && grid.mobile[second] == 0 && grid.mobile[cell] == 0 && grid.book.held.isEmpty() &&
            placed.refunds().stream().mapToDouble(LateralPlanation.RingRefund::cubicBlocks).sum() == 12,
            "losing and clipped shares returned to receiver");
        int[] visited = {0};
        var transit = SedimentTransport.resumeRingRefunds(grid, placed.refunds(),
            node -> node == ocean ? 0 : 1, (node, amount) -> {
                if (visited[0]++ == 0) require(node == cell && amount == 12, "refunds merge upstream first");
                return SedimentTransport.RefundIntake.NONE;
            }, (node, terminal, volume) -> grid.book.transfer(Round6Contracts.MaterialTransfer.EXPORT, node, node, volume));
        require(transit.exported() == 12 && transit.visited() == 2 && grid.mobile[ocean] == 0 &&
            grid.book.transfers.size() == 2, "no second ring and conserved export");
        System.out.println("PASS REV6 R5 floodplain ring spends and refunds the source deposit budget | placed=6 refunded=12");
    }

    private static void representedRingCover() {
        float before = 1f, next = Math.nextUp(before);
        double step = (double) next - before;
        double budget = Math.nextDown(step);
        require(before + budget == (double) next, "counterexample reaches the next float in the double height limit");
        require(SourceLedger.payableCover(before, 0f, 1.0, budget, 2.0) == before,
            "R5 represented cover must fit held volume");
        require(SourceLedger.payableCover(before, 0f, 1.0, step, 2.0) == next,
            "R5 exact held volume buys the represented cover step");

        var grid = new D288BMaterialGrid(9, 7, 2);
        int source = 31, large = 23, small = 32, outlet = 41;
        double held = 1.25;
        grid.stage = Round6Contracts.Stage.SETTLEMENT;
        for (int node : new int[]{source, large, small}) {
            grid.receiver[node] = outlet;
            grid.rock[node] = 10f;
            grid.mask[node] = true;
        }
        grid.rock[outlet] = 8f;
        grid.support[small] = Math.nextUp(1.0);
        grid.mobile[source] = held;

        // The nearer share is selected first. The larger, lower-key share commits first.
        double smallDebit = 0.25 * grid.support[small];
        require(held - smallDebit == 1.0 && held - 1.0 < smallDebit, "counterexample changes the remainder in commit order");
        var ring = new LateralPlanation.RingTarget[]{
            new LateralPlanation.RingTarget(large, 10.25f, 11f),
            new LateralPlanation.RingTarget(small, 10.25f, 11f)
        };
        var book = LateralPlanation.settleRings(grid, grid.lattice,
            new LateralPlanation.RingSource[]{new LateralPlanation.RingSource(31, source, held, ring)},
            new BitSet(), 2, .1);
        require(book.credits().size() == 2 && book.credits().getFirst().node() == large &&
            grid.cover(large) == 0.25f && grid.cover(small) == Math.nextDown(0.25f),
            "R5 ring commit re-fits to remaining allowance");
        double debit = (double) grid.cover(small) * grid.support[small];
        require(book.credits().getLast().cubicBlocks() == debit && grid.book.transfers.getLast().volume() == debit &&
            book.credits().getLast().thickness() == grid.cover(small), "R5 credit and debit represent the same cover");
        require(book.refunds().size() == 1 && book.refunds().getFirst().receiver() == outlet &&
            book.refunds().getFirst().cubicBlocks() == held - book.spent() &&
            book.refunds().getFirst().cubicBlocks() > 0 && grid.book.held.isEmpty(),
            "R5 unplaced remainder follows the original refund receiver");
        System.out.println("PASS B R5 represented cover fits offers and commit allowance | counterexample and refund");
    }

    private static void lakeHead() {
        var funded = new D288BMaterialGrid(14, 12, 4);
        var unfunded = new D288BMaterialGrid(14, 12, 4);
        var vetoed = new D288BMaterialGrid(14, 12, 4);
        var denied = dryLakeHead(unfunded, 79, 0, true);
        var result = dryLakeHead(funded, 160, 0, true);
        var veto = dryLakeHead(vetoed, 160, 0, false);
        var filled = dryLakeHead(new D288BMaterialGrid(14, 12, 4), 160, 16, true);
        require(denied.patch().cells().isEmpty() && denied.refund().cubicBlocks() == 79 &&
            filled.patch().cells().isEmpty(), "insufficient volume or footprint refuses dry head");
        var admitted = result.patch();
        require(admitted.cells().size() == 1 && admitted.area() == 16 && admitted.cubicBlocks() == 80,
            "5 percent footprint and actual dry level are both charged");
        int node = admitted.cells().getFirst().node();
        require(funded.ground(node) == 21 && unfunded.ground(node) == 16 &&
            result.refund().receiver() == 75 && result.refund().cubicBlocks() == 80,
            "funded land revision and correct remaining lake load");
        require(veto.patch().cells().isEmpty() && veto.refund().cubicBlocks() == 160 && vetoed.ground(node) == 16,
            "placed block veto returns exact held amount before lake or layer writes");
        require(funded.ground(111) == 16 && unfunded.ground(111) == 16,
            "sea shoal and all unspent material preserved");
        refusesSplitLake();
        System.out.println("PASS REV6 Q4 funded lake head dries without lifting the sea boundary | dry=16 blocks2 fill=80 blocks3");
    }

    private static SedimentTransport.DryLakeSettlement dryLakeHead(D288BMaterialGrid grid, double load, double dryBefore,
            boolean blockWaterPass) {
        return dryLakeHead(grid, load, dryBefore, () -> blockWaterPass);
    }

    static SedimentTransport.DryLakeSettlement dryLakeHead(D288BMaterialGrid grid, double load, double dryBefore,
            java.util.function.BooleanSupplier blockWaterPass) {
        return dryLakeHead(grid, load, dryBefore, (parcel, lake, patch) -> blockWaterPass.getAsBoolean());
    }

    static SedimentTransport.DryLakeSettlement dryLakeHead(D288BMaterialGrid grid, double load, double dryBefore,
            SedimentTransport.LakeBlockCheck blockWaterPass) {
        int shore = 74, anchor = 107, outlet = 108;
        grid.stage = Round6Contracts.Stage.SETTLEMENT;
        Arrays.fill(grid.rock, 16);
        grid.rock[shore] = 22;
        grid.mask[shore] = true;
        var wet = new BitSet();
        for (int z = 4; z <= 7; z++) {
            for (int x = 5; x <= 9; x++) {
                int node = z * 14 + x;
                wet.set(node);
                grid.mask[node] = true;
            }
        }
        routeLake(grid, shore, outlet);
        var excluded = new BitSet();
        excluded.set(anchor);
        var head = new SedimentTransport.LakeHead(0, 1, 2, anchor, outlet, 20, 21, 320, dryBefore, 160, 2, wet, excluded);
        var held = new SedimentTransport.LakeInletLoad(shore, 75, 0, load);
        return SedimentTransport.settleDryLakeHead(grid, grid.lattice, held, head, PLACES, (parcel, lake, patch) -> {
            for (var cell : patch.cells()) {
                require(wet.get(cell.node()) && grid.ground(cell.node()) == cell.previousGround() &&
                    PLACES.solidTopY(cell.surface()) == PLACES.waterTopY(lake.level()) + 1, "block gate precedes every write");
            }
            return blockWaterPass.accepts(parcel, lake, patch);
        }, (parcel, lake, patch) -> {
            for (var cell : patch.cells()) {
                grid.putLayers(cell.node(), grid.bedrock(cell.node()), cell.surface() - grid.bedrock(cell.node()));
                wet.clear(cell.node());
            }
            return true;
        });
    }

    private static void routeLake(D288BMaterialGrid grid, int shore, int outlet) {
        grid.receiver[shore] = 75;
        for (int i : new int[]{75, 76, 77, 78, 107, 108, 109, 110}) grid.receiver[i] = i + 1;
        grid.receiver[79] = 93;
        grid.receiver[93] = 107;
        grid.order = new int[]{111, 110, 109, outlet, 107, 93, 79, 78, 77, 76, 75, shore};
    }

    private static void refusesSplitLake() {
        var grid = new D288BMaterialGrid(14, 12, 4);
        int shore = 61, bridge = 75, anchor = 107, outlet = 108;
        grid.stage = Round6Contracts.Stage.SETTLEMENT;
        Arrays.fill(grid.rock, 16);
        grid.rock[shore] = 22;
        grid.mask[shore] = true;
        routeLake(grid, shore, outlet);
        var wet = new BitSet();
        for (int z = 5; z <= 7; z++) {
            for (int x = 2; x <= 9; x++) {
                if (x != 5 || z == 5) wet.set(z * 14 + x);
            }
        }
        var lake = new SedimentTransport.LakeHead(0, 5, 7, anchor, outlet, 20, 21,
            16 * wet.cardinality(), 0, 100, 2, wet, new BitSet());
        var load = new SedimentTransport.LakeInletLoad(shore, bridge, 0, 100);
        var proposed = SedimentTransport.settleDryLakeHead(grid, grid.lattice, load, lake, PLACES,
            (parcel, head, patch) -> { throw new AssertionError("disconnected lattice passed to block gate"); },
            (parcel, head, patch) -> { throw new AssertionError("disconnected lake committed"); });
        require(proposed.patch().cells().isEmpty() && grid.ground(bridge) == 16 &&
            proposed.refund().cubicBlocks() == 100, "a funded separation is rejected and refunded");
    }

    private static final Round6Contracts.Quantizer PLACES = new Round6Contracts.Quantizer() {
        @Override public int solidTopY(double groundBlocks) { return (int) Math.floor(groundBlocks); }
        @Override public int waterTopY(double waterBlocks) { return (int) Math.floor(waterBlocks); }
    };
}
