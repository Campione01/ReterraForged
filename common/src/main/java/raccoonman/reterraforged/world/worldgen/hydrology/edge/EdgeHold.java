package raccoonman.reterraforged.world.worldgen.hydrology.edge;

import java.util.LinkedHashSet;
import java.util.Set;
import java.util.function.Consumer;
import java.util.function.Predicate;

import org.jetbrains.annotations.Nullable;

import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.phys.AABB;

/** A single correction covers even a transfer between two still-blocked edges. */
final class EdgeHold implements AutoCloseable {
	private final Set<ChunkPos> held = new LinkedHashSet<>();
	private final Consumer<ChunkPos> add, remove;
	private final @Nullable Predicate<ChunkPos> pending;
	private boolean corrected;
	private @Nullable HoldLog log;
	private boolean lost;

	void begin(HoldLog log) { this.log = log; }

	void lost() { this.lost = true; }

	EdgeHold(Consumer<ChunkPos> add, Consumer<ChunkPos> remove, @Nullable Predicate<ChunkPos> pending) {
		this.add = add;
		this.remove = remove;
		this.pending = pending;
	}

	/** Only an existing ticket can bridge the gap between the river's release and FULL. */
	boolean needs(ChunkPos pos, Predicate<ChunkPos> rivers) {
		return this.pending != null && this.held.contains(pos) ? this.pending.test(pos) : rivers.test(pos);
	}

	boolean poll(boolean canLoad, Predicate<ChunkPos> rivers, Consumer<ChunkPos> announce) {
		if (canLoad != (this.pending != null)) return false;
		int before = this.held.size();
		if (!retain(this.pending != null ? this.pending : rivers)) {
			end(this.lost ? HoldLog.End.LOST : HoldLog.End.READY);
			return false;
		}
		if (this.held.size() != before) announce.accept(this.held.iterator().next());
		return true;
	}

	void keepPressed(AABB box, double dx, double dz, Set<ChunkPos> hits) {
		for (var chunk : this.held) if (EdgeSweep.pushing(box, chunk, dx, dz)) hits.add(chunk);
	}

	void replace(Set<ChunkPos> next) {
		for (var chunk : next) if (this.held.add(chunk) && this.pending != null) this.add.accept(chunk);
		retain(next::contains);
	}

	boolean retain(Predicate<ChunkPos> needed) {
		for (var iterator = this.held.iterator(); iterator.hasNext();) {
			var chunk = iterator.next();
			if (needed.test(chunk)) continue;
			if (this.pending != null) this.remove.accept(chunk);
			iterator.remove();
		}
		return !this.held.isEmpty();
	}

	boolean correct() {
		if (this.corrected) return false;
		this.corrected = true;
		return true;
	}

	void end(HoldLog.End reason) {
		if (this.log != null) {
			this.log.end(reason);
			this.log = null;
		}
	}

	@Override public void close() {
		retain(chunk -> false);
		end(HoldLog.End.LOST);
	}
}
