package raccoonman.reterraforged.world.worldgen.hydrology.preparation;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.concurrent.CancellationException;
import java.util.function.BooleanSupplier;

import org.jetbrains.annotations.Nullable;

import net.minecraft.core.BlockPos;
import raccoonman.reterraforged.data.worldgen.preset.settings.fluvial.FluvialQuality;
import raccoonman.reterraforged.world.worldgen.cell.heightmap.Heightmap;
import raccoonman.reterraforged.world.worldgen.hydrology.ComputationProfile;
import raccoonman.reterraforged.world.worldgen.hydrology.IslandDomainFingerprint;
import raccoonman.reterraforged.world.worldgen.hydrology.domain.DomainNotEnclosedException;
import raccoonman.reterraforged.world.worldgen.hydrology.domain.CanonicalLandmassResolver;
import raccoonman.reterraforged.world.worldgen.hydrology.domain.FineDiscoveryLimitException;
import raccoonman.reterraforged.world.worldgen.hydrology.domain.GeodesicLandRegions;
import raccoonman.reterraforged.world.worldgen.hydrology.domain.HydrologyBounds;
import raccoonman.reterraforged.world.worldgen.hydrology.domain.HydrologyDomainDescriptor;
import raccoonman.reterraforged.world.worldgen.hydrology.domain.HydrologyDomainId;
import raccoonman.reterraforged.world.worldgen.hydrology.domain.IslandDomainResolver;
import raccoonman.reterraforged.world.worldgen.hydrology.domain.LandmassLimitException;
import raccoonman.reterraforged.world.worldgen.hydrology.domain.RefusedLand;
import raccoonman.reterraforged.world.worldgen.hydrology.domain.TerrainSurfaceSampler;
import raccoonman.reterraforged.world.worldgen.hydrology.preparation.FluvialPreparationResult.SkipReason;
import raccoonman.reterraforged.world.worldgen.hydrology.preparation.FluvialPreparationResult.SkippedCandidate;

final class PreparationDomains {
	private PreparationDomains() {
	}

	/** Single owner for both service entry points. The sampler must be safe for
	 * look-ahead. Pass the discovery count in the key, before dispatch truncation. */
	static CanonicalDiscovery discoverCanonical(TerrainSurfaceSampler sampler, BlockPos center, @Nullable BlockPos selectedSpawn,
		long seed, IslandDomainFingerprint fingerprint, LandmassPreparation preparation, FluvialQuality quality,
		ComputationProfile profile, BooleanSupplier cancelled, CanonicalSamplerScope.Request request)
		throws FluvialPreparationRefusedException {
		return CanonicalSamplerScope.run(preparation.topology(), request, checkpoint ->
			discoverCanonical((FluvialNeighborAnchorSampler) null, sampler, center, selectedSpawn, seed, fingerprint,
				preparation, quality, profile, request.key().islandCount(),
				() -> cancelled.getAsBoolean() || request.control().cancelled(), checkpoint));
	}

	static CanonicalDiscovery discoverCanonical(Heightmap heightmap, TerrainSurfaceSampler sampler, BlockPos center,
		@Nullable BlockPos selectedSpawn, long seed, IslandDomainFingerprint fingerprint, LandmassPreparation preparation,
		FluvialQuality quality, int maximum, BooleanSupplier cancelled) throws FluvialPreparationRefusedException {
		return discoverCanonical(heightmap, sampler, center, selectedSpawn, seed, fingerprint, preparation,
			quality, ComputationProfile.STANDARD, maximum, cancelled, () -> {});
	}

	static CanonicalDiscovery discoverCanonical(Heightmap heightmap, TerrainSurfaceSampler sampler, BlockPos center,
		@Nullable BlockPos selectedSpawn, long seed, IslandDomainFingerprint fingerprint, LandmassPreparation preparation,
		FluvialQuality quality, ComputationProfile profile, int maximum, BooleanSupplier cancelled, Runnable checkpoint)
		throws FluvialPreparationRefusedException {
		return discoverCanonical((FluvialNeighborAnchorSampler) null, sampler, center, selectedSpawn, seed, fingerprint, preparation, quality, profile, maximum, cancelled, checkpoint);
	}

