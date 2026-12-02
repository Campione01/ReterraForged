package raccoonman.reterraforged.world.worldgen.hydrology.domain;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.concurrent.CancellationException;
import java.util.function.BooleanSupplier;
import java.util.function.Consumer;

import raccoonman.reterraforged.data.worldgen.preset.settings.fluvial.FluvialQuality;
import raccoonman.reterraforged.world.worldgen.hydrology.IslandDomainFingerprint;

public final class IslandDomainResolver {
	public static final int ALGORITHM_VERSION = 2;
	/** Maximum distinct block positions admitted to the memo in one resolve. */
	public static final int DEFAULT_MEMO_CAPACITY = 262_144;
	private static final int[][] NEIGHBORS_8 = {
		{ -1, -1 }, { 0, -1 }, { 1, -1 },
		{ -1, 0 }, { 1, 0 },
		{ -1, 1 }, { 0, 1 }, { 1, 1 }
	};
	private static final int[][] NEIGHBORS_4 = {
		{ 0, -1 }, { -1, 0 }, { 1, 0 }, { 0, 1 }
	};

	private final Config config;
	private final int memoCapacity;

	public IslandDomainResolver(Config config) {
		this(config, DEFAULT_MEMO_CAPACITY);
	}

	/** A smaller admission limit is useful for comparisons; zero bypasses the memo entirely. */
	public IslandDomainResolver(Config config, int memoCapacity) {
		if (memoCapacity < 0 || memoCapacity > DEFAULT_MEMO_CAPACITY) {
			throw new IllegalArgumentException("Resolver memo capacity must be between 0 and " + DEFAULT_MEMO_CAPACITY);
		}
		this.config = config;
		this.memoCapacity = memoCapacity;
	}

	public HydrologyDomainDescriptor resolve(Request request) {
		checkCancelled(request.cancelled());
		if (this.memoCapacity > 0) {
			request = new Request(request.seed(), request.presetFingerprint(), request.anchorX(), request.anchorZ(),
				new TerrainSampleMemo(request.sampler(), this.memoCapacity), request.cancelled(), request.progress());
		}
		TerrainSurfaceSampler.Sample scratch = new TerrainSurfaceSampler.Sample();
		int anchorGridX = Math.floorDiv(request.anchorX(), this.config.coarseSpacing());
		int anchorGridZ = Math.floorDiv(request.anchorZ(), this.config.coarseSpacing());
		long canonicalAnchor = HydrologyDomainDescriptor.pack(anchorGridX, anchorGridZ);
		int canonicalX = Math.multiplyExact(anchorGridX, this.config.coarseSpacing());
		int canonicalZ = Math.multiplyExact(anchorGridZ, this.config.coarseSpacing());
		if (!land(request.sampler(), canonicalAnchor, scratch, this.config.coarseSpacing())) {
			throw new IllegalArgumentException("IslandDomainResolver requires an anchor that is inside the target island");
		}

		Set<Long> land = new HashSet<>();
		Set<Long> ocean = new HashSet<>();
		ArrayDeque<Long> queue = new ArrayDeque<>();
		land.add(canonicalAnchor);
		queue.add(canonicalAnchor);
		LandExtent extent = new LandExtent(canonicalX, canonicalZ);
		int guardPass = 0;
		while (true) {
			floodLand(request, scratch, land, ocean, queue, extent);
			request.progress().accept(new Progress(Phase.COARSE_SCAN, land.size(), land.size() + ocean.size()));
			List<Long> guardLand = discoverGuardLand(request, scratch, land, ocean);
			List<Long> connectedGuardLand = connectedGuardLand(request, scratch, land, guardLand);
			if (connectedGuardLand.isEmpty()) {
				break;
			}
			for (long node : connectedGuardLand) {
				checkCancelled(request.cancelled());
				ocean.remove(node);
				if (land.add(node)) {
					extent.include(node, land.size());
					queue.addLast(node);
				}
			}
			if (++guardPass > this.config.maxGuardPasses()) {
				if (this.config.coarseOnly()) {
					throw extent.notEnclosed(land.size(), "the ocean guard band did not converge");
				}
				throw new IllegalStateException("Island domain did not converge to a closed ocean guard band");
			}
		}

		long[] coarseLand = sorted(land);
		long[] coastline;
		long[] outlets;
		HydrologyBounds landBounds;
		if (this.config.coarseOnly()) {
			coastline = new long[0];
			outlets = new long[0];
			landBounds = extent.bounds().expand(this.config.coarseSpacing());
		} else {
			Refinement refinement = refineCoast(request, scratch, land, ocean);
			coastline = sorted(refinement.coastline());
			outlets = sorted(refinement.outlets());
			landBounds = refinement.landBounds();
		}
		HydrologyBounds samplingBounds = landBounds.expand(Math.multiplyExact(this.config.coarseSpacing(), this.config.oceanGuardCells()));
		int algorithmVersion = this.config.coarseOnly() ? ALGORITHM_VERSION : 1;
		HydrologyDomainId id = HydrologyDomainId.create(request.seed(), request.presetFingerprint(), canonicalX, canonicalZ, algorithmVersion);
		long contentHash = HydrologyDomainIntegrity.hash(
			request.seed(), request.presetFingerprint().value(), algorithmVersion, canonicalX, canonicalZ,
			landBounds, samplingBounds, this.config.coarseSpacing(), this.config.refinementSpacing(), this.config.oceanGuardCells(),
			coarseLand, coastline, outlets
		);
		request.progress().accept(new Progress(Phase.COMPLETE, land.size(), land.size() + ocean.size()));
		return new HydrologyDomainDescriptor(
			id,
			request.seed(),
			request.presetFingerprint(),
			algorithmVersion,
			canonicalX,
			canonicalZ,
			landBounds,
			samplingBounds,
			this.config.coarseSpacing(),
			this.config.refinementSpacing(),
			this.config.oceanGuardCells(),
			coarseLand,
			coastline,
			outlets,
			contentHash
		);
	}

