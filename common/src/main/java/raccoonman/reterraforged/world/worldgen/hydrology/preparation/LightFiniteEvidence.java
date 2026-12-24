package raccoonman.reterraforged.world.worldgen.hydrology.preparation;

import java.lang.invoke.MethodHandles;
import java.lang.invoke.VarHandle;
import java.util.concurrent.CancellationException;

import raccoonman.reterraforged.world.worldgen.cell.Cell;
import raccoonman.reterraforged.world.worldgen.cell.heightmap.Heightmap;
import raccoonman.reterraforged.world.worldgen.cell.heightmap.InlandTerrainBounds;
import raccoonman.reterraforged.world.worldgen.cell.heightmap.InlandTerrainBounds.Decision;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.AdaptiveDrainage.Bounds;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.BlockCompositionAssembly.Lease;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.LiveSolveControl;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.PublicationSurvey.Finite;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.PublicationSurvey.RayEvidence;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.RowParallel;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.SolveControl;

/**
 * Finiteness of the placements on one frame, without rendering them. A LIGHT column is proved when the owner certifies
 * its tile, whose complete apron belongs to the island, and every native height of its smoothing stencil lies in
 * [water + CLEARANCE, CEILING]. {@link LightPublicationBase#convex()} is the other premise and the caller's to check.
 * The native heights are bounded by square; only a square without a bound is sampled, once. The owner answers for the
 * tiles it already holds completely.
 */
final class LightFiniteEvidence implements RayEvidence {
	private static final int SQUARE = 16, PARENT = 2 * SQUARE;
	private static final byte UNKNOWN = 0, PROVED = 1, UNPROVEN = 2, COMPLETE = 3, COAST = 4;
	/** Demand words of one task, each of sixteen parents. Even when every square is sampled it takes a small part of a second. */
	private static final int WORDS_PER_TASK = 2;
	private static final VarHandle WORDS = MethodHandles.arrayElementVarHandle(long[].class);

	/**
	 * LIGHT: certified through the apron, placed by {@link LightPublicationBase}. COAST: the same, but only its land() columns are
	 * certified. COMPLETE: every column is held and finite.
	 */
	enum Tile { ORDERED, LIGHT, COAST, COMPLETE }

	/** Coordinator side of the survey that opened this evidence. */
	interface Owner {
		/** The view this evidence speaks for is still the current one, or an exception. */
		void current();
		Tile tile(int tileX, int tileZ);
		/** Whether this column of a COAST tile is certified. Asked for in the order of the coordinator's reads only. */
		boolean land(int x, int z);
		/** Proved requests in LIGHT and in COMPLETE tiles, after all rays. */
		void requests(long light, long complete);
		/** A tile read by at least one finished row, in row-major order. */
		void read(int tileX, int tileZ);
		/** Accounts for the squares again after release(). False when there is no room. */
		boolean restore(long bytes);
		void released(long bytes);
		void closed(LightFiniteEvidence evidence);
	}

	/** Tiles and parent squares of 32 blocks that meet the frame. */
	record Grid(int side, int tileX, int tileZ, int tilesX, int tilesZ, int parentX, int parentZ, int parentsX, int parentsZ) {
		static Grid of(Bounds frame, int side) {
			int tx = Math.floorDiv(frame.x0(), side), tz = Math.floorDiv(frame.z0(), side);
			int px = Math.floorDiv(frame.x0(), PARENT), pz = Math.floorDiv(frame.z0(), PARENT);
			return new Grid(side, tx, tz, Math.floorDiv(frame.x1() - 1, side) - tx + 1, Math.floorDiv(frame.z1() - 1, side) - tz + 1,
				px, pz, Math.floorDiv(frame.x1() - 1, PARENT) - px + 1, Math.floorDiv(frame.z1() - 1, PARENT) - pz + 1);
		}

		int tiles() { return Math.multiplyExact(this.tilesX, this.tilesZ); }
		int parents() { return Math.multiplyExact(this.parentsX, this.parentsZ); }

