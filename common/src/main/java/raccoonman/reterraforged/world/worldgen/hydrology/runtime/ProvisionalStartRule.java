package raccoonman.reterraforged.world.worldgen.hydrology.runtime;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.atomic.LongAdder;

import it.unimi.dsi.fastutil.longs.Long2IntOpenHashMap;
import it.unimi.dsi.fastutil.longs.LongArrayFIFOQueue;
import it.unimi.dsi.fastutil.longs.LongArrayList;
import it.unimi.dsi.fastutil.longs.LongOpenHashSet;
import org.jetbrains.annotations.Nullable;
import raccoonman.reterraforged.data.worldgen.preset.settings.fluvial.FluvialQuality;
import raccoonman.reterraforged.world.worldgen.hydrology.IslandDomainFingerprint;
import raccoonman.reterraforged.world.worldgen.hydrology.domain.DomainNotEnclosedException;
import raccoonman.reterraforged.world.worldgen.hydrology.domain.HydrologyBounds;
import raccoonman.reterraforged.world.worldgen.hydrology.domain.HydrologyDomainDescriptor;
import raccoonman.reterraforged.world.worldgen.hydrology.domain.HydrologyDomainId;
import raccoonman.reterraforged.world.worldgen.hydrology.domain.IslandDomainResolver;
import raccoonman.reterraforged.world.worldgen.hydrology.domain.TerrainSurfaceSampler;
import raccoonman.reterraforged.world.worldgen.hydrology.preparation.PreparationLattice;

/**
 * The provisional canonical start of {@link ProvisionalLandmassSource}, over any terrain sampler: the cluster of a coarse land
 * node on the bitmap, today's resolver from the cluster's nodes in ascending order, and resolved lands that share a node merged
 * into one landmass. A function of the sampler alone; it computes nothing.
 * <p>
 * Nothing here depends on the exploration quality: the resolver's limits and the "too large" test use one node budget, the
 * largest quality's. A landmass is named by the id the preparation gives a landmass whose smallest coarse land node is its
 * start, which is the id the preparation itself uses when it resolves from that start.
 */
final class ProvisionalStartRule {
	/** Steps of this many coarse nodes on either axis connect a cluster. */
	static final int CLUSTER_REACH = 3;
	/** A cluster of more coarse land nodes than this is not split: the request fails. */
	static final int MAX_CLUSTER_NODES = 2_000_000;
	/** The node budget whose limits decide what a landmass is and whether it is too large at all. */
	static final int IDENTITY_NODE_BUDGET = FluvialQuality.DETAILED.nodeBudget();

	// What the start's own resolve found, by which a node budget is tested against the landmass before anything is sampled.
	private record Size(int extentX, int extentZ, HydrologyBounds samplingBounds, int anchorX, int anchorZ) {
	}

	private final TerrainSurfaceSampler sampler;
	private final CoarseLandBitmap bitmap;
	private final long seed;
	private final IslandDomainFingerprint fingerprint;
	private final IslandDomainResolver.Config resolverConfig;
	private final ConcurrentHashMap<Long, Size> sizes = new ConcurrentHashMap<>();
	final LongAdder resolves = new LongAdder(), resolveNanos = new LongAdder();
	final LongAdder overlapNodes = new LongAdder(), escapedNodes = new LongAdder();
	final ConcurrentLinkedQueue<ProvisionalLandmassSource.Variants> variants = new ConcurrentLinkedQueue<>();

	/** @param fingerprint the domain fingerprint of the world's preset, as the editor's preparation has it */
	ProvisionalStartRule(TerrainSurfaceSampler sampler, long seed, IslandDomainFingerprint fingerprint) {
		this.sampler = sampler;
		this.seed = seed;
		this.fingerprint = fingerprint;
		this.resolverConfig = IslandDomainResolver.Config.production(IDENTITY_NODE_BUDGET);
		if (this.resolverConfig.coarseSpacing() != CoarseLandBitmap.SPACING) {
			throw new IllegalStateException("The resolver's coarse grid is not the bitmap's");
		}
		this.bitmap = new CoarseLandBitmap((blockX, blockZ) -> {
			TerrainSurfaceSampler.Sample sample = new TerrainSurfaceSampler.Sample();
			sampler.sample(blockX, blockZ, sample);
			return sample.land();
		});
	}

	/** The coarse land, tested as the resolver and the lattice test land. */
	CoarseLandBitmap bitmap() {
		return this.bitmap;
	}

