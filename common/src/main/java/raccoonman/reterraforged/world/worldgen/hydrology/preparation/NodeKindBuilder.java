package raccoonman.reterraforged.world.worldgen.hydrology.preparation;

import java.util.Arrays;
import java.util.function.BooleanSupplier;
import java.util.function.LongPredicate;

import it.unimi.dsi.fastutil.longs.LongOpenHashSet;
import raccoonman.reterraforged.world.worldgen.hydrology.domain.CanonicalLandmassResolver;
import raccoonman.reterraforged.world.worldgen.hydrology.domain.HydrologyBounds;
import raccoonman.reterraforged.world.worldgen.hydrology.domain.HydrologyDomainDescriptor;
import raccoonman.reterraforged.world.worldgen.hydrology.domain.LandmassLimitException;
import raccoonman.reterraforged.world.worldgen.hydrology.landscape.manifest.WorldFluvialManifest;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.HydrologyInput;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.HydrologySolver;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.InputRules;

final class NodeKindBuilder {
	static final byte CANDIDATE = 2;
	private static final byte CONNECTED = 1;
	private static final int CHECK_MASK = 0xffff;
	static final int WEST = 0, EAST = 1, NORTH = 2, SOUTH = 3;
	/**
	 * Part of the solve's input contract: the owner of a non-owned above-sea node is resolved only within this Chebyshev
	 * distance of owned LAND, the frozen band's reach. Beyond it a node cannot freeze owned land or receive its flow, and it
	 * keeps FOREIGN_LAND unchecked; changing this changes sampled inputs.
	 */
	static final int OWNER_RESOLUTION_REACH = HydrologySolver.FROZEN_BAND;

	private NodeKindBuilder() {
	}

	record Result(byte[] nodeKind, byte[] owned, long[] riverContinents, int landNodes) {
	}

	static int ringNodes(int spacing) {
		return Math.min(InputRules.OWN_RING, Math.max(2, Math.ceilDiv(96, spacing)));
	}

	// An owned block rounds to its nearest node, but the reader samples floor(u)-1 through floor(u)+2.
	static int clearanceNodes(int spacing) {
		return ringNodes(spacing) + 2;
	}

	/** Reduces land candidates in place, then delegates the meanings of kinds and the ocean ring to the core. */
	static Result build(PreparationLattice lattice, float[] elevation, byte[] candidates, long[] riverMaps,
		long[] coarseLand, int coarseSpacing, int anchorX, int anchorZ, float seaLevel, BooleanSupplier cancelled,
		LongPredicate alreadyOwned) throws FluvialPreparationRefusedException {
		LatticeSampler.checkCancelled(cancelled);
		int landNodes = initialFlood(lattice, candidates, coarseLand, coarseSpacing, anchorX, anchorZ, cancelled, null);
		return classify(lattice, elevation, candidates, riverMaps, seaLevel, cancelled, alreadyOwned, landNodes);
	}

	static Result classify(PreparationLattice lattice, float[] elevation, byte[] candidates, long[] riverMaps,
		float seaLevel, BooleanSupplier cancelled, LongPredicate alreadyOwned, int landNodes) throws FluvialPreparationRefusedException {
		return classify(lattice, elevation, candidates, riverMaps, seaLevel, cancelled, alreadyOwned, landNodes, null);
	}