	private void floodLand(Request request, TerrainSurfaceSampler.Sample scratch, Set<Long> land, Set<Long> ocean, ArrayDeque<Long> queue,
		LandExtent extent) {
		while (!queue.isEmpty()) {
			checkCancelled(request.cancelled());
			long current = queue.removeFirst();
			long currentContinent = continentCell(request.sampler(), current, scratch, this.config.coarseSpacing());
			int x = HydrologyDomainDescriptor.unpackX(current);
			int z = HydrologyDomainDescriptor.unpackZ(current);
			for (int[] offset : NEIGHBORS_4) {
				checkCancelled(request.cancelled());
				long neighbor = HydrologyDomainDescriptor.pack(x + offset[0], z + offset[1]);
				if (land.contains(neighbor) || ocean.contains(neighbor)) {
					continue;
				}
				if (land(request.sampler(), neighbor, scratch, this.config.coarseSpacing())) {
					long neighborContinent = HydrologyDomainDescriptor.pack(scratch.continentCellX(), scratch.continentCellZ());
					if (neighborContinent == currentContinent || locallyConnected(request, scratch, land, neighbor)) {
						land.add(neighbor);
						extent.include(neighbor, land.size());
						queue.addLast(neighbor);
					} else {
						ocean.add(neighbor);
					}
				} else {
					ocean.add(neighbor);
				}
				checkNodeBudget(land.size() + ocean.size());
			}
		}
	}

	private List<Long> discoverGuardLand(Request request, TerrainSurfaceSampler.Sample scratch, Set<Long> land, Set<Long> ocean) {
		Set<Long> visitedOcean = new HashSet<>(ocean);
		Set<Long> frontier = new HashSet<>(ocean);
		List<Long> discovered = new ArrayList<>();
		for (int layer = 1; layer < this.config.oceanGuardCells(); layer++) {
			Set<Long> next = new HashSet<>();
			for (long node : frontier) {
				checkCancelled(request.cancelled());
				int x = HydrologyDomainDescriptor.unpackX(node);
				int z = HydrologyDomainDescriptor.unpackZ(node);
				for (int[] offset : NEIGHBORS_8) {
					checkCancelled(request.cancelled());
					long neighbor = HydrologyDomainDescriptor.pack(x + offset[0], z + offset[1]);
					if (land.contains(neighbor) || visitedOcean.contains(neighbor) || next.contains(neighbor)) {
						continue;
					}
					if (land(request.sampler(), neighbor, scratch, this.config.coarseSpacing())) {
						discovered.add(neighbor);
					} else {
						next.add(neighbor);
					}
					checkNodeBudget(land.size() + visitedOcean.size() + next.size() + discovered.size());
				}
			}
			visitedOcean.addAll(next);
			frontier = next;
		}
		ocean.addAll(visitedOcean);
		ocean.addAll(discovered);
		return discovered;
	}