		int tile(int x, int z) {
			int i = Math.floorDiv(x, this.side) - this.tileX, j = Math.floorDiv(z, this.side) - this.tileZ;
			return i < 0 || j < 0 || i >= this.tilesX || j >= this.tilesZ ? -1 : j * this.tilesX + i;
		}

		/** Four squares per parent, in z, x order. */
		int square(int x, int z) {
			int i = Math.floorDiv(x, PARENT) - this.parentX, j = Math.floorDiv(z, PARENT) - this.parentZ;
			if (i < 0 || j < 0 || i >= this.parentsX || j >= this.parentsZ) return -1;
			return 4 * (j * this.parentsX + i) + 2 * (z >> 4 & 1) + (x >> 4 & 1);
		}

		/** Without the squares. */
		long tileBytes() { return 1024 + Lease.array(this.tiles()) + 2 * Lease.array(8L * words(this.tiles())); }

		long squareBytes() {
			long demand = words(Math.multiplyExact(4, this.parents()));
			return Lease.array(this.parents()) + Lease.array(8L * demand) + Lease.array(4L * demand);
		}

		static long laneBytes() { return 1024 + InlandTerrainBounds.Query.RETAINED_BYTES + Lease.array(4L * Lane.TOUCHED); }
	}

	private static int words(int bits) { return Math.ceilDiv(bits, Long.SIZE); }

	private static final class Lane {
		// Tile changes along the two rays of one row. A longer row keeps its ordered reads.
		static final int TOUCHED = 64;
		final InlandTerrainBounds.Query query;
		final Cell cell = new Cell.GeometrySample();
		final int[] touched = new int[TOUCHED];
		int touches;
		boolean asked;
		// Of the current row, then of all finished ones.
		int light, complete;
		long lightRequests, completeRequests;
		long bounded, sampled;

		Lane(Heightmap map) { this.query = InlandTerrainBounds.newQuery(map); }
	}

	private final Heightmap map;
	private final Grid grid;
	private final RowParallel rows;
	private final SolveControl control;
	private final Thread coordinator = Thread.currentThread();
	private final Owner owner;
	private final float low;
	private final byte[] tiles;
	private final long[] tileDemand, tileReads;
	private final Lane[] lanes;
	/** Two bits per square. This and the two demand arrays are null after release(). */
	private byte[] parents;
	private long[] squareDemand;
	/** Demanded words, listed by settle(). */
	private int[] pending;
	private boolean closed;

	/** Coordinator. The caller has accounted for tileBytes(), squareBytes() and, for each lane, laneBytes(). */
	LightFiniteEvidence(Heightmap map, Grid grid, RowParallel rows, SolveControl control, int lanes, Owner owner) {
		this.map = map;
		this.grid = grid;
		this.rows = rows;
		this.control = control;
		this.owner = owner;
		this.low = map.levels().water + LightPublicationBase.CLEARANCE;
		this.tiles = new byte[grid.tiles()];
		this.tileDemand = new long[words(grid.tiles())];
		this.tileReads = new long[words(grid.tiles())];
		this.lanes = new Lane[lanes];
		for (int i = 0; i < lanes; i++) this.lanes[i] = new Lane(map);
		this.openSquares();
	}

	private void openSquares() {
		this.parents = new byte[this.grid.parents()];
		this.squareDemand = new long[words(Math.multiplyExact(4, this.grid.parents()))];
		this.pending = new int[this.squareDemand.length];
	}

	/** Coordinator, between batches. Drops the squares, the largest part, for an ordered read that needs their room. */
	void release() {
		if (this.parents == null) return;
		this.parents = null;
		this.squareDemand = null;
		this.pending = null;
		this.owner.released(this.grid.squareBytes());
	}

	@Override public boolean ready() {
		if (this.parents != null) return true;
		if (this.closed || !this.owner.restore(this.grid.squareBytes())) return false;
		this.openSquares();
		return true;
	}

	@Override public RowParallel rows() { return this.rows; }
	@Override public int lanes() { return this.lanes.length; }

	private static void mark(long[] bits, int index) {
		long bit = 1L << index;
		int word = index >>> 6;
		if (((long) WORDS.getOpaque(bits, word) & bit) == 0) WORDS.getAndBitwiseOr(bits, word, bit);
	}

