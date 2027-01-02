package raccoonman.reterraforged.world.worldgen.hydrology.v2;

import java.util.Arrays;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;
import static raccoonman.reterraforged.world.worldgen.hydrology.v2.StoredForm.*;

class BankSectionReadTest {
    private static Tile tile(int missing) {
        int n = EDGE * EDGE;
        byte[] flags = new byte[n], support = new byte[n];
        Arrays.fill(flags, (byte) OWNED);
        Arrays.fill(support, (byte) WRITE_SUPPORT);
        if (missing >= 0) support[missing] = 0;
        return new Tile(0, 0, new short[n], null, flags, null, null, null, support);
    }

    private static FluvialReader reader(ReadParameters rp) {
        var h = new Header(VERSION, -64, -64, 8, 16, 16, 63, rp);
        int[] offsets = new int[17], pairs = new int[32];
        Arrays.setAll(offsets, i -> 2 * i);
        Arrays.setAll(pairs, i -> i % 2 * 2);
        var vectors = ChannelVectors.of(new int[]{0, 2, 4}, new float[]{-48, 16, -48, 16},
            new float[]{-21, -21, -22, -22}, new float[]{145, 145, 99, 99}, new float[]{3, 3, 3, 3},
            new float[]{12, 12, 12, 12}, new int[]{1, 1}, new int[]{-1, -1},
            new byte[]{ChannelVectors.END_OCEAN, ChannelVectors.END_OCEAN}, new float[0], new int[0],
            -64, -64, 4, 4, offsets, pairs);
        return new FluvialReader(new StoredForm(h, new Tile[]{tile(-1)}, vectors));
    }

    @Test
    void theNearestShallowSegmentCannotSwitchOffTheSecondStrip() {
        var rp = new ReadParameters();
        rp.sideWallSlope = 1.5;
        var out = new BlockSample();
        for (double e : new double[]{15, 16, 17}) {
            DryBankCut.begin(out, 150);
            DryBankCut.include(out, rp, 0, 0.5, e - 1, 150, 146, 25);
            DryBankCut.include(out, rp, 2, 0.5, e, 150, 100, 25);
            assertEquals(2, out.highSegment);
            assertEquals(DryBankCut.upper(150, 100, e, 25, 1.5), out.highBound);
        }
    }

    @Test
    void adjacentCellsShareTheDeepStripAcrossTheOldCutoff() {
        assertEquals(DryBankCut.SECTION, DryBankCut.MODE);
        var rp = new ReadParameters();
        rp.c4Hydraulics = rp.confinedTerrainWrites = true;
        rp.sideWallSlope = 1.5;
        rp.cliffSlope = 4;
        try (var reader = reader(rp)) {
            var out = new BlockSample();
            // Across both a 32-block index boundary and the old 16-block gate.
            // The closer high segment is present on both sides but cannot supply the cut.
            for (int z : new int[]{-1, 0, 1, 0, -1, 8, 9}) {
                reader.sample(-1, z, 150, out);
                assertTrue(out.owned && Double.isNaN(out.water));
                assertEquals(z == 9 ? -1 : 2, out.highSegment, "upper owner at " + z);
                double high = DryBankCut.upper(150, 100, z + 16, 25, 1.5);
                assertEquals(Double.doubleToRawLongBits(150 - high), Double.doubleToRawLongBits(out.sideCut));
                assertEquals(150 - (150 - high), out.height);
            }
            reader.sampleForPlacement(-1, 0, 150, out);
            assertEquals(2, out.highSegment);
            assertTrue(out.sideCut > 10);
        }
    }

