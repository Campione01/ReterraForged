package raccoonman.reterraforged.world.worldgen.hydrology.preparation;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.ArrayList;
import java.util.Arrays;

import org.junit.jupiter.api.Test;

import raccoonman.reterraforged.world.worldgen.cell.Cell;
import raccoonman.reterraforged.world.worldgen.cell.heightmap.Levels;
import raccoonman.reterraforged.world.worldgen.densityfunction.tile.Size;
import raccoonman.reterraforged.world.worldgen.hydrology.artifact.RasterContainer;
import raccoonman.reterraforged.world.worldgen.hydrology.artifact.StoredFormFiles;
import raccoonman.reterraforged.world.worldgen.hydrology.landscape.repository.RealisticFluvialOverlay;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.BlockCompositionAssembly;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.BlockFacts;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.BlockSample;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.ChannelVectors;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.ErosionState;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.FluvialReader;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.Lattice;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.ReadParameters;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.Round6Contracts;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.RowParallel;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.SparseColumn;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.StoredForm;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.SurfaceMaterial;

class BlockCompositionSafetyTest {
	@Test
	void unpaidOrOversizedJoinKeepsOnlyItsConnectedGroupOnTheCertifiedSurface() {
		check(102, "parcel credit");
		check(105, "four-block limit");
	}

	@Test
	void nativeReaderAndOverlaySeeTheSameAcceptedColumn() {
		var header = new StoredForm.Header(StoredForm.VERSION, 0, 0, 8, 16, 16, 63, new ReadParameters());
		int size = StoredForm.EDGE * StoredForm.EDGE;
		byte[] flags = new byte[size];
		Arrays.fill(flags, (byte) StoredForm.OWNED);
		var tile = new StoredForm.Tile(0, 0, new short[size], null, flags, null);
		var vectors = ChannelVectors.of(new int[]{0}, new float[0], new float[0], new float[0], new float[0], new float[0],
			new int[0], new int[0], new byte[0], new float[0], new int[0], 0, 0, 1, 1, new int[2], new int[0]);
		var exact = new BlockFacts.Column(32, 32, 102, Round6Contracts.NO_Y, Round6Contracts.WetKind.DRY,
			Round6Contracts.Material.BASE, 0, Round6Contracts.NO_KEY, false, Round6Contracts.NO_KEY, null, java.util.List.of());
		var form = new StoredForm(header, new StoredForm.Tile[]{tile}, vectors).withBlockFacts(BlockFacts.of(java.util.List.of(exact)));
		var reader = new FluvialReader(form);
		var island = new RealisticFluvialOverlay.Island(reader, 0, 0, 120, 120);
		var overlay = new RealisticFluvialOverlay(java.util.List.of(island), 256);
		var sample = new BlockSample();
		reader.sample(32, 32, 100, sample);
		var cell = new Cell();
		cell.height = 100F / 256;
		overlay.compose(cell, 32, 32, overlay.newScratch());
		assertEquals(exact, sample.exactColumn);
		assertSame(sample.exactColumn, cell.fluvialBlock);
	}

	@Test
	void aChangedFinalParcelCannotPartiallySettleTheFirst() {
		var lattice = new Lattice(4, 4, 1);
		float[] heights = new float[lattice.size];
		var state = new ErosionState(lattice, heights, new byte[lattice.size], heights, heights, 63);
		state.supply = new SparseColumn(lattice.size, 0f);
		state.supply.set(0, 1);
		var result = new BlockCompositionAssembly.Result(BlockFacts.EMPTY, java.util.List.of(
			new BlockCompositionAssembly.Reservation(0, 1, .1, .9),
			new BlockCompositionAssembly.Reservation(1, -0.0f, 0, 0)), null, 0, 0, 0, 0, 0, 0, 0);
		org.junit.jupiter.api.Assertions.assertThrows(IllegalStateException.class,
			() -> BlockCompositionAssembly.settle(result, state));
		assertEquals(1, state.supply.get(0));
		state.supply.set(1, -0.0f);
		double rounding = BlockCompositionAssembly.settle(result, state);
		assertEquals(Double.doubleToRawLongBits((1.0 - 0.9f) - .1), Double.doubleToRawLongBits(rounding));
		assertEquals(0.9f, state.supply.get(0));
		assertEquals(Integer.MIN_VALUE, Float.floatToRawIntBits(state.supply.get(1)));
	}

