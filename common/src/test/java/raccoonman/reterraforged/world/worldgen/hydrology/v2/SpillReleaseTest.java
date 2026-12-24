package raccoonman.reterraforged.world.worldgen.hydrology.v2;

import static org.junit.jupiter.api.Assertions.*;

import java.io.BufferedWriter;
import java.io.Writer;
import java.util.Arrays;

import org.junit.jupiter.api.Test;

import raccoonman.reterraforged.world.worldgen.hydrology.v2.BlockCompositionAssembly.Lease;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.SpillWorkspacePlan.Retained;

class SpillReleaseTest {
    @Test
    void certifyRetiresTheCarryBeforePackingTheSharedEdgeLift() {
        // Same translated shared edge as LegacyJoinFixtures.sharedEdge, one column east of the pit.
        int baseX = 53, baseZ = -77;
        int x0 = baseX + 512 + 500, z0 = baseZ - 512 + 24;
        int width = 13, height = 9;
        int pitX = x0 + width - 2, pitZ = z0 + 4;
        int cells = StoredForm.EDGE * StoredForm.EDGE;
        var flags = new byte[cells];
        Arrays.fill(flags, (byte) StoredForm.OWNED);
        var dz = new short[cells];
        int apron = StoredForm.APRON_LO;
        // Cubic interpolation lowers the centre from 16 to 12 and its shared-edge neighbour to 15.
        dz[(pitZ - z0 + apron) * StoredForm.EDGE + pitX - x0 + apron] = -9 * 32;
        var read = new ReadParameters();
        var header = new StoredForm.Header(StoredForm.LEGACY_VERSION, x0, z0, 1, width, height, 0, read);
        float[] f = new float[0];
        int[] i = new int[0];
        var vectors = ChannelVectors.of(new int[]{0}, f, f, f, f, f, i, i, new byte[0], f, i,
            0, 0, 1, 1, new int[2], i);
        var before = new StoredForm(header, new StoredForm.Tile[]{
            new StoredForm.Tile(0, 0, new short[cells], null, flags, null)
        }, vectors);
        var after = new StoredForm(header, new StoredForm.Tile[]{
            new StoredForm.Tile(0, 0, dz, null, flags, null)
        }, vectors);
        var base = new TerraceDrainage.BlockBase(baseX, baseZ, (x, z) ->
            x >= x0 && x < x0 + width && z >= z0 && z < z0 + height ? 16.0f : Float.NaN);
        var elevations = new float[width * height];
        var kind = new byte[elevations.length];
        var owned = new byte[elevations.length];
        var driver = new float[elevations.length];
        Arrays.fill(elevations, 16.0f);
        Arrays.fill(kind, HydrologyInput.LAND);
        Arrays.fill(owned, (byte) 1);
        Arrays.fill(driver, 1.0f);
        var carry = new StitchedJoinInputs.Carry();
        var owner = new Owner(carry.cache, StitchedJoinInputs.grid(header, header, base));
        var input = new HydrologyInput(x0, z0, 1, width, height, 0, elevations, kind, owned, driver, driver,
            ErosionParameters.builder().build(), new ChannelNetwork.Parameters(), read, owner).withBlockBase(base);

        var joined = DrainageJoins.certify(before, after, input, null, carry);

        assertTrue(owner.finished);
        assertEquals(1, joined.header.drainageJoins.dryLifts);
        var tile = joined.tiles[0].joins;
        assertNotNull(tile);
        assertArrayEquals(new long[]{DrainageJoins.key(pitX, pitZ)}, tile.columns);
        long expected = Double.doubleToRawLongBits(15.0);
        assertEquals(expected, Double.doubleToRawLongBits(tile.heights[0]));
        var sample = new BlockSample();
        new FluvialReader(joined.header, joined.source(), joined.vectors).sample(pitX, pitZ, 16, sample);
        assertTrue(sample.owned && sample.absolute);
        assertEquals(expected, Double.doubleToRawLongBits(sample.height));
    }

    private static final class Owner implements SolveControl, DrainageJoins.ProofOwner {
        final RegionalSpill.Cache cache;
        final RegionalSpill.Grid grid;
        boolean released, finished;

        Owner(RegionalSpill.Cache cache, RegionalSpill.Grid grid) {
            this.cache = cache;
            this.grid = grid;
        }

        @Override public boolean cancelled() { return false; }
        @Override public Lease proofLease() { return Lease.none(); }
        @Override public BufferedWriter openSeamTrace() { return new BufferedWriter(Writer.nullWriter()); }

        @Override public void spillReleased(Retained before, Retained after) {
            assertFalse(released, "duplicate spill retirement");
            System.out.println("SPILL_RELEASE\tworkers\trawFrames\troutePanels\tplates\tpoolBytes\tforestBytes\tpayloadBytes\tbytes");
            report("before", before);
            report("after", after);
            assertTrue(before.workers() > 0 && before.rawFrames() > 0 && before.poolBytes() > 0);
            assertTrue(before.plates() > 0 && before.forestBytes() > 0);
            assertTrue(before.payloadBytes() > 0 && before.bytes() > 0);
            assertEquals(0, after.workers());
            assertEquals(0, after.rawFrames());
            assertEquals(0, after.routePanels());
            assertEquals(0, after.plates());
            assertEquals(0, after.poolBytes());
            assertEquals(0, after.forestBytes());
            assertEquals(0, after.payloadBytes());
            assertEquals(0, after.bytes());
            var mask = new boolean[grid.panels()];
            Arrays.fill(mask, true);
            assertThrows(IllegalStateException.class, () -> cache.stale(grid, mask));
            released = true;
        }

        @Override public void progress(String stage, double fraction) {
            if (stage.equals("drainage joins") && fraction == 1.0) {
                assertTrue(released, "spill still live at the end of certification");
                finished = true;
            }
        }

        private static void report(String phase, Retained live) {
            System.out.printf("SPILL_RELEASE_%s\t%d\t%d\t%d\t%d\t%d\t%d\t%d\t%d%n", phase,
                live.workers(), live.rawFrames(), live.routePanels(), live.plates(),
                live.poolBytes(), live.forestBytes(), live.payloadBytes(), live.bytes());
        }
    }
}
