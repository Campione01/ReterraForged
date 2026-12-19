package raccoonman.reterraforged.world.worldgen.hydrology.preparation;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.ByteBuffer;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.concurrent.CancellationException;
import java.util.function.Predicate;
import java.util.function.Supplier;

import it.unimi.dsi.fastutil.longs.Long2ObjectLinkedOpenHashMap;
import it.unimi.dsi.fastutil.longs.Long2ObjectOpenHashMap;
import raccoonman.reterraforged.world.worldgen.GeneratorContext;
import raccoonman.reterraforged.world.worldgen.WorldFilters;
import raccoonman.reterraforged.world.worldgen.cell.fluvial.FluvialOverlay;
import raccoonman.reterraforged.world.worldgen.densityfunction.tile.Size;
import raccoonman.reterraforged.world.worldgen.densityfunction.tile.generation.TileCost;
import raccoonman.reterraforged.world.worldgen.densityfunction.tile.generation.TileGenerator;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.AdaptiveDrainage;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.AdaptiveDrainage.Bounds;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.AdaptiveLakeShore.OwnedBase;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.AdaptiveLakeShore.SeedPlan;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.BlockCompositionAssembly;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.BlockFacts;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.FluvialReader;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.LiveSolveControl;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.PublicationProgress;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.RowParallel;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.SolveControl;

