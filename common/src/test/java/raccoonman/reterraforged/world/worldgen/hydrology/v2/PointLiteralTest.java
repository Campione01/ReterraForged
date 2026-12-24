package raccoonman.reterraforged.world.worldgen.hydrology.v2;

import java.util.Arrays;
import java.util.List;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;
import static raccoonman.reterraforged.world.worldgen.hydrology.v2.Round6Contracts.Membership;

class PointLiteralTest {
    private static final int WIDTH = 9;
    private static final int CENTRE = 3 * WIDTH + 2;

    @Test
    void fullArchivedCourseSurvivesWithoutAnyPhysicalClipOrStoredPointIndex() {
        var form = raster(0).withEpochHistory(cutoff());
        assertTrue(form.landformFacts().isEmpty());
        var query = reopened(form);
        var point = new Round6Contracts.PointFacts();
        for (int[] p : new int[][]{{4, 4}, {4, 9}, {8, 12}, {12, 9}, {12, 4}}) {
            query.sample(p[0], p[1], 100, point);
            assertEquals(1, point.count());
            member(point, 0, Membership.FORMER_COURSE, 0);
            assertEquals(-Math.sqrt(0.5), query.membershipSignedEdge(0));
            assertEquals(query.membershipSignedEdge(0), query.detail().membershipSignedEdge(0));
            assertEquals(query.membershipFraction(0), query.detail().membershipFraction(0));
        }
        query.sample(8, 4, 100, point);
        assertEquals(0, point.count(), "the shortcut is not the former course");
    }

    @Test
    void relictTypeFollowsOnlyItsPhysicalBandAndCoexistsWithAllOtherMemberships() {
        for (var type : RelictCompiler.Kind.values()) {
            var form = raster(2).withEpochHistory(cutoff()).withLandformFacts(clip(type));
            var reader = reopened(form);
            var point = new Round6Contracts.PointFacts();
            reader.sample(8, 12, 100, point);
            // Integer stations have zero weight in the fourth row and column.
            assertEquals(13, point.count());
            int at = 0;
            for (int z = 2; z <= 4; z++) for (int x = 1; x <= 3; x++) {
                member(point, at++, Membership.DEPOSIT, z * WIDTH + x);
            }
            member(point, at++, Membership.RELICT, 1);
            member(point, at++, Membership.FORMER_COURSE, 0);
            member(point, at++, Membership.FLOODPLAIN, CENTRE);
            member(point, at, Membership.valueOf(type.name()), 1);
            assertEquals(-2.0, reader.membershipSignedEdge(at));
            assertEquals(reader.detail().relictEdge, reader.membershipSignedEdge(at));
            reader.sample(4, 4, 100, point);
            assertTrue(Double.isNaN(reader.detail().relictEdge));
            for (int i = 0; i < point.count(); i++) {
                assertNotEquals(Membership.RELICT, point.kind(i));
                assertNotEquals(Membership.valueOf(type.name()), point.kind(i));
            }
        }
    }

    @Test
    void rasterOnlyQueryRetainsEveryPositiveSourceAndResetsTheReusedScratch() {
        var reader = new Round6Contracts.InspectionQuery(raster(2), null);
        var point = new Round6Contracts.PointFacts();
        var scalar = new BlockSample();
        new FluvialReader(raster(2)).sample(9, 13, 100, scalar);
        reader.sample(9, 13, 100, point);
        assertEquals(BlockSample.DEPOSIT, scalar.landform);
        assertEquals(scalar.height, point.ground);
        assertEquals(2.0, point.retainedDeposit, 1e-10);
        assertEquals(CENTRE, reader.detail().depositSource);
        assertEquals(17, point.count());
        for (int i = 0; i < point.count(); i++) {
            assertTrue(Double.isNaN(reader.detail().membershipFraction(i)));
            assertEquals(reader.membershipFraction(i), reader.detail().membershipFraction(i));
            assertEquals(reader.membershipSignedEdge(i), reader.detail().membershipSignedEdge(i));
        }
        int at = 0;
        for (int z = 2; z <= 5; z++) for (int x = 1; x <= 4; x++) {
            member(point, at++, Membership.DEPOSIT, z * WIDTH + x);
        }
        member(point, at, Membership.FLOODPLAIN, CENTRE);
        reader.sample(30, 30, 100, point);
        assertTrue(point.owned);
        assertEquals(0, point.count());
        assertEquals(Round6Contracts.NO_KEY, reader.detail().depositSource);
        assertEquals(0.0, point.retainedDeposit);
        reader.sample(-1, 13, 100, point);
        assertFalse(point.owned);
        assertThrows(IndexOutOfBoundsException.class, () -> reader.detail().membershipFraction(0));
        assertThrows(IndexOutOfBoundsException.class, () -> reader.membershipSignedEdge(0));
        assertEquals(0, point.count());
    }

