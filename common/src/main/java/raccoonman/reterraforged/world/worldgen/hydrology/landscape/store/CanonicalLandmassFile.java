package raccoonman.reterraforged.world.worldgen.hydrology.landscape.store;

import java.io.BufferedOutputStream;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.EOFException;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.security.DigestInputStream;
import java.security.DigestOutputStream;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;

import raccoonman.reterraforged.world.worldgen.hydrology.ComputationProfile;
import raccoonman.reterraforged.world.worldgen.hydrology.IslandDomainFingerprint;
import raccoonman.reterraforged.world.worldgen.hydrology.artifact.ArtifactFingerprint;
import raccoonman.reterraforged.world.worldgen.hydrology.artifact.ArtifactKey;
import raccoonman.reterraforged.world.worldgen.hydrology.artifact.ArtifactKind;
import raccoonman.reterraforged.world.worldgen.hydrology.artifact.DomainArtifactSerializer;
import raccoonman.reterraforged.world.worldgen.hydrology.artifact.UnsupportedArtifactVersionException;
import raccoonman.reterraforged.world.worldgen.hydrology.domain.HydrologyDomainDescriptor;
import raccoonman.reterraforged.world.worldgen.hydrology.domain.HydrologyDomainId;
import raccoonman.reterraforged.world.worldgen.hydrology.domain.HydrologyDomainIntegrity;
import raccoonman.reterraforged.world.worldgen.hydrology.domain.LandmassKind;
import raccoonman.reterraforged.world.worldgen.hydrology.landscape.manifest.FluvialTransportIdentity;
import raccoonman.reterraforged.world.worldgen.hydrology.landscape.manifest.WorldFluvialManifest;
import raccoonman.reterraforged.world.worldgen.hydrology.landscape.world.ExportResult;
import raccoonman.reterraforged.world.worldgen.hydrology.landscape.world.HydrologyDatapackExport;
import raccoonman.reterraforged.world.worldgen.hydrology.landscape.manifest.WorldFluvialManifestV4;
import raccoonman.reterraforged.world.worldgen.hydrology.landscape.manifest.WorldFluvialManifestV4.EnvelopeRef;
import raccoonman.reterraforged.world.worldgen.hydrology.landscape.manifest.WorldFluvialManifestV4.Island;
import raccoonman.reterraforged.world.worldgen.hydrology.landscape.store.LandmassWorldSettings.FastMode;

/** Manifest-bound transport identity, prepared budget and ownership references of each island. */
public final class CanonicalLandmassFile {
	public static final String FILE_NAME = "canonical_landmasses.bin";
	/** D12 changes baked ownership semantics, not the D11 descriptor and geometry-reference wire layout. */
	public static final int VERSION = 3;
	/** Five legal 4M-node descriptors, including three full masks each, fit without retaining the whole file in memory. */
	public static final int MAXIMUM_BYTES = 512 * 1024 * 1024;
	/** A bundle must fit the destination ownership catalog, which admits at most one million regions. */
	public static final int MAXIMUM_GEOMETRY_REFERENCES = 1_000_000;
	public static final int VERSION_V4 = 4;
	/** Canonical metadata for manifest V4 with computation profiles or a future world override. */
	public static final int VERSION_V5 = 5;
	public static final long MAXIMUM_V4_BYTES = 4L * 1024 * 1024 * 1024;
	public static final int MAXIMUM_V4_GEOMETRY_REFERENCES = 4096;
	private static final int MAGIC = 0x46574349;
	private static final int MAXIMUM_DESCRIPTOR_BYTES = 3 * 16_000_000 * Long.BYTES + 1024;
	private static final int GEOMETRY_KEY_BYTES = Integer.BYTES + ArtifactFingerprint.BYTE_LENGTH;

	private CanonicalLandmassFile() { }