	/** Coordinator, with no worker running. */
	Finite known(int x, int z) {
		var known = this.known(x, z, false);
		return known != Finite.PROVED || this.tiles[this.grid.tile(x, z)] != COAST || this.owner.land(x, z) ? known : Finite.UNPROVEN;
	}

	private Finite known(int x, int z, boolean demand) {
		int tile = this.grid.tile(x, z);
		if (tile < 0 || this.tiles[tile] == UNPROVEN) return Finite.UNPROVEN;
		if (this.tiles[tile] == COMPLETE) return Finite.PROVED;
		if (this.parents == null) return Finite.UNPROVEN;
		boolean unknown = this.tiles[tile] == UNKNOWN;
		if (unknown && demand) mark(this.tileDemand, tile);
		// The stencil is narrower than a square, so its corners meet every square it touches.
		int halo = LightPublicationBase.HALO;
		for (int corner = 0; corner < 4; corner++) {
			int square = this.grid.square(x + ((corner & 1) == 0 ? -halo : halo), z + (corner < 2 ? -halo : halo));
			int state = square < 0 ? UNPROVEN : this.parents[square >>> 2] >>> 2 * (square & 3) & 3;
			if (state == UNPROVEN) return Finite.UNPROVEN;
			if (state != UNKNOWN) continue;
			unknown = true;
			if (demand) mark(this.squareDemand, square);
		}
		return unknown ? Finite.UNKNOWN : Finite.PROVED;
	}

	@Override public Finite probe(int lane, int x, int z) {
		var own = this.lanes[lane];
		own.asked = true;
		var known = this.known(x, z, true);
		if (known != Finite.PROVED) return known;
		int tile = this.grid.tile(x, z);
		if (this.tiles[tile] == COAST) return Finite.UNKNOWN;
		if (own.touches == 0 || own.touched[own.touches - 1] != tile) {
			if (own.touches == Lane.TOUCHED) return Finite.UNPROVEN;
			own.touched[own.touches++] = tile;
		}
		if (this.tiles[tile] == COMPLETE) own.complete++;
		else own.light++;
		return known;
	}

	@Override public void row(int lane, boolean finished) {
		var own = this.lanes[lane];
		if (finished) {
			own.lightRequests += own.light;
			own.completeRequests += own.complete;
			for (int i = 0; i < own.touches; i++) mark(this.tileReads, own.touched[i]);
		}
		own.light = own.complete = own.touches = 0;
	}

	@Override public void settle() {
		boolean asked = false;
		for (var lane : this.lanes) {
			asked |= lane.asked;
			lane.asked = false;
		}
		if (!asked) return;
		this.owner.current();
		for (int word = 0; word < this.tileDemand.length; word++) {
			for (long bits = this.tileDemand[word]; bits != 0; bits &= bits - 1) {
				this.control.check();
				int tile = (word << 6) + Long.numberOfTrailingZeros(bits);
				this.tiles[tile] = switch (this.owner.tile(this.grid.tileX + tile % this.grid.tilesX,
						this.grid.tileZ + tile / this.grid.tilesX)) {
					case ORDERED -> UNPROVEN;
					case LIGHT -> PROVED;
					case COAST -> COAST;
					case COMPLETE -> COMPLETE;
				};
			}
			this.tileDemand[word] = 0;
		}
		int listed = 0;
		for (int word = 0; word < this.squareDemand.length; word++) if (this.squareDemand[word] != 0) this.pending[listed++] = word;
		int size = listed;
		this.rows.forLanes(this.lanes.length, Math.ceilDiv(size, WORDS_PER_TASK), (lane, task) -> {
			int from = task * WORDS_PER_TASK, to = Math.min(size, from + WORDS_PER_TASK);
			for (int i = from; i < to; i++) this.decide(this.lanes[lane], this.pending[i]);
		});
	}