	List<LandmassSource.Plan> locate(int gridX, int gridZ) {
		long[] cluster = this.cluster(gridX, gridZ);
		LongOpenHashSet inCluster = new LongOpenHashSet(cluster);
		LongOpenHashSet remaining = new LongOpenHashSet(cluster);
		LongOpenHashSet assigned = new LongOpenHashSet();
		IslandDomainResolver resolver = new IslandDomainResolver(this.resolverConfig);
		LongArrayList starts = new LongArrayList();
		List<long[]> lands = new ArrayList<>();
		List<LandmassSource.Refused> refusals = new ArrayList<>();
		List<Size> sizes = new ArrayList<>();
		for (long start : cluster) {
			if (!remaining.contains(start)) {
				continue;
			}
			long[] land;
			LandmassSource.Refused refusal = null;
			Size size = null;
			long begun = System.nanoTime();
			try {
				HydrologyDomainDescriptor domain = resolver.resolve(IslandDomainResolver.Request.create(this.seed, this.fingerprint,
					CoarseMask.unpackX(start) * CoarseLandBitmap.SPACING, CoarseMask.unpackZ(start) * CoarseLandBitmap.SPACING, this.sampler));
				land = domain.coarseLandMask();
				if (!PreparationLattice.plan(domain.samplingBounds(), domain.canonicalAnchorX(), domain.canonicalAnchorZ(), IDENTITY_NODE_BUDGET).enclosed()) {
					refusal = new LandmassSource.Refused("TOO_LARGE", "the landmass does not fit an enclosed lattice of " + IDENTITY_NODE_BUDGET + " nodes");
				} else {
					CoarseMask own = CoarseMask.of(land);
					size = new Size((own.maxX() - own.minX()) * CoarseLandBitmap.SPACING, (own.maxZ() - own.minZ()) * CoarseLandBitmap.SPACING, domain.samplingBounds(),
						domain.canonicalAnchorX(), domain.canonicalAnchorZ());
				}
			} catch (DomainNotEnclosedException tooLarge) {
				land = component(start, remaining);
				refusal = new LandmassSource.Refused("TOO_LARGE", tooLarge.getMessage());
			} catch (IslandDomainResolver.OceanGuardBandException unproved) {
				land = component(start, remaining);
				refusal = new LandmassSource.Refused("OCEAN_GUARD_BAND_UNPROVED", unproved.getMessage());
			} catch (IllegalStateException unresolved) {
				land = component(start, remaining);
				refusal = new LandmassSource.Refused("DOMAIN_UNRESOLVED", String.valueOf(unresolved.getMessage()));
			} finally {
				this.resolves.increment();
				this.resolveNanos.add(System.nanoTime() - begun);
			}
			for (long node : land) {
				if (!inCluster.contains(node)) {
					this.escapedNodes.increment();
				} else if (!assigned.add(node)) {
					this.overlapNodes.increment();
				}
				remaining.remove(node);
			}
			starts.add(start);
			lands.add(land);
			refusals.add(refusal);
			sizes.add(size);
		}
		// Lands that share a node are one landmass. Starts ascend, so a group's first member is its smallest start.
		int[] group = new int[lands.size()];
		Long2IntOpenHashMap holder = new Long2IntOpenHashMap();
		holder.defaultReturnValue(-1);
		for (int i = 0; i < group.length; i++) {
			group[i] = i;
			for (long node : lands.get(i)) {
				int earlier = holder.putIfAbsent(node, i);
				if (earlier >= 0) {
					int a = root(group, earlier), b = root(group, i);
					group[Math.max(a, b)] = Math.min(a, b);
				}
			}
		}
		List<LandmassSource.Plan> plans = new ArrayList<>();
		for (int i = 0; i < group.length; i++) {
			if (root(group, i) != i) {
				continue;
			}
			LongOpenHashSet union = new LongOpenHashSet(lands.get(i));
			int members = 1;
			for (int j = i + 1; j < group.length; j++) {
				if (root(group, j) == i) {
					union.addAll(LongArrayList.wrap(lands.get(j)));
					members++;
				}
			}
			if (members > 1) {
				this.variants.add(new ProvisionalLandmassSource.Variants(starts.getLong(i), members, lands.get(i).length, union.size()));
			}
			if (sizes.get(i) != null) {
				this.sizes.put(starts.getLong(i), sizes.get(i));
			}
			plans.add(new LandmassSource.Plan(this.id(starts.getLong(i)), starts.getLong(i), CoarseMask.of(union.toLongArray()), refusals.get(i)));
		}
		return plans;
	}

