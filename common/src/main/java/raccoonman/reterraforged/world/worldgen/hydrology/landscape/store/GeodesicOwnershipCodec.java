package raccoonman.reterraforged.world.worldgen.hydrology.landscape.store;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.EOFException;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.io.UncheckedIOException;
import java.nio.ByteBuffer;
import java.util.ArrayList;
import java.util.Objects;
import java.util.concurrent.CancellationException;
import java.util.function.IntToLongFunction;

import org.jetbrains.annotations.Nullable;

import raccoonman.reterraforged.world.worldgen.hydrology.IslandDomainFingerprint;
import raccoonman.reterraforged.world.worldgen.hydrology.artifact.ArtifactFingerprint;
import raccoonman.reterraforged.world.worldgen.hydrology.artifact.ArtifactKey;
import raccoonman.reterraforged.world.worldgen.hydrology.artifact.ArtifactKind;
import raccoonman.reterraforged.world.worldgen.hydrology.artifact.ArtifactSerializer;
import raccoonman.reterraforged.world.worldgen.hydrology.artifact.ArtifactStreams;
import raccoonman.reterraforged.world.worldgen.hydrology.artifact.DomainArtifactSerializer;
import raccoonman.reterraforged.world.worldgen.hydrology.artifact.HydrologyArtifactStore;
import raccoonman.reterraforged.world.worldgen.hydrology.artifact.UnsupportedArtifactVersionException;
import raccoonman.reterraforged.world.worldgen.hydrology.domain.CanonicalLandmassResolver;
import raccoonman.reterraforged.world.worldgen.hydrology.domain.CoarseLandObservations;
import raccoonman.reterraforged.world.worldgen.hydrology.domain.GeodesicLandRegion;
import raccoonman.reterraforged.world.worldgen.hydrology.domain.GeodesicOwnership;
import raccoonman.reterraforged.world.worldgen.hydrology.domain.HydrologyBounds;
import raccoonman.reterraforged.world.worldgen.hydrology.domain.HydrologyDomainDescriptor;
import raccoonman.reterraforged.world.worldgen.hydrology.domain.LandmassKind;

/** Full, sampler-free geodesic certificates; DOMAIN semantic version 6 is separate from legacy domain artifacts. */
public final class GeodesicOwnershipCodec implements ArtifactSerializer<GeodesicOwnership> {
	public static final int SEMANTIC_VERSION = GeodesicOwnership.RULE_VERSION;
	public static final int MAXIMUM_BYTES = 512 * 1024 * 1024;
	private static final int MAGIC = 0x47454F46;
	/** Form 1 lists every node with its source and distance. This build reads it and writes form 2, the runs of the nodes. */
	private static final int NODE_ROWS_VERSION = 1, VERSION = 2;
	private static final int SOURCE_BYTES = Long.BYTES + Integer.BYTES;
	/** A run is three numbers of at least one byte: its steps in x and z from the start of the run before, and its nodes. */
	private static final int LEAST_RUN_BYTES = 3;
	/** The counts that size a read end before this offset of the payload. */
	private static final int PREFIX_BYTES = 512;
	private static final int MAX_NODES = CanonicalLandmassResolver.Limits.PRODUCTION.maxFineRegionNodes();
	private static final int MAX_OBSERVATION_SIDE = Math.ceilDiv(CanonicalLandmassResolver.Limits.PRODUCTION.maxExtentBlocks() + 1536, 256) + 3;
	private static final DomainArtifactSerializer DESCRIPTORS = new DomainArtifactSerializer();
	private final long seed;
	private final IslandDomainFingerprint preset;
	private final @Nullable ArtifactKey expected;

	public GeodesicOwnershipCodec(long seed, IslandDomainFingerprint preset) {
		this(null, seed, preset);
	}

	public GeodesicOwnershipCodec(@Nullable ArtifactKey expected, long seed, IslandDomainFingerprint preset) {
		this.seed = seed;
		this.preset = Objects.requireNonNull(preset);
		this.expected = expected;
		if (expected != null && (expected.kind() != ArtifactKind.DOMAIN || expected.semanticVersion() != SEMANTIC_VERSION)) {
			throw new IllegalArgumentException("Not a current geodesic geometry key");
		}
	}

	@Override
	public byte[] serialize(GeodesicOwnership ownership) throws IOException {
		ByteArrayOutputStream bytes = new ByteArrayOutputStream();
		this.writeTo(ownership, bytes);
		return bytes.toByteArray();
	}

