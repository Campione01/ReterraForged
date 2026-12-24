package raccoonman.reterraforged.world.worldgen.hydrology.v2;

import java.util.Arrays;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class ConfluenceApproachTest {
    private static final int SPACING = 12;
    private static final int ORIGIN = -8 * SPACING;
    private static final Lattice GRID = new Lattice(17, 17, SPACING);
    private static final float BANK = 75.25f;
    private static final int PIN = node(0, 0);

    @Test
    void incisedDiagonalsKeepTheirCommittedCentreAndWetCardinalBridges() {
        // One orientation rounds the midpoint onto a flank, the other rounds both bridges onto flanks.
        for (int side : new int[] {1, -1}) {
            var valley = new Valley(side, BANK + 30);
            valley.floor(-1, 0, BANK + 19, 5);
            valley.floor(0, side, BANK + 19, 5);
            var river = valley.extract(1);
            assertOriginalDiagonal(river.arm(), side);
            double a = valley.delta(-1, side), b = valley.delta(0, 0);
            double fx = valley.delta(0, side), fz = valley.delta(-1, 0);
            assertEquals(BANK, valley.raw + ChannelNetwork.triangleDelta(0.5, 0.5, a, b, fx, fz));
            assertEquals(BANK + 9.5, valley.raw + (a + b + fx + fz) / 4);

            var reader = new FluvialReader(valley.pack(river.network()));
            var previous = sample(reader, valley.raw, -SPACING, side * SPACING);
            for (int x = 1 - SPACING; x <= 0; x++) {
                int z = -side * x;
                var next = sample(reader, valley.raw, x, z);
                for (var bridge : new BlockSample[] {sample(reader, valley.raw, x, z + side),
                        sample(reader, valley.raw, x - 1, z)}) {
                    assertSharedWater(previous, bridge);
                    assertSharedWater(bridge, next);
                }
                previous = next;
            }
        }
        // The two triangles must select different flanks away from the diagonal.
        assertEquals(-23, ChannelNetwork.triangleDelta(0.75, 0.25, -30, -42, -10, -20));
        assertEquals(-28, ChannelNetwork.triangleDelta(0.25, 0.75, -30, -42, -10, -20));
    }

    @Test
    void aggradedFloodplainHasACertifiedBedWaterAndDryBank() {
        var valley = new Valley(1, BANK - 1.2f);
        valley.floor(-1, 0, BANK, 29);
        valley.floor(0, 1, BANK, 29);
        for (int i = 0; i < GRID.size; i++) {
            valley.state.flags[i] |= NodeFlags.FLOODPLAIN;
            assertEquals(1.2, valley.state.z[i] - valley.state.z0[i], 1e-5);
        }
        var river = valley.extract(1);
        assertOriginalDiagonal(river.arm(), 1);
        var form = valley.pack(river.network());
        var reader = new FluvialReader(form);
        var wet = sample(reader, valley.raw, -6, 6);
        assertEquals(BlockSample.CHANNEL, wet.landform);
        assertEquals(71, BLOCKS.solidTopY(wet.bed));
        assertEquals(74, BLOCKS.waterTopY(wet.water));
        var bank = sample(reader, valley.raw, -3, 8);
        assertTrue(Double.isNaN(bank.water));
        assertEquals(75, BLOCKS.solidTopY(bank.height));

        var profile = ExactProfileAssembly.compile(form, valley.base, BLOCKS, SolveControl.NONE);
        assertEquals(profile.surveyedColumns(), profile.columns().size(), "every station has a section");
        var centre = profile.columns().stream().filter(c -> c.x() == -6 && c.z() == 6).findFirst().orElseThrow();
        assertEquals(71, centre.solidTopY());
        assertEquals(74, centre.waterTopY());
        assertEquals(75, centre.section().bankY());
    }

    @Test
    void thirdStreamAtTheRoundedCornerOnlyBlocksItsWetBand() {
        // (-6, 6) rounds to the third stream's head at (0, 12), sqrt(72) blocks away.
        for (int area : new int[] {400_000, 3_240_000}) {
            var valley = new Valley(1, BANK);
            valley.thirdStream(area);
            var river = valley.extract(1);
            var third = river.network().streams.stream().filter(s -> s.nodes[0] == node(0, 1)).findFirst().orElseThrow();
            double radius = third.width[0] / 2;
            if (area == 400_000) {
                assertTrue(Math.hypot(6, 6) > radius);
                assertOriginalDiagonal(river.arm(), 1);
            } else {
                assertTrue(Math.hypot(6, 6) < radius);
                var arm = river.arm();
                assertCardinalRepair(arm, valley.base);
                for (int i = 0; i < arm.x.length; i++) {
                    // The head is the closest point on this parallel third stream.
                    assertTrue(arm.x[i] + arm.z[i] <= SPACING);
                    assertTrue(Math.hypot(arm.x[i], arm.z[i] - SPACING) > radius);
                }
            }
        }
    }

    @Test
    void thirdStreamAcrossTheEmptyRoundedCellStillBlocksTheBridge() {
        var valley = new Valley(1, BANK);
        // At (-6,6) the nearest node (0,1) is empty. The head at (-1,0) is just as close.
        int outlet = node(-5, -4);
        valley.state.makeFixedOutlet(outlet, BANK);
        valley.flow.stack[valley.flow.stackSize++] = outlet;
        for (int i = 4; i >= 1; i--) valley.link(node(-i, 1 - i), node(-i - 1, -i), 3_240_000);
        valley.floor(-1, 0, BANK, 29);
        var river = valley.extract(1);
        var third = river.network().streams.stream().filter(s -> s.nodes[0] == node(-1, 0)).findFirst().orElseThrow();
        assertEquals(-1, valley.flow.receiver[node(0, 1)]);
        assertTrue(Math.hypot(6, 6) < 0.5 * third.width[0]);
        assertCardinalRepair(river.arm(), valley.base);
        for (int q = 0; q <= river.arm().mouthVertex; q++) {
            assertTrue(Math.hypot(river.arm().x[q] + SPACING, river.arm().z[q]) >= 0.5 * third.width[0]);
        }
    }

    @Test
    void minimumCutTakesTheLongerLowOpeningAndRepeatsBitForBit() {
        // The north opening at -7 saves two steps, but would cut the high abandoned tread.
        var serial = blockedValley().extract(1).arm();
        var valley = blockedValley();
        var parallel = valley.extract(4).arm();
        assertCardinalRepair(parallel, valley.base);
        assertEquals(4 * SPACING + 2 * 8, parallel.length, 1e-9);
        boolean lowOpening = false;
        for (int i = 0; i < parallel.x.length; i++) {
            int x = (int) Math.round(parallel.x[i]), z = (int) Math.round(parallel.z[i]);
            assertTrue(z >= 0 && z <= 8);
            lowOpening |= x == -18 && z == 8;
        }
        assertTrue(lowOpening);
        for (var repeat : new ChannelNetwork.Stream[] {parallel, blockedValley().extract(4).arm()}) {
            assertArrayEquals(serial.x, repeat.x);
            assertArrayEquals(serial.z, repeat.z);
            assertArrayEquals(serial.width, repeat.width);
            assertArrayEquals(serial.water, repeat.water);
            assertArrayEquals(serial.bed, repeat.bed);
            assertArrayEquals(serial.param, repeat.param);
        }
    }

    private static Valley blockedValley() {
        var valley = new Valley(0, BANK);
        valley.base = (x, z) -> x == -18 && z >= -6 && z <= 7 ? Double.NaN : BANK;
        valley.floor(-1, -1, BANK + 20, 5);
        return valley;
    }

    @Test
    void missingPinMovesContactDownstreamOnTheSameDescendingReceiver() {
        var valley = new Valley(0, BANK);
        valley.base = (x, z) -> x == 0 && z >= 0 && z < 3 ? Double.NaN : BANK;
        for (int z = 1; z <= 4; z++) valley.state.z[node(0, z)] -= z * 0.25f;
        var river = valley.extract(1);
        var arm = river.arm();
        assertCardinalRepair(arm, valley.base);
        var trunk = river.network().streams.get(arm.receivingStream);
        int join = arm.joinStation, last = arm.x.length - 1;
        assertTrue(join >= 0 && join < trunk.x.length);
        assertEquals(0.0, trunk.x[join]);
        assertTrue(trunk.z[join] >= 3 && trunk.z[join] <= 2 * SPACING);
        assertTrue(valley.state.sameEpochBasin(PIN, node(0, (int) Math.round(trunk.z[join] / SPACING))));
        assertEquals(trunk.x[join], arm.x[last]);
        assertEquals(trunk.z[join], arm.z[last]);
        assertEquals(trunk.water[join], arm.joinWater);
        assertEquals(arm.joinWater, arm.water[last]);
        assertTrue(arm.joinWater < arm.water[0]);
        for (int i = 1; i <= last; i++) assertTrue(arm.water[i] <= arm.water[i - 1]);
    }

    @Test
    void steepReceiverDropIsDistributedOverTheEntireDetour() {
        var valley = new Valley(0, BANK);
        valley.base = (x, z) -> x == 0 && z >= 0 && z < 9 ? Double.NaN : BANK;
        for (int z = 1; z <= 4; z++) valley.state.z[node(0, z)] -= z * 3;
        var river = valley.extract(1);
        var arm = river.arm();
        assertCardinalRepair(arm, valley.base);
        int start = ChannelNetwork.atOrAfter(arm.param, arm.terminalRepairStart);
        double[] arc = ChannelNetwork.arc(new double[][] {arm.x, arm.z});
        double drop = arm.water[start] - arm.joinWater;
        assertTrue(drop >= 2);
        assertTrue(arm.z[arm.mouthVertex] >= 9 && arm.z[arm.mouthVertex] <= SPACING);
        for (int i = start; i <= arm.mouthVertex; i++) {
            double fraction = (arc[i] - arc[start]) / (arc[arm.mouthVertex] - arc[start]);
            assertEquals(arm.water[start] - fraction * drop, arm.water[i], 1e-9);
        }
        assertEquals(0, river.network().approachRefusedCount());
    }

    @Test
    void fractionalContactRetainsDepthAndLeavesTheUpstreamIntervalAlone() {
        double[][] profile = {{-1, 0, 1, 1.5}, {0, 0, 0, 0}, {81, 80, 79, 78}, {79, 77, 75, 73}};
        TerminalApproach.gradeContact(profile, 1, 75);
        assertArrayEquals(new double[] {81, 80, 77, 75}, profile[2]);
        assertArrayEquals(new double[] {79, 77, 73, 70}, profile[3]);
    }

    @Test
    void aLevelReceiverCanAcceptAnEarlierContactWhenAllDownstreamTargetsAreCutOff() {
        var valley = new Valley(0, BANK);
        // The pin and all downstream targets are inaccessible. The preceding
        // D8 vertex is on the same plane and can be reached diagonally.
        valley.base = (x, z) -> x == 0 && z >= 0 ? Double.NaN : BANK;
        var river = valley.extract(1);
        var arm = river.arm();
        var trunk = river.network().streams.get(arm.receivingStream);
        assertTrue(arm.approachRepaired);
        assertEquals(0, river.network().approachRefusedCount());
        assertEquals(0, arm.x[arm.mouthVertex]);
        assertEquals(-SPACING, arm.z[arm.mouthVertex]);
        assertEquals(arm.z[arm.mouthVertex], trunk.z[arm.joinStation]);
        assertEquals(arm.water[arm.mouthVertex], trunk.water[arm.joinStation]);
        var reader = new FluvialReader(valley.pack(river.network()));
        assertSharedWater(sample(reader, BANK, -1, -SPACING), sample(reader, BANK, 0, -SPACING));
    }

    @Test
    void anImpassableGapKeepsOnlyTheOwnedPrefixAndIsCounted() {
        var valley = new Valley(0, BANK);
        valley.base = (x, z) -> x == -15 ? Double.NaN : BANK;
        var network = valley.network(1);
        var arm = network.clippedApproaches.getFirst();
        assertTrue(arm.approachRefused);
        assertFalse(arm.approachRepaired);
        assertEquals(1, network.approachRefusedCount());
        assertEquals(-1, arm.receivingStream);
        assertEquals(-1, arm.joinStation);
        assertEquals(-16, arm.x[arm.mouthVertex]);
        for (int i = 0; i < arm.x.length; i++) {
            assertTrue(arm.x[i] < -15);
            assertTrue(BLOCKS.solidTopY(arm.bed[i]) < BLOCKS.waterTopY(arm.water[i]));
        }
    }

    /** With natural courses a bend may go where the approach on the lattice finds no way, and only where none passes the river goes. */
    @Test
    void aBendGoesRoundTheGapThatClosesTheApproachOnTheLattice() {
        var valley = new Valley(0, BANK);
        valley.base = (x, z) -> x == -15 && Math.abs(z) <= 20 ? Double.NaN : BANK;
        assertEquals(1, valley.network(1).approachRefusedCount());
        valley.parameters.naturalCourses = true;
        var river = valley.extract(1);
        var arm = river.arm();
        assertEquals(0, river.network().approachRefusedCount());
        var trunk = river.network().streams.get(arm.receivingStream);
        assertEquals(trunk.x[arm.joinStation], arm.x[arm.mouthVertex]);
        assertEquals(trunk.z[arm.joinStation], arm.z[arm.mouthVertex]);
        for (int i = 1; i < arm.x.length; i++) {
            for (int q = 0; q <= 16; q++) {
                double x = arm.x[i - 1] + q / 16.0 * (arm.x[i] - arm.x[i - 1]), z = arm.z[i - 1] + q / 16.0 * (arm.z[i] - arm.z[i - 1]);
                double base = valley.base.height((int) Math.round(x), (int) Math.round(z));
                assertTrue(Double.isFinite(base), "runs over the gap at " + x + " " + z);
            }
        }

        valley = new Valley(0, BANK);
        valley.base = (x, z) -> x == -15 ? Double.NaN : BANK;
        valley.parameters.naturalCourses = true;
        // A donor of the tributary goes with it.
        valley.link(node(-3, 1), node(-3, 0), 200_000);
        var network = valley.network(1);
        assertEquals(1, network.approachRefusedCount());
        assertTrue(network.clippedApproaches.getFirst().approachRefused);
        assertTrue(network.streams.stream().noneMatch(s -> s.receivingStream >= 0));
        assertEquals(0, network.nodeOrder[node(-3, 1)]);
    }

    @Test
    void aClippedBranchAndItsDonorLeaveNoActiveWaterWithoutAnOutlet() {
        var valley = new Valley(0, BANK);
        byte[] kinds = new byte[GRID.size];
        Arrays.fill(kinds, HydrologyInput.LAND);
        kinds[node(0, 4)] = HydrologyInput.OCEAN;
        valley.state.configureEpoch(new HydrologyInput(ORIGIN, ORIGIN, SPACING, GRID.width, GRID.height, 62,
            valley.state.z0, kinds, valley.owned, valley.state.kRock, valley.state.rain, ErosionParameters.builder().build(),
            valley.parameters, valley.state.epochRead, SolveControl.NONE), kinds);
        valley.state.z[node(0, 4)] = 62;
        valley.base = (x, z) -> x == -15 ? Double.NaN : BANK;
        valley.link(node(-3, 1), node(-3, 0), 200_000);
        valley.link(node(-3, 2), node(-3, 1), 200_000);
        // A separate tributary still reaches the trunk after compaction.
        valley.link(node(1, -2), node(0, -2), 200_000);
        valley.link(node(2, -2), node(1, -2), 200_000);

        var net = valley.network(1);
        var form = valley.pack(net);
        var vectors = form.vectors;
        for (int k = 0; k < vectors.streamCount; k++) {
            if (vectors.end[k] == ChannelVectors.END_JOIN) {
                assertTrue(vectors.receiving[k] >= 0, "active join without a receiver");
            }
        }
        assertEquals(1, net.approachRefusedCount());
        assertEquals(2, vectors.streamCount);
        assertEquals(ChannelVectors.END_OCEAN, vectors.end[0]);
        assertEquals(ChannelVectors.END_JOIN, vectors.end[1]);
        assertEquals(0, vectors.receiving[1]);
        assertEquals(0, net.nodeOrder[node(-3, 0)]);
        assertEquals(0, net.nodeOrder[node(-3, 1)]);
        assertTrue(ChannelNetwork.actualNetworkColumnsBytes(net) <= ChannelNetwork.aprioriNetworkColumnsBytes(GRID.size));
        assertFalse(form.landformFacts().activePieces().isEmpty());
        for (var piece : form.landformFacts().activePieces()) {
            assertTrue(piece.stream() < 2);
            assertTrue(piece.reach() != node(-3, 2) && piece.reach() != node(-3, 0));
        }
        var reader = new FluvialReader(form);
        assertTrue(Double.isNaN(sample(reader, BANK, -24, 0).water));
        assertTrue(Double.isNaN(sample(reader, BANK, -36, 12).water));
        assertSharedWater(sample(reader, BANK, 1, -24), sample(reader, BANK, 0, -24));
    }

    // T follows x=0. A (west) and B (northwest) meet T at the same pin. C drains
    // south along x=-24 into A. Both approach windows reach the gap at (-23,-8),
    // but only B can get north of the second wall. The gap is inside C's wet band.
    private static Valley competingArms(boolean bFirst) {
        var valley = new Valley(0, BANK);
        int startB = valley.flow.stackSize;
        for (int i = 1; i <= 4; i++) valley.link(node(-i, -i), node(1 - i, 1 - i), 400_000);
        if (bFirst) {
            // Swap the two four-node arms without changing their geometry or drainage.
            for (int j = startB; j < startB + 4; j++) {
                int a = valley.flow.stack[j - 4];
                valley.flow.stack[j - 4] = valley.flow.stack[j];
                valley.flow.stack[j] = a;
            }
        }
        valley.link(node(-2, -1), node(-2, 0), 300_000);
        valley.link(node(-3, -1), node(-2, -1), 300_000);
        valley.base = (x, z) -> (x == -23 && z != -8 || x == -15 && z >= -12) ? Double.NaN : BANK;
        return valley;
    }

    private static ChannelNetwork.Stream armAt(int pin) {
        var arm = new ChannelNetwork.Stream();
        arm.receivingStream = 0;
        arm.endNode = pin;
        return arm;
    }

    private static void block(WetBandIndex bands, int arm, int obstacle) {
        var s = new ChannelNetwork.Stream();
        s.x = new double[] {0, 1};
        s.z = new double[] {0, 0};
        s.width = new double[] {2, 2};
        bands.replace(obstacle, s);
        assertTrue(bands.thirdStream(arm, 0, 20, 20, 0, 0));
    }

    @Test
    void middleBlockerReturnsWhenItsOwnObstacleWithdraws() {
        var streams = java.util.List.of(new ChannelNetwork.Stream(), armAt(0), armAt(1), armAt(2), armAt(3));
        streams.get(4).receivingStream = 2;
        int[] owners = {0, 0, 0, 2};
        var losses = new ChannelNetwork.Retirements(streams, owners);
        var bands = new WetBandIndex(1, 0);
        block(bands, 1, 2);
        losses.withdraw(1, bands);
        block(bands, 2, 3);
        losses.withdraw(2, bands);
        losses.withdraw(3, bands);
        assertTrue(losses.replay(streams, owners, new int[] {7, 8, 9, 1}));
        assertTrue(losses.retired.get(3));
        assertFalse(losses.retired.get(2));
        assertFalse(losses.retired.get(4));
        assertFalse(losses.replay(streams, owners, new int[] {7, 8, 9, 1}));
    }

    @Test
    void replayRestoresOnlyLiveConfluencePins() {
        var trunk = new ChannelNetwork.Stream();
        trunk.junctions.set(9);
        var streams = java.util.List.of(trunk, armAt(0), armAt(1));
        var bands = new WetBandIndex(1, 0);
        block(bands, 1, 2);
        streams.get(1).approachRefused = true;
        streams.get(1).receivingStream = -1;
        int[] owners = {0, 0};
        var losses = new ChannelNetwork.Retirements(streams, owners);
        losses.withdraw(1, bands);
        losses.withdraw(2, bands);
        assertTrue(losses.replay(streams, owners, new int[] {10, 9}));
        assertFalse(trunk.junctions.get(9));
        assertTrue(trunk.junctions.get(10));
        assertEquals(0, streams.get(1).receivingStream);
    }

    @Test
    void aRetiringDonorCannotCloseTheOnlyDetourOfAnIndependentArm() {
        ChannelVectors reference = null;
        for (boolean bFirst : new boolean[] {false, true}) {
            var valley = competingArms(bFirst);
            var net = valley.network(1);
            assertEquals(2, net.streams.size(), "T and B must survive, B first = " + bFirst);
            assertEquals(1, net.approachRefusedCount());
            assertEquals(node(-4, 0), net.clippedApproaches.getFirst().nodes[0]);
            assertEquals(0, net.nodeOrder[node(-2, -1)]);
            var b = net.streams.get(1);
            assertEquals(node(-4, -4), b.nodes[0]);
            assertEquals(0, b.receivingStream);
            assertCardinalRepair(b, valley.base);
            var form = valley.pack(net);
            var vectors = form.vectors;
            assertEquals(ChannelVectors.END_JOIN, vectors.end[1]);
            assertEquals(0, vectors.receiving[1]);
            var reader = new FluvialReader(form);
            assertSharedWater(sample(reader, BANK, -24, -8), sample(reader, BANK, -23, -8));
            assertSharedWater(sample(reader, BANK, -23, -8), sample(reader, BANK, -22, -8));
            if (reference != null) {
                assertArrayEquals(reference.start, vectors.start);
                assertArrayEquals(reference.receiving, vectors.receiving);
                assertBits(reference.x, vectors.x);
                assertBits(reference.z, vectors.z);
                assertBits(reference.water, vectors.water);
                assertBits(reference.depth, vectors.depth);
                assertBits(reference.width, vectors.width);
            }
            reference = vectors;
        }
    }

    @Test
    void movedStartChecksTheIncomingChordAndItsCardinalBridge() {
        var valley = new Valley(0, BANK);
        valley.base = (x, z) -> z == 0 && (x == -24 || x == -30) ? Double.NaN : BANK;
        var river = valley.extract(1);
        var arm = river.arm();
        assertTrue(arm.approachRepaired);
        assertEquals(0, river.network().approachRefusedCount());
        int i = ChannelNetwork.atOrAfter(arm.param, arm.terminalRepairStart);
        assertEquals(-36, arm.x[i]);
        // Both unit z offsets still round through (-30, 0). The next signed-order
        // tie admits the bridge via (-31, -1), avoiding the blocked (-30, 0).
        assertEquals(-25, arm.x[i + 1]);
        assertEquals(-1, arm.z[i + 1]);
    }

    @Test
    void anIncomingMouthSharesTheFixedStartOfTheNextConfluence() {
        var valley = new Valley(1, BANK);
        int junction = node(-2, 2);
        valley.link(node(-3, 2), junction, 200_000);
        valley.link(node(-4, 2), node(-3, 2), 200_000);
        var river = valley.extract(1);
        var arm = river.arm();
        var inlet = river.network().streams.stream().filter(s -> s.endNode == junction).findFirst().orElseThrow();
        assertEquals(arm, river.network().streams.get(inlet.receivingStream));
        assertEquals(0, river.network().approachRefusedCount());
        assertOriginalDiagonal(arm, 1);
        assertEquals(arm.terminalRepairStart, arm.param[inlet.joinStation]);
        assertEquals(-24, arm.x[inlet.joinStation]);
        assertEquals(24, arm.z[inlet.joinStation]);
        assertEquals(arm.water[inlet.joinStation], inlet.joinWater);

        var reader = new FluvialReader(valley.pack(river.network()));
        var previous = sample(reader, BANK, -25, 24);
        for (int x = -24; x <= 0; x++) {
            if (x > -24) {
                var bridge = sample(reader, BANK, x, 1 - x);
                assertSharedWater(previous, bridge);
                previous = bridge;
            }
            var next = sample(reader, BANK, x, -x);
            assertSharedWater(previous, next);
            previous = next;
        }
    }

    @Test
    void anUnavailableJunctionIsNeverShiftedOffItsIncomingTributary() {
        var valley = new Valley(0, BANK);
        valley.link(node(-2, -1), node(-2, 0), 200_000);
        valley.base = (x, z) -> x == -24 && z == 0 ? Double.NaN : BANK;
        var failure = assertThrows(AdaptiveDrainage.Refusal.class, () -> valley.extract(1));
        assertEquals(AdaptiveDrainage.Reason.UNCERTIFIED_TERMINAL, failure.reason());
    }

    /** The bend that replaces an approach with natural courses, as the reader sees it. */
    @Test
    void aDrawnBendIsWetFromColumnToColumnUntilItIsInItsReceiver() {
        for (int run = 0; run < 4; run++) {
            // In the last run two columns are missing, so that the approach on the lattice is a staircase round them.
            boolean staircase = run == 3;
            var valley = new Valley(staircase ? 0 : run - 1, BANK);
            if (staircase) valley.base = (x, z) -> z == 0 && (x == -24 || x == -30) ? Double.NaN : BANK;
            valley.parameters.naturalCourses = true;
            var river = valley.extract(1);
            var arm = river.arm();
            var trunk = river.network().streams.get(arm.receivingStream);
            int bend = ChannelNetwork.atOrAfter(arm.param, arm.terminalRepairStart), last = arm.mouthVertex;
            assertEquals(trunk.x[arm.joinStation], arm.x[last]);
            assertEquals(trunk.z[arm.joinStation], arm.z[last]);
            assertEquals(trunk.water[arm.joinStation], arm.water[last]);
            assertTrue(arm.x[last] != 0 || arm.z[last] != 0, "the arm still ends at its old station");
            // No staircase: a station every two blocks, and none turns by a right angle.
            assertTrue(last - bend < 40);
            for (int i = bend + 1; i < last; i++) {
                double ax = arm.x[i] - arm.x[i - 1], az = arm.z[i] - arm.z[i - 1], bx = arm.x[i + 1] - arm.x[i], bz = arm.z[i + 1] - arm.z[i];
                assertTrue((ax * bx + az * bz) / Math.hypot(ax, az) / Math.hypot(bx, bz) > 0.8);
            }

            var form = valley.pack(river.network());
            var reader = new FluvialReader(form);
            int x = (int) Math.round(arm.x[bend]), z = (int) Math.round(arm.z[bend]);
            var previous = sample(reader, valley.raw, x, z);
            for (int i = bend; i < last; i++) {
                for (int q = 1; q <= 16; q++) {
                    int u = (int) Math.round(arm.x[i] + q / 16.0 * (arm.x[i + 1] - arm.x[i]));
                    int v = (int) Math.round(arm.z[i] + q / 16.0 * (arm.z[i + 1] - arm.z[i]));
                    if (u == x && v == z) continue;
                    if (u != x && v != z) {
                        var bridge = sample(reader, valley.raw, u, z);
                        assertSharedWater(previous, bridge);
                        previous = bridge;
                    }
                    var next = sample(reader, valley.raw, u, v);
                    assertSharedWater(previous, next);
                    previous = next;
                    x = u;
                    z = v;
                }
            }
        }
    }

    private static void assertOriginalDiagonal(ChannelNetwork.Stream arm, int side) {
        assertFalse(arm.approachRepaired);
        assertFalse(arm.approachRefused);
        assertTrue(arm.terminalRepairStart <= arm.nodes.length - 1);
        assertEquals(0.0, arm.x[arm.mouthVertex]);
        for (int i = 0; i < arm.x.length; i++) assertEquals(-side * arm.x[i], arm.z[i], 1e-9);
    }

    private static void assertCardinalRepair(ChannelNetwork.Stream arm, AdaptiveLakeShore.OwnedBase base) {
        assertTrue(arm.approachRepaired);
        assertFalse(arm.approachRefused);
        int start = ChannelNetwork.atOrAfter(arm.param, arm.terminalRepairStart);
        assertTrue(start < arm.mouthVertex);
        for (int i = start; i < arm.x.length; i++) {
            int x = (int) Math.round(arm.x[i]), z = (int) Math.round(arm.z[i]);
            assertTrue(Double.isFinite(base.height(x, z)), "unowned contact at " + x + "," + z);
            if (i > start) {
                double dx = Math.abs(arm.x[i] - arm.x[i - 1]), dz = Math.abs(arm.z[i] - arm.z[i - 1]);
                assertTrue(dx * dz == 0.0 && dx + dz <= 1.0 + 1e-9);
            }
        }
    }

    private static BlockSample sample(FluvialReader reader, double raw, int x, int z) {
        var result = new BlockSample();
        reader.sample(x, z, raw, result);
        assertTrue(result.owned);
        return result;
    }

    private static void assertSharedWater(BlockSample a, BlockSample b) {
        assertEquals(BlockSample.CHANNEL, a.landform);
        assertEquals(BlockSample.CHANNEL, b.landform);
        int water = Math.min(BLOCKS.waterTopY(a.water), BLOCKS.waterTopY(b.water));
        int bed = Math.max(BLOCKS.solidTopY(a.bed), BLOCKS.solidTopY(b.bed));
        assertTrue(water - bed >= 2, "shared wet layers " + (water - bed));
    }

    @Test
    void quantizedShallowStepSharesWaterWithoutDeepeningAWaterfall() {
        double[] water = {74.75, 73.75, 70.75, 70.75};
        double[][] rows = {{0, 1, 2, 3}, {0, 0, 0, 0}, water.clone(), {73.25, 72.25, 69.25, 70.5}, {4, 4, 4, 4}};
        double maxDepth = 2.0;
        assertTrue(ChannelNetwork.ensureQuantizedWaterOverlap(rows, 0, BLOCKS, maxDepth, new ReadParameters()));
        assertArrayEquals(water, rows[2]);
        assertEquals(72, BLOCKS.solidTopY(rows[3][0]), "first two columns must share layer 73");
        assertEquals(72.25, rows[3][1], "keep the upstream lip of the three-layer fall");
        assertEquals(69.25, rows[3][2]);
        assertEquals(69, BLOCKS.solidTopY(rows[3][3]), "restore the dry quantized column");
        for (int i = 0; i < water.length; i++) {
            assertTrue(rows[3][i] >= water[i] - maxDepth);
            assertTrue(BLOCKS.solidTopY(rows[3][i]) < BLOCKS.waterTopY(water[i]));
        }
    }

    @Test
    void bendLoweringSharesTheDownstreamLayerAfterReadingBackTheApproach() {
        var valley = new Valley(1, BANK);
        var river = valley.extract(1);
        double[] water = {74.75, 74.75, 72.25};
        double[][] rows = {{0, 12, 12}, {0, 0, 12}, water.clone(), {73.25, 73.25, 70.75},
            {3, 3, 3}, {3, 3, 3}, {0, 2, 4}};
        ChannelNetwork.setProfile(river.arm(), rows);
        river.arm().mouthVertex = 2;
        river.arm().terminalRepairStart = 0;

        // The bend starts at x=7.5. The stored level stays flat up to x=12.
        var before = new FluvialReader(valley.pack(river.network()));
        var left = sample(before, valley.raw, 7, 0);
        var right = sample(before, valley.raw, 8, 0);
        assertEquals(74.75, left.water);
        assertEquals(73.8125, right.water);
        assertEquals(73, BLOCKS.solidTopY(left.bed));
        assertEquals(73, BLOCKS.waterTopY(right.water));

        assertTrue(ChannelNetwork.ensureQuantizedWaterOverlap(rows, 0, BLOCKS, 2, valley.state.epochRead));
        assertArrayEquals(water, rows[2]);
        var after = new FluvialReader(valley.pack(river.network()));
        var upstream = sample(after, valley.raw, 7, 0);
        var downstream = sample(after, valley.raw, 8, 0);
        assertEquals(BlockSample.CHANNEL, upstream.landform);
        assertEquals(BlockSample.CHANNEL, downstream.landform);
        assertEquals(left.water, upstream.water);
        assertEquals(right.water, downstream.water);
        assertEquals(72, BLOCKS.solidTopY(upstream.bed), "both columns must carry layer 73");
        assertTrue(BLOCKS.solidTopY(downstream.bed) < 73);
        assertEquals(73.0, upstream.bed, 1e-4, "cut only enough to share the layer");
    }

    // A stream starting on a lake's level keeps the lake profile on its first segment in the reader. Its terminal
    // check reads the same levels: it cuts only the outlet vertex for the bend's layer below, not the lake end.
    @Test
    void aLakeOutletIsCertifiedAtTheLevelsTheReaderShows() {
        for (float lake : new float[] {74.75f, 80f}) {
            var valley = new Valley(1, BANK);
            valley.state.addLake(lake, -1);
            var river = valley.extract(1);
            if (lake == 74.75f) valley.state.lakeId.set(PIN, 0);
            double[][] rows = {{0, 12, 12}, {0, 0, 12}, {74.75, 74.75, 72.25}, {73.25, 73.25, 70.75},
                {3, 3, 3}, {3, 3, 3}, {0, 2, 4}};
            ChannelNetwork.setProfile(river.arm(), rows);
            river.arm().mouthVertex = 2;
            river.arm().terminalRepairStart = 0;
            boolean outlet = lake == 74.75f;
            var before = new FluvialReader(valley.pack(river.network()));
            assertEquals(outlet ? 74.75 : 73.8125, sample(before, valley.raw, 8, 0).water);
            assertTrue(ChannelNetwork.ensureQuantizedWaterOverlap(rows, 0, BLOCKS, 2, valley.state.epochRead,
                lake));
            assertEquals(outlet ? 73.25 : 73.0, rows[3][0], 1e-5);
            assertEquals(73.0, rows[3][1], 1e-5);
            var after = new FluvialReader(valley.pack(river.network()));
            for (int x = 0; x <= 13; x++) {
                var column = sample(after, valley.raw, x, 0);
                assertEquals(BlockSample.CHANNEL, column.landform);
                assertTrue(BLOCKS.solidTopY(column.bed) < BLOCKS.waterTopY(column.water), "carried at x " + x);
            }
        }
    }

    @Test
    void incomingBendMergesAcrossTheFirstPinnedStationWithoutAnExtraCut() {
        var valley = new Valley(1, BANK);
        var river = valley.extract(1);
        // The entering chord makes the first bend extend 8 blocks, touching the next bend at 7.5.
        double[] bed = {73.25, 73.25, 73.25, 70.75};
        double[][] rows = {{0, 0, 12, 12}, {-12, 0, 0, 12}, {74.75, 74.75, 74.75, 72.25}, bed.clone(),
            {10, 3, 3, 3}, {10, 3, 3, 3}, {0, 1, 2, 4}};
        ChannelNetwork.setProfile(river.arm(), rows);
        river.arm().mouthVertex = 3;
        river.arm().terminalRepairStart = 1;
        var reader = new FluvialReader(valley.pack(river.network()));
        assertEquals(73.8125, sample(reader, valley.raw, 7, 0).water);
        assertEquals(73.8125, sample(reader, valley.raw, 8, 0).water);
        assertTrue(ChannelNetwork.ensureQuantizedWaterOverlap(rows, 1, BLOCKS, 2, valley.state.epochRead));
        assertArrayEquals(bed, rows[3]);
    }

    @Test
    void diagonalBridgeSharesTheDownstreamLayerAfterSectionReconstruction() {
        for (boolean wider : new boolean[] {false, true}) {
            var valley = new Valley(1, BANK);
            Arrays.fill(valley.state.z, 74.75f);
            var read = valley.state.epochRead;
            if (wider) {
                read.minHalfWidth = 3;
                read.edgeDepth = 0.5;
            }
            var river = valley.extract(1);
            // (-11, 12) is sqrt(0.5) from the axis. The projected centre bed is 73,
            // and the upstream vertex is already at the depth limit.
            double[] width = {4.24, 4.24, 4.24, 4.24};
            double[][] rows = {{-48, -12, -11, 0}, {48, 12, 11, 0}, {75.5, 75.5, 73.75, 73.75},
                {73.75, 73.75, 72.25, 72.25}, width, width.clone(), {0, 3, 3 + 1.0 / SPACING, 4}};
            assertTrue(ChannelNetwork.ensureQuantizedWaterOverlap(rows, 1, BLOCKS, 1.75, read));
            assertEquals(73.75, rows[3][1]);
            assertTrue(rows[3][2] >= rows[2][2] - 1.75);
            ChannelNetwork.setProfile(river.arm(), rows);
            river.arm().mouthVertex = rows[0].length - 1;
            river.arm().terminalRepairStart = rows[6][1];

            var reader = new FluvialReader(valley.pack(river.network()));
            var bridge = sample(reader, valley.raw, -11, 12);
            var next = sample(reader, valley.raw, -11, 11);
            assertEquals(BlockSample.CHANNEL, bridge.landform);
            assertEquals(BlockSample.CHANNEL, next.landform);
            assertEquals(74, BLOCKS.waterTopY(bridge.water));
            assertEquals(73, BLOCKS.waterTopY(next.water));
            assertEquals(72, BLOCKS.solidTopY(bridge.bed), "bridge must carry layer 73");
            assertTrue(BLOCKS.solidTopY(next.bed) < 73);
            assertEquals(73.0, bridge.bed, 1e-4, "only cut enough to share the layer");
        }
    }

    // Positive inland heights in a power-of-two world round through float before placement.
    private static final Round6Contracts.Quantizer BLOCKS = new Round6Contracts.Quantizer() {
        @Override public int solidTopY(double ground) { return (int) (float) ground; }
        @Override public int waterTopY(double water) { return (int) Math.floor((float) water); }
    };

    private static final Q4PlacementGate PLACEMENT = new Q4PlacementGate() {
        @Override public Round6Contracts.Quantizer quantizer() { return BLOCKS; }
        @Override public float dryHeadGround(double water) { throw new AssertionError("unexpected lake head"); }
        @Override public Result verify(TerraceDrainage.BlockBase base, Trial trial, SolveControl control) {
            throw new AssertionError("unexpected lake trial");
        }
    };

    private static int node(int x, int z) {
        return (z + GRID.height / 2) * GRID.width + x + GRID.width / 2;
    }

    @Test
    void booleanThinningMatchesEveryStoredBitAcrossWordBoundaries() {
        var valley = new Valley(1, BANK - 1.2f);
        valley.floor(-1, 0, BANK, 29);
        valley.floor(0, 1, BANK, 29);
        var river = valley.extract(1);
        var net = river.network();
        assertLegacyVectors(valley, net);

        // Most of these stations fit one straight chord. Pin 63/64/65 via a shoulder,
        // a phase interval in the next word, two joins, and the head and terminal spans.
        var trunk = net.streams.get(river.arm().receivingStream);
        var rows = new double[7][131];
        for (int i = 0; i < rows[0].length; i++) {
            rows[0][i] = i - 91;
            rows[2][i] = 76 - i / 8192.0;
            rows[3][i] = rows[2][i] - 2;
            rows[4][i] = rows[5][i] = 4;
            rows[6][i] = i;
        }
        rows[1][32] = -0.0;
        rows[4][32] += 0.25;
        rows[3][44] -= 0.125;
        ChannelNetwork.setProfile(trunk, rows);
        trunk.headTaperEnd = 2;
        trunk.terminalRepairStart = 127;
        trunk.mouthVertex = 129;
        trunk.phaseLinks = java.util.List.of(new ChannelNetwork.PhaseLink(1, 73, 75, null));
        trunk.shoulder = new float[131];
        Arrays.fill(trunk.shoulder, Float.intBitsToFloat(0x7fc00123));
        trunk.shoulder[64] = 78.25f;
        var arm = river.arm();
        arm.x[arm.x.length - 1] = arm.z[arm.z.length - 1] = 0;
        var branch = new Planform.Relict();
        branch.kind = Planform.OPEN_BRANCH;
        branch.stream = arm.receivingStream;
        branch.joinVertex = 84;
        branch.x = new double[]{-7, -7, -7};
        branch.z = new double[]{-6, -3, 0};
        branch.width = new double[]{2, 2, 2};
        branch.depth = new double[]{1, 1, 1};
        net.relicts.add(branch);
        var vectors = assertLegacyVectors(valley, net);
        assertTrue(vectors.start[1] < 50, "the fixture must exercise thinning");
        for (int pin : new int[]{63, 64, 65, 73, 74, 75, 84, 91, 127, 128, 129}) {
            assertTrue(Arrays.binarySearch(vectors.x, 0, vectors.start[1], pin - 91) >= 0, "missing pin " + pin);
        }
    }

    private static ChannelVectors assertLegacyVectors(Valley valley, ChannelNetwork net) {
        var expected = LegacyChannelVectors.build(net, valley.state, valley.state.epochRead, ORIGIN, ORIGIN);
        var actual = ChannelVectors.build(net, valley.state, valley.state.epochRead, ORIGIN, ORIGIN);
        assertArrayEquals(expected.start, actual.start);
        assertArrayEquals(expected.order, actual.order);
        assertArrayEquals(expected.receiving, actual.receiving);
        assertArrayEquals(expected.end, actual.end);
        assertArrayEquals(expected.parent, actual.parent);
        assertArrayEquals(expected.kind, actual.kind);
        assertArrayEquals(expected.lakeNodes, actual.lakeNodes);
        assertEquals(expected.cellsX, actual.cellsX);
        assertEquals(expected.cellsZ, actual.cellsZ);
        assertArrayEquals(expected.cellStart, actual.cellStart);
        assertArrayEquals(expected.cellSegment, actual.cellSegment);
        assertBits(expected.x, actual.x);
        assertBits(expected.z, actual.z);
        assertBits(expected.water, actual.water);
        assertBits(expected.depth, actual.depth);
        assertBits(expected.width, actual.width);
        assertBits(expected.shoulder, actual.shoulder);
        assertBits(expected.age, actual.age);
        assertBits(expected.lakeLevel, actual.lakeLevel);
        return actual;
    }

    private static void assertBits(float[] expected, float[] actual) {
        if (expected == null || actual == null) {
            assertTrue(expected == actual);
            return;
        }
        assertEquals(expected.length, actual.length);
        for (int i = 0; i < expected.length; i++) {
            assertEquals(Float.floatToRawIntBits(expected[i]), Float.floatToRawIntBits(actual[i]), "station " + i);
        }
    }

    @Test
    void equalAreaAndThroughLakeFollowTheLegacyStackAndFifo() {
        var valley = new Valley(1, BANK - 1.2f);
        for (int i = 1; i <= 4; i++) valley.flow.area[node(-i, -i)] = 400_000;
        int inlet = node(1, 1), outlet = node(2, 2);
        int lake = valley.state.addLake(BANK, outlet);
        valley.state.flags[inlet] = NodeFlags.LAKE;
        valley.state.lakeId.set(inlet, lake);
        valley.state.flags[outlet] |= NodeFlags.LAKE_OUTLET;
        // A single dry donor at the exit still starts a new reach.
        valley.link(node(1, 3), outlet, 400_000);
        valley.link(node(0, 4), node(1, 3), 400_000);
        var selected = ActiveChannelSelection.select(valley.state, valley.flow, ORIGIN, ORIGIN,
            valley.parameters.areaChannel, SolveControl.NONE);
        var net = ChannelNetwork.extract(valley.state, valley.flow, valley.parameters, ORIGIN, ORIGIN, 1,
            null, false, false, true, selected, null, null, null, SolveControl.NONE);

        // Trace 4762d9fa ChannelNetwork:361-429,880-904,929-984. The first tied arm
        // in downstream-first stack order stays on stream 1. Only order crosses the lake.
        int[][] paths = {{outlet, node(3, 3)}, {PIN},
            {node(-4, -4), node(-3, -3), node(-2, -2), node(-1, -1)},
            {node(-4, 4), node(-3, 3), node(-2, 2), node(-1, 1)}, {node(0, 4), node(1, 3)}};
        int[] ends = {node(4, 4), inlet, PIN, PIN, outlet};
        int[] next = {-1, 0, 1, 1, 0}, orders = {2, 2, 1, 1, 1}, owners = {0, 1, 1, 2, 0};
        byte[] nodeOrder = new byte[GRID.size];
        assertEquals(paths.length, net.reaches.size());
        for (int r = 0; r < paths.length; r++) {
            var reach = net.reaches.get(r);
            assertArrayEquals(paths[r], reach.nodes);
            assertEquals(ends[r], reach.endNode);
            assertEquals(next[r], reach.downstreamReach);
            assertEquals(orders[r], reach.order);
            assertEquals(owners[r], reach.stream);
            assertEquals(r == 0 ? lake : -1, reach.fromLake);
            assertEquals(r == 1, reach.lakeMouth);
            assertEquals(r == 1, reach.throughLake);
            double length = 0;
            for (int node : paths[r]) {
                length += SPACING * Math.sqrt(2);
                nodeOrder[node] = (byte) orders[r];
            }
            assertEquals(Double.doubleToRawLongBits(length), Double.doubleToRawLongBits(reach.length));
        }
        assertArrayEquals(nodeOrder, net.nodeOrder);
        assertEquals(3, net.streams.size());
        int[][] chains = {{4, 0}, {2, 1}, {3}};
        int[] receivers = {-1, -1, 1};
        for (int s = 0; s < chains.length; s++) {
            var stream = net.streams.get(s);
            assertArrayEquals(chains[s], stream.reaches);
            assertArrayEquals(Arrays.stream(chains[s]).flatMap(r -> Arrays.stream(paths[r])).toArray(), stream.nodes);
            assertEquals(receivers[s], stream.receivingStream);
            assertEquals(orders[s], stream.order);
        }
        assertLegacyVectors(valley, net);
    }

    @Test
    void reverseIndexMatchesForwardCellOrder() {
        var valley = new Valley(1, BANK - 1.2f);
        valley.floor(-1, 0, BANK, 29);
        valley.floor(0, 1, BANK, 29);
        var form = valley.pack(valley.extract(1).network());
        var v = form.vectors;
        assertTrue(v.streamCount > 1);
        int[] starts = new int[v.cellsX * v.cellsZ + 1];
        var rows = new java.util.ArrayList<Integer>();
        for (int c = 0; c < starts.length - 1; c++) {
            int x = c % v.cellsX, z = c / v.cellsX;
            for (int s = 0; s < v.streamCount; s++) {
                for (int q = v.start[s]; q + 1 < v.start[s + 1]; q++) {
                    double r = ChannelVectors.reach(form.header.read, Math.max(v.width[q], v.width[q + 1]));
                    if (x >= Math.floor((Math.min(v.x[q], v.x[q + 1]) - r - ORIGIN) / ChannelVectors.INDEX_CELL)
                            && x <= Math.floor((Math.max(v.x[q], v.x[q + 1]) + r - ORIGIN) / ChannelVectors.INDEX_CELL)
                            && z >= Math.floor((Math.min(v.z[q], v.z[q + 1]) - r - ORIGIN) / ChannelVectors.INDEX_CELL)
                            && z <= Math.floor((Math.max(v.z[q], v.z[q + 1]) + r - ORIGIN) / ChannelVectors.INDEX_CELL)) rows.add(q);
                }
            }
            starts[c + 1] = rows.size();
        }
        int[] segments = rows.stream().mapToInt(Integer::intValue).toArray();
        assertArrayEquals(starts, v.cellStart);
        assertArrayEquals(segments, v.cellSegment);
        var forward = new ChannelVectors(v.start, v.x, v.z, v.water, v.depth, v.width, v.order, v.receiving,
            v.end, v.kind, v.parent, v.age, v.lakeLevel, v.lakeNodes, ORIGIN, ORIGIN, v.cellsX, v.cellsZ, starts, segments, v.shoulder);
        assertEquals(ContentHash.of(new StoredForm(form.header, form.tiles, forward, form.captures, form.adaptiveFacts())),
            ContentHash.of(form));
        var bits = new ChannelVectors.VertexBits(130);
        for (int i : new int[]{0, 63, 64, 129}) bits.set(i);
        for (int i = 0; i < 130; i++) assertEquals(i == 0 || i == 63 || i == 64 || i == 129, bits.get(i));
        assertEquals(32 + AdaptiveLeaves.arrayBytes(24), bits.bytes());
    }

    @Test
    void derivedColumnsBelongToOneFrozenVectorAndExactReadSettings() {
        var valley = new Valley(1, BANK - 1.2f);
        valley.floor(-1, 0, BANK, 29);
        valley.floor(0, 1, BANK, 29);
        var network = valley.extract(1).network();
        var form = valley.pack(network);
        var first = new FluvialReader(form);
        var options = form.header.read.copy();
        var h = new StoredForm.Header(StoredForm.VERSION, ORIGIN, ORIGIN, SPACING, GRID.width, GRID.height, 62, options);
        var second = new FluvialReader(h, form.source(), form.vectors);
        assertTrue(first.derived() == second.derived());
        assertEquals(first.derivedBytes(), second.derivedBytes());
        var separate = new FluvialReader(h, form.source(), ChannelVectors.build(network, valley.state, options, ORIGIN, ORIGIN));
        assertTrue(separate.derived() != second.derived());
        for (int x = -SPACING; x <= 0; x++) {
            var a = sample(second, valley.raw, x, -x);
            var b = sample(separate, valley.raw, x, -x);
            assertEquals(Double.doubleToRawLongBits(b.height), Double.doubleToRawLongBits(a.height));
            assertEquals(Double.doubleToRawLongBits(b.water), Double.doubleToRawLongBits(a.water));
            assertEquals(Double.doubleToRawLongBits(b.bed), Double.doubleToRawLongBits(a.bed));
            assertEquals(b.landform, a.landform);
        }
        options.lakeStrip = -0.0;
        var changed = new FluvialReader(h, form.source(), form.vectors);
        assertTrue(changed.derived() != first.derived());
        options.c4Hydraulics = !options.c4Hydraulics;
        assertTrue(changed.derived() != new FluvialReader(h, form.source(), form.vectors).derived());
        var v = form.vectors;
        var external = new ChannelVectors(v.start, v.x, v.z, v.water, v.depth, v.width, v.order, v.receiving, v.end,
            v.lakeLevel, v.lakeNodes, ORIGIN, ORIGIN, v.cellsX, v.cellsZ, v.cellStart, v.cellSegment);
        assertTrue(new FluvialReader(h, form.source(), external).derived() != new FluvialReader(h, form.source(), external).derived());
    }

    @Test
    void pagedSkeletonKeepsReachOrderAndEveryVertexBit() throws Exception {
        var valley = new Valley(1, BANK - 1.2f);
        valley.floor(-1, 0, BANK, 29);
        valley.floor(0, 1, BANK, 29);
        var net = valley.extract(1).network();
        var digest = java.security.MessageDigest.getInstance("SHA-256");
        try (var out = new java.io.DataOutputStream(new java.security.DigestOutputStream(java.io.OutputStream.nullOutputStream(), digest))) {
            out.write(net.nodeOrder);
            for (var reach : net.reaches) {
                out.writeInt(reach.downstreamReach);
                out.writeInt(reach.order);
                out.writeInt(reach.stream);
                out.writeInt(reach.fromLake);
                out.writeLong(Double.doubleToRawLongBits(reach.length));
                out.writeInt(reach.nodes.length);
                for (int n : reach.nodes) out.writeInt(n);
            }
            for (var stream : net.streams) {
                out.writeInt(stream.receivingStream);
                out.writeInt(stream.order);
                out.writeInt(stream.endNode);
                out.writeInt(stream.reaches.length);
                for (int r : stream.reaches) out.writeInt(r);
                out.writeInt(stream.nodes.length);
                for (int n : stream.nodes) out.writeInt(n);
                for (var row : ChannelNetwork.profile(stream)) {
                    out.writeInt(row.length);
                    for (double value : row) out.writeLong(Double.doubleToRawLongBits(value));
                }
            }
        }
        assertEquals("ede8fc8aa1869450e11ec26c060c43a4934edf8daaf1fd0482d1f7f2178782a8",
            java.util.HexFormat.of().formatHex(digest.digest()));
        assertEquals("e3c8fdf8c170d1d777e4fa1951b7d94083e8e235448f052b521120fe2237db4a", ContentHash.of(valley.pack(net)));
    }

    @Test
    void sparseNodeAndReachPagesChargeActualTails() {
        var grants = new java.util.ArrayList<Long>();
        var nodes = new ChannelNetwork.Skeleton(4097, grants::add);
        nodes.initialize();
        nodes.select(2047);
        nodes.select(4096);
        nodes.donor(2047);
        nodes.donor(4096);
        nodes.donor(4096);
        nodes.donor(4096);
        nodes.head(4096, 0);
        assertEquals(0, nodes.head(4096));
        assertEquals(-1, nodes.head(2048));
        assertTrue(nodes.interior(2047));
        nodes.lakeExit(2047);
        assertFalse(nodes.interior(2047));
        assertEquals(1, nodes.donors(2047));
        assertEquals(2, nodes.donors(4096));
        long directory = AdaptiveLeaves.arrayBytes(24);
        assertEquals(64 + 2 * directory + AdaptiveLeaves.arrayBytes(2048) + AdaptiveLeaves.arrayBytes(1)
            + AdaptiveLeaves.arrayBytes(4), nodes.bytes());
        nodes.retireHeads();
        var rows = new ChannelNetwork.ReachWork(2049, nodes);
        assertEquals(nodes.bytes() + rows.bytes(), grants.getLast());
        rows.set(2047, 3, 55);
        rows.set(2048, 0, 66);
        assertEquals(55, rows.get(2047, 3));
        assertEquals(66, rows.get(2048, 0));
        nodes.close();
        assertEquals(0L, grants.getLast());
    }

    @Test
    void frozenVectorIndexHasIndependentUpgradeBound() {
        var valley = new Valley(1, BANK - 1.2f);
        valley.floor(-1, 0, BANK, 29);
        valley.floor(0, 1, BANK, 29);
        var net = valley.extract(1).network();
        var v = valley.pack(net).vectors;
        long expected = AdaptiveLeaves.arrayBytes(4L * v.cellStart.length)
            + AdaptiveLeaves.arrayBytes(4L * v.cellSegment.length);
        assertEquals(expected, ChannelVectors.actualVectorIndexBytes(v.cellsX * v.cellsZ, v.cellSegment.length));
        assertTrue(expected <= ChannelVectors.aprioriVectorIndexBytes(GRID.width, GRID.height, SPACING));
        assertTrue(ChannelVectors.actualVectorBytes(v) >= v.bytes() + 192 + 32);
        assertTrue(ChannelVectors.actualVectorBytes(v) <= ChannelVectors.aprioriVectorBytes(GRID.width, GRID.height, SPACING));
        assertTrue(ChannelNetwork.actualNetworkColumnsBytes(net) <= ChannelNetwork.aprioriNetworkColumnsBytes(GRID.size));
        assertThrows(ArithmeticException.class, () -> ChannelVectors.aprioriVectorIndexBytes(1_000_000, 1_000_000, 32));
    }

    @Test
    void denseFlagsKeepBothRoundedCapacities() {
        for (int full : new int[]{0, 64, 65, 129}) {
            long flags = 2 * new ChannelVectors.VertexBits(full).bytes();
            assertEquals(flags, ChannelVectors.actualVertexBitmapBytes(full));
            assertEquals(flags + AdaptiveLeaves.arrayBytes(12) + 6 * AdaptiveLeaves.arrayBytes(4L * full),
                ChannelVectors.actualVectorScratchBytes(full, 2, true));
            assertTrue(flags <= ChannelVectors.aprioriVertexBitmapBytes());
        }
        assertTrue(ChannelVectors.aprioriVectorScratchBytes() >= ChannelVectors.aprioriVertexBitmapBytes());
        assertThrows(IllegalArgumentException.class, () -> ChannelVectors.actualVertexBitmapBytes(-1));
    }

    @Test
    void readerUpgradeCountsTheRealArcAndTrimOverlap() {
        var v = ChannelVectors.of(new int[]{0, 2}, new float[]{0, 300}, new float[]{0, 400},
            new float[]{75, 74}, new float[]{1, 1}, new float[]{2, 2}, new int[]{1}, new int[]{-1},
            new byte[]{ChannelVectors.END_OCEAN}, new float[0], new int[0], 0, 0, 1, 1, new int[]{0, 1}, new int[]{0});
        var read = new ReadParameters();
        var h = new StoredForm.Header(StoredForm.VERSION, 0, 0, 8, 2, 2, 62, read);
        var reader = new FluvialReader(h, (x, z) -> null, v);
        assertEquals(501, reader.derived().levelSum().length);
        assertEquals(reader.bytes(), FluvialReader.actualReaderBytes(reader));
        assertEquals(reader.bytes(), FluvialReader.actualReaderBytes(v, read, false));
        long growing = FluvialReader.actualReaderBytes(v, read, true);
        assertEquals(reader.bytes() + 2 * AdaptiveLeaves.arrayBytes(16) + AdaptiveLeaves.arrayBytes(0), growing);
        assertTrue(growing <= FluvialReader.aprioriReaderBytes(2, 2, 8, true));
        read.sideReach = 0;
        assertEquals(reader.bytes() - AdaptiveLeaves.arrayBytes(8L * 501) - 3 * AdaptiveLeaves.arrayBytes(16)
            + 2 * AdaptiveLeaves.arrayBytes(0), FluvialReader.actualReaderBytes(v, read, false));
    }

    @Test
    void graphUpgradeRetiresStartsBeforeReachWork() {
        var grants = new java.util.ArrayList<Long>();
        var skeleton = new ChannelNetwork.Skeleton(4097, grants::add);
        skeleton.initialize();
        for (int i : new int[]{0, 2048, 4096}) {
            skeleton.select(i);
            skeleton.head(i, i);
        }
        assertEquals(skeleton.bytes(), ChannelNetwork.actualSkeletonBytes(4097, 3, 3));
        assertEquals(skeleton.bytes(), ChannelNetwork.aprioriSkeletonBytes(4097));
        skeleton.retireHeads();
        var work = new ChannelNetwork.ReachWork(2049, skeleton);
        assertEquals(work.bytes(), ChannelNetwork.actualReachWorkBytes(2049));
        assertEquals(work.bytes(), ChannelNetwork.aprioriReachWorkBytes(2049));
        assertEquals(java.util.Collections.max(grants), ChannelNetwork.actualNetworkWorkspaceBytes(4097, 2049, 2049));
        assertTrue(ChannelNetwork.aprioriNetworkWorkspaceBytes(4097) >= java.util.Collections.max(grants));
        assertThrows(IllegalArgumentException.class, () -> ChannelNetwork.actualSkeletonBytes(12, 4, 5));
        skeleton.close();
    }

    @Test
    void extractionChargesOnlyItsOwnCoarseWindowThroughGeometry() {
        var valley = new Valley(1, BANK - 1.2f);
        class Owner implements SolveControl, ErosionSolver.MaterialLease {
            final java.util.List<Long> windows = new java.util.ArrayList<>();
            long reserved = 512, live = 512; // Earlier material must survive this extraction.
            @Override public boolean cancelled() { return false; }
            @Override public void progress(String stage, double fraction) {}
            @Override public void reserveRequired(long bytes) { reserved += bytes; }
            @Override public void allocated(long bytes) {
                live += bytes;
                assertEquals(reserved, live);
                windows.add(live - 512);
            }
            @Override public void retire(long bytes) {
                reserved -= bytes;
                live -= bytes;
                assertTrue(live >= 512);
                windows.add(live - 512);
            }
        }
        var owner = new Owner();
        var net = ChannelNetwork.extract(valley.state, valley.flow, valley.parameters, ORIGIN, ORIGIN, 1,
            null, false, false, true, null, null, null, null, owner);
        assertEquals(3, net.reaches.size());
        long directory = AdaptiveLeaves.arrayBytes(8);
        long selected = 64 + directory + AdaptiveLeaves.arrayBytes(GRID.size);
        long lookup = AdaptiveLeaves.arrayBytes(4L * GRID.size);
        long order = 32 + directory + AdaptiveLeaves.arrayBytes(16L * 3);
        assertEquals(java.util.List.of(64 + 2 * directory, selected + directory, selected + directory + lookup,
            selected, selected + order, selected + 2 * lookup, 2 * lookup, 0L), owner.windows);
        assertEquals(selected + 2 * lookup, ChannelNetwork.actualNetworkWorkspaceBytes(GRID.size, 12, 3));
        assertEquals(512, owner.live);
        assertEquals(512, owner.reserved);
    }

    @Test
    void directoryFailureAndMidwayRefusalReleaseOnceAndKeepFirstError() {
        // Force an array allocation failure after a successful grant without exhausting the VM.
        var grants = new java.util.ArrayList<Long>();
        assertThrows(NegativeArraySizeException.class, () -> {
            try (var skeleton = new ChannelNetwork.Skeleton(-2048, grants::add)) {
                skeleton.initialize();
            }
        });
        assertEquals(2, grants.size());
        assertTrue(grants.getFirst() > 0);
        assertEquals(0L, grants.getLast());

        var valley = new Valley(1, BANK - 1.2f);
        for (int failAt : new int[]{1, 3, 5, 6}) {
            grants.clear();
            var failure = new OutOfMemoryError("allocation " + failAt);
            var cleanup = new IllegalStateException("release");
            var thrown = assertThrows(OutOfMemoryError.class, () -> ChannelNetwork.extract(valley.state, valley.flow,
                valley.parameters, ORIGIN, ORIGIN, 1, null, false, false, true, null, null, null, null, SolveControl.NONE,
                bytes -> {
                    grants.add(bytes);
                    if (bytes == 0) throw cleanup;
                    if (grants.size() == failAt) throw failure;
                }));
            assertEquals(failure, thrown);
            assertArrayEquals(new Throwable[]{cleanup}, thrown.getSuppressed());
            assertEquals(failAt + 1, grants.size());
            assertEquals(0L, grants.getLast());
        }
    }

    private record River(ChannelNetwork network, ChannelNetwork.Stream arm) {}

    /** D8 offsets are relative to the pin. The receiving stream and its tributary meet at right angles. */
    private static final class Valley {
        final ErosionState state;
        final FlowRouting flow = new FlowRouting(GRID);
        final ChannelNetwork.Parameters parameters = new ChannelNetwork.Parameters();
        final byte[] owned = new byte[GRID.size];
        final float raw;
        AdaptiveLakeShore.OwnedBase base;

        Valley(int side, float raw) {
            this.raw = raw;
            base = (x, z) -> raw;
            parameters.c4Hydraulics = true;
            parameters.widthVariation = 0;
            parameters.areaChannel = GRID.cellArea();
            Arrays.fill(owned, (byte) 1);
            float[] datum = new float[GRID.size], drivers = new float[GRID.size];
            Arrays.fill(datum, raw);
            Arrays.fill(drivers, 1f);
            state = new ErosionState(GRID, datum, owned, drivers, drivers, 62);
            state.epochRead = new ReadParameters();
            state.epochRead.c4Hydraulics = true;
            Arrays.fill(state.z, BANK);
            state.floorRecord = new FloorRecord(GRID.size, 30);
            Arrays.fill(flow.receiver, -1);
            int dx = side == 0 ? 0 : 1, dz = side == 0 ? 1 : side;
            int outlet = node(4 * dx, 4 * dz);
            state.makeFixedOutlet(outlet, BANK);
            int[] basins = new int[GRID.size];
            Arrays.fill(basins, outlet);
            state.epochWriteMask = new EpochWriteMask();
            state.epochWriteMask.finish(basins);
            flow.stack[flow.stackSize++] = outlet;
            for (int i = 3; i >= -4; i--) {
                link(node(i * dx, i * dz), node((i + 1) * dx, (i + 1) * dz), i < 0 ? 500_000 : 900_000);
            }
            for (int i = 1; i <= 4; i++) link(node(-i, i * side), node(1 - i, (i - 1) * side), 400_000);
        }

        void thirdStream(float area) {
            // An independent arm runs parallel to the trunk to the same fixed partition outlet.
            link(node(3, 4), node(4, 4), area);
            for (int i = 2; i >= 0; i--) link(node(i, i + 1), node(i + 1, i + 2), area);
            floor(0, 1, BANK, 29);
        }

        void link(int from, int to, float area) {
            for (byte direction = 0; direction < GRID.offset.length; direction++) {
                if (from + GRID.offset[direction] != to) continue;
                flow.receiver[from] = to;
                flow.direction[from] = direction;
                flow.area[from] = area;
                flow.stack[flow.stackSize++] = from;
                return;
            }
            throw new AssertionError("non-D8 fixture link");
        }

        void floor(int x, int z, float height, int step) {
            int q = node(x, z);
            state.z[q] = height;
            state.flags[q] |= NodeFlags.FLOODPLAIN;
            state.floorRecord.put(q, height, PIN, step);
        }

        double delta(int x, int z) {
            int q = node(x, z);
            return state.z[q] - state.z0[q];
        }

        ChannelNetwork network(int threads) {
            state.q4Placement = new HydrologyInput.Q4Placement(PLACEMENT,
                new TerraceDrainage.BlockBase(ORIGIN, ORIGIN, (x, z) -> (float) base.height(x, z)));
            var selected = ActiveChannelSelection.select(state, flow, ORIGIN, ORIGIN, parameters.areaChannel, SolveControl.NONE);
            return ChannelNetwork.extract(state, flow, parameters, ORIGIN, ORIGIN, threads, null, false,
                false, true, selected, null, null, base, SolveControl.NONE);
        }

        River extract(int threads) {
            var network = network(threads);
            var arm = network.streams.stream().filter(s -> s.endNode == PIN).findFirst().orElseThrow();
            assertTrue(arm.receivingStream >= 0);
            return new River(network, arm);
        }

        StoredForm pack(ChannelNetwork network) {
            var read = state.epochRead;
            var header = new StoredForm.Header(StoredForm.VERSION, ORIGIN, ORIGIN, SPACING, GRID.width, GRID.height,
                state.seaLevel, read);
            float[] elevation = state.finalElevation(), dz = new float[GRID.size];
            byte[] flags = new byte[GRID.size], kind = new byte[GRID.size];
            Arrays.fill(kind, HydrologyInput.LAND);
            Arrays.fill(flags, (byte) StoredForm.OWNED);
            for (int q = 0; q < GRID.size; q++) {
                dz[q] = elevation[q] - state.z0[q];
                if ((state.flags[q] & NodeFlags.FLOODPLAIN) != 0) flags[q] |= StoredForm.FLOODPLAIN;
                if (network.nodeOrder[q] != 0) flags[q] |= StoredForm.CHANNEL;
            }
            short[] lakeIndices = new short[GRID.size];
            for (int q = 0; q < GRID.size; q++) {
                if (state.lakeId.get(q) < 0) continue;
                flags[q] |= StoredForm.LAKE;
                lakeIndices[q] = (short) (state.lakeId.get(q) + 1);
            }
            var tiles = StoredForm.buildTiles(header, dz, elevation, flags, lakeIndices, new byte[GRID.size]);
            var form = new StoredForm(header, tiles, ChannelVectors.build(network, state, read, ORIGIN, ORIGIN));
            var input = new HydrologyInput(ORIGIN, ORIGIN, SPACING, GRID.width, GRID.height, state.seaLevel, state.z0,
                kind, owned, state.kRock, state.rain, ErosionParameters.builder().build(), parameters, read, SolveControl.NONE);
            return form.withLandformFacts(ValleyPointAssembly.compile(input, state, flow, network, form, SolveControl.NONE));
        }
    }

    @Test
    void aCommittedSpillFlatCanShareOnlyItsOwnBasinsWaterLayer() {
        var valley = new Valley(1, BANK);
        var st = valley.state;
        int a = node(2, 0), b = node(1, 0), lakeNode = node(2, 1);
        int lake = st.addLake(144.4542f, -1);
        st.lakeId.set(lakeNode, lake);
        st.flags[lakeNode] = NodeFlags.LAKE;
        st.flags[a] |= NodeFlags.FILLED;
        st.flags[b] |= NodeFlags.FILLED;
        double pin = 144.44300842285156;
        assertTrue(ChannelNetwork.sharedSpillLayer(st, a, b, lakeNode, pin, pin, pin, BLOCKS));
        assertFalse(ChannelNetwork.sharedSpillLayer(st, a, b, lakeNode, pin + 0.01, pin, pin, BLOCKS));
        assertFalse(ChannelNetwork.sharedSpillLayer(st, a, b, lakeNode, pin, pin, pin, null));
        st.lakeLevel[lake] = 145;
        assertFalse(ChannelNetwork.sharedSpillLayer(st, a, b, lakeNode, pin, pin, pin, BLOCKS));
        st.lakeLevel[lake] = 144.4542f;
        st.flags[a] &= ~NodeFlags.FILLED;
        assertFalse(ChannelNetwork.sharedSpillLayer(st, a, b, lakeNode, pin, pin, pin, BLOCKS));
        st.flags[a] |= NodeFlags.FILLED;
        st.lakeId.set(a, lake);
        assertFalse(ChannelNetwork.sharedSpillLayer(st, a, b, lakeNode, pin, pin, pin, BLOCKS));
        st.lakeId.set(a, -1);
        int[] basins = new int[GRID.size];
        basins[lakeNode] = 1;
        st.epochWriteMask.finish(basins);
        assertFalse(ChannelNetwork.sharedSpillLayer(st, a, b, lakeNode, pin, pin, pin, BLOCKS));
    }
}
