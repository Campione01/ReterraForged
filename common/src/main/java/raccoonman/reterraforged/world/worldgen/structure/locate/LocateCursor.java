package raccoonman.reterraforged.world.worldgen.structure.locate;

import java.util.AbstractList;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Function;

import org.jetbrains.annotations.Nullable;

import net.minecraft.core.BlockPos;
import net.minecraft.core.Holder;
import net.minecraft.core.SectionPos;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.levelgen.structure.Structure;
import net.minecraft.world.level.levelgen.structure.placement.ConcentricRingsStructurePlacement;
import net.minecraft.world.level.levelgen.structure.placement.RandomSpreadStructurePlacement;
import net.minecraft.world.level.levelgen.structure.placement.StructurePlacement;

final class LocateCursor {
	record Placement(StructurePlacement rule, List<Holder<Structure>> structures) { }

	record Plan(List<Placement> rings, List<Placement> spreads, long seed, BlockPos origin, int radius) {
		static Plan capture(Map<StructurePlacement, Set<Holder<Structure>>> placements, long seed, BlockPos origin, int radius) {
			List<Placement> rings = new ArrayList<>();
			List<Placement> spreads = new ArrayList<>();
			for (var entry : placements.entrySet()) {
				if (entry.getKey() instanceof ConcentricRingsStructurePlacement) {
					rings.add(new Placement(entry.getKey(), List.copyOf(entry.getValue())));
				} else if (entry.getKey() instanceof RandomSpreadStructurePlacement) {
					spreads.add(new Placement(entry.getKey(), List.copyOf(entry.getValue())));
				}
			}
			return new Plan(List.copyOf(rings), List.copyOf(spreads), seed, origin, radius);
		}

		boolean sameCandidates(Plan other) {
			if (this.seed != other.seed || this.radius != other.radius
					|| !this.rings.equals(other.rings) || !this.spreads.equals(other.spreads)) return false;
			int x = SectionPos.blockToSectionCoord(this.origin.getX());
			int z = SectionPos.blockToSectionCoord(this.origin.getZ());
			int otherX = SectionPos.blockToSectionCoord(other.origin.getX());
			int otherZ = SectionPos.blockToSectionCoord(other.origin.getZ());
			for (Placement placement : this.spreads) {
				int spacing = ((RandomSpreadStructurePlacement) placement.rule).spacing();
				if (Math.floorDiv(x, spacing) != Math.floorDiv(otherX, spacing)
						|| Math.floorDiv(z, spacing) != Math.floorDiv(otherZ, spacing)) return false;
			}
			return true;
		}
	}

	/** A concentric-ring placement has searchRing -1. The group index is local to that kind. */
	record Candidate(Placement placement, ChunkPos chunk, int searchRing, int group) {
		double ringDistance(BlockPos origin) {
			return origin.distSqr(new BlockPos(this.chunk.getMiddleBlockX(), 32, this.chunk.getMiddleBlockZ()));
		}

		boolean completesSpreadSearch(Plan plan) {
			// After its first hit, vanilla skips this placement's remaining positions in the ring.
			return this.searchRing >= 0 && this.group == plan.spreads().size() - 1;
		}
	}

	/** Immutable prefix from a completed prefetch with a search-owned, append-only extension. */
	static final class CandidateOrder extends AbstractList<Candidate> {
		private List<Candidate> warm = List.of();
		private final List<Candidate> extension = new ArrayList<>();

		void useWarm(List<Candidate> warm) {
			this.warm = warm;
			this.modCount++;
		}

		boolean hasWarmAt(int index) {
			return index < this.warm.size();
		}

		@Override public Candidate get(int index) {
			return this.hasWarmAt(index) ? this.warm.get(index) : this.extension.get(index - this.warm.size());
		}

		@Override public int size() {
			return this.warm.size() + this.extension.size();
		}

		@Override public boolean add(Candidate candidate) {
			this.modCount++;
			return this.extension.add(candidate);
		}

		@Override public void clear() {
			this.warm = List.of();
			this.extension.clear();
			this.modCount++;
		}
	}

	record Checkpoint(int ring, int group, int ringIndex, int x, int z) { }

