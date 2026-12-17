package raccoonman.reterraforged.world.worldgen.hydrology.landscape.manifest;

import java.util.Arrays;
import java.util.HashSet;
import java.util.Objects;
import java.util.Set;

import org.jetbrains.annotations.Nullable;

import raccoonman.reterraforged.world.worldgen.hydrology.artifact.ArtifactFingerprint;
import raccoonman.reterraforged.world.worldgen.hydrology.artifact.ArtifactKey;
import raccoonman.reterraforged.world.worldgen.hydrology.artifact.ArtifactKind;
import raccoonman.reterraforged.world.worldgen.hydrology.artifact.HydrologyArtifactFingerprints;
import raccoonman.reterraforged.world.worldgen.hydrology.artifact.RasterContainer;
import raccoonman.reterraforged.world.worldgen.hydrology.artifact.RillPlanArtifact;
import raccoonman.reterraforged.world.worldgen.hydrology.artifact.VectorsArtifactSerializer;

public final class WorldFluvialManifest {
	public static final int SEMANTIC_VERSION = 2;
	private static final long HASH_OFFSET = 0xCBF29CE484222325L;
	private static final long HASH_PRIME = 0x100000001B3L;

	private final Policy policy;
	private final long worldSeed;
	private final String presetFingerprint;
	private final ArtifactFingerprint settingsFingerprint;
	private final IslandEntry[] islands;
	private final long contentHash;

	private WorldFluvialManifest(Policy policy, long worldSeed, String presetFingerprint, ArtifactFingerprint settingsFingerprint, IslandEntry[] islands) {
		this.policy = policy;
		this.worldSeed = worldSeed;
		this.presetFingerprint = presetFingerprint;
		this.settingsFingerprint = settingsFingerprint;
		this.islands = islands.clone();
		this.contentHash = hash(this);
	}

	public static WorldFluvialManifest create(long worldSeed, String presetFingerprint, ArtifactFingerprint settingsFingerprint, IslandEntry[] islands) {
		return restore(Policy.PRECOMPUTED_SET_ONLY, worldSeed, presetFingerprint, settingsFingerprint, islands, null);
	}

	public static WorldFluvialManifest restore(Policy policy, long worldSeed, String presetFingerprint, ArtifactFingerprint settingsFingerprint, IslandEntry[] islands, Long expectedContentHash) {
		if (policy != Policy.PRECOMPUTED_SET_ONLY || presetFingerprint == null || presetFingerprint.isBlank() || presetFingerprint.length() > 512
			|| settingsFingerprint == null || islands == null || islands.length < 1 || islands.length > 5) {
			throw new IllegalArgumentException("World fluvial manifest identity or island count is invalid");
		}
		Set<String> domains = new HashSet<>();
		Set<ArtifactFingerprint> artifacts = new HashSet<>();
		for (int ordinal = 0; ordinal < islands.length; ordinal++) {
			IslandEntry entry = islands[ordinal];
			if (entry == null || entry.selectionOrdinal() != ordinal || !domains.add(entry.domainId()) || !artifacts.add(entry.landscapeFingerprint())) {
				throw new IllegalArgumentException("World fluvial manifest entries must be ordered and unique");
			}
		}
		WorldFluvialManifest result = new WorldFluvialManifest(policy, worldSeed, presetFingerprint, settingsFingerprint, islands);
		if (expectedContentHash != null && result.contentHash != expectedContentHash) throw new IllegalArgumentException("World fluvial manifest content hash does not match");
		return result;
	}

	public Policy policy() { return this.policy; }
	public long worldSeed() { return this.worldSeed; }
	public String presetFingerprint() { return this.presetFingerprint; }
	public ArtifactFingerprint settingsFingerprint() { return this.settingsFingerprint; }
	public int islandCount() { return this.islands.length; }
	public IslandEntry island(int ordinal) { if (ordinal < 0 || ordinal >= this.islands.length) throw new IndexOutOfBoundsException("Manifest island is outside the selected set"); return this.islands[ordinal]; }
	public IslandEntry[] islands() { return this.islands.clone(); }
	public long contentHash() { return this.contentHash; }
	public boolean containsDomain(String domainId) { for (IslandEntry island : this.islands) if (island.domainId().equals(domainId)) return true; return false; }

