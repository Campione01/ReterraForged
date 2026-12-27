package raccoonman.reterraforged.world.worldgen.hydrology.preparation.fast;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.Arrays;
import java.util.List;
import java.util.function.Supplier;

import org.junit.jupiter.api.Test;

import raccoonman.reterraforged.world.worldgen.hydrology.v2.BlockSample;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.ChannelNetwork;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.ErosionParameters;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.FluvialReader;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.HydrologyInput;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.HydrologyResult;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.HydrologySolver;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.QuickSolveMemoryTest;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.ReadParameters;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.RiverPieces;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.SolveControl;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.StoredForm;

/** Natural river courses in a quick solve, on land with rivers and lakes and the sea around it. */
@org.junit.jupiter.api.extension.ExtendWith(raccoonman.reterraforged.world.worldgen.hydrology.v2.RiverLine.class)
class FastCoursesTest {
	private static final int SIDE = 420;

	@Test
	void everyTributaryEndsOnItsReceiverAndNoWaterRises() {
		checkRivers(false);
	}

	@Test
	void tributariesFollowTheirMovingReceiversOnTheValleyFloor() {
		checkRivers(true);
	}

	private static void checkRivers(boolean bends) {
		var solved = courses(bends, () -> FastPreparation.solveDetailed(island(4)));
		var network = solved.network();
		assertTrue(network.params.naturalCourses);
		int joins = 0;
		for (var stream : network.streams) {
			for (int i = 1; i < stream.water.length; i++) assertTrue(stream.water[i] <= stream.water[i - 1], "water rises downstream");
			if (stream.receivingStream < 0) continue;
			var receiver = network.streams.get(stream.receivingStream);
			int end = stream.x.length - 1, at = stream.joinStation;
			assertEquals(receiver.x[at], stream.x[end]);
			assertEquals(receiver.z[at], stream.z[end]);
			assertEquals(receiver.water[at], stream.water[end], 0.01);
			joins++;
		}
		assertTrue(joins > 10, "only " + joins + " joins");
		var read = solved.result().stored.header.read;
		assertTrue(read.heldBetweenRivers && read.biomeRiverBeds, "the stored landmass keeps the rules of its rivers");
	}

	@Test
	void anyNumberOfWorkersDrawsTheSameRivers() {
		String one = FastPreparation.solve(island(1)).contentHash;
		assertEquals(one, FastPreparation.solve(island(4)).contentHash);
		assertEquals(one, FastPreparation.solve(island(8)).contentHash);
	}

	@Test
	void anyNumberOfWorkersMovesTheSameRivers() {
		String one = courses(true, () -> FastPreparation.solve(island(1))).contentHash;
		assertEquals(one, courses(true, () -> FastPreparation.solve(island(4))).contentHash);
		assertEquals(one, courses(true, () -> FastPreparation.solve(island(8))).contentHash);
	}

	private static <T> T courses(boolean bends, Supplier<T> solve) {
		return bends ? with(RiverPieces.FLOORS, () -> with(RiverPieces.BENDS, solve)) : solve.get();
	}

	@Test
	void sedimentAtAMouthLeavesTheSeaBesideIt() {
		var input = lowShore();
		var solved = FastPreparation.solve(input);
		assertEquals(0, dryColumnsOfTheSea(input, solved.reader()));
		assertTrue(dryColumnsOfTheSea(input, withoutSediment(solved)) > 0, "the sediment of this island reaches no column of the sea");
	}

	@Test
	void theLawOfTheFullModeMakesTheLargerRiversWiderAndDeeper() {
		var usual = FastPreparation.solveDetailed(island(4)).network();
		var sized = with(RiverPieces.WIDTHS, () -> FastPreparation.solveDetailed(island(4))).network();
		assertTrue(!usual.params.widthLaw && sized.params.widthLaw && !sized.params.c4Hydraulics);
		assertEquals(usual.streams.size(), sized.streams.size());
		int larger = 0;
		for (int k = 0; k < usual.streams.size(); k++) {
			var before = usual.streams.get(k);
			var after = sized.streams.get(k);
			assertArrayEquals(before.nodes, after.nodes, "the law draws no other rivers");
			int a = before.mouthVertex, b = after.mouthVertex;
			// 5.06 blocks by the coefficients is a catchment of 400,000, where the full mode makes a river 6 wide and 2.3 deep.
			if (before.baseWidth[a] < 5.06) continue;
			assertEquals(1.186, after.baseWidth[b] / before.baseWidth[a], 0.001);
			assertTrue(after.water[b] - after.bed[b] > 1.25 * (before.water[a] - before.bed[a]));
			larger++;
		}
		assertTrue(larger > 0, "no river is large enough");
	}

