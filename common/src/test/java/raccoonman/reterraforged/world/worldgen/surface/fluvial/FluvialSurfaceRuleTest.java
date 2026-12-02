package raccoonman.reterraforged.world.worldgen.surface.fluvial;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.lang.reflect.Method;
import java.util.Arrays;
import java.util.List;

import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import net.minecraft.SharedConstants;
import net.minecraft.server.Bootstrap;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;
import raccoonman.reterraforged.world.worldgen.cell.Cell;
import raccoonman.reterraforged.world.worldgen.cell.heightmap.Levels;
import raccoonman.reterraforged.world.worldgen.hydrology.artifact.RasterContainer;
import raccoonman.reterraforged.world.worldgen.hydrology.artifact.StoredFormFiles;
import raccoonman.reterraforged.world.worldgen.hydrology.landscape.repository.RealisticFluvialOverlay;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.BlockSample;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.ChannelVectors;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.FluvialReader;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.ReadParameters;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.StoredForm;

class FluvialSurfaceRuleTest {
	private static final int UNITS = 256;
	private static final int SPACING = 8;
	private static final int X = 400;
	private static final int GORGE_Z = 512;
	private static final int TREAD_Z = 413;
	private static final double JOIN_HEIGHT = 150.25;
	private static final Levels LEVELS = new Levels(UNITS, 64);

	@BeforeAll
	static void bootstrap() {
		SharedConstants.tryDetectVersion();
		Bootstrap.bootStrap();
	}

	@Test
	void joinedGorgeUsesEachWorldHeight() throws ReflectiveOperationException {
		checkProfile(GORGE_Z, true);
	}

	@Test
	void joinedRiserUsesEachWorldHeight() throws ReflectiveOperationException {
		checkProfile(TREAD_Z, false);
	}

	private static void checkProfile(int z, boolean gorge) throws ReflectiveOperationException {
		double raw = gorge ? 145 : 112;
		FluvialReader usual = reader(z, gorge, false);
		BlockSample before = new BlockSample();
		usual.sample(X, z, raw, before);
		assertTrue(before.height < 141, "the exposed hard layer needs the final join height");
		if (!gorge) {
			assertTrue(before.height > raw && before.terraceLevel == 1, "the upper riser already lifts the unjoined ground");
			usual.sample(X, z - 2, raw, before);
			assertEquals(0, before.terraceLevel, "the lower side of the riser is off the tread");
		}

		FluvialReader joined = reader(z, gorge, true);
		int max = (joined.header().width - 1) * SPACING;
		var overlay = new RealisticFluvialOverlay(List.of(new RealisticFluvialOverlay.Island(joined, 0, 0, max, max)), UNITS);
		FluvialSurfaceRule.ColumnReader columns = (cell, x, atZ) -> {
			cell.height = (float) (raw / UNITS);
			overlay.compose(cell, x, atZ);
		};
		Cell column = new Cell();
		columns.read(column, X, z);
		assertEquals(150, WaterSurfaceResolver.floorY(column, LEVELS), "final sparse height");
		assertEquals(gorge, column.fluvialGorgeWall, "composed gorge mark");
		assertEquals(gorge ? 0 : 1, column.fluvialTerraceLevel, "composed terrace level");

		BlockState rock = Blocks.STONE.defaultBlockState();
		BlockState ordinary = Blocks.DIRT.defaultBlockState();
		var surface = new FluvialSurfaceRule((x, y, atZ) -> ordinary, rock, overlay, LEVELS, columns);
		// These mid-layer heights stay in layers 23, 24 and 26 throughout the phase shift.
		// Their hash shares are about 0.014, 0.792 and 0.320. The fixture's hard share is about 0.5.
		assertSame(rock, surface.tryApply(X, 141, z), "hard layer on the final face");
		assertSame(ordinary, surface.tryApply(X, 147, z), "soft layer on the same face");
		assertSame(ordinary, surface.tryApply(X, 159, z), "hard layer above the final ground");
		assertSame(ordinary, surface.tryApply(X, 99, z), "hard layer below the exposed face");
		assertSame(ordinary, surface.tryApply(X, 141, z + 1), "adjacent column uses its own profile");
	}

	private static FluvialReader reader(int z, boolean gorge, boolean join) throws ReflectiveOperationException {
		int nodes = StoredForm.TILE;
		int size = StoredForm.EDGE * StoredForm.EDGE;
		// The ordinary-side switch does not disable the gorge's rock layers.
		var read = new ReadParameters().set("cliffBands", gorge ? "0" : "1");
		var header = new StoredForm.Header(0, 0, SPACING, nodes, nodes, 40, read);
		var flags = new byte[size];
		Arrays.fill(flags, (byte) StoredForm.OWNED);
		short[] ground = null;
		byte[] flags2 = null;
		byte[] rock = null;
		if (!gorge) {
			ground = new short[size];
			Arrays.fill(ground, (short) (118 / StoredForm.Z_QUANTUM));
			flags2 = new byte[size];
			int firstTreadRow = 52 + StoredForm.APRON_LO;
			Arrays.fill(flags2, firstTreadRow * StoredForm.EDGE, size, (byte) 1);
			rock = new byte[size];
			Arrays.fill(rock, (byte) 128);
		}
		long key = ((long) z << 32) | (X & 0xffffffffL);
		var joins = join ? new RasterContainer.JoinedColumns(new long[] { key }, new double[] { JOIN_HEIGHT }) : null;
		var raster = new RasterContainer.Tile(new short[size], flags, ground, null, rock, null, flags2, null, null, joins);
		var tile = StoredFormFiles.toStoredTile(0, 0, raster);
		ChannelVectors vectors = vectors(gorge, nodes * SPACING / ChannelVectors.INDEX_CELL);
		var form = new StoredForm(header, new StoredForm.Tile[] { tile }, vectors);
		return new FluvialReader(header, form.source(), vectors);
	}

	private static ChannelVectors vectors(boolean gorge, int cells) throws ReflectiveOperationException {
		if (!gorge) {
			return ChannelVectors.of(new int[] { 0 }, new float[0], new float[0], new float[0], new float[0], new float[0],
				new int[0], new int[0], new byte[0], new float[0], new int[0], 0, 0, 1, 1, new int[2], new int[0]);
		}
		int[] offsets = new int[cells * cells + 1];
		Arrays.setAll(offsets, i -> i);
		ChannelVectors reach = ChannelVectors.of(new int[] { 0, 2 }, new float[] { 200, 800 }, new float[] { 500, 500 },
			new float[] { 100, 99 }, new float[] { 4, 4 }, new float[] { 12, 12 }, new int[] { 1 }, new int[] { -1 },
			new byte[] { ChannelVectors.END_OCEAN }, new float[0], new int[0], 0, 0, cells, cells, offsets, new int[cells * cells]);
		var coreAccess = Class.forName(StoredFormFiles.class.getPackageName() + ".StoredFormCoreAccess");
		Method withShoulder = coreAccess.getDeclaredMethod("withShoulder", ChannelVectors.class, float[].class);
		withShoulder.setAccessible(true);
		return (ChannelVectors) withShoulder.invoke(null, reach, new float[] { 132, 132 });
	}
}