	static Result classify(PreparationLattice lattice, float[] elevation, byte[] candidates, long[] riverMaps,
		float seaLevel, BooleanSupplier cancelled, LongPredicate alreadyOwned, int landNodes, LandmassOwnership geometry)
		throws FluvialPreparationRefusedException {
		LongOpenHashSet continents = new LongOpenHashSet();
		long previous = 0;
		for (int n = 0; n < candidates.length; n++) {
			if ((n & CHECK_MASK) == 0) LatticeSampler.checkCancelled(cancelled);
			if (candidates[n] == CONNECTED) {
				if (riverMaps[n] == previous && !continents.isEmpty()) continue;
				previous = riverMaps[n];
				if (continents.add(previous) && continents.size() > WorldFluvialManifest.IslandEntryV3.MAXIMUM_RIVER_CONTINENTS) {
					throw new FluvialPreparationRefusedException(FluvialPreparationRefusedException.Kind.TOO_MANY_RIVER_MAPS,
						"REALISTIC island spans too many legacy river maps");
				}
			} else {
				candidates[n] = 0;
			}
		}
		long[] riverContinents = continents.toLongArray();
		Arrays.sort(riverContinents);
		LatticeSampler.checkCancelled(cancelled);
		byte[] kind = InputRules.nodeKinds(elevation, candidates, seaLevel);
		if (geometry != null && geometry.independentIslet()) {
			requireFineTerminals(lattice, kind, geometry, cancelled);
		}
		LatticeSampler.checkCancelled(cancelled);
		byte[] owned = InputRules.ownership(kind, lattice.width(), lattice.height(), ringNodes(lattice.spacing()));
		for (int z = 0, n = 0; z < lattice.height(); z++) {
			int blockZ = lattice.blockZ(z);
			for (int x = 0; x < lattice.width(); x++, n++) {
				if ((n & CHECK_MASK) == 0) LatticeSampler.checkCancelled(cancelled);
				if (geometry != null && kind[n] == HydrologyInput.OUTSIDE) kind[n] = foreignOrUnowned(lattice, kind, n, geometry);
				if (owned[n] == 0) continue;
				int blockX = lattice.blockX(x);
				if (geometry != null && kind[n] == HydrologyInput.OCEAN && !geometry.sea(blockX, blockZ)
					|| alreadyOwned.test(HydrologyDomainDescriptor.pack(blockX, blockZ))) owned[n] = 0;
			}
		}
		LatticeSampler.checkCancelled(cancelled);
		return new Result(kind, owned, riverContinents, landNodes);
	}

	/** Drainage terminals remain wet input even when a different landmass owns the marine write. */
	private static void requireFineTerminals(PreparationLattice lattice, byte[] kind, LandmassOwnership geometry,
		BooleanSupplier cancelled) throws FluvialPreparationRefusedException {
		int width = lattice.width(), height = lattice.height();
		boolean found = false;
		for (int n = 0; n < kind.length; n++) {
			if ((n & CHECK_MASK) == 0) LatticeSampler.checkCancelled(cancelled);
			if (kind[n] != HydrologyInput.OCEAN) continue;
			int x = n % width, z = n / width;
			boolean nearLand = false;
			for (int j = Math.max(0, z - 1); j <= Math.min(height - 1, z + 1) && !nearLand; j++) {
				for (int i = Math.max(0, x - 1); i <= Math.min(width - 1, x + 1); i++) {
					if (kind[j * width + i] == HydrologyInput.LAND) { nearLand = true; break; }
				}
			}
			if (!nearLand) continue;
			if (geometry.guardedOutlet(lattice.blockX(x), lattice.blockZ(z), lattice.spacing())) found = true;
			else kind[n] = HydrologyInput.UNOWNED_LAND;
		}
		if (!found) throw new FluvialPreparationRefusedException(FluvialPreparationRefusedException.Kind.NO_COASTAL_BASIN,
			"No guarded wet outlet reaches the independent islet's solve lattice");
	}

	/**
	 * Decisions 13 and 17: only land another landmass owns in this landmass's own land region is a foreign divide. Beyond the frozen band's reach of owned LAND a node
	 * neither freezes owned land nor receives its flow, so its kind cannot change the solve and it is not resolved.
	 */
	private static byte foreignOrUnowned(PreparationLattice lattice, byte[] kind, int n, LandmassOwnership geometry) {
		int width = lattice.width(), height = lattice.height();
		int x = n % width, z = n / width;
		int reach = OWNER_RESOLUTION_REACH;
		boolean near = false;
		for (int j = Math.max(0, z - reach); j <= Math.min(height - 1, z + reach) && !near; j++) {
			for (int i = Math.max(0, x - reach); i <= Math.min(width - 1, x + reach) && !near; i++) {
				near = kind[j * width + i] == HydrologyInput.LAND;
			}
		}
		if (!near || geometry.foreignInOwnRegion(lattice.blockX(x), lattice.blockZ(z))) return HydrologyInput.FOREIGN_LAND;
		return HydrologyInput.UNOWNED_LAND;
	}

