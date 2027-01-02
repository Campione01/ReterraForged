package raccoonman.reterraforged.world.worldgen.hydrology.v2;

import java.util.Arrays;
import java.util.BitSet;
import java.util.List;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;
import static raccoonman.reterraforged.world.worldgen.hydrology.v2.MouthPlanTest.*;

/** A wide river that stops on dry blocks before the sea. It ends at x = 24, its cap at x = 37, the open sea begins at x = 84. */
class MouthWaterTest {
    private static final int WIDTH = 26, COAST = 84;

    @FunctionalInterface
    private interface Ground { double aboveSea(int x, int z); }

    private record Written(HydrologyInput in, StoredForm form, DeltaColumns columns, float taper) {
        /** Finished ground above the sea in whole blocks of every column in the square, NaN where water stands. */
        double[][] read(int from, int to, int side) { return read(from, to, side, false); }

        /** The bed under the water, not rounded, NaN where the ground is dry. */
        double[][] bed(int from, int to, int side) { return read(from, to, side, true); }

        private double[][] read(int from, int to, int side, boolean wet) {
            double[][] ground = new double[to - from + 1][2 * side + 1];
            try (var reader = FluvialReader.forVerification(form.withDeltas(columns, form.tiles))) {
                var sample = new BlockSample();
                for (int x = from; x <= to; x++) for (int z = -side; z <= side; z++) {
                    reader.sampleForPlacement(x, z, in.blockBase.source().height(x, z), sample);
                    ground[x - from][z + side] = Double.isFinite(sample.water) != wet ? Double.NaN : (wet ? sample.height : Math.floor(sample.height)) - SEA;
                }
            }
            return ground;
        }

        int kind(int x, int z) { return columns == null ? 0 : DeltaColumns.kind(columns.at(x, z)); }

        boolean wet(int x, int z) {
            int kind = kind(x, z);
            return (kind == DeltaColumns.ARM || kind == DeltaColumns.OPEN) && DeltaColumns.aboveSea(columns.at(x, z)) < 0;
        }

        int arms() {
            int count = 0;
            if (columns != null) for (short code : columns.columns()) if (DeltaColumns.kind(code) == DeltaColumns.ARM) count++;
            return count;
        }
    }

    /** The mouths of a new landmass as RiverDeltas writes them. */
    private static Written write(int latticeCoast, double depth, Ground ground) { return write(WIDTH, latticeCoast, depth, ground); }

    private static Written write(int width, int latticeCoast, double depth, Ground ground) { return write(width, latticeCoast, depth, depth, depth, ground); }

    /** With a riffle that turns into a pool in the last two rows before the end, both as depths. */
    private static Written write(int width, int latticeCoast, double depth, double riffle, double pool, Ground ground) {
        return write(width, latticeCoast, depth, riffle, pool, ground, (in, survey, reader, columns) -> {});
    }

    /** What a test asks of the writer while its reader is still open. */
    @FunctionalInterface
    private interface Look { void at(HydrologyInput in, MouthSurvey survey, FluvialReader reader, DeltaColumns.Builder columns); }