	private List<Long> connectedGuardLand(Request request, TerrainSurfaceSampler.Sample scratch, Set<Long> coarseLand, List<Long> guardLand) {
		List<Long> connected = new ArrayList<>();
		for (long candidate : guardLand) {
			checkCancelled(request.cancelled());
			if (locallyConnected(request, scratch, coarseLand, candidate)) {
				connected.add(candidate);
			}
		}
		return connected;
	}

	private boolean locallyConnected(Request request, TerrainSurfaceSampler.Sample scratch, Set<Long> coarseLand, long candidate) {
		int spacing = this.config.coarseSpacing() / 2;
		while (spacing >= this.config.refinementSpacing() && spacing > 0) {
			LocalConnection connection = classifyLocalConnection(request, scratch, coarseLand, candidate, spacing);
			if (connection == LocalConnection.SEPARATED) {
				return false;
			}
			if (spacing == this.config.refinementSpacing()) {
				if (connection == LocalConnection.CONNECTED || connection == LocalConnection.AMBIGUOUS_SAME_CONTINENT
					|| (connection == LocalConnection.AMBIGUOUS && this.config.joinAmbiguous())) {
					return true;
				}
				int x = HydrologyDomainDescriptor.unpackX(candidate) * this.config.coarseSpacing();
				int z = HydrologyDomainDescriptor.unpackZ(candidate) * this.config.coarseSpacing();
				throw new OceanGuardBandException(x, z, spacing);
			}
			int nextSpacing = spacing / 2;
			if (nextSpacing < this.config.refinementSpacing() || nextSpacing % this.config.refinementSpacing() != 0) {
				throw new IllegalStateException("Island domain refinement cannot reach configured spacing " + this.config.refinementSpacing());
			}
			spacing = nextSpacing;
		}
		throw new IllegalStateException("Island domain has no valid local refinement level");
	}

	private LocalConnection classifyLocalConnection(Request request, TerrainSurfaceSampler.Sample scratch, Set<Long> coarseLand, long candidate, int spacing) {
		int coarse = this.config.coarseSpacing();
		int candidateX = Math.multiplyExact(HydrologyDomainDescriptor.unpackX(candidate), coarse);
		int candidateZ = Math.multiplyExact(HydrologyDomainDescriptor.unpackZ(candidate), coarse);
		int radius = Math.multiplyExact(coarse, this.config.oceanGuardCells() + 1);
		int minX = Math.floorDiv(candidateX - radius, spacing);
		int minZ = Math.floorDiv(candidateZ - radius, spacing);
		int maxX = Math.floorDiv(candidateX + radius, spacing);
		int maxZ = Math.floorDiv(candidateZ + radius, spacing);
		Set<Long> localLand = new HashSet<>();
		Set<Long> targetSeeds = new HashSet<>();
		for (int gridZ = minZ; gridZ <= maxZ; gridZ++) {
			for (int gridX = minX; gridX <= maxX; gridX++) {
				checkCancelled(request.cancelled());
				long node = HydrologyDomainDescriptor.pack(gridX, gridZ);
				if (!land(request.sampler(), node, scratch, spacing)) {
					continue;
				}
				localLand.add(node);
				int blockX = Math.multiplyExact(gridX, spacing);
				int blockZ = Math.multiplyExact(gridZ, spacing);
				int coarseGridX = Math.floorDiv(blockX + coarse / 2, coarse);
				int coarseGridZ = Math.floorDiv(blockZ + coarse / 2, coarse);
				if (coarseLand.contains(HydrologyDomainDescriptor.pack(coarseGridX, coarseGridZ))) {
					targetSeeds.add(node);
				}
			}
		}
		checkNodeBudget(localLand.size());
		long candidateNode = HydrologyDomainDescriptor.pack(Math.floorDiv(candidateX, spacing), Math.floorDiv(candidateZ, spacing));
		if (!localLand.contains(candidateNode)) {
			return LocalConnection.SEPARATED;
		}

		Set<Long> targetComponent = new HashSet<>();
		for (long seed : targetSeeds) {
			if (localLand.contains(seed) && !targetComponent.contains(seed)) {
				floodLocalComponent(seed, localLand, request.cancelled(), targetComponent);
			}
		}
		Set<Long> candidateComponent = floodLocalComponent(candidateNode, localLand, request.cancelled());
		for (long node : candidateComponent) {
			if (targetComponent.contains(node)) {
				return LocalConnection.CONNECTED;
			}
		}
		int requiredOceanCells = this.config.oceanGuardCells();
		for (long node : candidateComponent) {
			checkCancelled(request.cancelled());
			int x = HydrologyDomainDescriptor.unpackX(node);
			int z = HydrologyDomainDescriptor.unpackZ(node);
			long candidateContinent = continentCell(request.sampler(), node, scratch, spacing);
			for (int dz = -requiredOceanCells; dz <= requiredOceanCells; dz++) {
				for (int dx = -requiredOceanCells; dx <= requiredOceanCells; dx++) {
					long target = HydrologyDomainDescriptor.pack(x + dx, z + dz);
					if (targetComponent.contains(target)) {
						long targetContinent = continentCell(request.sampler(), target, scratch, spacing);
						return candidateContinent == targetContinent ? LocalConnection.AMBIGUOUS_SAME_CONTINENT : LocalConnection.AMBIGUOUS;
					}
				}
			}
		}
		return LocalConnection.SEPARATED;
	}

