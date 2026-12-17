package raccoonman.reterraforged.world.worldgen.hydrology.landscape.store;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.EOFException;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.Arrays;

import org.jetbrains.annotations.Nullable;

import raccoonman.reterraforged.world.worldgen.hydrology.ComputationProfile;
import raccoonman.reterraforged.world.worldgen.hydrology.artifact.ArtifactFingerprint;
import raccoonman.reterraforged.world.worldgen.hydrology.artifact.UnsupportedArtifactVersionException;
import raccoonman.reterraforged.world.worldgen.hydrology.artifact.ArtifactKey;
import raccoonman.reterraforged.world.worldgen.hydrology.artifact.ArtifactKind;
import raccoonman.reterraforged.world.worldgen.hydrology.artifact.DomainArtifactSerializer;
import raccoonman.reterraforged.world.worldgen.hydrology.artifact.RillPlanArtifact;
import raccoonman.reterraforged.world.worldgen.hydrology.domain.CanonicalLandmassResolver;
import raccoonman.reterraforged.world.worldgen.hydrology.domain.HydrologyDomainDescriptor;
import raccoonman.reterraforged.world.worldgen.hydrology.domain.HydrologyDomainId;
import raccoonman.reterraforged.world.worldgen.hydrology.domain.HydrologyDomainIntegrity;
import raccoonman.reterraforged.world.worldgen.hydrology.domain.LandmassKind;
import raccoonman.reterraforged.world.worldgen.hydrology.landscape.world.FluvialOverlayUnavailableException.VersionDirection;

/**
 * {@code <domainId>.landmass}: one landmass of a world, immutable once its file has its name.
 * <p>
 * Every entry says which world it belongs to ({@link WorldRecord#identityKey()}), whether it was seeded from the editor (with its
 * place in the seeded order) or explored, the node budget it was computed with, its coarse land when the producer recorded it
 * (always for an explored landmass), and its status. A READY entry names its stored form: the stored-form and algorithm versions it
 * was written by (it is read by the reader of that version, whatever the build's own is), the raster and vectors keys, the
 * stored-form hash, the lattice, the box of blocks it may own, whether its lattice encloses it, the RTF continents of its land, and
 * the length and SHA-256 of the raster's lead (envelope header, raster header, tile index). With the lead hash the raster is opened
 * without reading its tiles: the entry's own trailer vouches for the index, the index's CRCs for the tiles. A LEGACY_RIVERS entry
 * says that this landmass keeps RTF's own rivers for good, and which refusal of the world (never of the machine) decided it.
 * <p>
 * Big-endian: magic, entry version, world identity key, id (32 ASCII hex digits), origin, seeded ordinal (255: not seeded), node
 * budget, coarse land flag and coarse land, status, the status's fields, and the optional READY rill fingerprint, followed by
 * the SHA-256 of everything before. Committing or adopting the same facts twice gives the same file.
 */
public final class LandmassEntry {
	public static final String FILE_SUFFIX = ".landmass";
	public static final int VERSION = 2;
	static final int PROFILE_VERSION = 3;
	/**
	 * Review B m7: the largest entry this build writes, a sparse 16-block coarse land and a fine-only descriptor mask both at the
	 * fine-region ceiling (8 bytes a node each), plus every other field, with headroom.
	 */
	public static final int MAXIMUM_BYTES = 16 * CanonicalLandmassResolver.Limits.PRODUCTION.maxFineRegionNodes() + (1 << 20);
	private static final int MAXIMUM_DESCRIPTOR_BYTES = 8 * CanonicalLandmassResolver.Limits.PRODUCTION.maxFineRegionNodes() + (64 << 10);
	public static final int DOMAIN_ID_LENGTH = 32;
	public static final int MAXIMUM_RIVER_CONTINENTS = 512;
	public static final int MAXIMUM_REFUSAL_KIND_LENGTH = 64;
	public static final int MAXIMUM_REFUSAL_DETAIL_LENGTH = 512;
	private static final int MAGIC = 0x5254464C;
	private static final int NOT_SEEDED = 255;

	public enum Origin {
		/** Computed in the editor at the chosen quality and imported before the world started. */
		SEEDED(1),
		/** Computed while the game ran, the first time something touched the landmass. */
		EXPLORED(2);

