package raccoonman.reterraforged.world.worldgen.hydrology.artifact;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.EOFException;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.lang.reflect.Array;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

/** VECTORS v1 payload. The order and schema of the named arrays belong to the producer's adapter. */
public final class VectorsArtifactSerializer implements ArtifactSerializer<VectorsArtifactSerializer.Vectors> {
	public static final int SEMANTIC_VERSION = 1;
	public static final int MAXIMUM_HEADER_BYTES = 2 * Integer.BYTES + 2 + RasterContainer.DOMAIN_ID_LENGTH + ArtifactFingerprint.BYTE_LENGTH;
	private static final int MAGIC = 0x52544656;
	private static final int MAX_ARRAYS = 256;
	private static final int MIN_ARRAY_HEADER_BYTES = Short.BYTES + 1 + Byte.BYTES + Integer.BYTES;

	public record Header(String domainId, ArtifactFingerprint rasterFingerprint) {
		public Header {
			if (!RasterContainer.validDomainId(domainId) || rasterFingerprint == null) {
				throw new IllegalArgumentException("Invalid vectors identity");
			}
		}
	}

	/** The array is not copied; callers must not modify it while writing or using the vectors. */
	public record NamedArray(String name, Object values) {
		public NamedArray {
			if (!RasterContainer.validName(name)) throw new IllegalArgumentException("Invalid vectors array name: " + name);
			Type.of(values);
		}
	}

	public record Vectors(String domainId, ArtifactFingerprint rasterFingerprint, List<NamedArray> arrays) {
		public Vectors {
			if (!RasterContainer.validDomainId(domainId) || rasterFingerprint == null) {
				throw new IllegalArgumentException("Invalid vectors identity");
			}
			if (arrays == null || arrays.size() > MAX_ARRAYS) throw new IllegalArgumentException("Invalid vectors array count");
			Set<String> names = new HashSet<>();
			for (NamedArray array : arrays) {
				if (array == null || !names.add(array.name())) throw new IllegalArgumentException("Null or duplicate vectors array name");
			}
			arrays = List.copyOf(arrays);
		}
	}

	@Override
	public byte[] serialize(Vectors vectors) throws IOException {
		ByteArrayOutputStream buffer = new ByteArrayOutputStream();
		this.writeTo(vectors, buffer);
		return buffer.toByteArray();
	}

	@Override
	public void writeTo(Vectors vectors, OutputStream stream) throws IOException {
		DataOutputStream output = new DataOutputStream(stream);
		output.writeInt(MAGIC);
		output.writeInt(SEMANTIC_VERSION);
		output.writeUTF(vectors.domainId());
		output.write(vectors.rasterFingerprint().bytes());
		output.writeInt(vectors.arrays().size());
		for (NamedArray array : vectors.arrays()) {
			Type type = Type.of(array.values());
			int length = Array.getLength(array.values());
			long bytes = (long) output.size() + Short.BYTES + array.name().length() + Byte.BYTES + Integer.BYTES + (long) length * type.elementBytes;
			if (bytes > this.maximumPayloadBytes()) {
				throw new IOException("Vectors artifact payload is too large");
			}
			output.writeUTF(array.name());
			output.writeByte(type.id);
			output.writeInt(length);
			type.write(output, array.values());
		}
	}

	@Override
	public Vectors deserialize(byte[] payload) throws IOException {
		return this.readFrom(new ByteArrayInputStream(payload), payload.length);
	}

	@Override
	public Vectors readFrom(InputStream stream, int payloadLength) throws IOException {
		if (payloadLength < 0) throw new ArtifactRejectedException("Vectors artifact payload length is invalid");
		ArtifactStreams.BoundedInput frame = new ArtifactStreams.BoundedInput(stream, payloadLength);
		DataInputStream input = new DataInputStream(frame);
		try {
			Header header = readHeader(input);
			int count = input.readInt();
			if (count < 0 || count > MAX_ARRAYS) throw new ArtifactRejectedException("Invalid vectors array count");
			if (count * MIN_ARRAY_HEADER_BYTES > frame.remaining()) throw new EOFException();
			List<NamedArray> arrays = new ArrayList<>(count);
			Set<String> names = new HashSet<>();
			for (int i = 0; i < count; i++) {
				String name = RasterContainer.readAscii(input, RasterContainer.MAX_NAME_LENGTH);
				if (!RasterContainer.validName(name) || !names.add(name)) {
					throw new ArtifactRejectedException("Invalid or duplicate vectors array name: " + name);
				}
				Type type = Type.fromId(input.readUnsignedByte());
				int length = input.readInt();
				int remainingHeaders = (count - i - 1) * MIN_ARRAY_HEADER_BYTES;
				if (length < 0 || (long) length * type.elementBytes > frame.remaining() - remainingHeaders) {
					throw new ArtifactRejectedException("Invalid vectors array length: " + name);
				}
				arrays.add(new NamedArray(name, type.read(input, length)));
			}
			if (frame.remaining() != 0) {
				if (input.read() == -1) throw new EOFException();
				throw new ArtifactRejectedException("Vectors artifact payload contains trailing data");
			}
			return new Vectors(header.domainId(), header.rasterFingerprint(), arrays);
		} catch (EOFException truncated) {
			throw new ArtifactRejectedException("Vectors artifact payload is truncated", truncated);
		} catch (IllegalArgumentException invalid) {
			throw new ArtifactRejectedException("Vectors artifact payload is invalid: " + invalid.getMessage(), invalid);
		}
	}