	public record Prepared(HydrologyDomainDescriptor descriptor, int nodeBudget, List<ArtifactKey> geometryKeys,
		ComputationProfile profile) {
		/** Descriptor-only metadata is useful in codec tests, not sufficient for a world bundle. */
		public Prepared(HydrologyDomainDescriptor descriptor, int nodeBudget) { this(descriptor, nodeBudget, List.of()); }

		public Prepared(HydrologyDomainDescriptor descriptor, int nodeBudget, List<ArtifactKey> geometryKeys) {
			this(descriptor, nodeBudget, geometryKeys, ComputationProfile.STANDARD);
		}

		public Prepared {
			Objects.requireNonNull(descriptor);
			Objects.requireNonNull(profile);
			if (nodeBudget < 1 || descriptor.canonicalKind().isEmpty() || !HydrologyDomainIntegrity.valid(descriptor)
				|| !descriptor.id().equals(HydrologyDomainId.create(descriptor.seed(), descriptor.presetFingerprint(), descriptor.canonicalAnchorX(),
					descriptor.canonicalAnchorZ(), descriptor.algorithmVersion()))) {
				throw new IllegalArgumentException("Prepared canonical identity or node budget is invalid");
			}
			long[] nodes = descriptor.coarseLandMask();
			if (nodes.length == 0 || nodes.length > 16_000_000) throw new IllegalArgumentException("Canonical identity has no valid land mask");
			for (int i = 1; i < nodes.length; i++) {
				if (nodes[i] <= nodes[i - 1]) throw new IllegalArgumentException("Canonical land mask is not a set");
			}
			geometryKeys = List.copyOf(geometryKeys);
			if (geometryKeys.size() > MAXIMUM_GEOMETRY_REFERENCES) throw new IllegalArgumentException("Too many canonical geometry references");
			Set<ArtifactKey> unique = new HashSet<>();
			for (ArtifactKey key : geometryKeys) {
				if (key.kind() != ArtifactKind.DOMAIN || key.semanticVersion() != GeodesicOwnershipCodec.SEMANTIC_VERSION || !unique.add(key)) {
					throw new IllegalArgumentException("Canonical ownership references must be unique current geodesic keys");
				}
			}
		}
	}

	public record V4(Map<String, Prepared> prepared, Map<ArtifactKey, EnvelopeRef> geometry, FastMode fastMode) {
		public V4 {
			prepared = Collections.unmodifiableMap(new LinkedHashMap<>(prepared));
			geometry = Collections.unmodifiableMap(new LinkedHashMap<>(geometry));
			Objects.requireNonNull(fastMode);
		}
	}

	/** Writes the metadata in island order and returns the SHA-256 of the complete file for the manifest. */
	public static ArtifactFingerprint writeV4(OutputStream destination, FluvialTransportIdentity identity, List<Island> islands,
		Map<String, Prepared> prepared, Map<ArtifactKey, EnvelopeRef> geometry) throws IOException {
		return writeV4(destination, identity, islands, prepared, geometry, FastMode.PRESET);
	}