    @Test
    void segmentsBeyondTheFirstAreLeftOutOnlyWhereTheyChangeNothing() {
        var rp = new ReadParameters();
        var random = new java.util.Random(26);
        var all = new BlockSample();
        var some = new BlockSample();
        var beyond = new DryBankCut.Beyond();
        int left = 0, seen = 0;
        for (int trial = 0; trial < 20_000; trial++) {
            int n = 2 + random.nextInt(9), first = random.nextInt(n);
            double surface = 60 + random.nextDouble() * (trial % 3 == 0 ? 90 : 25), widest = 0;
            double[] edge = new double[n], top = new double[n], cap = new double[n];
            for (int q = 0; q < n; q++) {
                // Neighbours of one river often share a vertex, which is a tie of everything.
                boolean same = q > 0 && random.nextInt(4) == 0;
                edge[q] = same ? edge[q - 1] : random.nextDouble() * 28;
                top[q] = same ? top[q - 1] : 60 + random.nextDouble() * 12;
                cap[q] = same ? cap[q - 1] : 19 + random.nextDouble() * 8;
                widest = Math.max(widest, cap[q]);
            }
            DryBankCut.begin(all, surface);
            for (int q = 0; q < n; q++) if (edge[q] < cap[q]) DryBankCut.include(all, rp, q, 0, edge[q], surface, top[q], cap[q]);
            DryBankCut.begin(some, surface);
            if (edge[first] < cap[first]) DryBankCut.include(some, rp, first, 0, edge[first], surface, top[first], cap[first]);
            beyond.start(some, rp, edge[first], widest);
            for (int q = 0; q < n; q++) {
                if (q == first) continue;
                double least = edge[q] - 1e-6 - random.nextInt(3) * random.nextDouble();
                if (beyond.unchanged(some, rp, surface, least, top[q] - random.nextDouble(), top[q] + random.nextDouble())) {
                    left++;
                    continue;
                }
                seen++;
                if (edge[q] < cap[q]) DryBankCut.include(some, rp, q, 0, edge[q], surface, top[q], cap[q]);
            }
            String at = "trial " + trial;
            assertEquals(all.sideMost, some.sideMost, at);
            assertEquals(all.highBound, some.highBound, at);
            assertEquals(all.highSegment < 0, some.highSegment < 0, at);
            // Where nothing is cut, no result asks which segment came first.
            if (all.highBound < surface) assertEquals(all.highSegment, some.highSegment, at);
            assertEquals(all.lowBound, some.lowBound, at);
            if (all.highSegment >= 0) assertEquals(all.lowSegment, some.lowSegment, at);
        }
        assertTrue(left > 20_000 && seen > 20_000, left + " left out, " + seen + " seen");
    }

    /** A winding river of short links with a cascade, and a narrow one beside it that runs lower. */
    private static FluvialReader windingRivers(ReadParameters rp, float level, boolean uneven) {
        int n = 44, small = 12;
        float[] x = new float[n + small], z = new float[n + small], water = new float[n + small], depth = new float[n + small];
        float[] width = new float[n + small];
        for (int q = 0; q < n; q++) {
            x[q] = -60 + 2.75f * q;
            z[q] = (float) (14 * Math.sin(q * 0.35));
            water[q] = level - 0.15f * q - (q > 20 ? 12 : 0);
            width[q] = 6 + 0.1f * q;
        }
        for (int i = 0; i < small; i++) {
            x[n + i] = -58 + 10 * i;
            z[n + i] = 26 + i % 2;
            water[n + i] = level - 9;
            width[n + i] = 1.5f;
        }
        Arrays.fill(depth, 2);
        int cells = 16, segments = n + small - 2;
        int[] offsets = new int[cells + 1], pairs = new int[cells * segments];
        Arrays.setAll(offsets, i -> segments * i);
        Arrays.setAll(pairs, i -> i % segments < n - 1 ? i % segments : i % segments + 1);
        var vectors = ChannelVectors.of(new int[]{0, n, n + small}, x, z, water, depth, width, new int[]{2, 1}, new int[]{-1, -1},
            new byte[]{ChannelVectors.END_OCEAN, ChannelVectors.END_OCEAN}, new float[0], new int[0], -64, -64, 4, 4, offsets, pairs);
        var form = new StoredForm(new Header(VERSION, -64, -64, 8, 16, 16, 63, rp), new Tile[]{tile(-1)}, vectors);
        if (uneven) {
            form = form.withRiverTable(RiverSectionTest.uneven(vectors));
            // Attaching the table marks a copy of the read parameters with the current defaults.
            form.header.read.softWaters = rp.softWaters;
        }
        return new FluvialReader(form);
    }

