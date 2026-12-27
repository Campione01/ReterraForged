package raccoonman.reterraforged.world.worldgen.hydrology.artifact;

import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.EOFException;
import java.io.IOException;
import java.util.ArrayDeque;
import java.util.Arrays;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.zip.Deflater;
import java.util.zip.Inflater;

import raccoonman.reterraforged.world.worldgen.hydrology.artifact.StoredFormFiles.GrantObserver;
import raccoonman.reterraforged.world.worldgen.hydrology.artifact.StoredFormFiles.RowsRoom;
import raccoonman.reterraforged.world.worldgen.hydrology.artifact.VectorsArtifactSerializer.Type;
import raccoonman.reterraforged.world.worldgen.hydrology.scheduler.HydrologyParallelism;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.BlockFacts;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.StoredForm;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.StoredRows;

/**
 * The block rows of a landmass in front of its other {@link AdaptiveSegments facts}: an array of two counts, then for each frame of
 * {@link StoredRows} an array that is an independent zlib stream. A landmass without block rows has none of these arrays, and a file
 * of producer 27 or before has its rows among the other facts. The calling thread keeps the stream and takes the frames in order, the
 * workers pack, check or decode them ahead, so the bytes and the first failure are those of one thread alone.
 */
final class RowFrames implements AutoCloseable {
	static final String COUNTS = "blockRowsV1";
	static final String GEOMETRY = "blockRowsGeometryV1";
	static final String FRAME = "blockRows";
	/** Name, type, length and what a zlib stream has around its blocks, for any of these arrays. */
	private static final int DESCRIPTOR_BYTES = 64;
	/** Frames in work at once under a grant. */
	private static final int SLOTS = 6;
	/** A tenth smaller than the fastest level, for about two seconds more of one thread on the largest landmass. */
	private static final int LEVEL = 6;
	/** Packed frames that wait in memory for their worker while a landmass is opened. */
	private static final long MAX_WAITING_BYTES = 2L * AdaptiveSegments.PAGE;
	/** An array for plain bytes begins with at most so many, or so many for each packed one, whatever length the frame declares. */
	private static final int FIRST_BYTES = 1 << 20, FIRST_BYTES_PER_PACKED = 8;

	record Counts(int rows, int frames) {}

	/** The arrays of these rows in the file. */
	static int arrays(StoredRows rows) {
		return rows.frames() == 0 ? 0 : 1 + rows.frames();
	}

	/** Upper bound of the bytes that the arrays of rows with so many canonical bytes take in the file. */
	static long payloadBound(long canonicalBytes) {
		// A row far from all others, with a shape of its own and numbers that no byte is enough for, takes half more than its canonical form.
		long plain = Math.addExact(Math.multiplyExact(2L, canonicalBytes), (long) StoredRows.MAX_FRAMES * StoredRows.HEAD_BYTES);
		return Math.addExact(RasterContainer.compressedBound(plain), (1L + StoredRows.MAX_FRAMES) * DESCRIPTOR_BYTES);
	}

	private static void writeHead(DataOutputStream out, String name, Type type, int length) throws IOException {
		out.writeUTF(name);
		out.writeByte(type.id);
		out.writeInt(length);
	}

	/** One frame while it is packed. It keeps its arrays for the next one. */
	private static final class Packing {
		private final StoredRows.Frame frame = new StoredRows.Frame();
		private final Deflater codec = new Deflater(LEVEL);
		private byte[] packed = new byte[1 << 12];
		/** Of the packed bytes, or -1 when the arrays would take more than they may. */
		private int length;
		private EarlyJob job;

		private void pack(StoredRows rows, int number, long room) {
			this.length = -1;
			if (!rows.write(number, this.frame, room - StoredFormFiles.arrayBytes(this.packed.length))) return;
			long left = room - this.frame.bytes();
			this.codec.reset();
			this.codec.setInput(this.frame.head());
			int at = 0;
			for (int part = 0; part <= this.frame.parts(); part++) {
				boolean last = part == this.frame.parts();
				if (last) this.codec.finish();
				while (last ? !this.codec.finished() : !this.codec.needsInput()) {
					if (at == this.packed.length) {
						int larger = Math.multiplyExact(2, at);
						if (StoredFormFiles.arrayBytes(at) + StoredFormFiles.arrayBytes(larger) > left) return;
						this.packed = Arrays.copyOf(this.packed, larger);
					}
					at += this.codec.deflate(this.packed, at, this.packed.length - at);
				}
				if (!last) this.codec.setInput(this.frame.part(part), 0, this.frame.length(part));
			}
			this.length = at;
		}