	public static ArtifactFingerprint writeV4(OutputStream destination, FluvialTransportIdentity identity, List<Island> islands,
		Map<String, Prepared> prepared, Map<ArtifactKey, EnvelopeRef> geometry, FastMode fastMode) throws IOException {
		islands = List.copyOf(islands);
		prepared = Map.copyOf(prepared);
		geometry = Map.copyOf(geometry);
		Objects.requireNonNull(fastMode);
		if (islands.isEmpty() || islands.size() > WorldFluvialManifestV4.MAXIMUM_ISLANDS || islands.size() != prepared.size()
			|| geometry.isEmpty() || geometry.size() > MAXIMUM_V4_GEOMETRY_REFERENCES) {
			throw new IllegalArgumentException("Canonical metadata island or geometry count is invalid");
		}
		requireV4Complete(identity, islands, prepared, geometry);
		boolean hasProfiles = fastMode != FastMode.PRESET
			|| prepared.values().stream().anyMatch(value -> !value.profile().equals(ComputationProfile.STANDARD));

		List<EnvelopeRef> proofs = new ArrayList<>(geometry.values());
		proofs.sort(Comparator.comparing(ref -> ref.key().fingerprint().value()));
		Map<ArtifactKey, Integer> indices = new HashMap<>();
		MessageDigest digest = sha256();
		LimitedOutput output = new LimitedOutput(new BufferedOutputStream(new DigestOutputStream(destination, digest), 64 * 1024), MAXIMUM_V4_BYTES);
		DataOutputStream body = new DataOutputStream(output);
		body.writeInt(MAGIC);
		body.writeInt(hasProfiles ? VERSION_V5 : VERSION_V4);
		identity.write(body);
		if (hasProfiles) body.writeByte(fastModeTag(fastMode));
		body.writeByte(islands.size());
		body.writeShort(proofs.size());
		for (int index = 0; index < proofs.size(); index++) {
			EnvelopeRef proof = proofs.get(index);
			indices.put(proof.key(), index);
			proof.write(body);
		}
		DomainArtifactSerializer serializer = new DomainArtifactSerializer();
		for (Island island : islands) {
			Prepared value = prepared.get(island.domainId());
			body.write(island.domainId().getBytes(StandardCharsets.US_ASCII));
			body.writeByte(kindTag(value.descriptor().canonicalKind().orElseThrow()));
			body.writeInt(value.nodeBudget());
			if (hasProfiles) {
				value.profile().requireSupported("Canonical landmass metadata for " + island.domainId());
				value.profile().write(body);
			}
			if (!serializer.tryWriteLengthPrefixedTo(value.descriptor(), body, MAXIMUM_V4_BYTES - output.count)) {
				throw new HydrologyDatapackExport.Refusal(ExportResult.Limit.BUNDLE_BYTES, MAXIMUM_V4_BYTES + 1L, MAXIMUM_V4_BYTES);
			}
			body.writeShort(value.geometryKeys().size());
			for (ArtifactKey key : value.geometryKeys()) body.writeShort(indices.get(key));
		}
		body.flush();
		return ArtifactFingerprint.ofBytes(digest.digest());
	}