		private final int id;

		Origin(int id) {
			this.id = id;
		}
	}

	public enum Status {
		READY(1),
		/** RTF's own rivers, for good: the world refused this landmass. */
		LEGACY_RIVERS(2);

		private final int id;

		Status(int id) {
			this.id = id;
		}
	}

	/** Node (i, j) of the lattice is block (originX + i * spacing, originZ + j * spacing). */
	public record Lattice(int originX, int originZ, int width, int height, int spacing) {
		public Lattice {
			if (width < 1 || height < 1 || spacing < 1 || originX + (long) (width - 1) * spacing > Integer.MAX_VALUE
				|| originZ + (long) (height - 1) * spacing > Integer.MAX_VALUE) {
				throw new IllegalArgumentException("Landmass lattice is invalid");
			}
		}
	}

	/** The inclusive box of blocks outside which the landmass owns nothing. */
	public record OwnedBox(int minX, int minZ, int maxX, int maxZ) {
		public OwnedBox {
			if (minX > maxX || minZ > maxZ) {
				throw new IllegalArgumentException("Landmass owned box is invalid");
			}
		}
	}

	/** The stored form of a READY landmass. */
	public record StoredFormRef(int storedFormVersion, int prodAlgorithmVersion, ArtifactKey raster, ArtifactKey vectors, ArtifactFingerprint storedFormHash,
		int rasterLeadBytes, ArtifactFingerprint rasterLeadHash) {
		public StoredFormRef {
			if (storedFormVersion < 1 || prodAlgorithmVersion < 1 || raster == null || raster.kind() != ArtifactKind.RASTER || vectors == null
				|| vectors.kind() != ArtifactKind.VECTORS || storedFormHash == null || rasterLeadBytes < 1 || rasterLeadHash == null) {
				throw new IllegalArgumentException("Landmass stored form reference is invalid");
			}
		}
	}

	private final ArtifactFingerprint identityKey;
	private final String domainId;
	private final Origin origin;
	private final int seededOrdinal;
	private final int nodeBudget;
	private final @Nullable CoarseLand coarseLand;
	private final @Nullable HydrologyDomainDescriptor descriptor;
	private final Status status;
	private final @Nullable StoredFormRef storedForm;
	private final @Nullable ArtifactKey rills;
	private final ComputationProfile profile;
	private final @Nullable Lattice lattice;
	private final @Nullable OwnedBox ownedBox;
	private final boolean enclosed;
	private final long[] riverContinents;
	private final @Nullable String refusalKind, refusalDetail;
	private final byte[] encoded;
	private final ArtifactFingerprint hash;

