package raccoonman.reterraforged.world.worldgen.hydrology.landscape.store;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.EOFException;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

import org.jetbrains.annotations.Nullable;

import raccoonman.reterraforged.data.worldgen.preset.settings.fluvial.FluvialWorldPolicy;
import raccoonman.reterraforged.world.worldgen.hydrology.artifact.ArtifactFingerprint;
import raccoonman.reterraforged.world.worldgen.hydrology.artifact.StoredFormFiles;
import raccoonman.reterraforged.world.worldgen.hydrology.landscape.manifest.FluvialTransportIdentity;
import raccoonman.reterraforged.world.worldgen.hydrology.landscape.world.FluvialOverlayUnavailableException;
import raccoonman.reterraforged.world.worldgen.hydrology.landscape.world.FluvialOverlayUnavailableException.Reason;
import raccoonman.reterraforged.world.worldgen.hydrology.landscape.world.FluvialOverlayUnavailableException.VersionDirection;
import raccoonman.reterraforged.world.worldgen.hydrology.landscape.world.WorldFluvialBinding;

/**
 * {@code world.bin}: what a world's REALISTIC landscape is. The sealed record binds the exact transport identity and the
 * digest of the binding used at initialization.
 * <p>
 * Each entry carries {@link #identityKey()}, which hashes the seed, dimension, input and settings fingerprints, policy,
 * versioned world and producer rules, directory mode, and any seal. The record therefore keeps the producer that began the world
 * when a newer build adds landmasses to it.
 * <p>
 * Outside the identity: the node budget of the preset's quality when the world was created (for information; what exploration
 * uses now is decided by {@link LandmassWorldSettings}), and the entries seeded from the editor, each with its id and the hash of its
 * entry file. A seeded entry that is missing or differs from its hash is damage to the world, never a landmass to compute.
 * <p>
 * The big-endian identity ends at the optional seal. The initial node budget and seeded entries follow it. Each seeded entry
 * stores its id (32 ASCII hex digits) and entry hash. A SHA-256 trailer covers the full record body.
 */
public final class WorldRecord {
	public static final String FILE_NAME = "world.bin";
	public static final int VERSION = 4;
	/** Regular and migrated records share a version and distinguish their artifact directories explicitly. */
	public static final int FLAT_VERSION = VERSION;
	/** D12: bounded block-level ownership; coarse identity 6 and fine-only identity 4 remain valid. */
	public static final int CANONICAL_WORLD_RULE_VERSION = 8;
	public static final int MAXIMUM_BYTES = 64 * 1024;
	public static final int MAXIMUM_SEEDED = 64;
	private static final int MAGIC = 0x52544657;
	private static final int VERSION_FIELDS_END = 4 * Integer.BYTES;
	private static final int FLAT = 0;
	private static final int TERRAIN_DIRECTORY = 1;
	private static final int SEALED = 2;

	public enum Policy {
		/** A landmass is computed the first time something touches it; the seeded entries exist before the world starts. */
		FOLLOWS_EXPLORATION(FluvialWorldPolicy.FOLLOWS_EXPLORATION),
		/** The world uses the initialized set of seeded landmasses. */
		PRECOMPUTED_SET_ONLY(FluvialWorldPolicy.PRECOMPUTED_SET_ONLY);

		private final FluvialWorldPolicy value;

		Policy(FluvialWorldPolicy value) {
			this.value = value;
		}

		private static Policy of(FluvialWorldPolicy policy) {
			return switch (policy) {
				case FOLLOWS_EXPLORATION -> FOLLOWS_EXPLORATION;
				case PRECOMPUTED_SET_ONLY -> PRECOMPUTED_SET_ONLY;
			};
		}
	}

	public record Seal(FluvialTransportIdentity identity, ArtifactFingerprint bindingDigest) {
		public Seal {
			if (identity == null || bindingDigest == null) {
				throw new IllegalArgumentException("A sealed world needs its transport identity and binding digest");
			}
		}
	}

	/** One entry seeded from the editor: its landmass and the SHA-256 trailer of its entry file. */
	public record Seeded(String domainId, ArtifactFingerprint entryHash) {
		public Seeded {
			if (!LandmassEntry.isDomainId(domainId) || entryHash == null) {
				throw new IllegalArgumentException("A seeded entry needs a landmass id and its entry hash");
			}
		}
	}