	/** Validates the exact metadata bytes, identity, descriptors and geometry table against the manifest. */
	public static V4 readV4(InputStream source, WorldFluvialManifestV4 manifest) throws IOException {
		LimitedInput bounded = new LimitedInput(source, MAXIMUM_V4_BYTES);
		MessageDigest digest = sha256();
		DataInputStream input = new DataInputStream(new DigestInputStream(bounded, digest));
		try {
			if (input.readInt() != MAGIC) throw new IOException("Not canonical landmass metadata");
			int version = input.readInt();
			if (version != VERSION_V4 && version != VERSION_V5) {
				int supported = version < VERSION_V4 ? VERSION_V4 : VERSION_V5;
				throw new UnsupportedArtifactVersionException("Canonical landmass metadata", "format", version, supported);
			}
			if (!FluvialTransportIdentity.read(input).equals(manifest.identity())) throw new IOException("Canonical metadata belongs to another world");
			FastMode fastMode = version == VERSION_V5 ? readFastMode(input) : FastMode.PRESET;
			if (input.readUnsignedByte() != manifest.islands().size()) throw new IOException("Canonical metadata does not cover every manifest island");
			int proofCount = input.readUnsignedShort();
			if (proofCount < 1 || proofCount > MAXIMUM_V4_GEOMETRY_REFERENCES) throw new IOException("Canonical geometry proof count is invalid");
			List<ArtifactKey> keys = new ArrayList<>(proofCount);
			Map<ArtifactKey, EnvelopeRef> geometry = new LinkedHashMap<>();
			String previous = null;
			for (int index = 0; index < proofCount; index++) {
				EnvelopeRef proof = EnvelopeRef.read(input, ArtifactKind.DOMAIN, GeodesicOwnershipCodec.SEMANTIC_VERSION);
				String fingerprint = proof.key().fingerprint().value();
				if ((previous != null && previous.compareTo(fingerprint) >= 0) || proof.decodedBytes() > GeodesicOwnershipCodec.MAXIMUM_BYTES) {
					throw new IOException("Canonical geometry proofs are repeated, unordered or too large");
				}
				previous = fingerprint;
				keys.add(proof.key());
				geometry.put(proof.key(), proof);
			}
			DomainArtifactSerializer serializer = new DomainArtifactSerializer();
			Map<String, Prepared> prepared = new LinkedHashMap<>();
			Set<ArtifactKey> referenced = new HashSet<>();
			IslandDomainFingerprint preset = null;
			int references = 0;
			for (Island island : manifest.islands()) {
				byte[] id = new byte[LandmassEntry.DOMAIN_ID_LENGTH];
				input.readFully(id);
				if (!island.domainId().equals(new String(id, StandardCharsets.US_ASCII))) throw new IOException("Canonical metadata names another island");
				int tag = input.readUnsignedByte();
				int budget = input.readInt();
				if (island.nodeBudget() != budget) throw new IOException("Canonical descriptor budget differs from the manifest");
				ComputationProfile profile = version == VERSION_V5 ? ComputationProfile.read(input) : ComputationProfile.STANDARD;
				profile.requireSupported("Canonical landmass metadata for " + island.domainId());
				int length = input.readInt();
				if (length < 1 || length > serializer.maximumPayloadBytes() || length > MAXIMUM_V4_BYTES - bounded.count) {
					throw new IOException("Canonical descriptor payload length is invalid");
				}
				byte[] payload = readPayload(input, length);
				HydrologyDomainDescriptor descriptor = serializer.readFramedFrom(new ByteArrayInputStream(payload), length, 16_000_000, "Canonical descriptor");
				if (tag != kindTag(requireKind(descriptor))) throw new IOException("Canonical kind tag differs from its descriptor");
				int count = input.readUnsignedShort();
				if (count < 1 || count > proofCount || count > MAXIMUM_V4_GEOMETRY_REFERENCES - references) {
					throw new IOException("Canonical geometry reference count is invalid");
				}
				references += count;
				List<ArtifactKey> ownership = new ArrayList<>(count);
				for (int index = 0; index < count; index++) {
					int proof = input.readUnsignedShort();
					if (proof >= proofCount) throw new IOException("Canonical geometry reference names an unknown proof");
					ArtifactKey key = keys.get(proof);
					ownership.add(key);
					referenced.add(key);
				}
				Prepared value = new Prepared(descriptor, budget, ownership, profile);
				preset = requireV4Island(manifest.identity(), island, value, preset);
				prepared.put(island.domainId(), value);
			}
			if (referenced.size() != proofCount) throw new IOException("Canonical metadata contains unreferenced geometry proofs");
			if (input.read() != -1) throw new IOException("Canonical metadata contains trailing data");
			if (!ArtifactFingerprint.ofBytes(digest.digest()).equals(manifest.canonicalMetadataHash())) {
				throw new IOException("Canonical metadata SHA-256 differs from the manifest");
			}
			return new V4(prepared, geometry, fastMode);
		} catch (EOFException truncated) {
			throw new IOException("Canonical landmass metadata is truncated", truncated);
		} catch (IllegalArgumentException invalid) {
			throw new IOException("Canonical landmass metadata is invalid: " + invalid.getMessage(), invalid);
		}
	}

	private static int fastModeTag(FastMode fastMode) {
		return switch (fastMode) {
			case PRESET -> 0;
			case STANDARD -> 1;
			case FAST -> 2;
		};
	}

