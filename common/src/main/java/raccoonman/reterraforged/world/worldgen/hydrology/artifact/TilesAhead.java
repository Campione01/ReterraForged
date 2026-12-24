package raccoonman.reterraforged.world.worldgen.hydrology.artifact;

import java.io.IOException;
import java.util.Arrays;

import raccoonman.reterraforged.world.worldgen.hydrology.artifact.StoredFormFiles.GrantObserver;
import raccoonman.reterraforged.world.worldgen.hydrology.scheduler.HydrologyParallelism;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.StoredForm;

/**
 * Compares every tile of a stored raster with its original. The tiles are independent, so workers read them ahead, and the
 * owner takes the verdicts row by row: the first failure is that of a single pass.
 */
final class TilesAhead implements AutoCloseable {
	private static final int SLOTS = 8;

	private final RasterContainer raster;
	private final StoredForm.Tile[] originals;
	private final int count;
	private final HydrologyParallelism workers;
	private final GrantObserver grant;
	private final long tileBytes;
	private Slot[] slots;
	private int begun;

	private static final class Slot {
		EarlyJob job;
		boolean same, oversized;
	}

	/** A stored tile needs more than any tile of the original. Only the owner can ask for a larger grant. */
	private static final class Oversized extends RuntimeException {
		Oversized() {
			super("A stored tile exceeds the bytes of the original tiles", null, false, false);
		}
	}

	/** The bytes are what the caller's grant covers for tiles that are read at once. A single one may ask for more. */
	TilesAhead(RasterContainer raster, StoredForm original, long bytes, HydrologyParallelism workers, GrantObserver grant) {
		this.raster = raster;
		this.originals = original.tiles;
		this.count = Math.multiplyExact(raster.header().tilesX(), raster.header().tilesZ());
		this.workers = workers;
		this.grant = grant;
		boolean several = workers.workers() > 1 && this.originals.length == this.count;
		this.tileBytes = several ? RasterContainer.actualReadBytes(original, raster.limits()) : 0;
		long room = this.tileBytes == 0 ? 0 : Math.min(Math.min(SLOTS, workers.workers()), bytes / this.tileBytes);
		this.slots = new Slot[room < 2 ? 0 : (int) room];
		for (int i = 0; i < this.slots.length; i++) this.slots[i] = new Slot();
		if (this.slots.length != 0) grant.resize(this.slots.length * this.tileBytes);
	}

	int count() {
		return this.count;
	}

	/** The verdict for the next tile, called once for each in rising order. A tile without an original is different. */
	boolean take(int tile) throws IOException {
		this.workers.pausePoint();
		if (this.slots.length != 0) {
			for (; this.begun < Math.min(this.count, tile + this.slots.length); this.begun++) this.begin(this.begun);
			Slot slot = this.slots[tile % this.slots.length];
			slot.job.take();
			if (!slot.oversized) return slot.same;
			this.close();
		}
		return this.same(tile, this.grant);
	}

	private void begin(int tile) {
		Slot slot = this.slots[tile % this.slots.length];
		slot.job = EarlyJob.start(this.workers, goesOn -> {
			try {
				slot.same = this.same(tile, this.grant == GrantObserver.NONE ? this.grant : this::requireShare);
			} catch (Oversized larger) {
				slot.oversized = true;
			}
		});
	}

	private void requireShare(long bytes) {
		if (bytes > this.tileBytes) throw new Oversized();
	}

	private boolean same(int tile, GrantObserver observer) throws IOException {
		int tx = tile % this.raster.header().tilesX(), tz = tile / this.raster.header().tilesX();
		var page = this.raster.readTile(tx, tz, observer);
		boolean same = tile < this.originals.length && matches(page, this.originals[tile]);
		if (same && page != null && (page.flags2() != null || page.beltCorrection() != null)) {
			// The support mask is derived, not serialized. Rebuild it before lending the in-memory tile.
			if (observer != GrantObserver.NONE) {
				observer.resize(page.bytes() + 2 * StoredFormFiles.arrayBytes(StoredForm.EDGE * StoredForm.EDGE));
			}
			var decoded = new StoredForm.Tile(tx, tz, page.dz(), page.zFinal(), page.flags(), page.lake(), page.rock(),
				page.alluvium(), page.flags2(), page.landLaid(), page.beltCorrection());
			same = Arrays.equals(this.originals[tile].support2, decoded.support2);
		}
		observer.resize(0);
		return same;
	}

	private static boolean matches(RasterContainer.Tile page, StoredForm.Tile tile) {
		if (page == null || tile == null) return page == null && tile == null;
		if (!Arrays.equals(page.dz(), tile.dz) || !Arrays.equals(page.flags(), tile.flags)
				|| !Arrays.equals(page.zFinal(), tile.zFinal) || !Arrays.equals(page.lake(), tile.lake)
				|| !Arrays.equals(page.rock(), tile.rock) || !Arrays.equals(page.alluvium(), tile.alluvium)
				|| !Arrays.equals(page.flags2(), tile.flags2) || !Arrays.equals(page.beltCorrection(), tile.beltCorrection)) return false;
		float[] laid = page.landLaid();
		if ((laid == null) != (tile.landLaid == null)) return false;
		if (laid != null) for (int i = 0; i < laid.length; i++) {
			if (Float.floatToRawIntBits(laid[i]) != Float.floatToRawIntBits(tile.landLaid[i])) return false;
		}
		var joins = StoredFormCoreAccess.joinedColumns(tile.joins);
		return joins == null ? page.joins() == null : page.joins() != null
			&& Arrays.equals(joins.keys(), page.joins().keys()) && Arrays.equals(joins.heights(), page.joins().heights());
	}

	/** Returns when no worker reads any more, and gives the bytes of the tiles read at once back. */
	@Override public void close() {
		if (this.slots.length == 0) return;
		for (Slot slot : this.slots) if (slot.job != null) slot.job.abandon();
		this.slots = new Slot[0];
		this.grant.resize(0);
	}
}
