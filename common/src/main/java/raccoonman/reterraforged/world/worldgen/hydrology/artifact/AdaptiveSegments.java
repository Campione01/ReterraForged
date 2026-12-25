package raccoonman.reterraforged.world.worldgen.hydrology.artifact;

import java.io.BufferedOutputStream;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.util.Arrays;
import java.util.Objects;
import java.util.zip.DataFormatException;
import java.util.zip.Deflater;
import java.util.zip.Inflater;

import raccoonman.reterraforged.world.worldgen.hydrology.artifact.VectorsArtifactSerializer.Type;
import raccoonman.reterraforged.world.worldgen.hydrology.artifact.VectorsArtifactSerializer.Vectors;
import raccoonman.reterraforged.world.worldgen.hydrology.scheduler.HydrologyParallelism;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.AdaptiveFacts;

/**
 * Stored-form producer 21. The ordinary vector arrays are followed, when present, by a logical
 * byte count and consecutive independent zlib arrays. The logical stream is exactly the one
 * consumed by ContentHash. Neither the page boundaries nor the compressed bytes enter that hash.
 */
public final class AdaptiveSegments implements ArtifactSerializer<AdaptiveSegments.Value> {
	static final AdaptiveSegments CURRENT = new AdaptiveSegments(true);
	static final AdaptiveSegments HISTORICAL = new AdaptiveSegments(false);
	static final String SIZE = "adaptiveSizeV1";
	static final String PART = "adaptivePart";
	static final int PAGE = 16 << 20;
	// A level-one zlib stream can expand incompressible input slightly.
	static final int MAX_ENCODED = PAGE + (64 << 10);
	private static final VectorsArtifactSerializer ARRAYS = new VectorsArtifactSerializer();
	private final boolean segmented;

	record Value(Vectors vectors, AdaptiveFacts facts) {}

	// A checking codec belongs to one publication. Ordinary readers still reconstruct independent facts.
	private final AdaptiveFacts expected;
	private final StoredFormFiles.GrantObserver grant;
	private final HydrologyParallelism workers;
	private long arrays;
	private int largest;
	private boolean different;

	private AdaptiveSegments(boolean segmented) { this(segmented, null, StoredFormFiles.GrantObserver.NONE, HydrologyParallelism.direct()); }
	private AdaptiveSegments(boolean segmented, AdaptiveFacts expected, StoredFormFiles.GrantObserver grant, HydrologyParallelism workers) {
		this.grant = grant;
		this.workers = workers;
		this.segmented = segmented;
		this.expected = expected;
	}

	/** The same reader as CURRENT with workers for the pages. */
	static AdaptiveSegments reading(HydrologyParallelism workers) {
		return workers.workers() == 1 ? CURRENT : new AdaptiveSegments(true, null, StoredFormFiles.GrantObserver.NONE, workers);
	}

	static AdaptiveSegments checking(AdaptiveFacts expected, StoredFormFiles.GrantObserver grant) {
		return checking(expected, grant, HydrologyParallelism.direct());
	}

	static AdaptiveSegments checking(AdaptiveFacts expected, StoredFormFiles.GrantObserver grant, HydrologyParallelism workers) {
		return new AdaptiveSegments(true, Objects.requireNonNull(expected), grant, workers);
	}

	long bytes() { return this.arrays; }
	int largestArray() { return this.largest; }
	boolean different() { return this.different; }

	/** One reusable page pair and the streaming buffer, independent of the final number of segments. */
	public static long aprioriPageBytes(boolean reading) {
		return pageBytes(PAGE, reading);
	}

	/** Supply AdaptiveFacts.encodedBytes() at composition. The empty extension allocates no pages. */
	public static long actualPageBytes(long logicalBytes, boolean reading) {
		if (logicalBytes < 0 || logicalBytes > Integer.MAX_VALUE) throw new IllegalArgumentException("Invalid adaptive byte count");
		return logicalBytes == 0 ? 0 : pageBytes(logicalBytes, reading);
	}

	static long pageBytes(long total, boolean reading) {
		long span = Math.min(total, PAGE);
		long plain = StoredFormFiles.arrayBytes(Math.addExact(span, reading ? 1 : 0));
		long encoded = StoredFormFiles.arrayBytes(Math.addExact(span, MAX_ENCODED - PAGE));
		return Math.addExact(Math.addExact(plain, encoded), StoredFormFiles.arrayBytes(64 << 10));
	}

