package raccoonman.reterraforged.world.worldgen.hydrology.preparation;

import java.util.Arrays;
import java.util.function.Supplier;

import raccoonman.reterraforged.world.worldgen.GeneratorContext;
import raccoonman.reterraforged.world.worldgen.cell.fluvial.FluvialOverlay;
import raccoonman.reterraforged.world.worldgen.densityfunction.tile.filter.PhacelleErosion;
import raccoonman.reterraforged.world.worldgen.densityfunction.tile.generation.PlacementChunks;
import raccoonman.reterraforged.world.worldgen.densityfunction.tile.generation.PlacementHeights;
import raccoonman.reterraforged.world.worldgen.hydrology.preparation.NativePublicationSurvey.Page;
import raccoonman.reterraforged.world.worldgen.hydrology.preparation.NativePublicationSurvey.Renderer;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.AdaptiveDrainage.Bounds;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.AdaptiveSamplingRows;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.BlockCompositionAssembly.Lease;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.BlockFacts;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.FluvialReader;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.CourseRules;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.PublicationColumns;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.RowParallel;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.SolveControl;

/** Final survey only. Q4 and the stored reader have no dependency on this class. */
final class HybridPublication implements AutoCloseable {
	private static final String PART = "publication-light";
	private static final int PATCH = 16;
	private static final int SLOTS = 64;
	static final int NORTH = 1, WEST = 2, EAST = 4, SOUTH = 8, CENTRE = 16;
	private static final int SIDES = NORTH | WEST | EAST | SOUTH;
	static final int STENCIL = CENTRE | SIDES;
	private final int side;
	private final GeneratorContext context;
	private final FluvialOverlay overlay;
	private final FluvialReader reader;
	private final Lease lease;
	private final long bytes;
	private final PublicationColumns columns;
	private final LightPublicationBase patches;
	private final PlacementHeights exactPatches;
	private final Page[] cache;
	private final long[] admission;
	private final byte[] admitted;
	private final CoastColumns coast;
	private int hand;
	private boolean builtPatch;
	private UnitPriceTrace.View prices;

	boolean builtPatch() { return this.builtPatch; }

	void pricing(UnitPriceTrace.View prices) { this.prices = prices; }

	HybridPublication(GeneratorContext context, FluvialOverlay overlay, FluvialReader reader, int side, Lease lease,
			SolveControl control) {
		this(context, overlay, reader, side, lease, control, null);
	}

	/** With a census the tiles at the coast are certified by column. Without one (null) they have no placements. */
	HybridPublication(GeneratorContext context, FluvialOverlay overlay, FluvialReader reader, int side, Lease lease,
			SolveControl control, AdaptiveSamplingRows census) {
		this.side = side;
		this.context = context;
		this.overlay = overlay;
		this.reader = reader;
		this.lease = lease;
		var filters = context.preset.filters();
		boolean local = filters.erosion.isPhacelle();
		int halo = local ? PhacelleErosion.requiredRadius(filters) : LightPublicationBase.HALO;
		this.bytes = workspaceBytes() + (local ? patchDelta(halo) : 0)
			+ (census == null ? 0 : CoastColumns.bytes(side, halo));
		lease.reserveRequired(PART, this.bytes);
		boolean allocated = false;
		try {
			control.check();
			this.cache = new Page[SLOTS];
			this.admission = new long[SLOTS];
			this.admitted = new byte[SLOTS];
			this.patches = local ? null : new LightPublicationBase(context, overlay, PATCH);
			this.exactPatches = local ? new PlacementHeights(context,
				new PlacementChunks(context.generator.getHeightmap(), overlay, 0), 0, Math.ceilDiv(halo, PATCH)) : null;
			this.coast = census == null ? null : new CoastColumns(census, reader::owned, this.frame(), side, control, halo);
			lease.allocated(PART, this.bytes);
			allocated = true;
			this.columns = new PublicationColumns(lease, control);
		} catch (RuntimeException | Error failure) {
			if (allocated) lease.retire(PART, this.bytes);
			else lease.releaseReserved(PART, this.bytes);
			throw failure;
		}
	}

	private static long patchDelta(int halo) {
		int padded = PATCH * (1 + 2 * Math.ceilDiv(halo, PATCH));
		return PlacementHeights.laneBytes(padded, true) - LightPublicationBase.workspaceBytes(PATCH);
	}

	static long extraBytes(NativeAdaptivePlacementBase.Layout layout) {
		int radius = layout.filterRadius();
		if (radius == 0) return 0;
		int side = layout.blocks().size();
		return patchDelta(radius) + (CourseRules.enabled() ? CoastColumns.bytes(side, radius) - CoastColumns.bytes(side) : 0);
	}

	static long workspaceBytes() {
		int words = PATCH * PATCH / Long.SIZE;
		long page = NativePublicationSurvey.pageBytes(words) + NativePublicationSurvey.heightBytes(PATCH * PATCH)
			+ NativePublicationSurvey.lightBytes(words);
		return 1024L + LightPublicationBase.workspaceBytes(PATCH) + SLOTS * page + 2 * Lease.array(8L * SLOTS) + Lease.array(SLOTS);
	}

	private static long key(int x, int z) { return (long) x << 32 | Integer.toUnsignedLong(z); }

	/** The stored lattice frame, which holds every certified tile. Null unless clear native stencils give finite placements. */
	Bounds provableFrame() { return this.patches != null && this.patches.convex() ? this.frame() : null; }

	private Bounds frame() {
		var h = this.reader.header();
		return new Bounds((int) Math.floor(h.originX), (int) Math.floor(h.originZ),
			(int) Math.floor(h.originX + (h.width - 1) * h.spacing) + 1, (int) Math.floor(h.originZ + (h.height - 1) * h.spacing) + 1);
	}