	private final long seed;
	private final String dimension;
	private final ArtifactFingerprint inputFingerprint, settingsFingerprint;
	private final Policy policy;
	private final ExplorationRules rules;
	private final int expressionVersion;
	private final int canonicalWorldRuleVersion;
	private final int prodAlgorithmVersion;
	private final boolean terrainDirectory;
	private final @Nullable Seal seal;
	private final int initialNodeBudget;
	private final List<Seeded> seeded;
	private final byte[] encoded;
	private final ArtifactFingerprint identityKey;

	public WorldRecord(long seed, String dimension, ArtifactFingerprint inputFingerprint, ArtifactFingerprint settingsFingerprint, ExplorationRules rules,
		int initialNodeBudget, List<Seeded> seeded) {
		this(seed, dimension, inputFingerprint, settingsFingerprint, rules, initialNodeBudget, seeded, null);
	}

	WorldRecord(long seed, String dimension, ArtifactFingerprint inputFingerprint, ArtifactFingerprint settingsFingerprint, ExplorationRules rules,
		int initialNodeBudget, List<Seeded> seeded, @Nullable Seal seal) {
		this(seed, dimension, inputFingerprint, settingsFingerprint, rules, WorldFluvialBinding.EXPRESSION_VERSION, CANONICAL_WORLD_RULE_VERSION,
			StoredFormFiles.PROD_ALGORITHM_VERSION, false, seal, initialNodeBudget, seeded);
	}

	private WorldRecord(long seed, String dimension, ArtifactFingerprint inputFingerprint, ArtifactFingerprint settingsFingerprint,
		ExplorationRules rules, int expressionVersion, int canonicalWorldRuleVersion, int prodAlgorithmVersion, boolean terrainDirectory,
		@Nullable Seal seal, int initialNodeBudget, List<Seeded> seeded) {
		if (dimension == null || dimension.isEmpty() || dimension.length() > 256 || inputFingerprint == null || settingsFingerprint == null
			|| rules == null || canonicalWorldRuleVersion < 1 || initialNodeBudget < 1 || seeded == null || seeded.size() > MAXIMUM_SEEDED) {
			throw new IllegalArgumentException("World record identity is invalid");
		}
		if (seal != null) {
			FluvialTransportIdentity transport = seal.identity();
			if (terrainDirectory || seed != transport.seed() || !dimension.equals(transport.dimension())
				|| !inputFingerprint.equals(transport.terrain()) || !settingsFingerprint.equals(transport.shaping())) {
				throw new IllegalArgumentException("The world record and its seal have different identities");
			}
		}
		Set<String> ids = new HashSet<>();
		for (Seeded entry : seeded) {
			if (entry == null || !ids.add(entry.domainId())) {
				throw new IllegalArgumentException("World record seeded entries must be distinct");
			}
		}
		this.seed = seed;
		this.dimension = dimension;
		this.inputFingerprint = inputFingerprint;
		this.settingsFingerprint = settingsFingerprint;
		this.policy = seal == null ? Policy.FOLLOWS_EXPLORATION : Policy.of(seal.identity().policy());
		this.rules = rules;
		this.expressionVersion = expressionVersion;
		this.canonicalWorldRuleVersion = canonicalWorldRuleVersion;
		this.prodAlgorithmVersion = prodAlgorithmVersion;
		this.terrainDirectory = terrainDirectory;
		this.seal = seal;
		this.initialNodeBudget = initialNodeBudget;
		this.seeded = List.copyOf(seeded);
		ByteArrayOutputStream buffer = new ByteArrayOutputStream();
		int identityLength;
		try (DataOutputStream output = new DataOutputStream(buffer)) {
			output.writeInt(MAGIC);
			output.writeInt(VERSION);
			output.writeInt(LandmassStore.LAYOUT_VERSION);
			output.writeInt(expressionVersion);
			output.writeLong(seed);
			output.writeUTF(dimension);
			output.write(inputFingerprint.bytes());
			output.write(settingsFingerprint.bytes());
			output.writeByte(this.policy.value.storedId());
			output.writeInt(rules.budgetRuleVersion());
			output.writeInt(rules.ringRuleVersion());
			output.writeInt(canonicalWorldRuleVersion);
			output.writeInt(this.storedFormVersion());
			output.writeInt(prodAlgorithmVersion);
			output.writeByte(seal != null ? SEALED : (terrainDirectory ? TERRAIN_DIRECTORY : FLAT));
			if (seal != null) {
				seal.identity().write(output);
				output.write(seal.bindingDigest().bytes());
			}
			identityLength = output.size();
			output.writeInt(initialNodeBudget);
			output.writeShort(this.seeded.size());
			for (Seeded entry : this.seeded) {
				output.write(entry.domainId().getBytes(StandardCharsets.US_ASCII));
				output.write(entry.entryHash().bytes());
			}
			output.write(ArtifactFingerprint.hash(buffer.toByteArray()).bytes());
		} catch (IOException impossible) {
			throw new IllegalStateException(impossible);
		}
		this.encoded = buffer.toByteArray();
		this.identityKey = ArtifactFingerprint.hash(Arrays.copyOf(this.encoded, identityLength));
	}