	private void reserveArray(Type type, int length) {
		if (this.expected == null) return;
		int width = switch (type) {
			case BYTE -> 1;
			case SHORT -> 2;
			case FLOAT, INT -> 4;
			case DOUBLE, LONG -> 8;
		};
		int payload = Math.multiplyExact(length, width);
		this.largest = Math.max(this.largest, payload);
		this.arrays += StoredFormFiles.arrayBytes(payload);
		grant.resize(this.arrays);
	}

	private static int pages(long size) throws ArtifactRejectedException {
		if (size <= 0 || size > Integer.MAX_VALUE) throw new ArtifactRejectedException("Invalid adaptive byte count");
		return (int) Math.ceilDiv(size, PAGE);
	}

	@Override public byte[] serialize(Value value) throws IOException {
		var output = new ByteArrayOutputStream();
		writeTo(value, output);
		return output.toByteArray();
	}

	@Override public Value deserialize(byte[] bytes) throws IOException {
		return readFrom(new ByteArrayInputStream(bytes), bytes.length);
	}

	@Override public void writeTo(Value value, OutputStream stream) throws IOException {
		if (this.different) throw new ArtifactRejectedException("Stored fluvial form content hash does not match");
		var output = new DataOutputStream(stream);
		var facts = value.facts();
		if (facts.isEmpty()) {
			ARRAYS.writeArrays(value.vectors(), output, 0);
			return;
		}
		long size = facts.encodedBytes();
		ARRAYS.writeArrays(value.vectors(), output, 1 + pages(size));
		output.writeUTF(SIZE);
		output.writeByte(Type.LONG.id);
		output.writeInt(1);
		output.writeLong(size);
		grant.resize(bytes() + pageBytes(size, false));
		boolean ahead = PagesAhead.worthwhile(facts, size, this.workers);
		try (var chunks = ahead ? null : new PageWriter(output, size)) {
			if (ahead) {
				PagesAhead.write(facts, size, output, this.workers);
				return;
			}
			var buffer = new BufferedOutputStream(chunks, 64 << 10);
			facts.writeTo(buffer);
			buffer.flush();
			chunks.finish();
		} finally {
			grant.resize(bytes());
		}
	}

	@Override public Value readFrom(InputStream stream, int length) throws IOException {
		if (!this.segmented) return new Value(ARRAYS.readFrom(stream, length), AdaptiveFacts.EMPTY);
		var tail = new Tail();
		var vectors = ARRAYS.readArrays(stream, length, tail);
		if (this.expected != null && tail.facts.isEmpty() != this.expected.isEmpty()) this.different = true;
		return new Value(vectors, tail.facts);
	}

	private final class Tail implements VectorsArtifactSerializer.Tail {
		private AdaptiveFacts facts = AdaptiveFacts.EMPTY;

		@Override public boolean read(String name, Type type, int length, int following, DataInputStream input) throws IOException {
			if (!SIZE.equals(name)) {
				if (name.startsWith(PART) || name.equals("adaptiveFacts")) {
					throw new ArtifactRejectedException("Unexpected adaptive array " + name);
				}
				reserveArray(type, length);
				return false;
			}
			if (type != Type.LONG || length != 1) throw new ArtifactRejectedException("Invalid adaptive size array");
			long size = input.readLong();
			if (following != pages(size)) throw new ArtifactRejectedException("Invalid adaptive segment count");
			if (expected != null) grant.resize(bytes() + pageBytes(size, true));
			boolean ahead = expected != null && PagesAhead.worthwhile(expected, size, workers);
			byte[] first = null;
			if (expected == null && FactsAhead.worthwhile(size, workers)) {
				first = new byte[readFrame(input, 0, PAGE)];
				input.readFully(first);
				if (readAhead(input, size, first)) return true;
			}
			try (var chunks = ahead ? null : new PageReader(input, size, first)) {
				if (ahead) {
					different = !PagesAhead.matches(expected, size, input, workers);
					this.facts = expected;
					return true;
				}
				if (expected == null) {
					this.facts = AdaptiveFacts.readFrom(chunks, size);
				} else {
					if (size < Integer.BYTES) throw new IllegalArgumentException("missing adaptive facts version");
					chunks.availablePage();
					requireVersion(java.nio.ByteBuffer.wrap(chunks.plain).getInt());
					var comparison = new Comparison(chunks);
					if (!expected.isEmpty()) {
						var buffer = new BufferedOutputStream(comparison, 64 << 10);
						expected.writeTo(buffer);
						buffer.flush();
					}
					different = !comparison.finish();
					this.facts = expected;
				}
				if (chunks.read() != -1) throw new ArtifactRejectedException("Trailing adaptive bytes");
			} catch (AdaptiveFacts.UnsupportedVersionException version) {
				throw unsupported(version);
			} catch (ArithmeticException invalid) {
				throw invalidLength(invalid);
			} finally {
				if (expected != null) grant.resize(bytes());
			}
			return true;
		}