	/** Fine LAND belongs to its nearest coarse component, including small disconnected patches between coarse nodes. */
	static int completePartition(PreparationLattice lattice, byte[] candidates, BooleanSupplier cancelled, BorderContact contact)
		throws FluvialPreparationRefusedException {
		return completePartition(lattice, candidates, cancelled, contact, 0, 0, 0, 0);
	}

	static int completePartition(PreparationLattice lattice, byte[] candidates, BooleanSupplier cancelled, BorderContact contact,
		int oldX, int oldZ, int oldWidth, int oldHeight) throws FluvialPreparationRefusedException {
		int added = 0;
		int width = lattice.width(), height = lattice.height();
		for (int z = 0; z < height; z++) {
			LatticeSampler.checkCancelled(cancelled);
			boolean partial = oldWidth != 0 && z >= oldZ && z < oldZ + oldHeight;
			if (partial && oldWidth == width) continue;
			for (int x = 0; x < width; x++) {
				if (partial && x == oldX) {
					x += oldWidth - 1;
					continue;
				}
				int n = z * width + x;
				if (candidates[n] != CANDIDATE) continue;
				candidates[n] = CONNECTED;
				added++;
				if (contact != null) contact.include(x, z);
				if (lattice.enclosed() && (x == 0 || z == 0 || x == width - 1 || z == height - 1)) {
					if (contact == null) throw FluvialPreparationRefusedException.islandNotEnclosed(lattice.blockX(x), lattice.blockZ(z));
					contact.touch(lattice, x, z);
				}
			}
		}
		return added;
	}

	/**
	 * initialFlood and completePartition in one scan, for a lattice without LAND in its outer {@code clearance} nodes. The partition
	 * takes every candidate, and the order of the flood only decides which node a contact with the border names.
	 * Returns the number of LAND nodes, or -1 with nothing changed when a candidate lies in the outer nodes.
	 */
	static int connectClear(PreparationLattice lattice, byte[] candidates, int clearance, BooleanSupplier cancelled, BorderContact contact) {
		int width = lattice.width(), height = lattice.height();
		LatticeSampler.checkCancelled(cancelled);
		for (int z = 0; z < height; z++) {
			int row = z * width;
			int sides = z < clearance || z >= height - clearance ? width : Math.min(clearance, width);
			for (int x = 0; x < sides; x++) {
				if (candidates[row + x] == CANDIDATE || candidates[row + width - 1 - x] == CANDIDATE) return -1;
			}
		}
		int land = 0;
		for (int z = 0; z < height; z++) {
			LatticeSampler.checkCancelled(cancelled);
			int row = z * width, first = -1, last = -1;
			for (int x = 0; x < width; x++) {
				if (candidates[row + x] != CANDIDATE) continue;
				candidates[row + x] = CONNECTED;
				if (first < 0) first = x;
				last = x;
				land++;
			}
			if (first < 0) continue;
			contact.include(first, z);
			contact.include(last, z);
		}
		return land;
	}

	static int initialFlood(PreparationLattice lattice, byte[] candidates, long[] coarseLand, int coarseSpacing,
		int anchorX, int anchorZ, BooleanSupplier cancelled, BorderContact contact) throws FluvialPreparationRefusedException {
		int[] queue = new int[candidates.length];
		int tail = 0;
		if (lattice.enclosed()) {
			if (coarseSpacing < 1) throw new IllegalArgumentException("Coarse land spacing must be positive");
			for (int i = 0; i < coarseLand.length; i++) {
				if ((i & CHECK_MASK) == 0) LatticeSampler.checkCancelled(cancelled);
				long key = coarseLand[i];
				tail = seed(lattice, candidates, queue, tail, (long) HydrologyDomainDescriptor.unpackX(key) * coarseSpacing,
					(long) HydrologyDomainDescriptor.unpackZ(key) * coarseSpacing);
			}
		} else {
			tail = seed(lattice, candidates, queue, tail, anchorX, anchorZ);
		}
		return flood(lattice, candidates, queue, tail, cancelled, contact);
	}

