package raccoonman.reterraforged.world.worldgen.hydrology.runtime;

import java.util.concurrent.atomic.LongAdder;

/**
 * The world's coarse land: one bit per node of the world-aligned 256-block grid, node (gx, gz) at block (256 gx, 256 gz). A pure
 * function of the land test, so of the seed and the preset; filled lazily in pages of 64 x 64 nodes by the thread that first
 * asks, never saved. A filled page answers with one array read and no lock.
 */
public final class CoarseLandBitmap {
	public static final int SPACING = 256;
	static final int PAGE_SHIFT = 6;
	static final int PAGE = 1 << PAGE_SHIFT;

	/** The land test at a block; called from any thread. */
	@FunctionalInterface
	public interface LandTest {
		boolean land(int blockX, int blockZ);
	}

	private static final class Page {
		volatile long[] rows;
	}

	private final LandTest test;
	private final SparsePages<Page> pages;
	private final LongAdder filledPages = new LongAdder();
	private final LongAdder fillNanos = new LongAdder();

	public CoarseLandBitmap(LandTest test) {
		this(test, Integer.MAX_VALUE);
	}

	CoarseLandBitmap(LandTest test, int pageLimit) {
		this.test = test;
		this.pages = new SparsePages<>(pageLimit);
	}

	/** Whether coarse node (gridX, gridZ) is land. */
	public boolean land(int gridX, int gridZ) {
		int pageX = gridX >> PAGE_SHIFT, pageZ = gridZ >> PAGE_SHIFT;
		Page page = this.pages.get(pageX, pageZ);
		if (page == null) {
			page = this.pages.getOrCreate(pageX, pageZ, (x, z) -> new Page());
		}
		long[] rows = page.rows;
		if (rows == null) {
			rows = this.fill(page, pageX, pageZ);
		}
		return (rows[gridZ & (PAGE - 1)] >>> (gridX & (PAGE - 1)) & 1L) != 0L;
	}

	/**
	 * Whether coarse node (gridX, gridZ) is land when its page is already filled: 1 land, 0 not land, -1 not known yet. Never
	 * samples the terrain.
	 */
	public int peek(int gridX, int gridZ) {
		Page page = this.pages.get(gridX >> PAGE_SHIFT, gridZ >> PAGE_SHIFT);
		long[] rows = page == null ? null : page.rows;
		return rows == null ? -1 : (int) (rows[gridZ & (PAGE - 1)] >>> (gridX & (PAGE - 1)) & 1L);
	}

	private long[] fill(Page page, int pageX, int pageZ) {
		synchronized (page) {
			long[] rows = page.rows;
			if (rows != null) {
				return rows;
			}
			long started = System.nanoTime();
			rows = new long[PAGE];
			for (int j = 0; j < PAGE; j++) {
				long blockZ = ((long) (pageZ << PAGE_SHIFT) + j) * SPACING;
				long row = 0L;
				for (int i = 0; i < PAGE; i++) {
					long blockX = ((long) (pageX << PAGE_SHIFT) + i) * SPACING;
					// A node beyond the int range of block coordinates is no land: no block can lie near it.
					if (blockX == (int) blockX && blockZ == (int) blockZ && this.test.land((int) blockX, (int) blockZ)) {
						row |= 1L << i;
					}
				}
				rows[j] = row;
			}
			page.rows = rows;
			this.filledPages.increment();
			this.fillNanos.add(System.nanoTime() - started);
			return rows;
		}
	}

	/** Pages filled so far. */
	public long filledPages() {
		return this.filledPages.sum();
	}

	/** Time spent filling pages, summed over the threads that filled them. */
	public long fillNanos() {
		return this.fillNanos.sum();
	}
}