	static CanonicalDiscovery discoverCanonical(FluvialNeighborAnchorSampler centers, TerrainSurfaceSampler sampler, BlockPos center,
		@Nullable BlockPos selectedSpawn, long seed, IslandDomainFingerprint fingerprint, LandmassPreparation preparation,
		FluvialQuality quality, int maximum, BooleanSupplier cancelled) throws FluvialPreparationRefusedException {
		return discoverCanonical(centers, sampler, center, selectedSpawn, seed, fingerprint, preparation, quality, maximum, cancelled, () -> {});
	}

	static CanonicalDiscovery discoverCanonical(FluvialNeighborAnchorSampler centers, TerrainSurfaceSampler sampler, BlockPos center,
		@Nullable BlockPos selectedSpawn, long seed, IslandDomainFingerprint fingerprint, LandmassPreparation preparation,
		FluvialQuality quality, int maximum, BooleanSupplier cancelled, Runnable checkpoint) throws FluvialPreparationRefusedException {
		return discoverCanonical(centers, sampler, center, selectedSpawn, seed, fingerprint, preparation,
			quality, ComputationProfile.STANDARD, maximum, cancelled, checkpoint);
	}

	/** cancelled is cancellation-only; checkpoint may await admission, but is never called from a shared-cache operation. */
	private static CanonicalDiscovery discoverCanonical(@Nullable FluvialNeighborAnchorSampler centers, TerrainSurfaceSampler sampler, BlockPos center,
		@Nullable BlockPos selectedSpawn, long seed, IslandDomainFingerprint fingerprint, LandmassPreparation preparation,
		FluvialQuality quality, ComputationProfile profile, int maximum, BooleanSupplier cancelled, Runnable checkpoint)
		throws FluvialPreparationRefusedException {
		Objects.requireNonNull(checkpoint);
		outerCheckpoint(cancelled, checkpoint);
		var costs = new DiscoveryCosts(preparation.topology());
		LandmassPreparation.GeometryScope scope;
		try {
			scope = preparation.geometryScope(new IslandDomainResolver.Request(seed, fingerprint, center.getX(), center.getZ(), sampler, cancelled, ignored -> {}));
		} catch (LandmassPreparation.HeapRefusal failure) {
			throw failure.domainFailure(quality, center);
		}
		var first = canonicalAt(scope, center, quality, costs, true);
		BlockPos firstAt = center;
		outerCheckpoint(cancelled, checkpoint);
		if (first instanceof CanonicalLandmassResolver.NotLand || selectedSpawn == null && first instanceof CanonicalLandmassResolver.Unowned) {
			BlockPos snapped = anchor(center, sampler, CanonicalLandmassResolver.COARSE_SPACING, 64, cancelled);
			outerCheckpoint(cancelled, checkpoint);
			firstAt = snapped;
			first = snapped == null ? CanonicalLandmassResolver.NotLand.INSTANCE : canonicalAt(scope, snapped, quality, costs, true);
			outerCheckpoint(cancelled, checkpoint);
		}
		HydrologyDomainDescriptor chosen = null;
		if (selectedSpawn == null) {
			// A searched spawn's landmass (SpawnLandmassRule).
			var today = first instanceof CanonicalLandmassResolver.Owned owned
				? new SpawnLandmassRule.Choice(firstAt.getX(), firstAt.getZ(), owned.descriptor().id().value()) : null;
			var choice = SpawnLandmassRule.choose(center.getX(), center.getZ(), today, sampler, (x, z) -> ownerAt(scope, x, z, quality, costs), cancelled);
			outerCheckpoint(cancelled, checkpoint);
			if (choice != null && (today == null || !choice.id().equals(today.id()))
				&& canonicalAt(scope, new BlockPos(choice.x(), 0, choice.z()), quality, costs, true) instanceof CanonicalLandmassResolver.Owned owned) {
				chosen = owned.descriptor();
			}
			outerCheckpoint(cancelled, checkpoint);
		}
		if (chosen == null && first instanceof CanonicalLandmassResolver.NotLand) {
			throw new FluvialPreparationRefusedException(FluvialPreparationRefusedException.Kind.NO_LAND_NEAR_SPAWN,
				"No land near the spawn within 64 coarse rings");
		}
		if (chosen == null && first instanceof CanonicalLandmassResolver.Unowned) throw FluvialPreparationRefusedException.spawnNotOnIsland(center.getX(), center.getZ());
		var spawn = first instanceof CanonicalLandmassResolver.Owned owned ? owned.descriptor() : chosen;
		var primary = chosen != null ? chosen : spawn;
		costs.primary(primary.id().value());
		if (selectedSpawn != null) {
			// A user-selected column can itself be the resolved search centre.
			var selected = firstAt.getX() == selectedSpawn.getX() && firstAt.getZ() == selectedSpawn.getZ()
				? first : canonicalAt(scope, selectedSpawn, quality, costs, true);
			outerCheckpoint(cancelled, checkpoint);
			if (selected instanceof CanonicalLandmassResolver.NotLand) throw FluvialPreparationRefusedException.spawnNotOnLand();
			if (!(selected instanceof CanonicalLandmassResolver.Owned owned) || !owned.descriptor().id().equals(spawn.id())) {
				throw FluvialPreparationRefusedException.spawnNotOnIsland(spawn.canonicalAnchorX(), spawn.canonicalAnchorZ());
			}
		}
		var rule = new LandmassPreparation.Named(quality);
		LandmassPreparation.Planning initial;
		try {
			initial = scope.plan(primary, rule, profile, true);
		} catch (LandmassPreparation.HeapRefusal failure) {
			throw failure.domainFailure(quality, new BlockPos(primary.canonicalAnchorX(), 0, primary.canonicalAnchorZ()));
		}
		outerCheckpoint(cancelled, checkpoint);
		if (initial instanceof LandmassPreparation.Refused refused) {
			throw FluvialPreparationRefusedException.canonical(refused, quality, primary.canonicalAnchorX(), primary.canonicalAnchorZ());
		}
		var firstPlan = (LandmassPreparation.Plan) initial;
		if (maximum == 1) return new CanonicalDiscovery(List.of(firstPlan), List.of(), costs.snapshot());
		if (centers == null) {
			return discoverCoastal(sampler, seed, fingerprint, preparation, rule, profile, maximum, cancelled, checkpoint, firstPlan, costs, scope.scope().coastlineSamples());
		}
		var neighbors = new ArrayList<HydrologyDomainDescriptor>();
		var plans = new HashMap<String, LandmassPreparation.Plan>();
		plans.put(primary.id().value(), firstPlan);
		Set<String> seen = new HashSet<>();
		seen.add(primary.id().value());
		var skipped = new ArrayList<SkippedCandidate>();
		Set<RefusedLand.Patch> refusedSeen = new HashSet<>();
		// Islands 2..N lie around the landmass the world starts on.
		var sampledCenters = centers.sample(primary, cancelled);
		outerCheckpoint(cancelled, checkpoint);
		for (int[] value : sampledCenters) {
			outerCheckpoint(cancelled, checkpoint);
			BlockPos point = new BlockPos(value[0], 0, value[1]);
			try {
				var result = canonicalAt(scope, point, quality, costs, false);
				if (result instanceof CanonicalLandmassResolver.NotLand) {
					point = anchor(point, sampler, CanonicalLandmassResolver.COARSE_SPACING, 8, cancelled);
					if (point == null) {
						skipped.add(new SkippedCandidate(value[0], value[1], null, SkipReason.NO_LAND_NEAR_CENTER, "No land near its centre"));
						continue;
					}
					result = canonicalAt(scope, point, quality, costs, false);
				}
				if (result instanceof CanonicalLandmassResolver.Unowned unowned) {
					skipped.add(new SkippedCandidate(point.getX(), point.getZ(), null, SkipReason.NO_OWNED_LAND,
						unowned.closed() == null ? "Unrepresented sub-resolution LAND has no canonical owner"
							: "Canonical unowned fine component: " + unowned.closed().areaBlocksSquared() + " square blocks"));
					continue;
				}
				if (!(result instanceof CanonicalLandmassResolver.Owned owned)) throw new IllegalStateException("Snapped LAND is no longer LAND");
				var descriptor = owned.descriptor();
				if (!seen.add(descriptor.id().value())) continue;
				var candidate = scope.plan(descriptor, rule, profile, false);
				if (candidate instanceof LandmassPreparation.Refused refused) {
					skipped.add(skippedNeighbor(descriptor, refused));
					continue;
				}
				neighbors.add(descriptor);
				plans.put(descriptor.id().value(), (LandmassPreparation.Plan) candidate);
			} catch (CancellationException stopping) {
				throw stopping;
			} catch (FluvialPreparationRefusedException | IllegalStateException | IllegalArgumentException unavailable) {
				if (unavailable instanceof FluvialPreparationRefusedException refusal && refusal.canonicalRefusal() != null
					&& refusal.canonicalRefusal().kind() == LandmassPreparation.FailureKind.TOO_LARGE) {
					// One skip per refused land, however many sampled centres reach it.
					if (firstReachOfRefusedLand(preparation, point, refusedSeen)) {
						skipped.add(new SkippedCandidate(point.getX(), point.getZ(), null, SkipReason.TOO_LARGE, overLimitDetail(refusal.canonicalRefusal())));
					}
					continue;
				}
				String detail = unavailable.getMessage() == null ? unavailable.toString() : unavailable.getMessage();
				if (unavailable instanceof FluvialPreparationRefusedException refusal && refusal.canonicalRefusal() != null) {
					detail = refusal.canonicalRefusal().kind() + "/" + refusal.scope() + ": " + detail;
				}
				skipped.add(new SkippedCandidate(value[0], value[1], null, SkipReason.DISCOVERY_FAILED, detail));
			} finally {
				outerCheckpoint(cancelled, checkpoint);
			}
		}
		var ranked = FluvialIslandSelector.rankOwned(primary, neighbors, maximum, cancelled,
			owner -> scope.admitted(() -> scope.scope().ownershipForDescriptor(owner)));
		int count = Math.min(maximum, ranked.size());
		for (var candidate : ranked.subList(count, ranked.size())) {
			var descriptor = candidate.domain();
			skipped.add(new SkippedCandidate(descriptor.canonicalAnchorX(), descriptor.canonicalAnchorZ(), descriptor.id().value(), SkipReason.REQUEST_LIMIT,
				"The requested limit of " + maximum + " islands was reached"));
		}
		return new CanonicalDiscovery(ranked.subList(0, count).stream().map(candidate -> plans.get(candidate.domain().id().value())).toList(), skipped, costs.snapshot());
	}