	static int continueFlood(PreparationLattice lattice, byte[] candidates, int oldMinX, int oldMinZ, int oldWidth, int oldHeight,
		BooleanSupplier cancelled, BorderContact contact) throws FluvialPreparationRefusedException {
		int[] queue = new int[candidates.length];
		int oldMaxX = oldMinX + oldWidth - 1;
		int oldMaxZ = oldMinZ + oldHeight - 1;
		int tail = 0;
		for (int z = oldMinZ; z <= oldMaxZ; z++) {
			if ((z & CHECK_MASK) == 0) LatticeSampler.checkCancelled(cancelled);
			if (z == oldMinZ || z == oldMaxZ) {
				for (int x = oldMinX; x <= oldMaxX; x++) {
					if ((x & CHECK_MASK) == 0) LatticeSampler.checkCancelled(cancelled);
					tail = seedExterior(lattice, candidates, queue, tail, x, z, oldMinX, oldMinZ, oldMaxX, oldMaxZ);
				}
			} else {
				tail = seedExterior(lattice, candidates, queue, tail, oldMinX, z, oldMinX, oldMinZ, oldMaxX, oldMaxZ);
				tail = seedExterior(lattice, candidates, queue, tail, oldMaxX, z, oldMinX, oldMinZ, oldMaxX, oldMaxZ);
			}
		}
		return flood(lattice, candidates, queue, tail, cancelled, contact);
	}

	private static int seedExterior(PreparationLattice lattice, byte[] candidates, int[] queue, int tail, int x, int z,
		int oldMinX, int oldMinZ, int oldMaxX, int oldMaxZ) {
		int width = lattice.width();
		if (candidates[z * width + x] != CONNECTED) return tail;
		for (int j = Math.max(0, z - 1); j <= Math.min(lattice.height() - 1, z + 1); j++) {
			for (int i = Math.max(0, x - 1); i <= Math.min(width - 1, x + 1); i++) {
				if (i < oldMinX || i > oldMaxX || j < oldMinZ || j > oldMaxZ) {
					tail = connect(candidates, queue, tail, j * width + i);
				}
			}
		}
		return tail;
	}

	private static int flood(PreparationLattice lattice, byte[] candidates, int[] queue, int tail, BooleanSupplier cancelled,
		BorderContact contact) throws FluvialPreparationRefusedException {
		int width = lattice.width();
		int height = lattice.height();
		for (int head = 0; head < tail; head++) {
			if ((head & CHECK_MASK) == 0) LatticeSampler.checkCancelled(cancelled);
			int n = queue[head];
			int x = n % width;
			int z = n / width;
			if (contact != null) contact.include(x, z);
			if (lattice.enclosed() && (x == 0 || x == width - 1 || z == 0 || z == height - 1)) {
				if (contact == null) throw FluvialPreparationRefusedException.islandNotEnclosed(lattice.blockX(x), lattice.blockZ(z));
				contact.touch(lattice, x, z);
			}
			for (int j = Math.max(0, z - 1); j <= Math.min(height - 1, z + 1); j++) {
				for (int i = Math.max(0, x - 1); i <= Math.min(width - 1, x + 1); i++) {
					tail = connect(candidates, queue, tail, j * width + i);
				}
			}
		}
		return tail;
	}

	static final class BorderContact {
		private int sides;
		private int x, z;
		private final int[] extentX = {Integer.MAX_VALUE, Integer.MIN_VALUE, 0, 0};
		private final int[] extentZ = {0, 0, Integer.MAX_VALUE, Integer.MIN_VALUE};