	@Override
	public void writeTo(GeodesicOwnership ownership, OutputStream stream) throws IOException {
		check();
		this.requireBinding(ownership);
		var region = ownership.region();
		var observations = ownership.coarseObservations();
		long tableBytes = regionTableBytes(region);
		DataOutputStream out = new DataOutputStream(stream);
		out.writeInt(MAGIC); out.writeInt(VERSION); out.writeInt(SEMANTIC_VERSION);
		out.writeLong(this.seed); out.writeUTF(this.preset.value()); out.write(ownership.key().fingerprint().bytes());
		writeBounds(out, region.bounds());
		out.writeInt(region.nodeCount()); out.writeInt(region.coarseSourceCount()); out.writeInt(ownership.ownerCount());
		out.writeInt(ownership.isolatedOwner() == null ? -1 : 0);
		out.writeInt(observations.minX()); out.writeInt(observations.minZ()); out.writeInt(observations.width()); out.writeInt(observations.height());
		out.writeInt(observations.wordCount());
		out.writeInt(region.runCount());
		if (out.size() + 8L * observations.wordCount() + tableBytes > MAXIMUM_BYTES) {
			throw new IOException("Geodesic geometry exceeds its format bound");
		}
		for (int i = 0; i < observations.wordCount(); i++) out.writeLong(observations.word(i));
		for (var owner : ownership.owners()) {
			check();
			if (!DESCRIPTORS.tryWriteLengthPrefixedTo(owner, out, MAXIMUM_BYTES - tableBytes - out.size())) {
				throw new IOException("Geodesic geometry exceeds its format bound");
			}
		}
		for (int i = 0; i < region.coarseSourceCount(); i++) {
			if ((i & 1023) == 0) check();
			out.writeLong(region.coarseSource(i)); out.writeInt(ownership.sourceOwnerOrdinal(i));
		}
		long previous = 0;
		for (int run = 0; run < region.runCount(); run++) {
			if ((run & 1023) == 0) check();
			long start = region.runStart(run);
			writeVarInt(out, stepX(previous, start)); writeVarInt(out, stepZ(previous, start)); writeVarInt(out, region.runNodes(run));
			previous = start;
		}
	}

	@Override
	public GeodesicOwnership deserialize(byte[] payload) throws IOException {
		return this.readFrom(new ByteArrayInputStream(payload), payload.length);
	}

