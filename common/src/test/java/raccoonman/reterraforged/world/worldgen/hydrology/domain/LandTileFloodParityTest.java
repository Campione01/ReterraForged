package raccoonman.reterraforged.world.worldgen.hydrology.domain;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.Executor;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.function.LongConsumer;

import org.jetbrains.annotations.Nullable;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.Test;

import it.unimi.dsi.fastutil.HashCommon;
import raccoonman.reterraforged.world.worldgen.hydrology.IslandDomainFingerprint;
import raccoonman.reterraforged.world.worldgen.hydrology.domain.CanonicalLandmassResolver.Limits;
import raccoonman.reterraforged.world.worldgen.hydrology.scheduler.HydrologyWorkers;

/**
 * A region closed by tiles against the node by node search, which a caller without a thread-safe terrain still gets, and a scope that may share
 * its sampling against the metered scope, which takes every sample itself: the same regions, limits, guard calls, counts and ownerships,
 * without a pool, with one and with sixteen workers, and with a pool that never runs anything.
 */
class LandTileFloodParityTest {
	private static final IslandDomainFingerprint FINGERPRINT = new IslandDomainFingerprint("3".repeat(64));
	private static final ExecutorService ONE = pool(1), SIXTEEN = pool(16);

	@FunctionalInterface
	private interface Land { boolean at(int gx, int gz); }

	private record Pool(String name, @Nullable Executor workers, int ring) {}
	private static final List<Pool> POOLS = List.of(new Pool("none", null, 0), new Pool("one worker", ONE, 0), new Pool("sixteen workers", SIXTEEN, 0),
		new Pool("sixteen workers, two rings", SIXTEEN, 2), new Pool("a pool that is busy elsewhere", task -> {}, 1));

	private static ExecutorService pool(int threads) {
		return Executors.newFixedThreadPool(threads, task -> {
			var thread = new Thread(task, "tile-flood-sampler");
			thread.setDaemon(true);
			return thread;
		});
	}

	@AfterAll
	static void stop() {
		ONE.shutdownNow();
		SIXTEEN.shutdownNow();
	}

	private static double noise(int gx, int gz, int seed) {
		return (HashCommon.mix(gx * 0x9E37_79B9L + gz * 0x85EB_CA6BL * 31 + seed * 7919L) >>> 11) * 0x1.0p-53;
	}

	/** Smooth blobs, 4-connected clusters just above percolation, a comb of one-node paths, a staircase through all four quadrants, a pier and a hook. */
	private static List<Land> lands() {
		var lands = new ArrayList<Land>();
		lands.add(LandGridTest::land);
		for (int seed = 0; seed < 3; seed++) {
			int s = seed;
			lands.add((gx, gz) -> (gx | gz) == 0 || gx * gx + gz * gz < 70 * 70 && noise(gx, gz, s) < .62 + .04 * s);
		}
		lands.add((gx, gz) -> Math.abs(gx) <= 60 && (gz == 0 || Math.floorMod(gx, 3) == 0 && Math.abs(gz) <= 70));
		lands.add((gx, gz) -> Math.abs(gx) <= 90 && (gz == -gx || gz == -gx - 1));
		lands.add((gx, gz) -> Math.abs(gx) <= 40 && gz >= -1 && gz <= 0 || gx == 40 && gz >= -50 && gz <= 50);
		// The last node, (0, 2), lies among nodes that earlier arms of the hook have all touched: it adds LAND and nothing else.
		lands.add((gx, gz) -> gz == 0 && gx >= -2 && gx <= 20 || gx == -2 && gz >= 0 && gz <= 4 || gz == 4 && gx >= -2 && gx <= 0
			|| gx == 20 && gz >= 0 && gz <= 2 || gz == 2 && gx >= 0 && gx <= 20);
		return lands;
	}

	private static TerrainSurfaceSampler terrain(Land land) {
		return (x, z, out) -> {
			boolean dry = land.at(Math.floorDiv(x, 16), Math.floorDiv(z, 16));
			out.set(dry ? 1 : 0, dry ? .75F : .25F, .25F, .5F, 0, 0);
		};
	}

	/** Everything a caller can see of one flood. */
	private record Seen(String outcome, long[] nodes, long[] sources, int[] labels, int[] distances, List<Long> guarded, long samples, List<long[]> refused) {}