	private static FastMode readFastMode(DataInputStream input) throws IOException {
		int tag = input.readUnsignedByte();
		return switch (tag) {
			case 0 -> FastMode.PRESET;
			case 1 -> FastMode.STANDARD;
			case 2 -> FastMode.FAST;
			default -> throw new UnsupportedArtifactVersionException("Canonical landmass metadata", "future fast mode", tag, 2);
		};
	}

	private static void requireV4Complete(FluvialTransportIdentity identity, List<Island> islands, Map<String, Prepared> prepared,
		Map<ArtifactKey, EnvelopeRef> geometry) {
		Set<String> domains = new HashSet<>();
		Set<ArtifactKey> referenced = new HashSet<>();
		IslandDomainFingerprint preset = null;
		int references = 0;
		for (Island island : islands) {
			Prepared value = prepared.get(island.domainId());
			if (value == null || !domains.add(island.domainId())) {
				throw new IllegalArgumentException("Canonical metadata must name exactly the manifest islands");
			}
			preset = requireV4Island(identity, island, value, preset);
			int count = value.geometryKeys().size();
			if (count < 1 || count > MAXIMUM_V4_GEOMETRY_REFERENCES - references) {
				throw new IllegalArgumentException("Canonical metadata exceeds " + MAXIMUM_V4_GEOMETRY_REFERENCES + " geometry references or lacks island geometry");
			}
			references += count;
			for (ArtifactKey key : value.geometryKeys()) {
				EnvelopeRef proof = geometry.get(key);
				if (proof == null || !key.equals(proof.key()) || proof.decodedBytes() > GeodesicOwnershipCodec.MAXIMUM_BYTES) {
					throw new IllegalArgumentException("Canonical geometry proof is missing, mismatched or too large");
				}
				referenced.add(key);
			}
		}
		if (referenced.size() != geometry.size()) throw new IllegalArgumentException("Canonical metadata contains unreferenced geometry proofs");
	}

	private static IslandDomainFingerprint requireV4Island(FluvialTransportIdentity identity, Island island, Prepared prepared,
		IslandDomainFingerprint expectedPreset) {
		HydrologyDomainDescriptor descriptor = prepared.descriptor();
		IslandDomainFingerprint preset = descriptor.presetFingerprint();
		if (!descriptor.id().value().equals(island.domainId()) || descriptor.seed() != identity.seed() || prepared.nodeBudget() != island.nodeBudget()
			|| (expectedPreset != null && !preset.equals(expectedPreset))
			|| !ArtifactFingerprint.parse(preset.value()).value().equals(preset.value())) {
			throw new IllegalArgumentException("Prepared identity, world seed, domain preset or node budget does not match the manifest");
		}
		return preset;
	}

	/** Writes in manifest order; neither the map nor its descriptor arrays are modified. The caller owns the stream. */
	public static void write(OutputStream destination, WorldFluvialManifest.V3 manifest, Map<String, Prepared> prepared) throws IOException {
		if (!tryWriteV3(destination, manifest, prepared, ComputationProfile.STANDARD, MAXIMUM_BYTES)) {
			throw new IOException("Canonical metadata is too long");
		}
	}