		/** False when the facts have a version that only the single pass reads. */
		private boolean readAhead(DataInputStream input, long size, byte[] first) throws IOException {
			try {
				var read = FactsAhead.read(input, size, first, workers);
				if (read == null) return false;
				this.facts = read;
				return true;
			} catch (AdaptiveFacts.UnsupportedVersionException version) {
				throw unsupported(version);
			} catch (ArithmeticException invalid) {
				throw invalidLength(invalid);
			}
		}

		private static UnsupportedArtifactVersionException unsupported(AdaptiveFacts.UnsupportedVersionException version) {
			return new UnsupportedArtifactVersionException("Fluvial vectors", "adaptive facts", version.version(), AdaptiveFacts.VERSION);
		}

		private static ArtifactRejectedException invalidLength(ArithmeticException invalid) {
			return new ArtifactRejectedException("Invalid adaptive section length", invalid);
		}
	}

	static void requireVersion(int version) throws UnsupportedArtifactVersionException {
		if (version < 1 || version > AdaptiveFacts.VERSION) {
			throw new UnsupportedArtifactVersionException("Fluvial vectors", "adaptive facts", version, AdaptiveFacts.VERSION);
		}
	}

	static void writeFrame(DataOutputStream out, int index, byte[] encoded, int offset, int length) throws IOException {
		out.writeUTF(PART + index);
		out.writeByte(Type.BYTE.id);
		out.writeInt(length);
		out.write(encoded, offset, length);
	}

	/** Reads the descriptor of the next page, which holds the given number of logical bytes, and returns its packed length. */
	static int readFrame(DataInputStream in, int index, int expected) throws IOException {
		String name = RasterContainer.readAscii(in, RasterContainer.MAX_NAME_LENGTH);
		if (!name.equals(PART + index) || in.readUnsignedByte() != Type.BYTE.id) {
			throw new ArtifactRejectedException("Unexpected adaptive segment " + name);
		}
		int length = in.readInt();
		if (length <= 0 || length > MAX_ENCODED - PAGE + expected) throw new ArtifactRejectedException("Invalid adaptive segment length");
		return length;
	}

	static IOException tooLong() {
		return new IOException("Adaptive segment exceeds encoded limit");
	}

	static ArtifactRejectedException wrongSize() {
		return new ArtifactRejectedException("Adaptive segment does not match declared size");
	}

	/** Unpacks exactly so many bytes to the start of the target. */
	static void fill(Inflater codec, byte[] target, int length) throws IOException {
		try {
			for (int filled = 0, n; filled < length; filled += n) {
				n = codec.inflate(target, filled, length - filled);
				if (n == 0) throw wrongSize();
			}
		} catch (DataFormatException broken) {
			throw new ArtifactRejectedException("Corrupt adaptive segment", broken);
		}
	}

	/** One more byte distinguishes excess output from an exact page with a pending trailer. */
	static void requireEnd(Inflater codec, byte[] probe) throws IOException {
		try {
			if (codec.inflate(probe, 0, 1) != 0 || !codec.finished() || codec.getRemaining() != 0) throw wrongSize();
		} catch (DataFormatException broken) {
			throw new ArtifactRejectedException("Corrupt adaptive segment", broken);
		}
	}

	/** Compare the logical bytes, never the deflate representation. Finish every segment
	 * even on a difference so bad framing or checksums still win over a hash mismatch. */
	private static final class Comparison extends OutputStream {
		private final PageReader source;
		private boolean equal = true;

		Comparison(PageReader source) { this.source = source; }
		long bytes() { return this.source.bytes() + StoredFormFiles.arrayBytes(64 << 10); }

		@Override public void write(int b) throws IOException {
			if (source.read() != (b & 255)) equal = false;
		}

		@Override public void write(byte[] buffer, int off, int len) throws IOException {
			while (len > 0) {
				if (!source.availablePage()) {
					equal = false;
					return;
				}
				int take = Math.min(len, source.limit - source.position);
				if (!Arrays.equals(buffer, off, off + take, source.plain, source.position, source.position + take)) equal = false;
				source.position += take;
				off += take;
				len -= take;
			}
		}