	private static Seen flood(Land land, int gx, int gz, Limits limits, boolean byTiles, Pool pool, boolean guard) {
		var regions = new GeodesicLandRegions();
		regions.samplingPool(pool.workers(), pool.ring());
		var guarded = new ArrayList<Long>();
		var terrain = terrain(land);
		String outcome;
		long[] nodes = {}, sources = {};
		int[] labels = {}, distances = {};
		try {
			var region = guard
				? regions.regionAt(gx * 16, gz * 16, terrain, byTiles ? terrain : null, () -> false, limits, ignored -> {}, guarded::add).orElseThrow()
				: regions.regionAt(gx * 16, gz * 16, terrain, () -> false, limits, ignored -> {}).orElseThrow();
			outcome = region.bounds() + " " + region.anchorBlockX() + " " + region.anchorBlockZ();
			nodes = new long[region.nodeCount()];
			labels = new int[nodes.length];
			distances = new int[nodes.length];
			for (int i = 0; i < nodes.length; i++) {
				nodes[i] = region.node(i);
				labels[i] = region.sourceOrdinalAtNode(i);
				distances[i] = region.distanceStepsAtNode(i);
			}
			sources = new long[region.coarseSourceCount()];
			for (int i = 0; i < sources.length; i++) sources[i] = region.coarseSource(i);
			// Checks every label and distance against its neighbours, whoever computed them.
			GeodesicLandRegion.restore(nodes, sources, labels, distances);
		} catch (FineDiscoveryLimitException limit) {
			outcome = limit.reason() + " " + limit.x() + " " + limit.z();
		}
		return new Seen(outcome, nodes, sources, labels, distances, guarded, regions.stats().samples(),
			regions.refused().patches().stream().map(RefusedLand.Patch::nodes).toList());
	}

	private static void assertSeen(Seen expected, Seen actual, String where) {
		assertEquals(expected.outcome(), actual.outcome(), where);
		assertArrayEquals(expected.nodes(), actual.nodes(), where);
		assertArrayEquals(expected.sources(), actual.sources(), where);
		assertArrayEquals(expected.labels(), actual.labels(), where);
		assertArrayEquals(expected.distances(), actual.distances(), where);
		assertEquals(expected.guarded(), actual.guarded(), where);
		assertEquals(expected.samples(), actual.samples(), where + ": LAND tests");
		assertEquals(expected.refused().size(), actual.refused().size(), where);
		for (int i = 0; i < expected.refused().size(); i++) assertArrayEquals(expected.refused().get(i), actual.refused().get(i), where);
	}

	@Test
	void tilesCloseTheRegionTheNodeSearchClosesAndRefuseWhatItRefuses() {
		int refused = 0, closed = 0;
		var lands = lands();
		for (int i = 0; i < lands.size(); i++) {
			var land = lands.get(i);
			int[][] seeds = {{0, 0}, {-9, 9}, {40, -1}, {3, 5}};
			for (int[] seed : seeds) {
				if (!land.at(seed[0], seed[1])) continue;
				int size = flood(land, seed[0], seed[1], Limits.PRODUCTION, false, POOLS.getFirst(), true).nodes().length;
				for (var limits : List.of(Limits.PRODUCTION, new Limits(1000, 160_529, Math.max(1, size / 2)), new Limits(1000, 1024))) {
					var expected = flood(land, seed[0], seed[1], limits, false, POOLS.getFirst(), true);
					if (expected.nodes().length == 0) refused++; else closed++;
					for (var pool : POOLS) {
						assertSeen(expected, flood(land, seed[0], seed[1], limits, true, pool, true),
							"land " + i + " from " + seed[0] + ", " + seed[1] + " limits " + limits + ", pool: " + pool.name());
					}
				}
			}
		}
		assertTrue(refused > 5 && closed > 10, refused + " refusals, " + closed + " regions");
	}