		private void write(DataOutputStream out, int number) throws IOException {
			writeHead(out, FRAME + number, Type.BYTE, this.length);
			out.write(this.packed, 0, this.length);
		}
	}

	/**
	 * Writes the arrays of these rows, of which there is at least one. The grant holds so many bytes before, and room beside them for the
	 * work here. It is raised for a frame that needs more than its share, and is what it was afterwards.
	 */
	static void write(StoredRows rows, DataOutputStream out, HydrologyParallelism workers, GrantObserver grant, long before, long room)
		throws IOException {
		writeHead(out, rows.geometryOnly() ? GEOMETRY : COUNTS, Type.INT, 2);
		out.writeInt(rows.size());
		out.writeInt(rows.frames());
		var slots = new Packing[slots(rows.frames(), workers)];
		for (int i = 0; i < slots.length; i++) slots[i] = new Packing();
		long share = room / slots.length;
		try {
			for (int frame = 0, begun = 0; frame < rows.frames(); frame++) {
				workers.pausePoint();
				for (; begun < Math.min(rows.frames(), frame + slots.length); begun++) {
					int number = begun;
					Packing slot = slots[number % slots.length];
					slot.job = EarlyJob.start(workers, goesOn -> slot.pack(rows, number, share));
				}
				Packing slot = slots[frame % slots.length];
				slot.job.take();
				if (slot.length >= 0) slot.write(out, frame);
				else writeAlone(rows, frame, out, share, more -> grant.resize(before + room + more));
			}
		} finally {
			for (Packing slot : slots) if (slot.job != null) slot.job.abandon();
			for (Packing slot : slots) slot.codec.end();
		}
	}

	private static void writeAlone(StoredRows rows, int frame, DataOutputStream out, long share, GrantObserver more) throws IOException {
		var own = new Packing();
		try {
			own.length = -1;
			for (long room = 2 * share; own.length < 0; room = Math.multiplyExact(2, room)) {
				more.resize(room);
				own.pack(rows, frame, room);
			}
			own.write(out, frame);
		} finally {
			own.codec.end();
			more.resize(0);
		}
	}

	private static int slots(int frames, HydrologyParallelism workers) {
		return workers.workers() == 1 ? 1 : Math.min(SLOTS, frames);
	}

	/** Reads what follows the descriptor of the first array. So many arrays follow that one. */
	static Counts readCounts(Type type, int length, int following, DataInputStream in) throws IOException {
		if (type != Type.INT || length != 2) throw new ArtifactRejectedException("Invalid array of block row counts");
		int rows = in.readInt(), frames = in.readInt();
		if (rows <= 0 || frames <= 0 || frames > Math.min(following, StoredRows.MAX_FRAMES)) {
			throw new ArtifactRejectedException("Invalid block row counts");
		}
		return new Counts(rows, frames);
	}

	/** Reads the rows of a landmass. The lattice, or null, is that of AdaptiveFacts.readFrom. */
	static BlockFacts read(Counts counts, DataInputStream in, HydrologyParallelism workers, StoredForm.Header lattice, boolean geometry) throws IOException {
		var reader = new StoredRows.Reader(counts.rows(), counts.frames(), lattice, geometry);
		// A table takes the frames in their order. Only a check or an export asks for one, on its own thread.
		var parallelism = lattice == null ? HydrologyParallelism.direct() : workers;
		int ahead = parallelism.workers() == 1 ? 1 : counts.frames();
		try (var frames = new RowFrames(in, counts.frames(), parallelism, reader::read, GrantObserver.NONE, ahead, MAX_WAITING_BYTES, Long.MAX_VALUE)) {
			frames.readAll();
		}
		return reader.finish();
	}