    private static Written write(int width, int latticeCoast, double depth, double riffle, double pool, Ground ground, Look look) {
        var site = shoreAt(latticeCoast, SEA, 3, SEA, true, new Profile(width, 0, 0, 6, 0));
        var form = site.form().withRiverTable(RiverTable.neutral(site.form().vectors, 1));
        form.header.read.softWaters = true;
        Arrays.fill(form.vectors.depth, (float) depth);
        byte[] deepBy = form.vectors.table.deepBy;
        for (int i = 0; i < deepBy.length; i++) {
            deepBy[i] = (byte) Math.round(((i < deepBy.length - 2 ? riffle : pool) - depth) / RiverTable.FINE_BLOCKS);
        }
        var in = site.in().withBlockBase(new TerraceDrainage.BlockBase(FIRST, FIRST, (x, z) -> (float) (SEA + ground.aboveSea(x, z))));
        var columns = new DeltaColumns.Builder();
        var mouths = new DeltaMouths(in, form);
        var kept = new Q4PlacementGate.RillIndex(List.of());
        var survey = new MouthSurvey(in, mouths);
        var account = new RiverDeltas.Account() {
            @Override public boolean takeIfFree(long bytes) { return true; }
            @Override public void take(long bytes) {}
        };
        try (var reader = FluvialReader.forVerification(form); var workers = new RowParallel(1)) {
            MouthPlan.lay(in, form, reader, site.rivers(), columns, mouths, kept, new BitSet(), workers, bytes -> {}, survey);
            MouthFloor.finish(in, survey.ends(reader), columns, mouths, kept, account);
            survey.terminals(reader, columns, kept, account);
            look.at(in, survey, reader, columns);
        }
        // With the deposits and runouts, as the land is read.
        var published = survey.publish(form);
        float[] tapers = published.vectors.tapers;
        return new Written(in, published, columns.build(), tapers == null ? 0 : tapers[0]);
    }

    private static double beach(int x) { return x >= COAST ? -6 : 1.5; }

    private static double ridge(int x) { return x >= 56 && x <= 72 ? 6 : beach(x); }

    private static void reachesTheSea(Written mouth) {
        for (int x = 38; x < COAST; x++) {
            int widest = 0, wet = 0;
            for (int z = -48; z <= 48; z++) {
                wet = mouth.wet(x, z) ? wet + 1 : 0;
                widest = Math.max(widest, wet);
            }
            assertTrue(widest >= WIDTH / 3.0, "width " + widest + " at " + x);
        }
        assertEquals(0, mouth.taper);
    }

    @Test void aGapTooNarrowForTheFlareCarriesTheRiversOwnCut() {
        // Fifteen blocks between two high ridges. The flared core needs seventeen, the river's own eleven.
        reachesTheSea(write(COAST, 4, (x, z) -> Math.abs(z) <= 7 ? beach(x) : ridge(x)));
    }

    @Test void aDeepRiverBreaksThroughABeachRidgeThatHoldsAShallowOne() {
        reachesTheSea(write(COAST, 12, (x, z) -> ridge(x)));
        var held = write(COAST, 4, (x, z) -> ridge(x));
        assertEquals(0, held.arms());
        assertTrue(held.taper > 24, "taper " + held.taper);
    }

    @Test void aRidgeBeyondTwoWidthsHoldsTheDeepRiverToo() {
        // The end lies at x = 24, two widths of 26 end at 76. The same ridge farther in is broken through.
        assertTrue(write(COAST, 12, (x, z) -> x < COAST && x >= 66 && x <= 72 ? 6 : beach(x)).arms() > 0);
        var held = write(COAST, 12, (x, z) -> x < COAST && x >= 77 ? 6 : beach(x));
        assertEquals(0, held.arms());
        assertTrue(held.taper > 24, "taper " + held.taper);
    }

    @Test void theRoundHeadFillsUpWhereTheCutLeavesItAtTheFlank() {
        // Forty-four blocks wide, high ground straight ahead. The one gap to the sea lies in the south, a puddle beside the slack corner.
        var mouth = write(44, 100, 12, (x, z) -> x >= 100 ? -6 : x >= 54 && (z < 14 || z > 40) ? 20
            : x >= 42 && x <= 44 && z >= -13 && z <= -11 ? -1 : 1.5);
        assertTrue(mouth.wet(70, 27));
        var ground = mouth.read(0, 60, 40);
        int north = 0, water = 0;
        for (int x = 25; x <= 45; x++) {
            for (int z = -21; z <= 21; z++) {
                // One block inside the round end of the river. All of it was water.
                if (Math.hypot(x - 24, z) >= 21) continue;
                if (z < 0 && !Double.isNaN(ground[x][z + 40])) north++;
                if (z >= 0 && Double.isNaN(ground[x][z + 40])) water++;
            }
        }
        // A quarter of the disk has some 330 columns.
        assertTrue(north >= 110, "sand in the slack corner " + north);
        assertTrue(water >= 200, "water towards the cut " + water);
        for (int x = 42; x <= 44; x++) for (int z = -13; z <= -11; z++) assertFalse(Double.isNaN(ground[x][z + 40]), "puddle left at " + x + "/" + z);
    }

