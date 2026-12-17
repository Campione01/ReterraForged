package raccoonman.reterraforged.world.worldgen.hydrology.preparation;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Optional;
import java.util.TreeSet;
import java.util.function.BooleanSupplier;
import java.util.function.Function;
import java.util.function.LongConsumer;
import java.util.function.Predicate;

import it.unimi.dsi.fastutil.longs.Long2LongOpenHashMap;
import it.unimi.dsi.fastutil.longs.LongOpenHashSet;
import raccoonman.reterraforged.world.worldgen.hydrology.domain.CanonicalCoast;
import raccoonman.reterraforged.world.worldgen.hydrology.domain.CanonicalLandmassResolver;
import raccoonman.reterraforged.world.worldgen.hydrology.domain.FineDiscoveryLimitException;
import raccoonman.reterraforged.world.worldgen.hydrology.domain.GeodesicLandRegion;
import raccoonman.reterraforged.world.worldgen.hydrology.domain.GeodesicOwnership;
import raccoonman.reterraforged.world.worldgen.hydrology.domain.HydrologyDomainDescriptor;
import raccoonman.reterraforged.world.worldgen.hydrology.domain.LandmassLimitException;
import raccoonman.reterraforged.world.worldgen.hydrology.domain.TerrainSurfaceSampler;
import raccoonman.reterraforged.world.worldgen.hydrology.preparation.FluvialIslandSelector.Candidate;

final class CoastalNeighborSearch {
	private static final int TILE = CanonicalLandmassResolver.COARSE_SPACING;
	private static final int GRID = CanonicalCoast.SPACING;
	static final Limits PRODUCTION = new Limits(1024, 16_384, 1_250_000, 256, 128L << 20);

	record Limits(int radius, int tiles, int samples, int closures, long workspace) {}
	enum Stop { COVERED, RANK_CERTIFIED, TILES, SAMPLES, CLOSURES, WORKSPACE, UNRESOLVED }

	record Result(List<Candidate> candidates, Stop stop, int tiles, int samples, int closures) {
		Result { candidates = List.copyOf(candidates); }
		boolean envelopeCovered() { return stop == Stop.COVERED; }
		boolean complete() { return envelopeCovered() || stop == Stop.RANK_CERTIFIED; }
	}

	private record Tile(int x, int z, long lower) {}

	static final class Budget {
		private final Limits limits;
		private int tiles, samples, closures;

		Budget(Limits limits) { this(limits, 0); }

		Budget(Limits limits, int priorSamples) {
			this.limits = limits;
			this.samples = Math.min(limits.samples(), priorSamples);
		}

		TerrainSurfaceSampler wrap(TerrainSurfaceSampler sampler) {
			return (x, z, out) -> {
				if (samples >= limits.samples()) throw new Capped(Stop.SAMPLES);
				samples++;
				sampler.sample(x, z, out);
			};
		}

		void closure() {
			if (closures >= limits.closures()) throw new Capped(Stop.CLOSURES);
			closures++;
		}

		void beginTile() {
			if (tiles >= limits.tiles()) throw new Capped(Stop.TILES);
		}

		void completedTile() { tiles++; }

		void workspace(long bytes) {
			if (bytes > limits.workspace()) throw new Capped(Stop.WORKSPACE);
		}
	}

	private static final class Capped extends RuntimeException {
		private final Stop stop;
		Capped(Stop stop) {
			super(stop.name(), null, false, false);
			this.stop = stop;
		}
	}

	interface Geometry {
		GeodesicLandRegion cached(int x, int z);
		Optional<GeodesicOwnership> close(int x, int z, Runnable onClosure);
	}