	/** The id of the landmass whose canonical start is the packed coarse node. */
	String id(long start) {
		return HydrologyDomainId.create(this.seed, this.fingerprint, CoarseMask.unpackX(start) * CoarseLandBitmap.SPACING,
			CoarseMask.unpackZ(start) * CoarseLandBitmap.SPACING, IslandDomainResolver.ALGORITHM_VERSION).value();
	}

	/**
	 * Why today's preparation cannot enclose the located landmass of this start with the node budget, or null when it can: its
	 * resolver stops at an extent that grows with the budget, and its lattice has no spacing coarser than 32 blocks.
	 */
	@Nullable
	String tooLargeFor(long start, int nodeBudget) {
		Size size = this.sizes.get(start);
		if (size == null) {
			return null;
		}
		int extent = IslandDomainResolver.Config.production(nodeBudget).maxExtentBlocks();
		if (size.extentX() > extent || size.extentZ() > extent) {
			return "its land spans " + Math.max(size.extentX(), size.extentZ()) + " blocks, more than the " + extent + " blocks a budget of " + nodeBudget
				+ " nodes resolves";
		}
		if (!PreparationLattice.plan(size.samplingBounds(), size.anchorX(), size.anchorZ(), nodeBudget).enclosed()) {
			return "it does not fit an enclosed lattice of " + nodeBudget + " nodes";
		}
		return null;
	}

	private static int root(int[] group, int index) {
		while (group[index] != index) {
			group[index] = group[group[index]];
			index = group[index];
		}
		return index;
	}

	// The coarse land nodes reachable from the node in steps of at most CLUSTER_REACH on either axis, ascending.
	private long[] cluster(int gridX, int gridZ) {
		if (!this.bitmap.land(gridX, gridZ)) {
			throw new IllegalArgumentException("The coarse node " + gridX + ", " + gridZ + " is not land");
		}
		LongOpenHashSet seen = new LongOpenHashSet();
		LongArrayFIFOQueue queue = new LongArrayFIFOQueue();
		long first = CoarseMask.pack(gridX, gridZ);
		seen.add(first);
		queue.enqueue(first);
		while (!queue.isEmpty()) {
			long node = queue.dequeueLong();
			int x = CoarseMask.unpackX(node), z = CoarseMask.unpackZ(node);
			for (int dz = -CLUSTER_REACH; dz <= CLUSTER_REACH; dz++) {
				for (int dx = -CLUSTER_REACH; dx <= CLUSTER_REACH; dx++) {
					long neighbor = CoarseMask.pack(x + dx, z + dz);
					if (seen.contains(neighbor) || !this.bitmap.land(x + dx, z + dz)) {
						continue;
					}
					if (seen.size() >= MAX_CLUSTER_NODES) {
						throw new LandmassUnavailableException("The land around " + gridX * CoarseLandBitmap.SPACING + ", " + gridZ * CoarseLandBitmap.SPACING
							+ " holds more than " + MAX_CLUSTER_NODES + " coarse nodes; the provisional start rule does not split it");
					}
					seen.add(neighbor);
					queue.enqueue(neighbor);
				}
			}
		}
		long[] nodes = seen.toLongArray();
		Arrays.sort(nodes);
		return nodes;
	}

	// The 4-connected part of the remaining nodes that holds the start.
	private static long[] component(long start, LongOpenHashSet remaining) {
		LongOpenHashSet seen = new LongOpenHashSet();
		LongArrayList found = new LongArrayList();
		LongArrayFIFOQueue queue = new LongArrayFIFOQueue();
		seen.add(start);
		queue.enqueue(start);
		while (!queue.isEmpty()) {
			long node = queue.dequeueLong();
			found.add(node);
			int x = CoarseMask.unpackX(node), z = CoarseMask.unpackZ(node);
			long[] neighbors = { CoarseMask.pack(x - 1, z), CoarseMask.pack(x + 1, z), CoarseMask.pack(x, z - 1), CoarseMask.pack(x, z + 1) };
			for (long neighbor : neighbors) {
				if (remaining.contains(neighbor) && seen.add(neighbor)) {
					queue.enqueue(neighbor);
				}
			}
		}
		return found.toLongArray();
	}
}