	/** Without a pool the flood stores the bits of the nodes it classifies and no others, as the node search does: metered searches count on it. */
	@Test
	void aFloodWithoutAPoolSamplesExactlyTheNodesItClassifies() {
		for (var land : lands()) {
			var plain = new GeodesicLandRegions();
			var tiled = new GeodesicLandRegions();
			plain.regionAt(0, 0, terrain(land), null, () -> false, Limits.PRODUCTION, ignored -> {}, ignored -> {}).orElseThrow();
			tiled.regionAt(0, 0, terrain(land), terrain(land), () -> false, Limits.PRODUCTION, ignored -> {}, ignored -> {}).orElseThrow();
			assertEquals(plain.terrainSamples(), tiled.terrainSamples());
			var a = plain.landBits();
			var b = tiled.landBits();
			for (int gz = -100; gz <= 100; gz++) for (int gx = -100; gx <= 210; gx++) assertEquals(a.peek(gx, gz), b.peek(gx, gz), gx + ", " + gz);
		}
	}

	/**
	 * Both ways keep the same LAND tiles and the same region. By tiles the largest request is what labelling takes: the region and three ints a
	 * node. It is announced while the flood grows, never too high. The node search asks for its tables, which are larger.
	 */
	@Test
	void theHeapAccountHearsWhatEachWayTakesAndKeepsTheSameTiles() {
		long[] peaks = new long[2], kept = new long[2];
		int[] tiles = new int[2];
		var asked = new ArrayList<Long>();
		GeodesicLandRegion region = null;
		for (int way = 0; way < 2; way++) {
			int at = way;
			var terrain = terrain((gx, gz) -> gx * gx + gz * gz < 150 * 150);
			var regions = new GeodesicLandRegions();
			region = regions.regionAt(5 * 16, 0, terrain, way == 0 ? null : terrain, () -> false, Limits.PRODUCTION, bytes -> {
				long workspace = bytes - regions.retainedBytes();
				peaks[at] = Math.max(peaks[at], workspace);
				if (at == 1) asked.add(workspace);
			}, ignored -> {}).orElseThrow();
			kept[way] = regions.retainedBytes();
			tiles[way] = regions.landTiles();
		}
		assertEquals(region.retainedBytes() + 12L * region.nodeCount() + 48, peaks[1]);
		assertTrue(peaks[1] < peaks[0], peaks[1] + " bytes by tiles, " + peaks[0] + " node by node");
		assertTrue(asked.stream().filter(bytes -> bytes > peaks[1] / 4 && bytes < peaks[1]).count() >= 3, "announced on the way: " + asked);
		assertEquals(kept[0], kept[1]);
		assertEquals(tiles[0], tiles[1]);
	}

	@Test
	void theCoarseGuardKeepsTheClosedTilesBesideTheOffGridSearch() {
		// A comb reaches every tile, with a one-node sea margin. The first coarse site is one step west.
		int tiles = 64, side = tiles * LandGrid.SIDE;
		var coast = terrain((x, z) -> x > 0 && x < side - 1 && z > 0 && z < side - 1
			&& (z == 16 || x % LandGrid.SIDE == 16));
		var regions = new GeodesicLandRegions();
		long[] prefix = new long[1], workspace = new long[1], atGuard = new long[1];
		regions.regionAt(17 * 16, 16 * 16, coast, coast, () -> false, Limits.PRODUCTION, bytes -> {
			workspace[0] = bytes - regions.retainedBytes();
			if (regions.landTiles() == 1) prefix[0] = workspace[0];
		}, site -> {
			assertEquals(tiles * tiles, regions.landTiles());
			atGuard[0] = workspace[0];
		}).orElseThrow();
		assertTrue(prefix[0] > 0);
		assertEquals(prefix[0] + LandTileFlood.workspaceBytes(tiles * tiles), atGuard[0]);
	}

	private static final class NoHeap extends RuntimeException {
		private static final long serialVersionUID = 1L;
	}