	private static long hash(WorldFluvialManifest manifest) {
		long hash = mix(HASH_OFFSET, manifest.policy.ordinal());
		hash = mix(hash, manifest.worldSeed);
		hash = mix(hash, manifest.presetFingerprint.hashCode());
		for (byte value : manifest.settingsFingerprint.bytes()) hash = mix(hash, Byte.toUnsignedInt(value));
		for (IslandEntry island : manifest.islands) {
			hash = mix(hash, island.selectionOrdinal());
			hash = mix(hash, island.domainId().hashCode());
			for (byte value : island.flowFingerprint().bytes()) hash = mix(hash, Byte.toUnsignedInt(value));
			for (byte value : island.evolutionFingerprint().bytes()) hash = mix(hash, Byte.toUnsignedInt(value));
			for (byte value : island.landscapeFingerprint().bytes()) hash = mix(hash, Byte.toUnsignedInt(value));
			hash = mix(hash, island.contentHash());
			hash = mix(hash, island.originX());
			hash = mix(hash, island.originZ());
			hash = mix(hash, island.width());
			hash = mix(hash, island.height());
			hash = mix(hash, island.spacing());
		}
		return hash;
	}

	private static long mix(long hash, long value) { return (hash ^ value) * HASH_PRIME; }

	public enum Policy {
		PRECOMPUTED_SET_ONLY
	}

	public record IslandEntry(
		int selectionOrdinal,
		String domainId,
		ArtifactFingerprint flowFingerprint,
		ArtifactFingerprint evolutionFingerprint,
		ArtifactFingerprint landscapeFingerprint,
		long contentHash,
		int originX,
		int originZ,
		int width,
		int height,
		int spacing
	) {
		public IslandEntry {
			if (selectionOrdinal < 0 || selectionOrdinal > 4 || domainId == null || domainId.isBlank() || domainId.length() > 512
				|| flowFingerprint == null || evolutionFingerprint == null || landscapeFingerprint == null
				|| width < 1 || height < 1 || spacing < 1
				|| (long) originX + (long) (width - 1) * spacing < Integer.MIN_VALUE
				|| (long) originX + (long) (width - 1) * spacing > Integer.MAX_VALUE
				|| (long) originZ + (long) (height - 1) * spacing < Integer.MIN_VALUE
				|| (long) originZ + (long) (height - 1) * spacing > Integer.MAX_VALUE) {
				throw new IllegalArgumentException("World fluvial manifest island entry is invalid");
			}
		}
	}

	/** The raster/vectors manifest; v2 remains readable by the legacy landscape repository. */
	public static final class V3 {
		public static final int SEMANTIC_VERSION = 3;
		public static final int MAXIMUM_ISLANDS = 5;

		private final long worldSeed;
		private final ArtifactFingerprint inputFingerprint;
		private final ArtifactFingerprint settingsFingerprint;
		private final IslandEntryV3[] islands;
		private final long contentHash;
		private final ArtifactKey key;

		private V3(long worldSeed, ArtifactFingerprint inputFingerprint, ArtifactFingerprint settingsFingerprint, IslandEntryV3[] islands) {
			if (inputFingerprint == null || settingsFingerprint == null || islands == null
				|| islands.length < 1 || islands.length > MAXIMUM_ISLANDS) {
				throw new IllegalArgumentException("World fluvial manifest v3 identity or island count is invalid");
			}
			this.worldSeed = worldSeed;
			this.inputFingerprint = inputFingerprint;
			this.settingsFingerprint = settingsFingerprint;
			this.islands = islands.clone();
			Set<String> domains = new HashSet<>();
			Set<ArtifactFingerprint> rasters = new HashSet<>();
			Set<ArtifactFingerprint> vectors = new HashSet<>();
			Set<ArtifactKey> rills = new HashSet<>();
			for (int ordinal = 0; ordinal < this.islands.length; ordinal++) {
				IslandEntryV3 island = this.islands[ordinal];
				if (island == null || island.selectionOrdinal() != ordinal || !domains.add(island.domainId())
					|| !rasters.add(island.rasterFingerprint()) || !vectors.add(island.vectorsFingerprint())
					|| island.rills() != null && !rills.add(island.rills())) {
					throw new IllegalArgumentException("World fluvial manifest v3 entries must be ordered and unique");
				}
			}
			this.contentHash = this.hash();
			this.key = new ArtifactKey(ArtifactKind.MANIFEST, SEMANTIC_VERSION,
				HydrologyArtifactFingerprints.manifestV3(worldSeed, inputFingerprint, settingsFingerprint, this.islands));
		}