	/** The enclosing receipt supplies the shared profile. Discard the stream on a size refusal. */
	public static boolean tryWriteV3(OutputStream destination, WorldFluvialManifest.V3 manifest, Map<String, Prepared> prepared,
		ComputationProfile profile, int maximumBytes) throws IOException {
		int references = requireComplete(manifest, prepared, profile);
		// Reserve the header, checksum, island IDs, tags, budgets and geometry tables before any descriptor.
		long fixed = 2L * Integer.BYTES + 2L * ArtifactFingerprint.BYTE_LENGTH + Byte.BYTES
			+ (LandmassEntry.DOMAIN_ID_LENGTH + Byte.BYTES + 2L * Integer.BYTES) * manifest.islandCount()
			+ (long) GEOMETRY_KEY_BYTES * references;
		long remaining = Math.min(MAXIMUM_BYTES, maximumBytes) - fixed;
		LimitedOutput output = new LimitedOutput(destination);
		MessageDigest digest = sha256();
		DataOutputStream body = new DataOutputStream(new BufferedOutputStream(new DigestOutputStream(output, digest), 64 * 1024));
		body.writeInt(MAGIC);
		body.writeInt(VERSION);
		body.write(manifest.key().fingerprint().bytes());
		body.writeByte(manifest.islandCount());
		DomainArtifactSerializer serializer = new DomainArtifactSerializer();
		for (WorldFluvialManifest.IslandEntryV3 island : manifest.islands()) {
			Prepared value = prepared.get(island.domainId());
			body.write(island.domainId().getBytes(StandardCharsets.US_ASCII));
			body.writeByte(kindTag(value.descriptor().canonicalKind().orElseThrow()));
			body.writeInt(value.nodeBudget());
			int start = body.size();
			if (!serializer.tryWriteLengthPrefixedTo(value.descriptor(), body, remaining)) return false;
			remaining -= body.size() - start;
			body.writeInt(value.geometryKeys().size());
			for (ArtifactKey key : value.geometryKeys()) {
				body.writeInt(key.semanticVersion());
				body.write(key.fingerprint().bytes());
			}
		}
		body.flush();
		output.write(digest.digest());
		output.flush();
		return true;
	}

	public static byte[] serialize(WorldFluvialManifest.V3 manifest, Map<String, Prepared> prepared) throws IOException {
		ByteArrayOutputStream output = new ByteArrayOutputStream();
		write(output, manifest, prepared);
		return output.toByteArray();
	}

	/** Reads bounded descriptor payloads one at a time; the returned map is immutable and complete for the manifest. */
	public static Map<String, Prepared> read(InputStream source, WorldFluvialManifest.V3 manifest) throws IOException {
		LimitedInput bounded = new LimitedInput(source);
		MessageDigest digest = sha256();
		DigestInputStream hashed = new DigestInputStream(bounded, digest);
		DataInputStream input = new DataInputStream(hashed);
		try {
			if (input.readInt() != MAGIC) throw new IOException("Not canonical landmass metadata");
			int version = input.readInt();
			if (version != VERSION) throw new UnsupportedArtifactVersionException("Canonical landmass metadata", "format", version, VERSION);
			byte[] key = new byte[ArtifactFingerprint.BYTE_LENGTH];
			input.readFully(key);
			if (!ArtifactFingerprint.ofBytes(key).equals(manifest.key().fingerprint())) throw new IOException("Canonical metadata belongs to another manifest");
			if (input.readUnsignedByte() != manifest.islandCount()) throw new IOException("Canonical metadata does not cover every manifest island");
			Map<String, Prepared> found = new LinkedHashMap<>();
			int references = 0;
			for (WorldFluvialManifest.IslandEntryV3 island : manifest.islands()) {
				byte[] id = new byte[LandmassEntry.DOMAIN_ID_LENGTH];
				input.readFully(id);
				if (!island.domainId().equals(new String(id, StandardCharsets.US_ASCII))) throw new IOException("Canonical metadata names another island");
				int tag = input.readUnsignedByte(), budget = input.readInt(), length = input.readInt();
				if (length < 1 || length > MAXIMUM_DESCRIPTOR_BYTES || length > MAXIMUM_BYTES - bounded.count - ArtifactFingerprint.BYTE_LENGTH) {
					throw new IOException("Canonical descriptor payload length is invalid");
				}
				byte[] payload = readPayload(input, length);
				preflight(payload);
				HydrologyDomainDescriptor descriptor = new DomainArtifactSerializer().deserialize(payload);
				LandmassKind kind = requireKind(descriptor);
				if (tag != kindTag(kind)) throw new IOException("Canonical kind tag differs from its descriptor");
				int count = input.readInt();
				if (count < 0 || count > MAXIMUM_GEOMETRY_REFERENCES - references
					|| (long) count * GEOMETRY_KEY_BYTES > MAXIMUM_BYTES - bounded.count - ArtifactFingerprint.BYTE_LENGTH) {
					throw new IOException("Canonical geometry reference count is invalid");
				}
				references += count;
				List<ArtifactKey> geometry = new ArrayList<>(Math.min(count, 1024));
				for (int n = 0; n < count; n++) {
					int geometryVersion = input.readInt();
					if (geometryVersion != GeodesicOwnershipCodec.SEMANTIC_VERSION) {
						throw new IOException("Canonical geometry reference uses an invalid semantic version");
					}
					input.readFully(key);
					geometry.add(new ArtifactKey(ArtifactKind.DOMAIN, geometryVersion, ArtifactFingerprint.ofBytes(key)));
				}
				Prepared value = new Prepared(descriptor, budget, geometry);
				requireIsland(manifest, island, value);
				found.put(island.domainId(), value);
			}
			byte[] expected = digest.digest();
			hashed.on(false);
			byte[] checksum = new byte[ArtifactFingerprint.BYTE_LENGTH];
			input.readFully(checksum);
			if (!Arrays.equals(expected, checksum) || input.read() != -1) throw new IOException("Canonical metadata checksum or trailing data is invalid");
			return Collections.unmodifiableMap(found);
		} catch (EOFException truncated) {
			throw new IOException("Canonical landmass metadata is truncated", truncated);
		} catch (IllegalArgumentException invalid) {
			throw new IOException("Canonical landmass metadata is invalid: " + invalid.getMessage(), invalid);
		}
	}