	@Test
	void aGorgeWithoutItsFloorAndCourseStopsBothSolves() {
		var input = lowShore();
		for (Supplier<?> solve : List.<Supplier<?>>of(() -> FastPreparation.solve(input), () -> HydrologySolver.solve(input))) {
			var refused = with(RiverPieces.GORGES, () -> assertThrows(IllegalStateException.class, solve::get));
			assertTrue(refused.getMessage().contains("rtf.fluvial.gorges"), refused.getMessage());
		}
	}

	static <T> T with(RiverPieces piece, Supplier<T> solve) {
		if (piece == RiverPieces.FLOORS && !RiverPieces.BENDS.on()) {
			return with(RiverPieces.BENDS, () -> with(piece, solve));
		}
		String property = "rtf.fluvial." + piece.key(), given = System.setProperty(property, "true");
		try {
			return solve.get();
		} finally {
			if (given == null) System.clearProperty(property);
			else System.setProperty(property, given);
		}
	}

	private static HydrologyInput island(int workers) {
		var input = QuickSolveMemoryTest.hollows(SIDE, true, workers, SolveControl.NONE);
		// Rivers from so little land that many of them meet.
		input.network.areaChannel = 10_000;
		return input;
	}

	/** Steep land above one row of low nodes at a shallow sea: rivers lay down there what they have cut. */
	private static HydrologyInput lowShore() {
		int side = 129, nodes = side * side;
		float[] base = new float[nodes], ones = new float[nodes];
		byte[] kind = new byte[nodes], owned = new byte[nodes];
		Arrays.fill(ones, 1F);
		Arrays.fill(base, 62.9F);
		for (int z = 2; z < side - 2; z++) {
			for (int x = 2; x < side - 2; x++) {
				int i = z * side + x;
				owned[i] = 1;
				if (Math.min(Math.min(x, z), Math.min(side - 1 - x, side - 1 - z)) < 4) continue;
				kind[i] = HydrologyInput.LAND;
				base[i] = (float) (63.4 + 4.0 * Math.max(0, x - 5) + 0.1 * Math.max(0, Math.abs(z - side / 2) - 1) + 0.3 * Math.sin(1.7 * x + 2.3 * z));
			}
		}
		var erosion = ErosionParameters.builder().set("seaLevel", "63").set("threads", "4").set("strength", "3").set("breachMaxDepth", "4").build();
		return new HydrologyInput(0, 0, 8, side, side, 63, base, kind, owned, ones, ones.clone(), erosion,
			new ChannelNetwork.Parameters().set("areaChannel", "20000"), new ReadParameters(), SolveControl.NONE, null,
			HydrologyInput.BoundaryMode.OWNED_DIVIDE);
	}

	private static FluvialReader withoutSediment(HydrologyResult solved) {
		var stored = solved.stored;
		var tiles = Arrays.stream(stored.tiles).map(tile -> tile == null ? null
			: new StoredForm.Tile(tile.tx, tile.tz, tile.dz, tile.zFinal, tile.flags, tile.lake, tile.rock)).toArray(StoredForm.Tile[]::new);
		return new FluvialReader(new StoredForm(stored.header, tiles, stored.vectors));
	}

	/** Block columns nearest to a node of the sea whose own ground lies below it and that are read as dry land. */
	private static int dryColumnsOfTheSea(HydrologyInput input, FluvialReader reader) {
		var sample = new BlockSample();
		int dry = 0, step = (int) input.spacing;
		for (int z = 0; z < (input.height - 1) * step; z++) {
			for (int x = 0; x < (input.width - 1) * step; x++) {
				int nearest = (z + step / 2) / step * input.width + (x + step / 2) / step;
				double ground = ground(input, x, z);
				if (input.nodeKind[nearest] != HydrologyInput.OCEAN || ground >= input.seaLevel) continue;
				reader.sample(x, z, ground, sample);
				if (sample.owned && Double.isNaN(sample.water)) dry++;
			}
		}
		return dry;
	}

	private static double ground(HydrologyInput input, int x, int z) {
		int step = (int) input.spacing, node = z / step * input.width + x / step;
		double u = (double) (x % step) / step, v = (double) (z % step) / step;
		float[] base = input.baseElevation;
		int below = node + input.width;
		return (1 - v) * ((1 - u) * base[node] + u * base[node + 1]) + v * ((1 - u) * base[below] + u * base[below + 1]);
	}
}