    @Test void theLastPoolDoesNotBeginSquareAcrossTheRiver() {
        // Two blocks deep up to x = 16, four and a half from x = 20 on. The end lies at x = 24.
        var bed = write(44, 100, 12, 2.2, 4.5, (x, z) -> x >= 100 ? -6 : 1.5).bed(0, 40, 24);
        int longest = 0, where = 0, shallow = 0, deep = 40;
        for (int x = 0; x < 40; x++) {
            int run = 0;
            double sum = 0;
            for (int z = 0; z <= 48; z++) {
                // Any step down of a block in one line across the river belongs to the edge, NaN ends it.
                run = Math.floor(bed[x + 1][z]) < Math.floor(bed[x][z]) ? run + 1 : 0;
                if (run > longest) {
                    longest = run;
                    where = x;
                }
                if (Math.abs(z - 24) <= 3) sum += bed[x][z];
            }
            // From a tenth to nine tenths of the way down.
            if (sum / 7 <= -4.27) deep = Math.min(deep, x);
            else if (sum / 7 >= -2.43 && deep == 40) shallow = x;
        }
        // Six blocks to each side of the axis only. The sides of the closed head are NOT covered: within twelve blocks one column of the
        // old bed that the fills leave alone still jumps by 0.95 (at 25/-10).
        for (int x = 0; x < 40; x++) for (int z = 18; z < 30; z++) {
            double along = Math.abs(bed[x + 1][z] - bed[x][z]), across = Math.abs(bed[x][z + 1] - bed[x][z]);
            // NaN beside dry ground is no jump.
            assertFalse(along > 0.9 || across > 0.9, "bed jumps by " + along + " and " + across + " at " + x + "/" + (z - 24));
        }
        assertTrue(longest <= 10, "edge of " + longest + " at " + where);
        assertTrue(deep - shallow >= 8, "from " + shallow + " to " + deep);
    }

    @Test void theBedRunsDownFromTheClosedHeadIntoTheCutWithoutAWall() {
        // The river of theRoundHeadFillsUpWhereTheCutLeavesItAtTheFlank, twelve blocks deep. The way out lies in the south.
        var mouth = write(44, 100, 12, (x, z) -> x >= 100 ? -6 : x >= 54 && (z < 14 || z > 40) ? 20 : 1.5);
        double[][] bed = mouth.bed(0, 104, 72), dry = mouth.read(0, 104, 72);
        int steps = 0, walls = 0;
        double most = 0;
        String place = "", wall = "";
        for (int x = 0; x < 104; x++) for (int z = 0; z < 144; z++) {
            for (int side = 0; side < 2; side++) {
                int i = x + 1 - side, j = z + side;
                // NaN for dry ground in the one and for water in the other makes each comparison false.
                double step = Math.abs(Math.floor(bed[i][j]) - Math.floor(bed[x][z]));
                if (step >= 3) steps++;
                if (step > most) {
                    most = step;
                    place = x + "/" + (z - 72);
                }
                // Only at the water of the cut. The high coast beside it falls into the sea as it did before.
                double high = mouth.wet(x, z - 72) ? dry[i][j] : mouth.wet(i, j - 72) ? dry[x][z] : 0;
                if (high >= 3) {
                    walls++;
                    wall = x + "/" + (z - 72);
                }
            }
        }
        assertEquals(0, steps, "steps of three and more under water, the largest " + most + " at " + place);
        assertEquals(0, walls, "dry faces of three and more at the water, the last at " + wall);
        // The way out stays open. Its bed shoals to 2.4 blocks on the way to the sea.
        for (int x = 47; x < 100; x++) {
            int wide = 0, wet = 0;
            double deepest = 0;
            for (int z = 0; z <= 144; z++) {
                wet = mouth.wet(x, z - 72) ? wet + 1 : 0;
                wide = Math.max(wide, wet);
                if (wet > 0) deepest = Math.max(deepest, -bed[x][z]);
            }
            assertTrue(wide >= 44 / 3 && deepest >= 2, "width " + wide + " and depth " + deepest + " at " + x);
        }
    }