	private static CanonicalDiscovery discoverCoastal(TerrainSurfaceSampler sampler, long seed, IslandDomainFingerprint fingerprint,
		LandmassPreparation preparation, LandmassPreparation.Named rule, ComputationProfile profile, int maximum,
		BooleanSupplier cancelled, Runnable checkpoint, LandmassPreparation.Plan primary, DiscoveryCosts costs, int primaryCoastSamples) {
		var budget = new CoastalNeighborSearch.Budget(CoastalNeighborSearch.PRODUCTION, primaryCoastSamples);
		var metered = budget.wrap(sampler);
		var descriptor = primary.descriptor();
		var scope = preparation.neighborScope(new IslandDomainResolver.Request(seed, fingerprint, descriptor.canonicalAnchorX(),
			descriptor.canonicalAnchorZ(), metered, cancelled, ignored -> {}), budget);
		var owner = scope.scope();
		var plans = new HashMap<String, LandmassPreparation.Plan>();
		var skips = new ArrayList<SkippedCandidate>();
		var geometry = new CoastalNeighborSearch.Geometry() {
			@Override public raccoonman.reterraforged.world.worldgen.hydrology.domain.GeodesicLandRegion cached(int x, int z) {
				return owner.cachedRegionAt(x, z);
			}
			@Override public java.util.Optional<raccoonman.reterraforged.world.worldgen.hydrology.domain.GeodesicOwnership> close(int x, int z, Runnable onClosure) {
				var result = owner.ownershipAt(x, z, onClosure);
				costs.charge(result.map(value -> value.ownerAtFine(x / CanonicalLandmassResolver.CONNECTION_SPACING,
					z / CanonicalLandmassResolver.CONNECTION_SPACING)).map(value -> value.id().value()).orElse(null));
				return result;
			}
		};
		var search = scope.search(() -> CoastalNeighborSearch.search(descriptor, maximum - 1, metered, geometry, budget, scope::searchWorkspace,
			candidate -> {
				if (!candidate.hasGuardedOutlets()) {
					skips.add(new SkippedCandidate(candidate.canonicalAnchorX(), candidate.canonicalAnchorZ(), candidate.id().value(),
						SkipReason.NO_COASTAL_BASIN, "No represented coastal outlet has a wet exterior guard"));
					return false;
				}
				var planned = scope.plan(candidate, rule, profile, false);
				if (planned instanceof LandmassPreparation.Plan plan) {
					plans.put(candidate.id().value(), plan);
					return true;
				}
				skips.add(skippedNeighbor(candidate, (LandmassPreparation.Refused) planned));
				return false;
			}, failure -> LandmassPreparation.scopedRefusal(failure) != null, cancelled, checkpoint));
		var cohort = new ArrayList<LandmassPreparation.Plan>();
		cohort.add(primary);
		for (var candidate : search.candidates()) {
			var domain = candidate.domain();
			if (cohort.size() < maximum) cohort.add(plans.get(domain.id().value()));
			else skips.add(new SkippedCandidate(domain.canonicalAnchorX(), domain.canonicalAnchorZ(), domain.id().value(),
				SkipReason.REQUEST_LIMIT, "The requested limit of " + maximum + " islands was reached"));
		}
		return new CanonicalDiscovery(cohort, skips, costs.snapshot(), search);
	}