	public static Map<String, Prepared> parse(byte[] encoded, WorldFluvialManifest.V3 manifest) throws IOException {
		if (encoded.length > MAXIMUM_BYTES) throw new IOException("Canonical metadata is too long");
		return read(new ByteArrayInputStream(encoded), manifest);
	}

	private static int requireComplete(WorldFluvialManifest.V3 manifest, Map<String, Prepared> prepared, ComputationProfile profile) {
		Objects.requireNonNull(manifest);
		Objects.requireNonNull(prepared);
		Set<String> ids = new HashSet<>();
		for (WorldFluvialManifest.IslandEntryV3 island : manifest.islands()) ids.add(island.domainId());
		if (!ids.equals(prepared.keySet())) throw new IllegalArgumentException("Canonical metadata must name exactly the manifest islands");
		int references = 0;
		for (WorldFluvialManifest.IslandEntryV3 island : manifest.islands()) {
			Prepared value = Objects.requireNonNull(prepared.get(island.domainId()));
			if (!value.profile().equals(profile)) {
				throw new IllegalArgumentException("A computation profile requires manifest V4 canonical metadata");
			}
			requireIsland(manifest, island, value);
			references += value.geometryKeys().size();
			if (references > MAXIMUM_GEOMETRY_REFERENCES) throw new IllegalArgumentException("Too many canonical geometry references");
		}
		return references;
	}

	private static void requireIsland(WorldFluvialManifest.V3 manifest, WorldFluvialManifest.IslandEntryV3 island, Prepared prepared) {
		HydrologyDomainDescriptor descriptor = prepared.descriptor();
		if (!descriptor.id().value().equals(island.domainId()) || descriptor.seed() != manifest.worldSeed()
			|| (long) island.width() * island.height() > prepared.nodeBudget()) {
			throw new IllegalArgumentException("Prepared identity, world seed or node budget does not match its manifest island");
		}
	}

	private static LandmassKind requireKind(HydrologyDomainDescriptor descriptor) throws IOException {
		int version = descriptor.algorithmVersion();
		if (version != LandmassKind.COARSE.identityVersion() && version != LandmassKind.FINE_ONLY.identityVersion()) {
			int latest = Math.max(LandmassKind.COARSE.identityVersion(), LandmassKind.FINE_ONLY.identityVersion());
			throw new UnsupportedArtifactVersionException("Canonical landmass metadata", "identity", version, latest);
		}
		return descriptor.canonicalKind().orElseThrow(() -> new IOException("Canonical identity spacing does not match its kind"));
	}