	@Override
	public int maximumPayloadBytes() {
		return Integer.MAX_VALUE;
	}

	/** Reads only the identity prefix from an already verified payload. The caller owns the stream. */
	public static Header readHeader(InputStream payload) throws IOException {
		DataInputStream input = new DataInputStream(payload);
		try {
			if (input.readInt() != MAGIC) throw new ArtifactRejectedException("Vectors artifact payload magic is invalid");
			int version = input.readInt();
			if (version != SEMANTIC_VERSION) {
				throw new ArtifactRejectedException("Vectors payload version " + version + " is unsupported (this build reads " + SEMANTIC_VERSION + ")");
			}
			return new Header(RasterContainer.readAscii(input, RasterContainer.DOMAIN_ID_LENGTH), RasterContainer.readFingerprint(input));
		} catch (EOFException truncated) {
			throw new ArtifactRejectedException("Vectors identity is truncated", truncated);
		} catch (IllegalArgumentException invalid) {
			throw new ArtifactRejectedException("Vectors identity is invalid", invalid);
		}
	}

	private enum Type {
		INT(1, Integer.BYTES, int[].class),
		FLOAT(2, Float.BYTES, float[].class),
		DOUBLE(3, Double.BYTES, double[].class),
		SHORT(4, Short.BYTES, short[].class),
		BYTE(5, Byte.BYTES, byte[].class),
		LONG(6, Long.BYTES, long[].class);

		private static final Type[] TYPES = values();
		private final int id;
		private final int elementBytes;
		private final Class<?> arrayClass;

		Type(int id, int elementBytes, Class<?> arrayClass) {
			this.id = id;
			this.elementBytes = elementBytes;
			this.arrayClass = arrayClass;
		}

		static Type of(Object array) {
			for (Type type : TYPES) if (type.arrayClass.isInstance(array)) return type;
			throw new IllegalArgumentException("Unsupported vectors array type");
		}

		static Type fromId(int id) throws ArtifactRejectedException {
			for (Type type : TYPES) if (type.id == id) return type;
			throw new ArtifactRejectedException("Unknown vectors array type: " + id);
		}

		void write(DataOutputStream output, Object values) throws IOException {
			switch (this) {
				case INT -> { for (int value : (int[]) values) output.writeInt(value); }
				case FLOAT -> { for (float value : (float[]) values) output.writeInt(Float.floatToRawIntBits(value)); }
				case DOUBLE -> { for (double value : (double[]) values) output.writeLong(Double.doubleToRawLongBits(value)); }
				case SHORT -> { for (short value : (short[]) values) output.writeShort(value); }
				case BYTE -> output.write((byte[]) values);
				case LONG -> { for (long value : (long[]) values) output.writeLong(value); }
			}
		}

		Object read(DataInputStream input, int length) throws IOException {
			return switch (this) {
				case INT -> {
					int[] values = new int[length];
					for (int i = 0; i < length; i++) values[i] = input.readInt();
					yield values;
				}
				case FLOAT -> {
					float[] values = new float[length];
					for (int i = 0; i < length; i++) values[i] = Float.intBitsToFloat(input.readInt());
					yield values;
				}
				case DOUBLE -> {
					double[] values = new double[length];
					for (int i = 0; i < length; i++) values[i] = Double.longBitsToDouble(input.readLong());
					yield values;
				}
				case SHORT -> {
					short[] values = new short[length];
					for (int i = 0; i < length; i++) values[i] = input.readShort();
					yield values;
				}
				case BYTE -> {
					byte[] values = new byte[length];
					input.readFully(values);
					yield values;
				}
				case LONG -> {
					long[] values = new long[length];
					for (int i = 0; i < length; i++) values[i] = input.readLong();
					yield values;
				}
			};
		}
	}
}
