package raccoonman.reterraforged.world.worldgen.hydrology.preparation;

import java.util.Arrays;

import raccoonman.reterraforged.world.worldgen.hydrology.domain.GeodesicLandRegion;
import raccoonman.reterraforged.world.worldgen.hydrology.domain.SubgridLandSearch;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.AdaptiveDrainage.Bounds;

/** Block proofs use exact fine-grid identities and immutable LAND observations from the current band. */
final class NativeCensusTile {
	static final int SIDE = 32;
	static final byte UNRESOLVED = -1;
	private static final int FINE = GeodesicLandRegion.FINE_SPACING;
	/** Most columns settle within the first reach; a smaller window never answers otherwise than the full one. */
	static final int FIRST_REACH = 16, REACH = SubgridLandSearch.MAX_STEPS;
	private static final int AREA = (SIDE + 2 * REACH) * (SIDE + 2 * REACH);
	static final long SEARCH_BYTES = 256L + (Integer.BYTES + 2L) * AREA;

	@FunctionalInterface interface DryBox { boolean proves(int x0, int z0, int x1, int z1); }

	/** A tile's nearest representatives include the lower signed half-tie, even outside the tile. */
	static <T> T sameOwner(int x0, int z0, int x1, int z1, int originX, int originZ, int stride, T[] owners) {
		int left = (NativeAdaptiveTerrain.aligned(x0) - originX) / FINE;
		int right = (NativeAdaptiveTerrain.aligned(x1 - 1) - originX) / FINE;
		int top = (NativeAdaptiveTerrain.aligned(z0) - originZ) / FINE;
		int bottom = (NativeAdaptiveTerrain.aligned(z1 - 1) - originZ) / FINE;
		T owner = owners[top * stride + left];
		if (owner == null) return null;
		// Entries are references to owners in a single immutable GeodesicOwnership.
		for (int j = top; j <= bottom; j++) {
			for (int i = left; i <= right; i++) if (owners[j * stride + i] != owner) return null;
		}
		return owner;
	}

	static boolean dryPaths(DryBox dry, int x0, int z0, int x1, int z1) {
		// The rectangle contains both cardinal legs to each column's actual nearest anchor.
		// Even where the positive world edge removes a ceiling anchor, the path is at most 2*(FINE-1).
		return 2 * (FINE - 1) <= REACH && dry.proves(Math.min(x0, NativeAdaptiveTerrain.aligned(x0)),
			Math.min(z0, NativeAdaptiveTerrain.aligned(z0)), Math.max(x1, NativeAdaptiveTerrain.aligned(x1 - 1) + 1),
			Math.max(z1, NativeAdaptiveTerrain.aligned(z1 - 1) + 1));
	}

	interface Field {
		boolean land(int x, int z);
		/** Zero for unowned/wet. UNRESOLVED competes on equal terms but cannot certify a winner. */
		byte donor(int x, int z);
	}

	/** Multi-source BFS on the observed halo. No-hit and potentially clipped layers require the full D7 projector. */
	static final class Attachment {
		private final byte[] distances = new byte[AREA], labels = new byte[AREA];
		private final int[] queue = new int[AREA];
		private int left, right, top, bottom, width, used;

		int build(Bounds band, int x0, int z0, int x1, int z1, int reach, Field field) {
			this.left = (int) Math.max(band.x0(), (long) x0 - reach);
			this.right = (int) Math.min(band.x1(), (long) x1 + reach);
			this.top = (int) Math.max(band.z0(), (long) z0 - reach);
			this.bottom = (int) Math.min(band.z1(), (long) z1 + reach);
			this.width = this.right - this.left;
			int area = this.width * (this.bottom - this.top);
			Arrays.fill(this.distances, 0, area, (byte) -1);
			this.used = 0;
			// FIFO expansion keeps the first donor in signed (x,z) order on every complete distance layer.
			for (long x = Math.ceilDiv((long) this.left, FINE) * FINE; x < this.right; x += FINE) {
				for (long z = Math.ceilDiv((long) this.top, FINE) * FINE; z < this.bottom; z += FINE) {
					byte label = field.donor((int) x, (int) z);
					if (label == 0 || !field.land((int) x, (int) z)) continue;
					int at = ((int) z - this.top) * this.width + (int) x - this.left;
					this.distances[at] = 0;
					this.labels[at] = label;
					this.queue[this.used++] = at;
				}
			}
			for (int head = 0; head < this.used; head++) {
				int at = this.queue[head];
				byte next = (byte) (this.distances[at] + 1);
				if (next > REACH) continue;
				int x = this.left + at % this.width, z = this.top + at / this.width;
				byte label = this.labels[at];
				if (x > this.left) this.visit(at - 1, x - 1, z, next, label, field);
				if (x < this.right - 1) this.visit(at + 1, x + 1, z, next, label, field);
				if (z > this.top) this.visit(at - this.width, x, z - 1, next, label, field);
				if (z < this.bottom - 1) this.visit(at + this.width, x, z + 1, next, label, field);
			}
			return this.used;
		}

		private void visit(int at, int x, int z, byte distance, byte label, Field field) {
			if (this.distances[at] != -1 || !field.land(x, z)) return;
			this.distances[at] = distance;
			this.labels[at] = label;
			this.queue[this.used++] = at;
		}

		/** The nearest donor's label, which can be UNRESOLVED, or 0 where the window does not certify one. */
		byte result(int x, int z) {
			int at = (z - this.top) * this.width + x - this.left;
			int distance = this.distances[at];
			int outside = Math.min(Math.min(x - this.left + 1, this.right - x),
				Math.min(z - this.top + 1, this.bottom - z));
			return distance >= 0 && distance < outside ? this.labels[at] : 0;
		}
	}
}
