package raccoonman.reterraforged.world.worldgen.cell.fluvial;

import java.util.function.IntPredicate;

import org.jetbrains.annotations.Nullable;

import raccoonman.reterraforged.world.worldgen.cell.Cell;
import raccoonman.reterraforged.world.worldgen.cell.CellPopulator;
import raccoonman.reterraforged.world.worldgen.cell.heightmap.Heightmap;
import raccoonman.reterraforged.world.worldgen.densityfunction.tile.PendingTile;

/**
 * The REALISTIC hydrology result as the generator sees it: a read-only overlay on RTF's own terrain. A generator without an
 * overlay is the generator of REALISTIC off, unchanged.
 *
 * Both cell paths call it in the same order: Heightmap.applyTerrain, then on owned nodes {@link #mark} (legacy rivers are not
 * applied there), then climate, then on the Tile path the tile filters, then {@link #compose}.
 *
 * Implementations are immutable and safe to call from any worldgen thread at the same time; they use no ThreadLocal and
 * allocate nothing per call. Coordinates are world block coordinates (fractional on zoomed preview tiles).
 */
public interface FluvialOverlay {

	@FunctionalInterface
	interface ReadLease extends AutoCloseable {
		ReadLease NONE = () -> { };

		@Override
		void close();
	}

	/** Retains a tile's resolved inputs from intersection checking through the last batch and composition. */
	default ReadLease retain(float minX, float minZ, float maxX, float maxZ) {
		return ReadLease.NONE;
	}

	/** Pins an inclusive block rectangle for {@link #classifyRange} and the subsequent authoritative read. */
	default ReadLease retainRange(int minX, int minZ, int maxX, int maxZ) {
		return this.retain(minX, minZ, maxX, maxZ);
	}

	/**
	 * Whether a node this overlay owns may lie inside the rectangle (inclusive bounds). False lets a whole tile skip the
	 * overlay; true is always correct.
	 */
	default boolean intersects(float minX, float minZ, float maxX, float maxZ) {
		return true;
	}

	default boolean intersects(float minX, float minZ, float maxX, float maxZ, @Nullable PendingTile request) {
		return intersects(minX, minZ, maxX, maxZ);
	}

	/** Can any river or creek wet a column of this inclusive block rectangle? Unknown is true. */
	default boolean mayWetRiver(int minX, int minZ, int maxX, int maxZ) {
		return true;
	}

	/** Whether (x, z) belongs to a computed land mass. Legacy rivers are not applied on owned nodes. */
	boolean owns(float x, float z);

	/**
	 * Runs after Heightmap.applyTerrain on nodes the overlay does not own: true keeps the legacy rivers off there too (the
	 * volcano type is still resolved). For the sea around a computed island, where the island's own legacy rivers would otherwise
	 * reappear beyond the owned ring. {@link #intersects} must be true wherever this can be true.
	 */
	default boolean suppressesLegacyRivers(Cell cell, float x, float z) {
		return false;
	}

	/**
	 * Runs on owned nodes after Heightmap.applyTerrain and before climate and the tile filters. May set
	 * {@link Cell#fluvialLandform}, the terrain type (RIVER on channels wide enough for the river biome, LAKE on lakes) and
	 * {@link Cell#erosionMask} on every cell whose height {@link #compose} will set absolutely, so the filters leave those cells
	 * alone, all through {@link FluvialMarks}. A cell of a lake whose floor compose takes from the filtered ground stays open to
	 * them. May also supply water geometry without changing the filter input, as for narrow
	 * rills. Never writes height or riverMask. Both paths call it on the same applyTerrain result, so they mark alike.
	 */
	void mark(Cell cell, float x, float z);

	/**
	 * Runs on owned nodes after climate, and on the Tile path after the tile filters. Adds the correction to the height, or sets
	 * the absolute height of cells {@link #mark} flagged, and sets {@link Cell#fluvialWaterLevel} for the surface stage. A cell
	 * with no correction and no flag must be left untouched.
	 *
	 * @return whether any field the steepness and beach filters read (height, terrain) changed
	 */
	boolean compose(Cell cell, float x, float z);

