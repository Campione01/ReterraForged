package raccoonman.reterraforged.world.worldgen.hydrology.runtime;

import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.stream.Collectors;

import raccoonman.reterraforged.network.hydrology.HydrologyControlRequest.RequestKey;
import raccoonman.reterraforged.network.hydrology.HydrologyLimits;
import raccoonman.reterraforged.network.hydrology.HydrologySnapshot.FastMode;
import raccoonman.reterraforged.world.worldgen.hydrology.landscape.store.PregenerationRequests;
import raccoonman.reterraforged.world.worldgen.hydrology.runtime.LazyFluvialOverlay.Landmass;

/** Published after a durable queue change. Keep IDs, not terrain or flights, while a request waits. */
final class ManualRequestModes {
	private static final class Area {
		final FastMode mode;
		final Set<String> hits = ConcurrentHashMap.newKeySet();
		volatile Set<String> resolved;

		Area(FastMode mode) {
			this.mode = mode;
		}
	}

	private volatile Map<RequestKey, Area> areas = Map.of();

	void replace(PregenerationRequests requests) {
		Map<RequestKey, Area> next = new HashMap<>();
		for (var request : requests.requests()) {
			if (request.radiusBlocks() > HydrologyLimits.MAX_RADIUS || Math.abs((long) request.x()) > HydrologyLimits.WORLD_LIMIT
				|| Math.abs((long) request.z()) > HydrologyLimits.WORLD_LIMIT) continue;
			var key = new RequestKey(request.x(), request.z(), request.radiusBlocks());
			if (request.mode() == FastMode.PRESET) {
				next.remove(key);
				continue;
			}
			var old = this.areas.get(key);
			var area = old == null || old.mode != request.mode() ? new Area(request.mode()) : old;
			if (old != null && area != old) {
				area.resolved = old.resolved;
				area.hits.addAll(old.hits);
			}
			next.put(key, area);
		}
		this.areas = Map.copyOf(next);
	}

	void resolved(RequestKey key, List<Landmass> targets) {
		var area = this.areas.get(key);
		if (area != null) area.resolved = targets.stream().map(Landmass::id).collect(Collectors.toUnmodifiableSet());
	}

	void offered(RequestKey key, Landmass target) {
		var area = this.areas.get(key);
		if (area != null && area.resolved == null) area.hits.add(target.id());
	}

	boolean full(RequestKey key) {
		var area = this.areas.get(key);
		return area != null && area.mode == FastMode.STANDARD;
	}

	@FunctionalInterface
	interface CellMatch {
		boolean touches(int cx, int cz, Landmass landmass);
	}

	// A fine shoreline can enter the circle without any coarse node in it.
	static boolean intersects(RequestKey key, Landmass landmass, int shift, CellMatch cell) {
		int left = Math.max(-HydrologyLimits.WORLD_LIMIT, key.x() - key.radius());
		int top = Math.max(-HydrologyLimits.WORLD_LIMIT, key.z() - key.radius());
		int right = Math.min(HydrologyLimits.WORLD_LIMIT, key.x() + key.radius());
		int bottom = Math.min(HydrologyLimits.WORLD_LIMIT, key.z() + key.radius());
		var descriptor = landmass.plan().identity();
		if (descriptor != null) {
			var bounds = descriptor.samplingBounds();
			left = Math.max(left, bounds.minX());
			top = Math.max(top, bounds.minZ());
			right = Math.min(right, bounds.maxX());
			bottom = Math.min(bottom, bounds.maxZ());
		}
		if (left > right || top > bottom) return false;
		for (int z = top >> shift; z <= bottom >> shift; z++) {
			for (int x = left >> shift; x <= right >> shift; x++) {
				if (cell.touches(x, z, landmass)) return true;
			}
		}
		return false;
	}

	FastMode mode(Landmass landmass, LazyFluvialOverlay overlay, boolean starting) {
		var pending = this.areas;
		if (pending.isEmpty()) return FastMode.PRESET;
		FastMode result = FastMode.PRESET;
		for (var entry : pending.entrySet()) {
			var area = entry.getValue();
			if (area.mode == result) continue;
			var ids = area.resolved;
			if (ids != null) {
				if (!ids.contains(landmass.id())) continue;
			} else if (!area.hits.contains(landmass.id())) {
				var key = entry.getKey();
				if (landmass.coarseLand().nearestSq(key.x(), key.z(), key.radius()) == Long.MAX_VALUE) {
					// A player can arrive before the control worker scans the point or the edge of the circle.
					// Only a starting job may discover cells. Outlook and retry checks stay passive.
					if (!starting || !overlay.intersectsManual(key, landmass)) continue;
					area.hits.add(landmass.id());
				}
			}
			if (area.mode == FastMode.STANDARD) return FastMode.STANDARD;
			result = FastMode.FAST;
		}
		return result;
	}
}