	private static void check(int target, String reason) {
		var lattice = new Lattice(16, 16, 8);
		var land = new byte[lattice.size];
		Arrays.fill(land, (byte) 1);
		var ones = new float[lattice.size];
		Arrays.fill(ones, 1F);
		var state = new ErosionState(lattice, ones, land, ones, ones, 63);
		state.supply = new SparseColumn(lattice.size, 0f);
		int shared = 4 * lattice.width + 4;
		int other = 4 * lattice.width + 10;
		state.supply.set(shared, 1F / 64);
		state.supply.set(other, 3F / 64);

		var read = new ReadParameters();
		read.c4Hydraulics = true;
		var header = new StoredForm.Header(StoredForm.VERSION, 0, 0, 8, 16, 16, 63, read);
		int size = StoredForm.EDGE * StoredForm.EDGE;
		byte[] flags = new byte[size];
		Arrays.fill(flags, (byte) StoredForm.OWNED);
		long z = 32L << 32;
		var joins = new RasterContainer.JoinedColumns(new long[] {z + 32, z + 33, z + 80}, new double[] {101, target, 102});
		var tile = new RasterContainer.Tile(new short[size], flags, null, null, null, null, null, null, null, joins);
		var vectors = ChannelVectors.of(new int[] {0}, new float[0], new float[0], new float[0], new float[0], new float[0],
			new int[0], new int[0], new byte[0], new float[0], new int[0], 0, 0, 1, 1, new int[2], new int[0]);
		var form = new StoredForm(header, new StoredForm.Tile[] {StoredFormFiles.toStoredTile(0, 0, tile)}, vectors);
		var messages = new ArrayList<String>();
		var control = new SolveControlAdapter(() -> false, (stage, fraction) -> {}, 0.5, messages::add);
		var quantizer = new NativeQ4Placement(new Levels(256, 64));
		var account = new Account();
		try (var rows = new RowParallel(1);
		     var survey = new NativePublicationSurvey(Size.make(32, 0), 1, NativePublicationSurveyTest.OWNED, b -> true,
				rows, control, account, 4096, () -> { throw new AssertionError(); }, (x, atZ) -> 100)) {
			var result = BlockCompositionAssembly.compile(form, state, survey, quantizer, control);
			assertEquals(Float.floatToRawIntBits(3F / 64), Float.floatToRawIntBits(state.supply.get(other)));
			result.reportSafety(state, control);
			assertEquals(1, result.safetyShortfalls());
			assertEquals(1, result.safetyFallbackGroups());
			assertEquals(2, result.safetyFallbackColumns());
			assertEquals(1, messages.size());
			assertTrue(messages.getFirst().contains(reason), messages.toString());
			assertTrue(messages.getFirst().contains("x=33, z=32"), messages.toString());
			assertEquals(1, result.facts().columns().size());
			assertNull(result.facts().column(32, 32));
			assertNull(result.facts().column(33, 32));
			assertEquals(102, result.facts().column(80, 32).solidTopY());
			var reader = new FluvialReader(form.withBlockFacts(result.facts()));
			var sample = new BlockSample();
			reader.sample(33, 32, 100, sample);
			assertEquals(target, sample.height);
			assertTrue(Double.isNaN(sample.water));
			assertEquals(2, result.spentCubicBlocks());
			assertEquals(2, result.returnedCubicBlocks());
			assertEquals(java.util.List.of(new BlockFacts.Column(80, 32, 102, Round6Contracts.NO_Y,
				Round6Contracts.WetKind.DRY, Round6Contracts.Material.BASE, 0, Round6Contracts.NO_KEY, false,
				Round6Contracts.NO_KEY, null, java.util.List.of())), result.facts().columns());
			survey.stage("MATERIAL");
			var finalFacts = BlockFacts.of(SurfaceMaterial.finish(form, state, result.facts().columns(),
				survey, quantizer, control));
			survey.stage("SETTLE");
			form.withBlockFacts(finalFacts);
			assertEquals(3, account.snapshots.size());
			assertTrue(account.snapshots.get(0) instanceof BlockCompositionAssembly.Joint);
			var input = (BlockCompositionAssembly.Assembled) account.snapshots.get(1);
			assertEquals(1, input.columns());
			assertEquals(47, input.rowBytes());
			assertEquals(new BlockCompositionAssembly.Finished(input, finalFacts.bytes()), account.snapshots.get(2));
			assertEquals(0, account.transferred);
			account.validated = true;
			assertEquals(Float.floatToRawIntBits(3F / 64), Float.floatToRawIntBits(state.supply.get(other)));
			assertEquals(0.0, BlockCompositionAssembly.settle(result, state));
			assertEquals(finalFacts.bytes(), account.transferred);
			assertTrue(account.transferred > 0);
			assertEquals(1F / 64, state.supply.get(shared));
			assertEquals(1F / 64, state.supply.get(other));
		}
		assertEquals(0, account.pending);
		assertTrue(account.live.isEmpty(), account.live.toString());
	}

	private static final class Account implements PublicationMemory, BlockCompositionAssembly.Lease {
		final java.util.Map<String, Long> live = new java.util.HashMap<>();
		final ArrayList<BlockCompositionAssembly.OutputCounts> snapshots = new ArrayList<>();
		@Override public void outputCounts(BlockCompositionAssembly.OutputCounts counts) { snapshots.add(counts); }
		long pending, transferred;
		boolean validated;

		@Override public boolean reserve(long bytes) { return true; }
		@Override public void reserveRequired(String part, long bytes) { pending += bytes; }

		@Override public void allocated(String part, long bytes) {
			pending -= bytes;
			assertTrue(pending >= 0);
			live.merge(part, bytes, Math::addExact);
		}

		@Override public void retire(String part, long bytes) {
			if (bytes == 0) return;
			long left = live.get(part) - bytes;
			assertTrue(left >= 0, part);
			if (left == 0) live.remove(part);
			else live.put(part, left);
		}

		@Override public void transfer(String from, String to, long bytes) {
			assertTrue(validated);
			assertEquals("block-material", from);
			assertEquals("block-facts", to);
			assertEquals(bytes, live.remove(from).longValue());
			transferred += bytes;
		}
	}
}