	private static int kindTag(LandmassKind kind) { return kind == LandmassKind.COARSE ? 1 : 2; }

	private static byte[] readPayload(DataInputStream input, int length) throws IOException {
		ByteArrayOutputStream output = new ByteArrayOutputStream(Math.min(length, 8192));
		byte[] buffer = new byte[Math.min(length, 8192)];
		for (int left = length; left > 0;) {
			int read = input.read(buffer, 0, Math.min(buffer.length, left));
			if (read < 0) throw new EOFException();
			output.write(buffer, 0, read);
			left -= read;
		}
		return output.toByteArray();
	}

	private static void preflight(byte[] payload) throws IOException {
		try (DataInputStream input = new DataInputStream(new ByteArrayInputStream(payload))) {
			int magic = input.readInt(), version = input.readInt();
			if (magic == 0x444F4D4E && version != 1) throw new UnsupportedArtifactVersionException("Canonical descriptor", "format", version, 1);
			input.readUTF(); input.readLong(); input.readUTF(); input.skipNBytes(14L * Integer.BYTES);
			for (int array = 0; array < 3; array++) {
				int count = input.readInt();
				long bytes = (long) count * Long.BYTES;
				if (count < 0 || count > 16_000_000 || bytes > input.available() - Long.BYTES - (2 - array) * Integer.BYTES) {
					throw new IOException("Canonical descriptor array exceeds its payload");
				}
				input.skipNBytes(bytes);
			}
			input.readLong();
			if (input.read() != -1) throw new IOException("Canonical descriptor contains trailing bytes");
		}
	}

	private static MessageDigest sha256() {
		try { return MessageDigest.getInstance("SHA-256"); }
		catch (NoSuchAlgorithmException impossible) { throw new IllegalStateException(impossible); }
	}

	private static final class LimitedInput extends InputStream {
		private final InputStream source;
		private final long maximumBytes;
		private long count;
		LimitedInput(InputStream source) { this(source, MAXIMUM_BYTES); }
		LimitedInput(InputStream source, long maximumBytes) {
			this.source = source;
			this.maximumBytes = maximumBytes;
		}
		@Override public int read() throws IOException {
			int value = this.source.read();
			if (value >= 0 && ++this.count > this.maximumBytes) throw new IOException("Canonical metadata is too long");
			return value;
		}
		@Override public int read(byte[] bytes, int offset, int length) throws IOException {
			int read = this.source.read(bytes, offset, length);
			if (read > 0 && (this.count += read) > this.maximumBytes) throw new IOException("Canonical metadata is too long");
			return read;
		}
	}

	private static final class LimitedOutput extends OutputStream {
		private final OutputStream target;
		private final long maximumBytes;
		private long count;
		LimitedOutput(OutputStream target) { this(target, MAXIMUM_BYTES); }
		LimitedOutput(OutputStream target, long maximumBytes) {
			this.target = target;
			this.maximumBytes = maximumBytes;
		}
		@Override public void write(int value) throws IOException {
			if (++this.count > this.maximumBytes) throw this.tooLong();
			this.target.write(value);
		}
		@Override public void write(byte[] bytes, int offset, int length) throws IOException {
			if ((this.count += length) > this.maximumBytes) throw this.tooLong();
			this.target.write(bytes, offset, length);
		}
		@Override public void flush() throws IOException { this.target.flush(); }

		private IOException tooLong() {
			return this.maximumBytes == MAXIMUM_V4_BYTES
				? new HydrologyDatapackExport.Refusal(ExportResult.Limit.BUNDLE_BYTES, this.count, this.maximumBytes)
				: new IOException("Canonical metadata is too long");
		}
	}
}