    /** A river along z = -10 that falls from 126 to 94 blocks at x = 0, and another one beside it, along {@code higherZ} at 138. */
    private static FluvialReader besideAFall(boolean held, float width, float higherZ) {
        return twoRivers(held, width, 94, higherZ, 138);
    }

    /** A river along z = -10 at 126 blocks, from x = 6 on at {@code below}, and another one along {@code otherZ}. */
    private static FluvialReader twoRivers(boolean held, float width, float below, float otherZ, float other) {
        var rp = new ReadParameters();
        rp.c4Hydraulics = rp.confinedTerrainWrites = true;
        rp.heldBetweenRivers = held;
        int cells = 16, segments = 4;
        int[] offsets = new int[cells + 1], pairs = new int[cells * segments];
        Arrays.setAll(offsets, i -> segments * i);
        Arrays.setAll(pairs, i -> i % segments < 3 ? i % segments : 4);
        var vectors = ChannelVectors.of(new int[]{0, 4, 6}, new float[]{-60, 0, 6, 60, -60, 60},
            new float[]{-10, -10, -10, -10, otherZ, otherZ}, new float[]{126, 126, below, below, other, other},
            new float[]{2, 2, 2, 2, 2, 2}, new float[]{width, width, width, width, 4, 4}, new int[]{1, 1},
            new int[]{-1, -1}, new byte[]{ChannelVectors.END_OCEAN, ChannelVectors.END_OCEAN}, new float[0], new int[0], -64, -64, 4, 4,
            offsets, pairs);
        return new FluvialReader(new StoredForm(new Header(VERSION, -64, -64, 8, 16, 16, 63, rp), new Tile[]{tile(-1)}, vectors));
    }

    @Test
    void theBanksOfTwoRiversHoldTheGroundBesideAFall() {
        try (var free = besideAFall(false, 8, 6); var held = besideAFall(true, 8, 6)) {
            var before = new BlockSample();
            var after = new BlockSample();
            double lowest = Double.POSITIVE_INFINITY;
            for (int z = -40; z <= 40; z++) for (int x = -40; x <= 40; x++) {
                free.sample(x, z, 145, before);
                held.sample(x, z, 145, after);
                String at = x + ", " + z;
                assertEquals(before.water, after.water, at);
                assertTrue(after.height >= before.height, at);
                // From here on the water of the lower river itself leans towards the fall.
                if (z < -10 || z > 6 || x > -6 || !Double.isNaN(after.water)) continue;
                lowest = Math.min(lowest, before.height);
                assertTrue(after.height > 126 - 4, at + ": " + after.height);
            }
            assertTrue(lowest < 126 - 8, "the fall has cut nothing: " + lowest);
        }
    }

    @Test
    void theGroundBesideAFallFollowsTheRiver() {
        try (var free = besideAFall(false, 8, 55); var held = besideAFall(true, 8, 55)) {
            var before = new BlockSample();
            var after = new BlockSample();
            double dam = 0, left = 0;
            for (int side = -1; side <= 1; side += 2) for (int x = -40; x <= -3; x++) for (int behind = 7; behind <= 9; behind++) {
                free.sample(x, -10 + side * behind, 145, before);
                held.sample(x, -10 + side * behind, 145, after);
                assertTrue(Double.isNaN(after.water));
                dam = Math.max(dam, 127 - before.height);
                left = Math.max(left, 127 - after.height);
                // The water below the fall reaches no farther.
                if (x < -20) assertEquals(before.height, after.height, x + ", " + behind);
            }
            double last = Double.NaN;
            for (int x = -20; x <= 26; x++) {
                held.sample(x, 0, 145, after);
                assertFalse(Math.abs(last - after.height) > 3, "a wall beside the fall at " + x + ": " + last + " to " + after.height);
                last = after.height;
            }
            assertTrue(dam > 8, "the fall has cut nothing: " + dam);
            assertTrue(left < 4, "the upper river stands on a dam: " + left);
        }
    }

