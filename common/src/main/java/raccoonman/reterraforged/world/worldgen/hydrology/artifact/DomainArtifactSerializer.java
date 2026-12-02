package raccoonman.reterraforged.world.worldgen.hydrology.artifact;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.EOFException;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;

import raccoonman.reterraforged.world.worldgen.hydrology.IslandDomainFingerprint;
import raccoonman.reterraforged.world.worldgen.hydrology.domain.HydrologyBounds;
import raccoonman.reterraforged.world.worldgen.hydrology.domain.HydrologyDomainDescriptor;
import raccoonman.reterraforged.world.worldgen.hydrology.domain.HydrologyDomainId;
import raccoonman.reterraforged.world.worldgen.hydrology.domain.HydrologyDomainIntegrity;

public final class DomainArtifactSerializer implements ArtifactSerializer<HydrologyDomainDescriptor> {
	private static final int MAGIC = 0x444F4D4E;
	private static final int VERSION = 1;
	private static final int MAX_ENTRIES = 16_000_000;
	// Magic, version, 14 metadata ints, three array counts, seed, hash and both UTF lengths.
	private static final int FIXED_BYTES = 19 * Integer.BYTES + 2 * Long.BYTES + 2 * Short.BYTES;
	private static final int MAXIMUM_BYTES = FIXED_BYTES + 3 * (32 + 64) + 3 * MAX_ENTRIES * Long.BYTES;

	@Override
	public byte[] serialize(HydrologyDomainDescriptor descriptor) throws IOException {
		ByteArrayOutputStream buffer = new ByteArrayOutputStream();
		this.writeTo(descriptor, buffer);
		return buffer.toByteArray();
	}

	@Override
	public void writeTo(HydrologyDomainDescriptor descriptor, OutputStream output) throws IOException {
		writeDescriptor(descriptor, new DataOutputStream(output), false, 0);
	}

	/** Writes a nested descriptor with its int length prefix, or returns false if the frame does not fit. */
	public boolean tryWriteLengthPrefixedTo(HydrologyDomainDescriptor descriptor, DataOutputStream output, long maximumFrameBytes) throws IOException {
		return writeDescriptor(descriptor, output, true, maximumFrameBytes);
	}

	private static boolean writeDescriptor(HydrologyDomainDescriptor descriptor, DataOutputStream output, boolean framed, long maximumFrameBytes) throws IOException {
		long[] mask = descriptor.coarseLandMask();
		long[] coastline = descriptor.coastline();
		long[] outlets = descriptor.outletBoundary();
		String preset = descriptor.presetFingerprint().value();
		long hash = HydrologyDomainIntegrity.hash(descriptor.seed(), preset, descriptor.algorithmVersion(), descriptor.canonicalAnchorX(),
			descriptor.canonicalAnchorZ(), descriptor.landBounds(), descriptor.samplingBounds(), descriptor.coarseSpacing(),
			descriptor.refinementSpacing(), descriptor.oceanGuardCells(), mask, coastline, outlets);
		if (hash != descriptor.contentHash()) throw new IOException("Cannot persist a domain with an invalid content hash");
		if (mask.length > MAX_ENTRIES || coastline.length > MAX_ENTRIES || outlets.length > MAX_ENTRIES) {
			throw new IOException("Domain artifact array is too large");
		}
		String id = descriptor.id().value();
		if (framed) {
			int length = FIXED_BYTES + utfBytes(id) + utfBytes(preset) + Long.BYTES * (mask.length + coastline.length + outlets.length);
			if ((long) Integer.BYTES + length > maximumFrameBytes) return false;
			output.writeInt(length);
		}
		output.writeInt(MAGIC);
		output.writeInt(VERSION);
		output.writeUTF(id);
		output.writeLong(descriptor.seed());
		output.writeUTF(preset);
		output.writeInt(descriptor.algorithmVersion());
		output.writeInt(descriptor.canonicalAnchorX());
		output.writeInt(descriptor.canonicalAnchorZ());
		writeBounds(output, descriptor.landBounds());
		writeBounds(output, descriptor.samplingBounds());
		output.writeInt(descriptor.coarseSpacing());
		output.writeInt(descriptor.refinementSpacing());
		output.writeInt(descriptor.oceanGuardCells());
		writeLongArray(output, mask);
		writeLongArray(output, coastline);
		writeLongArray(output, outlets);
		output.writeLong(descriptor.contentHash());
		return true;
	}

	@Override
	public HydrologyDomainDescriptor deserialize(byte[] payload) throws IOException {
		return this.readFrom(new ByteArrayInputStream(payload), payload.length);
	}