	@Override
	public GeodesicOwnership readFrom(InputStream stream, int payloadLength) throws IOException {
		check();
		if (payloadLength < 0 || payloadLength > MAXIMUM_BYTES) throw new IOException("Geodesic geometry exceeds its format bound");
		ArtifactStreams.BoundedInput frame = new ArtifactStreams.BoundedInput(stream, payloadLength);
		DataInputStream input = new DataInputStream(frame);
		try {
			if (input.readInt() != MAGIC) throw new ProtectedGeometryException("Not geodesic ownership geometry");
			boolean rows = readForm(input);
			requireVersion(input.readInt(), SEMANTIC_VERSION, "rule");
			long seed = input.readLong();
			IslandDomainFingerprint preset = new IslandDomainFingerprint(input.readUTF());
			if (seed != this.seed || !preset.equals(this.preset)) throw new ProtectedGeometryException("Geodesic geometry belongs to another terrain world");
			ArtifactKey declared = new ArtifactKey(ArtifactKind.DOMAIN, SEMANTIC_VERSION, fingerprint(input));
			if (this.expected != null && !declared.equals(this.expected)) throw new ProtectedGeometryException("Geodesic geometry key does not match the request");
			HydrologyBounds bounds = readBounds(input);
			int nodes = input.readInt(), sources = input.readInt(), ownerCount = input.readInt(), isolated = input.readInt();
			int minX = input.readInt(), minZ = input.readInt(), width = input.readInt(), height = input.readInt(), words = input.readInt();
			int runs = rows ? nodes : input.readInt();
			long tableBytes = leastRegionTableBytes(rows, sources, nodes, runs);
			if (nodes < 1 || nodes > MAX_NODES || runs < 1 || runs > nodes || sources < 0 || sources > nodes
				|| ownerCount < 0 || ownerCount > Math.max(1, sources) || isolated < -1 || isolated > 0 || isolated == 0 && (sources != 0 || ownerCount != 1)
				|| width < 1 || height < 1 || width > MAX_OBSERVATION_SIDE || height > MAX_OBSERVATION_SIDE
				|| words != Math.ceilDiv((long) width * height, Long.SIZE)
				|| 8L * words + Integer.BYTES * (long) ownerCount + tableBytes > frame.remaining()) {
				throw new IOException("Geodesic geometry counts exceed their payload or fixed bounds");
			}
			CoarseLandObservations observations = CoarseLandObservations.restore(minX, minZ, width, height, i -> readLong(input), ignored -> { });
			var owners = new ArrayList<HydrologyDomainDescriptor>(ownerCount);
			for (int i = 0; i < ownerCount; i++) {
				check();
				int length = input.readInt();
				if (length < 1 || length > MAXIMUM_BYTES || length > frame.remaining() - tableBytes - Integer.BYTES * (long) (ownerCount - i - 1)) {
					throw new IOException("Geodesic owner descriptor length is invalid");
				}
				owners.add(readDescriptor(input, length));
			}
			int[] sourceOwners = new int[sources];
			IntToLongFunction sourceAt = i -> { long source = readLong(input); sourceOwners[i] = readInt(input); return source; };
			GeodesicLandRegion region;
			if (rows) {
				NodeTable table = new NodeTable(input, nodes);
				region = GeodesicLandRegion.restore(nodes, sources, i -> { if ((i & 1023) == 0) check(); return table.readLong(); }, sourceAt,
					i -> table.readInt(), i -> table.readInt(), ignored -> { });
			} else {
				RunTable table = new RunTable(input);
				region = GeodesicLandRegion.restoreMask(nodes, sources, runs, sourceAt,
					i -> { if ((i & 1023) == 0) check(); return table.readStart(); }, i -> table.readNodes());
			}
			if (!bounds.equals(region.bounds())) throw new IOException("Geodesic bounds or trailing data is invalid");
			if (frame.remaining() != 0) {
				if (input.read() == -1) throw new EOFException();
				throw new IOException("Geodesic bounds or trailing data is invalid");
			}
			GeodesicOwnership restored = GeodesicOwnership.restore(seed, preset, region, owners, i -> sourceOwners[i],
				isolated < 0 ? null : owners.get(isolated), observations, ignored -> { });
			this.requireBinding(restored);
			if (!declared.equals(restored.key())) throw new IOException("Geodesic full-content key does not match");
			return restored;
		} catch (UncheckedIOException failure) {
			throw failure.getCause();
		} catch (EOFException truncated) {
			throw new IOException("Geodesic geometry is truncated", truncated);
		} catch (IllegalArgumentException invalid) {
			throw new IOException("Geodesic geometry failed full validation: " + invalid.getMessage(), invalid);
		}
	}

	@Override
	public int maximumPayloadBytes() {
		return MAXIMUM_BYTES;
	}

	/** Verifies the envelope that a store holds under this codec's key, and returns the heap in bytes that reading it in full takes. */
	public long requiredReadHeapBytes(HydrologyArtifactStore artifacts) throws IOException {
		var prefix = new ByteArrayOutputStream(PREFIX_BYTES) {
			@Override public synchronized void write(byte[] bytes, int offset, int length) {
				super.write(bytes, offset, Math.min(length, PREFIX_BYTES - this.size()));
			}
		};
		var envelope = artifacts.verifyRequired(Objects.requireNonNull(this.expected), prefix);
		return this.requiredReadHeapBytes(envelope, prefix.toByteArray());
	}