    @Test
    void theGroundBetweenAHighAndALowWaterFallsEvenly() {
        try (var held = twoRivers(true, 4, 126, 6, 94)) {
            var out = new BlockSample();
            // From the bank of the upper water at z = -8 to that of the lower one at z = 4 it falls 32 blocks, 2.7 on each.
            double last = 127;
            for (int z = -8; z <= 4; z++) {
                held.sample(0, z, 145, out);
                assertTrue(Double.isNaN(out.water));
                assertTrue(out.height <= last && out.height > last - 4.5, z + ": " + last + " to " + out.height);
                last = out.height;
            }
            assertEquals(95, last);
        }
    }

    @Test
    void aHigherRiverBehindABankMakesNoLedge() {
        try (var free = besideAFall(false, 3, -1); var held = besideAFall(true, 3, -1)) {
            var before = new BlockSample();
            var after = new BlockSample();
            int kept = 0;
            for (int z = -40; z <= -10; z++) for (int x = -40; x <= 40; x++) {
                free.sample(x, z, 145, before);
                held.sample(x, z, 145, after);
                // Below the reach of the fall itself.
                if (x > 26) assertEquals(before.height, after.height, 2, x + ", " + z);
                else if (after.height > before.height + 2) kept++;
            }
            assertTrue(kept > 10, "nothing held beside the fall: " + kept);
        }
    }

    @Test
    void aBankWeighsTheSameHoweverItIsDivided() {
        for (double beside : new double[]{1, 6, 15}) for (double along : new double[]{-9, 0, 4, 10, 25}) {
            double whole = DryBankCut.nearness(beside, along, 10), sum = 0;
            int steps = 10_000;
            for (int i = 0; i < steps; i++) {
                double s = 10 * (i + 0.5) / steps - along;
                sum += 10.0 / steps / (beside * beside + s * s);
            }
            assertEquals(sum, whole, 1e-6 * sum, beside + ", " + along);
            assertEquals(whole, DryBankCut.nearness(beside, along, 3) + DryBankCut.nearness(beside, along - 3, 7), 1e-12);
        }
    }

    @Test
    void anyOrderAndAnyReaderGivesTheSectionOfAllSegments() {
        sectionOfAllSegments(false, false);
        sectionOfAllSegments(true, false);
    }

    @Test
    void banksOfDifferentHeightLeaveNoSegmentOut() {
        sectionOfAllSegments(false, true);
        sectionOfAllSegments(true, true);
        sectionOfAllSegments(false, true, true);
        sectionOfAllSegments(true, true, true);
    }

    private static void sectionOfAllSegments(boolean held, boolean uneven) {
        sectionOfAllSegments(held, uneven, false);
    }