	@Override
	public HydrologyDomainDescriptor readFrom(InputStream input, int payloadLength) throws IOException {
		return readDescriptor(input, payloadLength, MAX_ENTRIES, null);
	}

	/** Reads a nested descriptor under the enclosing format's table bound and version reporting. */
	public HydrologyDomainDescriptor readFramedFrom(InputStream input, int payloadLength, int maximumEntries, String format) throws IOException {
		return readDescriptor(input, payloadLength, Math.min(MAX_ENTRIES, maximumEntries), format);
	}

	@Override
	public int maximumPayloadBytes() {
		return MAXIMUM_BYTES;
	}

	private static HydrologyDomainDescriptor readDescriptor(InputStream stream, int payloadLength, int maximumEntries, String format) throws IOException {
		if (payloadLength < 0) throw new ArtifactRejectedException("Domain artifact payload length is invalid");
		ArtifactStreams.BoundedInput frame = new ArtifactStreams.BoundedInput(stream, payloadLength);
		DataInputStream input = new DataInputStream(frame);
		try {
			int magic = input.readInt();
			int version = magic == MAGIC || format != null ? input.readInt() : -1;
			if (magic != MAGIC || version != VERSION) {
				if (magic == MAGIC && format != null) throw new UnsupportedArtifactVersionException(format, "format", version, VERSION);
				throw new ArtifactRejectedException("Domain artifact payload version is unsupported");
			}
			HydrologyDomainDescriptor descriptor = new HydrologyDomainDescriptor(
				new HydrologyDomainId(input.readUTF()), input.readLong(), new IslandDomainFingerprint(input.readUTF()), input.readInt(),
				input.readInt(), input.readInt(), readBounds(input), readBounds(input), input.readInt(), input.readInt(), input.readInt(),
				readLongArray(input, frame, maximumEntries, format, 2), readLongArray(input, frame, maximumEntries, format, 1),
				readLongArray(input, frame, maximumEntries, format, 0), input.readLong()
			);
			if (frame.remaining() != 0) {
				if (input.read() == -1) throw new EOFException();
				if (format != null) throw new IOException(format + " contains trailing data");
				throw new ArtifactRejectedException("Domain artifact payload contains trailing data");
			}
			if (!HydrologyDomainIntegrity.valid(descriptor)) throw new ArtifactRejectedException("Domain artifact content hash does not match");
			return descriptor;
		} catch (EOFException exception) {
			if (format != null) throw exception;
			throw new ArtifactRejectedException("Domain artifact payload is truncated", exception);
		} catch (IllegalArgumentException exception) {
			throw new ArtifactRejectedException("Domain artifact payload is invalid", exception);
		}
	}

	/** Byte count of the Java modified UTF-8 representation, excluding its two-byte prefix. */
	private static int utfBytes(String value) {
		int bytes = 0;
		for (int i = 0; i < value.length(); i++) {
			char character = value.charAt(i);
			bytes += character >= 1 && character <= 0x7F ? 1 : character <= 0x7FF ? 2 : 3;
		}
		return bytes;
	}

	private static void writeBounds(DataOutputStream output, HydrologyBounds bounds) throws IOException {
		output.writeInt(bounds.minX());
		output.writeInt(bounds.minZ());
		output.writeInt(bounds.maxX());
		output.writeInt(bounds.maxZ());
	}

	private static HydrologyBounds readBounds(DataInputStream input) throws IOException {
		return new HydrologyBounds(input.readInt(), input.readInt(), input.readInt(), input.readInt());
	}

	private static void writeLongArray(DataOutputStream output, long[] values) throws IOException {
		output.writeInt(values.length);
		for (long value : values) output.writeLong(value);
	}

	private static long[] readLongArray(DataInputStream input, ArtifactStreams.BoundedInput frame, int maximumEntries, String format,
		int remainingArrays) throws IOException {
		int length = input.readInt();
		boolean invalidCount = length < 0 || length > maximumEntries;
		boolean truncated = (long) length * Long.BYTES + Long.BYTES + (long) remainingArrays * Integer.BYTES > frame.remaining();
		if (format != null && (invalidCount || truncated)) throw new IOException(format + " array exceeds its payload");
		if (invalidCount) throw new ArtifactRejectedException("Domain artifact array length is invalid");
		if (truncated) throw new EOFException();
		long[] values = new long[length];
		for (int i = 0; i < length; i++) values[i] = input.readLong();
		return values;
	}
}