	/** A LIGHT renderer makes its tables in the worker that uses them. */
	Renderer worker(Supplier<Renderer> original) {
		// The finite-radius filter gives the same answer in a patch and in a full tile.
		// Leave lightBits empty: no approximate base needs to travel to the reader.
		if (this.exactPatches != null) return original.get();
		return new Renderer() {
			private LightPublicationBase base;

			@Override public void generate(Page page, Runnable check) {
				if (this.base == null) this.base = new LightPublicationBase(context, overlay, side);
				this.base.generate(page, check);
			}

			@Override public void close() {
				if (this.base != null) this.base.close();
				this.base = null;
			}
		};
	}

	/** The columns at the coast when this tile is not certified as a whole and has any. Null otherwise. */
	CoastColumns coast(long key, NativePublicationSurvey survey) {
		return this.coast != null && !this.certified(key, survey)
			&& this.coast.any((int) (key >> 32), (int) key) ? this.coast : null;
	}

	boolean certified(long key, NativePublicationSurvey survey) {
		int i = Long.hashCode(key) & (SLOTS - 1);
		if (this.admitted[i] == 0 || this.admission[i] != key) {
			boolean valid = survey.certified((int) (key >> 32), (int) key);
			this.admission[i] = key;
			this.admitted[i] = (byte) (valid ? 1 : -1);
		}
		return this.admitted[i] == 1;
	}

	/** Valley rays cross the main plan. Share the native halo within a small, coordinator-only tile. */
	Page patch(int x, int z, Runnable check, PublicationCounters.Phase phase) {
		this.builtPatch = false;
		int tx = Math.floorDiv(x, PATCH), tz = Math.floorDiv(z, PATCH);
		long key = key(tx, tz);
		for (Page page : this.cache) {
			if (page != null && page.key == key) {
				if (phase != null) phase.hits++;
				return page;
			}
		}
		int at = this.hand++ & (SLOTS - 1);
		Page old = this.cache[at];
		if (old != null) old.retirePrice("PATCH_EVICTED");
		this.cache[at] = null;
		int words = PATCH * PATCH / Long.SIZE;
		var p = new Page(tx, tz, key, words);
		Arrays.fill(p.bits, -1L);
		p.values = old == null ? new float[PATCH * PATCH] : old.values;
		p.lightBits = old == null ? new long[words] : old.lightBits;
		if (this.prices != null) p.price = this.prices.plan(p, PATCH, "PATCH");
		long cpu = phase == null ? 0 : PublicationCounters.cpu();
		long start = phase == null ? 0 : System.nanoTime();
		if (this.exactPatches != null) this.exactPatches.render(tx, tz, p.values, check);
		else this.patches.generate(p, check);
		if (p.price != null) p.price.publish();
		if (phase != null) {
			phase.misses++;
			phase.generationCpuSeconds += (PublicationCounters.cpu() - cpu) / 1e9;
			phase.generationWallSeconds += (System.nanoTime() - start) / 1e9;
		}
		this.builtPatch = true;
		return this.cache[at] = p;
	}

	static int patchIndex(int x, int z) { return Math.floorMod(z, PATCH) * PATCH + Math.floorMod(x, PATCH); }

	void consume(int x, int z, double blocks) { this.columns.consume(x, z, blocks); }

	boolean geometryOnly() { return this.reader.header().read.riverSurface && this.reader.header().read.riverTable; }

	private boolean missing(int x, int z) { return !this.columns.recorded(x, z); }

	private int missingEdges(int x, int z, int mask) {
		if ((mask & NORTH) != 0 && !this.missing(x, z - 1)) mask &= ~NORTH;
		if ((mask & WEST) != 0 && !this.missing(x - 1, z)) mask &= ~WEST;
		if ((mask & EAST) != 0 && !this.missing(x + 1, z)) mask &= ~EAST;
		if ((mask & SOUTH) != 0 && !this.missing(x, z + 1)) mask &= ~SOUTH;
		return mask;
	}

	/** A dry candidate needs its own cover sample. An accepted edit already has its centre. */
	int dryMask(int x, int z) { return CENTRE | this.missingEdges(x, z, SIDES); }

	void publishEdge(NativePublicationSurvey survey, int x, int z, int mask, boolean edit) {
		int needed = this.missingEdges(x, z, mask);
		if (needed == 0) return;
		if (edit && survey.batchProfiles()) {
			survey.batch(new int[] {x, z}, 2, (a, b) -> needed, () -> readEdges(survey, x, z, needed));
		} else readEdges(survey, x, z, needed);
	}

	private static void readEdges(NativePublicationSurvey survey, int x, int z, int mask) {
		if ((mask & NORTH) != 0) survey.height(x, z - 1);
		if ((mask & WEST) != 0) survey.height(x - 1, z);
		if ((mask & EAST) != 0) survey.height(x + 1, z);
		if ((mask & SOUTH) != 0) survey.height(x, z + 1);
	}

	BlockFacts descriptions(BlockFacts facts, NativeQ4Placement quantizer, SolveControl control) {
		return this.columns.descriptions(facts, this.reader, quantizer, control);
	}

	/** Rows are null without room for PublicationColumns.laneBytes(lanes). */
	BlockFacts finish(BlockFacts facts, NativeQ4Placement quantizer, SolveControl control, RowParallel rows, int lanes) {
		return this.columns.finish(facts, this.reader, quantizer, control, rows, lanes);
	}

	@Override public void close() {
		this.columns.close();
		if (this.patches != null) this.patches.close();
		this.lease.retire(PART, this.bytes);
	}
}