    private static void sectionOfAllSegments(boolean held, boolean uneven, boolean softWaters) {
        var rp = new ReadParameters();
        rp.c4Hydraulics = rp.confinedTerrainWrites = true;
        rp.heldBetweenRivers = held;
        rp.softWaters = softWaters;
        try (var high = windingRivers(rp, 120, uneven); var low = windingRivers(rp, 100, uneven)) {
            var out = new BlockSample();
            var all = new BlockSample();
            int wet = 0, cut = 0, kept = 0;
            for (int i = 0; i < 96 * 96; i++) {
                // A step without a common divisor visits every block once, far from the last one.
                int at = i * 2_003 % (96 * 96), x = at % 96 - 48, z = at / 96 - 48;
                var reader = i % 3 == 0 ? low : high;
                double surface = 96 + 0.45 * Math.abs(z) + (x & 7);
                reader.sample(x, z, surface, out);
                var v = reader.vectors();
                double nearestWater = 1, nearestEdge = rp.waterSearch, tops = 0, weights = 0;
                DryBankCut.begin(all, surface);
                for (int q = 0; q + 1 < v.x.length; q++) {
                    if (q + 1 == v.start[1]) continue;
                    double t = ChannelBanks.parameterOn(v, q, x, z), w = v.width[q] + t * (v.width[q + 1] - v.width[q]);
                    double dx = v.x[q] + t * ((double) v.x[q + 1] - v.x[q]) - x, dz = v.z[q] + t * ((double) v.z[q + 1] - v.z[q]) - z;
                    double distance = Math.sqrt(dx * dx + dz * dz), half = Math.max(0.5 * w, rp.minHalfWidth), edge = distance - half;
                    double cap = rp.sideReach + Math.max(rp.bankBlendWidths * w, rp.minBankBlocks);
                    nearestWater = Math.min(nearestWater, distance / half);
                    double top = RiverSection.bankTop(reader, q, t, x, z, reader.sectionLevel(q, t), surface);
                    nearestEdge = Math.min(nearestEdge, edge);
                    if (edge >= cap) continue;
                    DryBankCut.include(all, rp, q, t, edge, surface, top, cap);
                    double length = Math.hypot((double) v.x[q + 1] - v.x[q], (double) v.z[q + 1] - v.z[q]);
                    double fromX = x - (double) v.x[q], fromZ = z - (double) v.z[q];
                    double ex = (v.x[q + 1] - (double) v.x[q]) / length, ez = (v.z[q + 1] - (double) v.z[q]) / length;
                    double beside = Math.abs(fromX * ez - fromZ * ex) - half, along = fromX * ex + fromZ * ez;
                    double parts = reader.sectionLevel(q, 0) - reader.sectionLevel(q, 1) > 1 ? Math.ceil(length) : 1, part = length / parts;
                    for (double start = 0; start < length - 1e-9; start += part) {
                        double weight = DryBankCut.nearness(beside, along - start, part) * (1 - edge * edge / (cap * cap));
                        double foot = Math.min(1, Math.max(start, Math.min(start + part, along)) / length);
                        tops += weight * RiverSection.bankTop(reader, q, foot, x, z, reader.sectionLevel(q, foot), surface);
                        weights += weight;
                    }
                }
                String place = "block " + x + ", " + z + ", held=" + held + ", softWaters=" + softWaters;
                boolean channel = nearestWater < 1;
                assertEquals(channel, out.landform == BlockSample.CHANNEL, place);
                if (channel) {
                    wet++;
                    continue;
                }
                assertEquals(nearestEdge, out.distanceToWater, place);
                assertEquals(all.highBound, out.highBound, place);
                double banks = tops / weights + 0.7 * nearestEdge;
                double least = Math.max(all.lowBound, Math.min(all.highBound, surface - all.sideMost));
                // Nothing holds ground that is not cut.
                if (held && all.highSegment >= 0 && least < surface && banks > least + 1e-9) {
                    kept++;
                    assertEquals(banks, out.lowBound, 1e-9, place);
                    continue;
                }
                assertEquals(all.lowBound, out.lowBound, place);
                if (all.highBound < surface) {
                    cut++;
                    assertEquals(all.highSegment, out.highSegment, place);
                    assertEquals(all.lowSegment, out.lowSegment, place);
                }
            }
            assertTrue(wet > 1_000 && cut > 1_000 && (kept > 30) == held, wet + " wet, " + cut + " cut, " + kept + " kept");
        }
    }

    @Test
    void supportCertificateRespectsTheFiniteCapAndBothAprons() {
        var out = new BlockSample();
        var complete = tile(-1);
        for (int z : new int[]{APRON_LO, EDGE - 3}) for (int x : new int[]{APRON_LO, EDGE - 3}) {
            int i = z * EDGE + x;
            int offset = (z == APRON_LO ? -2 : 2) * EDGE + (x == APRON_LO ? -2 : 2);
            var partial = tile(i + offset);
            for (var tile : new Tile[]{complete, partial, partial, complete}) {
                for (double f : new double[]{-0.5, 0, 0.375}) {
                    double direct = DryBankCut.supported(80, tile, i, f, -f, 8);
                    assertEquals(direct, DryBankCut.supported(out, 80, tile, i, f, -f, 8));
                    assertEquals(tile == complete, out.completeSupport);
                    double dx = Math.abs((x == APRON_LO ? -2 : 2) - f);
                    double dz = Math.abs((z == APRON_LO ? -2 : 2) + f);
                    double distance = (Math.max(dx, dz) - 0.5) * 8;
                    assertEquals(tile == complete ? 46.5 : 3 * (distance - 0.5), direct);
                }
            }
        }
    }