	public long seed() {
		return this.seed;
	}

	public String dimension() {
		return this.dimension;
	}

	public ArtifactFingerprint inputFingerprint() {
		return this.inputFingerprint;
	}

	public ArtifactFingerprint settingsFingerprint() {
		return this.settingsFingerprint;
	}

	public Policy policy() {
		return this.policy;
	}

	public @Nullable Seal seal() {
		return this.seal;
	}

	public ExplorationRules rules() {
		return this.rules;
	}

	public int expressionVersion() {
		return this.expressionVersion;
	}

	public int canonicalWorldRuleVersion() {
		return this.canonicalWorldRuleVersion;
	}

	public int storedFormVersion() {
		return StoredFormFiles.STORED_FORM_VERSION;
	}

	/** The producer that began the world. Its landmasses are of this producer or of a newer one. */
	public int prodAlgorithmVersion() {
		return this.prodAlgorithmVersion;
	}

	/** The node budget of the preset's quality when the world was created; information only. */
	public int initialNodeBudget() {
		return this.initialNodeBudget;
	}

	/** The seeded entries in the order they decide ownership. */
	public List<Seeded> seeded() {
		return this.seeded;
	}

	/** The hash of the identity fields; every entry of this world carries it. */
	public ArtifactFingerprint identityKey() {
		return this.identityKey;
	}

	public byte[] serialize() {
		return this.encoded.clone();
	}

	/** Decision 19: the same world without the seeded entries an older build prepared; the identity key does not change. */
	WorldRecord withoutSeeds() {
		return new WorldRecord(this.seed, this.dimension, this.inputFingerprint, this.settingsFingerprint, this.rules, this.expressionVersion,
			this.canonicalWorldRuleVersion, this.prodAlgorithmVersion, this.terrainDirectory, this.seal, this.initialNodeBudget, List.of());
	}

	boolean usesTerrainDirectory() {
		return this.terrainDirectory;
	}

	WorldRecord migrateTerrain(ArtifactFingerprint inputFingerprint) {
		return new WorldRecord(this.seed, this.dimension, inputFingerprint, this.settingsFingerprint, this.rules, this.expressionVersion,
			this.canonicalWorldRuleVersion, this.prodAlgorithmVersion, true, this.seal, this.initialNodeBudget, List.of());
	}

