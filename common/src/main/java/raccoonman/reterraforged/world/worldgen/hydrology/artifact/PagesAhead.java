package raccoonman.reterraforged.world.worldgen.hydrology.artifact;

import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.io.OutputStream;
import java.nio.ByteBuffer;
import java.util.Arrays;
import java.util.zip.DataFormatException;
import java.util.zip.Deflater;
import java.util.zip.Inflater;

import raccoonman.reterraforged.world.worldgen.hydrology.scheduler.HydrologyParallelism;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.AdaptiveFacts;

/**
 * The independent pages of {@link AdaptiveSegments}, packed or checked by workers ahead of the stream that carries them. The
 * calling thread keeps the stream and takes the pages in order: bytes, first failure and grant are those of the single pass.
 * A worker generates its part of the logical payload itself, so no page is ever held unpacked.
 */
final class PagesAhead implements AutoCloseable {
	/** Pages in work at once. A page of 16 MiB packs to 2 to 5 MiB, so that many fit into the grant of the single pass. */
	private static final int SLOTS = 6;
	/** zlib refills its 64 KiB window by halves. Input in pieces of whole windows gives the stream of an undivided page. */
	private static final int PIECE_BYTES = 64 << 10;

	private final AdaptiveFacts facts;
	private final long total;
	private final int pages;
	private final HydrologyParallelism workers;
	private final boolean sameSize;
	private final byte[] encoded;
	private final Slot[] slots;
	private int share;

	private static final class Slot {
		final int index;
		final byte[] piece = new byte[PIECE_BYTES];
		Deflater deflater;
		Inflater inflater;
		EarlyJob job;
		int length, version;
		boolean equal;

		Slot(int index) {
			this.index = index;
		}
	}

	private PagesAhead(AdaptiveFacts facts, long total, boolean reading, HydrologyParallelism workers) {
		this.facts = facts;
		this.total = total;
		this.workers = workers;
		this.sameSize = total == facts.encodedBytes();
		this.pages = (int) Math.ceilDiv(total, AdaptiveSegments.PAGE);
		this.share = Math.min(SLOTS, this.pages);
		this.slots = new Slot[this.share];
		for (int i = 0; i < this.share; i++) this.slots[i] = new Slot(i);
		long pieces = this.share * StoredFormFiles.arrayBytes(PIECE_BYTES);
		this.encoded = new byte[Math.toIntExact(AdaptiveSegments.pageBytes(total, reading) - pieces - StoredFormFiles.arrayBytes(0))];
	}

	static boolean worthwhile(AdaptiveFacts facts, long total, HydrologyParallelism workers) {
		return workers.workers() > 1 && total > AdaptiveSegments.PAGE && facts.addressable();
	}

	/** Writes all page frames of the logical payload, which has the given total size. */
	static void write(AdaptiveFacts facts, long total, DataOutputStream out, HydrologyParallelism workers) throws IOException {
		try (var ahead = new PagesAhead(facts, total, false, workers)) {
			ahead.writeFrames(out);
		}
	}

	/** Reads and checks all page frames. False when they are sound but do not hold exactly the logical bytes of the facts. */
	static boolean matches(AdaptiveFacts facts, long total, DataInputStream in, HydrologyParallelism workers) throws IOException {
		try (var ahead = new PagesAhead(facts, total, true, workers)) {
			return ahead.checkFrames(in);
		}
	}

	private void writeFrames(DataOutputStream out) throws IOException {
		int begun = 0;
		for (int page = 0; page < this.pages;) {
			this.workers.pausePoint();
			for (; begun < Math.min(this.pages, page + this.share); begun++) {
				int number = begun;
				Slot slot = this.slot(number);
				slot.job = EarlyJob.start(this.workers, goesOn -> this.pack(slot, number));
			}
			Slot slot = this.slot(page);
			slot.job.take();
			if (slot.length < 0) {
				this.narrow();
				begun = page;
				continue;
			}
			AdaptiveSegments.writeFrame(out, page++, this.encoded, this.offset(slot), slot.length);
		}
	}

	private boolean checkFrames(DataInputStream in) throws IOException {
		boolean equal = this.sameSize;
		int read = 0, length = 0;
		Exception late = null; // A failure of the stream comes after the verdict on the pages before it.
		for (int page = 0; page < this.pages; page++) {
			this.workers.pausePoint();
			while (late == null && read < Math.min(this.pages, page + this.share)) {
				try {
					if (length == 0) length = AdaptiveSegments.readFrame(in, read, this.bytes(read));
					if (length > this.quota()) {
						if (read > page) break;
						this.narrow();
						continue;
					}
					int number = read;
					Slot slot = this.slot(number);
					in.readFully(this.encoded, this.offset(slot), length);
					slot.length = length;
					slot.job = EarlyJob.start(this.workers, goesOn -> this.check(slot, number));
					length = 0;
					read++;
				} catch (IOException | RuntimeException failure) {
					late = failure;
				}
			}
			if (read == page) {
				if (late instanceof IOException failure) throw failure;
				throw (RuntimeException) late;
			}
			Slot slot = this.slot(page);
			slot.job.take();
			if (page == 0) AdaptiveSegments.requireVersion(slot.version);
			equal &= slot.equal;
		}
		return equal;
	}

	private Slot slot(int page) {
		return this.slots[page % this.share];
	}

	private int quota() {
		return Math.min(AdaptiveSegments.MAX_ENCODED, this.encoded.length / this.share);
	}

	private int offset(Slot slot) {
		return slot.index * this.quota();
	}

