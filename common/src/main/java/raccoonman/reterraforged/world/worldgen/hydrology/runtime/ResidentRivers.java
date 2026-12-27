package raccoonman.reterraforged.world.worldgen.hydrology.runtime;

import java.util.List;

import org.jetbrains.annotations.Nullable;

import raccoonman.reterraforged.world.worldgen.hydrology.runtime.LazyFluvialOverlay.CellView;
import raccoonman.reterraforged.world.worldgen.hydrology.runtime.LazyFluvialOverlay.DiscoveredCell;
import raccoonman.reterraforged.world.worldgen.hydrology.runtime.LazyFluvialOverlay.Landmass;
import raccoonman.reterraforged.world.worldgen.hydrology.runtime.LazyFluvialOverlay.Ready;

/** A single owned point can be read before every island in its discovery cell is ready. */
final class ResidentRivers {
	private ResidentRivers() {}

	/** Read the immutable views already present. Never discover, publish or request a cell for a negative test. */
	static boolean mayWet(LazyFluvialOverlay overlay, int shift, int x0, int z0, int x1, int z1) {
		for (int z = z0 >> shift; z <= z1 >> shift; z++) {
			for (int x = x0 >> shift; x <= x1 >> shift; x++) {
				var view = overlay.published(x, z);
				if (view != null && view.invalidArrivalDecisions() == null) {
					for (Ready ready : view.regular()) {
						if (ready.single.mayWetRiver(x0, z0, x1, z1)) return true;
					}
				} else {
					var found = overlay.peekDiscovery(x, z);
					if (found == null) return true;
					for (Landmass plan : found.plans()) {
						var ready = plan.ready();
						if (ready == null || ready.single.mayWetRiver(x0, z0, x1, z1)) return true;
					}
				}
			}
		}
		return false;
	}

	static @Nullable CellView point(LazyFluvialOverlay overlay, List<Landmass> resident, @Nullable DiscoveredCell found, int x, int z) {
		if (found != null) {
			int slot = LazyFluvialOverlay.overrideAt(found.overrides(), found.exact(), x, z);
			if (slot == LazyFluvialOverlay.UNOWNED) return null;
			// Let searchView check every decision before resolving a regular contest.
			if (slot == LazyFluvialOverlay.REGULAR) {
				if (found.plans().length != 1) return null;
				slot = 0;
			}
			Ready ready = found.plans()[slot].ready();
			if (ready == null || !LazyFluvialOverlay.confirmed(ready, found.exact(), x, z)) return null;
			return ready.owns(x, z, x, z) ? ready.point : null;
		}
		Ready owner = null;
		for (Landmass plan : resident) {
			Ready ready = plan.ready();
			if (ready == null) {
				var kept = plan.kept();
				if (kept != null && kept.refusal() != null && !kept.damaged() && !kept.orphaned()) continue;
				return null;
			}
			owner = nearer(overlay, owner, ready, x, z);
		}
		// Never publish this as a decision for the rest of the cell.
		return owner == null ? null : owner.point;
	}

	private static @Nullable Ready nearer(LazyFluvialOverlay overlay, @Nullable Ready owner, Ready next, int x, int z) {
		if (!next.owns(x, z, x, z)) return owner;
		if (owner == null) return next;
		Ready[] both = owner.landmass.start() < next.landmass.start() ? new Ready[]{owner, next} : new Ready[]{next, owner};
		return overlay.regularOwner(both, x, z, x, z);
	}
}