	private LandmassEntry(ArtifactFingerprint identityKey, String domainId, Origin origin, int seededOrdinal, int nodeBudget, @Nullable CoarseLand coarseLand,
		Status status, @Nullable StoredFormRef storedForm, @Nullable Lattice lattice, @Nullable OwnedBox ownedBox, boolean enclosed, long[] riverContinents,
		@Nullable String refusalKind, @Nullable String refusalDetail, @Nullable HydrologyDomainDescriptor descriptor,
		@Nullable ArtifactKey rills, ComputationProfile profile) {
		if (identityKey == null || !isDomainId(domainId) || origin == null || status == null || nodeBudget < 1
			|| (origin == Origin.SEEDED ? seededOrdinal < 0 || seededOrdinal >= WorldRecord.MAXIMUM_SEEDED : seededOrdinal != -1)
			|| (origin == Origin.EXPLORED && coarseLand == null)) {
			throw new IllegalArgumentException("Landmass entry identity is invalid");
		}
		if (status == Status.READY) {
			if (storedForm == null || lattice == null || ownedBox == null || riverContinents == null || riverContinents.length > MAXIMUM_RIVER_CONTINENTS) {
				throw new IllegalArgumentException("A READY landmass entry needs its stored form, lattice, owned box and river continents");
			}
			if (rills != null && !RillPlanArtifact.isKey(rills)) throw new IllegalArgumentException("Invalid landmass rill reference");
			for (int index = 1; index < riverContinents.length; index++) {
				if (riverContinents[index - 1] >= riverContinents[index]) {
					throw new IllegalArgumentException("Landmass river continents must be strictly ascending");
				}
			}
		} else if (refusalKind == null || !refusalKind.matches("[A-Z][A-Z0-9_]{0," + (MAXIMUM_REFUSAL_KIND_LENGTH - 1) + "}") || refusalDetail == null
			|| refusalDetail.length() > MAXIMUM_REFUSAL_DETAIL_LENGTH) {
			throw new IllegalArgumentException("A landmass left to RTF's own rivers needs the kind of the refusal");
		}
		this.identityKey = identityKey;
		this.domainId = domainId;
		this.origin = origin;
		this.seededOrdinal = seededOrdinal;
		this.nodeBudget = nodeBudget;
		this.coarseLand = coarseLand;
		requireDescriptor(domainId, coarseLand, descriptor);
		this.descriptor = descriptor;
		this.status = status;
		this.storedForm = storedForm;
		this.rills = rills;
		if (profile == null || !profile.supported() || status != Status.READY && !profile.equals(ComputationProfile.STANDARD)) {
			throw new IllegalArgumentException("Invalid landmass computation profile");
		}
		this.profile = profile;
		this.lattice = lattice;
		this.ownedBox = ownedBox;
		this.enclosed = enclosed;
		this.riverContinents = riverContinents == null ? new long[0] : riverContinents.clone();
		this.refusalKind = refusalKind;
		this.refusalDetail = refusalDetail;
		this.encoded = this.encode();
		if (this.encoded.length > MAXIMUM_BYTES) {
			throw new IllegalArgumentException("Landmass entry is " + this.encoded.length + " bytes long");
		}
		this.hash = ArtifactFingerprint.ofBytes(Arrays.copyOfRange(this.encoded, this.encoded.length - ArtifactFingerprint.BYTE_LENGTH, this.encoded.length));
	}

	/** @param seededOrdinal the place in the seeded order, or -1 for an explored landmass */
	public static LandmassEntry ready(ArtifactFingerprint identityKey, String domainId, Origin origin, int seededOrdinal, int nodeBudget,
		@Nullable CoarseLand coarseLand, StoredFormRef storedForm, Lattice lattice, OwnedBox ownedBox, boolean enclosed, long[] riverContinents) {
		return ready(identityKey, domainId, origin, seededOrdinal, nodeBudget, coarseLand, storedForm, lattice, ownedBox, enclosed, riverContinents, null);
	}

	public static LandmassEntry ready(ArtifactFingerprint identityKey, String domainId, Origin origin, int seededOrdinal, int nodeBudget,
		@Nullable CoarseLand coarseLand, StoredFormRef storedForm, Lattice lattice, OwnedBox ownedBox, boolean enclosed, long[] riverContinents,
		@Nullable HydrologyDomainDescriptor descriptor) {
		return ready(identityKey, domainId, origin, seededOrdinal, nodeBudget, coarseLand, storedForm, lattice, ownedBox, enclosed,
			riverContinents, descriptor, null, ComputationProfile.STANDARD);
	}

	public static LandmassEntry ready(ArtifactFingerprint identityKey, String domainId, Origin origin, int seededOrdinal, int nodeBudget,
		@Nullable CoarseLand coarseLand, StoredFormRef storedForm, Lattice lattice, OwnedBox ownedBox, boolean enclosed, long[] riverContinents,
		@Nullable HydrologyDomainDescriptor descriptor, @Nullable ArtifactKey rills) {
		return ready(identityKey, domainId, origin, seededOrdinal, nodeBudget, coarseLand, storedForm, lattice, ownedBox, enclosed,
			riverContinents, descriptor, rills, ComputationProfile.STANDARD);
	}

	public static LandmassEntry ready(ArtifactFingerprint identityKey, String domainId, Origin origin, int seededOrdinal, int nodeBudget,
		@Nullable CoarseLand coarseLand, StoredFormRef storedForm, Lattice lattice, OwnedBox ownedBox, boolean enclosed, long[] riverContinents,
		@Nullable HydrologyDomainDescriptor descriptor, ComputationProfile profile) {
		return ready(identityKey, domainId, origin, seededOrdinal, nodeBudget, coarseLand, storedForm, lattice, ownedBox, enclosed,
			riverContinents, descriptor, null, profile);
	}

