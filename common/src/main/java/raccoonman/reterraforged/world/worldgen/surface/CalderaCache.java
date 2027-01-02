package raccoonman.reterraforged.world.worldgen.surface;

import java.util.LinkedHashMap;
import java.util.concurrent.atomic.AtomicReferenceArray;
import java.util.function.Supplier;

import org.jetbrains.annotations.Nullable;

import raccoonman.reterraforged.world.worldgen.cell.terrain.volcano.VolcanoField;
import raccoonman.reterraforged.world.worldgen.cell.terrain.volcano.VolcanoField.Vent;

/** Owned by one world's volcano field. Only one complete spill grid is in flight for that field. */
public final class CalderaCache {
	private final LinkedHashMap<Vent, CalderaPool> plans = new LinkedHashMap<>(8, 0.75F, true);
	private final AtomicReferenceArray<Window> nearby = new AtomicReferenceArray<>(64);

	private record Window(int x, int z, @Nullable Vent vent) {}

	@Nullable
	Vent nearby(VolcanoField field, int x, int z) {
		// Four chunks per side. Allow for the far corner and the proof's rounded-up radius.
		int ix = x >> 6, iz = z >> 6;
		int slot = (ix + 31 * iz) & (this.nearby.length() - 1);
		var hit = this.nearby.get(slot);
		if (hit != null && hit.x == ix && hit.z == iz) return hit.vent;
		var vent = field.liveNear((ix << 6) + 32, (iz << 6) + 32, 47);
		this.nearby.set(slot, new Window(ix, iz, vent));
		return vent;
	}

	@Nullable
	synchronized CalderaPool plan(Vent vent, Supplier<CalderaPool> create) {
		if (!this.plans.containsKey(vent)) {
			if (this.plans.size() == 8) this.plans.pollFirstEntry();
			this.plans.put(vent, create.get());
		}
		return this.plans.get(vent);
	}
}
