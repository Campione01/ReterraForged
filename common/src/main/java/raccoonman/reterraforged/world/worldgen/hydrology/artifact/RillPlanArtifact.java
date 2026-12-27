package raccoonman.reterraforged.world.worldgen.hydrology.artifact;

import static raccoonman.reterraforged.world.worldgen.hydrology.artifact.StoredFormFiles.arrayBytes;

import java.io.ByteArrayInputStream;
import java.io.EOFException;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.Objects;
import java.util.zip.CRC32C;

import org.jetbrains.annotations.Nullable;

import raccoonman.reterraforged.world.worldgen.hydrology.artifact.StoredFormFiles.GrantObserver;
import raccoonman.reterraforged.world.worldgen.hydrology.landscape.manifest.WorldFluvialManifest.IslandEntryV3;
import raccoonman.reterraforged.world.worldgen.hydrology.landscape.store.LandmassEntry.OwnedBox;
import raccoonman.reterraforged.world.worldgen.hydrology.rill.RillPlan;
import raccoonman.reterraforged.world.worldgen.hydrology.rill.RillPlan.Column;

/** Versioned, content-addressed rill columns bound to one domain and stored form. */
public final class RillPlanArtifact implements ArtifactSerializer<RillPlan> {
	public static final int SEMANTIC_VERSION = 1;
	// The preview scope includes the fixed-width version, even when no new piece is on.
	public static final int PAYLOAD_VERSION = 3;
	static final int STEPS_VERSION = 4;
	private static final int RIVER_COLUMNS = 2;
	private static final int DECORATION_PAYLOAD = 1;
	public static final int MAXIMUM_COLUMNS = 1 << 20;
	private static final int MAGIC = 0x52494C4C;
	private static final int DOMAIN_BYTES = 32;
	private static final int HEADER_BYTES = 3 * Integer.BYTES + DOMAIN_BYTES + ArtifactFingerprint.BYTE_LENGTH;
	private static final int COLUMN_BYTES = 4 * Integer.BYTES;
	public static final int MAXIMUM_PAYLOAD_BYTES = HEADER_BYTES + MAXIMUM_COLUMNS * (COLUMN_BYTES + 1);
	private static final int PAGE_BYTES = 64 * 1024;

	private final ArtifactKey key;
	private final String domainId;
	private final ArtifactFingerprint storedFormHash;
	private final GrantObserver observer;
	private final RillPlan expected;
	private final int maximumLength;
	private final @Nullable OwnedBox bounds;

	public RillPlanArtifact(ArtifactKey key, String domainId, ArtifactFingerprint storedFormHash) {
		this(key, domainId, storedFormHash, GrantObserver.NONE);
	}

	public RillPlanArtifact(ArtifactKey key, String domainId, ArtifactFingerprint storedFormHash, GrantObserver observer) {
		this(key, domainId, storedFormHash, observer, null);
	}

	RillPlanArtifact(ArtifactKey key, String domainId, ArtifactFingerprint storedFormHash, GrantObserver observer, RillPlan expected) {
		this(key, domainId, storedFormHash, observer, expected, null);
	}

	private RillPlanArtifact(ArtifactKey key, String domainId, ArtifactFingerprint storedFormHash, GrantObserver observer, RillPlan expected,
		@Nullable OwnedBox bounds) {
		if (!isKey(key)) throw new IllegalArgumentException("A rill artifact key is required");
		this.key = key;
		this.domainId = requireDomain(domainId);
		this.storedFormHash = Objects.requireNonNull(storedFormHash);
		this.observer = Objects.requireNonNull(observer);
		this.expected = expected;
		this.maximumLength = expected == null ? MAXIMUM_PAYLOAD_BYTES : payloadBytes(expected);
		this.bounds = bounds;
	}

	/** Bound stepped companions to their member. Standalone reads retain the full signed coordinate range. */
	public static RillPlanArtifact forLandmass(ArtifactKey key, String domainId, ArtifactFingerprint storedFormHash, OwnedBox bounds) {
		return new RillPlanArtifact(key, domainId, storedFormHash, GrantObserver.NONE, null, Objects.requireNonNull(bounds));
	}

	public static RillPlanArtifact forIsland(IslandEntryV3 island) {
		return forLandmass(island.rills(), island.domainId(), island.storedFormHash(),
			new OwnedBox(island.ownedMinX(), island.ownedMinZ(), island.ownedMaxX(), island.ownedMaxZ()));
	}

