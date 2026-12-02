package raccoonman.reterraforged.world.worldgen.cell.fluvial;

import java.util.concurrent.atomic.AtomicLong;

import raccoonman.reterraforged.world.worldgen.cell.Cell;

/** Counts the calls the generator makes into a delegate overlay. */
public final class CountingOverlay implements FluvialOverlay {
	public final AtomicLong intersects = new AtomicLong();
	public final AtomicLong owns = new AtomicLong();
	public final AtomicLong mark = new AtomicLong();
	public final AtomicLong compose = new AtomicLong();
	public final AtomicLong release = new AtomicLong();
	private final FluvialOverlay delegate;

	public CountingOverlay(FluvialOverlay delegate) {
		this.delegate = delegate;
	}

	@Override
	public boolean intersects(float minX, float minZ, float maxX, float maxZ) {
		this.intersects.incrementAndGet();
		return this.delegate.intersects(minX, minZ, maxX, maxZ);
	}

	@Override
	public boolean owns(float x, float z) {
		this.owns.incrementAndGet();
		return this.delegate.owns(x, z);
	}

	@Override
	public void mark(Cell cell, float x, float z) {
		this.mark.incrementAndGet();
		this.delegate.mark(cell, x, z);
	}

	@Override
	public boolean compose(Cell cell, float x, float z) {
		this.compose.incrementAndGet();
		return this.delegate.compose(cell, x, z);
	}

	@Override
	public void release() {
		this.release.incrementAndGet();
		this.delegate.release();
	}
}