    @Test
    void floorThatMasksTheEntireSedimentLiftLeavesNoDepositMemberships() {
        var reader = new Round6Contracts.InspectionQuery(raster(-10), null);
        var point = new Round6Contracts.PointFacts();
        reader.sample(9, 13, 64, point);
        assertEquals(64.5, point.ground);
        assertEquals(0.0, point.retainedDeposit);
        assertEquals(Round6Contracts.NO_KEY, reader.detail().depositSource);
        assertEquals(1, point.count());
        member(point, 0, Membership.FLOODPLAIN, CENTRE);
    }

    private static void member(Round6Contracts.PointFacts point, int at, Membership kind, long id) {
        assertEquals(kind, point.kind(at));
        assertEquals(id, point.id(at));
    }

    private static Round6Contracts.InspectionQuery reopened(StoredForm form) {
        byte[] encoded = form.adaptiveFacts().encode();
        var facts = AdaptiveFacts.decode(encoded);
        var reader = new Round6Contracts.InspectionQuery(new StoredForm(form.header, form.tiles, form.vectors, form.captures, facts), null);
        assertArrayEquals(encoded, facts.encode());
        return reader;
    }

    @Test
    void readerChargesLazyMembershipOnlyAfterItsFirstDetailQuery() {
        var form = raster(2).withEpochHistory(cutoff()).withLandformFacts(clip(RelictCompiler.Kind.DRY_PALEOCHANNEL));
        var reader = new FluvialReader(form);
        long initial = reader.bytes();
        assertEquals(192 + reader.derivedBytes(), initial);
        assertEquals(0, reader.membershipBytes());
        var point = new Round6Contracts.PointFacts();
        reader.samplePoint(8, 12, 100, point, new FluvialReader.PointDetail(), null);
        assertEquals(2, point.count()); // Direct sampler, before inspection expands archived memberships.
        long membership = new PointMembershipIndex(form.landformFacts().entries(), 1 << 24).bytes();
        assertEquals(membership, reader.membershipBytes());
        assertEquals(initial + membership, reader.bytes());
        assertFalse(reader.sharesDerivedWith(new FluvialReader(form)));
    }

    private static EpochHistoryFacts cutoff() {
        var history = new EpochEventHistory(0);
        var key = new Round6Contracts.EpochKey("point", 30, 1);
        var bend = new Planform.EpochReach(4, 8, new double[]{0, 4, 4, 8, 12, 12, 16},
            new double[]{4, 4, 12, 12, 12, 4, 4}, new double[7], new double[7],
            new double[]{4, 4, 4, 4, 4, 4, 4}, new double[7], new double[7], new long[]{0, -1, -1, -1, -1, -1, 1});
        history.begin(key);
        history.eligibleLength(3500);
        assertTrue(history.stageCutoff(key, bend.reach, bend.basin, bend.formerBend(1, 5), bend.withoutBend(1, 5)));
        history.publish();
        return history.stored();
    }

    private static LandformFacts clip(RelictCompiler.Kind type) {
        var left = new PointMembershipIndex.Band(4, 12, 8, 12, 2, 2);
        var right = new PointMembershipIndex.Band(8, 12, 12, 12, 2, 2);
        var relict = new LandformFacts.Relict(1, 0, 0, 1, 3, 8, 2, 0, type,
            type == RelictCompiler.Kind.DRY_PALEOCHANNEL ? Double.NaN : 0.0, 0);
        return LandformFacts.of(List.of(), List.of(), List.of(
            new PointMembershipIndex.Entry(Membership.RELICT, 1, 0, left),
            new PointMembershipIndex.Entry(Membership.RELICT, 1, 1, right))).withHistoryFeatures(List.of(relict), List.of());
    }

    private static StoredForm raster(int correction) {
        var header = new StoredForm.Header(StoredForm.VERSION, 0, 0, 4, WIDTH, WIDTH, 64, new ReadParameters());
        int n = WIDTH * WIDTH;
        byte[] flags = new byte[n], flags2 = new byte[n];
        float[] laid = new float[n], dz = new float[n], ground = new float[n];
        Arrays.fill(flags, (byte) StoredForm.OWNED);
        Arrays.fill(ground, 100);
        if (correction != 0) {
            flags[CENTRE] |= StoredForm.FLOODPLAIN;
            for (int z = 2; z <= 5; z++) for (int x = 1; x <= 4; x++) {
                int at = z * WIDTH + x;
                laid[at] = 2;
                dz[at] = correction;
                ground[at] = (correction < 0 ? 64 : 100) + correction;
                flags2[at] = StoredForm.DEPOSIT | StoredForm.RAISED;
            }
        }
        var tiles = StoredForm.buildTiles(header, dz, ground, flags, new short[n], new byte[n], null, flags2, SparseColumns.of(0f, laid));
        var empty = ChannelVectors.of(new int[]{0}, new float[0], new float[0], new float[0], new float[0], new float[0],
            new int[0], new int[0], new byte[0], new float[0], new int[0], 0, 0, 1, 1, new int[2], new int[0]);
        return new StoredForm(header, tiles, empty);
    }
}