		public static V3 create(long worldSeed, ArtifactFingerprint inputFingerprint, ArtifactFingerprint settingsFingerprint, IslandEntryV3[] islands) {
			return new V3(worldSeed, inputFingerprint, settingsFingerprint, islands);
		}

		public Policy policy() { return Policy.PRECOMPUTED_SET_ONLY; }
		public long worldSeed() { return this.worldSeed; }
		public ArtifactFingerprint inputFingerprint() { return this.inputFingerprint; }
		public ArtifactFingerprint settingsFingerprint() { return this.settingsFingerprint; }
		public int islandCount() { return this.islands.length; }
		public IslandEntryV3 island(int ordinal) { return this.islands[ordinal]; }
		public IslandEntryV3[] islands() { return this.islands.clone(); }
		public long contentHash() { return this.contentHash; }
		public ArtifactKey key() { return this.key; }

		public static boolean isDomainId(String value) {
			return value != null && value.matches("[0-9a-f]{32}");
		}

		private long hash() {
			long hash = mix(HASH_OFFSET, this.policy().ordinal());
			hash = mix(hash, this.worldSeed);
			hash = mixFingerprint(hash, this.inputFingerprint);
			hash = mixFingerprint(hash, this.settingsFingerprint);
			hash = mix(hash, this.islands.length);
			for (IslandEntryV3 island : this.islands) {
				hash = mix(hash, island.selectionOrdinal());
				for (int index = 0; index < island.domainId().length(); index++) {
					hash = mix(hash, island.domainId().charAt(index));
				}
				hash = mixFingerprint(hash, island.rasterFingerprint());
				hash = mixFingerprint(hash, island.vectorsFingerprint());
				hash = mixFingerprint(hash, island.storedFormHash());
				hash = mix(hash, island.originX());
				hash = mix(hash, island.originZ());
				hash = mix(hash, island.width());
				hash = mix(hash, island.height());
				hash = mix(hash, island.spacing());
				hash = mix(hash, island.ownedMinX());
				hash = mix(hash, island.ownedMinZ());
				hash = mix(hash, island.ownedMaxX());
				hash = mix(hash, island.ownedMaxZ());
				hash = mix(hash, island.enclosed() ? 1 : 0);
				hash = mix(hash, island.riverContinents.length);
				for (long continent : island.riverContinents) hash = mix(hash, continent);
				if (island.rills() != null) hash = mixFingerprint(mix(hash, ArtifactKind.RILLS.id()), island.rills().fingerprint());
			}
			return hash;
		}

		private static long mixFingerprint(long hash, ArtifactFingerprint fingerprint) {
			for (byte value : fingerprint.bytes()) hash = mix(hash, Byte.toUnsignedInt(value));
			return hash;
		}
	}

