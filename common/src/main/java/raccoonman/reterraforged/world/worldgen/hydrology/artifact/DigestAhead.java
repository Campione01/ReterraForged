package raccoonman.reterraforged.world.worldgen.hydrology.artifact;

import java.io.IOException;
import java.io.OutputStream;
import java.security.MessageDigest;

import raccoonman.reterraforged.world.worldgen.hydrology.scheduler.HydrologyParallelism;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.AdaptiveFacts;

/**
 * The payload of adaptive facts for a digest. The calling thread gives it the pieces in order, while workers generate the next
 * ones: digest and first failure are those of the single pass, which a small payload or a single worker takes.
 */
final class DigestAhead implements AdaptiveFacts.PayloadDigest {
	/** One piece in the digest and three in work. The digest is slower than that. */
	private static final int SLOTS = 4;
	private static final int PIECE_BYTES = 4 << 20;

	private final HydrologyParallelism workers;
	private final int slots;

	private static final class Slot extends OutputStream {
		private final byte[] plain = new byte[PIECE_BYTES];
		private int used;
		private EarlyJob job;

		@Override public void write(int value) {
			this.plain[this.used++] = (byte) value;
		}

		@Override public void write(byte[] bytes, int offset, int length) {
			System.arraycopy(bytes, offset, this.plain, this.used, length);
			this.used += length;
		}

		void fill(AdaptiveFacts facts, long from, long to) throws IOException {
			this.used = 0;
			facts.writeRange(this, from, to);
			if (this.used != to - from) throw new IOException("Incomplete adaptive payload");
		}
	}

	/** The room is what the caller's grant has for the buffers, in bytes. */
	DigestAhead(AdaptiveFacts facts, long room, HydrologyParallelism workers) {
		this.workers = workers;
		long pieces = Math.ceilDiv(facts.encodedBytes(), PIECE_BYTES);
		boolean several = workers.workers() > 1 && facts.addressable();
		int fitting = several ? (int) Math.min(Math.min(SLOTS, pieces), room / StoredFormFiles.arrayBytes(PIECE_BYTES)) : 0;
		this.slots = fitting < 2 ? 0 : fitting;
	}

	/** Bytes of the buffers that update() allocates. */
	long bytes() {
		return this.slots * StoredFormFiles.arrayBytes(PIECE_BYTES);
	}

	@Override public void update(AdaptiveFacts facts, MessageDigest digest) throws IOException {
		if (this.slots == 0) {
			facts.digestPayload(digest);
			return;
		}
		long total = facts.encodedBytes();
		int pieces = (int) Math.ceilDiv(total, PIECE_BYTES), begun = 0;
		var buffers = new Slot[this.slots];
		for (int i = 0; i < buffers.length; i++) buffers[i] = new Slot();
		try {
			for (int piece = 0; piece < pieces; piece++) {
				this.workers.pausePoint();
				for (; begun < Math.min(pieces, piece + buffers.length); begun++) {
					Slot slot = buffers[begun % buffers.length];
					long from = (long) begun * PIECE_BYTES, to = Math.min(total, from + PIECE_BYTES);
					slot.job = EarlyJob.start(this.workers, goesOn -> slot.fill(facts, from, to));
				}
				Slot slot = buffers[piece % buffers.length];
				slot.job.take();
				digest.update(slot.plain, 0, slot.used);
			}
		} finally {
			for (Slot slot : buffers) if (slot.job != null) slot.job.abandon();
		}
	}
}