	static Result search(HydrologyDomainDescriptor primary, int wanted, TerrainSurfaceSampler terrain, Geometry geometry,
		Budget budget, LongConsumer workspace, Predicate<HydrologyDomainDescriptor> eligible,
		Function<RuntimeException, Boolean> refused, BooleanSupplier cancelled, Runnable checkpoint) {
		var candidates = new TreeSet<>(FluvialIslandSelector.order(primary));
		var seen = new LongOpenHashSet();
		long startingWorkspace = 128L + 32L * wanted;
		Stop stop;
		try {
			if (budget.samples >= budget.limits.samples()) throw new Capped(Stop.SAMPLES);
			workspace.accept(startingWorkspace + 16L * primary.coastalBytes());
			long[] coast = primary.coastline();
			if (coast.length == 0) return new Result(List.of(), Stop.COVERED, 0, budget.samples, budget.closures);
			long indexWorkspace = startingWorkspace + 208L * coast.length;
			workspace.accept(indexWorkspace);
			var coastline = new ShorelineIndex(coast);
			var frontier = frontier(coast, budget.limits.radius(), bytes -> workspace.accept(indexWorkspace + bytes), cancelled);
			long reserved = indexWorkspace + 96L * frontier.size();
			var sample = new TerrainSurfaceSampler.Sample();
			long maxDistance = (long) budget.limits.radius() * budget.limits.radius();
			stop = Stop.COVERED;
			boolean unresolved = false;
			scan:
			for (var tile : frontier) {
				checkpoint.run();
				LatticeSampler.checkCancelled(cancelled);
				if (!unresolved && candidates.size() >= wanted && candidates.stream().skip(wanted - 1L).findFirst().orElseThrow().coastDistanceSquared() < tile.lower()) {
					stop = Stop.RANK_CERTIFIED;
					break;
				}
				budget.beginTile();
				for (int oz = 0; oz < TILE; oz += GRID) {
					for (int ox = 0; ox < TILE; ox += GRID) {
						int x = tile.x() + ox, z = tile.z() + oz;
						var cached = geometry.cached(x, z);
						if (cached != null && seen.contains(anchor(cached))) continue;
						terrain.sample(x, z, sample);
						if (!sample.land()) continue;
						Optional<GeodesicOwnership> result;
						try {
							result = geometry.close(x, z, budget::closure);
						} catch (FineDiscoveryLimitException | LandmassLimitException limit) {
							unresolved = true;
							continue;
						} catch (Capped cap) {
							throw cap;
						} catch (RuntimeException failure) {
							if (!refused.apply(failure)) throw failure;
							stop = Stop.WORKSPACE;
							break scan;
						}
						if (result.isEmpty()) throw new IllegalStateException("Sampled candidate land no longer exists");
						var ownership = result.get();
						workspace.accept(reserved + 128L * (seen.size() + 1L) + 128L * candidates.size());
						if (!seen.add(anchor(ownership.region()))) continue;
						for (var domain : ownership.owners()) {
							if (domain.id().equals(primary.id())) continue;
							workspace.accept(reserved + 128L * seen.size() + 128L * candidates.size() + domain.coastalBytes());
							long distance = coastline.distanceSquared(domain.coastline(), maxDistance + 1);
							if (distance > maxDistance || !eligible.test(domain)) continue;
							candidates.add(new Candidate(domain, distance));
							// Only the first requested cohort may be dispatched. Retain every eligible observation for ranking on a cap.
							workspace.accept(reserved + 128L * seen.size() + 128L * candidates.size());
						}
					}
				}
				budget.completedTile();
			}
			if (stop == Stop.COVERED && unresolved) stop = Stop.UNRESOLVED;
		} catch (Capped cap) {
			stop = cap.stop;
		} catch (RuntimeException failure) {
			if (!refused.apply(failure)) throw failure;
			stop = Stop.WORKSPACE;
		}
		return new Result(new ArrayList<>(candidates), stop, budget.tiles, budget.samples, budget.closures);
	}

	private static long anchor(GeodesicLandRegion region) {
		return CanonicalCoast.pack(region.anchorBlockX(), region.anchorBlockZ());
	}

	private static List<Tile> frontier(long[] coast, int radius, LongConsumer workspace, BooleanSupplier cancelled) {
		var sources = new LongOpenHashSet();
		for (long face : coast) sources.add(CanonicalCoast.pack(Math.floorDiv(CanonicalCoast.x(face), TILE), Math.floorDiv(CanonicalCoast.z(face), TILE)));
		var bounds = new Long2LongOpenHashMap();
		bounds.defaultReturnValue(Long.MAX_VALUE);
		int reach = radius / TILE + 2;
		long radiusSquared = (long) radius * radius;
		for (long source : sources) {
			LatticeSampler.checkCancelled(cancelled);
			int sx = CanonicalCoast.x(source), sz = CanonicalCoast.z(source);
			for (int dz = -reach; dz <= reach; dz++) for (int dx = -reach; dx <= reach; dx++) {
				long xGap = Math.max(0, ((long) Math.abs(dx) - 1) * TILE - GRID);
				long zGap = Math.max(0, ((long) Math.abs(dz) - 1) * TILE - GRID);
				long lower = xGap * xGap + zGap * zGap;
				if (lower > radiusSquared) continue;
				long x = (long) (sx + dx) * TILE, z = (long) (sz + dz) * TILE;
				if (x < Integer.MIN_VALUE || x > Integer.MAX_VALUE - TILE + 1 || z < Integer.MIN_VALUE || z > Integer.MAX_VALUE - TILE + 1) continue;
				long tile = CanonicalCoast.pack((int) x, (int) z);
				long prior = bounds.get(tile);
				if (lower >= prior) continue;
				if (prior == Long.MAX_VALUE && (bounds.size() & 255) == 0) {
					workspace.accept(128L * (bounds.size() + 256L) + 64L * sources.size());
				}
				bounds.put(tile, lower);
			}
		}
		workspace.accept(128L * bounds.size() + 64L * sources.size());
		var queue = new ArrayList<Tile>(bounds.size());
		for (var entry : bounds.long2LongEntrySet()) {
			long key = entry.getLongKey();
			queue.add(new Tile(CanonicalCoast.x(key), CanonicalCoast.z(key), entry.getLongValue()));
		}
		queue.sort(Comparator.comparingLong(Tile::lower).thenComparingInt(Tile::x).thenComparingInt(Tile::z));
		return queue;
	}
}