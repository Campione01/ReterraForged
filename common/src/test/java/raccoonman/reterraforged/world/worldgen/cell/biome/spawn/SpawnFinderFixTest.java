package raccoonman.reterraforged.world.worldgen.cell.biome.spawn;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;

import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import net.minecraft.core.BlockPos;
import net.minecraft.util.Mth;
import raccoonman.reterraforged.data.worldgen.preset.settings.HydrologyMode;
import raccoonman.reterraforged.data.worldgen.preset.settings.Preset;
import raccoonman.reterraforged.data.worldgen.preset.settings.SpawnType;
import raccoonman.reterraforged.world.worldgen.TestContexts;
import raccoonman.reterraforged.world.worldgen.cell.biome.spawn.SpawnFinderFix.ClimateFitness;

/** Where the spawn search ends: unchanged for worlds of the first release, at the search centre for a selected spawn and REALISTIC. */
class SpawnFinderFixTest {
	private static final List<BlockPos> CENTERS = List.of(BlockPos.ZERO, new BlockPos(20000, 0, 16000), new BlockPos(-21461, 0, 5640),
		new BlockPos(3000, 0, -900), new BlockPos(-7, 0, 12), new BlockPos(1200, 0, 40000));
	private static final ClimateFitness UNIFORM = (x, z) -> 0L;
	// An empty parameter list, as ISLANDS and WORLD_ORIGIN have: the sum overflows, and that is what those worlds spawn by.
	private static final ClimateFitness NO_POINTS = (x, z) -> Long.MAX_VALUE;
	private static final ClimateFitness PATCHY = (x, z) -> Math.floorMod((x >> 6) * 73856093L ^ (z >> 6) * 19349663L, 400_000_000L);

	@BeforeAll
	static void bootstrapMinecraft() {
		TestContexts.bootstrapMinecraft();
	}

	@Test
	void measuredFromTheWorldOriginTheSearchIsTheOneOfTheFirstRelease() {
		for (BlockPos center : CENTERS) {
			for (ClimateFitness climate : List.of(UNIFORM, NO_POINTS, PATCHY)) {
				FirstRelease expected = new FirstRelease(center, climate);
				SpawnFinderFix.Result actual = new SpawnFinderFix(center, BlockPos.ZERO, climate).result;
				assertEquals(expected.location, actual.location(), "centre " + center);
				assertEquals(expected.fitness, actual.fitness(), "centre " + center);
			}
		}
	}

	@Test
	void theFirstReleaseMovesAFarSpawnTowardsTheWorldOrigin() {
		BlockPos center = new BlockPos(20000, 0, 16000);
		BlockPos found = new SpawnFinderFix(center, BlockPos.ZERO, UNIFORM).result.location();
		double moved = Math.sqrt(center.distSqr(found));
		assertTrue(moved > 2400.0D && moved <= 2561.0D, "moved " + moved);
		assertTrue(Math.sqrt(BlockPos.ZERO.distSqr(found)) < Math.sqrt(BlockPos.ZERO.distSqr(center)) - 2400.0D, "towards the origin: " + found);
	}

	@Test
	void measuredFromTheCentreASpawnWithNoClimatePreferenceStaysWhereItWasPut() {
		for (BlockPos center : CENTERS) {
			assertEquals(center, new SpawnFinderFix(center, center, UNIFORM).result.location());
		}
	}

	@Test
	void measuredFromTheCentreABetterClimateNearbyStillWins() {
		BlockPos center = new BlockPos(20000, 0, 16000);
		BlockPos good = new BlockPos(20600, 0, 16000);
		// Outside the patch the climate costs more than any distance the search can reach (about 1.1e8 at 2,560 blocks).
		ClimateFitness patch = (x, z) -> good.distSqr(new BlockPos(x, 0, z)) <= 400.0D * 400.0D ? 0L : 1_000_000_000L;
		BlockPos found = new SpawnFinderFix(center, center, patch).result.location();
		assertEquals(0L, patch.at(found.getX(), found.getZ()), "inside the patch: " + found);
		assertTrue(Math.sqrt(center.distSqr(found)) <= 1000.0D, "and not farther than the patch: " + found);
	}

	@Test
	void onlyASelectedSpawnAndARealisticWorldMeasureFromTheCentre() {
		BlockPos center = new BlockPos(20000, 0, 16000);
		for (SpawnType type : SpawnType.values()) {
			for (HydrologyMode mode : HydrologyMode.values()) {
				Preset preset = TestContexts.preset().copy();
				preset.world().properties.spawnType = type;
				preset.rivers().hydrologyMode = mode;
				boolean fromCenter = type == SpawnType.USER_SELECTED || mode == HydrologyMode.REALISTIC;
				assertEquals(fromCenter ? center : BlockPos.ZERO, SpawnFinderFix.penaltyOrigin(preset, center), type + " " + mode);
			}
		}
	}

	// The search of rtf-0.0.7, kept word for word except that the climate comes from a function.
	private static final class FirstRelease {
		BlockPos location;
		long fitness;

		FirstRelease(BlockPos center, ClimateFitness climate) {
			this.take(climate, center.getX(), center.getZ());
			this.radialSearch(climate, 2048.0f, 512.0f);
			this.radialSearch(climate, 512.0f, 32.0f);
		}

		private void radialSearch(ClimateFitness climate, float f, float g) {
			float h = 0.0f;
			float i = g;
			BlockPos blockPos = this.location;
			while (i <= f) {
				int j = blockPos.getX() + (int) (Math.sin(h) * (double) i);
				int k = blockPos.getZ() + (int) (Math.cos(h) * (double) i);
				long fitness = fitness(climate, j, k);
				if (fitness < this.fitness) {
					this.location = new BlockPos(j, 0, k);
					this.fitness = fitness;
				}
				if (!((double) (h += g / i) > Math.PI * 2))
					continue;
				h = 0.0f;
				i += g;
			}
		}

		private void take(ClimateFitness climate, int i, int j) {
			this.location = new BlockPos(i, 0, j);
			this.fitness = fitness(climate, i, j);
		}

		private static long fitness(ClimateFitness climate, int i, int j) {
			double d = Mth.square(2500.0);
			long l = (long) ((double) Mth.square(10000.0f)
					* Math.pow((double) (Mth.square((long) i) + Mth.square((long) j)) / d, 2.0));
			return l + climate.at(i, j);
		}
	}
}
