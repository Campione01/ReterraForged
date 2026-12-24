package raccoonman.reterraforged.world.worldgen.hydrology.runtime;

import static org.junit.jupiter.api.Assertions.*;

import java.util.Arrays;
import java.util.List;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;

import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import raccoonman.reterraforged.data.worldgen.preset.settings.HydrologyMode;
import raccoonman.reterraforged.world.worldgen.TestContexts;
import raccoonman.reterraforged.world.worldgen.hydrology.artifact.ArtifactFingerprint;
import raccoonman.reterraforged.world.worldgen.hydrology.landscape.repository.RealisticFluvialOverlay;
import raccoonman.reterraforged.world.worldgen.hydrology.landscape.store.LandmassWorldSettings;
import raccoonman.reterraforged.world.worldgen.hydrology.preparation.CanonicalWorldFixture;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.AdaptiveFacts;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.BlockFacts;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.BlockSample;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.FluvialReader;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.StoredForm;

class UnattachedHillslopeReadTest {
	@BeforeAll
	static void bootstrap() { TestContexts.bootstrapMinecraft(); }

	@Test
	void canonicalDiscoveryFindsTheDistantOwnerButOnlyItsMarkedProductCanClaimThePoint() {
		var preset = TestContexts.preset();
		preset.rivers().hydrologyMode = HydrologyMode.REALISTIC;
		CanonicalWorldFixture.Land terrain = (x, z) -> Math.abs(z) <= 16 && (Math.abs(x) <= 16 || Math.abs(x - 512) <= 16)
			|| z == 1 && x >= 426 && x <= 496;
		try (var source = new CanonicalLandmassSource(preset, 0,
				CanonicalWorldFixture.context(preset, 0, terrain, new AtomicInteger()),
				CanonicalWorldFixture.preparation(preset, 0, () -> 512L << 20, terrain, new AtomicInteger()))) {
			var east = source.locate(2, 0).getFirst();
			assertEquals(LandmassSource.CellDiscovery.UNOWNED, source.landOwner(426, 1));
			assertEquals(east.id(), source.landOwner(433, 1), "the anchor remains reachable in 64 steps here");
			var found = source.discoverCell(26, 0, 0);
			var runs = found.exactOwnership();
			int block = 16 + Math.floorMod(426, 16);
			int at = Arrays.binarySearch(runs.starts(), block);
			int run = at >= 0 ? at : -at - 2;
			assertEquals(east.id(), runs.owners()[run]);
			assertTrue(runs.unattachedRuns().get(run));

			var ordinary = new SyntheticLandmasses.Land(1, east.coarseLand().nodes(), 400, -16, 512, 16, 3).stored();
			assertTrue(new FluvialReader(ordinary).owned(426, 1), "the coarse raster alone would claim the tip");
			var marked = ordinary.withBlockFacts(BlockFacts.EMPTY.withUnattachedRuns(1, rows -> rows.add(1, 426, 427)));
			for (var product : List.of(ordinary, marked)) {
				try (var lazy = overlay(found, product, new AtomicBoolean(), false, new AtomicInteger())) {
					assertEquals(product == marked, lazy.owns(426, 1), "initial discovery");
					assertFalse(lazy.owns(427, 1), "an adjacent witness without its own saved marker keeps base terrain");
					assertEquals(product == marked, lazy.owns(426, 1), "published answers use the same guard");
				}
			}

			var fast = new AtomicBoolean(true);
			var computes = new AtomicInteger();
			try (var lazy = overlay(found, marked, fast, false, computes)) {
				assertFalse(lazy.owns(426, 1));
				assertFalse(lazy.intersects(426, 1, 426, 1));
				assertEquals(0, computes.get(), "a distant witness alone must never request a new FAST solve");
				fast.set(false);
				assertTrue(lazy.owns(426, 1), "the same discovered cell can request the newly selected full profile");
				assertEquals(1, computes.get());
				fast.set(true);
				assertTrue(lazy.owns(426, 1), "a READY full marker survives a profile change");
			}
			computes.set(0);
			try (var reopened = overlay(found, marked, fast, true, computes)) {
				assertTrue(reopened.owns(426, 1));
				assertEquals(0, computes.get(), "the persisted full product is recalled even with FAST selected");
			}
		}
	}