	public record IslandEntryV3(
		int selectionOrdinal,
		String domainId,
		ArtifactFingerprint rasterFingerprint,
		ArtifactFingerprint vectorsFingerprint,
		ArtifactFingerprint storedFormHash,
		int originX,
		int originZ,
		int width,
		int height,
		int spacing,
		int ownedMinX,
		int ownedMinZ,
		int ownedMaxX,
		int ownedMaxZ,
		boolean enclosed,
		long[] riverContinents,
		@Nullable ArtifactKey rills
	) {
		public static final int MAXIMUM_RIVER_CONTINENTS = 512;

		public IslandEntryV3(int selectionOrdinal, String domainId, ArtifactFingerprint rasterFingerprint, ArtifactFingerprint vectorsFingerprint,
			ArtifactFingerprint storedFormHash, int originX, int originZ, int width, int height, int spacing, int ownedMinX, int ownedMinZ,
			int ownedMaxX, int ownedMaxZ, boolean enclosed, long[] riverContinents) {
			this(selectionOrdinal, domainId, rasterFingerprint, vectorsFingerprint, storedFormHash, originX, originZ, width, height, spacing,
				ownedMinX, ownedMinZ, ownedMaxX, ownedMaxZ, enclosed, riverContinents, null);
		}

		public IslandEntryV3 {
			if (selectionOrdinal < 0 || selectionOrdinal >= V3.MAXIMUM_ISLANDS || !V3.isDomainId(domainId)
				|| rasterFingerprint == null || vectorsFingerprint == null || storedFormHash == null
				|| width < 1 || height < 1 || spacing < 1
				|| originX + (long) (width - 1) * spacing > Integer.MAX_VALUE
				|| originZ + (long) (height - 1) * spacing > Integer.MAX_VALUE
				|| ownedMinX > ownedMaxX || ownedMinZ > ownedMaxZ
				|| riverContinents == null || riverContinents.length > MAXIMUM_RIVER_CONTINENTS || rills != null && !RillPlanArtifact.isKey(rills)) {
				throw new IllegalArgumentException("World fluvial manifest v3 island entry is invalid");
			}
			riverContinents = riverContinents.clone();
			for (int index = 1; index < riverContinents.length; index++) {
				if (riverContinents[index - 1] >= riverContinents[index]) {
					throw new IllegalArgumentException("World fluvial manifest river continents must be strictly ascending");
				}
			}
		}

		@Override
		public long[] riverContinents() { return this.riverContinents.clone(); }

		public ArtifactKey rasterKey() { return new ArtifactKey(ArtifactKind.RASTER, RasterContainer.SEMANTIC_VERSION, this.rasterFingerprint); }
		public ArtifactKey vectorsKey() { return new ArtifactKey(ArtifactKind.VECTORS, VectorsArtifactSerializer.SEMANTIC_VERSION, this.vectorsFingerprint); }

		public IslandEntryV3 withRills(ArtifactKey rills) {
			return new IslandEntryV3(this.selectionOrdinal, this.domainId, this.rasterFingerprint, this.vectorsFingerprint, this.storedFormHash,
				this.originX, this.originZ, this.width, this.height, this.spacing, this.ownedMinX, this.ownedMinZ, this.ownedMaxX, this.ownedMaxZ,
				this.enclosed, this.riverContinents, rills);
		}

		@Override
		public boolean equals(Object other) {
			return other == this || other instanceof IslandEntryV3 entry
				&& this.selectionOrdinal == entry.selectionOrdinal && this.domainId.equals(entry.domainId)
				&& this.rasterFingerprint.equals(entry.rasterFingerprint) && this.vectorsFingerprint.equals(entry.vectorsFingerprint)
				&& this.storedFormHash.equals(entry.storedFormHash) && this.originX == entry.originX && this.originZ == entry.originZ
				&& this.width == entry.width && this.height == entry.height && this.spacing == entry.spacing
				&& this.ownedMinX == entry.ownedMinX && this.ownedMinZ == entry.ownedMinZ
				&& this.ownedMaxX == entry.ownedMaxX && this.ownedMaxZ == entry.ownedMaxZ
				&& this.enclosed == entry.enclosed && Arrays.equals(this.riverContinents, entry.riverContinents) && Objects.equals(this.rills, entry.rills);
		}

		@Override
		public int hashCode() {
			return Objects.hash(this.selectionOrdinal, this.domainId, this.rasterFingerprint, this.vectorsFingerprint, this.storedFormHash,
				this.originX, this.originZ, this.width, this.height, this.spacing, this.ownedMinX, this.ownedMinZ, this.ownedMaxX,
				this.ownedMaxZ, this.enclosed, Arrays.hashCode(this.riverContinents), this.rills);
		}
	}
}