	// A word and its sixteen parents belong to one task. They are read again only after the batch has drained.
	private void decide(Lane lane, int word) {
		for (long bits = this.squareDemand[word]; bits != 0;) {
			int first = Long.numberOfTrailingZeros(bits) & ~3;
			int wanted = (int) (bits >>> first) & 15;
			this.decide(lane, (word << 6 | first) >>> 2, wanted);
			bits &= ~(15L << first);
		}
		this.squareDemand[word] = 0;
	}

	private void decide(Lane lane, int parent, int wanted) {
		int x = (this.grid.parentX + parent % this.grid.parentsX) * PARENT;
		int z = (this.grid.parentZ + parent / this.grid.parentsX) * PARENT;
		if (this.bounded(lane, x, z, PARENT) == PROVED) {
			this.parents[parent] = PROVED * 0b01010101;
			lane.bounded += 4;
			return;
		}
		int states = this.parents[parent];
		for (int quarter = 0; quarter < 4; quarter++) {
			if ((wanted & (1 << quarter)) == 0) continue;
			int left = x + (quarter & 1) * SQUARE, top = z + (quarter >>> 1) * SQUARE;
			byte result = this.bounded(lane, left, top, SQUARE);
			for (int part = 0, half = SQUARE / 2; result == UNKNOWN && part < 4; part++) {
				if (this.bounded(lane, left + (part & 1) * half, top + (part >>> 1) * half, half) != PROVED) break;
				if (part == 3) result = PROVED;
			}
			if (result == UNKNOWN) {
				result = this.sampled(lane, left, top);
				lane.sampled++;
			} else lane.bounded++;
			states |= result << 2 * quarter;
		}
		this.parents[parent] = (byte) states;
	}

	private byte bounded(Lane lane, int x, int z, int side) {
		if (lane.query == null) return UNKNOWN;
		var decision = lane.query.waterline(x, z, side);
		if (decision == Decision.WATER) return UNPROVEN;
		return lane.query.provedWithin(this.low, LightPublicationBase.CEILING) ? PROVED : UNKNOWN;
	}

	private byte sampled(Lane lane, int left, int top) {
		try {
			for (int z = top; z < top + SQUARE; z++) {
				this.check();
				for (int x = left; x < left + SQUARE; x++) {
					this.map.applyLatticeTerrain(lane.cell.reset(), x, z);
					float height = lane.cell.height;
					if (!(height >= this.low && height <= LightPublicationBase.CEILING)) return UNPROVEN;
				}
			}
			return PROVED;
		} catch (CancellationException cancelled) {
			throw cancelled;
		} catch (RuntimeException repeated) {
			// The ordered placement samples the same column and reports this at its first request.
			return UNPROVEN;
		}
	}

	/** Within a task. A pause waits for its end, on whichever thread it runs. */
	private void check() {
		if (Thread.currentThread().isInterrupted()) throw new CancellationException("Finite evidence interrupted");
		if (this.control instanceof LiveSolveControl live) live.checkpoint(false);
		else if (Thread.currentThread() == this.coordinator) this.control.check();
	}

	/** Squares decided by a bound, squares sampled, and those now held that keep the ordered read. */
	record Counts(long bounded, long sampled, long unproven) {}

	Counts counts() {
		long bounded = 0, sampled = 0, unproven = 0;
		for (var lane : this.lanes) {
			bounded += lane.bounded;
			sampled += lane.sampled;
		}
		if (this.parents != null) for (byte squares : this.parents) unproven += Integer.bitCount(squares & 0b10101010);
		return new Counts(bounded, sampled, unproven);
	}

	@Override public void close() {
		if (this.closed) return;
		this.closed = true;
		long light = 0, complete = 0;
		for (var lane : this.lanes) {
			light += lane.lightRequests;
			complete += lane.completeRequests;
		}
		this.owner.requests(light, complete);
		for (int word = 0; word < this.tileReads.length; word++) {
			for (long bits = this.tileReads[word]; bits != 0; bits &= bits - 1) {
				int tile = (word << 6) + Long.numberOfTrailingZeros(bits);
				this.owner.read(this.grid.tileX + tile % this.grid.tilesX, this.grid.tileZ + tile / this.grid.tilesX);
			}
		}
		this.owner.closed(this);
	}
}
