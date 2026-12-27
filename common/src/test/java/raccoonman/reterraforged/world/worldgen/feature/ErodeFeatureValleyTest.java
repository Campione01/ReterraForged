package raccoonman.reterraforged.world.worldgen.feature;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.Arrays;
import java.util.List;

import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import net.minecraft.core.BlockPos;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;
import raccoonman.reterraforged.world.worldgen.TestContexts;
import raccoonman.reterraforged.world.worldgen.cell.Cell;
import raccoonman.reterraforged.world.worldgen.cell.fluvial.FluvialLandform;
import raccoonman.reterraforged.world.worldgen.hydrology.landscape.repository.RealisticFluvialOverlay;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.BlockSample;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.ChannelVectors;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.FluvialReader;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.ReadParameters;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.StoredForm;
import raccoonman.reterraforged.world.worldgen.noise.module.Noises;

class ErodeFeatureValleyTest {
	private static RealisticFluvialOverlay overlay;

	@BeforeAll
	static void setUp() {
		TestContexts.bootstrapMinecraft();
		// A natural head at (16, 64) with a WALL north of the stream and ordinary ground south of it.
		int[] offsets = new int[17];
		Arrays.setAll(offsets, i -> i);
		var vectors = ChannelVectors.of(new int[] { 0, 2 }, new float[] { 16, 112 }, new float[] { 64, 64 },
			new float[] { 70, 70 }, new float[] { 1, 2 }, new float[] { 8, 8 }, new int[] { 1 }, new int[] { -1 },
			new byte[] { ChannelVectors.END_OCEAN }, new float[0], new int[0], 0, 0, 4, 4, offsets, new int[16]);
		var read = new ReadParameters();
		read.c4Hydraulics = true;
		var header = new StoredForm.Header(StoredForm.VERSION, 0, 0, 8, 16, 16, 62, read);
		int size = StoredForm.EDGE * StoredForm.EDGE;
		byte[] flags = new byte[size];
		Arrays.fill(flags, (byte) StoredForm.OWNED);
		Arrays.fill(flags, 0, (StoredForm.APRON_LO + 8) * StoredForm.EDGE, (byte) (StoredForm.OWNED | StoredForm.WALL));
		var tile = new StoredForm.Tile(0, 0, new short[size], new short[size], flags, null, null);
		var reader = new FluvialReader(new StoredForm(header, new StoredForm.Tile[] { tile }, vectors));
		overlay = new RealisticFluvialOverlay(List.of(new RealisticFluvialOverlay.Island(reader, 0, 0, 120, 120)), 256);
	}

	@Test
	void onlyTheOriginalTerrainCanExposeRockOnCutSidesAndBanks() {
		var cell = new Cell();
		var sample = new BlockSample();
		for (int z : new int[] { 52, 76, 70 }) {
			cell.height = 112 / 256F;
			cell.gradient = 0.1F;
			assertTrue(overlay.compose(cell, 24, z, sample));
			assertEquals(z == 52 ? FluvialLandform.WALL : z == 76 ? FluvialLandform.NONE : FluvialLandform.BANK, cell.fluvialLandform);
			assertTrue(sample.sideCut > 0.0);
			if (z != 70) assertEquals(-1, sample.stream);
			cell.gradient = 0.9F; // Steepness after composition.
			assertSame(Blocks.GRASS_BLOCK.defaultBlockState(), material(cell, z, 140));
			assertTrue(cell.height < 110 / 255F);
			assertSame(Blocks.STONE.defaultBlockState(), material(cell, z, 110));
		}
		cell.height = 112 / 256F;
		cell.gradient = 0.9F;
		overlay.compose(cell, 24, 52, sample);
		cell.gradient = 0.1F;
		assertSame(Blocks.STONE.defaultBlockState(), material(cell, 52, 140));

		for (int z : new int[] { 32, 96, 64 }) {
			cell.height = 112 / 256F;
			overlay.compose(cell, 24, z, sample);
			assertTrue(Float.isNaN(cell.fluvialBankBaseHeight), "uncut ground or water at z=" + z);
		}
	}

	@Test
	void aFeatureOfAPackKeepsItsOwnThresholdForScree() {
		var cell = new Cell();
		cell.gradient = 0.5F;
		cell.sediment = 0.003F; // 0.768 after the feature's modifier.
		assertTrue(SurfaceErosion.dropletScree(screeAbove(0.55F), Noises.zero(), cell, 0, 0));
		assertFalse(SurfaceErosion.dropletScree(screeAbove(1), Noises.zero(), cell, 0, 0));
	}

	private static ErodeFeature.Config screeAbove(float value) {
		return new ErodeFeature.Config(0, 255, 0, 255, 1, 1, 0.4F, 0, 0, 256, 0, value);
	}

	private static BlockState material(Cell cell, int z, int rockMin) {
		var config = new ErodeFeature.Config(0, rockMin, 0, 255, 0.5F, 1, 1, 0, 0, 0, 0, 0);
		return ErodeFeature.getMaterial(config, Noises.zero(), cell, new BlockPos.MutableBlockPos(24, 0, z),
			Blocks.GRASS_BLOCK.defaultBlockState(), Blocks.STONE.defaultBlockState());
	}
}