	public static boolean isKey(ArtifactKey key) {
		return key != null && key.kind() == ArtifactKind.RILLS && key.semanticVersion() == SEMANTIC_VERSION;
	}

	public static ArtifactKey key(ArtifactFingerprint fingerprint) {
		return new ArtifactKey(ArtifactKind.RILLS, SEMANTIC_VERSION, fingerprint);
	}

	public static ArtifactKey key(String domainId, ArtifactFingerprint storedFormHash, RillPlan plan) {
		return key(domainId, storedFormHash, plan, GrantObserver.NONE);
	}

	public static ArtifactKey key(String domainId, ArtifactFingerprint storedFormHash, RillPlan plan, GrantObserver observer) {
		try {
			return key(stream(requireDomain(domainId), storedFormHash, plan, OutputStream.nullOutputStream(), observer));
		} catch (IOException impossible) {
			throw new AssertionError(impossible);
		}
	}

	/** An explicitly authored empty plan also has a reference. */
	public static ArtifactKey write(HydrologyArtifactStore store, String domainId, ArtifactFingerprint storedFormHash, RillPlan plan) throws IOException {
		return write(store, domainId, storedFormHash, plan, GrantObserver.NONE);
	}

	public static ArtifactKey write(HydrologyArtifactStore store, String domainId, ArtifactFingerprint storedFormHash,
		RillPlan plan, GrantObserver observer) throws IOException {
		try {
			if (observer != GrantObserver.NONE) {
				int count = plan.columns().size();
				boolean roles = plan.hasSpecialRoles();
				// Copies of older companions can exceed the new planner's column limit.
				long codec = count <= RillPlan.MAXIMUM_PLANNED_COLUMNS ? actualCodecBytes(count, roles) : actualReadBytes(count, roles);
				int length = payloadBytes(plan);
				long envelope = StoredFormFiles.actualEnvelopeBytes(length, length);
				observer.resize(Math.addExact(envelope, codec));
			}
			// The restored arrays survive readFrom and overlap the next writeTo.
			// Only this outer scope may release the capacity of the store operation.
			ArtifactKey key = key(domainId, storedFormHash, plan);
			store.write(key, plan, new RillPlanArtifact(key, domainId, storedFormHash, GrantObserver.NONE, plan), CompressionCodec.NONE);
			return key;
		} finally {
			observer.resize(0);
		}
	}

	public static RillPlan read(HydrologyArtifactStore store, ArtifactKey key, String domainId, ArtifactFingerprint storedFormHash) throws IOException {
		return read(store, key, domainId, storedFormHash, GrantObserver.NONE);
	}

	public static RillPlan read(HydrologyArtifactStore store, ArtifactKey key, String domainId, ArtifactFingerprint storedFormHash,
		GrantObserver observer) throws IOException {
		return new RillPlanArtifact(key, domainId, storedFormHash, observer).readFrom(store);
	}

	public RillPlan readFrom(HydrologyArtifactStore store) throws IOException {
		return store.readRequired(this.key, this, CompressionCodec.NONE, () -> false);
	}

	public byte[] frame(RillPlan plan, ArtifactLimits limits) throws IOException {
		return this.materialize(plan, Objects.requireNonNull(limits));
	}

	@Override
	public byte[] serialize(RillPlan plan) throws IOException {
		return this.materialize(plan, null);
	}

	@Override
	public void writeTo(RillPlan plan, OutputStream output) throws IOException {
		this.requireBounds(plan);
		this.requireHash(stream(this.domainId, this.storedFormHash, plan, output, this.observer));
	}

	private void requireBounds(RillPlan plan) throws RequiredArtifactException {
		if (this.bounds != null && !plan.stepsWithin(this.bounds.minX(), this.bounds.minZ(), this.bounds.maxX(), this.bounds.maxZ())) {
			throw new RequiredArtifactException("Rill steps are outside the landmass owned box");
		}
	}

	@Override
	public RillPlan deserialize(byte[] payload) throws IOException {
		return this.readFrom(new ByteArrayInputStream(payload), payload.length);
	}

