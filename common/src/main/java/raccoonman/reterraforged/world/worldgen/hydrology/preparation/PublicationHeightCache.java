package raccoonman.reterraforged.world.worldgen.hydrology.preparation;

import raccoonman.reterraforged.world.worldgen.cell.fluvial.FluvialOverlay;
import raccoonman.reterraforged.world.worldgen.hydrology.preparation.NativeAdaptivePlacementBase.Layout;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.AdaptiveDrainage.Bounds;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.SurfaceView;

/**
 * Coordinator handoff to the existing height pool. A shore tile depends on the entire
 * marked apron. RAW (lattice terrain) cannot stand in for either the Cell inputs or
 * the FILTERED core. The caller owns the pool grant, frozen plan and epoch lease.
 */
final class PublicationHeightCache {
	private final RawHeightPages.Access pages;
	private final HeightRetentionPlan plan;
	private final FluvialOverlay overlay;
	private final Layout layout;
	private final int side;

	PublicationHeightCache(RawHeightPages.Access pages, HeightRetentionPlan plan, FluvialOverlay overlay, Layout layout) {
		pages.check();
		var key = pages.source;
		var view = key.context();
		if (key.layer() != SurfaceView.Layer.FILTERED || key.unit() != SurfaceView.Unit.NORMALIZED_FLOAT
				|| view.stage() != SurfaceView.Stage.SHORE || !view.layout().equals(layout.toString())
				|| view.halo() != layout.blocks().border()) {
			throw new IllegalArgumentException("Expected the current filtered shore layout");
		}
		this.pages = pages;
		this.plan = plan;
		this.overlay = overlay;
		this.layout = layout;
		this.side = layout.blocks().size();
	}

	void require(FluvialOverlay placement, Layout layout, double units) {
		this.pages.check();
		if (placement != this.overlay || !this.layout.equals(layout)
				|| this.pages.source.revision().identity().terrain().scaleBits() != Double.doubleToRawLongBits(units)) {
			throw new IllegalArgumentException("Different shore placement");
		}
	}

	void check() {
		this.pages.check();
	}

	boolean wants(int x, int z) {
		return this.plan.wants(this.pages.source, x, z);
	}

	/** Missing pages and uncomputed columns never constitute negative certificates. */
	float lookup(int x, int z) {
		this.check();
		if (!this.wants(x, z)) return Float.NaN;
		try (var pin = this.pages.pin(RawHeightKey.address(x, z))) {
			if (pin == null) return Float.NaN;
			var view = pin.view(x, z);
			var key = view.key();
			return view.valid(key, x, z) ? Float.intBitsToFloat((int) view.bitsAt(key, x, z)) : Float.NaN;
		}
	}

	/** Offer a successfully generated and certified FULL core in row order.
	 * Never retain the apron, a light patch, a failed job or a nonfinite sample. */
	void completedCore(int tileX, int tileZ, float[] values) {
		this.check();
		if (values.length != this.side * this.side) throw new IllegalArgumentException("Expected complete tile core");
		int left = tileX * this.side, top = tileZ * this.side;
		var bounds = new Bounds(left, top, left + this.side, top + this.side);
		var source = new SurfaceView(this.pages.epoch, this.pages.source, bounds, (x, z) ->
			Integer.toUnsignedLong(Float.floatToRawIntBits(values[(z - top) * this.side + x - left])));
		// All supported core sides are multiples of EDGE. Pin only planned pages, one at a time.
		for (int z = top; z < bounds.z1(); z += RawHeightKey.EDGE) {
			for (int x = left; x < bounds.x1(); x += RawHeightKey.EDGE) {
				this.offerPage(source, values, x, z, left, top);
			}
		}
	}

	private void offerPage(SurfaceView source, float[] values, int x0, int z0, int left, int top) {
		long address = RawHeightKey.address(x0, z0);
		long[] wanted = this.plan.page(this.pages.source, address);
		if (wanted == null) return;
		HeightPageLease pin = null;
		try {
			for (int word = 0; word < wanted.length; word++) {
				for (long bits = wanted[word]; bits != 0; bits &= bits - 1) {
					int i = (word << 6) + Long.numberOfTrailingZeros(bits);
					int x = x0 + i % RawHeightKey.EDGE, z = z0 + i / RawHeightKey.EDGE;
					if (!Float.isFinite(values[(z - top) * this.side + x - left])) continue;
					if (pin == null) {
						pin = this.pages.pin(address);
						if (pin == null) return;
					}
					pin.retain(this.plan, source, x, z);
				}
			}
		} finally {
			if (pin != null) pin.close();
		}
	}
}
