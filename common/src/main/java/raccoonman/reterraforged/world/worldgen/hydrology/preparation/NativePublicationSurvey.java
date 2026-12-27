package raccoonman.reterraforged.world.worldgen.hydrology.preparation;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.ByteBuffer;
import java.nio.channels.ClosedByInterruptException;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.List;
import java.util.Objects;
import java.util.concurrent.CancellationException;
import java.util.function.IntBinaryOperator;
import java.util.function.Predicate;
import java.util.function.Supplier;

import it.unimi.dsi.fastutil.longs.Long2ObjectLinkedOpenHashMap;
import it.unimi.dsi.fastutil.longs.Long2ObjectOpenHashMap;
import raccoonman.reterraforged.world.worldgen.GeneratorContext;
import raccoonman.reterraforged.world.worldgen.WorldFilters;
import raccoonman.reterraforged.world.worldgen.cell.fluvial.FluvialOverlay;
import raccoonman.reterraforged.world.worldgen.densityfunction.tile.Size;
import raccoonman.reterraforged.world.worldgen.densityfunction.tile.generation.PlacementChunks;
import raccoonman.reterraforged.world.worldgen.densityfunction.tile.generation.PlacementHeights;
import raccoonman.reterraforged.world.worldgen.densityfunction.tile.generation.TileCost;
import raccoonman.reterraforged.world.worldgen.densityfunction.tile.generation.TileGenerator;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.AdaptiveDrainage;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.AdaptiveDrainage.Bounds;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.AdaptiveLakeShore.OwnedBase;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.AdaptiveLakeShore.SeedPlan;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.AdaptiveSamplingRows;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.BlockCompositionAssembly;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.BlockFacts;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.ChangeSet;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.FluvialReader;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.LakeShoreReach;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.LiveSolveControl;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.PublicationProgress;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.PublicationColumns;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.RowParallel;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.SolveControl;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.SurfaceView;