	/**
	 * Reads and checks all frames. Returns what read() takes with a lattice and these workers, or null when the frames are sound but do
	 * not hold exactly these rows. The grant is that of write().
	 */
	static RowsRoom matches(StoredRows expected, Counts counts, DataInputStream in, HydrologyParallelism workers, GrantObserver grant, long before,
		long room) throws IOException {
		var pages = new StoredRows.Pages[counts.frames()];
		var plainBytes = new int[counts.frames()];
		int slots = slots(counts.frames(), workers);
		// Half of the room is for packed frames, of which one is copied once while it arrives, half for what the workers unpack.
		try (var frames = new RowFrames(in, counts.frames(), workers, (frame, plain, length) -> {
			plainBytes[frame] = length;
			pages[frame] = expected.matches(frame, plain, length);
		}, more -> grant.resize(before + room + more), slots, room / 4, room / 2 / slots - StoredRows.matchBytes())) {
			frames.readAll();
			return counts.rows() == expected.size() && counts.frames() == expected.frames() ? frames.openingRoom(pages, plainBytes) : null;
		}
	}

	/** The room for frames of so many plain bytes that become these pages, or null when one of them has none. */
	private RowsRoom openingRoom(StoredRows.Pages[] pages, int[] plainBytes) {
		StoredRows.Pages all = null;
		long plain = 0, packed = 0;
		int largest = 0;
		for (int frame = 0; frame < this.frames; frame++) {
			if (pages[frame] == null) return null;
			all = all == null ? pages[frame] : all.and(pages[frame]);
			long array = StoredFormFiles.arrayBytes(plainBytes[frame]);
			plain = Math.max(plain, plainBytes[frame] <= firstBytes(this.packedBytes[frame]) ? array : 2 * array);
			packed += this.packedBytes[frame];
			largest = Math.max(largest, this.packedBytes[frame]);
		}
		// The thread that reads the file helps its workers. The last frame that arrives is there twice.
		int threads = this.workers.workers() == 1 ? 1 : Math.min(this.workers.workers() + 1, this.frames);
		return new RowsRoom(all.bytes(), threads * (all.work() + plain) + Math.min(packed, Math.max(MAX_WAITING_BYTES, largest)) + largest);
	}

	/** Takes the plain bytes of a frame, which are only valid during the call. */
	@FunctionalInterface
	private interface Body {
		void run(int frame, byte[] plain, int length);
	}

	private static final class Waiting {
		final int number, bytes;
		byte[] packed;
		EarlyJob job;
		boolean needsMore;

		Waiting(int number, byte[] packed) {
			this.number = number;
			this.packed = packed;
			this.bytes = packed.length;
		}
	}

	/** The length with which an array for the plain bytes of so many packed ones begins, if the frame has as many. */
	private static long firstBytes(int packed) {
		return Math.max(FIRST_BYTES, (long) FIRST_BYTES_PER_PACKED * packed);
	}

	private static final class Unpacker {
		private byte[] plain = new byte[StoredRows.HEAD_BYTES];
		private final Inflater codec = new Inflater();

		/** Unpacks a frame to the start of plain. Returns its length, or -1 when the array would take more than so many bytes. */
		int unpack(byte[] packed, long room) throws IOException {
			this.codec.reset();
			this.codec.setInput(packed);
			AdaptiveSegments.fill(this.codec, this.plain, 0, StoredRows.HEAD_BYTES);
			int length = StoredRows.length(this.plain);
			long first = firstBytes(packed.length);
			for (int filled = StoredRows.HEAD_BYTES; filled < length;) {
				if (filled == this.plain.length) {
					int larger = (int) Math.min(length, Math.max(2L * filled, first));
					if (StoredFormFiles.arrayBytes(filled) + StoredFormFiles.arrayBytes(larger) > room) return -1;
					this.plain = Arrays.copyOf(this.plain, larger);
				}
				int end = Math.min(length, this.plain.length);
				AdaptiveSegments.fill(this.codec, this.plain, filled, end);
				filled = end;
			}
			AdaptiveSegments.requireEnd(this.codec, this.plain);
			return length;
		}
	}

	private final DataInputStream in;
	private final int frames;
	private final HydrologyParallelism workers;
	private final Body body;
	private final GrantObserver extra;
	private final int ahead;
	private final long waitingRoom, unpackRoom;
	private final ArrayDeque<Waiting> waiting = new ArrayDeque<>();
	private final ArrayDeque<EarlyJob> unoffered = new ArrayDeque<>();
	private final ConcurrentLinkedQueue<Unpacker> unpackers = new ConcurrentLinkedQueue<>();
	private final int[] packedBytes; // Of every frame that has arrived.
	private long waitingBytes, extraBytes;