	private static LazyFluvialOverlay overlay(LandmassSource.CellDiscovery found, StoredForm stored, AtomicBoolean fast,
			boolean saved, AtomicInteger computes) {
		var source = new LandmassSource() {
			@Override public boolean supportsCellDiscovery() { return true; }
			@Override public int discoveryCellSize() { return 16; }
			@Override public boolean hasStoredStandard(String id) { return saved; }
			@Override public List<Plan> locate(int x, int z) { throw new AssertionError(); }
			@Override public CellDiscovery discoverCell(int x, int z, int reach) { return found; }
			@Override public Outcome compute(Plan plan, Work work) {
				computes.incrementAndGet();
				var hash = ArtifactFingerprint.hashUtf8(plan.id());
				return new Computed(stored, hash, hash, true, new long[0], Timing.NONE);
			}
		};
		var exploration = Exploration.inMemory(1).withSettings(() -> LandmassWorldSettings.defaults()
			.withFastMode(fast.get() ? LandmassWorldSettings.FastMode.FAST : LandmassWorldSettings.FastMode.STANDARD));
		if (saved) {
			int[] box = RealisticFluvialOverlay.ownedBox(stored);
			var island = new RealisticFluvialOverlay.Island(new FluvialReader(stored), box[0], box[1], box[2], box[3]);
			exploration = exploration.withKeeper(new LandmassKeeper() {
				@Override public Kept recall(LandmassSource.Plan plan) { return new Kept(island, null, false, true, 1, null, 0); }
				@Override public Kept keep(LandmassSource.Plan plan, int budget, LandmassSource.Computed value, int workers) { throw new AssertionError(); }
				@Override public Kept refuse(LandmassSource.Plan plan, int budget, LandmassSource.Refused refusal) { throw new AssertionError(); }
			});
		}
		return new LazyFluvialOverlay(new CoarseLandBitmap((x, z) -> false), source, LazyFluvialOverlayTest.RULES,
			SyntheticLandmasses.UNITS, exploration);
	}

	@Test
	void storedSpansKeepTheExistingCorrectionOrDryBaseAndWinOnlyTheirExactBlocks() {
		var selected = new SyntheticLandmasses.Land(1, new long[] {0}, 0, 0, 16, 16, 2).stored();
		var marked = selected.withBlockFacts(BlockFacts.EMPTY.withUnattachedRuns(2, rows -> {
			rows.add(1, 1, 2);
			rows.add(1, 47, 49);
		}));
		var restored = AdaptiveFacts.decode(marked.adaptiveFacts().encode());
		var reader = FluvialReader.fromStored(marked.header, marked.source(), marked.vectors, restored);
		var missingTile = FluvialReader.fromStored(marked.header, (tx, tz) -> null, marked.vectors, restored);
		var sample = new BlockSample();
		reader.sample(1, 1, 100, sample);
		assertTrue(sample.owned);
		assertEquals(102, sample.height, 1E-6);
		for (var candidate : List.of(reader, missingTile)) {
			assertTrue(candidate.owned(48, 1));
			assertTrue(candidate.touches(48, 1, 48, 1));
			candidate.sample(48, 1, 100, sample);
			assertTrue(sample.owned);
			assertEquals(100, sample.height);
			assertTrue(Double.isNaN(sample.water));
			assertNull(sample.exactColumn);
			assertFalse(candidate.owned(49, 1));
			assertFalse(candidate.touches(49, 1, 49, 1));
		}

		int[] box = RealisticFluvialOverlay.ownedBox(marked);
		assertEquals(48, box[2]);
		var first = new SyntheticLandmasses.Land(2, new long[] {0}, 0, 0, 64, 16, 7).island();
		var exact = new RealisticFluvialOverlay.Island(reader, box[0], box[1], box[2], box[3]);
		var order = new RealisticFluvialOverlay.IslandOwners(List.of(first, exact));
		assertEquals(1, order.indexAt(48, 1));
		assertEquals(1, order.indexAt(1, 1));
		assertEquals(0, order.indexAt(2, 1));
	}
}