	/** Envelope/prefix-only admission before typed restore allocates the geometry and its workspaces. */
	public long requiredReadHeapBytes(ArtifactStreams.Header envelope, byte[] prefix) throws IOException {
		long raw = envelope.uncompressedLength(), encoded = ArtifactStreams.HEADER_BYTES + (long) envelope.encodedLength();
		if (raw < 0 || raw > MAXIMUM_BYTES) throw new IOException("Geodesic raw size exceeds its format bound");
		ArtifactStreams.BoundedInput frame = new ArtifactStreams.BoundedInput(new ByteArrayInputStream(prefix), prefix.length);
		DataInputStream input = new DataInputStream(frame);
		try {
			if (input.readInt() != MAGIC) throw new ProtectedGeometryException("Not geodesic ownership geometry");
			boolean rows = readForm(input);
			requireVersion(input.readInt(), SEMANTIC_VERSION, "rule");
			if (input.readLong() != this.seed || !input.readUTF().equals(this.preset.value())) throw new ProtectedGeometryException("Geodesic prefix belongs to another terrain world");
			ArtifactKey declared = new ArtifactKey(ArtifactKind.DOMAIN, SEMANTIC_VERSION, fingerprint(input));
			if (!declared.equals(envelope.key()) || this.expected != null && !this.expected.equals(declared)) throw new ProtectedGeometryException("Geodesic prefix has another key");
			readBounds(input);
			int nodes = input.readInt(), sources = input.readInt(), owners = input.readInt(), isolated = input.readInt();
			input.readInt(); input.readInt();
			int width = input.readInt(), height = input.readInt(), words = input.readInt(), runs = rows ? nodes : input.readInt();
			// The part of the run table above its least size counts as descriptors, which are charged fourfold.
			long descriptors = raw - (prefix.length - frame.remaining()) - 8L * words - leastRegionTableBytes(rows, sources, nodes, runs) - 4L * owners;
			if (nodes < 1 || nodes > MAX_NODES || runs < 1 || runs > nodes || sources < 0 || sources > nodes || owners < 0 || owners > Math.max(1, sources)
				|| isolated < -1 || isolated > 0 || isolated == 0 && (sources != 0 || owners != 1)
				|| width < 1 || height < 1 || width > MAX_OBSERVATION_SIDE || height > MAX_OBSERVATION_SIDE
				|| words != Math.ceilDiv((long) width * height, Long.SIZE) || descriptors < 0) throw new IOException("Invalid geodesic prefix counts");
			long region = (rows ? 21L * nodes + 8L * sources : GeodesicLandRegion.restoreMaskBytes(nodes, sources, runs)) + 4L * sources;
			// Primitive restore/closure workspaces, descriptor copies and object overhead, and source-free D7 nearest lookup.
			long restore = Math.max(region, 16L * nodes + 16L * sources)
				+ 4L * descriptors + 1024L * owners + 16L * words + (sources == 0 ? 8L << 20 : 0L) + (128L << 10);
			return Math.max(3L * encoded + raw, encoded + raw + restore) + (8L << 20);
		} catch (IllegalArgumentException invalid) {
			throw new IOException("Invalid geodesic memory prefix", invalid);
		}
	}

	private void requireBinding(GeodesicOwnership value) throws IOException {
		if (value.seed() != this.seed || !value.presetFingerprint().equals(this.preset) || value.key().kind() != ArtifactKind.DOMAIN
			|| value.key().semanticVersion() != SEMANTIC_VERSION || this.expected != null && !this.expected.equals(value.key())) {
			throw new IOException("Geodesic ownership has another world, rule or content key");
		}
	}

	static HydrologyDomainDescriptor readDescriptor(byte[] payload) throws IOException {
		return readDescriptor(new ByteArrayInputStream(payload), payload.length);
	}

	private static HydrologyDomainDescriptor readDescriptor(InputStream input, int length) throws IOException {
		HydrologyDomainDescriptor descriptor = DESCRIPTORS.readFramedFrom(input, length, MAX_NODES, "Geodesic owner descriptor");
		int version = descriptor.algorithmVersion();
		if (version != LandmassKind.COARSE.identityVersion() && version != LandmassKind.FINE_ONLY.identityVersion()) {
			throw new UnsupportedArtifactVersionException("Geodesic owner descriptor", "identity", version,
				Math.max(LandmassKind.COARSE.identityVersion(), LandmassKind.FINE_ONLY.identityVersion()));
		}
		return descriptor;
	}

	/** Whether the payload lists its nodes in rows. */
	private static boolean readForm(DataInputStream input) throws IOException {
		int version = input.readInt();
		if (version == NODE_ROWS_VERSION) return true;
		requireVersion(version, VERSION, "format");
		return false;
	}

	/** What {@link #writeTo} writes of a region behind the owners, exactly. */
	static long regionTableBytes(GeodesicLandRegion region) {
		long bytes = (long) SOURCE_BYTES * region.coarseSourceCount(), previous = 0;
		for (int run = 0; run < region.runCount(); run++) {
			long start = region.runStart(run);
			bytes += varIntBytes(stepX(previous, start)) + varIntBytes(stepZ(previous, start)) + varIntBytes(region.runNodes(run));
			previous = start;
		}
		return bytes;
	}

	private static long leastRegionTableBytes(boolean rows, int sources, int nodes, int runs) {
		return (long) SOURCE_BYTES * sources + (rows ? (long) NodeTable.ROW_BYTES * nodes : (long) LEAST_RUN_BYTES * runs);
	}

	private static int stepX(long previous, long start) { return HydrologyDomainDescriptor.unpackX(start) - HydrologyDomainDescriptor.unpackX(previous); }

	/** z starts over in every row, so its step has a sign. */
	private static int stepZ(long previous, long start) {
		return foldSign(HydrologyDomainDescriptor.unpackZ(start) - HydrologyDomainDescriptor.unpackZ(previous));
	}