	// The canonical owner of LAND at a point for SpawnLandmassRule: an id, none, or null when a limit refused the land.
	private static @Nullable String ownerAt(LandmassPreparation.GeometryScope scope, int x, int z, FluvialQuality quality, DiscoveryCosts costs) {
		try {
			return canonicalAt(scope, new BlockPos(x, 0, z), quality, costs, false) instanceof CanonicalLandmassResolver.Owned owned ? owned.descriptor().id().value() : SpawnIsland.Owners.NONE;
		} catch (FluvialPreparationRefusedException refused) {
			return null;
		}
	}

	private static boolean firstReachOfRefusedLand(LandmassPreparation preparation, BlockPos point, Set<RefusedLand.Patch> seen) {
		var refused = preparation.topology().refused();
		List<RefusedLand.Patch> found = new ArrayList<>();
		for (RefusedLand.Grid grid : RefusedLand.Grid.values()) {
			var patch = refused.find(grid, CanonicalLandmassResolver.Limits.PRODUCTION, point.getX(), point.getZ());
			if (patch != null) found.add(patch);
		}
		if (found.stream().anyMatch(seen::contains)) return false;
		seen.addAll(found);
		return true;
	}

	static boolean canSkipAfterSolve(LandmassPreparation.Refused refused) {
		return refused.reproducible() && switch (refused.kind()) {
			case NO_COASTAL_BASIN, LAND_EXCLUDED, ISLAND_NOT_ENCLOSED, OCEAN_GUARD_BAND_UNPROVED,
				TOO_LARGE_FOR_BUDGET, TOO_LARGE, ADAPTIVE_SUPPORT_UNCERTIFIED -> true;
			default -> false;
		};
	}