	/**
	 * Scratch an overlay needs for {@link #mark(Cell, float, float, Object)} and {@link #compose(Cell, float, float, Object)}, or
	 * null. Tile batches and single-column callers may reuse it across calls on the same thread.
	 */
	default Object newScratch() {
		return null;
	}

	/** {@link #mark(Cell, float, float)} with the scratch of {@link #newScratch()}. */
	default void mark(Cell cell, float x, float z, Object scratch) {
		this.mark(cell, x, z);
	}

	/** An owned column of a structure piece. Older views may forward only mark and compose. */
	default boolean wetsFootprint(Cell cell, int x, int z, Object scratch, @Nullable CellPopulator incoming) {
		cell.fluvialFlags = FluvialMarks.CHECK_LAKE;
		this.mark(cell, x, z, scratch);
		// An unrelated overlay can leave the probe untouched.
		if (cell.fluvialFlags == FluvialMarks.CHECK_LAKE) cell.fluvialFlags = 0;
		if ((cell.fluvialFlags & FluvialMarks.NEAR_LAKE) != 0) {
			// Discard the probe's divide at height zero. Forward both reads through
			// this view so the owner's scratch never crosses the wrapper boundary.
			cell.reset();
			if (incoming != null) incoming.apply(cell, x, z);
			this.mark(cell, x, z, scratch);
			this.compose(cell, x, z, scratch);
		}
		return FluvialLandform.holdsWater(cell.fluvialLandform);
	}

	/**
	 * {@link #mark(Cell, float, float, Object)} for the height filters alone, which read nothing of a cell but
	 * {@link Cell#erosionMask} and, where that is not set, the terrain type. Those come out as from {@code mark}; every other
	 * mark may be missing. Runs in its place, never beside it.
	 */
	default void lock(Cell cell, float x, float z, Object scratch) {
		this.mark(cell, x, z, scratch);
	}

	/** {@link #compose(Cell, float, float)} with the scratch of {@link #newScratch()}. */
	default boolean compose(Cell cell, float x, float z, Object scratch) {
		return this.compose(cell, x, z);
	}

	/**
	 * {@link #compose(Cell, float, float, Object)} for a world whose surface settings change the ground: dry ground beside water that has
	 * no landform of its own, or that of a wall, becomes {@link FluvialLandform#SHORE}. Runs in its place, never beside it.
	 */
	default boolean composeWithShores(Cell cell, float x, float z, Object scratch) {
		return this.compose(cell, x, z, scratch);
	}

	/** Hard layers of a composed gorge or terrace face at world block heights, or null without banding. */
	@Nullable
	default IntPredicate hardFaceLayers(int x, int z, boolean gorge) {
		return null;
	}

	/**
	 * Where the river of the delta at a place left its old coast. Null where no delta is and for a landmass that does not name it, whose
	 * deltas keep the climate of their wetland everywhere.
	 */
	@Nullable
	default DeltaShore deltaShore(float x, float z) {
		return null;
	}

	/** Whether the river bed at a block column takes the bed material of its biome where the overlay has no exact material for it. */
	default boolean biomeRiverBeds(int x, int z) {
		return false;
	}

	/** Whether this position uses the new surface of its stored landmass. */
	default boolean riverSurface(int x, int z) { return false; }

	/** Whether an estuary, delta or near-shore sediment plume covers this position on a new surface. */
	default boolean nearMouth(int x, int z) { return false; }

	/**
	 * Which way and how strongly the river flows that wets a block column, packed by ChunkCurrent, or 0 where the water stands. Asked once
	 * for each open water column of a channel, after the water of its chunk is planned, with one scratch for the chunk.
	 */
	default byte riverFlow(int x, int z, Object scratch) {
		return 0;
	}

	/** Current of a planned open channel. Water Y is the planned top block, place the column's reach. Same scratch as riverFlow. */
	default byte plannedRiverFlow(int x, int z, int waterY, int place, Object scratch) {
		return this.riverFlow(x, z, scratch);
	}

	/** Published ice column, or zero on uncovered ground. Does not open a terrain tile. */
	default long glacier(int x, int z) {
		return 0;
	}

	/** Aquatic plant exclusion at a glacier lake and its three-block margin. The reader uses the incoming land at divides. */
	default boolean iceLake(int x, int z, Heightmap map) {
		return false;
	}