	private static Set<Long> floodLocalComponent(long start, Set<Long> localLand, BooleanSupplier cancelled) {
		Set<Long> component = new HashSet<>();
		floodLocalComponent(start, localLand, cancelled, component);
		return component;
	}

	private static void floodLocalComponent(long start, Set<Long> localLand, BooleanSupplier cancelled, Set<Long> component) {
		ArrayDeque<Long> queue = new ArrayDeque<>();
		component.add(start);
		queue.add(start);
		while (!queue.isEmpty()) {
			checkCancelled(cancelled);
			long current = queue.removeFirst();
			int x = HydrologyDomainDescriptor.unpackX(current);
			int z = HydrologyDomainDescriptor.unpackZ(current);
			for (int[] offset : NEIGHBORS_4) {
				long neighbor = HydrologyDomainDescriptor.pack(x + offset[0], z + offset[1]);
				if (localLand.contains(neighbor) && component.add(neighbor)) {
					queue.addLast(neighbor);
				}
			}
		}
	}

	private Refinement refineCoast(Request request, TerrainSurfaceSampler.Sample scratch, Set<Long> coarseLand, Set<Long> coarseOcean) {
		Set<Long> boundaryCells = new HashSet<>();
		int minX = Integer.MAX_VALUE;
		int minZ = Integer.MAX_VALUE;
		int maxX = Integer.MIN_VALUE;
		int maxZ = Integer.MIN_VALUE;
		for (long node : coarseLand) {
			int gridX = HydrologyDomainDescriptor.unpackX(node);
			int gridZ = HydrologyDomainDescriptor.unpackZ(node);
			int blockX = Math.multiplyExact(gridX, this.config.coarseSpacing());
			int blockZ = Math.multiplyExact(gridZ, this.config.coarseSpacing());
			minX = Math.min(minX, blockX);
			minZ = Math.min(minZ, blockZ);
			maxX = Math.max(maxX, blockX);
			maxZ = Math.max(maxZ, blockZ);
			for (int[] offset : NEIGHBORS_8) {
				if (coarseOcean.contains(HydrologyDomainDescriptor.pack(gridX + offset[0], gridZ + offset[1]))) {
					boundaryCells.add(node);
					break;
				}
			}
		}

		Set<Long> fineLandCandidates = new HashSet<>();
		Set<Long> fineOcean = new HashSet<>();
		int half = this.config.coarseSpacing() / 2;
		int fine = this.config.refinementSpacing();
		for (long coarse : boundaryCells) {
			checkCancelled(request.cancelled());
			int centerX = Math.multiplyExact(HydrologyDomainDescriptor.unpackX(coarse), this.config.coarseSpacing());
			int centerZ = Math.multiplyExact(HydrologyDomainDescriptor.unpackZ(coarse), this.config.coarseSpacing());
			for (int z = centerZ - half - fine; z <= centerZ + half + fine; z += fine) {
				for (int x = centerX - half - fine; x <= centerX + half + fine; x += fine) {
					long sample = HydrologyDomainDescriptor.pack(x, z);
					if (fineLandCandidates.contains(sample) || fineOcean.contains(sample)) {
						continue;
					}
					request.sampler().sample(x, z, scratch);
					if (scratch.land()) {
						fineLandCandidates.add(sample);
					} else {
						fineOcean.add(sample);
					}
				}
			}
		}

		Set<Long> fineLand = new HashSet<>();
		ArrayDeque<Long> fineQueue = new ArrayDeque<>();
		for (long node : fineLandCandidates) {
			int x = HydrologyDomainDescriptor.unpackX(node);
			int z = HydrologyDomainDescriptor.unpackZ(node);
			long coarse = HydrologyDomainDescriptor.pack(
				Math.floorDiv(x + this.config.coarseSpacing() / 2, this.config.coarseSpacing()),
				Math.floorDiv(z + this.config.coarseSpacing() / 2, this.config.coarseSpacing())
			);
			if (coarseLand.contains(coarse) && fineLand.add(node)) {
				fineQueue.addLast(node);
			}
		}
		while (!fineQueue.isEmpty()) {
			checkCancelled(request.cancelled());
			long current = fineQueue.removeFirst();
			int x = HydrologyDomainDescriptor.unpackX(current);
			int z = HydrologyDomainDescriptor.unpackZ(current);
			for (int[] offset : NEIGHBORS_4) {
				long neighbor = HydrologyDomainDescriptor.pack(x + offset[0] * fine, z + offset[1] * fine);
				if (fineLandCandidates.contains(neighbor) && fineLand.add(neighbor)) {
					fineQueue.addLast(neighbor);
				}
			}
		}
		for (long node : fineLand) {
			int x = HydrologyDomainDescriptor.unpackX(node);
			int z = HydrologyDomainDescriptor.unpackZ(node);
			minX = Math.min(minX, x);
			minZ = Math.min(minZ, z);
			maxX = Math.max(maxX, x);
			maxZ = Math.max(maxZ, z);
		}

		Set<Long> coastline = new HashSet<>();
		Set<Long> outlets = new HashSet<>();
		for (long node : fineLand) {
			int x = HydrologyDomainDescriptor.unpackX(node);
			int z = HydrologyDomainDescriptor.unpackZ(node);
			for (int[] offset : NEIGHBORS_4) {
				long neighbor = HydrologyDomainDescriptor.pack(x + offset[0] * fine, z + offset[1] * fine);
				if (fineOcean.contains(neighbor)) {
					coastline.add(node);
					outlets.add(neighbor);
				}
			}
		}
		request.progress().accept(new Progress(Phase.COAST_REFINEMENT, fineLand.size(), fineLand.size() + fineOcean.size()));
		if (minX == Integer.MAX_VALUE) {
			throw new IllegalStateException("Island refinement produced no land samples");
		}
		return new Refinement(new HydrologyBounds(minX, minZ, maxX, maxZ), coastline, outlets);
	}