	static SkippedCandidate skippedNeighbor(HydrologyDomainDescriptor domain, LandmassPreparation.Refused refused) {
		SkipReason reason = switch (refused.kind()) {
			case TOO_LARGE_FOR_BUDGET -> SkipReason.NEEDS_CUT_LATTICE;
			case FULL_MODE_TOO_LARGE -> SkipReason.FULL_MODE_TOO_LARGE;
			case TOO_LARGE -> SkipReason.TOO_LARGE;
			case NO_COASTAL_BASIN -> SkipReason.NO_COASTAL_BASIN;
			case LAND_EXCLUDED -> SkipReason.NO_OWNED_LAND;
			case ISLAND_NOT_ENCLOSED -> SkipReason.DOMAIN_NOT_ENCLOSED;
			case OCEAN_GUARD_BAND_UNPROVED -> SkipReason.OCEAN_GUARD_BAND_UNPROVED;
			case ADAPTIVE_SUPPORT_UNCERTIFIED -> SkipReason.ADAPTIVE_SUPPORT_UNCERTIFIED;
			default -> SkipReason.DISCOVERY_FAILED;
		};
		return new SkippedCandidate(domain.canonicalAnchorX(), domain.canonicalAnchorZ(), domain.id().value(), reason,
			reason == SkipReason.TOO_LARGE ? overLimitDetail(refused) : refused.kind() + ": " + refused.message());
	}

	private static String overLimitDetail(LandmassPreparation.Refused refused) {
		var fine = refused.fineDiscovery();
		return refused.kind() + ": " + refused.message() + (fine == null ? "" : " (fine discovery " + fine.reason() + " at " + fine.x() + ", " + fine.z() + ")");
	}