	@Override
	public RillPlan readFrom(InputStream input, int payloadLength) throws IOException {
		if (payloadLength < HEADER_BYTES || payloadLength > this.maximumPayloadBytes()) {
			throw new RequiredArtifactException("Rill artifact length is invalid");
		}
		int capacity = Math.min(payloadLength, PAGE_BYTES);
		long workspace = bytes(capacity);
		this.observer.resize(workspace);
		try {
			var payload = new ArtifactStreams.BoundedInput(input, payloadLength);
			var page = ByteBuffer.allocate(capacity);
			var hash = ArtifactFingerprint.sha256();
			RillPlan plan;
			try {
				readPage(payload, page, HEADER_BYTES, hash);
				int version = this.readHeader(page);
				int count = page.getInt();
				if (count < 0 || count > MAXIMUM_COLUMNS || !validLength(version, count, payloadLength)) {
					throw new RequiredArtifactException("Rill artifact column count is invalid");
				}
				// Equal payload lengths need not imply equal array sizes across versions.
				if (this.expected != null && (version != payloadVersion(this.expected) || count != this.expected.columns().size()
					|| payloadLength != this.maximumLength)) {
					throw new RequiredArtifactException("Rill artifact layout changed during readback");
				}
				if (count != 0) this.observer.resize(Math.addExact(workspace, RillPlan.bytes(count)));
				plan = this.readColumns(payload, page, hash, version, count);
			} catch (RequiredArtifactException invalid) {
				// A corrupt payload must not masquerade as an unsupported future version.
				while (payload.remaining() != 0) readPage(payload, page, Math.min(capacity, payload.remaining()), hash);
				this.requireHash(ArtifactFingerprint.ofBytes(hash.digest()));
				throw invalid;
			}
			this.requireHash(ArtifactFingerprint.ofBytes(hash.digest()));
			return plan;
		} finally {
			this.observer.resize(0);
		}
	}

	static void readPage(InputStream payload, ByteBuffer page, int length, MessageDigest hash) throws IOException {
		if (payload.readNBytes(page.array(), 0, length) != length) throw new EOFException("Artifact serializer payload is truncated");
		hash.update(page.array(), 0, length);
		page.clear().limit(length);
	}

	private int readHeader(ByteBuffer input) throws IOException {
		if (input.getInt() != MAGIC) throw new RequiredArtifactException("Rill artifact magic is invalid");
		int version = input.getInt();
		if (version != DECORATION_PAYLOAD && version != RIVER_COLUMNS && version != PAYLOAD_VERSION && version != STEPS_VERSION) {
			throw new UnsupportedArtifactVersionException("Rill plan", "payload", version, STEPS_VERSION);
		}
		if (!matches(input, this.domainId.getBytes(StandardCharsets.US_ASCII)) || !matches(input, this.storedFormHash.bytes())) {
			throw new RequiredArtifactException("Rill artifact belongs to another domain or stored form");
		}
		return version;
	}

	private static boolean matches(ByteBuffer input, byte[] expected) {
		for (byte value : expected) if (input.get() != value) return false;
		return true;
	}

	private RillPlan readColumns(ArtifactStreams.BoundedInput payload, ByteBuffer input, MessageDigest hash, int version, int count) throws IOException {
		try {
			if (version == STEPS_VERSION) return RillStepCodec.read(payload, input, hash, count, this.bounds);
			boolean hasRoles = version == PAYLOAD_VERSION;
			int width = columnBytes(version);
			int perPage = input.capacity() / width;
			RillPlan plan = RillPlan.readOrdered(count, version != DECORATION_PAYLOAD, index -> {
				if (!input.hasRemaining()) readPage(payload, input, Math.multiplyExact(width, Math.min(perPage, count - index)), hash);
				int x = input.getInt(), z = input.getInt(), bed = input.getInt(), water = input.getInt();
				var role = hasRoles ? switch (input.get()) {
					case 0 -> RillPlan.Role.CREEK;
					case 1 -> RillPlan.Role.PLUNGE;
					case 2 -> RillPlan.Role.TARN_CREEK;
					default -> throw new RequiredArtifactException("Unknown rill column role");
				} : RillPlan.Role.CREEK;
				return new Column(x, z, bed, water, role);
			});
			if (hasRoles && !plan.hasSpecialRoles()) throw new RequiredArtifactException("A plain river-column plan uses payload version 2");
			return plan;
		} catch (IllegalArgumentException invalid) {
			throw new RequiredArtifactException("Rill artifact column is invalid", invalid);
		}
	}

	@Override
	public int maximumPayloadBytes() {
		return this.maximumLength;
	}

	private static int payloadVersion(RillPlan plan) {
		if (plan.columns().size() > MAXIMUM_COLUMNS) throw new IllegalArgumentException("Rill plan has too many columns");
		if (plan.usesSteps()) return STEPS_VERSION;
		if (plan.hasSpecialRoles()) return PAYLOAD_VERSION;
		return plan.isRiverColumnPlan() ? RIVER_COLUMNS : DECORATION_PAYLOAD;
	}