	/** Land that is too large is refused as such, and remembered, also where the heap has no room for closing it by tiles. */
	@Test
	void theGuardThatIsDueAnswersBeforeARefusedWorkspace() {
		var terrain = terrain((gx, gz) -> gx * gx + gz * gz < 150 * 150);
		var searched = new GeodesicLandRegions();
		var sites = new ArrayList<Long>();
		long[] toGuard = new long[1], toClose = new long[1];
		assertThrows(LandmassLimitException.class, () -> searched.regionAt(5 * 16, 0, terrain, null, () -> false, Limits.PRODUCTION,
			bytes -> toGuard[0] = Math.max(toGuard[0], bytes), refusing(sites)));
		new GeodesicLandRegions().regionAt(5 * 16, 0, terrain, terrain, () -> false, Limits.PRODUCTION,
			bytes -> toClose[0] = Math.max(toClose[0], bytes), ignored -> {}).orElseThrow();
		assertTrue(toGuard[0] < toClose[0] / 4, toGuard[0] + " bytes up to the guard, " + toClose[0] + " in all");
		long cap = (toGuard[0] + toClose[0]) / 2;
		for (var pool : POOLS) {
			var regions = new GeodesicLandRegions();
			regions.samplingPool(pool.workers(), pool.ring());
			LongConsumer heap = bytes -> { if (bytes > cap) throw new NoHeap(); };
			var guarded = new ArrayList<Long>();
			// The guard finds nothing wrong: the refusal is the heap's, and nothing is remembered.
			assertThrows(NoHeap.class, () -> regions.regionAt(5 * 16, 0, terrain, terrain, () -> false, Limits.PRODUCTION, heap, guarded::add), pool.name());
			assertEquals(sites, guarded, pool.name());
			assertTrue(regions.refused().patches().isEmpty(), pool.name());
			guarded.clear();
			assertThrows(LandmassLimitException.class, () -> regions.regionAt(5 * 16, 0, terrain, terrain, () -> false, Limits.PRODUCTION, heap, refusing(guarded)),
				pool.name());
			assertEquals(sites, guarded, pool.name());
			var patches = regions.refused().patches();
			assertEquals(searched.refused().patches().size(), patches.size(), pool.name());
			for (int i = 0; i < patches.size(); i++) assertArrayEquals(searched.refused().patches().get(i).nodes(), patches.get(i).nodes(), pool.name());
		}
	}

	private static LongConsumer refusing(List<Long> sites) {
		return site -> {
			sites.add(site);
			throw new LandmassLimitException(Limits.PRODUCTION);
		};
	}

	/** Two islands of coarse land joined by a neck, inland water, holes, and shallow and open sea around them. */
	private static TerrainSurfaceSampler world(int seed) {
		return (x, z, out) -> {
			double west = Math.hypot(x + 700, z * 1.2), east = Math.hypot((x - 1500) * .8, z + 300);
			double shore = Math.max(1100 - west, 900 - east) + 140 * Math.sin(x * .011 + seed) * Math.cos(z * .013);
			if (x > -300 && x < 1200 && Math.abs(z + 40) < 40) shore = Math.max(shore, 60);
			boolean hole = noise(Math.floorDiv(x, 32), Math.floorDiv(z, 32), seed) < .06 && (x % 256 | z % 256) != 0;
			float height = hole ? noise(x, z, seed) < .5 ? .4F : .5F : shore > 0 ? .75F : shore > -90 ? .45F : .2F;
			out.set(shore > -60 ? 1 : 0, height, .25F, .5F, 0, 0);
		};
	}

	private record Owned(String key, int coastlineSamples, long landTests, List<Long> owners) {}

	private static Owned own(int seed, boolean shared, Pool pool) {
		var cache = new CanonicalLandmassResolver.SharedCache(42, FINGERPRINT);
		cache.samplingPool(pool.workers(), pool.ring());
		var scope = new CanonicalLandmassResolver().scope(IslandDomainResolver.Request.create(42, FINGERPRINT, -768, 0, world(seed)), cache, ignored -> {}, shared);
		var field = scope.ownershipAt(-768, 0).orElseThrow();
		assertTrue(field.owners().stream().mapToInt(owner -> owner.coastline().length).sum() > 200, "a coast to describe");
		return new Owned(field.key().fileName(), scope.coastlineSamples(), cache.geodesicStats().samples(),
			field.owners().stream().map(HydrologyDomainDescriptor::contentHash).toList());
	}

	@Test
	void aScopeThatSharesItsSamplingOwnsTheLandAsAMeteredOneDoes() {
		for (int seed = 0; seed < 4; seed++) {
			var expected = own(seed, false, POOLS.getFirst());
			for (var pool : POOLS) assertEquals(expected, own(seed, true, pool), "world " + seed + ", pool: " + pool.name());
		}
	}