	private final Plan plan;
	private int ring = -1;
	private int group;
	private int ringIndex;
	private int x;
	private int z;

	LocateCursor(Plan plan) {
		this.plan = plan;
	}

	LocateCursor(Plan plan, Checkpoint checkpoint) {
		this.plan = plan;
		this.ring = checkpoint.ring;
		this.group = checkpoint.group;
		this.ringIndex = checkpoint.ringIndex;
		this.x = checkpoint.x;
		this.z = checkpoint.z;
	}

	Checkpoint checkpoint() {
		return new Checkpoint(this.ring, this.group, this.ringIndex, this.x, this.z);
	}

	boolean finished() {
		return this.ring > this.plan.radius();
	}

	@Nullable Candidate next(Function<ConcentricRingsStructurePlacement, @Nullable List<ChunkPos>> readyRings) {
		while (this.ring < 0 && this.group < this.plan.rings().size()) {
			Placement placement = this.plan.rings().get(this.group);
			List<ChunkPos> positions = readyRings.apply((ConcentricRingsStructurePlacement) placement.rule());
			if (positions == null) return null;
			if (this.ringIndex < positions.size()) {
				return new Candidate(placement, positions.get(this.ringIndex++), -1, this.group);
			}
			this.ringIndex = 0;
			this.group++;
		}
		if (this.ring < 0) {
			this.ring = 0;
			this.group = 0;
		}
		if (this.plan.spreads().isEmpty()) this.ring = this.plan.radius() + 1;
		if (this.finished()) return null;

		Placement placement = this.plan.spreads().get(this.group);
		RandomSpreadStructurePlacement rule = (RandomSpreadStructurePlacement) placement.rule();
		int chunkX = SectionPos.blockToSectionCoord(this.plan.origin().getX()) + this.x * rule.spacing();
		int chunkZ = SectionPos.blockToSectionCoord(this.plan.origin().getZ()) + this.z * rule.spacing();
		Candidate result = new Candidate(placement,
			rule.getPotentialStructureChunk(this.plan.seed(), chunkX, chunkZ), this.ring, this.group);
		this.advancePerimeter();
		return result;
	}

	private void advancePerimeter() {
		if (this.z < this.ring) {
			this.z = Math.abs(this.x) == this.ring ? this.z + 1 : this.ring;
			return;
		}
		if (this.x < this.ring) {
			this.x++;
			this.z = -this.ring;
			return;
		}
		if (++this.group == this.plan.spreads().size()) {
			this.group = 0;
			this.ring++;
		}
		this.x = this.z = -this.ring;
	}

	/** Reducer for the original placement order, independent of the order in which probes finish. */
	static final class Selection {
		private final BlockPos origin;
		private int ring = -1;
		private int group = -1;
		private boolean spreadHit;
		private double ringDistance = Double.MAX_VALUE;
		private StructureLocateService.Target groupHit;
		private StructureLocateService.Target best;

		Selection(BlockPos origin) {
			this.origin = origin;
		}

		boolean enter(Candidate candidate) {
			if (candidate.searchRing() != this.ring || candidate.group() != this.group) this.finishGroup();
			if (candidate.searchRing() > this.ring && this.spreadHit) return false;
			this.ring = candidate.searchRing();
			this.group = candidate.group();
			return true;
		}

		boolean needs(Candidate candidate) {
			return candidate.searchRing() < 0
				? this.groupHit == null || candidate.ringDistance(this.origin) < this.ringDistance
				: this.groupHit == null;
		}

		void hit(Candidate candidate, StructureLocateService.Target target) {
			this.groupHit = target;
			if (candidate.searchRing() < 0) this.ringDistance = candidate.ringDistance(this.origin);
			else this.spreadHit = true;
		}

		@Nullable StructureLocateService.Target finish() {
			this.finishGroup();
			return this.best;
		}

		private void finishGroup() {
			if (this.groupHit != null && (this.best == null ||
				this.origin.distSqr(this.groupHit.position()) < this.origin.distSqr(this.best.position()))) {
				this.best = this.groupHit;
			}
			this.groupHit = null;
			this.ringDistance = Double.MAX_VALUE;
		}
	}
}