	public static LandmassEntry ready(ArtifactFingerprint identityKey, String domainId, Origin origin, int seededOrdinal, int nodeBudget,
		@Nullable CoarseLand coarseLand, StoredFormRef storedForm, Lattice lattice, OwnedBox ownedBox, boolean enclosed, long[] riverContinents,
		@Nullable HydrologyDomainDescriptor descriptor, @Nullable ArtifactKey rills, ComputationProfile profile) {
		return new LandmassEntry(identityKey, domainId, origin, seededOrdinal, nodeBudget, coarseLand, Status.READY, storedForm, lattice, ownedBox, enclosed,
			riverContinents, null, null, descriptor, rills, profile);
	}

	/** An explored landmass the world refused: it keeps RTF's own rivers. */
	public static LandmassEntry legacyRivers(ArtifactFingerprint identityKey, String domainId, int nodeBudget, CoarseLand coarseLand, String refusalKind,
		String refusalDetail) {
		return legacyRivers(identityKey, domainId, nodeBudget, coarseLand, refusalKind, refusalDetail, null);
	}

	public static LandmassEntry legacyRivers(ArtifactFingerprint identityKey, String domainId, int nodeBudget, CoarseLand coarseLand, String refusalKind,
		String refusalDetail, @Nullable HydrologyDomainDescriptor descriptor) {
		return new LandmassEntry(identityKey, domainId, Origin.EXPLORED, -1, nodeBudget, coarseLand, Status.LEGACY_RIVERS, null, null, null, false, null,
			refusalKind, refusalDetail, descriptor, null, ComputationProfile.STANDARD);
	}

	static void requireDescriptor(String domainId, @Nullable CoarseLand land, @Nullable HydrologyDomainDescriptor descriptor) {
		if (descriptor == null) return;
		if (land == null || descriptor.canonicalKind().isEmpty() || !domainId.equals(descriptor.id().value())
			|| !descriptor.id().equals(HydrologyDomainId.create(descriptor.seed(), descriptor.presetFingerprint(), descriptor.canonicalAnchorX(),
				descriptor.canonicalAnchorZ(), descriptor.algorithmVersion())) || !HydrologyDomainIntegrity.valid(descriptor)
			|| land.spacing() != descriptor.coarseSpacing() || !land.sameNodes(descriptor.coarseLandMask())) {
			throw new IllegalArgumentException("Landmass identity descriptor does not match its id and land mask");
		}
	}

	public static boolean isDomainId(String value) {
		if (value == null || value.length() != DOMAIN_ID_LENGTH) {
			return false;
		}
		for (int index = 0; index < DOMAIN_ID_LENGTH; index++) {
			char c = value.charAt(index);
			if (!((c >= '0' && c <= '9') || (c >= 'a' && c <= 'f'))) {
				return false;
			}
		}
		return true;
	}

	public static String fileName(String domainId) {
		return domainId + FILE_SUFFIX;
	}

	public ArtifactFingerprint identityKey() {
		return this.identityKey;
	}

	public String domainId() {
		return this.domainId;
	}

	public Origin origin() {
		return this.origin;
	}

	/** The place in the seeded order; -1 for an explored landmass. */
	public int seededOrdinal() {
		return this.seededOrdinal;
	}

	/** The node budget the landmass was computed with: the editor quality's for a seeded one, the player's at that time otherwise. */
	public int nodeBudget() {
		return this.nodeBudget;
	}

	/** Null only for a seeded entry whose producer recorded none. */
	public @Nullable CoarseLand coarseLand() {
		return this.coarseLand;
	}

	/** The complete canonical identity, when provided; this version is independent of the solver's version. */
	public @Nullable HydrologyDomainDescriptor descriptor() {
		return this.descriptor;
	}

	public Status status() {
		return this.status;
	}

	public boolean ready() {
		return this.status == Status.READY;
	}

	public StoredFormRef storedForm() {
		return this.requireReady(this.storedForm);
	}

	public @Nullable ArtifactKey rills() {
		return this.rills;
	}

	public ComputationProfile profile() {
		return this.profile;
	}

	public Lattice lattice() {
		return this.requireReady(this.lattice);
	}

	public OwnedBox ownedBox() {
		return this.requireReady(this.ownedBox);
	}