	private static long continentCell(TerrainSurfaceSampler sampler, long node, TerrainSurfaceSampler.Sample scratch, int spacing) {
		int x = Math.multiplyExact(HydrologyDomainDescriptor.unpackX(node), spacing);
		int z = Math.multiplyExact(HydrologyDomainDescriptor.unpackZ(node), spacing);
		sampler.sample(x, z, scratch);
		return HydrologyDomainDescriptor.pack(scratch.continentCellX(), scratch.continentCellZ());
	}

	private static boolean land(TerrainSurfaceSampler sampler, long node, TerrainSurfaceSampler.Sample scratch, int spacing) {
		int x = Math.multiplyExact(HydrologyDomainDescriptor.unpackX(node), spacing);
		int z = Math.multiplyExact(HydrologyDomainDescriptor.unpackZ(node), spacing);
		sampler.sample(x, z, scratch);
		return scratch.land();
	}

	private static long[] sorted(Set<Long> values) {
		long[] result = new long[values.size()];
		int index = 0;
		for (long value : values) result[index++] = value;
		Arrays.sort(result);
		return result;
	}

	private void checkNodeBudget(int nodes) {
		if (nodes > this.config.maxClassifiedNodes()) {
			throw new IllegalStateException("Island domain exceeds configured safety budget of " + this.config.maxClassifiedNodes() + " coarse nodes");
		}
	}

	private static void checkCancelled(BooleanSupplier cancelled) {
		if (cancelled.getAsBoolean()) {
			throw new CancellationException("Island domain discovery was cancelled");
		}
	}