	private int bytes(int page) {
		return (int) Math.min(AdaptiveSegments.PAGE, this.total - (long) page * AdaptiveSegments.PAGE);
	}

	/** Gives fewer pages more room each. The last one can take any page. */
	private void narrow() throws IOException {
		this.abandon();
		if (this.share == 1) throw AdaptiveSegments.tooLong();
		this.share /= 2;
	}

	private void abandon() {
		for (Slot slot : this.slots) if (slot.job != null) slot.job.abandon();
	}

	private void pack(Slot slot, int page) throws IOException {
		if (slot.deflater == null) slot.deflater = new Deflater(Deflater.BEST_SPEED);
		else slot.deflater.reset();
		var output = new Packing(slot, this.offset(slot), this.bytes(page));
		long from = (long) page * AdaptiveSegments.PAGE;
		this.facts.writeRange(output, from, from + this.bytes(page));
		slot.length = output.length();
	}

	private void check(Slot slot, int page) throws IOException {
		if (slot.inflater == null) slot.inflater = new Inflater();
		else slot.inflater.reset();
		slot.inflater.setInput(this.encoded, this.offset(slot), slot.length);
		var stored = new Comparing(slot, this.bytes(page));
		long from = (long) page * AdaptiveSegments.PAGE;
		// A payload of another size is different anyway, but its frames still have to be sound.
		if (this.sameSize) this.facts.writeRange(stored, from, from + this.bytes(page));
		stored.finish();
		slot.equal = stored.equal;
	}

	@Override public void close() {
		this.abandon();
		for (Slot slot : this.slots) {
			if (slot.deflater != null) slot.deflater.end();
			if (slot.inflater != null) slot.inflater.end();
		}
	}

	/** Packs one logical page into the share of its slot. When the share is full the rest is only counted. */
	private final class Packing extends OutputStream {
		private final byte[] piece;
		private final Deflater codec;
		private final int start, limit;
		private int used, left, position;
		private boolean full;

		Packing(Slot slot, int start, int left) {
			this.piece = slot.piece;
			this.codec = slot.deflater;
			this.start = this.position = start;
			this.limit = start + PagesAhead.this.quota();
			this.left = left;
		}

		@Override public void write(int value) {
			this.piece[this.used++] = (byte) value;
			this.left--;
			if (this.used == PIECE_BYTES || this.left == 0) this.deflate();
		}

		@Override public void write(byte[] bytes, int offset, int length) {
			while (length > 0) {
				int n = Math.min(length, PIECE_BYTES - this.used);
				System.arraycopy(bytes, offset, this.piece, this.used, n);
				this.used += n;
				this.left -= n;
				offset += n;
				length -= n;
				if (this.used == PIECE_BYTES || this.left == 0) this.deflate();
			}
		}

		private void deflate() {
			if (!this.full) {
				this.codec.setInput(this.piece, 0, this.used);
				if (this.left == 0) this.codec.finish();
				while (this.left == 0 ? !this.codec.finished() : !this.codec.needsInput()) {
					if (this.position == this.limit) {
						this.full = true;
						break;
					}
					this.position += this.codec.deflate(PagesAhead.this.encoded, this.position, this.limit - this.position);
				}
			}
			this.used = 0;
		}

		/** Packed length, or -1 when it exceeds the share. */
		int length() throws IOException {
			if (this.left != 0) throw new IOException("Incomplete adaptive payload");
			return this.full ? -1 : this.position - this.start;
		}
	}

	/** Compares the logical bytes with a stored page and inflates all of it, whatever the comparison says. */
	private static final class Comparing extends OutputStream {
		private final Slot slot;
		private int position, filled, left;
		private boolean first = true, equal = true;

		Comparing(Slot slot, int left) {
			this.slot = slot;
			this.left = left;
		}

		@Override public void write(int value) throws IOException {
			if (this.position == this.filled) this.inflate();
			if (this.slot.piece[this.position++] != (byte) value) this.equal = false;
		}

		@Override public void write(byte[] bytes, int offset, int length) throws IOException {
			while (length > 0) {
				if (this.position == this.filled) this.inflate();
				int n = Math.min(length, this.filled - this.position);
				if (!Arrays.equals(bytes, offset, offset + n, this.slot.piece, this.position, this.position + n)) this.equal = false;
				this.position += n;
				offset += n;
				length -= n;
			}
		}

		private void inflate() throws IOException {
			int wanted = Math.min(PIECE_BYTES, this.left);
			this.position = this.filled = 0;
			while (this.filled < wanted) {
				int n = this.inflate(wanted - this.filled);
				if (n == 0) throw AdaptiveSegments.wrongSize();
				this.filled += n;
			}
			this.left -= wanted;
			if (this.first) this.slot.version = ByteBuffer.wrap(this.slot.piece).getInt();
			this.first = false;
		}

		private int inflate(int length) throws IOException {
			try {
				return this.slot.inflater.inflate(this.slot.piece, this.filled, length);
			} catch (DataFormatException broken) {
				throw AdaptiveSegments.corrupt(broken);
			}
		}

		void finish() throws IOException {
			// Stored bytes that nothing was compared with.
			if (this.left > 0 || this.position < this.filled) this.equal = false;
			while (this.left > 0) this.inflate();
			this.filled = 0;
			// One more byte distinguishes excess output from an exact page with a pending trailer.
			if (this.inflate(1) != 0 || !this.slot.inflater.finished() || this.slot.inflater.getRemaining() != 0) {
				throw AdaptiveSegments.wrongSize();
			}
		}
	}
}