	/**
	 * Reads a record of this build's producer, or a sealed one of an older producer; whether this build opens a world of that producer
	 * is decided where the world's preset is known.
	 *
	 * @param where the place the bytes came from, for the message
	 * @throws FluvialOverlayUnavailableException CORRUPT for damage, UNSUPPORTED_VERSION (with its direction) for a record, layout,
	 * expression, policy or rule this build does not know
	 */
	public static WorldRecord parse(byte[] encoded, String where) throws FluvialOverlayUnavailableException {
		int body = encoded.length - ArtifactFingerprint.BYTE_LENGTH;
		if (encoded.length > MAXIMUM_BYTES || body < VERSION_FIELDS_END
			|| !Arrays.equals(encoded, body, encoded.length, ArtifactFingerprint.hash(Arrays.copyOf(encoded, body)).bytes(), 0, ArtifactFingerprint.BYTE_LENGTH)) {
			throw new FluvialOverlayUnavailableException(Reason.CORRUPT, "the world record in " + where + " is damaged (length or checksum)");
		}
		try (DataInputStream input = new DataInputStream(new ByteArrayInputStream(encoded, 0, body))) {
			if (input.readInt() != MAGIC) {
				throw new FluvialOverlayUnavailableException(Reason.CORRUPT, "the world record in " + where + " is not a world record");
			}
			// The versions are read before anything they could have changed the meaning of.
			requireVersion(input.readInt(), VERSION, "world record", where);
			requireVersion(input.readInt(), LandmassStore.LAYOUT_VERSION, "store layout", where);
			int expression = requireVersion(input.readInt(), WorldFluvialBinding.EXPRESSION_VERSION, "expression", where);
			long seed = input.readLong();
			String dimension = input.readUTF();
			ArtifactFingerprint inputFingerprint = readFingerprint(input), settingsFingerprint = readFingerprint(input);
			int policy = input.readUnsignedByte();
			ExplorationRules current = ExplorationRules.CURRENT;
			int budgetRule = requireVersion(input.readInt(), current.budgetRuleVersion(), "budget rule", where);
			int ringRule = requireVersion(input.readInt(), current.ringRuleVersion(), "ring rule", where);
			int canonicalWorldRule = requireVersion(input.readInt(), CANONICAL_WORLD_RULE_VERSION, "canonical world rule", where);
			requireVersion(input.readInt(), StoredFormFiles.STORED_FORM_VERSION, "stored form", where);
			int producer = input.readInt();
			if (producer > StoredFormFiles.PROD_ALGORITHM_VERSION) throw unsupportedProducer(producer, where);
			int mode = input.readUnsignedByte();
			if (producer != StoredFormFiles.PROD_ALGORITHM_VERSION && mode != SEALED) throw unsupportedProducer(producer, where);
			Seal seal = switch (mode) {
				case FLAT, TERRAIN_DIRECTORY -> null;
				case SEALED -> new Seal(FluvialTransportIdentity.read(input), FluvialTransportIdentity.readHash(input));
				default -> throw new IOException("its directory mode is invalid");
			};
			if (seal == null && policy != FluvialWorldPolicy.FOLLOWS_EXPLORATION.storedId()) {
				throw FluvialOverlayUnavailableException.unsupportedVersion("the unsealed landscape in " + where + " has policy " + policy,
					VersionDirection.NEWER);
			}
			if (seal != null && policy != seal.identity().policy().storedId()) {
				throw new IOException("its policy differs from its seal");
			}
			int initialNodeBudget = input.readInt();
			int count = input.readUnsignedShort();
			if (count > MAXIMUM_SEEDED) {
				throw new IOException("it names " + count + " seeded entries");
			}
			Seeded[] seeded = new Seeded[count];
			for (int index = 0; index < count; index++) {
				byte[] id = new byte[LandmassEntry.DOMAIN_ID_LENGTH];
				input.readFully(id);
				seeded[index] = new Seeded(new String(id, StandardCharsets.US_ASCII), readFingerprint(input));
			}
			if (input.read() != -1) {
				throw new IOException("it contains trailing data");
			}
			WorldRecord record = new WorldRecord(seed, dimension, inputFingerprint, settingsFingerprint, new ExplorationRules(budgetRule, ringRule),
				expression, canonicalWorldRule, producer, mode == TERRAIN_DIRECTORY, seal, initialNodeBudget, List.of(seeded));
			if (!Arrays.equals(record.encoded, encoded)) {
				throw new IOException("its encoding is not canonical");
			}
			return record;
		} catch (EOFException truncated) {
			throw new FluvialOverlayUnavailableException(Reason.CORRUPT, "the world record in " + where + " is damaged: it is truncated", truncated);
		} catch (IOException | IllegalArgumentException invalid) {
			throw new FluvialOverlayUnavailableException(Reason.CORRUPT, "the world record in " + where + " is damaged: " + invalid.getMessage(), invalid);
		}
	}

	/** The refusal of a world begun by a producer this build does not open. */
	static FluvialOverlayUnavailableException unsupportedProducer(int found, String where) {
		return unsupportedVersion(found, StoredFormFiles.PROD_ALGORITHM_VERSION, "producer algorithm", where);
	}

	private static int requireVersion(int found, int supported, String field, String where) throws FluvialOverlayUnavailableException {
		if (found != supported) throw unsupportedVersion(found, supported, field, where);
		return found;
	}

	private static FluvialOverlayUnavailableException unsupportedVersion(int found, int supported, String field, String where) {
		return FluvialOverlayUnavailableException.unsupportedVersion("the landscape in " + where + " has " + field + " version " + found
			+ " (this build reads " + supported + ")", found > supported ? VersionDirection.NEWER : VersionDirection.OLDER);
	}

	private static ArtifactFingerprint readFingerprint(DataInputStream input) throws IOException {
		byte[] value = new byte[ArtifactFingerprint.BYTE_LENGTH];
		input.readFully(value);
		return ArtifactFingerprint.ofBytes(value);
	}
}