	/**
	 * Whether the carver shield keeps the ground of a dry block column the overlay owns (FluvialCarverShield): the bank zone of its
	 * nearest channel, a floodplain, or a lake shore. The position alone decides it, never a height, so every chunk gets the same
	 * answer whatever its cells came from. The default keeps nothing.
	 */
	default boolean keepsSurface(int x, int z, Object scratch) {
		return false;
	}

	/**
	 * Called whenever a generator context that uses this overlay is closed. One overlay is shared by several contexts (the
	 * Overworld, extra dimensions, add-ons), so this is not invalidation: it may drop caches it can rebuild, and afterwards the
	 * overlay stays valid, thread-safe and unchanged in its answers for every user, including the closed context. It may be called
	 * any number of times, also concurrently.
	 */
	/** The land temperature the lake climate rule reads (FluvialMarks.afterClimate); null: every lake interior takes the river climate. */
	default LandTemperature landTemperature() {
		return null;
	}

	/** Called once by the world's random state before any cell is generated; overlays that do not keep it ignore it. */
	default void bindLandTemperature(LandTemperature land) {
	}

	default void release() {
	}

	/** Physical owner of this view's authoritative hydrology. */
	default FluvialOverlay searchOwner() {
		return this;
	}

	/** The result of inspecting a complete inclusive block rectangle without starting any hydrology work. */
	enum RangeStatus {
		/** Complete discovery found no owner or legacy river suppression dependency in the rectangle. */
		NO_EFFECT,
		/** Every relevant decision is usable. The caller still reads the authoritative terrain. */
		DECISIONS_READY,
		/** Some coverage or decision is unresolved or unavailable. */
		NEEDS_PREPARATION
	}

	/**
	 * Inspects resident decisions without starting discovery, solving, sampling terrain, reading storage or publishing a view.
	 * Keep a {@link #retainRange} lease from before this check until the authoritative read completes. If more work is needed,
	 * {@link #request} schedules preparation separately. A ready rectangle says nothing about reads outside its bounds.
	 */
	default RangeStatus classifyRange(int minX, int minZ, int maxX, int maxZ) {
		return this instanceof Lazy ? RangeStatus.NEEDS_PREPARATION : RangeStatus.DECISIONS_READY;
	}

	static RangeStatus classifyRange(@Nullable FluvialOverlay overlay, int minX, int minZ, int maxX, int maxZ) {
		return overlay == null ? RangeStatus.NO_EFFECT : overlay.classifyRange(minX, minZ, maxX, maxZ);
	}

	/**
	 * For readers that must never wait, such as a far-view predictor in an add-on context ({@code context.fluvialOverlay()}): true
	 * when everything that can affect the rectangle of blocks (inclusive) is decided. For a non-waiting read, acquire
	 * {@link #retain} before this check and hold the lease through the read. Without a lease, eviction can invalidate the
	 * observation before the caller reads. The check never computes, locates, reads a file or samples terrain.
	 * When it is false the caller skips the rectangle for now, calls {@link #request} once, and asks {@code ready} again later (for
	 * VSS: request, then throw its PredictionWorkDeferred, which retries the tile while it is still wanted). It never reads the
	 * rectangle meanwhile and never caches an answer made without the overlay: such an answer is provisional, the landmass changes
	 * that terrain once it is decided. The rectangle covers every block the read touches, a tile's border included (a tile's own
	 * blocks widened by 32 are enough). No overlay (REALISTIC off) and an overlay that has everything from the start, such as a fixed
	 * set of islands, are always ready.
	 */
	static boolean ready(@Nullable FluvialOverlay overlay, int minX, int minZ, int maxX, int maxZ) {
		return !(overlay instanceof Lazy lazy) || lazy.ready(minX, minZ, maxX, maxZ);
	}

	/** What a reader that never waits can expect of a rectangle; see {@link #outlook}. */
	enum Outlook {
		/** As {@link #ready}: everything that can affect the rectangle is decided. */
		DECIDED,
		/** Something is still open. It is worked on once it is requested, and again when memory is free. */
		OPEN,
		/**
		 * All that is still open certainly does not fit in the memory of this game, so background work leaves it alone. A player who
		 * arrives there still gets a decision.
		 */
		GIVEN_UP
	}