	/** Moves the sign into the lowest bit, so that a small number of either sign takes few bytes. */
	static int foldSign(int value) { return value << 1 ^ value >> 31; }
	static int unfoldSign(int folded) { return folded >>> 1 ^ -(folded & 1); }

	private static int varIntBytes(int value) { return (38 - Integer.numberOfLeadingZeros(value | 1)) / 7; }

	/** Seven bits a byte, the lowest first. The top bit says that another byte follows. */
	static void writeVarInt(DataOutputStream out, int value) throws IOException {
		for (; (value & ~0x7F) != 0; value >>>= 7) out.writeByte(value & 0x7F | 0x80);
		out.writeByte(value);
	}

	/** @throws IllegalArgumentException when the number is longer than any that {@link #writeVarInt} writes */
	static int readVarInt(DataInputStream input) throws IOException {
		int value = 0;
		for (int shift = 0; shift < Integer.SIZE; shift += 7) {
			int part = input.readUnsignedByte();
			value |= (part & 0x7F) << shift;
			if (part < 0x80) return value;
		}
		throw new IllegalArgumentException("a number of the run table does not end");
	}

	/** Reads what {@link #writeVarInt} wrote for the runs. The region refuses what is no run of it. */
	private static final class RunTable {
		private final DataInputStream input;
		private int x, z;

		RunTable(DataInputStream input) { this.input = input; }

		long readStart() {
			this.x += this.read();
			this.z += unfoldSign(this.read());
			return HydrologyDomainDescriptor.pack(this.x, this.z);
		}

		int readNodes() { return this.read(); }

		private int read() {
			try { return readVarInt(this.input); } catch (IOException failure) { throw new UncheckedIOException(failure); }
		}
	}

	/**
	 * Reads the node rows, which are nearly all of the payload, in blocks. A block only takes what the stream has at hand, so a
	 * bad row in front of a damaged part of the stream is still the first failure.
	 */
	private static final class NodeTable {
		private static final int ROW_BYTES = Long.BYTES + 2 * Integer.BYTES;
		private static final int BLOCK_BYTES = 8 << 10;
		private final DataInputStream input;
		private final ByteBuffer block;
		private long unread;

		NodeTable(DataInputStream input, int rows) {
			this.input = input;
			this.unread = (long) ROW_BYTES * rows;
			this.block = ByteBuffer.allocate((int) Math.min(BLOCK_BYTES, this.unread)).limit(0);
		}

		long readLong() {
			this.require(Long.BYTES);
			return this.block.getLong();
		}

		int readInt() {
			this.require(Integer.BYTES);
			return this.block.getInt();
		}

		private void require(int bytes) {
			if (this.block.remaining() >= bytes) return;
			this.block.compact();
			try {
				while (this.block.position() < bytes) {
					int count = this.input.read(this.block.array(), this.block.position(), (int) Math.min(this.block.remaining(), this.unread));
					if (count < 0) throw new EOFException();
					this.block.position(this.block.position() + count);
					this.unread -= count;
				}
			} catch (IOException failure) {
				throw new UncheckedIOException(failure);
			}
			this.block.flip();
		}
	}

	/** A foreign binding or unknown payload must never be treated as an interrupted current-world write. */
	public static final class ProtectedGeometryException extends IOException {
		ProtectedGeometryException(String message) { super(message); }
	}

	static void requireVersion(int found, int current, String layer) throws IOException {
		if (found != current) throw new UnsupportedArtifactVersionException("Geodesic ownership", layer, found, current);
	}

	static ArtifactFingerprint fingerprint(DataInputStream input) throws IOException {
		byte[] value = new byte[ArtifactFingerprint.BYTE_LENGTH]; input.readFully(value); return ArtifactFingerprint.ofBytes(value);
	}
	static void writeBounds(DataOutputStream out, HydrologyBounds bounds) throws IOException {
		out.writeInt(bounds.minX()); out.writeInt(bounds.minZ()); out.writeInt(bounds.maxX()); out.writeInt(bounds.maxZ());
	}
	static HydrologyBounds readBounds(DataInputStream input) throws IOException {
		return new HydrologyBounds(input.readInt(), input.readInt(), input.readInt(), input.readInt());
	}
	static void check() { if (Thread.currentThread().isInterrupted()) throw new CancellationException("Geodesic ownership I/O interrupted"); }
	private static long readLong(DataInputStream input) {
		try { return input.readLong(); } catch (IOException failure) { throw new UncheckedIOException(failure); }
	}
	private static int readInt(DataInputStream input) {
		try { return input.readInt(); } catch (IOException failure) { throw new UncheckedIOException(failure); }
	}
}