	private static CanonicalLandmassResolver.DetailedResult canonicalAt(LandmassPreparation.GeometryScope scope, BlockPos point,
		FluvialQuality quality, DiscoveryCosts costs, boolean required) throws FluvialPreparationRefusedException {
		CanonicalLandmassResolver.DetailedResult result = null;
		try {
			result = scope.admitted(() -> scope.scope().resolveDetailed(point.getX(), point.getZ()));
			if (result instanceof CanonicalLandmassResolver.Incomplete incomplete) {
				throw new FineDiscoveryLimitException(incomplete.reason(), CanonicalLandmassResolver.Limits.PRODUCTION, point.getX(), point.getZ());
			}
			return result;
		} catch (FineDiscoveryLimitException incomplete) {
			throw FluvialPreparationRefusedException.canonical(LandmassPreparation.Refused.of(incomplete), quality, point.getX(), point.getZ());
		} catch (LandmassLimitException tooLarge) {
			throw FluvialPreparationRefusedException.canonical(LandmassPreparation.Refused.of(tooLarge), quality, point.getX(), point.getZ());
		} catch (LandmassPreparation.HeapRefusal failure) {
			if (required) throw failure.domainFailure(quality, point);
			throw FluvialPreparationRefusedException.canonical(failure.outcome(), quality, point.getX(), point.getZ());
		} finally {
			costs.charge(result instanceof CanonicalLandmassResolver.Owned owned ? owned.descriptor().id().value() : null);
		}
	}

	/** Serial resolve deltas, including resolved-but-unselected ids. No-id search/skip work is charged to the primary id. */
	record CanonicalDiscovery(List<LandmassPreparation.Plan> plans, List<SkippedCandidate> skipped,
		Map<String, LandmassPreparation.GeodesicCost> geodesicCosts, @Nullable CoastalNeighborSearch.Result neighborSearch) {
		CanonicalDiscovery { plans = List.copyOf(plans); skipped = List.copyOf(skipped); geodesicCosts = Map.copyOf(geodesicCosts); }
		CanonicalDiscovery(List<LandmassPreparation.Plan> plans, List<SkippedCandidate> skipped,
			Map<String, LandmassPreparation.GeodesicCost> costs) { this(plans, skipped, costs, null); }
		CanonicalDiscovery(List<LandmassPreparation.Plan> plans, List<SkippedCandidate> skipped) { this(plans, skipped, Map.of()); }
		boolean neighborDiscoveryComplete() { return neighborSearch == null || neighborSearch.complete(); }
		LandmassPreparation.GeodesicCost unselectedGeodesicCost() {
			Set<String> selected = new HashSet<>();
			for (var plan : this.plans) selected.add(plan.descriptor().id().value());
			var total = LandmassPreparation.GeodesicCost.NONE;
			for (var entry : this.geodesicCosts.entrySet()) if (!selected.contains(entry.getKey())) total = plus(total, entry.getValue());
			return total;
		}
	}

	private static void outerCheckpoint(BooleanSupplier cancelled, Runnable checkpoint) {
		LatticeSampler.checkCancelled(cancelled);
		checkpoint.run();
		LatticeSampler.checkCancelled(cancelled);
	}

	private static LandmassPreparation.GeodesicCost plus(LandmassPreparation.GeodesicCost a, LandmassPreparation.GeodesicCost b) {
		return new LandmassPreparation.GeodesicCost(a.regionsBuilt() + b.regionsBuilt(), a.landTests() + b.landTests(),
			a.discoveryNanos() + b.discoveryNanos(), a.multisourceNanos() + b.multisourceNanos());
	}

	private static final class DiscoveryCosts {
		private final CanonicalLandmassResolver.SharedCache topology;
		private final Map<String, LandmassPreparation.GeodesicCost> costs = new LinkedHashMap<>();
		private GeodesicLandRegions.Stats charged;
		private LandmassPreparation.GeodesicCost pending = LandmassPreparation.GeodesicCost.NONE;
		private String primary;

		DiscoveryCosts(CanonicalLandmassResolver.SharedCache topology) { this.topology = topology; this.charged = topology.geodesicStats(); }
		void charge(@Nullable String id) {
			var after = this.topology.geodesicStats();
			var delta = new LandmassPreparation.GeodesicCost(after.buildCount() - this.charged.buildCount(), after.samples() - this.charged.samples(),
				after.discoveryNanos() - this.charged.discoveryNanos(), after.multisourceNanos() - this.charged.multisourceNanos());
			this.charged = after;
			String chargedId = id == null ? this.primary : id;
			if (chargedId == null) this.pending = plus(this.pending, delta);
			else this.costs.merge(chargedId, delta, PreparationDomains::plus);
		}
		void primary(String id) {
			this.primary = id;
			this.costs.merge(id, this.pending, PreparationDomains::plus);
			this.pending = LandmassPreparation.GeodesicCost.NONE;
		}
		Map<String, LandmassPreparation.GeodesicCost> snapshot() { return Map.copyOf(this.costs); }
	}