	public boolean enclosed() {
		this.requireReady(this.storedForm);
		return this.enclosed;
	}

	public long[] riverContinents() {
		this.requireReady(this.storedForm);
		return this.riverContinents.clone();
	}

	/** The name of the refusal that left this landmass to RTF's own rivers; null for a READY entry. */
	public @Nullable String refusalKind() {
		return this.refusalKind;
	}

	public @Nullable String refusalDetail() {
		return this.refusalDetail;
	}

	/** The SHA-256 trailer of the entry file. */
	public ArtifactFingerprint hash() {
		return this.hash;
	}

	public String fileName() {
		return fileName(this.domainId);
	}

	public byte[] serialize() {
		return this.encoded.clone();
	}

	private <T> T requireReady(@Nullable T value) {
		if (value == null) {
			throw new IllegalStateException("Landmass " + this.domainId + " keeps RTF's own rivers and has no stored form");
		}
		return value;
	}

	private byte[] encode() {
		EntryBuffer buffer = new EntryBuffer();
		try (DataOutputStream output = new DataOutputStream(buffer)) {
			output.writeInt(MAGIC);
			boolean profiled = !this.profile.equals(ComputationProfile.STANDARD);
			output.writeInt(profiled ? PROFILE_VERSION : VERSION);
			if (profiled) this.profile.write(output);
			output.write(this.identityKey.bytes());
			output.write(this.domainId.getBytes(StandardCharsets.US_ASCII));
			output.writeByte(this.origin.id);
			output.writeByte(this.seededOrdinal < 0 ? NOT_SEEDED : this.seededOrdinal);
			output.writeInt(this.nodeBudget);
			output.writeBoolean(this.coarseLand != null);
			if (this.coarseLand != null) {
				this.coarseLand.writeStore(output);
			}
			byte[] descriptor = this.descriptor == null ? null : new DomainArtifactSerializer().serialize(this.descriptor);
			output.writeInt(descriptor == null ? -1 : descriptor.length);
			if (descriptor != null) output.write(descriptor);
			output.writeByte(this.status.id);
			if (this.status == Status.READY) {
				StoredFormRef stored = this.storedForm;
				output.writeInt(stored.storedFormVersion());
				output.writeInt(stored.prodAlgorithmVersion());
				output.writeInt(stored.raster().semanticVersion());
				output.write(stored.raster().fingerprint().bytes());
				output.writeInt(stored.vectors().semanticVersion());
				output.write(stored.vectors().fingerprint().bytes());
				output.write(stored.storedFormHash().bytes());
				output.writeInt(stored.rasterLeadBytes());
				output.write(stored.rasterLeadHash().bytes());
				output.writeInt(this.lattice.originX());
				output.writeInt(this.lattice.originZ());
				output.writeInt(this.lattice.width());
				output.writeInt(this.lattice.height());
				output.writeInt(this.lattice.spacing());
				output.writeInt(this.ownedBox.minX());
				output.writeInt(this.ownedBox.minZ());
				output.writeInt(this.ownedBox.maxX());
				output.writeInt(this.ownedBox.maxZ());
				output.writeBoolean(this.enclosed);
				output.writeShort(this.riverContinents.length);
				for (long continent : this.riverContinents) {
					output.writeLong(continent);
				}
				if (this.rills != null) output.write(this.rills.fingerprint().bytes());
			} else {
				output.writeUTF(this.refusalKind);
				output.writeUTF(this.refusalDetail);
			}
			output.write(buffer.checksum());
		} catch (IOException impossible) {
			throw new IllegalStateException(impossible);
		}
		return buffer.toByteArray();
	}