    /** The river runs out into every cut that carries it on, not only into its own way through a ridge. */
    @Test void theBedOfAFlaredCutStandsBesideTheRiverWithoutAWall() {
        var mouth = write(COAST, 8, (x, z) -> beach(x));
        assertTrue(Float.intBitsToFloat(mouth.form.vectors.mouthFans()[MouthFans.RUNOUT]) > 0);
        noWallUnderWater(mouth, COAST + 4);
    }

    /** The line of a river runs on for twenty-eight blocks over a sea floor far below its bed. Nothing stands on that floor at its end. */
    @Test void noMoundStandsInTheSeaWhereTheLineOfARiverEnds() {
        for (int width : new int[]{8, 14}) {
            double[][] bed = write(width, -4, 4, (x, z) -> x >= -4 ? -8 : 1.5).bed(12, 48, 24);
            for (int x = 12; x <= 48; x++) for (int z = -24; z <= 24; z++) {
                assertEquals(-8, bed[x - 12][z + 24], .5, "a river of " + width + ", " + x + "/" + z);
            }
        }
    }

    private static void noWallUnderWater(Written mouth, int to) {
        double[][] bed = mouth.bed(0, to, 72);
        int steps = 0;
        double most = 0;
        String place = "";
        for (int x = 0; x < to; x++) for (int z = 0; z < 144; z++) {
            for (int side = 0; side < 2; side++) {
                double step = Math.abs(Math.floor(bed[x + 1 - side][z + side]) - Math.floor(bed[x][z]));
                if (step >= 3) steps++;
                if (step > most) {
                    most = step;
                    place = x + "/" + (z - 72);
                }
            }
        }
        assertEquals(0, steps, "steps of three and more under water, the largest " + most + " at " + place);
    }

    @Test void theLandThatACutReadsAgainSharesTheTablesOfTheRivers() {
        int[] wet = {0};
        write(44, 100, 12, 2.2, 4.5, (x, z) -> x >= 100 ? -6 : 1.5, (in, survey, reader, columns) -> {
            var again = survey.asRead(reader, columns);
            assertTrue(again.sharesDerivedWith(reader));
            // The same columns and deposits over tables of their own.
            var own = FluvialReader.fromStored(reader.h, reader.tiles, again.v, reader.adaptiveFacts);
            assertFalse(own.sharesDerivedWith(reader));
            var expected = new BlockSample();
            var actual = new BlockSample();
            for (int x = -60; x <= 120; x++) for (int z = -72; z <= 72; z++) {
                double base = in.blockBase.source().height(x, z);
                own.sampleForPlacement(x, z, base, expected);
                again.sampleForPlacement(x, z, base, actual);
                assertEquals(expected.height, actual.height, 0, x + "/" + z);
                assertEquals(expected.water, actual.water, 0, x + "/" + z);
                assertEquals(expected.landform, actual.landform, x + "/" + z);
                if (again.v.deltas.at(x, z) != 0 && Double.isFinite(actual.water)) wet[0]++;
            }
        });
        assertTrue(wet[0] > 1000, "columns of the cut " + wet[0]);
    }

