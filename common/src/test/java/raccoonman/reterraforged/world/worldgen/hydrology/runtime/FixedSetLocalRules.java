package raccoonman.reterraforged.world.worldgen.hydrology.runtime;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;

import it.unimi.dsi.fastutil.longs.LongOpenHashSet;
import raccoonman.reterraforged.world.worldgen.cell.Cell;
import raccoonman.reterraforged.world.worldgen.cell.fluvial.FluvialOverlay;
import raccoonman.reterraforged.world.worldgen.hydrology.landscape.repository.RealisticFluvialOverlay;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.BlockSample;

/**
 * The local sea rules of {@link LocalSeaRules} stated directly over a fixed list of computed landmasses, as a reference for the
 * lazy overlay: every landmass is asked at every block, distances are measured by walking the nodes around the block in a hash
 * set. No cells, no trigger, no waiting, and none of the lazy overlay's distance code.
 */
final class FixedSetLocalRules implements FluvialOverlay {
	record Member(long start, RealisticFluvialOverlay.Island island, RealisticFluvialOverlay single, LongOpenHashSet nodes) {
	}

	private final List<Member> members = new ArrayList<>();
	private final LocalSeaRules rules;
	private final int unitsPerNormalized;

	FixedSetLocalRules(LocalSeaRules rules, int unitsPerNormalized) {
		this.rules = rules;
		this.unitsPerNormalized = unitsPerNormalized;
	}

	void add(long start, CoarseMask coarseLand, RealisticFluvialOverlay.Island island) {
		LongOpenHashSet nodes = new LongOpenHashSet();
		for (int i = 0; i < coarseLand.size(); i++) {
			nodes.add(coarseLand.node(i));
		}
		this.members.add(new Member(start, island, new RealisticFluvialOverlay(List.of(island), this.unitsPerNormalized), nodes));
		this.members.sort(Comparator.comparingLong(Member::start));
	}

	// Squared distance to the nearest node within the limit, or Long.MAX_VALUE.
	static long distanceSq(LongOpenHashSet nodes, int blockX, int blockZ, int limit) {
		long best = Long.MAX_VALUE;
		for (int j = Math.floorDiv(blockZ - limit, 256); j <= Math.floorDiv(blockZ + limit, 256) + 1; j++) {
			for (int i = Math.floorDiv(blockX - limit, 256); i <= Math.floorDiv(blockX + limit, 256) + 1; i++) {
				if (!nodes.contains(CoarseMask.pack(i, j))) {
					continue;
				}
				long dx = blockX - 256L * i, dz = blockZ - 256L * j;
				long distance = dx * dx + dz * dz;
				if (distance <= (long) limit * limit && distance < best) {
					best = distance;
				}
			}
		}
		return best;
	}

	Member owner(float x, float z) {
		int blockX = (int) Math.floor(x), blockZ = (int) Math.floor(z);
		Member best = null;
		long bestDistance = Long.MAX_VALUE;
		for (Member member : this.members) {
			if (!member.single.owns(x, z)) {
				continue;
			}
			long distance = distanceSq(member.nodes, blockX, blockZ, this.rules.ownClip());
			if (distance < bestDistance) {
				best = member;
				bestDistance = distance;
			}
		}
		return best;
	}

	long ownerStart(int blockX, int blockZ) {
		Member owner = this.owner(blockX, blockZ);
		return owner == null ? LazyFluvialOverlay.NO_OWNER : owner.start;
	}

	@Override
	public boolean intersects(float minX, float minZ, float maxX, float maxZ) {
		int x0 = (int) Math.floor(minX) >> 8, z0 = (int) Math.floor(minZ) >> 8, x1 = (int) Math.floor(maxX) >> 8, z1 = (int) Math.floor(maxZ) >> 8;
		for (int cz = z0; cz <= z1; cz++) {
			for (int cx = x0; cx <= x1; cx++) {
				for (Member member : this.members) {
					for (int j = cz - this.rules.nodesBelow(); j <= cz + this.rules.nodesAbove(); j++) {
						for (int i = cx - this.rules.nodesBelow(); i <= cx + this.rules.nodesAbove(); i++) {
							if (member.nodes.contains(CoarseMask.pack(i, j))) {
								return true;
							}
						}
					}
				}
			}
		}
		return false;
	}

	@Override
	public boolean owns(float x, float z) {
		return this.owner(x, z) != null;
	}

	@Override
	public boolean suppressesLegacyRivers(Cell cell, float x, float z) {
		int blockX = (int) Math.floor(x), blockZ = (int) Math.floor(z);
		long key = RealisticFluvialOverlay.continentKey(cell.continentX, cell.continentZ);
		for (Member member : this.members) {
			if (cell.height * (double) this.unitsPerNormalized >= member.island.reader().header().seaLevel) {
				continue;
			}
			boolean mine = false;
			for (long continent : member.island.riverContinents()) {
				mine |= continent == key;
			}
			if (mine && distanceSq(member.nodes, blockX, blockZ, this.rules.suppression()) != Long.MAX_VALUE) {
				return true;
			}
		}
		return false;
	}

	@Override
	public Object newScratch() {
		return new BlockSample();
	}

	@Override
	public void mark(Cell cell, float x, float z) {
		this.mark(cell, x, z, this.newScratch());
	}

	@Override
	public void mark(Cell cell, float x, float z, Object scratch) {
		Member owner = this.owner(x, z);
		if (owner != null) {
			owner.single.mark(cell, x, z, scratch);
		}
	}

	@Override
	public boolean compose(Cell cell, float x, float z) {
		return this.compose(cell, x, z, this.newScratch());
	}

	@Override
	public boolean compose(Cell cell, float x, float z, Object scratch) {
		Member owner = this.owner(x, z);
		return owner != null && owner.single.compose(cell, x, z, scratch);
	}
}