	/**
	 * @param domainId the landmass the bytes were stored for, used in the failure
	 * @throws StoredLandmassException CORRUPT for damage, UNSUPPORTED_VERSION for an entry version this build does not read
	 */
	public static LandmassEntry parse(byte[] encoded, String domainId) throws StoredLandmassException {
		int body = encoded.length - ArtifactFingerprint.BYTE_LENGTH;
		if (encoded.length > MAXIMUM_BYTES || body < 2 * Integer.BYTES
			|| !Arrays.equals(encoded, body, encoded.length, checksum(encoded, body), 0, ArtifactFingerprint.BYTE_LENGTH)) {
			throw damaged(domainId, "its length or checksum is wrong", null);
		}
		try (DataInputStream input = new DataInputStream(new ByteArrayInputStream(encoded, 0, body))) {
			if (input.readInt() != MAGIC) {
				throw damaged(domainId, "it is not a landmass entry", null);
			}
			int version = input.readInt();
			if (version != VERSION && version != PROFILE_VERSION) {
				throw new StoredLandmassException(domainId, StoredLandmassException.Reason.UNSUPPORTED_VERSION, StoredLandmassException.Part.ENTRY,
					"the entry has version " + version + " (this build reads " + VERSION + ")", version > VERSION ? VersionDirection.NEWER : VersionDirection.OLDER, null);
			}
			ComputationProfile profile = version == PROFILE_VERSION ? ComputationProfile.read(input) : ComputationProfile.STANDARD;
			try {
				profile.requireSupported("Landmass entry");
			} catch (UnsupportedArtifactVersionException incompatible) {
				throw StoredLandmassException.unsupportedProfile(domainId, StoredLandmassException.Part.ENTRY, incompatible);
			}
			ArtifactFingerprint identityKey = readFingerprint(input);
			byte[] id = new byte[DOMAIN_ID_LENGTH];
			input.readFully(id);
			Origin origin = switch (input.readUnsignedByte()) {
				case 1 -> Origin.SEEDED;
				case 2 -> Origin.EXPLORED;
				default -> throw new IOException("its origin is unknown");
			};
			int ordinal = input.readUnsignedByte();
			int nodeBudget = input.readInt();
			int hasCoarseLand = input.readUnsignedByte();
			if (hasCoarseLand > 1) {
				throw new IOException("its coarse land flag is invalid");
			}
			CoarseLand coarseLand = hasCoarseLand == 1 ? CoarseLand.readStore(input) : null;
			HydrologyDomainDescriptor descriptor = readDescriptor(input, domainId);
			int status = input.readUnsignedByte();
			LandmassEntry entry;
			if (status == Status.READY.id) {
				int storedFormVersion = input.readInt(), algorithmVersion = input.readInt();
				ArtifactKey raster = new ArtifactKey(ArtifactKind.RASTER, input.readInt(), readFingerprint(input));
				ArtifactKey vectors = new ArtifactKey(ArtifactKind.VECTORS, input.readInt(), readFingerprint(input));
				StoredFormRef stored = new StoredFormRef(storedFormVersion, algorithmVersion, raster, vectors, readFingerprint(input), input.readInt(),
					readFingerprint(input));
				Lattice lattice = new Lattice(input.readInt(), input.readInt(), input.readInt(), input.readInt(), input.readInt());
				OwnedBox box = new OwnedBox(input.readInt(), input.readInt(), input.readInt(), input.readInt());
				int enclosed = input.readUnsignedByte();
				int count = input.readUnsignedShort();
				if (enclosed > 1 || count > MAXIMUM_RIVER_CONTINENTS) {
					throw new IOException("its enclosure flag or river continent count is invalid");
				}
				long[] continents = new long[count];
				for (int index = 0; index < count; index++) {
					continents[index] = input.readLong();
				}
				ArtifactKey rills = input.available() == 0 ? null : RillPlanArtifact.key(readFingerprint(input));
				entry = new LandmassEntry(identityKey, new String(id, StandardCharsets.US_ASCII), origin, ordinal == NOT_SEEDED ? -1 : ordinal, nodeBudget,
					coarseLand, Status.READY, stored, lattice, box, enclosed == 1, continents, null, null, descriptor, rills, profile);
			} else if (status == Status.LEGACY_RIVERS.id) {
				entry = new LandmassEntry(identityKey, new String(id, StandardCharsets.US_ASCII), origin, ordinal == NOT_SEEDED ? -1 : ordinal, nodeBudget,
					coarseLand, Status.LEGACY_RIVERS, null, null, null, false, null, input.readUTF(), input.readUTF(), descriptor, null, profile);
			} else {
				throw new IOException("its status is unknown");
			}
			if (input.read() != -1) {
				throw new IOException("it contains trailing data");
			}
			// One landmass has one encoding: anything else was not written by a store.
			if (!Arrays.equals(entry.encoded, encoded)) {
				throw new IOException("it is not in its canonical form");
			}
			return entry;
		} catch (EOFException truncated) {
			throw damaged(domainId, "it is truncated", truncated);
		} catch (IOException | IllegalArgumentException invalid) {
			throw damaged(domainId, invalid.getMessage(), invalid);
		}
	}