    @Test
    void aWaterSealCanStillChangeWhichConstraintBinds() {
        var rp = new ReadParameters();
        rp.sideWallSlope = 1.5;
        rp.cliffSlope = 4;
        var out = new BlockSample();
        double[] y = new double[2];
        for (int i = 0; i < 2; i++) {
            DryBankCut.begin(out, 150);
            DryBankCut.include(out, rp, 0, 0, 0.9 + i, 150, 100, 23);
            DryBankCut.include(out, rp, 2, 0, 2 + i, 150, 130, 16);
            assertEquals(0, out.highSegment);
            assertEquals(2, out.lowSegment);
            y[i] = Math.max(out.highBound, DryBankCut.lower(out, i == 0 ? 100 : Double.NEGATIVE_INFINITY));
        }
        assertEquals(102, y[0], 1e-10);
        assertEquals(130 - 192.0 / 13, y[1], 1e-10);
        assertTrue(y[1] - y[0] > 13);
    }

    @Test
    void higherReachUsesTheConfiguredReverseCliffSlope() {
        var rp = new ReadParameters();
        var out = new BlockSample();
        for (double slope : new double[]{4, 8}) {
            rp.cliffSlope = slope;
            DryBankCut.begin(out, 150);
            DryBankCut.include(out, rp, 0, 0, 2, 150, 100, 23);
            DryBankCut.include(out, rp, 2, 0, 3, 150, 130, 16);
            assertEquals(0, out.highSegment);
            assertEquals(2, out.lowSegment);
            double reverse = 130 - slope * 3 * 16 / 13;
            assertEquals(reverse, DryBankCut.lower(out, Double.NEGATIVE_INFINITY));
            assertEquals(slope == 4, reverse > out.highBound);
        }
    }

    @Test
    void aZeroRadiusIsLegalOnlyWhenSidesAreDisabled() {
        var rp = new ReadParameters();
        rp.sideRadius = 0;
        assertThrows(IllegalArgumentException.class, () -> reader(rp));
        rp.sideReach = 0;
        try (var reader = reader(rp)) {
            var out = new BlockSample();
            reader.sample(-1, 0, 150, out);
            assertTrue(Double.isFinite(out.height));
        }
    }

    @Test
    void aWaterContactFollowsItsOwnSurfaceAndVanishesAtTheOuterEdge() {
        var rp = new ReadParameters();
        var out = new BlockSample();
        DryBankCut.begin(out, 81);
        DryBankCut.include(out, rp, 0, 0, 0.25, 81, 63, 20);
        assertEquals(17.625, DryBankCut.toe(out, 81, 63));
        assertEquals(0, DryBankCut.toe(out, 81, 83));
        assertEquals(0, DryBankCut.contact(110, 63, 16, 16, 1.5));
        assertEquals(0.1875, DryBankCut.contact(110, 63, 15.5, 16, 1.5));
    }

    @Test
    void theShoreHasAnUphillAndAnOffshoreLimit() {
        assertEquals(8.25, DryBankCut.contact(179, 166, 0, 6, 1.5));
        assertEquals(0, DryBankCut.contact(165, 166, 0, 6, 1.5));
        assertEquals(0, DryBankCut.contact(192, 166, 6, 6, 1.5));
    }

    @Test
    void theOuterShoulderCannotDiscardTheCloserToe() {
        var rp = new ReadParameters();
        var out = new BlockSample();
        DryBankCut.begin(out, 120);
        DryBankCut.include(out, rp, 0, 0, 1, 120, 105, 20);
        DryBankCut.include(out, rp, 1, 0, 14, 120, 45, 25);
        assertEquals(1, out.highSegment);
        assertEquals(13.5, DryBankCut.toe(out, 120, 105));
    }