	private static int columnBytes(int version) {
		return version == PAYLOAD_VERSION ? COLUMN_BYTES + 1 : COLUMN_BYTES;
	}

	private static int fixedBytes(int version, int count) {
		return Math.addExact(HEADER_BYTES, Math.multiplyExact(count, columnBytes(version)));
	}

	private static int payloadBytes(RillPlan plan) {
		int version = payloadVersion(plan);
		return version == STEPS_VERSION ? HEADER_BYTES + RillStepCodec.bodyBytes(plan) : fixedBytes(version, plan.columns().size());
	}

	private static boolean validLength(int version, int count, int length) {
		return version == STEPS_VERSION ? RillStepCodec.fits(count, length - HEADER_BYTES) : length == fixedBytes(version, count);
	}

	/** Logical length for the outer NONE envelope. The planner has no column count at composition. */
	public static long aprioriPayloadBytes() {
		return actualPayloadBytes(RillPlan.MAXIMUM_PLANNED_COLUMNS, true);
	}

	/** Exact for fixed-width plans. Even the longest step fits inside the smaller fixed-width record. */
	public static long actualPayloadBytes(int columns, boolean roles) {
		return checkedLength(columns, roles, RillPlan.MAXIMUM_PLANNED_COLUMNS);
	}

	private static int checkedLength(int columns, boolean roles, int limit) {
		if (columns < 0 || columns > limit || (columns == 0 && roles)) {
			throw new IllegalArgumentException("Invalid rill payload counts");
		}
		return fixedBytes(roles ? PAYLOAD_VERSION : RIVER_COLUMNS, columns);
	}

	// Serializer, key, fingerprints, two current Column views, buffer wrappers, input and column reader.
	// The key's digest survives both the readback and its canonical re-encoding.
	private static final long CODEC_FIXED_BYTES = 6 * 64L + 2 * 128L + 2 * 80L + arrayBytes(ArtifactFingerprint.BYTE_LENGTH);

	/**
	 * Increment over the planned result for key, stream, readback and re-encoding. The restored plan
	 * overlaps one page, even after readFrom releases its grant. Excludes the outer ArtifactStreams
	 * buffers, caller-owned input and provider internals. Use the prior at composition.
	 */
	public static long aprioriCodecBytes() {
		return actualCodecBytes(RillPlan.MAXIMUM_PLANNED_COLUMNS, true);
	}

	/** Both counts come from the immutable plan after planning, never from a sampled density. */
	public static long actualCodecBytes(int columns, boolean roles) {
		long length = actualPayloadBytes(columns, roles);
		return streamPeak(length, RillPlan.actualResultBytes(columns));
	}

	/** A previously stored companion can exceed the new-solve survey budget. */
	public static long aprioriReadBytes() {
		return actualReadBytes(MAXIMUM_COLUMNS, true);
	}

	public static long actualReadBytes(int columns, boolean roles) {
		int length = checkedLength(columns, roles, MAXIMUM_COLUMNS);
		return streamPeak(length, RillPlan.retainedBytes(columns));
	}

	/** The gameplay reader holds the outer NONE stream while restoring the plan. */
	public static long actualFramedReadBytes(int columns, boolean roles) {
		int length = checkedLength(columns, roles, MAXIMUM_COLUMNS);
		return Math.addExact(StoredFormFiles.actualEnvelopeBytes(length, length), actualReadBytes(columns, roles));
	}

	private static long streamPeak(long length, long restored) {
		int capacity = Math.toIntExact(Math.min(PAGE_BYTES, length));
		return Math.addExact(CODEC_FIXED_BYTES, Math.addExact(bytes(capacity), restored));
	}

	/** Array APIs only. frame() fills a single final NONE envelope and copies a separate header into it. */
	public static long aprioriMaterializedBytes(boolean framed) {
		return actualMaterializedBytes(MAXIMUM_COLUMNS, true, framed);
	}

	public static long actualMaterializedBytes(int columns, boolean roles, boolean framed) {
		int length = checkedLength(columns, roles, MAXIMUM_COLUMNS);
		int prefix = framed ? ArtifactStreams.HEADER_BYTES : 0;
		long arrays = Math.addExact(bytes(Math.addExact(length, prefix)), framed ? arrayBytes(prefix) : 0);
		return Math.addExact(CODEC_FIXED_BYTES, arrays);
	}