	private static @Nullable HydrologyDomainDescriptor readDescriptor(DataInputStream input, String id) throws IOException, StoredLandmassException {
		int length = input.readInt();
		if (length == -1) return null;
		if (length < 1 || length > MAXIMUM_DESCRIPTOR_BYTES || length > input.available()) throw new IOException("Identity descriptor length is invalid");
		byte[] payload = new byte[length];
		input.readFully(payload);
		// The generic serializer bounds cardinalities, but a short hostile payload must not allocate its claimed long arrays.
		try (DataInputStream probe = new DataInputStream(new ByteArrayInputStream(payload))) {
			int magic = probe.readInt(), format = probe.readInt();
			if (magic == 0x444F4D4E && format != 1) {
				throw new StoredLandmassException(id, StoredLandmassException.Reason.UNSUPPORTED_VERSION, StoredLandmassException.Part.ENTRY,
					"the canonical descriptor payload has format " + format + " (this build reads 1)",
					format > 1 ? VersionDirection.NEWER : VersionDirection.OLDER, null);
			}
			probe.readUTF();
			probe.readLong();
			probe.readUTF();
			probe.skipNBytes(14L * Integer.BYTES);
			for (int array = 0; array < 3; array++) {
				int count = probe.readInt();
				long bytes = (long) count * Long.BYTES;
				if (count < 0 || count > 16_000_000 || bytes > probe.available() - Long.BYTES - (2 - array) * Integer.BYTES) {
					throw new IOException("Identity descriptor array length is invalid");
				}
				probe.skipNBytes(bytes);
			}
			probe.readLong();
			if (probe.read() != -1) throw new IOException("Identity descriptor contains trailing data");
		}
		HydrologyDomainDescriptor descriptor = new DomainArtifactSerializer().deserialize(payload);
		int version = descriptor.algorithmVersion();
		if (version != LandmassKind.COARSE.identityVersion() && version != LandmassKind.FINE_ONLY.identityVersion()) {
			int latest = Math.max(LandmassKind.COARSE.identityVersion(), LandmassKind.FINE_ONLY.identityVersion());
			throw new StoredLandmassException(id, StoredLandmassException.Reason.UNSUPPORTED_VERSION, StoredLandmassException.Part.ENTRY,
				"the canonical identity has version " + version, version > latest ? VersionDirection.NEWER : VersionDirection.OLDER, null);
		}
		if (descriptor.canonicalKind().isEmpty()) throw new IOException("Canonical identity spacing does not match its current kind");
		return descriptor;
	}

	private static byte[] checksum(byte[] bytes, int length) {
		try {
			MessageDigest digest = MessageDigest.getInstance("SHA-256");
			digest.update(bytes, 0, length);
			return digest.digest();
		} catch (NoSuchAlgorithmException impossible) {
			throw new IllegalStateException(impossible);
		}
	}

	private static final class EntryBuffer extends ByteArrayOutputStream {
		byte[] checksum() { return LandmassEntry.checksum(this.buf, this.count); }
	}

	private static StoredLandmassException damaged(String domainId, String detail, @Nullable Throwable cause) {
		return new StoredLandmassException(domainId, StoredLandmassException.Reason.CORRUPT, StoredLandmassException.Part.ENTRY,
			"the entry is damaged: " + detail, cause);
	}

	private static ArtifactFingerprint readFingerprint(DataInputStream input) throws IOException {
		byte[] value = new byte[ArtifactFingerprint.BYTE_LENGTH];
		input.readFully(value);
		return ArtifactFingerprint.ofBytes(value);
	}

	@Override
	public boolean equals(Object other) {
		return other == this || other instanceof LandmassEntry entry && Arrays.equals(this.encoded, entry.encoded);
	}

	@Override
	public int hashCode() {
		return this.hash.hashCode();
	}

	@Override
	public String toString() {
		return "LandmassEntry[" + this.domainId + " " + this.origin + " " + this.status + " " + this.hash.value().substring(0, 16) + "]";
	}
}