		void include(int i, int j) {
			if (i < this.extentX[WEST]) this.setExtent(WEST, i, j);
			if (i > this.extentX[EAST]) this.setExtent(EAST, i, j);
			if (j < this.extentZ[NORTH]) this.setExtent(NORTH, i, j);
			if (j > this.extentZ[SOUTH]) this.setExtent(SOUTH, i, j);
		}

		private void setExtent(int side, int i, int j) {
			this.extentX[side] = i;
			this.extentZ[side] = j;
		}

		void shift(int dx, int dz) {
			// Keep the extrema of reused connected nodes; the resumed flood visits only newly connected land.
			for (int side = 0; side < 4; side++) {
				this.extentX[side] += dx;
				this.extentZ[side] += dz;
			}
			this.sides = 0;
		}

		void requireClearance(PreparationLattice lattice, int nodes) {
			if (this.extentX[WEST] < nodes) this.requireSide(lattice, WEST);
			if (this.extentX[EAST] > lattice.width() - 1 - nodes) this.requireSide(lattice, EAST);
			if (this.extentZ[NORTH] < nodes) this.requireSide(lattice, NORTH);
			if (this.extentZ[SOUTH] > lattice.height() - 1 - nodes) this.requireSide(lattice, SOUTH);
		}

		void requireCanonicalExtent(PreparationLattice lattice, HydrologyBounds seeds, CanonicalLandmassResolver.Limits limits) {
			int west = seeds.minX(), east = seeds.maxX(), north = seeds.minZ(), south = seeds.maxZ();
			if (this.extentX[WEST] != Integer.MAX_VALUE) {
				west = Math.min(west, lattice.blockX(this.extentX[WEST]));
				east = Math.max(east, lattice.blockX(this.extentX[EAST]));
				north = Math.min(north, lattice.blockZ(this.extentZ[NORTH]));
				south = Math.max(south, lattice.blockZ(this.extentZ[SOUTH]));
			}
			if ((long) east - west > limits.maxExtentBlocks() || (long) south - north > limits.maxExtentBlocks()) throw new LandmassLimitException(limits);
		}

		private void requireSide(PreparationLattice lattice, int side) {
			if (this.sides == 0) {
				this.x = lattice.blockX(this.extentX[side]);
				this.z = lattice.blockZ(this.extentZ[side]);
			}
			this.sides |= 1 << side;
		}

		private void touch(PreparationLattice lattice, int i, int j) {
			if (this.sides == 0) {
				this.x = lattice.blockX(i);
				this.z = lattice.blockZ(j);
			}
			if (i == 0) this.sides |= 1 << WEST;
			if (i == lattice.width() - 1) this.sides |= 1 << EAST;
			if (j == 0) this.sides |= 1 << NORTH;
			if (j == lattice.height() - 1) this.sides |= 1 << SOUTH;
		}

		boolean hit() { return this.sides != 0; }
		boolean touches(int side) { return (this.sides & (1 << side)) != 0; }
		FluvialPreparationRefusedException refusal() { return FluvialPreparationRefusedException.islandNotEnclosed(this.x, this.z); }
	}

	private static int seed(PreparationLattice lattice, byte[] candidates, int[] queue, int tail, long blockX, long blockZ) {
		long x = Math.floorDiv(blockX - lattice.originX() + lattice.spacing() / 2, lattice.spacing());
		long z = Math.floorDiv(blockZ - lattice.originZ() + lattice.spacing() / 2, lattice.spacing());
		if (x < 0 || z < 0 || x >= lattice.width() || z >= lattice.height()) return tail;
		return connect(candidates, queue, tail, (int) z * lattice.width() + (int) x);
	}

	private static int connect(byte[] candidates, int[] queue, int tail, int n) {
		if (candidates[n] == CANDIDATE) {
			candidates[n] = CONNECTED;
			queue[tail++] = n;
		}
		return tail;
	}
}