	/** Refuses one heap request after the other: a refused step ahead costs nothing, any other refusal is the caller's. */
	@Test
	void aStepAheadThatDoesNotFitLeavesTheExactNeedToDecide() {
		TerrainSurfaceSampler disc = terrain((gx, gz) -> gx * gx + gz * gz < 80 * 80);
		int[] calls = new int[1];
		var key = discKey(disc, ignored -> calls[0]++);
		int survived = 0, refused = 0;
		for (int one = 1; one <= calls[0]; one++) {
			int refusing = one;
			int[] call = new int[1];
			try {
				assertEquals(key, discKey(disc, bytes -> { if (++call[0] == refusing) throw new IllegalStateException("no heap"); }));
				survived++;
			} catch (IllegalStateException noHeap) {
				assertEquals("no heap", noHeap.getMessage());
				refused++;
			}
		}
		assertTrue(survived > 0 && refused > 0, survived + " survived, " + refused + " refused");
	}

	private static String discKey(TerrainSurfaceSampler disc, java.util.function.LongConsumer memory) {
		return new CanonicalLandmassResolver().scope(IslandDomainResolver.Request.create(42, FINGERPRINT, 0, 0, disc),
			new CanonicalLandmassResolver.SharedCache(42, FINGERPRINT), memory).ownershipAt(0, 0).orElseThrow().key().fileName();
	}

	/** Parts a helper failed on are evaluated by the caller in order, so the failure it sees is the first of a plain loop. */
	@Test
	void theFirstFailingPartIsTheOneTheCallerSees() {
		java.util.function.IntFunction<Integer> part = i -> {
			if (i == 2 || i == 5) throw new IllegalStateException("part " + i);
			return i * i;
		};
		for (Executor pool : new Executor[] {null, Runnable::run, SIXTEEN}) {
			assertEquals("part 2", assertThrows(IllegalStateException.class, () -> SharedParts.evaluate(pool, 9, part, part)).getMessage());
			var values = SharedParts.evaluate(pool, 9, i -> i * i, part);
			for (int i = 0; i < 9; i++) assertEquals(i * i, values.get(i));
		}
	}

	/** The pool's threads serve other work too, so a helper gives its thread back after one part. */
	@Test
	void aHelperIsOnePartOfTheWork() {
		int[] helped = new int[1];
		int[] most = new int[1];
		Executor pool = task -> {
			int before = helped[0];
			task.run();
			most[0] = Math.max(most[0], helped[0] - before);
		};
		var values = SharedParts.evaluate(pool, 300, i -> -i, i -> {
			helped[0]++;
			return -i;
		});
		for (int i = 0; i < 300; i++) assertEquals(-i, values.get(i));
		assertEquals(1, most[0]);
		assertTrue(helped[0] > 2 * HydrologyWorkers.capacity(), "helpers are asked for again as the caller goes along: " + helped[0]);
	}

	/** The coast's questions, in the order the plain loop over nodes and steps asks them. */
	@Test
	void theCoastIsAskedForInNodeAndStepOrder() {
		for (var land : lands()) {
			var region = new GeodesicLandRegions(terrain(land), () -> false).regionAt(0, 0).orElseThrow();
			CanonicalCoast.Shore answer = (x, z) -> (int) (noise(x, z, 5) * 4);
			var expected = new ArrayList<Long>();
			for (int i = 0; i < region.nodeCount(); i++) {
				int gx = GeodesicLandRegion.x(region.node(i)), gz = GeodesicLandRegion.z(region.node(i));
				for (int[] step : GeodesicLandRegion.STEPS) {
					if (region.indexOfFine(gx + step[0], gz + step[1]) >= 0) continue;
					int bx = (gx + step[0]) * 16, bz = (gz + step[1]) * 16;
					expected.add(CanonicalCoast.pack(bx, bz));
					if ((answer.at(bx, bz) & CanonicalCoast.WET) != 0) expected.add(CanonicalCoast.pack(bx + 16 * step[0], bz + 16 * step[1]));
				}
			}
			var asked = new ArrayList<Long>();
			var owner = new CanonicalLandmassResolver().scope(IslandDomainResolver.Request.create(42, FINGERPRINT, 0, 0, terrain(land))).resolveContaining(0, 0).orElseThrow();
			CanonicalCoast.describe(region, new ArrayList<>(List.of(owner)), i -> 0, (x, z) -> {
				asked.add(CanonicalCoast.pack(x, z));
				return answer.at(x, z);
			}, () -> false, ignored -> {});
			assertEquals(expected, asked);
		}
	}
}