    @Test
    void aCompleteApronIsNotTheBoundaryOfTheValley() {
        var rp = new ReadParameters();
        rp.confinedTerrainWrites = true;
        var header = new Header(VERSION, 0, 0, 8, 256, 128, 63, rp);
        var complete = tile(-1);
        int e = (64 + APRON_LO) * EDGE + 126 + APRON_LO;
        var out = new BlockSample();
        DryBankCut.begin(out, 160);
        DryBankCut.include(out, rp, 0, 0, 0, 160, 100, 24);
        assertEquals(60, DryBankCut.section(out, rp, 160, 1, 100, complete, e, 0, 0, 8, header, (x,z) -> complete));
        // The first missing cell is across a tile seam, offset three. The
        // edge of its nearest-cell square is 2.5 mesh spacings from here.
        int adjacent = (64 + APRON_LO) * EDGE + 1 + APRON_LO;
        var boundary = tile(adjacent);
        assertEquals(58.5, DryBankCut.section(out, rp, 160, 1, 100, complete, e, 0, 0, 8, header, (x,z) -> boundary));
    }

    @Test
    void aMissingNodeExactlyOnTheApronEdgeStillBoundsTheCut() {
        var rp = new ReadParameters();
        rp.confinedTerrainWrites = true;
        var header = new Header(VERSION, 0, 0, 8, 256, 128, 63, rp);
        int e = (64 + APRON_LO) * EDGE + 64 + APRON_LO;
        var partial = tile(e + 2);
        var out = new BlockSample();
        DryBankCut.begin(out, 160);
        DryBankCut.include(out, rp, 0, 0, 0, 160, 100, 24);
        // Half a cell off the node, the missing square begins two spacings away.
        assertEquals(46.5, DryBankCut.section(out, rp, 160, 1, 100, partial, e, -0.5, 0, 8, header, (x, z) -> partial));
    }

    @Test
    void aHighWallCannotSupplyTheWholeFloodplainLift() {
        var rp = new ReadParameters();
        rp.c4Hydraulics = rp.confinedTerrainWrites = true;
        int n = EDGE * EDGE;
        byte[] flags = new byte[n], writes = new byte[n];
        short[] surface = new short[n], dz = new short[n];
        Arrays.fill(flags, (byte) OWNED);
        Arrays.fill(writes, (byte) WRITE_SUPPORT);
        Arrays.fill(surface, (short) (350 / Z_QUANTUM));
        Arrays.fill(dz, (short) (-8 / DZ_QUANTUM));
        for (int j = 0; j < EDGE; j++) {
            int row = j * EDGE + APRON_LO;
            flags[row + 8] |= FLOODPLAIN;
            surface[row + 9] = (short) (380 / Z_QUANTUM);
            flags[row + 3] |= FILLED;
            surface[row + 4] = (short) (380 / Z_QUANTUM);
        }
        var tile = new Tile(0, 0, dz, surface, flags, null, null, null, writes);
        var h = new Header(VERSION, -64, -64, 8, 16, 16, 63, rp);
        var vectors = ChannelVectors.of(new int[]{0}, new float[0], new float[0], new float[0],
            new float[0], new float[0], new int[0], new int[0], new byte[0], new float[0],
            new int[0], -64, -64, 4, 4, new int[17], new int[0]);
        try (var reader = new FluvialReader(new StoredForm(h, new Tile[]{tile}, vectors))) {
            var out = new BlockSample();
            // The floor owns 2/3 at 350. The complete stencil is at 355.
            reader.sample(0, 0, 358, out);
            assertEquals(350 + 5.0 / 3 - rp.floorHollowDepth, out.height, 1e-9);
            assertEquals(0, out.sideCut);
            assertTrue(Double.isNaN(out.water));
            double plane = 350 + 5.0 / 3;
            reader.sample(0, 0, 361, out);
            assertEquals(353 + (plane - 353) * (1 - rp.floorDetailKeep), out.height, 1e-9);
            reader.sample(0, 0, 368, out);
            assertEquals(360 + (plane - 360) * (1 - rp.floorDetailKeep), out.height, 1e-9,
                "a sill above the plane must use the same reference as its foot");
            reader.sample(-40, 0, 358, out);
            assertEquals(355 - rp.floorHollowDepth, out.height, 1e-9, "conditioned fill retains its datum");
        }
    }
}