	/** The observer hears of what is needed beyond the rooms: that of all waiting frames and that of each unpacked one. */
	private RowFrames(DataInputStream in, int frames, HydrologyParallelism workers, Body body, GrantObserver extra, int ahead, long waitingRoom,
		long unpackRoom) {
		this.in = in;
		this.frames = frames;
		this.workers = workers;
		this.body = body;
		this.extra = extra;
		this.ahead = ahead;
		this.waitingRoom = waitingRoom;
		this.unpackRoom = unpackRoom;
		this.packedBytes = new int[frames];
	}

	private void readAll() throws IOException {
		int read = 0, length = 0;
		Exception late = null; // A failure of the stream comes after the verdict on the frames before it.
		for (int frame = 0; frame < this.frames; frame++) {
			this.workers.pausePoint();
			while (late == null && read < this.frames) {
				try {
					if (length == 0) length = this.readHead(read);
					if (!this.waiting.isEmpty() && (this.waiting.size() == this.ahead || this.waitingBytes + length > this.waitingRoom)) break;
					if (length > this.waitingRoom) this.needExtra(2 * StoredFormFiles.arrayBytes(length));
					this.hold(new Waiting(read, this.readBytes(length)));
					length = 0;
					read++;
				} catch (IOException | RuntimeException failure) {
					late = failure;
				}
			}
			this.offer();
			if (this.waiting.isEmpty()) {
				if (late instanceof IOException failure) throw failure;
				throw (RuntimeException) late;
			}
			this.take();
		}
	}

	private int readHead(int number) throws IOException {
		String name = RasterContainer.readAscii(this.in, RasterContainer.MAX_NAME_LENGTH);
		if (!name.equals(FRAME + number) || this.in.readUnsignedByte() != Type.BYTE.id) {
			throw new ArtifactRejectedException("Unexpected array between block rows: " + name);
		}
		int length = this.in.readInt();
		if (length <= 0) throw new ArtifactRejectedException("Invalid length of block rows");
		return length;
	}

	/** The array grows with the bytes that arrive, not with a length that a damaged file declares. */
	private byte[] readBytes(int length) throws IOException {
		byte[] bytes = this.in.readNBytes(length);
		if (bytes.length != length) throw new EOFException();
		return bytes;
	}

	private void hold(Waiting frame) {
		frame.job = EarlyJob.waiting(goesOn -> this.unpack(frame));
		this.waiting.add(frame);
		this.waitingBytes += frame.bytes;
		this.packedBytes[frame.number] = frame.bytes;
		this.unoffered.add(frame.job);
		this.offer();
	}

	private void offer() {
		for (EarlyJob first; (first = this.unoffered.peek()) != null && (first.done() || first.offer(this.workers));) this.unoffered.remove();
	}

	private void take() throws IOException {
		Waiting frame = this.waiting.peek();
		frame.job.take();
		if (frame.needsMore) this.unpackAlone(frame);
		this.waiting.remove();
		this.waitingBytes -= frame.bytes;
		if (this.extraBytes != 0) this.needExtra(0);
	}

	private void needExtra(long bytes) {
		this.extraBytes = bytes;
		this.extra.resize(bytes);
	}

	private void unpack(Waiting frame) throws IOException {
		Unpacker free = this.unpackers.poll();
		Unpacker unpacker = free == null ? new Unpacker() : free;
		try {
			int length = unpacker.unpack(frame.packed, this.unpackRoom);
			frame.needsMore = length < 0;
			if (length < 0) return;
			frame.packed = null;
			this.body.run(frame.number, unpacker.plain, length);
		} finally {
			this.unpackers.add(unpacker);
		}
	}

	private void unpackAlone(Waiting frame) throws IOException {
		var own = new Unpacker();
		long packed = this.extraBytes;
		try {
			int length = -1;
			for (long room = Math.max(FIRST_BYTES, 2 * this.unpackRoom); length < 0; room = Math.multiplyExact(2, room)) {
				this.needExtra(packed + room);
				length = own.unpack(frame.packed, room);
			}
			this.body.run(frame.number, own.plain, length);
		} finally {
			own.codec.end();
		}
	}

	@Override public void close() {
		for (Waiting frame : this.waiting) frame.job.abandon();
		for (Unpacker unpacker : this.unpackers) unpacker.codec.end();
	}
}
