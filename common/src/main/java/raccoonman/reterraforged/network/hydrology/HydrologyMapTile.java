package raccoonman.reterraforged.network.hydrology;

import java.util.Arrays;
import java.util.List;
import java.util.Objects;

/** Coarse sampled geometry. Owner states may subsequently be replaced by an update to this revision. */
public record HydrologyMapTile(Key key, long geometryRevision, boolean ownershipComplete, byte[] samples, List<Owner> owners) implements HydrologyUpdate.Body {
	public static final int UNKNOWN = 0;
	public static final int SEA = 1;
	public static final int LAND_UNKNOWN_OWNER = 2;
	public static final int FIRST_OWNER = 3;

	public HydrologyMapTile {
		Objects.requireNonNull(key, "key");
		samples = samples.clone();
		owners = List.copyOf(owners);
		if (geometryRevision <= 0 || samples.length != HydrologyLimits.TILE_SIDE * HydrologyLimits.TILE_SIDE
			|| owners.size() > HydrologyLimits.MAX_TILE_OWNERS) {
			throw new IllegalArgumentException("Invalid hydrology map tile");
		}
		for (byte sample : samples) {
			if (Byte.toUnsignedInt(sample) >= FIRST_OWNER + owners.size()) {
				throw new IllegalArgumentException("Unknown map owner index");
			}
		}
	}

	@Override
	public byte[] samples() {
		return samples.clone();
	}

	/** Samples are row-major, with increasing Z between rows and increasing X within a row. */
	public int sampleAt(int x, int z) {
		Objects.checkIndex(x, HydrologyLimits.TILE_SIDE);
		Objects.checkIndex(z, HydrologyLimits.TILE_SIDE);
		return Byte.toUnsignedInt(samples[z * HydrologyLimits.TILE_SIDE + x]);
	}

	@Override
	public boolean equals(Object other) {
		return other instanceof HydrologyMapTile tile && key.equals(tile.key) && geometryRevision == tile.geometryRevision
			&& ownershipComplete == tile.ownershipComplete && Arrays.equals(samples, tile.samples) && owners.equals(tile.owners);
	}

	@Override
	public int hashCode() {
		return Objects.hash(key, geometryRevision, ownershipComplete, Arrays.hashCode(samples), owners);
	}

	@Override
	public HydrologyUpdate.Kind kind() {
		return HydrologyUpdate.Kind.MAP_TILE;
	}

	/** Signed world tile indices. Use floor division for negative world coordinates. */
	public record Key(int x, int z) {
		public Key {
			int min = Math.floorDiv(-HydrologyLimits.WORLD_LIMIT, HydrologyLimits.TILE_BLOCKS);
			int max = HydrologyLimits.WORLD_LIMIT / HydrologyLimits.TILE_BLOCKS;
			if (x < min || x > max || z < min || z > max) {
				throw new IllegalArgumentException("Hydrology tile is outside world bounds");
			}
		}

		public int originX() {
			return x * HydrologyLimits.TILE_BLOCKS;
		}

		public int originZ() {
			return z * HydrologyLimits.TILE_BLOCKS;
		}
	}

	public record Owner(String id, HydrologySnapshot.State state) {
		public Owner {
			HydrologyLimits.requireLandmassId(id);
			Objects.requireNonNull(state, "state");
		}
	}

	public record States(Key key, long geometryRevision, List<HydrologySnapshot.State> states) {
		public States {
			Objects.requireNonNull(key, "key");
			states = List.copyOf(states);
			if (geometryRevision <= 0 || states.size() > HydrologyLimits.MAX_TILE_OWNERS) {
				throw new IllegalArgumentException("Invalid hydrology map states");
			}
		}
	}
}