    @Test void aRidgeComesDownToTheNewWater() {
        // Six blocks high from x = 70 to 86.
        var ground = write(40, 100, 12, (x, z) -> x >= 100 ? -6 : x >= 70 && x <= 86 ? 6 : 1.5).read(0, 99, 40);
        int beside = 0;
        for (int x = 70; x <= 86; x++) {
            for (int z = 1; z < 80; z++) {
                if (Double.isNaN(ground[x][z]) || !Double.isNaN(ground[x][z - 1]) && !Double.isNaN(ground[x][z + 1])) continue;
                assertTrue(ground[x][z] <= 1, "wall of " + ground[x][z] + " at " + x + "/" + (z - 40));
                beside++;
            }
        }
        assertTrue(beside > 0);
    }

    @Test void aCliffStopsTheDeepRiverToo() {
        var held = write(COAST, 12, (x, z) -> 3 * ridge(x));
        assertEquals(0, held.arms());
        assertTrue(held.taper > 24, "taper " + held.taper);
    }

    @Test void aPuddleAtTheTipGetsNoFunnelAndDoesNotHoldTheRiverOpen() {
        var puddle = write(COAST, 4, (x, z) -> x >= 37 && x <= 46 && Math.abs(z) <= 4 ? -2 : ridge(x));
        assertEquals(0, puddle.arms());
        assertTrue(puddle.taper > 24, "taper " + puddle.taper);
    }

    @Test void aLagoonAsWideAsTheRiverStillReceivesIt() {
        var lagoon = write(COAST, 4, (x, z) -> x >= 37 && x <= 68 && Math.abs(z) <= 14 ? -2 : ridge(x));
        assertEquals(0, lagoon.taper);
        assertTrue(lagoon.arms() > 0);
        for (int z = -14; z <= 14; z++) assertFalse(lagoon.wet(76, z));
    }

    /** A second river from north to south past the end of the first, its axis at x = 54. */
    private static boolean receivedBy(int width, int receiver) {
        var site = shoreAt(400, SEA, 3, SEA, true, new Profile(WIDTH, 0, 0, 6, 0), new Profile(width, 0, 0, 6, 0));
        var v = site.form().vectors;
        int[] starts = new int[v.cellsX * v.cellsZ + 1], segments = new int[2 * (starts.length - 1)];
        Arrays.setAll(starts, i -> 2 * i);
        Arrays.setAll(segments, i -> 2 * (i % 2));
        var vectors = ChannelVectors.of(v.start, new float[]{-144, 24, 54, 54}, new float[]{0, 0, -160, 160}, v.water, v.depth, v.width, v.order,
            new int[]{-1, receiver}, v.end, new float[0], new int[0], v.indexOriginX, v.indexOriginZ, v.cellsX, v.cellsZ, starts, segments);
        var form = new StoredForm(site.form().header, site.form().tiles, vectors);
        var in = site.in().withBlockBase(new TerraceDrainage.BlockBase(FIRST, FIRST, (x, z) -> (float) (SEA + 1.5)));
        try (var reader = FluvialReader.forVerification(form)) {
            return new MouthWater(in, reader, new DeltaColumns.Builder(), 0, WIDTH, null).receivesRiver();
        }
    }

    @Test void theWideMouthOfAnotherRiverReceivesItButNeitherABrookNorItsOwnTributary() {
        assertTrue(receivedBy(40, -1));
        assertFalse(receivedBy(5, -1));
        assertFalse(receivedBy(40, 0));
    }

    @Test void aSeaThatOnlyTheLatticeSeesStillNeedsItsCut() {
        var site = shoreAt(40, SEA, 3, SEA, true, new Profile(WIDTH, 0, 0, 6, 0));
        assertTrue(MouthReach.open(site.in(), DeltaMouths.openSea(site.in().nodeKind, SIDE, SIDE), 24, 0, WIDTH * site.in().network.mouthFlare));
        reachesTheSea(write(40, 4, (x, z) -> beach(x)));
    }
}