/** One immutable placement view. Only the owner touches domain samples, admission and stage state. */
final class NativePublicationSurvey implements BlockCompositionAssembly.Replay, BlockCompositionAssembly.MaterialPlan,
		BlockFacts.MaterialLease, AutoCloseable {
	private static final int MAX_BLOCK = (1 << 24) - 1;
	private static final long INDEX_ENTRY = 128L;
	private static final int LOOKUP_TILES = 16;
	// Two primitive arrays (q and interleaved x,z), their headers, the batch and its callback.
	private static final long PROFILE_BUFFER = 512L + 3L * PROFILE_BATCH * Integer.BYTES;
	private final Size size;
	private final double units;
	private final AdaptiveDrainage.Source domain;
	private final Predicate<Bounds> certifies;
	private final RowParallel rows;
	private final SolveControl control;
	private final PublicationMemory memory;
	private final BlockCompositionAssembly.Lease lease;
	private final java.util.Map<String, Long> live;
	private final LaneBudget lane;
	private final Supplier<Renderer> factory;
	private Supplier<Renderer> shoreFactory;
	private Long2ObjectLinkedOpenHashMap<Page> pages = new Long2ObjectLinkedOpenHashMap<>();
	private Long2ObjectLinkedOpenHashMap<Page> materialPages;
	private final PublicationCounters counters = new PublicationCounters();
	private final Thread coordinator = Thread.currentThread();
	private final boolean report = Boolean.getBoolean("rtf.fluvial.publicationMetrics");
	private final boolean memoryMetrics = Boolean.getBoolean("rtf.fluvial.memoryMetrics");
	private final boolean diagnostics = this.report || this.memoryMetrics;
	private NativeAdaptivePlacementBase placement;
	private OwnedBase scalar;
	private FluvialOverlay overlay;
	private HybridPublication hybrid;
	private ExactDemand demand;
	private UnitPriceTrace.View prices;
	private Long2ObjectOpenHashMap<PublicationCounters.Phase> tilePhases = this.diagnostics ? new Long2ObjectOpenHashMap<>(4) : null;
	private Page recent, lastMaterial;
	private List<BlockFacts.Column> materialColumns;
	private BlockFacts.ColumnIndex materialIndex;
	private BlockFacts.MaterialView materialView;
	private BlockCompositionAssembly.Geometry geometry;
	private BlockCompositionAssembly.Assembled assembled;
	private int nextMaterial;
	private Long2ObjectLinkedOpenHashMap<Page> window;
	private long spare, optionalGrants, retainedIndex, pendingIndex, generationStart, cpuStart;
	private long pagePayload, materialPayload, replayPayload;
	private boolean closed;
	private long planLimit;
	private long plannedBytes, lookupBytes, lookupPayload;
	private boolean loading, generated, profileWalk, measuring;
	private boolean shoreline;
	private long plannedCandidates, consumedCandidates;

	record LaneBudget(long totalBytes, long cacheBytes) {}

	static LaneBudget nativeLane(GeneratorContext context, NativeAdaptivePlacementBase.Layout layout) {
		return nativeLane(NativeAdaptivePlacementBase.tileWorkspaceBytes(context, layout), layout);
	}

	static LaneBudget nativeLane(long tileBytes, NativeAdaptivePlacementBase.Layout layout) {
		int side = layout.blocks().size();
		// Worker owns filters and a tile generator, but never creates the scalar placement LRU.
		long cache = (long) layout.cacheTiles() * side * side * Float.BYTES;
		return new LaneBudget(tileBytes + 4096L, cache);
	}

	static long pageBytes(int words) { return 768L + 12L * words; }
	static long lightBytes(int words) { return BlockCompositionAssembly.Lease.array((long) Long.BYTES * words); }
	static long heightBytes(long columns) { return 64L + 4L * columns; }
	static long grant(long shortage) { return Math.max(1L << 20, shortage); }

	static long boundedBytes(NativeAdaptivePlacementBase.Layout layout, long tileBytes, boolean hybrid) {
		return workingBytes(layout.blocks(), nativeLane(tileBytes, layout), true, hybrid);
	}

	private static long plannedPage(int words, boolean light) {
		return pageBytes(words) + heightBytes(0) + (light ? lightBytes(words) : 0);
	}

	private static long renderer(int side, LaneBudget lane, long cache, boolean hybrid) {
		long nativeBytes = lane.totalBytes() - cache;
		return hybrid ? Math.max(nativeBytes, LightPublicationBase.workspaceBytes(side)) : nativeBytes;
	}

	private static long firstLane(int side, LaneBudget lane, boolean hybrid) {
		return renderer(side, lane, lane.cacheBytes(), hybrid) + lane.cacheBytes();
	}

	private static long workingBytes(Size size, LaneBudget lane, boolean batched, boolean hybrid) {
		long area = (long) size.size() * size.size();
		long page = plannedPage(Math.toIntExact(Math.ceilDiv(area, Long.SIZE)), hybrid);
		long dry = BlockCompositionAssembly.dryBufferBytes();
		long batch = Math.max(PROFILE_BATCH, (dry - 16L) / (2 * Integer.BYTES));
		// Each candidate touches at most three tiles and five columns. The prior full tail
		// can overlap promotion of a new one. The final material window reuses the drained
		// batch allowance (at most 3b sparse masks and 5b slots) alongside the same 16 full tiles.
		long pages = pageBytes(0) + (3 * batch + 1) * page;
		long heights = Float.BYTES * (5 * batch + 2 * area);
		long extra = batched ? PROFILE_BUFFER + pageBytes(0) + LOOKUP_TILES * (page + Float.BYTES * area) : 0;
		return extra + dry + 16L + pages + heights + firstLane(size.size(), lane, hybrid) + grant(1) - 1;
	}

	static long candidateTileLimit(int side) {
		// Planning marks the core and its four neighbours before authenticating the
		// tile. A page can only be created for an addressable coordinate.
		long across = 1L + Math.floorDiv(MAX_BLOCK, side) - Math.floorDiv(-MAX_BLOCK, side);
		return across * across;
	}

	static long requiredBytes(NativeAdaptivePlacementBase.Layout layout, long tileBytes, long tiles,
		long columns, long replay, long dryBuffer, boolean hybrid) {
		int side = layout.blocks().size();
		int words = Math.ceilDiv(side * side, Long.SIZE);
		long page = plannedPage(words, hybrid);
		long pages = tiles * page + Float.BYTES * columns;
		// Ordered replay reuses the drained river workers. One dry batch can touch the
		// home, horizontal and vertical tiles per coordinate plus one retained full tail.
		long batch = dryBuffer == 0 ? 0 : (dryBuffer - 16) / (2 * Integer.BYTES);
		long dry = batch == 0 ? 0 : dryBuffer + pageBytes(0) + (3 * batch + 1) * page
			+ Float.BYTES * (5 * batch + (long) side * side);
		// The final grant may have up to one chunk of unused credit.
		return pages + replay + dry + firstLane(side, nativeLane(tileBytes, layout), hybrid) + grant(1) - 1;
	}

	@FunctionalInterface
	interface Renderer extends AutoCloseable {
		void generate(Page page, Runnable check);
		@Override default void close() {}
	}

	NativePublicationSurvey(GeneratorContext context, FluvialOverlay overlay, NativeAdaptivePlacementBase.Layout layout,
		AdaptiveDrainage.Source domain, Predicate<Bounds> certifies, RowParallel rows, SolveControl control, PublicationMemory memory) {
		this(context, overlay, layout, domain, certifies, rows, control, memory, null);
	}

	NativePublicationSurvey(GeneratorContext context, FluvialOverlay overlay, NativeAdaptivePlacementBase.Layout layout,
		AdaptiveDrainage.Source domain, Predicate<Bounds> certifies, RowParallel rows, SolveControl control, PublicationMemory memory,
		UnitPriceTrace.View prices) {
		this(layout.blocks(), context.generator.getHeightmap().levels().worldHeight, domain, certifies, rows, control, memory,
			nativeLane(context, layout),
			() -> new Worker(context, overlay, layout, prices == null ? new WorldFilters(context) : prices.filters(context)), null);
		this.prices = prices;
		this.shoreFactory = prices == null ? () -> new Worker(context, overlay, layout, new ShoreFilters(context)) : this.factory;
		this.placement = new NativeAdaptivePlacementBase(context, overlay, layout, control, this::scalarAdmission, prices);
		this.scalar = this.placement::height;
		this.overlay = overlay;
	}

	NativePublicationSurvey(Size size, double units, AdaptiveDrainage.Source domain, Predicate<Bounds> certifies,
		RowParallel rows, SolveControl control, PublicationMemory memory, long laneBytes, Supplier<Renderer> factory, OwnedBase scalar) {
		this(size, units, domain, certifies, rows, control, memory, new LaneBudget(laneBytes, 0), factory, scalar);
	}

	NativePublicationSurvey(Size size, double units, AdaptiveDrainage.Source domain, Predicate<Bounds> certifies,
		RowParallel rows, SolveControl control, PublicationMemory memory, LaneBudget lane, Supplier<Renderer> factory, OwnedBase scalar) {
		this.size = size;
		this.units = units;
		this.domain = domain;
		this.certifies = certifies;
		this.rows = rows;
		this.control = control;
		this.memory = memory;
		this.lease = BlockCompositionAssembly.Lease.of(memory);
		this.live = this.lease == BlockCompositionAssembly.Lease.none() ? null : new java.util.LinkedHashMap<>();
		this.lane = lane;
		this.setLimits(memory.surveyLimit());
		this.factory = factory;
		this.shoreFactory = factory;
		this.scalar = scalar;
		this.stage("START");
	}

	/** Implemented by the island account. It alone owns the reservation, including
	 * the interval between attempts of the same solve. Null means resident mode. */
	interface MaterialStorage {
		default MaterialReservation materialReservation(long rowBytes) { return null; }
		default void materialMode(long rowBytes, boolean external) {}
	}

	/** The only way to construct this token is to open a fresh TerrainScratch lease.
	 * Its channel never aliases the height or arc file. Calls borrow the prefix [0,bytes). */
	static final class MaterialReservation implements AutoCloseable {
		private final TerrainScratch.Lease scratch;
		private final long bytes;

		private MaterialReservation(TerrainScratch.Lease scratch, long bytes) {
			this.scratch = scratch;
			this.bytes = bytes;
		}

		static MaterialReservation reserve(TerrainScratch owner, long bytes) throws IOException {
			if (owner == null || bytes == 0) return null;
			var scratch = owner.openExact(bytes);
			if (scratch == null) return null;
			boolean taken = false;
			try {
				if (!scratch.canWrite(bytes)) return null;
				var result = new MaterialReservation(scratch, bytes);
				taken = true;
				return result;
			} finally {
				if (!taken) scratch.close();
			}
		}

		long bytes() { return this.bytes; }
		long chargedBytes() { return this.scratch.limit; }

		private BlockFacts.Segment borrow(long length, SolveControl control) {
			if (length > this.bytes) return null;
			return new BlockFacts.Segment() {
				private long writable;

				@Override public void write(long offset, ByteBuffer page) { transfer(offset, page, true); }
				@Override public void read(long offset, ByteBuffer page) { transfer(offset, page, false); }

				private void transfer(long offset, ByteBuffer page, boolean write) {
					java.util.Objects.checkFromIndexSize(offset, page.remaining(), length);
					control.check();
					try {
						// A retry can reuse the old prefix. Recheck the remaining growth once,
						// at the first write that would actually extend this attempt's file.
						if (write && page.hasRemaining() && offset + page.remaining() > this.writable) {
							this.writable = scratch.file.size();
							if (offset + page.remaining() > this.writable) {
								if (!scratch.canWrite(length - this.writable)) {
									throw new IOException("Insufficient scratch space for publication material");
								}
								this.writable = length;
							}
						}
						while (page.hasRemaining()) {
							int n = write ? scratch.file.write(page, offset) : scratch.file.read(page, offset);
							if (n <= 0) throw new IOException("Incomplete publication material segment");
							offset += n;
						}
					} catch (IOException failure) {
						throw new UncheckedIOException("Publication material segment", failure);
					}
				}
			};
		}

		@Override public void close() throws IOException { this.scratch.close(); }
	}

	@Override public BlockFacts.Segment materialSegment(long bytes) {
		if (!(this.memory instanceof MaterialStorage storage)) return null;
		var reserved = storage.materialReservation(bytes);
		var segment = reserved == null ? null : reserved.borrow(bytes, this.control);
		storage.materialMode(bytes, segment != null);
		return segment;
	}

	@Override public boolean observeMaterial() { return this.diagnostics; }

	private void releaseMaterialView() {
		var view = this.materialView;
		if (view != null) {
			this.materialView = null;
			if (this.diagnostics) this.counters.materialIo = view.io();
			view.release(this);
		}
	}

	/** Atomically reserve a part against this island, reclaiming up to returnable
	 * bytes of unused optional survey grants. Return the amount actually reclaimed.
	 * Refusal throws without changing either balance or the protected peak. */
	interface PartAdmission extends BlockCompositionAssembly.Lease {
		long reserveRequired(String part, long bytes, long returnable);
	}

	@Override public void reserveRequired(String part, long bytes) {
		if (this.optionalGrants > 0 && bytes > 0 && this.lease instanceof PartAdmission account) {
			if (this.spare < this.optionalGrants && this.retainedIndex != 0) this.discardIndex();
			// Attached pages, current replay reservations and active workers have
			// already spent their share. Never offer them to another part or peer.
			long available = Math.min(this.optionalGrants, this.spare);
			if (available > 0) {
				long returned = account.reserveRequired(part, bytes, available);
				this.optionalGrants -= returned;
				this.counters.reservedBytes -= returned;
				this.spare -= returned;
				return;
			}
		}
		this.lease.reserveRequired(part, bytes);
	}

	@Override public void releaseReserved(String part, long bytes) {
		this.lease.releaseReserved(part, bytes);
	}

	@Override public void allocated(String part, long bytes) {
		if (this.live == null || bytes == 0) return;
		this.lease.allocated(part, bytes);
		this.live.merge(part, bytes, Math::addExact);
	}

	private void forget(String part, long bytes) {
		long balance = Math.subtractExact(this.live.get(part), bytes);
		if (balance == 0) this.live.remove(part);
		else this.live.put(part, balance);
	}

	@Override public void retire(String part, long bytes) {
		if (this.live == null || bytes == 0) return;
		this.lease.retire(part, bytes);
		this.forget(part, bytes);
	}

	@Override public void transfer(String from, String to, long bytes) {
		if (this.live == null || bytes == 0) return;
		this.lease.transfer(from, to, bytes);
		this.forget(from, bytes);
	}

	@Override public void outputCounts(BlockCompositionAssembly.OutputCounts counts) {
		if (this.live == null) return;
		if (counts instanceof BlockCompositionAssembly.Geometry value) this.geometry = value;
		if (counts instanceof BlockCompositionAssembly.Assembled value) this.assembled = value;
		// A count can promote an on-demand attempt to a binding guarantee. An already
		// larger plan cannot borrow from the named parts proved by FullModeWorkspace.
		// Keep it on demand until the excess drains. Finished has no future page growth.
		boolean mayBind = this.hybrid != null && this.planLimit == Long.MAX_VALUE;
		if (mayBind && !(counts instanceof BlockCompositionAssembly.Finished)) {
			long window = workingBytes(this.size, this.lane, true, true);
			long spare = window - workingBytes(this.size, this.lane, false, true);
			if (this.plannedBytes + this.counters.replayBytes > spare || this.counters.reservedBytes > window) return;
		}
		this.lease.outputCounts(counts);
		if (mayBind) {
			long limit = this.memory.surveyLimit();
			if (limit != Long.MAX_VALUE) this.setLimits(limit);
		}
	}

	@Override public void settled() {
		// Called only after the caller's full compatibility check and the atomic debit pass.
		if (this.live != null) this.transfer("block-material", "block-facts", this.live.getOrDefault("block-material", 0L));
	}

	void retainedMaterial(long bytes) {
		this.memory.handoff(bytes, this.control::cancelled);
		this.materialPayload = bytes;
		// The in-world planning limit applies only after the final handoff, not to shore recovery.
		this.setLimits(this.memory.surveyLimit());
	}

	private void require(long bytes) {
		this.take(bytes, 0, true);
	}

	// Amortise the synchronized projection check. Charge before allocation; never spend a denied grant.
	private boolean take(long bytes, long cache, boolean required) {
		if (bytes > this.spare && this.retainedIndex != 0) this.discardIndex();
		if (this.diagnostics && required) {
			long needed = this.counters.reservedBytes - this.spare - this.retainedIndex + bytes;
			this.counters.mandatoryPeak = Math.max(this.counters.mandatoryPeak, needed);
		}
		if (bytes > this.spare) {
			long grant = grant(bytes - this.spare + cache);
			if (this.diagnostics && required) this.counters.refusedGrant = this.counters.reservedBytes + grant;
			if (!this.reserveGrant(grant, required)) {
				if (this.placement == null) {
					if (required) throw this.memory.refusal(grant);
					return false;
				}
				if (!this.refresh(grant, required)) return false;
			}
			this.counters.reservedBytes += grant;
			if (!required) this.optionalGrants += grant;
			if (this.diagnostics && required) this.counters.refusedGrant = 0;
			this.spare += grant;
		}
		this.spare -= bytes;
		return true;
	}

	private boolean reserveGrant(long grant, boolean required) {
		if (!this.diagnostics || !required) return this.memory.reserve(grant, required);
		boolean accepted = false;
		try {
			accepted = this.memory.reserve(grant, required);
			return accepted;
		} finally {
			// A revocation may throw before reserve returns. A successful retry must not erase it.
			this.counters.mandatoryGrant(grant, accepted, this.memory);
		}
	}

	private void discardIndex() {
		// The current batch still owns its pages, including the allowance for new keys.
		// Refund only independent entries. Drop the backing arrays and keep the exact prefix counts.
		this.spare += this.retainedIndex;
		this.retainedIndex = this.pendingIndex = 0;
		if (!this.diagnostics) return;
		this.counters.dryIndexBytes = 0;
		this.tilePhases = null;
		this.counters.incompleteDistinctCount = true;
	}

	private boolean refresh(long grant, boolean required) {
		// Material batches can be minutes apart. One reread per failed allocation,
		// outside the account lock and subject to the shared collection interval.
		LatticeSampler.checkCancelled(this.control::cancelled);
		long before = this.report ? AdmissionCollector.freeHeap() : 0;
		var reading = this.memory.measure(grant);
		try {
			LatticeSampler.checkCancelled(this.control::cancelled);
			boolean accepted = this.reserveGrant(grant, required);
			if (this.report) System.err.println("RTF_ADMISSION freeBefore=" + before + " freeAfter=" + reading.available()
				+ " grant=" + grant + " accepted=" + accepted);
			if (!accepted && required) throw this.memory.refusal(grant);
			return accepted;
		} catch (LandmassPreparation.HeapRefusal refused) {
			// A senior reservation can also revoke this solve at either post-measurement check.
			throw refused.after(reading);
		}
	}

	private void setLimits(long limit) {
		// surveyLimit is the entire remaining island envelope, including the named
		// shore, consumed and material grants. Only the proved page window is fungible.
		if (this.hybrid != null && limit != Long.MAX_VALUE) {
			limit = Math.min(limit, workingBytes(this.size, this.lane, true, true));
		}
		this.counters.surveyLimit = limit;
		this.planLimit = limit == Long.MAX_VALUE ? Long.MAX_VALUE
			: limit - workingBytes(this.size, this.lane, false, this.hybrid != null);
		this.counters.replayLimit = this.planLimit - this.plannedBytes;
	}

	void enableHybrid(GeneratorContext context, FluvialReader reader) {
		this.hybrid = new HybridPublication(context, this.overlay, reader, this.size.size(), this, this.control);
		this.hybrid.pricing(this.prices);
		this.setLimits(this.memory.surveyLimit());
		this.trace("FINAL");
	}

	private void trace(String view) {
		if (!this.report) return;
		this.demand = new ExactDemand(this, view, this.size, this.counters);
		if (this.placement != null) this.placement.observe(this.demand);
	}

	/** A separate view of the unrefined overlay. A connected component may leave a
	 * seed tile, so retain its entire core and use ordinary ordered reads beyond it. */
	SeedPlan shoreline() {
		this.shoreline = true;
		this.stage("SHORE");
		this.trace("SHORE");
		return new SeedPlan() {
			@Override public void seed(int x, int z, double plane) {
				if (diagnostics) counters.phase.candidates++;
				if (!addressable(x, z) || batchProfiles()) return;
				var page = page(x, z, true);
				if (page == null || page.bits[0] != 0) return;
				if (planLimit != Long.MAX_VALUE && !plan((long) size.size() * size.size() * Float.BYTES)) return;
				Arrays.fill(page.bits, -1L);
			}

			@Override public void renderSeeds() {
				if (!batchProfiles()) generate(pages.values(), null);
			}

			@Override public double height(int x, int z) {
				return NativePublicationSurvey.this.height(x, z);
			}
		};
	}

	@Override public boolean hybrid() { return this.hybrid != null; }

	BlockFacts descriptions(BlockFacts facts, NativeQ4Placement quantizer) {
		return this.hybrid == null ? null : this.hybrid.descriptions(facts, quantizer, this.control);
	}

	BlockFacts finish(BlockFacts facts, NativeQ4Placement quantizer) {
		return this.hybrid == null ? facts : this.hybrid.finish(facts, quantizer, this.control);
	}

	@Override public boolean reserve(long bytes) {
		if (bytes > this.counters.replayLimit - this.counters.replayBytes || !this.take(bytes, 0, false)) {
			if (this.diagnostics) this.counters.replayDenied = true;
			return false;
		}
		this.counters.replayBytes += bytes;
		if (this.diagnostics) this.counters.replayPeakBytes = Math.max(this.counters.replayPeakBytes, this.counters.replayBytes);
		return true;
	}

	@Override public void replayAllocated(long payload) {
		this.replayPayload = Math.addExact(this.replayPayload, payload);
		this.retainedPages(this.pagePayload);
	}

	@Override public void releaseReplay() {
		if (this.replayPayload != 0) {
			this.replayPayload = 0;
			this.retainedPages(this.pagePayload);
		}
		this.spare += this.counters.replayBytes;
		this.counters.replayBytes = 0;
	}

	@Override public boolean batchProfiles() { return this.counters.batchedProfiles; }
	@Override public void replayWalk() { if (this.diagnostics) this.counters.replayWalk = true; }

	@Override public boolean reserveMaterial(long bytes) {
		this.require(bytes);
		this.counters.dryBufferBytes += bytes;
		return true;
	}

	@Override public void stage(String name) {
		if (this.prices != null) this.prices.stage(name);
		this.releaseMaterial();
		if (!"MATERIAL".equals(name)) this.releaseMaterialView();
		if (this.materialColumns != null && !"MATERIAL".equals(name)) {
			this.releaseWindow();
			this.materialColumns = null;
			this.materialIndex = null;
		}
		if (this.diagnostics) this.counters.stage(name);
		if ("SETTLE".equals(name) && this.assembled != null) {
			this.outputCounts(new BlockCompositionAssembly.Finished(this.assembled, this.live.getOrDefault("block-material", 0L)));
		}
		if ("PLAN".equals(name)) this.plannedCandidates = 0;
		this.measuring = "MEASURE".equals(name) && this.batchProfiles();
		if (this.diagnostics) this.profileWalk = this.measuring || "REPLAY".equals(name);
		// Batched MEASURE is also the first render pass. Its last consumed packet reaches .910.
		if (this.measuring) return;
		switch (name) {
			case "GENERATE", "MEASURE", "RESOLVE", "COMPOSE", "SAFETY", "TREADS", "JOINT",
				"RELICTS", "DRY_MATERIAL", "MATERIAL", "SETTLE" ->
				PublicationProgress.report(this.control, PublicationProgress.Step.valueOf(name), 0, 1);
		}
	}

	private void releaseMaterial() {
		if (this.lastMaterial != null) {
			this.lastMaterial.retirePrice("MATERIAL_RELEASE");
			this.spare += this.lastMaterial.bytes();
			this.retainedPages(this.pagePayload - this.lastMaterial.payload());
			this.lastMaterial = null;
		}
	}

	private void retainedPages(long bytes) {
		this.pagePayload = bytes;
		this.memory.retainedPages(Math.addExact(Math.addExact(this.materialPayload, bytes), this.replayPayload));
	}

	private boolean reachesLastMaterial(int[] coordinates, int used) {
		int side = this.size.size();
		int left = this.lastMaterial.x * side, top = this.lastMaterial.z * side;
		int right = left + side - 1, bottom = top + side - 1;
		for (int i = 0; i < used; i += 2) {
			int x = coordinates[i], z = coordinates[i + 1];
			// Include the four cardinal contacts, but not diagonal corners.
			if (x >= left && x <= right && z >= top - 1 && z <= bottom + 1
					|| z >= top && z <= bottom && x >= left - 1 && x <= right + 1) return true;
		}
		return false;
	}

	private static boolean addressable(int x, int z) {
		return Math.abs((long) x) <= MAX_BLOCK && Math.abs((long) z) <= MAX_BLOCK;
	}

	/** Project each primary mask, height header and unique column before building the
	 * full plan. No terrain has been rendered yet if we have to abandon the prefix. */
	private boolean plan(long bytes) {
		if (bytes <= this.planLimit - this.plannedBytes) {
			this.plannedBytes += bytes;
			return true;
		}
		int words = Math.ceilDiv(this.size.size() * this.size.size(), Long.SIZE);
		int count = this.pages.size();
		this.pages = new Long2ObjectLinkedOpenHashMap<>();
		this.recent = null;
		this.discardIndex();
		this.spare += count * pageBytes(words);
		this.retainedPages(this.pagePayload - count * 12L * words);
		this.counters.batchedProfiles = true;
		this.counters.replayLimit = this.counters.surveyLimit - workingBytes(this.size, this.lane, true, this.hybrid != null);
		return false;
	}

	// Resolve, safety and material passes may ask for exact columns beyond the current
	// five-point stencil. Retain full renderer tiles for these ordered walks.
	private Page lookup(int tx, int tz, long key) {
		if (this.pages.size() == LOOKUP_TILES) this.evictLookup();
		int words = Math.ceilDiv(this.size.size() * this.size.size(), Long.SIZE);
		this.require(pageBytes(words));
		var page = new Page(tx, tz, key, words);
		this.pages.put(key, page);
		if (this.diagnostics) this.counters.lookupLoads++;
		if (this.diagnostics) this.counters.phase.pageAllocations++;
		this.retainedPages(this.pagePayload + page.payload());
		Arrays.fill(page.bits, -1L);
		this.generate(java.util.List.of(page), null);
		this.lookupBytes += page.bytes();
		this.lookupPayload += page.payload();
		return page;
	}

	@Override public void materialColumns(List<BlockFacts.Column> columns) {
		if (columns instanceof BlockFacts.MaterialView view) this.materialView = view;
		if (this.batchProfiles()) {
			this.materialColumns = columns;
			this.materialIndex = columns instanceof BlockFacts.ColumnIndex index ? index : null;
			this.nextMaterial = this.materialView == null ? this.nextEdit(0, columns.size()) : 0;
		}
	}

	private int nextEdit(int i, int end) {
		while (i < end && !(this.materialIndex == null
				? this.materialColumns.get(i).overridesPlacement() : this.materialIndex.overridesPlacement(i))) i++;
		return i;
	}

	private int materialX() {
		return this.materialIndex == null ? this.materialColumns.get(this.nextMaterial).x() : this.materialIndex.x(this.nextMaterial);
	}

	private int materialZ() {
		return this.materialIndex == null ? this.materialColumns.get(this.nextMaterial).z() : this.materialIndex.z(this.nextMaterial);
	}

	private long tileKey(int x, int z) {
		int side = this.size.size();
		return ((long) Math.floorDiv(x, side) << 32) | Integer.toUnsignedLong(Math.floorDiv(z, side));
	}

	// Only accepted edits introduce jobs. Include contacts on those tiles without speculating
	// on neighbouring, possibly unowned tiles. Contacts cannot be the next edit (SurfaceMaterial
	// uses the exact row directly), so its centre unambiguously starts the next packet.
	private void prefetchMaterial(int x, int z) {
		int end = this.materialColumns.size();
		if (this.materialView != null) {
			// The material loop requests height only for edits. An empty page therefore
			// needs no flag scan, and lookahead never loads a future external page.
			int row = this.materialView.currentRow();
			if (row < this.nextMaterial) return;
			this.nextMaterial = row;
			end = this.materialView.pageEnd();
		}
		if (this.nextMaterial == end) return;
		if (this.materialX() != x || this.materialZ() != z) return;
		this.releaseWindow();
		this.require(pageBytes(0));
		this.window = new Long2ObjectLinkedOpenHashMap<>();
		this.recent = null;
		int centres = 0;
		int words = Math.ceilDiv(this.size.size() * this.size.size(), Long.SIZE);
		for (int i = 0; i < PROFILE_BATCH && this.nextMaterial < end; i++) {
			int cx = this.materialX(), cz = this.materialZ();
			Page centre = this.markWindow(cx, cz, words);
			if (!centre.hasEdit) {
				centre.hasEdit = true;
				centres++;
			}
			this.markWindow(cx, cz - 1, words);
			this.markWindow(cx - 1, cz, words);
			this.markWindow(cx + 1, cz, words);
			this.markWindow(cx, cz + 1, words);
			this.nextMaterial = this.nextEdit(this.nextMaterial + 1, end);
		}
		// Protect hits among the last 16 distinct edits before replacing any cache entry.
		// Displaced hits contribute their masked slots without another render.
		int skip = centres - LOOKUP_TILES;
		for (var mask : this.window.values()) {
			if (mask.hasEdit && --skip < 0) this.pages.getAndMoveToLast(mask.key);
		}
		var jobs = new ArrayList<Page>();
		skip = centres - LOOKUP_TILES;
		for (var mask : this.window.values()) {
			if (!mask.hasEdit) continue;
			boolean keep = --skip < 0;
			if (this.pages.containsKey(mask.key)) continue;
			if (!keep) {
				jobs.add(mask);
				continue;
			}
			if (this.pages.size() == LOOKUP_TILES) this.evictLookup();
			this.require(pageBytes(words));
			var page = new Page(mask.x, mask.z, mask.key, words);
			Arrays.fill(page.bits, -1L);
			this.pages.put(page.key, page);
			this.retainedPages(this.pagePayload + page.payload());
			if (this.diagnostics) this.counters.phase.pageAllocations++;
			jobs.add(page);
		}
		if (this.diagnostics) this.counters.lookupLoads += jobs.size();
		this.generate(jobs, null);
		for (var page : jobs) {
			if (this.pages.get(page.key) != page) continue;
			this.lookupBytes += page.bytes();
			this.lookupPayload += page.payload();
		}
	}

	// Contact-only tiles may never be read. Keep a mask so a real hit, even one displaced
	// during prefetch, can serve all later contacts without another full render.
	private Page markWindow(int x, int z, int words) {
		long key = this.tileKey(x, z);
		Page page = this.window.getAndMoveToLast(key);
		if (page == null) {
			this.require(pageBytes(words));
			page = new Page((int) (key >> 32), (int) key, key, words);
			this.window.put(key, page);
			this.retainedPages(this.pagePayload + page.payload());
			if (this.diagnostics) this.counters.phase.pageAllocations++;
		}
		int slot = this.index(x, z);
		page.bits[slot >>> 6] |= 1L << slot;
		return page;
	}

	private void releaseWindow() {
		if (this.window == null) return;
		long payload = this.pagePayload;
		this.spare += pageBytes(0);
		for (var page : this.window.values()) {
			page.retirePrice("WINDOW_END");
			this.spare += page.bytes();
			payload -= page.payload();
		}
		this.window = null;
		this.recent = null;
		this.retainedPages(payload);
	}

	private void evictLookup() {
		var page = this.pages.removeFirst();
		if (this.window != null) {
			var mask = this.window.get(page.key);
			if (mask != null && !mask.ready && mask.failure == null && !mask.rejected) {
				mask.failure = page.failure;
				mask.rejected = page.rejected;
				if (page.ready) {
					mask.renderId = page.renderId;
					mask.price = page.price;
					page.price = null;
					int count = mask.count();
					this.require(heightBytes(count));
					mask.values = new float[count];
					int at = 0;
					for (int word = 0; word < mask.bits.length; word++) {
						for (long bits = mask.bits[word]; bits != 0; bits &= bits - 1) {
							mask.values[at++] = page.values[(word << 6) + Long.numberOfTrailingZeros(bits)];
						}
					}
					if (page.lightBits != null) {
						this.require(lightBytes(page.lightBits.length));
						mask.lightBits = page.lightBits.clone();
						this.retainedPages(this.pagePayload + (long) Long.BYTES * mask.lightBits.length);
					}
					mask.ready = true;
					this.retainedPages(this.pagePayload + (long) Float.BYTES * count);
				}
			}
		}
		if (this.recent == page) this.recent = null;
		page.retirePrice("LOOKUP_EVICTED");
		this.spare += page.bytes();
		this.lookupBytes -= page.bytes();
		this.lookupPayload -= page.payload();
		this.retainedPages(this.pagePayload - page.payload());
	}

	private Page page(int x, int z, boolean planning) {
		int tx = Math.floorDiv(x, this.size.size()), tz = Math.floorDiv(z, this.size.size());
		long key = ((long) tx << 32) | Integer.toUnsignedLong(tz);
		var directory = this.pages;
		if (this.materialPages != null) {
			var original = this.batchProfiles() ? this.pages.getAndMoveToLast(key) : this.pages.get(key);
			if (original != null && (original.rejected || original.failure != null
					|| original.ready && original.find(this.index(x, z)) >= 0)) {
				if (planning) return null;
				this.touch(original);
				return original;
			}
			if (this.lastMaterial != null && this.lastMaterial.key == key) {
				if (planning) return null;
				this.touch(this.lastMaterial);
				return this.lastMaterial;
			}
			directory = this.materialPages;
		}
		Page page = this.recent;
		if (page == null || page.key != key) {
			page = this.batchProfiles() && directory == this.pages ? directory.getAndMoveToLast(key) : directory.get(key);
			if (page == null && planning) {
				int words = Math.ceilDiv(this.size.size() * this.size.size(), Long.SIZE);
				// Includes both map directories during rehash, the page, mask, rank index and work list.
				if (this.materialPages == null && (this.planLimit != Long.MAX_VALUE || this.hybrid != null)
						&& !this.plan(plannedPage(words, this.hybrid != null && this.hybrid.light(key)))) return null;
				this.require(pageBytes(words));
				page = new Page(tx, tz, key, words);
				directory.put(key, page);
				this.retainedPages(this.pagePayload + page.payload());
				if (this.diagnostics) this.counters.phase.pageAllocations++;
			}
			this.recent = page;
		}
		if (page == null && this.window != null) {
			var mask = this.window.get(key);
			if (mask != null && (mask.rejected || mask.failure != null
					|| mask.ready && mask.find(this.index(x, z)) >= 0)) page = mask;
		}
		if (this.batchProfiles() && !planning && (page == null || page.ready && page.find(this.index(x, z)) < 0)) {
			page = this.recent = this.lookup(tx, tz, key);
		}
		if (page != null) this.touch(page);
		else this.touchUnplanned(key);
		return page;
	}

	boolean tracksDistinctTiles() { return this.tilePhases != null; }

	private void touchUnplanned(long key) {
		// A scalar read only needs a diagnostic key. An empty page would also interfere
		// with a later planned request for the same tile.
		if (!this.tracksDistinctTiles()) return;
		if (!this.tilePhases.containsKey(key)) {
			if (!this.report || this.spare < INDEX_ENTRY) {
				this.counters.incompleteDistinctCount = true;
				return;
			}
			this.spare -= INDEX_ENTRY;
			this.retainedIndex += INDEX_ENTRY;
		}
		this.countTile(key, false);
	}

	private void touch(Page page) {
		if (this.tracksDistinctTiles() && page.last != this.counters.phase) {
			page.last = this.counters.phase;
			this.countTile(page.key, this.materialPages != null);
		}
	}

	private void countTile(long key, boolean temporaryPage) {
		var previous = this.tilePhases.put(key, this.counters.phase);
		if (previous == null) {
			this.counters.distinctTiles++;
			// Until the batch drains, the existing page charge pays for this key.
			if (temporaryPage) this.pendingIndex += INDEX_ENTRY;
		}
		if (previous != this.counters.phase) this.counters.phase.distinctTiles++;
	}

	@Override public void request(int x, int z) {
		if (this.materialPages == null && (this.control instanceof PublicationProgress || this.live != null)) this.plannedCandidates++;
		if (this.diagnostics) this.counters.phase.candidates++;
		this.mark(x, z);
		this.mark(x, z - 1);
		this.mark(x - 1, z);
		this.mark(x + 1, z);
		this.mark(x, z + 1);
	}

	private void mark(int x, int z) {
		if (!addressable(x, z) || this.batchProfiles() && this.materialPages == null) return;
		Page page = this.page(x, z, true);
		if (page == null) return;
		int slot = this.index(x, z);
		if (this.materialPages == null && (this.planLimit != Long.MAX_VALUE || this.hybrid != null)
			&& (page.bits[slot >>> 6] & (1L << slot)) == 0 && !this.plan(Float.BYTES)) return;
		page.bits[slot >>> 6] |= 1L << slot;
	}

	private int index(int x, int z) {
		int side = this.size.size();
		return Math.floorMod(z, side) * side + Math.floorMod(x, side);
	}

	boolean certified(int tx, int tz) {
		int side = this.size.size(), border = this.size.border();
		int x = tx * side, z = tz * side;
		var box = new Bounds(x - border, z - border, x + side + border, z + side + border);
		return addressable(box.x0(), box.z0()) && addressable(box.x1() - 1, box.z1() - 1) && this.certifies.test(box);
	}

	@Override public void prepare() {
		if (this.geometry != null) this.outputCounts(new BlockCompositionAssembly.Planned(this.geometry, this.plannedCandidates));
		this.stage("GENERATE");
		if (this.batchProfiles()) {
			this.require(PROFILE_BUFFER + pageBytes(0));
			return;
		}
		this.generate(this.pages.values(), null);
		if (this.diagnostics || this.planLimit != Long.MAX_VALUE) {
			long permanent = this.counters.reservedBytes - this.spare - this.retainedIndex
				- this.counters.replayBytes - this.counters.dryBufferBytes;
			if (this.diagnostics) this.counters.permanentPageBytes = permanent;
			if (this.planLimit != Long.MAX_VALUE) this.counters.replayLimit = this.planLimit - permanent;
		}
	}

	@Override public void materialBatch(int[] coordinates, int used, Runnable read) {
		if (this.lastMaterial != null && !this.reachesLastMaterial(coordinates, used)) this.releaseMaterial();
		if (used == 0) {
			read.run();
			return;
		}
		if (this.diagnostics && this.batchProfiles() && this.profileWalk) this.counters.profileBatches++;
		long cached = this.lastMaterial == null ? 0 : this.lastMaterial.bytes();
		long permanent = this.pagePayload - this.lookupPayload - (this.lastMaterial == null ? 0 : this.lastMaterial.payload());
		long before = this.counters.reservedBytes - this.spare - cached - this.retainedIndex - this.lookupBytes
			- this.counters.replayBytes - this.counters.dryBufferBytes;
		try {
			this.require(768L);
			this.materialPages = new Long2ObjectLinkedOpenHashMap<>();
			this.recent = null;
			for (int i = 0; i < used; i += 2) this.request(coordinates[i], coordinates[i + 1]);
			int side = this.size.size();
			int tx = Math.floorDiv(coordinates[used - 2], side);
			int tz = Math.floorDiv(coordinates[used - 1], side);
			long key = ((long) tx << 32) | Integer.toUnsignedLong(tz);
			var tail = this.materialPages.get(key);
			this.generate(this.materialPages.values(), tail);
			if (this.diagnostics) {
				long pageBytes = cached + 768L;
				for (var page : this.materialPages.values()) pageBytes += page.bytes();
				this.counters.dryPagePeakBytes = Math.max(this.counters.dryPagePeakBytes, pageBytes);
			}
			read.run();
			if (this.measuring && this.control instanceof PublicationProgress) {
				this.consumedCandidates += used / 2;
				// Keep the long PLAN denominator even when the progress callback needs scaled ints.
				long scale = Math.max(1L, Math.ceilDiv(this.plannedCandidates, Integer.MAX_VALUE));
				int total = (int) Math.ceilDiv(this.plannedCandidates, scale);
				int done = this.consumedCandidates == this.plannedCandidates ? total : (int) (this.consumedCandidates / scale);
				PublicationProgress.report(this.control, PublicationProgress.Step.GENERATE, done, total);
			}
			if (this.prices != null && this.lastMaterial != null && (tail != null && tail.ready
					&& tail.values.length == side * side || this.lastMaterial.key != key)) {
				this.lastMaterial.retirePrice("MATERIAL_TAIL_REPLACED");
			}
			if (tail != null && tail.ready && tail.values.length == side * side) this.lastMaterial = tail;
			else if (this.lastMaterial != null && this.lastMaterial.key != key) this.lastMaterial = null;
		} finally {
			// The one retained tile and any surviving diagnostic keys cross batch boundaries.
			if (this.materialPages != null) {
				if (this.prices != null) for (Page page : this.materialPages.values()) {
					if (page != this.lastMaterial) page.retirePrice("BATCH_END");
				}
				this.materialPages = null;
				this.recent = null;
				this.retainedPages(permanent + this.lookupPayload + (this.lastMaterial == null ? 0 : this.lastMaterial.payload()));
				if (this.diagnostics) {
					this.counters.dryIndexBytes += this.pendingIndex;
					this.retainedIndex += this.pendingIndex;
					this.pendingIndex = 0;
				}
				this.spare = this.counters.reservedBytes - before - this.retainedIndex - this.lookupBytes
					- this.counters.replayBytes - this.counters.dryBufferBytes
					- (this.lastMaterial == null ? 0 : this.lastMaterial.bytes());
			}
		}
	}

	private void generate(Iterable<Page> pages, Page tail) {
		var jobs = new ArrayList<Page>();
		for (Page page : pages) {
			this.control.check();
			this.touch(page);
			try {
				if (!this.certified(page.x, page.z)) {
					page.rejected = true;
					if (this.diagnostics) this.counters.phase.uncertified++;
					continue;
				}
			} catch (CancellationException cancelled) {
				throw cancelled;
			} catch (RuntimeException failure) {
				page.failure = failure;
				continue;
			}
			int columns = page.count();
			if (this.hybrid != null && this.hybrid.light(page.key)) {
				this.require(lightBytes(page.bits.length));
				page.lightBits = new long[page.bits.length];
				this.retainedPages(this.pagePayload + (long) Long.BYTES * page.bits.length);
			}
			this.require(heightBytes(columns));
			page.columns = columns;
			jobs.add(page);
		}
		if (jobs.isEmpty()) return;
		long cache = this.materialPages == null ? 0 : this.lane.cacheBytes();
		long working = renderer(this.size.size(), this.lane, cache, this.hybrid != null);
		int lanes = 0;
		while (lanes < Math.min(this.rows.threads(), jobs.size())) {
			// Only a real renderer shortfall needs a new grant. Reuse the cache part of the
			// original lane allowance for material heights and the retained tile index.
			if (this.diagnostics && lanes == 0 && this.counters.firstRendererBytes == 0) {
				this.counters.firstRendererBytes = working;
				long spare = this.spare + this.retainedIndex;
				this.counters.firstRendererGrant = this.counters.reservedBytes
					+ (working > spare ? grant(working - spare + cache) : 0L);
			}
			if (!this.take(working, cache, lanes == 0)) break;
			lanes++;
			if (lanes == 1 && tail != null && tail.columns > 0) {
				long extra = Float.BYTES * ((long) this.size.size() * this.size.size() - tail.columns);
				if (this.batchProfiles() || extra <= this.spare + this.retainedIndex) {
					this.require(extra);
					Arrays.fill(tail.bits, -1L);
					tail.columns = tail.count();
				}
			}
		}
		for (var page : jobs) {
			page.values = new float[page.columns];
			this.retainedPages(this.pagePayload + (long) Float.BYTES * page.values.length);
		}
		if (this.diagnostics) this.counters.workers = Math.max(this.counters.workers, lanes);
		var workers = new Renderer[lanes];
		long start = this.diagnostics ? System.nanoTime() : 0;
		try {
			for (int lane = 0; lane < lanes; lane++) {
				this.control.check();
				if (this.shoreline) workers[lane] = this.shoreFactory.get();
				else workers[lane] = this.hybrid == null ? this.factory.get() : this.hybrid.worker(this.factory);
			}
			for (int base = 0; base < jobs.size(); base += lanes) {
				this.control.check();
				int first = base, count = Math.min(lanes, jobs.size() - base);
				if (this.prices != null) for (int i = 0; i < count; i++) {
					Page page = jobs.get(first + i);
					String path = this.materialPages != null ? "BATCH" : this.batchProfiles() ? "LOOKUP" : "PLAN";
					page.price = this.prices.plan(page, this.size.size(), path);
				}
				this.rows.forTasks(count, i -> {
					Page page = jobs.get(first + i);
					long cpu = this.diagnostics ? PublicationCounters.cpu() : 0;
					try {
						workers[i].generate(page, this::workerCheck);
						page.ready = true;
					} catch (CancellationException cancelled) {
						throw cancelled;
					} catch (RuntimeException failure) {
						// Speculation cannot advance a rejection past an earlier canonical column.
						page.failure = failure;
					} finally {
						if (this.diagnostics) page.cpu = PublicationCounters.cpu() - cpu;
					}
				});
				if (this.prices != null) for (int i = 0; i < count; i++) {
					Page page = jobs.get(first + i);
					if (page.ready) page.price.publish();
				}
				if (this.diagnostics) for (int i = 0; i < count; i++) {
					Page page = jobs.get(first + i);
					if (page.lightBits == null) {
						this.counters.phase.generated++;
						if (this.demand != null) page.renderId = this.demand.render(page.x, page.z, page.cpu);
					}
					this.counters.phase.generationCpuSeconds += page.cpu / 1e9;
					if (page.ready) this.counters.storedColumns += page.values.length;
				}
				if (!this.shoreline && this.materialPages == null && !this.batchProfiles()) {
					PublicationProgress.report(this.control, PublicationProgress.Step.GENERATE, first + count, jobs.size());
				}
			}
		} finally {
			for (Renderer worker : workers) if (worker != null) worker.close();
			if (this.diagnostics) this.counters.phase.generationWallSeconds += (System.nanoTime() - start) / 1e9;
		}
		// Workers and filter tables are now drained. Reuse the existing grant for ordered replay
		// pages instead of reserving both transient workspaces at once.
		this.spare += working * lanes;
	}

	private void workerCheck() {
		if (Thread.currentThread().isInterrupted()) throw new CancellationException("Placement generation interrupted");
		// A leaf cannot acknowledge a pause until it finishes the current tile.
		if (this.control instanceof LiveSolveControl live) live.checkpoint(false);
		else if (Thread.currentThread() == this.coordinator) this.control.check();
	}

	@Override public boolean finiteHeight(int x, int z) {
		boolean finite = this.finite(x, z);
		if (this.prices != null) this.prices.read(x, z, 2, finite ? 1.0 : Double.NaN);
		return finite;
	}

	private boolean finite(int x, int z) {
		long key = this.tileKey(x, z);
		Page page = this.batchProfiles() ? this.pages.getAndMoveToLast(key) : this.pages.get(key);
		if (this.batchProfiles()) this.recent = page;
		// One nonfinite core cell cancels the shortcut for this entire tile. Only an actual
		// ordered read at that cell may report the original missing-surface refusal.
		if (page == null || !page.ready || !page.allFinite) return Double.isFinite(readHeight(x, z, false));
		long start = this.demand != null && page.renderId > 0 ? PublicationCounters.cpu() : 0;
		var site = this.domain.exactSample(x, z);
		if (site == null || site.kind() != AdaptiveDrainage.Kind.OWNED) return false;
		this.control.check();
		this.touch(page);
		if (this.diagnostics) {
			var phase = this.counters.phase;
			phase.requests++;
			phase.hits++;
			phase.finiteHits++;
		}
		if (this.demand != null && page.renderId > 0) this.demand.cached(page.renderId, x, z, false, start);
		if (page.price != null) page.price.use(x, z);
		return true;
	}

	@Override public double height(int x, int z) {
		double value = this.readHeight(x, z, true);
		if (this.prices != null) this.prices.read(x, z, 1, value);
		return value;
	}

	@Override public double candidateHeight(int x, int z, Probe probe) {
		probe.pending = Double.NaN;
		double value = this.readHeight(x, z, false, probe);
		if (this.prices != null) this.prices.read(x, z, 3, value);
		return value;
	}

	@Override public void consumeCandidate(int x, int z, double blocks) {
		this.hybrid.consume(x, z, blocks);
	}

	private double readHeight(int x, int z, boolean numeric) {
		return this.readHeight(x, z, numeric, null);
	}

	private double readHeight(int x, int z, boolean numeric, Probe probe) {
		var site = this.domain.exactSample(x, z);
		if (site == null || site.kind() != AdaptiveDrainage.Kind.OWNED) return Double.NaN;
		this.control.check();
		if (!addressable(x, z)) return Double.NaN;
		var phase = this.counters.phase;
		if (this.diagnostics) phase.requests++;
		if (this.materialColumns != null) this.prefetchMaterial(x, z);
		Page page = this.page(x, z, false);
		if (page != null) {
			if (page.failure != null) throw page.failure;
			if (page.rejected) {
				if (this.diagnostics) phase.hits++;
				return Double.NaN;
			}
			if (page.ready) {
				long start = this.demand != null && page.renderId > 0 ? PublicationCounters.cpu() : 0;
				int at = page.find(this.index(x, z));
				if (at >= 0) {
					if (this.diagnostics) {
						phase.hits++;
						phase.sparseHits++;
					}
					float raw = page.values[at];
					if (!Float.isFinite(raw)) {
						throw new AdaptiveDrainage.Refusal(AdaptiveDrainage.Reason.MISSING_SURFACE,
							"Nonfinite filtered native terrain at " + x + ", " + z);
					}
					double value = this.accept(page, this.index(x, z), x, z, raw, numeric, probe);
					if (this.demand != null && page.renderId > 0) {
						this.demand.cached(page.renderId, x, z, numeric || probe != null, start);
					}
					return value;
				}
			}
		}
		if (this.batchProfiles()) throw new IllegalStateException("missing bounded publication page");
		if (this.hybrid != null) {
			long key = this.tileKey(x, z);
			if (this.hybrid.light(key)) {
				if (page == null && !this.hybrid.certified(key, this)) return Double.NaN;
				Page patch = this.hybrid.patch(x, z, this.control::check, this.diagnostics ? phase : null);
				int index = HybridPublication.patchIndex(x, z);
				float raw = patch.values[index];
				if (!Float.isFinite(raw)) {
					throw new AdaptiveDrainage.Refusal(AdaptiveDrainage.Reason.MISSING_SURFACE,
						"Nonfinite light placement at " + x + ", " + z);
				}
				return this.accept(patch, index, x, z, raw, numeric, probe);
			}
		}
		if (!this.diagnostics) return this.scalar.height(x, z);
		this.loading = this.generated = false;
		double value = this.scalar.height(x, z);
		if (!this.loading) phase.hits++;
		if (this.generated) {
			phase.generationWallSeconds += (System.nanoTime() - this.generationStart) / 1e9;
			phase.generationCpuSeconds += (PublicationCounters.cpu() - this.cpuStart) / 1e9;
		}
		return value;
	}

	private double accept(Page page, int index, int x, int z, float raw, boolean numeric, Probe probe) {
		if (page.price != null) page.price.use(x, z);
		double blocks = raw * this.units;
		if (this.shoreline && this.diagnostics && !page.consumed) {
			page.consumed = true;
			this.counters.phase.consumedTiles++;
		}
		if (page.lightBits != null && (page.lightBits[index >>> 6] & (1L << index)) != 0) {
			if (numeric) this.hybrid.consume(x, z, blocks);
			else if (probe != null) probe.pending = blocks;
		}
		return blocks;
	}

	private boolean scalarAdmission(Bounds bounds) {
		if (!this.diagnostics) return this.certifies.test(bounds);
		this.loading = true;
		this.counters.phase.misses++;
		if (!this.certifies.test(bounds)) {
			this.counters.phase.uncertified++;
			return false;
		}
		this.counters.phase.generated++;
		this.generated = true;
		this.generationStart = System.nanoTime();
		this.cpuStart = PublicationCounters.cpu();
		return true;
	}

	String metrics() { return this.counters.json(); }

	@Override public void close() {
		if (this.closed) return;
		this.closed = true;
		try {
			this.releaseReplay();
			this.releaseMaterialView();
			if (this.hybrid != null) {
				this.hybrid.close();
				this.hybrid = null;
			}
			if (this.placement != null) this.placement.close();
			if (this.demand != null) this.demand.close();
			this.pages.clear();
			this.window = null;
			this.materialColumns = null;
			this.materialIndex = null;
			this.lastMaterial = this.recent = null;
			if (this.diagnostics) this.counters.stage(null);
		} finally {
			// clear() retains the map's backing arrays across the exit heap check.
			// The completed counters no longer need the keys, even on exceptional close.
			this.tilePhases = null;
			if (this.live != null) {
				this.live.forEach(this.lease::retire);
				this.live.clear();
			}
			if (this.memoryMetrics) System.err.println("RTF_SURVEY_MEMORY " + this.metrics());
			if (this.materialPayload > 0) this.memory.handoff(0, this.control::cancelled);
			else this.memory.release();
		}
		if (this.report) System.err.println((this.shoreline ? "RTF_PLACEMENT " : "RTF_PUBLICATION ") + this.metrics());
	}

	/** One immutable rank index and one packed raw float per requested tile column. */
	static final class Page {
		final int x, z;
		final long key;
		final long[] bits;
		long[] lightBits;
		private final int[] offsets;
		int columns, renderId;
		UnitPriceTrace.Image price;

		void retirePrice(String reason) {
			if (this.price != null) this.price.retire(reason);
		}
		float[] values;
		boolean rejected, ready, allFinite, hasEdit, consumed;
		long cpu;
		PublicationCounters.Phase last;
		RuntimeException failure;

		Page(int x, int z, long key, int words) {
			this.x = x;
			this.z = z;
			this.key = key;
			this.bits = new long[words];
			this.offsets = new int[words];
		}

		long bytes() {
			return pageBytes(this.bits.length) + (this.values == null ? 0 : heightBytes(this.values.length))
				+ (this.lightBits == null ? 0 : lightBytes(this.lightBits.length));
		}

		// The grant also covers headers, maps and rehash space. Credit only arrays we actually hold.
		long payload() {
			return (long) Long.BYTES * this.bits.length + (long) Integer.BYTES * this.offsets.length
				+ (this.lightBits == null ? 0 : (long) Long.BYTES * this.lightBits.length)
				+ (this.values == null ? 0 : (long) Float.BYTES * this.values.length);
		}

		int count() {
			int n = 0;
			for (int i = 0; i < this.bits.length; i++) {
				this.offsets[i] = n;
				n += Long.bitCount(this.bits[i]);
			}
			return n;
		}

		int find(int index) {
			int word = index >>> 6;
			long mask = this.bits[word], bit = 1L << index;
			return (mask & bit) == 0 ? -1 : this.offsets[word] + Long.bitCount(mask & (bit - 1));
		}
	}

	private static final class Worker implements Renderer {
		private final WorldFilters filters;
		private final TileGenerator generator;
		private final FluvialOverlay overlay;

		Worker(GeneratorContext context, FluvialOverlay overlay, NativeAdaptivePlacementBase.Layout layout, WorldFilters filters) {
			this.filters = filters;
			this.generator = new TileGenerator(context.generator.getHeightmap(), this.filters,
				layout.tileSize(), layout.borderChunks(), layout.batchCount());
			this.overlay = overlay;
		}

		@Override public void generate(Page page, Runnable check) {
			var cost = page.price == null ? null : new TileCost();
			try (var tile = this.generator.generatePlacementBase(page.x, page.z, this.overlay, check, cost)) {
				if (cost != null) page.price.full(cost);
				Size size = tile.getBlockSize();
				var cells = tile.getBacking();
				int at = 0;
				for (int word = 0; word < page.bits.length; word++) {
					if ((word & 63) == 0) check.run();
					for (long bits = page.bits[word]; bits != 0; bits &= bits - 1) {
						int i = (word << 6) + Long.numberOfTrailingZeros(bits);
						int x = size.border() + i % size.size(), z = size.border() + i / size.size();
						page.values[at++] = cells[size.indexOf(x, z)].height;
					}
				}
				// Finite floats scaled by the integral world height always fit in a double.
				// Retain just the conjunction for the valley rays beyond the sparse footprint.
				for (int z = 0; z < size.size(); z++) {
					check.run();
					int start = size.indexOf(size.border(), z + size.border());
					for (int x = 0; x < size.size(); x++) {
						if (!Float.isFinite(cells[start + x].height)) return;
					}
				}
				page.allFinite = true;
			}
		}

		@Override public void close() {
			// The heightmap and its continent belong to the still-live preparation.
			this.filters.close();
		}
	}
}