	static BlockPos anchor(BlockPos center, TerrainSurfaceSampler sampler, int spacing, int rings, BooleanSupplier cancelled) {
		int ox = Math.floorDiv(center.getX(), spacing);
		int oz = Math.floorDiv(center.getZ(), spacing);
		var scratch = new TerrainSurfaceSampler.Sample();
		for (int ring = 0; ring <= rings; ring++) {
			LatticeSampler.checkCancelled(cancelled);
			BlockPos best = null;
			long distance = Long.MAX_VALUE;
			for (int dz = -ring; dz <= ring; dz++) {
				boolean edge = Math.abs(dz) == ring;
				for (int dx = -ring; dx <= ring; dx += edge ? 1 : 2 * ring) {
					int x = Math.multiplyExact(ox + dx, spacing);
					int z = Math.multiplyExact(oz + dz, spacing);
					long deltaX = (long) x - center.getX();
					long deltaZ = (long) z - center.getZ();
					long squared = deltaX * deltaX + deltaZ * deltaZ;
					if (squared >= distance) continue;
					sampler.sample(x, z, scratch);
					if (scratch.land()) {
						best = new BlockPos(x, 0, z);
						distance = squared;
					}
				}
			}
			if (best != null) return best;
		}
		return null;
	}

	static List<Domain> discover(Heightmap heightmap, TerrainSurfaceSampler sampler, BlockPos anchor, long seed,
		IslandDomainFingerprint fingerprint, IslandDomainResolver.Config config, int budget, int maximum,
		BooleanSupplier cancelled) throws FluvialPreparationRefusedException {
		return discoverWithSkips(heightmap, sampler, anchor, seed, fingerprint, config, budget, maximum, cancelled).domains();
	}

	static Discovery discoverWithSkips(Heightmap heightmap, TerrainSurfaceSampler sampler, BlockPos anchor, long seed,
		IslandDomainFingerprint fingerprint, IslandDomainResolver.Config config, int budget, int maximum,
		BooleanSupplier cancelled) throws FluvialPreparationRefusedException {
		return discoverWithSkips(FluvialNeighborAnchorSampler.nearestCenter((x, z) -> heightmap.continent().getNearestCenter(x, z)),
			sampler, anchor, seed, fingerprint, config, budget, maximum, cancelled);
	}