	public record Config(int coarseSpacing, int refinementSpacing, int oceanGuardCells, int maxClassifiedNodes, int maxGuardPasses,
		int maxExtentBlocks, boolean coarseOnly, boolean joinAmbiguous) {
		public Config(int coarseSpacing, int refinementSpacing, int oceanGuardCells, int maxClassifiedNodes, int maxGuardPasses) {
			this(coarseSpacing, refinementSpacing, oceanGuardCells, maxClassifiedNodes, maxGuardPasses, Integer.MAX_VALUE, false, false);
		}

		public Config {
			if (coarseSpacing <= 0 || refinementSpacing <= 0 || coarseSpacing % refinementSpacing != 0) {
				throw new IllegalArgumentException("Resolver spacings must be positive and divisible");
			}
			if (oceanGuardCells < 2 || maxClassifiedNodes < 1 || maxGuardPasses < 1 || maxExtentBlocks < coarseSpacing) {
				throw new IllegalArgumentException("Invalid resolver safety limits");
			}
		}

		public static Config production() {
			return production(FluvialQuality.BALANCED.nodeBudget());
		}

		public static Config production(int nodeBudget) {
			if (nodeBudget < 64) throw new IllegalArgumentException("Island lattice node budget is too small");
			return new Config(256, 16, 2, 4_000_000, 64, (int) (32 * Math.sqrt(nodeBudget)), true, false);
		}
	}

	private final class LandExtent {
		private final int anchorX, anchorZ;
		private int minX, minZ, maxX, maxZ;

		private LandExtent(int anchorX, int anchorZ) {
			this.anchorX = this.minX = this.maxX = anchorX;
			this.anchorZ = this.minZ = this.maxZ = anchorZ;
		}

		private void include(long node, int explored) {
			int x = Math.multiplyExact(HydrologyDomainDescriptor.unpackX(node), config.coarseSpacing());
			int z = Math.multiplyExact(HydrologyDomainDescriptor.unpackZ(node), config.coarseSpacing());
			this.minX = Math.min(this.minX, x);
			this.minZ = Math.min(this.minZ, z);
			this.maxX = Math.max(this.maxX, x);
			this.maxZ = Math.max(this.maxZ, z);
			if ((long) this.maxX - this.minX > config.maxExtentBlocks() || (long) this.maxZ - this.minZ > config.maxExtentBlocks()) {
				throw notEnclosed(explored, "land exceeds the " + config.maxExtentBlocks() + "-block extent limit");
			}
		}

		private HydrologyBounds bounds() {
			return new HydrologyBounds(this.minX, this.minZ, this.maxX, this.maxZ);
		}

		private DomainNotEnclosedException notEnclosed(int explored, String reason) {
			return new DomainNotEnclosedException(this.anchorX, this.anchorZ, explored, bounds(), reason);
		}
	}

	public record Request(
		long seed,
		IslandDomainFingerprint presetFingerprint,
		int anchorX,
		int anchorZ,
		TerrainSurfaceSampler sampler,
		BooleanSupplier cancelled,
		Consumer<Progress> progress
	) {
		public Request {
			if (presetFingerprint == null || sampler == null || cancelled == null || progress == null) {
				throw new IllegalArgumentException("Domain request fields must not be null");
			}
		}

		public static Request create(long seed, IslandDomainFingerprint fingerprint, int anchorX, int anchorZ, TerrainSurfaceSampler sampler) {
			return new Request(seed, fingerprint, anchorX, anchorZ, sampler, () -> false, progress -> {});
		}
	}

	public enum Phase {
		COARSE_SCAN,
		COAST_REFINEMENT,
		COMPLETE
	}

	public record Progress(Phase phase, int landSamples, int totalSamples) {
	}

	/** Distinct landmasses are too close to prove the ocean guard band at the last refinement. */
	public static final class OceanGuardBandException extends IllegalStateException {
		private static final long serialVersionUID = 1L;
		private final int x, z, spacing;

		private OceanGuardBandException(int x, int z, int spacing) {
			super("Island domain cannot prove a two-cell ocean guard band at (" + x + ", " + z + "), refinement spacing " + spacing);
			this.x = x;
			this.z = z;
			this.spacing = spacing;
		}

		public int x() { return this.x; }
		public int z() { return this.z; }
		public int spacing() { return this.spacing; }
	}

	private enum LocalConnection {
		CONNECTED,
		SEPARATED,
		AMBIGUOUS,
		AMBIGUOUS_SAME_CONTINENT
	}

	private record Refinement(HydrologyBounds landBounds, Set<Long> coastline, Set<Long> outlets) {
	}
}
