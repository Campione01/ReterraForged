package raccoonman.reterraforged.world.worldgen.hydrology.preparation;

import static java.lang.Double.doubleToRawLongBits;
import static org.junit.jupiter.api.Assertions.*;

import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.TreeSet;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Predicate;

import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import raccoonman.reterraforged.world.worldgen.TestContexts;
import raccoonman.reterraforged.world.worldgen.cell.Cell;
import raccoonman.reterraforged.world.worldgen.cell.fluvial.FluvialOverlay;
import raccoonman.reterraforged.world.worldgen.densityfunction.tile.generation.TileFilterWitness;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.AdaptiveDrainage.Bounds;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.AdaptiveLakeShore;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.AdaptiveLakeShoreTest;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.LakeShoreReach;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.LakeShoreRefinement.WetColumn;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.RowParallel;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.SolveControl;

/** Tiles rendered ahead of the ordered shore walk may save it time, nothing else. */
class ShoreLookaheadTest {
	private static final int SIDE = 32;

	private record Read(int x, int z, long bits) {}

	/** What the walk read, in its order, what it decided, and the tiles it generated itself and found rendered ahead. */
	private record Walk(List<Read> reads, List<WetColumn> columns, String failure, long loads, int marks, Set<String> ahead) {
		void sameAs(Walk former) {
			assertEquals(former.reads, this.reads, "ordered coordinates and raw height bits");
			assertEquals(former.columns, this.columns);
			assertEquals(former.failure, this.failure);
			assertEquals(former.loads, this.loads, "tiles loaded by ordered reads");
		}
	}

	@BeforeAll
	static void bootstrap() { TestContexts.bootstrapMinecraft(); }

	private static Walk walk(int workers, boolean lookahead, long limit, Predicate<Bounds> certified, Predicate<int[]> broken) {
		var terrain = CanonicalWorldFixture.context(TestContexts.preset(), 42, (x, z) -> true, new AtomicInteger());
		var ordered = new AtomicBoolean();
		var marks = new AtomicInteger();
		var overlay = new FluvialOverlay() {
			@Override public boolean owns(float x, float z) { return true; }
			@Override public void mark(Cell cell, float x, float z) {
				if (ordered.get()) marks.incrementAndGet();
				if (broken.test(new int[]{(int) x, (int) z})) throw new IllegalStateException("broken at " + x + ", " + z);
			}
			@Override public boolean compose(Cell cell, float x, float z) { throw new AssertionError("pre-compose only"); }
		};
		var reads = new ArrayList<Read>();
		var tiles = new TreeSet<String>();
		try (var rows = new RowParallel(workers);
			 var survey = new NativePublicationSurvey(terrain, overlay, new NativeAdaptivePlacementBase.Layout(1, 1, 1),
				 NativePublicationSurveyTest.OWNED, certified, rows, SolveControl.NONE, bytes -> true)) {
			var plan = survey.shoreline();
			var placement = (NativeAdaptivePlacementBase) TileFilterWitness.field(survey, "placement");
			List<WetColumn> columns = null;
			String failure = null;
			try {
				columns = AdaptiveLakeShoreTest.wanderingShore(new AdaptiveLakeShore.SeedPlan() {
					@Override public void seed(int x, int z, double plane) { plan.seed(x, z, plane); }
					@Override public void renderSeeds() { plan.renderSeeds(); }
					@Override public void renderReach(LakeShoreReach reach) {
						if (lookahead) plan.renderReach(reach);
						ordered.set(true);
					}
					@Override public double height(int x, int z) {
						double value = plan.height(x, z);
						reads.add(new Read(x, z, doubleToRawLongBits(value)));
						return value;
					}
				}, limit, SolveControl.NONE).columns();
			} catch (RuntimeException refused) {
				failure = refused.toString();
			}
			for (var page : ((java.util.Map<?, ?>) TileFilterWitness.field(placement, "ahead")).values()) {
				tiles.add(((NativePublicationSurvey.Page) page).x + "," + ((NativePublicationSurvey.Page) page).z);
			}
			return new Walk(reads, columns, failure, placement.tileGenerations(), marks.get(), tiles);
		} catch (ReflectiveOperationException failure) {
			throw new AssertionError(failure);
		} finally {
			terrain.close();
		}
	}

	@Test
	void theWalkReadsTheSameAndGeneratesNothingItself() {
		var former = walk(16, false, 100_000, box -> true, at -> false);
		assertNull(former.failure);
		assertFalse(former.columns.isEmpty());
		assertTrue(former.reads.stream().anyMatch(read -> read.x >= SIDE && read.x < 2 * SIDE && read.z >= SIDE && read.z < 2 * SIDE));
		assertTrue(former.marks > 0 && former.ahead.isEmpty());
		var ahead = walk(16, true, 100_000, box -> true, at -> false);
		ahead.sameAs(former);
		assertTrue(ahead.ahead.containsAll(Set.of("0,1", "1,0", "1,1")), ahead.ahead::toString);
		assertEquals(ahead.loads, ahead.ahead.size(), "no tile in vain");
		assertEquals(0, ahead.marks, "tiles generated by the ordered walk");
		walk(1, true, 100_000, box -> true, at -> false).sameAs(former);
	}

	@Test
	void theFirstRefusalStaysWhereItWas() {
		int reads = walk(16, false, 100_000, box -> true, at -> false).reads.size();
		// Out of columns inside the component that leaves its tile, and at the very last read.
		for (long limit : new long[]{120, reads - 1}) {
			var former = walk(16, false, limit, box -> true, at -> false);
			assertEquals(limit, former.reads.size());
			assertTrue(former.failure.contains("shore survey exceeds admitted column limit"), former.failure);
			walk(16, true, limit, box -> true, at -> false).sameAs(former);
		}
	}

	@Test
	void failedAndUncertifiedTilesAreMetByTheOrderedReadOnly() {
		// No seed tile holds this column in its apron, only (1,1) and its neighbours beyond.
		Predicate<int[]> broken = at -> at[0] == 52 && at[1] == 52;
		var former = walk(16, false, 100_000, box -> true, broken);
		assertTrue(former.failure.contains("broken at 52.0, 52.0"), former.failure);
		var ahead = walk(16, true, 100_000, box -> true, broken);
		ahead.sameAs(former);
		assertTrue(ahead.ahead.contains("1,1"));

		Predicate<Bounds> uncertified = box -> box.x0() != SIDE - 16 || box.z0() != SIDE - 16;
		former = walk(16, false, 100_000, uncertified, at -> false);
		assertNull(former.failure);
		assertTrue(former.reads.stream().anyMatch(read -> Double.isNaN(Double.longBitsToDouble(read.bits))));
		ahead = walk(16, true, 100_000, uncertified, at -> false);
		ahead.sameAs(former);
		assertFalse(ahead.ahead.contains("1,1"));
	}
}