		boolean finish() throws IOException {
			while (source.availablePage()) {
				equal = false;
				source.position = source.limit;
			}
			return equal;
		}
	}

	private static final class PageWriter extends OutputStream {
		private final DataOutputStream out;
		private final byte[] plain, encoded;
		private final Deflater codec;
		private int used, index;
		private long remaining;

		PageWriter(DataOutputStream out, long total) {
			this.out = out;
			this.remaining = total;
			this.plain = new byte[(int) Math.min(PAGE, total)];
			this.encoded = new byte[MAX_ENCODED - PAGE + this.plain.length];
			this.codec = new Deflater(Deflater.BEST_SPEED);
		}

		@Override public void write(int value) throws IOException {
			this.plain[this.used++] = (byte) value;
			if (this.used == this.plain.length) emit();
		}

		@Override public void write(byte[] bytes, int offset, int length) throws IOException {
			Objects.checkFromIndexSize(offset, length, bytes.length);
			while (length > 0) {
				int n = Math.min(length, this.plain.length - this.used);
				System.arraycopy(bytes, offset, this.plain, this.used, n);
				this.used += n;
				offset += n;
				length -= n;
				if (this.used == this.plain.length) emit();
			}
		}

		private void emit() throws IOException {
			if (this.used != Math.min(PAGE, this.remaining)) throw new IOException("Adaptive section length changed");
			this.codec.reset();
			this.codec.setInput(this.plain, 0, this.used);
			this.codec.finish();
			int length = 0;
			while (!this.codec.finished()) {
				int n = this.codec.deflate(this.encoded, length, this.encoded.length - length);
				if (n == 0) throw tooLong();
				length += n;
			}
			writeFrame(this.out, this.index++, this.encoded, 0, length);
			this.remaining -= this.used;
			this.used = 0;
		}

		void finish() throws IOException {
			if (this.used != 0) emit();
			if (this.remaining != 0) throw new IOException("Incomplete adaptive payload");
		}

		long bytes() { return StoredFormFiles.arrayBytes(plain.length) + StoredFormFiles.arrayBytes(encoded.length); }

		@Override public void close() { this.codec.end(); }
	}

	private static final class PageReader extends InputStream {
		private final DataInputStream in;
		private final byte[] plain, encoded;
		private final Inflater codec;
		private int position, limit, index;
		private long remaining;
		private byte[] first;

		PageReader(DataInputStream in, long total) {
			this(in, total, null);
		}

		/** Begins with the first page as the caller has read it. Null leaves it in the stream. */
		PageReader(DataInputStream in, long total, byte[] first) {
			this.in = in;
			this.first = first;
			this.remaining = total;
			int span = (int) Math.min(PAGE, total);
			this.plain = new byte[span + 1];
			this.encoded = new byte[MAX_ENCODED - PAGE + span];
			this.codec = new Inflater();
		}

		private boolean availablePage() throws IOException {
			if (this.position < this.limit) return true;
			if (this.remaining == 0) return false;
			int expected = (int) Math.min(this.remaining, PAGE);
			this.codec.reset();
			if (this.first == null) {
				int length = readFrame(this.in, this.index, expected);
				this.in.readFully(this.encoded, 0, length);
				this.codec.setInput(this.encoded, 0, length);
			} else {
				this.codec.setInput(this.first);
				this.first = null;
			}
			this.index++;
			fill(this.codec, this.plain, expected);
			requireEnd(this.codec, this.plain);
			this.limit = expected;
			this.position = 0;
			this.remaining -= expected;
			return true;
		}

		@Override public int read() throws IOException {
			return availablePage() ? Byte.toUnsignedInt(this.plain[this.position++]) : -1;
		}

		@Override public int read(byte[] target, int offset, int length) throws IOException {
			Objects.checkFromIndexSize(offset, length, target.length);
			if (length == 0) return 0;
			if (!availablePage()) return -1;
			int n = Math.min(length, this.limit - this.position);
			System.arraycopy(this.plain, this.position, target, offset, n);
			this.position += n;
			return n;
		}

		long bytes() { return StoredFormFiles.arrayBytes(plain.length) + StoredFormFiles.arrayBytes(encoded.length); }

		@Override public void close() { this.codec.end(); }
	}
}