	static Discovery discoverWithSkips(FluvialNeighborAnchorSampler centers, TerrainSurfaceSampler sampler, BlockPos anchor, long seed,
		IslandDomainFingerprint fingerprint, IslandDomainResolver.Config config, int budget, int maximum,
		BooleanSupplier cancelled) throws FluvialPreparationRefusedException {
		var resolver = new IslandDomainResolver(config);
		HydrologyDomainDescriptor spawn;
		try {
			spawn = resolve(resolver, sampler, anchor, seed, fingerprint, cancelled);
		} catch (DomainNotEnclosedException cut) {
			return new Discovery(List.of(new Domain(HydrologyDomainId.create(seed, fingerprint, anchor.getX(), anchor.getZ(),
				IslandDomainResolver.ALGORITHM_VERSION).value(), anchor.getX(), anchor.getZ(), config.coarseSpacing(), null, new long[0])), List.of());
		} catch (IslandDomainResolver.OceanGuardBandException unproved) {
			throw FluvialPreparationRefusedException.oceanGuardBandUnproved(unproved);
		}

		Domain first = Domain.forPreparation(spawn, budget);
		if (maximum == 1 || !first.plan(budget).enclosed()) return new Discovery(List.of(first), List.of());
		var neighbors = new ArrayList<HydrologyDomainDescriptor>();
		var cutNeighbors = new ArrayList<HydrologyDomainDescriptor>();
		var skipped = new ArrayList<SkippedCandidate>();
		Set<Long> skippedAnchors = new HashSet<>();
		for (int[] center : centers.sample(spawn, cancelled)) {
			LatticeSampler.checkCancelled(cancelled);
			BlockPos snapped = anchor(new BlockPos(center[0], 0, center[1]), sampler, config.coarseSpacing(), 8, cancelled);
			if (snapped == null) {
				skipped.add(new SkippedCandidate(center[0], center[1], null, SkipReason.NO_LAND_NEAR_CENTER, "No land near its centre"));
				continue;
			}
			if (spawn.containsCoarseLand(snapped.getX(), snapped.getZ())
				|| neighbors.stream().anyMatch(known -> known.containsCoarseLand(snapped.getX(), snapped.getZ()))) continue;
			try {
				var domain = resolve(resolver, sampler, snapped, seed, fingerprint, cancelled);
				if (Domain.of(domain).plan(budget).enclosed()) {
					neighbors.add(domain);
				} else if (cutNeighbors.stream().noneMatch(known -> known.containsCoarseLand(snapped.getX(), snapped.getZ()))) {
					cutNeighbors.add(domain);
					skipped.add(new SkippedCandidate(snapped.getX(), snapped.getZ(), domain.id().value(), SkipReason.NEEDS_CUT_LATTICE,
						"The island does not fit in an enclosed lattice at this quality"));
				}
			} catch (CancellationException stopping) {
				throw stopping;
			} catch (IllegalStateException | IllegalArgumentException unavailable) {
				if (skippedAnchors.add(snapped.asLong())) {
					SkipReason reason = unavailable instanceof DomainNotEnclosedException ? SkipReason.DOMAIN_NOT_ENCLOSED
						: unavailable instanceof IslandDomainResolver.OceanGuardBandException ? SkipReason.OCEAN_GUARD_BAND_UNPROVED : SkipReason.DISCOVERY_FAILED;
					String detail = unavailable.getMessage() == null ? unavailable.toString() : unavailable.getMessage();
					skipped.add(new SkippedCandidate(snapped.getX(), snapped.getZ(), null, reason, detail));
				}
			}
		}
		List<FluvialIslandSelector.Candidate> ranked = FluvialIslandSelector.rank(spawn, neighbors, maximum, cancelled);
		int count = Math.min(maximum, ranked.size());
		for (var candidate : ranked.subList(count, ranked.size())) {
			var domain = candidate.domain();
			skipped.add(new SkippedCandidate(domain.canonicalAnchorX(), domain.canonicalAnchorZ(), Domain.forPreparation(domain, budget).id(), SkipReason.REQUEST_LIMIT,
				"The requested limit of " + maximum + " islands was reached"));
		}
		return new Discovery(ranked.subList(0, count).stream().map(candidate -> Domain.forPreparation(candidate.domain(), budget)).toList(), skipped);
	}

	private static HydrologyDomainDescriptor resolve(IslandDomainResolver resolver, TerrainSurfaceSampler sampler, BlockPos anchor,
		long seed, IslandDomainFingerprint fingerprint, BooleanSupplier cancelled) {
		return resolver.resolve(new IslandDomainResolver.Request(seed, fingerprint, anchor.getX(), anchor.getZ(), sampler,
			cancelled, ignored -> {}));
	}

	record Discovery(List<Domain> domains, List<SkippedCandidate> skipped) {
		Discovery {
			domains = List.copyOf(domains);
			skipped = List.copyOf(skipped);
		}
	}

	record Domain(String id, int anchorX, int anchorZ, int coarseSpacing, HydrologyBounds bounds, long[] coarseLand) {
		static Domain of(HydrologyDomainDescriptor domain) {
			return new Domain(domain.id().value(), domain.canonicalAnchorX(), domain.canonicalAnchorZ(), domain.coarseSpacing(),
				domain.samplingBounds(), domain.coarseLandMask());
		}

		/** With the format break, enclosed preparation identifies the island by land while keeping the actual discovery anchor. */
		static Domain forPreparation(HydrologyDomainDescriptor descriptor, int budget) {
			Domain domain = of(descriptor);
			if (!domain.plan(budget).enclosed()) return domain;
			long first = domain.coarseLand[0];
			int x = Math.multiplyExact(HydrologyDomainDescriptor.unpackX(first), domain.coarseSpacing);
			int z = Math.multiplyExact(HydrologyDomainDescriptor.unpackZ(first), domain.coarseSpacing);
			String id = HydrologyDomainId.create(descriptor.seed(), descriptor.presetFingerprint(), x, z, descriptor.algorithmVersion()).value();
			return new Domain(id, domain.anchorX, domain.anchorZ, domain.coarseSpacing, domain.bounds, domain.coarseLand);
		}

		PreparationLattice plan(int budget) {
			return PreparationLattice.plan(this.bounds, this.anchorX, this.anchorZ, budget);
		}
	}
}
