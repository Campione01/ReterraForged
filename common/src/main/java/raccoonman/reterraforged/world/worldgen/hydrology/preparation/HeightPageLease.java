package raccoonman.reterraforged.world.worldgen.hydrology.preparation;

import java.util.Arrays;

import raccoonman.reterraforged.world.worldgen.hydrology.preparation.RawHeightPages.Resident;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.SurfaceView;

/** One pinned set, shared through a worker barrier. Closing revokes borrowed views
 * without closing the caller's epoch or releasing other readers' pins. */
final class HeightPageLease implements AutoCloseable {
	private final RawHeightPages owner;
	private final RawHeightPages.Access access;
	private long[] addresses;
	private volatile Resident[] pages;

	HeightPageLease(RawHeightPages owner, RawHeightPages.Access access, long[] addresses, Resident[] pages) {
		this.owner = owner;
		this.access = access;
		this.addresses = addresses;
		this.pages = pages;
	}

	private Resident page(int x, int z) {
		this.access.check();
		var batch = this.pages;
		if (batch == null) throw new IllegalStateException("Expired height borrow");
		int i = Arrays.binarySearch(this.addresses, 0, batch.length, RawHeightKey.address(x, z));
		if (i < 0) throw new IndexOutOfBoundsException("Outside pinned height pages");
		return batch[i];
	}

	float raw(int x, int z, boolean consume, RawHeightPages.Evaluator exact) {
		this.access.requireRaw();
		return this.owner.evaluate(this.access, this.page(x, z), x, z, consume, exact);
	}

	/** Only completed, valid columns from the named producer may enter a derived page.
	 * Request masks, raw samples and finite-value evidence alone cannot authorize a copy. */
	boolean retain(HeightRetentionPlan plan, SurfaceView producer, int x, int z) {
		var target = this.page(x, z);
		if (target.key.raw()) throw new IllegalStateException("Raw heights must be evaluated");
		var key = this.access.source;
		if (!plan.wants(key, x, z) || !producer.valid(key, x, z)) return false;
		long bits = producer.bitsAt(key, x, z);
		this.access.check();
		return target.publish(RawHeightKey.index(x, z), bits, false);
	}

	SurfaceView view(int x, int z) {
		var page = this.page(x, z);
		var source = this.access.source;
		var key = new SurfaceView.Key(source.revision(), source.layer(), source.unit(), source.context(), page.generation);
		return new SurfaceView(this.access.epoch, key, RawHeightKey.bounds(page.key.address()), new SurfaceView.Heights() {
			@Override public boolean valid(int worldX, int worldZ) {
				return page(worldX, worldZ).valid(RawHeightKey.index(worldX, worldZ));
			}
			@Override public long bitsAt(int worldX, int worldZ) {
				return owner.consume(page(worldX, worldZ), RawHeightKey.index(worldX, worldZ));
			}
		});
	}

	@Override public void close() {
		if (this.pages == null) return;
		this.owner.releaseBatch(this.pages, this.addresses.length);
		this.pages = null;
		this.addresses = null;
	}
}