/** One immutable placement view. Only the owner touches domain samples, admission and stage state. */
final class NativePublicationSurvey implements BlockCompositionAssembly.Replay, BlockCompositionAssembly.MaterialPlan,
		BlockFacts.MaterialLease, AutoCloseable {
	private static final int MAX_BLOCK = (1 << 24) - 1;
	private static final long INDEX_ENTRY = 128L;
	private static final int LOOKUP_TILES = 16;
	// Progress comes from the coordinator between drained runs. Few runs, so few waits for their slowest page.
	private static final int GENERATE_REPORTS = 24;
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
	private Long2ObjectLinkedOpenHashMap<Page> pages = new Long2ObjectLinkedOpenHashMap<>();
	private Long2ObjectLinkedOpenHashMap<Page> materialPages;
	private final PublicationCounters counters = new PublicationCounters();
	private final Thread coordinator = Thread.currentThread();
	private final boolean report = Boolean.getBoolean("rtf.fluvial.publicationMetrics");
	private final boolean memoryMetrics = Boolean.getBoolean("rtf.fluvial.memoryMetrics");
	private final boolean diagnostics = this.report || this.memoryMetrics;
	private GeneratorContext context;
	private NativeAdaptivePlacementBase.Layout layout;
	private NativeAdaptivePlacementBase placement;
	private PublicationHeightCache shorePages;
	private FinalBases finalBases;
	private NativeFiniteEvidence finiteEvidence;
	private FiniteProofKey finiteKey;
	private ChangeSet.Lease finiteLease;
	private RawHeightPages.Access finiteSource;
	private int finiteCapacity;
	private int finiteX, finiteZ, finiteRender;
	private boolean resolving, measuredMaterial, ownedTiles;
	private LightFiniteEvidence rays;
	private Runnable raysWithdrawn;
	private PageMeter meter;

	/** Optional, coordinator-only attribution. No second copy of the page or consumption set. */
	record PageEvents(PreparationMetrics.PageVolumes volumes, PreparationMetrics.PageCost costs) {}

	void observePages() {
		if (this.meter == null) this.meter = new PageMeter();
	}

	PageEvents drainPages(PreparationMetrics.WorkSample sample) {
		if (this.meter == null) throw new IllegalStateException("Publication page observation disabled");
		return this.meter.drain(sample);
	}

	private static final class PageMeter {
		private long filtered, present, tiles, misses, compositions, composeOnly;
		private long sequence, phase = 1;
		// The native scalar LRU holds at most LOOKUP_TILES. A new physical
		// generation is always charged, even for the same coordinates.
		private final long[] scalarKeys = new long[LOOKUP_TILES];
		private int scalarSize;
		private BlockFacts.ColumnIndex input;
		private int row = -1, next, end;
		private long rebuiltRows;
		private boolean acquired;

		void nextStage() {
			this.phase++;
			this.scalarSize = 0;
		}

		void startMaterial(List<BlockFacts.Column> columns) {
			this.input = columns instanceof BlockFacts.ColumnIndex index ? index : null;
			this.end = columns.size();
			this.next = 0;
			this.row = -1;
			this.rebuiltRows = 0;
			this.acquired = false;
		}

		// The material pass reads an edit first and only then its missing contacts.
		// For external input, only iteration advances currentRow; never fetch another page here.
		void materialRead(int x, int z, BlockFacts.MaterialView view) {
			int i;
			if (view != null) i = view.currentRow();
			else {
				if (this.input == null) return;
				while (this.next < this.end && !this.input.overridesPlacement(this.next)) this.next++;
				i = this.next;
				if (i == this.end || this.input.x(i) != x || this.input.z(i) != z) return;
				this.next++;
			}
			if (i != this.row) {
				this.row = i;
				this.acquired = false;
			}
		}

		void acquired() {
			if (this.row >= 0 && !this.acquired) {
				this.rebuiltRows++;
				this.acquired = true;
			}
		}

		void composed(int size) {
			this.compositions += size;
			this.composeOnly += size - this.rebuiltRows;
			this.rebuiltRows = 0;
			this.row = -1;
			this.input = null;
		}

		void miss() {
			this.tiles++;
			this.misses++;
			this.acquired();
		}

		void page(Page page, long before, boolean height) {
			// Material lookahead was triggered by this packet of ordered centres.
			// Attribute each physical load to its first user, including a displaced page.
			boolean loaded = page.generation > before || page.prefetched;
			page.prefetched = false;
			if (page.lightBits != null) {
				if (loaded) this.acquired();
				return;
			}
			if (page.countedPhase != this.phase) {
				page.countedPhase = this.phase;
				if (loaded) this.miss();
				else this.tiles++;
			}
			if (height) {
				this.filtered++;
				if (!loaded) this.present++;
			}
		}

		void scalar(long key, boolean loaded, boolean height) {
			if (height) {
				this.filtered++;
				if (!loaded) this.present++;
			}
			int i = 0;
			while (i < this.scalarSize && this.scalarKeys[i] != key) i++;
			if (loaded) this.miss();
			else if (i == this.scalarSize) this.tiles++;
			if (i == this.scalarSize && this.scalarSize < this.scalarKeys.length) this.scalarSize++;
			i = Math.min(i, this.scalarKeys.length - 1);
			System.arraycopy(this.scalarKeys, 0, this.scalarKeys, 1, i);
			this.scalarKeys[0] = key;
		}

		PageEvents drain(PreparationMetrics.WorkSample sample) {
			var volumes = new PreparationMetrics.PageVolumes(sample, -1, this.filtered, -1, this.compositions, this.tiles, -1, -1);
			var costs = new PreparationMetrics.PageCost(sample, -1, -1, -1, this.present, -1, -1, this.composeOnly, this.misses, -1);
			this.filtered = this.present = this.tiles = this.misses = this.compositions = this.composeOnly = 0;
			this.nextStage();
			return new PageEvents(volumes, costs);
		}
	}

	private OwnedBase scalar;
	private FluvialOverlay overlay;
	private HybridPublication hybrid;
	private boolean levelBanks;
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
	/** The open HeldHeights, and the bytes of the credit that they stand for. */
	private LentHeights heights;
	private long lent;
	private long pagePayload, materialPayload, replayPayload;
	private boolean closed;
	private long planLimit;
	/** Optional bytes that raised planLimit for the plan in progress, and the replay limit for the recording in progress. */
	private long planExtension, replayExtension;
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
		return workingBytes(layout.blocks(), nativeLane(tileBytes, layout), true, hybrid)
			+ (hybrid ? HybridPublication.extraBytes(layout) : 0);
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
		return pages + replay + dry + firstLane(side, nativeLane(tileBytes, layout), hybrid) + grant(1) - 1
			+ (hybrid ? HybridPublication.extraBytes(layout) : 0);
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
			prices == null ? new HeightWorkers(context, overlay, layout)
				: () -> new Worker(context, overlay, layout, prices.filters(context)), null);
		this.context = context;
		this.layout = layout;
		this.prices = prices;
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

				@Override public BlockFacts.Segment shared() {
					control.check();
					try {
						this.grow(length);
					} catch (IOException failure) {
						throw failed(failure);
					}
					return new BlockFacts.Segment() {
						@Override public void write(long offset, ByteBuffer page) { this.transfer(offset, page, true); }
						@Override public void read(long offset, ByteBuffer page) { this.transfer(offset, page, false); }

						private void transfer(long offset, ByteBuffer page, boolean write) {
							java.util.Objects.checkFromIndexSize(offset, page.remaining(), length);
							try {
								move(offset, page, write);
							} catch (ClosedByInterruptException interrupted) {
								var cancelled = new CancellationException("Publication material I/O was interrupted");
								cancelled.initCause(interrupted);
								throw cancelled;
							} catch (IOException failure) {
								throw failed(failure);
							}
						}
					};
				}

				private void transfer(long offset, ByteBuffer page, boolean write) {
					java.util.Objects.checkFromIndexSize(offset, page.remaining(), length);
					control.check();
					try {
						if (write && page.hasRemaining()) this.grow(offset + page.remaining());
						move(offset, page, write);
					} catch (IOException failure) {
						throw failed(failure);
					}
				}

				// A retry can reuse the old prefix. Recheck the remaining growth once,
				// at the first write that would actually extend this attempt's file.
				private void grow(long end) throws IOException {
					if (end <= this.writable) return;
					this.writable = scratch.file.size();
					if (end <= this.writable) return;
					if (!scratch.canWrite(length - this.writable)) {
						throw new IOException("Insufficient scratch space for publication material");
					}
					this.writable = length;
				}
			};
		}

		private void move(long offset, ByteBuffer page, boolean write) throws IOException {
			while (page.hasRemaining()) {
				int n = write ? this.scratch.file.write(page, offset) : this.scratch.file.read(page, offset);
				if (n <= 0) throw new IOException("Incomplete publication material segment");
				offset += n;
			}
		}

		private static UncheckedIOException failed(IOException failure) {
			return new UncheckedIOException("Publication material segment", failure);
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

	@Override public RowParallel materialWorkers() { return this.rows; }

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
		try {
			this.reservePart(part, bytes);
		} catch (LandmassPreparation.HeapRefusal refused) {
			// The loans stay as long as the account has room for both.
			if (!this.recallOptional()) throw refused;
			this.reservePart(part, bytes);
		}
	}

	/** Loans of optional credit that the account could have reclaimed for the request. False when there are none. */
	private boolean recallOptional() {
		if (this.spare >= this.optionalGrants || this.rays == null && this.heights == null) return false;
		if (this.rays != null) this.withdrawRays();
		if (this.heights != null) this.heights.withdraw();
		return true;
	}

	private void reservePart(String part, long bytes) {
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
		if ((mayBind || this.planExtension != 0) && !(counts instanceof BlockCompositionAssembly.Finished)) {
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
		if (required && bytes > this.spare && this.rays != null) this.recallRays(bytes);
		if (required && bytes > this.spare && this.heights != null) this.heights.withdraw();
		if (bytes > this.spare && this.retainedIndex != 0) this.discardIndex();
		if (this.diagnostics && required) {
			long needed = this.counters.reservedBytes - this.spare - this.retainedIndex + bytes;
			this.counters.mandatoryPeak = Math.max(this.counters.mandatoryPeak, needed);
		}
		if (bytes > this.spare) {
			long grant = grant(bytes - this.spare + cache);
			if (this.diagnostics && required) this.counters.refusedGrant = this.counters.reservedBytes + grant;
			if (!this.reserveGrant(grant, required)) {
				if (this.heights != null) {
					this.heights.withdraw();
					return this.take(bytes, cache, required);
				}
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

	/** The evidence only borrowed its room, so no mandatory grant may be larger for it. Its squares can be decided again. */
	private void recallRays(long bytes) {
		this.rays.release();
		if (bytes > this.spare) this.withdrawRays();
	}

	private void withdrawRays() {
		this.raysWithdrawn.run();
		this.rays.close();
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

	/** Bind the already funded shore view before the first seed. The caller owns the
	 * epoch, retention plan and shared pool. No FINAL or Q4 view may borrow them. */
	void bindShore(RawHeightPages.Access filtered, HeightRetentionPlan frozen) {
		this.bindShore(new PublicationHeightCache(filtered, frozen, this.overlay, this.layout));
	}

	void bindShore(PublicationHeightCache pages) {
		if (this.closed || this.context == null || this.shoreline || this.shorePages != null
				|| this.hybrid != null || this.finiteKey != null || this.finalBases != null || !this.pages.isEmpty()) {
			throw new IllegalStateException("Bind SHORE before planning");
		}
		pages.require(this.overlay, this.layout, this.units);
		this.shorePages = pages;
	}

	@FunctionalInterface
	interface RetainBase {
		boolean retain(HeightRetentionPlan plan, int x, int z, double blocks);
	}

	/** Borrow the owner's FINAL block view. Only the owner can pin or publish pool slots. */
	private record FinalBases(RawHeightPages.Access access, HeightRetentionPlan plan, OwnedBase read, RetainBase write) {
		void requireSameView(ChangeSet.Lease lease, SurfaceView.Key filtered) {
			if (this.access.epoch != lease || !this.access.source.context().equals(filtered.context())
					|| this.access.source.pageGeneration() != filtered.pageGeneration()) {
				throw new IllegalArgumentException("Different FINAL height views");
			}
		}
	}

	void bindFinalBase(RawHeightPages.Access access, HeightRetentionPlan plan, OwnedBase read, RetainBase write) {
		access.check();
		var key = access.source;
		if (this.closed || this.layout == null || this.shoreline || this.shorePages != null || this.finalBases != null
				|| !this.pages.isEmpty() || this.resolving || key.context().stage() != SurfaceView.Stage.FINAL
				|| key.layer() != SurfaceView.Layer.PUBLICATION_BASE || key.unit() != SurfaceView.Unit.BLOCKS_DOUBLE
				|| !key.context().layout().equals(this.layout.toString()) || key.context().halo() != this.size.border()
				|| key.revision().identity().terrain().scaleBits() != Double.doubleToRawLongBits(this.units)) {
			throw new IllegalArgumentException("Expected the current FINAL block view");
		}
		var bases = new FinalBases(access, plan, read, write);
		if (this.finiteKey != null) bases.requireSameView(this.finiteLease, this.finiteKey.surface());
		this.finalBases = bases;
	}

	/** Optional grant outside the survey window. One map entry and one mask per page,
	 * one transient mask (including the zero-capacity case), and one FULL fallback.
	 * The renderer uses the same first-lane working grant as an ordinary lookup. */
	static long finiteEvidenceBytes(NativeAdaptivePlacementBase.Layout layout, int capacity) {
		if (capacity < 0) throw new IllegalArgumentException("Negative evidence capacity");
		int side = layout.blocks().size();
		int words = Math.ceilDiv(side * side, Long.SIZE);
		return 4096L + (capacity + 1L) * (512L + lightBytes(words)) + pageBytes(words) + heightBytes((long) side * side);
	}

	void bindFinite(RawHeightPages.Access filtered, String ownership, int pageCapacity) {
		filtered.check();
		this.bindFinite(filtered.epoch, filtered.source, ownership, pageCapacity);
		this.finiteSource = filtered;
	}

	/** The owner grants the evidence directory, masks and a temporary full core.
	 * The actual full renderer borrows the survey's ordinary drained lane. */
	void bindFinite(ChangeSet.Lease epoch, SurfaceView.Key surface, String ownership, int pageCapacity) {
		if (this.closed || this.context == null || this.shoreline || this.shorePages != null || pageCapacity < 0
				|| surface.context().stage() != SurfaceView.Stage.FINAL || !this.pages.isEmpty() || this.resolving) {
			throw new IllegalStateException("Bind finite evidence to the initial FINAL view");
		}
		if (this.finalBases != null) this.finalBases.requireSameView(epoch, surface);
		var key = FiniteProofKey.capture(surface, this.layout, ownership, this.context);
		if (this.finiteKey != null) {
			if (this.finiteEvidence == null || this.finiteLease != epoch || this.finiteCapacity != pageCapacity
					|| !this.finiteEvidence.matches(key)) throw new IllegalStateException("Different FINAL view");
			return;
		}
		var proof = new FilterFiniteProof(key, this.context, this.overlay);
		this.finiteEvidence = NativeFiniteEvidence.open(key, epoch, proof, this.domain, this.certifies,
			this::renderFinite, this.control, pageCapacity);
		this.finiteKey = key;
		this.finiteLease = epoch;
		this.finiteCapacity = pageCapacity;
	}

	private void checkBinding() {
		if (this.shorePages != null) this.shorePages.check();
		if (this.finiteSource != null) this.finiteSource.check();
		if (this.finalBases != null) this.finalBases.access.check();
		if (this.finiteEvidence == null) return;
		// Layout, overlay and ownership never change inside a survey. Avoid rehashing
		// the registry on each material batch. Inputs.current detects registrations.
		var current = this.finiteKey;
		if (!current.inputs().current(this.context.generator.getHeightmap(), this.context.preset.filters())) {
			current = FiniteProofKey.capture(current.surface(), this.layout, current.ownership(), this.context);
		}
		if (!this.finiteEvidence.matches(current)) {
			this.finiteEvidence.close();
			this.finiteEvidence = null;
		}
	}

	NativeFiniteEvidence.Counts finiteCounts() {
		return this.finiteEvidence == null ? null : this.finiteEvidence.counts();
	}

	/** Only the first unresolved request renders. This is a FULL nonnumeric
	 * read: the temporary page never enters the numeric placement union. */
	private void renderFinite(Page page, Runnable check) {
		long working = this.lane.totalBytes() - this.lane.cacheBytes();
		this.require(working);
		try (Renderer worker = this.factory.get()) {
			if (this.prices != null) page.price = this.prices.plan(page, this.size.size(), "FINITE");
			if (this.meter != null) this.meter.miss();
			long start = this.diagnostics ? PublicationCounters.cpu() : 0;
			long wall = this.diagnostics ? System.nanoTime() : 0;
			worker.generate(page, check);
			if (this.diagnostics) {
				long cpu = PublicationCounters.cpu() - start;
				this.counters.phase.generated++;
				this.counters.phase.misses++;
				this.counters.phase.generationCpuSeconds += cpu / 1e9;
				this.counters.phase.generationWallSeconds += (System.nanoTime() - wall) / 1e9;
				this.finiteRender = this.demand == null ? -1 : this.demand.render(page.x, page.z, cpu);
			}
			if (page.price != null) {
				page.price.publish();
				page.price.use(this.finiteX, this.finiteZ);
			}
		} finally {
			this.spare += working;
			page.retirePrice("FINITE_MASK");
		}
	}

	void enableHybrid(GeneratorContext context, FluvialReader reader) { this.enableHybrid(context, reader, false); }

	/**
	 * A LIGHT tile that certifies does not accept as a whole is left out, or with natural courses read column by column.
	 * Their rivers may also stand level with a bank.
	 */
	void enableHybrid(GeneratorContext context, FluvialReader reader, boolean naturalCourses) {
		if (this.shorePages != null || this.shoreline) throw new IllegalStateException("SHORE cannot become FINAL");
		this.hybrid = new HybridPublication(context, this.overlay, reader, this.size.size(), this, this.control,
			naturalCourses ? (AdaptiveSamplingRows) this.domain : null);
		this.levelBanks = naturalCourses;
		this.hybrid.pricing(this.prices);
		this.setLimits(this.memory.surveyLimit());
		this.trace("FINAL");
	}

	/**
	 * The owner states that certifies accepts a tile only when the domain owns every column of it, with a finite native
	 * height and runoff. A read there cannot be declined or refused by the domain, so its sample tells nothing new.
	 */
	void certifiedOwnership() { this.ownedTiles = true; }

	@Override public RayEvidence rayEvidence(long fixedBytes, long laneBytes, Runnable withdrawn) {
		// A price trace lists every request in its own order, and a bounded survey replaces its pages while it reads.
		if (!this.ownedTiles || this.hybrid == null || this.batchProfiles() || this.prices != null || this.rays != null) return null;
		var frame = this.hybrid.provableFrame();
		if (frame == null) return null;
		var grid = LightFiniteEvidence.Grid.of(frame, this.size.size());
		long shared = Math.addExact(fixedBytes, Math.addExact(grid.tileBytes(), grid.squareBytes()));
		int lanes = this.rows.threads();
		long bytes = Math.addExact(shared, lanes * Math.addExact(laneBytes, LightFiniteEvidence.Grid.laneBytes()));
		// The drained renderer's credit covers this. Only a survey that has spent it on replay asks for more.
		if (!this.take(bytes, 0, false)) return null;
		try {
			this.raysWithdrawn = Objects.requireNonNull(withdrawn);
			return this.rays = new LightFiniteEvidence(this.context.generator.getHeightmap(), grid, this.rows, this.control, lanes,
				new RayOwner(bytes));
		} finally {
			if (this.rays == null) this.spare += bytes;
		}
	}

	/** The pages of an unbounded plan do not change after their generation. The pages of a material batch are complete before
	 * its callback runs, so inside the callback a peek also finds those. */
	@Override public HeldHeights heldHeights(long fixedBytes, long laneBytes, Runnable withdrawn) {
		if (this.hybrid == null || this.batchProfiles() || this.prices != null || this.heights != null) return null;
		int lanes = this.rows.threads();
		long bytes = Math.addExact(fixedBytes, Math.multiplyExact(lanes, laneBytes));
		if (lanes < 2 || bytes > this.spare) return null;
		return this.heights = new LentHeights(bytes, lanes, Objects.requireNonNull(withdrawn));
	}

	private final class LentHeights implements HeldHeights {
		private final long bytes;
		private final int lanes;
		private final Runnable withdrawn;

		LentHeights(long bytes, int lanes, Runnable withdrawn) {
			this.bytes = bytes;
			this.lanes = lanes;
			this.withdrawn = withdrawn;
			spare -= bytes;
			lent += bytes;
		}

		@Override public RowParallel rows() { return NativePublicationSurvey.this.rows; }
		@Override public int lanes() { return this.lanes; }

		@Override public double peek(int x, int z) {
			long key = tileKey(x, z);
			double value = this.peek(pages.get(key), x, z);
			if (materialPages == null || !Double.isNaN(value)) return value;
			return this.peek(lastMaterial != null && lastMaterial.key == key ? lastMaterial : materialPages.get(key), x, z);
		}

		private double peek(Page page, int x, int z) {
			if (page == null || !page.ready || page.rejected || page.failure != null) return Double.NaN;
			int at = page.find(index(x, z));
			return at < 0 || page.coastal || !Float.isFinite(page.values[at]) ? Double.NaN : page.values[at] * units;
		}

		void withdraw() {
			this.withdrawn.run();
			this.close();
		}

		@Override public void close() {
			if (heights != this) return;
			heights = null;
			lent -= this.bytes;
			spare += this.bytes;
		}
	}

	/** Every column of a held page passed certifies with its whole tile, unless the page is at the coast. */
	private boolean ownedPage(int x, int z) {
		if (!this.ownedTiles) return false;
		long key = this.tileKey(x, z);
		Page page = this.recent;
		if (page != null && page.key == key) return page.ready && !page.coastal;
		page = this.pages.get(key);
		return page != null && page.ready && !page.coastal;
	}

	private boolean ownedColumn(int x, int z) {
		var site = this.domain.exactSample(x, z);
		return site != null && site.kind() == AdaptiveDrainage.Kind.OWNED;
	}

	private final class RayOwner implements LightFiniteEvidence.Owner {
		private long bytes;

		RayOwner(long bytes) { this.bytes = bytes; }

		@Override public boolean restore(long added) {
			if (!take(added, 0, false)) return false;
			this.bytes += added;
			return true;
		}

		@Override public void released(long dropped) {
			this.bytes -= dropped;
			spare += dropped;
		}

		@Override public void current() {
			if (finiteKey == null) return;
			finiteLease.revision();
			if (finiteSource != null) finiteSource.check();
		}

		@Override public LightFiniteEvidence.Tile tile(int tileX, int tileZ) {
			long key = (long) tileX << 32 | Integer.toUnsignedLong(tileZ);
			Page page = pages.get(key);
			// The demand trace lists each read of a rendered tile.
			if (page != null && page.ready && page.allFinite && !page.coastal && (demand == null || page.renderId == 0)) {
				return LightFiniteEvidence.Tile.COMPLETE;
			}
			if (!hybrid.light(key) || page != null && (page.rejected || page.failure != null)) return LightFiniteEvidence.Tile.ORDERED;
			try {
				if (page != null && page.ready ? !page.coastal : certified(tileX, tileZ)) return LightFiniteEvidence.Tile.LIGHT;
				return hybrid.coast(key, NativePublicationSurvey.this) != null ? LightFiniteEvidence.Tile.COAST
					: LightFiniteEvidence.Tile.ORDERED;
			} catch (CancellationException cancelled) {
				throw cancelled;
			} catch (RuntimeException repeated) {
				// The first ordered read of the tile repeats this call and reports it.
				return LightFiniteEvidence.Tile.ORDERED;
			}
		}

		@Override public boolean land(int x, int z) {
			var coast = hybrid.coast(tileKey(x, z), NativePublicationSurvey.this);
			return coast != null && coast.land(x, z);
		}

		@Override public void requests(long light, long complete) {
			if (!diagnostics) return;
			counters.phase.requests += light + complete;
			counters.phase.finiteHits += light + complete;
			counters.phase.hits += complete;
		}

		@Override public void read(int tileX, int tileZ) {
			long key = (long) tileX << 32 | Integer.toUnsignedLong(tileZ);
			Page page = pages.get(key);
			if (page == null) {
				touchUnplanned(key);
				return;
			}
			touch(page);
			if (meter != null && page.ready) meter.page(page, meter.sequence, false);
		}

		@Override public void closed(LightFiniteEvidence evidence) {
			rays = null;
			raysWithdrawn = null;
			spare += this.bytes;
			if (report) System.err.println("RTF_LIGHT_FINITE " + evidence.counts() + " borrowed=" + this.bytes
				+ " reservedBytes=" + counters.reservedBytes);
		}
	}

	private void trace(String view) {
		if (!this.report) return;
		this.demand = new ExactDemand(this, view, this.size, this.counters);
		if (this.placement != null) this.placement.observe(this.demand);
	}

	/** A separate view of the unrefined overlay. A connected component may leave a
	 * seed tile, so retain its entire core and use ordinary ordered reads beyond it. */
	SeedPlan shoreline() {
		if (this.hybrid != null || this.finiteKey != null || this.finalBases != null || this.shoreline) throw new IllegalStateException("Expected new SHORE view");
		// The optional price trace owns a kernel-specific scalar renderer and
		// its image table. Only normal production can borrow the F11 scalar.
		if (this.shorePages != null && this.prices == null) {
			this.placement.close();
			var next = NativeAdaptivePlacementBase.shore(this.context, this.overlay, this.layout,
				this.control, this::scalarAdmission, this.shorePages);
			this.placement = next;
			this.scalar = next::height;
		}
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

			@Override public void renderReach(LakeShoreReach reach) {
				NativePublicationSurvey.this.renderReach(reach);
			}

			@Override public double height(int x, int z) {
				return NativePublicationSurvey.this.height(x, z);
			}
		};
	}

	/** The ordered walk reads the tiles that shore components grow into one by one. Render them ahead in the pool, with
	 * nothing but the memory that the drained seed lanes gave back: too little of it means no lookahead, never a refusal.
	 * The price trace images its own scalar tiles. */
	private void renderReach(LakeShoreReach reach) {
		if (this.batchProfiles() || this.placement == null || this.prices != null) return;
		long working = renderer(this.size.size(), this.lane, 0, false);
		// The last share holds the tiles.
		int lanes = (int) Math.min(this.rows.threads(), this.spare / working - 1);
		if (lanes < 2) return;
		int area = this.size.size() * this.size.size();
		long tile = pageBytes(Math.ceilDiv(area, Long.SIZE)) + heightBytes(area);
		long wall = this.diagnostics ? System.nanoTime() : 0;
		var ahead = new ShoreLookahead(this.pages, this.size.size(), this.units, this::certified, this.sharing(Integer.MAX_VALUE, working),
			lanes, (int) Math.min(Integer.MAX_VALUE, working / tile));
		this.spare -= working * (lanes + 1);
		try {
			ahead.render(reach, this.rows, this.control, this::workerCheck);
		} finally {
			this.spare += working * (lanes + 1);
		}
		this.spare -= tile * ahead.tiles().size();
		this.placement.ahead(ahead.tiles());
		if (!this.diagnostics) return;
		// The ordered read that loads a tile counts it. Only the time was spent here.
		this.counters.phase.generationWallSeconds += (System.nanoTime() - wall) / 1e9;
		for (Page page : ahead.tiles().values()) this.counters.phase.generationCpuSeconds += page.cpu / 1e9;
		if (this.report) System.err.println("RTF_SHORE_AHEAD tiles=" + ahead.tiles().size() + " rounds=" + ahead.rounds()
			+ " lanes=" + lanes);
	}

	@Override public boolean hybrid() { return this.hybrid != null; }

	@Override public void publishEdge(int x, int z, int mask, boolean edit) {
		this.hybrid.publishEdge(this, x, z, mask, edit);
	}
	@Override public boolean levelBanks() { return this.levelBanks; }

	BlockFacts descriptions(BlockFacts facts, NativeQ4Placement quantizer) {
		var result = this.hybrid == null ? null : this.hybrid.descriptions(facts, quantizer, this.control);
		if (this.meter != null && result != null) this.meter.composed(result.columns().size());
		return result;
	}

	BlockFacts finish(BlockFacts facts, NativeQ4Placement quantizer) {
		var result = this.hybrid == null ? facts : this.merged(facts, quantizer);
		if (this.meter != null) this.meter.composed(result.columns().size());
		return result;
	}

	private BlockFacts merged(BlockFacts facts, NativeQ4Placement quantizer) {
		int lanes = this.rows.threads();
		long bytes = PublicationColumns.laneBytes(lanes);
		boolean parallel = lanes > 1 && bytes <= this.spare;
		if (parallel) this.spare -= bytes;
		try {
			return this.hybrid.finish(facts, quantizer, this.control, parallel ? this.rows : null, lanes);
		} finally {
			if (parallel) this.spare += bytes;
		}
	}

	@Override public boolean reserve(long bytes) {
		long missing = bytes - (this.counters.replayLimit - this.counters.replayBytes);
		if (missing > 0) {
			long added = this.beyondLimit(missing);
			this.counters.replayLimit += added;
			this.replayExtension += added;
			missing -= added;
		}
		if (missing > 0 || !this.take(bytes, 0, false)) {
			if (this.diagnostics) this.counters.replayDenied = true;
			// The caller releases only a recording that has begun.
			if (this.counters.replayBytes == 0) this.releaseReplay();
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
		this.counters.replayLimit -= this.replayExtension;
		this.optionalGrants += this.replayExtension;
		this.replayExtension = 0;
	}

	@Override public boolean batchProfiles() { return this.counters.batchedProfiles; }
	@Override public void replayWalk() { if (this.diagnostics) this.counters.replayWalk = true; }

	@Override public boolean reserveMaterial(long bytes) {
		this.require(bytes);
		this.counters.dryBufferBytes += bytes;
		return true;
	}

	@Override public void stage(String name) {
		this.checkBinding();
		this.resolving = "RESOLVE".equals(name);
		if (this.meter != null) {
			this.measuredMaterial = "MATERIAL".equals(name);
			this.meter.nextStage();
		}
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
		long missing = bytes - (this.planLimit - this.plannedBytes);
		if (missing > 0) {
			long added = this.beyondLimit(missing);
			this.planLimit += added;
			this.planExtension += added;
			missing -= added;
		}
		if (missing <= 0) {
			this.plannedBytes += bytes;
			return true;
		}
		int words = Math.ceilDiv(this.size.size() * this.size.size(), Long.SIZE);
		int count = this.pages.size();
		this.pages = new Long2ObjectLinkedOpenHashMap<>();
		this.recent = null;
		this.discardIndex();
		this.spare += count * pageBytes(words);
		this.optionalGrants += this.planExtension;
		this.planExtension = 0;
		this.retainedPages(this.pagePayload - count * 12L * words);
		this.counters.batchedProfiles = true;
		this.counters.replayLimit = this.counters.surveyLimit - workingBytes(this.size, this.lane, true, this.hybrid != null);
		return false;
	}

	/** Garbage may have filled the heap when the limit was set, so ask again where a plan or a recording outgrows it. The credit belongs
	 * to them and is no optional grant that a part may reclaim: they would then need required grants beyond the limit.
	 * Returns the bytes added to the credit, at least the missing ones, or zero when refused. */
	private long beyondLimit(long missing) {
		if (!this.memory.surveyLimitFromStart()) return 0;
		LatticeSampler.checkCancelled(this.control::cancelled);
		long grant = grant(missing);
		if (!this.memory.reserve(grant, false)) return 0;
		this.counters.reservedBytes += grant;
		this.spare += grant;
		return grant;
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
		if (this.meter != null) this.meter.startMaterial(columns);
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
			if (this.meter != null) page.prefetched = true;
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
					mask.generation = page.generation;
					mask.prefetched = page.prefetched;
					mask.countedPhase = page.countedPhase;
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
					mask.coastal = page.coastal;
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
		this.request(x, z, HybridPublication.STENCIL);
	}

	private void request(int x, int z, int mask) {
		if (this.materialPages == null && (this.control instanceof PublicationProgress || this.live != null)) this.plannedCandidates++;
		if (this.diagnostics) this.counters.phase.candidates++;
		if ((mask & HybridPublication.CENTRE) != 0) this.mark(x, z);
		if ((mask & HybridPublication.NORTH) != 0) this.mark(x, z - 1);
		if ((mask & HybridPublication.WEST) != 0) this.mark(x - 1, z);
		if ((mask & HybridPublication.EAST) != 0) this.mark(x + 1, z);
		if ((mask & HybridPublication.SOUTH) != 0) this.mark(x, z + 1);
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

	@Override public void profileBatch(int[] coordinates, int used, Runnable read) {
		this.batch(coordinates, used, (x, z) -> HybridPublication.STENCIL, read);
	}

	@Override public void materialBatch(int[] coordinates, int used, Runnable read) {
		if (this.hybrid != null && this.hybrid.geometryOnly()) this.batch(coordinates, used, this.hybrid::dryMask, read);
		else this.profileBatch(coordinates, used, read);
	}

	void batch(int[] coordinates, int used, IntBinaryOperator mask, Runnable read) {
		if (this.lastMaterial != null && !this.reachesLastMaterial(coordinates, used)) this.releaseMaterial();
		if (used == 0) {
			read.run();
			return;
		}
		if (this.diagnostics && this.batchProfiles() && this.profileWalk) this.counters.profileBatches++;
		long cached = this.lastMaterial == null ? 0 : this.lastMaterial.bytes();
		long permanent = this.pagePayload - this.lookupPayload - (this.lastMaterial == null ? 0 : this.lastMaterial.payload());
		long before = this.counters.reservedBytes - this.spare - this.lent - cached - this.retainedIndex - this.lookupBytes
			- this.counters.replayBytes - this.counters.dryBufferBytes;
		try {
			this.require(768L);
			this.materialPages = new Long2ObjectLinkedOpenHashMap<>();
			this.recent = null;
			for (int i = 0; i < used; i += 2) {
				int x = coordinates[i], z = coordinates[i + 1];
				this.request(x, z, mask.applyAsInt(x, z));
			}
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
				this.spare = this.counters.reservedBytes - before - this.lent - this.retainedIndex - this.lookupBytes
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
					page.coastal = this.hybrid != null && this.hybrid.coast(page.key, this) != null;
					page.rejected = !page.coastal;
					if (this.diagnostics) this.counters.phase.uncertified++;
					if (page.rejected) continue;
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
			// A FULL tail renders its whole tile anyway. A LIGHT one costs what it is asked for, and the next batch asks again.
			if (lanes == 1 && tail != null && tail.columns > 0 && tail.lightBits == null) {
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
			int fullTiles = 0;
			for (Page page : jobs) if (page.lightBits == null) fullTiles++;
			var full = this.sharing(fullTiles, working);
			for (int lane = 0; lane < lanes; lane++) {
				this.control.check();
				workers[lane] = this.hybrid == null ? full.get() : this.hybrid.worker(full);
			}
			boolean reports = !this.shoreline && this.materialPages == null && !this.batchProfiles();
			// The price trace plans and publishes its images run by run. It keeps one page per lane and the page order.
			var order = this.prices == null ? dearestFirst(jobs) : jobs;
			int run = this.prices != null ? lanes
				: reports ? Math.max(lanes, Math.ceilDiv(jobs.size(), GENERATE_REPORTS)) : jobs.size();
			for (int base = 0; base < order.size(); base += run) {
				this.control.check();
				int first = base, count = Math.min(run, order.size() - base);
				if (this.prices != null) for (int i = 0; i < count; i++) {
					Page page = order.get(first + i);
					String path = this.materialPages != null ? "BATCH" : this.batchProfiles() ? "LOOKUP" : "PLAN";
					page.price = this.prices.plan(page, this.size.size(), path);
				}
				this.rows.forLanes(lanes, count, (lane, i) -> {
					Page page = order.get(first + i);
					long cpu = this.diagnostics ? PublicationCounters.cpu() : 0;
					try {
						workers[lane].generate(page, this::workerCheck);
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
					Page page = order.get(first + i);
					if (page.ready) page.price.publish();
				}
				if (reports) PublicationProgress.report(this.control, PublicationProgress.Step.GENERATE, first + count, jobs.size());
			}
			// The order of the pages, not the order of their completion.
			if (this.meter != null) for (Page page : jobs) page.generation = ++this.meter.sequence;
			if (this.diagnostics) for (Page page : jobs) {
				if (page.lightBits == null) {
					this.counters.phase.generated++;
					if (this.demand != null) page.renderId = this.demand.render(page.x, page.z, page.cpu);
				}
				this.counters.phase.generationCpuSeconds += page.cpu / 1e9;
				if (page.ready) this.counters.storedColumns += page.values.length;
			}
		} finally {
			for (Renderer worker : workers) if (worker != null) worker.close();
			if (this.diagnostics) this.counters.phase.generationWallSeconds += (System.nanoTime() - start) / 1e9;
		}
		// Workers have drained. Failures stay on their original pages until the
		// first ordered read. No speculative or sparse value is a retained core.
		if (this.finiteEvidence != null || this.shorePages != null) {
			this.checkBinding();
			for (var page : jobs) {
				if (!page.ready || page.rejected || page.failure != null || page.lightBits != null) continue;
				if (this.finiteEvidence != null) this.finiteEvidence.completed(this.finiteKey, page);
				if (this.shoreline && this.shorePages != null && page.values.length == this.size.size() * this.size.size()) {
					this.control.check();
					this.shorePages.completedCore(page.x, page.z, page.values);
				}
			}
		}
		// Workers and filter tables are now drained. Reuse the existing grant for ordered replay
		// pages instead of reserving both transient workspaces at once.
		this.spare += working * lanes;
	}

	/** Hand-out order only, the most expensive page first: started last in a run, it would hold every other lane. A FULL tile costs
	 * far more than a LIGHT page and the same whatever it is asked for, so those keep their order, in which neighbours share their
	 * chunks. A LIGHT page costs what it is asked for. */
	private static List<Page> dearestFirst(List<Page> jobs) {
		var order = new ArrayList<Page>(jobs);
		order.sort(Comparator.comparingInt(page -> page.lightBits == null ? Integer.MIN_VALUE : -page.columns));
		return order;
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
		if (this.resolving && this.finiteKey != null) {
			this.finiteLease.revision();
			if (this.finiteSource != null) this.finiteSource.check();
		}
		long key = this.tileKey(x, z);
		Page page = this.batchProfiles() ? this.pages.getAndMoveToLast(key) : this.pages.get(key);
		if (this.batchProfiles()) this.recent = page;
		// One nonfinite core cell cancels the shortcut for this entire tile. Only an actual
		// ordered read at that cell may report the original missing-surface refusal.
		if (page == null || !page.ready || !page.allFinite || page.coastal) {
			if (this.rays != null && this.rays.known(x, z) == Finite.PROVED) {
				this.control.check();
				if (page != null) this.touch(page);
				else this.touchUnplanned(key);
				if (this.diagnostics) {
					this.counters.phase.requests++;
					this.counters.phase.finiteHits++;
				}
				return true;
			}
			// A previous refusal, deferred failure or resident numeric slot must win.
			// In particular, do not let page() issue a bounded lookup before C2.
			if (this.resolving && this.finiteEvidence != null
					&& (this.hybrid == null || !this.hybrid.light(key))
					&& (page == null || page.ready && !page.rejected && page.failure == null
						&& page.lightBits == null && page.find(this.index(x, z)) < 0)) {
				this.finiteX = x;
				this.finiteZ = z;
				this.finiteRender = 0;
				long start = this.demand == null ? 0 : PublicationCounters.cpu();
				boolean result = this.finiteEvidence.finiteHeight(x, z);
				if (this.diagnostics) {
					this.counters.phase.requests++;
					if (result && this.finiteRender == 0) this.counters.phase.finiteHits++;
				}
				if (this.demand != null) this.demand.predicate(this.finiteRender, x, z, result, start);
				return result;
			}
			return Double.isFinite(readHeight(x, z, false));
		}
		long start = this.demand != null && page.renderId > 0 ? PublicationCounters.cpu() : 0;
		if (!this.ownedTiles && !this.ownedColumn(x, z)) return false;
		this.control.check();
		this.touch(page);
		if (this.diagnostics) {
			var phase = this.counters.phase;
			phase.requests++;
			phase.hits++;
			phase.finiteHits++;
		}
		if (this.meter != null) this.meter.page(page, this.meter.sequence, false);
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

	/** A supplemental measurement cannot grant placement or settle a pending candidate. */
	double probeHeight(int x, int z) {
		return this.readHeight(x, z, false);
	}

	private double readHeight(int x, int z, boolean numeric) {
		return this.readHeight(x, z, numeric, null);
	}

	private double readHeight(int x, int z, boolean numeric, Probe probe) {
		if (this.shorePages != null) this.shorePages.check();
		if (!this.ownedPage(x, z)) {
			var coast = this.hybrid == null ? null : this.hybrid.coast(this.tileKey(x, z), this);
			if (coast == null ? !this.ownedColumn(x, z) : !coast.land(x, z)) {
				// The sea beside a river is asked for its level. It is no column of the publication.
				if (coast == null || !numeric || !coast.sea(x, z)) return Double.NaN;
				numeric = false;
			}
		}
		this.control.check();
		if (!addressable(x, z)) return Double.NaN;
		var phase = this.counters.phase;
		if (this.diagnostics) phase.requests++;
		long before = this.meter == null ? 0 : this.meter.sequence;
		if (this.measuredMaterial) this.meter.materialRead(x, z, this.materialView);
		if (this.materialColumns != null) this.prefetchMaterial(x, z);
		// A retained block base is neither a candidate nor a filtered tile. Never
		// substitute it for pending jobs, their ordered errors or LIGHT decisions.
		FinalBases bases = numeric ? this.finalBases : null;
		if (bases != null) {
			bases.access.check();
			long key = this.tileKey(x, z);
			if (this.hybrid != null && this.hybrid.light(key) || !bases.plan.wants(bases.access.source, x, z)) {
				bases = null;
			} else if (this.materialPages == null && this.window == null && !this.pages.containsKey(key)) {
				if (!this.certified((int) (key >> 32), (int) key)) return Double.NaN;
				double retained = bases.read.height(x, z);
				if (Double.isFinite(retained)) {
					if (this.diagnostics) phase.hits++;
					return retained;
				}
			}
		}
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
					if (this.meter != null) this.meter.page(page, before, numeric || probe != null);
					double value = this.accept(page, this.index(x, z), x, z, raw, numeric, probe);
					if (bases != null) bases.write.retain(bases.plan, x, z, value);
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
				if (page == null && !this.hybrid.certified(key, this) && this.hybrid.coast(key, this) == null) return Double.NaN;
				Page patch = this.hybrid.patch(x, z, this.control::check, this.diagnostics ? phase : null);
				int index = HybridPublication.patchIndex(x, z);
				float raw = patch.values[index];
				if (!Float.isFinite(raw)) {
					throw new AdaptiveDrainage.Refusal(AdaptiveDrainage.Reason.MISSING_SURFACE,
						"Nonfinite light placement at " + x + ", " + z);
				}
				if (this.meter != null && this.hybrid.builtPatch()) this.meter.acquired();
				return this.accept(patch, index, x, z, raw, numeric, probe);
			}
		}
		if (!this.diagnostics && this.meter == null && bases == null) return this.scalar.height(x, z);
		this.loading = this.generated = false;
		long start = this.placement == null ? 0 : this.placement.tileGenerations();
		double value = this.scalar.height(x, z);
		if (bases != null && Double.isFinite(value)) bases.write.retain(bases.plan, x, z, value);
		boolean loaded = this.placement != null && start != this.placement.tileGenerations();
		if (this.meter != null && Double.isFinite(value)) {
			this.meter.scalar(this.tileKey(x, z), loaded, numeric || probe != null);
		}
		if (!this.diagnostics) return value;
		if (!this.loading || this.generated && !loaded) phase.hits++;
		if (this.generated && loaded) {
			phase.misses++;
			phase.generated++;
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
		if (!this.certifies.test(bounds)) {
			this.counters.phase.misses++;
			this.counters.phase.uncertified++;
			return false;
		}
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
			if (this.finiteEvidence != null) this.finiteEvidence.close();
			this.releaseReplay();
			this.releaseMaterialView();
			if (this.hybrid != null) {
				this.hybrid.close();
				this.hybrid = null;
			}
			if (this.placement != null) this.placement.close();
			if (this.demand != null) this.demand.close();
			this.pages.clear();
			if (this.meter != null) this.meter.input = null;
			this.finalBases = null;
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
		boolean rejected, ready, allFinite, hasEdit, consumed, prefetched;
		/** Certified column by column. Not every column that the page holds can be read. */
		boolean coastal;
		long cpu, generation, countedPhase;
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

	/** The renderers of one drained run, which sample a chunk that several of its tiles need only once. Nothing outlives the run, so
	 * no value of a SHORE view can reach a FINAL one. */
	private Supplier<Renderer> sharing(int tiles, long laneBytes) {
		return this.factory instanceof HeightWorkers workers ? workers.sharing(tiles, laneBytes) : this.factory;
	}

	private record HeightWorkers(GeneratorContext context, FluvialOverlay overlay, NativeAdaptivePlacementBase.Layout layout)
			implements Supplier<Renderer> {
		/** A renderer on its own. */
		@Override public Renderer get() {
			return new HeightWorker(this, this.chunks(0));
		}

		Supplier<Renderer> sharing(int tiles, long laneBytes) {
			var chunks = this.chunks(this.layout.sharedChunks(this.context, laneBytes, tiles));
			return () -> new HeightWorker(this, chunks);
		}

		private PlacementChunks chunks(int capacity) {
			return new PlacementChunks(this.context.generator.getHeightmap(), this.overlay, capacity);
		}
	}

	/** Heights only: nothing else of a tile leaves a page. */
	private static final class HeightWorker implements Renderer {
		private final PlacementHeights heights;
		private final int side;
		private float[] core;

		HeightWorker(HeightWorkers owner, PlacementChunks chunks) {
			this.heights = new PlacementHeights(owner.context, chunks, owner.layout.tileSize(), owner.layout.borderChunks());
			this.side = owner.layout.blocks().size();
		}

		@Override public void generate(Page page, Runnable check) {
			boolean whole = page.values.length == this.side * this.side;
			if (!whole && this.core == null) this.core = new float[this.side * this.side];
			float[] core = whole ? page.values : this.core;
			// Finite floats scaled by the integral world height always fit in a double.
			// Retain just the conjunction for the valley rays beyond the sparse footprint.
			boolean finite = this.heights.render(page.x, page.z, core, check);
			if (!whole) {
				int at = 0;
				for (int word = 0; word < page.bits.length; word++) {
					if ((word & 63) == 0) check.run();
					for (long bits = page.bits[word]; bits != 0; bits &= bits - 1) {
						page.values[at++] = core[(word << 6) + Long.numberOfTrailingZeros(bits)];
					}
				}
			}
			page.allFinite = finite;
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