	/**
	 * As {@link #ready}, for a reader that has to know whether asking again later is of any use. While the answer is
	 * {@link Outlook#OPEN}, {@link #request} the rectangle and ask again. With {@link Outlook#GIVEN_UP} no request changes anything: show
	 * the rectangle without the overlay as a provisional answer and look again only now and then, since a player who arrives, more
	 * memory or another hydrology mode can still decide it. One open landmass makes the whole rectangle OPEN, so nobody gives up too
	 * early.
	 * <p>
	 * {@link Outlook#DECIDED} never changes during the life of the world: what a decided rectangle reads is kept with the world. After its
	 * pages have left memory the answer is OPEN until the rectangle is requested again, and then the same decision comes back.
	 * <p>
	 * It may be called on any thread of the side the overlay belongs to, the server's for a world's own. It answers from memory alone and
	 * never waits, computes, locates, reads a file or samples terrain.
	 * <p>
	 * A level that borrows the Overworld's landscape has no answer once the Overworld is closed: like {@link #ready}, this then throws a
	 * {@link raccoonman.reterraforged.world.worldgen.hydrology.runtime.LandmassUnavailableException}. That happens only while the world closes.
	 *
	 * @param overlay the overlay of the context; null (REALISTIC off) and an overlay that has everything from the start are always DECIDED
	 * @param minX the smallest world block x of the rectangle, inclusive like the other three
	 * @return never null
	 */
	static Outlook outlook(@Nullable FluvialOverlay overlay, int minX, int minZ, int maxX, int maxZ) {
		return overlay instanceof Lazy lazy ? lazy.outlook(minX, minZ, maxX, maxZ) : Outlook.DECIDED;
	}

	/** Asks, without waiting, for everything {@link #ready} is waiting for in the rectangle; repeating a request costs next to nothing. */
	static void request(@Nullable FluvialOverlay overlay, int minX, int minZ, int maxX, int maxZ, Priority priority) {
		if (overlay instanceof Lazy lazy) {
			lazy.request(minX, minZ, maxX, maxZ, priority);
		}
	}

	/** Whether what nobody has asked for yet may be {@link #request}ed. Idle generation switched off says no; an overlay that has everything says yes. */
	static boolean looksAhead(@Nullable FluvialOverlay overlay) {
		return !(overlay instanceof Lazy lazy) || lazy.looksAhead();
	}

	/**
	 * An overlay that decides its landmasses as they are first needed, as the world's REALISTIC overlay does; read it through
	 * {@link FluvialOverlay#ready(FluvialOverlay, int, int, int, int)} and {@link FluvialOverlay#request}. A wrapper of such an overlay
	 * implements this too, by delegation, or it reads as always ready.
	 */
	interface Lazy {
		/** {@link FluvialOverlay#ready(FluvialOverlay, int, int, int, int)} for this overlay. */
		boolean ready(int minX, int minZ, int maxX, int maxZ);

		/**
		 * {@link FluvialOverlay#outlook} for this overlay. An implementation that does not know what is given up answers OPEN for all that
		 * is not ready.
		 */
		default Outlook outlook(int minX, int minZ, int maxX, int maxZ) {
			return this.ready(minX, minZ, maxX, maxZ) ? Outlook.DECIDED : Outlook.OPEN;
		}

		/** {@link FluvialOverlay#request} for this overlay. */
		void request(int minX, int minZ, int maxX, int maxZ, Priority priority);

		/** {@link FluvialOverlay#looksAhead} for this overlay. */
		default boolean looksAhead() {
			return true;
		}

		/** Reads or defers this point for an active bounded server search. */
		default void requireSearchReady(int x, int z) { }
	}

	/** How soon a {@link #request}ed rectangle is wanted, most urgent first; everything a thread waits for goes before all of them. */
	enum Priority {
		/** A player is about to be there: the far side of a portal, the target of a teleport. */
		ARRIVAL,
		/** Ahead of a player. */
		START_AHEAD,
		/** A far-view tile that was put off. */
		FAR_VIEW,
		/** Ahead of exploration, from a screen or a command. */
		PREGENERATION,
		/** On a guess: only with idle generation on, and while the server has time to spare. */
		IDLE
	}
}