	// The page (or caller's single result array) overlaps two 32-byte identity fields or the digest and its copy.
	private static long bytes(int capacity) {
		return Math.addExact(arrayBytes(capacity), Math.addExact(arrayBytes(DOMAIN_BYTES), arrayBytes(ArtifactFingerprint.BYTE_LENGTH)));
	}

	private static ArtifactFingerprint stream(String domainId, ArtifactFingerprint storedFormHash, RillPlan plan,
		OutputStream output, GrantObserver observer) throws IOException {
		int version = payloadVersion(plan);
		int capacity = Math.min(PAGE_BYTES, fixedBytes(version, plan.columns().size()));
		observer.resize(bytes(capacity));
		try {
			var page = ByteBuffer.allocate(capacity);
			var hash = ArtifactFingerprint.sha256();
			writeHeader(page, version, domainId, storedFormHash, plan.columns().size());
			int index = 0;
			do {
				index = writeColumns(page, version, plan, index);
				hash.update(page.array(), 0, page.position());
				output.write(page.array(), 0, page.position());
				page.clear();
			} while (index < plan.columns().size());
			return ArtifactFingerprint.ofBytes(hash.digest());
		} finally {
			observer.resize(0);
		}
	}

	/** Array-only APIs fill the final result in place, reserving the envelope prefix only for a NONE frame. */
	private byte[] materialize(RillPlan plan, ArtifactLimits limits) throws IOException {
		this.requireBounds(plan);
		int version = payloadVersion(plan);
		int length = payloadBytes(plan);
		int prefix = limits == null ? 0 : ArtifactStreams.HEADER_BYTES;
		if (limits != null && length > limits.maximumUncompressedBytes()) throw new IOException("Hydrology artifact payload exceeds configured limit");
		if (limits != null && length > limits.maximumEncodedBytes()) throw new ArtifactRejectedException("Uncompressed artifact exceeds configured limits");
		int capacity = Math.addExact(prefix, length);
		this.observer.resize(Math.addExact(bytes(capacity), prefix == 0 ? 0 : arrayBytes(prefix)));
		try {
			var result = ByteBuffer.allocate(capacity).position(prefix);
			writeHeader(result, version, this.domainId, this.storedFormHash, plan.columns().size());
			writeColumns(result, version, plan, 0);
			var hash = ArtifactFingerprint.sha256();
			hash.update(result.array(), prefix, length);
			this.requireHash(ArtifactFingerprint.ofBytes(hash.digest()));
			if (prefix != 0) {
				var crc = new CRC32C();
				crc.update(result.array(), prefix, length);
				var header = new ArtifactStreams.Header(this.key, CompressionCodec.NONE, length, length, this.key.fingerprint(), (int) crc.getValue());
				result.put(0, ArtifactStreams.headerBytes(header));
			}
			return result.array();
		} finally {
			this.observer.resize(0);
		}
	}

	private static void writeHeader(ByteBuffer output, int version, String domainId, ArtifactFingerprint storedFormHash, int count) {
		output.putInt(MAGIC).putInt(version).put(domainId.getBytes(StandardCharsets.US_ASCII)).put(storedFormHash.bytes()).putInt(count);
	}

	private static int writeColumns(ByteBuffer output, int version, RillPlan plan, int index) {
		if (version == STEPS_VERSION) return RillStepCodec.write(output, plan, index);
		int end = Math.min(plan.columns().size(), Math.addExact(index, output.remaining() / columnBytes(version)));
		while (index < end) {
			Column column = plan.columns().get(index++);
			output.putInt(column.x()).putInt(column.z()).putInt(column.bedY()).putInt(column.waterY());
			if (version == PAYLOAD_VERSION) output.put(switch (column.role()) {
				case CREEK -> (byte) 0;
				case PLUNGE -> (byte) 1;
				case TARN_CREEK -> (byte) 2;
				case WET_MEADOW, SPRING, DRY_GULLY -> throw new IllegalArgumentException("A headwater role requires rill steps");
			});
		}
		return index;
	}

	private static String requireDomain(String domainId) {
		if (domainId == null || !domainId.matches("[0-9a-f]{32}")) throw new IllegalArgumentException("A canonical rill domain id is required");
		return domainId;
	}

	private void requireHash(ArtifactFingerprint hash) throws RequiredArtifactException {
		if (!this.key.fingerprint().equals(hash)) {
			throw new RequiredArtifactException("Rill artifact payload does not match its reference");
		}
	}
}
