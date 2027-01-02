package raccoonman.reterraforged.world.worldgen;

import java.util.HashSet;
import java.util.Set;
import java.util.concurrent.CancellationException;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.BooleanSupplier;
import java.util.function.Consumer;
import java.util.function.LongSupplier;
import java.util.function.Predicate;
import java.util.function.Supplier;

import org.jetbrains.annotations.Nullable;

import com.google.common.util.concurrent.Uninterruptibles;

import net.minecraft.core.Holder;
import net.minecraft.core.QuartPos;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.tags.BiomeTags;
import net.minecraft.world.level.LevelHeightAccessor;
import net.minecraft.world.level.biome.Biome;
import net.minecraft.world.level.biome.BiomeSource;
import net.minecraft.world.level.biome.Biomes;
import net.minecraft.world.level.chunk.ChunkGeneratorStructureState;
import raccoonman.reterraforged.world.worldgen.biome.territory.BiomeGlance;
import raccoonman.reterraforged.world.worldgen.biome.territory.BiomePatches;
import raccoonman.reterraforged.world.worldgen.cell.Cell;
import raccoonman.reterraforged.world.worldgen.cell.fluvial.FluvialOverlay;
import raccoonman.reterraforged.world.worldgen.cell.heightmap.WorldLookup;
import raccoonman.reterraforged.world.worldgen.densityfunction.CellSampler;
import raccoonman.reterraforged.world.worldgen.densityfunction.CellSamples;
import raccoonman.reterraforged.world.worldgen.densityfunction.tile.DecidedTiles;
import raccoonman.reterraforged.world.worldgen.structure.locate.LocateTickAccounting;
import raccoonman.reterraforged.world.worldgen.structure.locate.WantedStructures;

/** Limits a search to authoritative hydrology already available to it, and a synchronous one also to one second. */
public final class HydrologySearch {
	private static final long BUDGET_NANOS = TimeUnit.SECONDS.toNanos(1);
	private static final int MAX_REQUESTS = 4;
	/** How soon a search that waits for another thread notices that nobody needs its answer any more. */
	private static final long CANCEL_POLL_MILLIS = 20L;
	private static final ThreadLocal<Frame> CURRENT = new ThreadLocal<>();
	/**
	 * How many searches are open on all threads. Generation asks for its search in every block, and as good as always there is none
	 * anywhere: one read of this then answers instead of the thread's own frame.
	 */
	private static final AtomicInteger OPEN = new AtomicInteger();
	private static final Scope NO_SCOPE = () -> { };
	private static final Unavailable UNAVAILABLE = new Unavailable();
	private static final Limit LIMIT = new Limit();

	private HydrologySearch() { }

	@FunctionalInterface
	public interface Scope extends AutoCloseable {
		@Override void close();
	}

	public static final class Token {
		private Token() { }
	}

	public static final class Unavailable extends RuntimeException {
		private Unavailable() { super(null, null, false, false); }
	}

	public static final class Limit extends RuntimeException {
		private Limit() { super(null, null, false, false); }
	}

	/** How a search reads the terrain. Every one of them gets hydrology that is decided already, or {@link Unavailable}. */
	public enum Reading {
		/** As it is before the tile filters. A tile is only read where it is asked for, and only if it is there. */
		UNFILTERED,
		/** As chunk generation reads it, from tiles: those that are there and, where they are missing, {@link DecidedTiles}. */
		GENERATED,
		/** The land without any river, which nothing has to be decided for. */
		LAND
	}

	private record Request(FluvialOverlay overlay, int cellX, int cellZ) { }
	private record Frame(Token owner, Query query, @Nullable Road road, @Nullable RoadPrediction prediction) { }

	static Scope predicting(RoadPrediction prediction) {
		return enter(new Frame(null, null, null, prediction));
	}

	static @Nullable RoadPrediction prediction() {
		Frame frame = CURRENT.get();
		return frame == null ? null : frame.prediction;
	}

	/** A planner's biome call shares the scope stack, never the search policy or a generated column. */
	public static final class Road {
		private WorldLookup lookup;
		private int x, z;
		private Cell climate;

		/** Only the five surface climate axes can read a certified dry quart. Depth still needs filtered height. */
		public Scope climate(WorldLookup lookup, int x, int z, Cell cell) {
			this.lookup = lookup;
			this.x = x;
			this.z = z;
			this.climate = cell;
			return () -> this.climate = null;
		}
	}

	public static Scope roadBiome() {
		Frame frame = CURRENT.get();
		return frame == null || frame.prediction != null ? enter(new Frame(null, null, new Road(), null)) : NO_SCOPE;
	}

	/** Route costs use resident unfiltered columns. An undecided read retries outside the private search. */
	public static <T> T roadCost(Supplier<T> read) {
		if (CURRENT.get() != null && prediction() == null) return read.get();
		Query query = new Query(null, null, false, () -> false, null, new Column(false));
		query.roadCost = true;
		query.asksForHydrology = false;
		try (var scope = enter(query)) {
			return read.get();
		} catch (Unavailable cold) {
			return read.get();
		}
	}

	public static @Nullable Road road() {
		Frame frame = OPEN.get() == 0 ? null : CURRENT.get();
		return frame == null ? null : frame.road;
	}

	public static @Nullable Cell roadClimate(WorldLookup lookup, int x, int z, CellSampler.Field field) {
		Road road = road();
		if (road == null || road.climate == null || road.lookup != lookup || (x & ~3) != road.x || (z & ~3) != road.z) return null;
		return switch (field) {
			case TEMPERATURE, MOISTURE, CONTINENT, EROSION, WEIRDNESS -> road.climate;
			default -> null;
		};
	}

	private static final class Query {
		final Token owner = new Token();
		final Thread thread = Thread.currentThread();
		final ServerLevel level;
		FluvialOverlay overlay;
		FluvialOverlay resident;
		boolean roadCost;
		final BiomeSource biomes;
		final ChunkGeneratorStructureState structures;
		final boolean command;
		/** Whether the search must stop: its time is up or, for one without a time limit, it was cancelled. */
		final BooleanSupplier ended;
		final @Nullable Consumer<Runnable> background;
		final Set<Request> requests = new HashSet<>(MAX_REQUESTS);
		/** Whether it asks for the hydrology it misses. A search far beyond the player only reads what is decided already. */
		boolean asksForHydrology = true;
		boolean debug;
		Reading reading = Reading.UNFILTERED;
		@Nullable BiomeGlance glance;
		@Nullable WorldLookup bankOwner;
		@Nullable BiomePatches.Search banks;
		/** For {@link Reading#GENERATED}: the tiles that only this search has. */
		@Nullable DecidedTiles tiles;
		/** What a structure search has read of the land: the height probes of a structure look at the same places over and over. */
		@Nullable CellSamples land;
		/** What takes over the structure searches of a command that can wait for its answer. */
		@Nullable WantedStructures wanted;
		/** The command's search in which this one was started, directly or within others; null outside of a command. */
		@Nullable Query outerCommand;
		final Column column;
		boolean incomplete;
		boolean timedOut;
		boolean inBackend;

		Query(ServerLevel level, FluvialOverlay overlay, boolean command, LongSupplier clock) {
			this(level, overlay, command, clock, clock.getAsLong() + BUDGET_NANOS, null);
		}

		Query(ServerLevel level, FluvialOverlay overlay, boolean command, LongSupplier clock,
				long deadline, @Nullable Consumer<Runnable> background) {
			this(level, overlay, command, () -> clock.getAsLong() - deadline >= 0L, background, new Column(true));
		}

		Query(ServerLevel level, FluvialOverlay overlay, boolean command, BooleanSupplier ended, @Nullable Consumer<Runnable> background,
				Column column) {
			this.level = level;
			this.overlay = overlay;
			this.resident = overlay == null ? null : overlay.searchOwner();
			this.biomes = level == null ? null : level.getChunkSource().getGenerator().getBiomeSource();
			this.structures = level == null ? null : level.getChunkSource().getGeneratorState();
			this.command = command;
			this.ended = ended;
			this.background = background;
			this.column = column;
		}
	}

	/** The search's last terrain read, for all climate axes and heights of the column it looks at. */
	private static final class Column {
		final CellSampler.Cache2d sampler = new CellSampler.Cache2d();
		/** With a time limit every read checks the clock and the overlay again; without one a column stays as it was read. */
		final boolean timed;
		@Nullable WorldLookup lookup;
		Cell cell;
		int x, z;

		Column(boolean timed) {
			this.timed = timed;
		}

		Cell sample(FluvialOverlay overlay, WorldLookup lookup, int x, int z) {
			boolean hit = this.lookup == lookup && this.x == x && this.z == z;
			if (hit && !this.timed) return this.cell;
			checkTime();
			// A cold decision or an interrupted refill must leave no reusable cell.
			this.lookup = null;
			if (hit) {
				if (overlay instanceof FluvialOverlay.Lazy lazy) lazy.requireSearchReady(x, z);
			} else {
				this.cell = this.sampler.getAndUpdate(lookup, x, z, true);
				this.x = x;
				this.z = z;
			}
			this.lookup = lookup;
			return this.cell;
		}
	}

	public static boolean prepareOceanSearch(Set<Holder<Biome>> possible, Predicate<Holder<Biome>> requested) {
		Query query = current();
		if (query == null || !query.command) return false;
		boolean ocean = false;
		for (Holder<Biome> biome : possible) {
			if (!requested.test(biome)) continue;
			if (!biome.is(Biomes.OCEAN) && !biome.is(BiomeTags.IS_OCEAN)) return false;
			ocean = true;
		}
		if (ocean) query.asksForHydrology = false;
		return ocean;
	}

	/** The terrain at a block's quart position for the search on this thread. Only for a lookup that is {@link WorldLookup#inBoundedSearch}. */
	public static Cell columnCell(WorldLookup lookup, int blockX, int blockZ) {
		Query query = current();
		return query.column.sample(query.overlay, lookup, QuartPos.toBlock(QuartPos.fromBlock(blockX)), QuartPos.toBlock(QuartPos.fromBlock(blockZ)));
	}

	private static FluvialOverlay overlay(ServerLevel level) {
		if ((Object) level.getChunkSource().randomState() instanceof RTFRandomState random && random.generatorContext() != null) {
			return random.generatorContext().fluvialOverlay();
		}
		return null;
	}

	public static boolean enabled(ServerLevel level) {
		return level.getServer().isSameThread() && overlay(level) != null;
	}

	public static void requireReady(ServerLevel level, int x, int z) {
		if (!active(level)) return;
		checkTime();
		if (overlay(level) instanceof FluvialOverlay.Lazy lazy) lazy.requireSearchReady(x, z);
	}

	public static Scope open(ServerLevel level, boolean command) {
		return enter(new Query(level, overlay(level), command, System::nanoTime));
	}

	/**
	 * {@link #open(ServerLevel, boolean)} for {@code /locate structure}.
	 *
	 * @param wanted takes over every structure search of this level that this thread starts until the scope closes, whichever mod starts it
	 *        and whatever it looks for; null when the command needs its result at once and they have to look themselves
	 */
	public static Scope open(ServerLevel level, @Nullable WantedStructures wanted) {
		Query query = new Query(level, overlay(level), true, System::nanoTime);
		query.wanted = wanted;
		return enter(query);
	}

	/** What takes over a structure search of this level that starts on this thread now, or null when that search has to look itself. */
	public static @Nullable WantedStructures wanted(ServerLevel level) {
		Query query = current();
		return query != null && query.level == level ? query.wanted : null;
	}

	/** A locate/preview slice reads resident data and sends cold requests through its background mailbox. */
	public static Scope openLocate(ServerLevel level, Consumer<Runnable> background) {
		return openLocate(level, background, System::nanoTime, LocateTickAccounting.deadlineNanos(level));
	}

	/** A caller already timing a slice can share its exact deadline with nested biome lookups. */
	public static Scope openLocate(ServerLevel level, Consumer<Runnable> background, LongSupplier clock, long deadline) {
		return enter(new Query(level, overlay(level), false, clock, deadline, background));
	}

	/**
	 * A search for biomes that has no time limit, asks for no hydrology and runs beside the server thread ({@link BiomeLocate}).
	 *
	 * @param cancelled asked at every column; true ends the search with {@link Limit}
	 */
	static Scope openBiomeLocate(ServerLevel level, BooleanSupplier cancelled) {
		return openBiomeLocate(level, overlay(level), cancelled);
	}

	static Scope openBiomeLocate(@Nullable ServerLevel level, FluvialOverlay overlay, BooleanSupplier cancelled) {
		Query query = new Query(level, overlay, true, cancelled, null, new Column(false));
		query.asksForHydrology = false;
		return enter(query);
	}

	/** A single diagnostic sample, isolated from generation and from any search on the caller. */
	public static Cell debugCell(FluvialOverlay overlay, WorldLookup lookup, int x, int z) {
		try (var scope = openBiomeLocate(null, overlay, () -> false)) {
			current().debug = true;
			try {
				return columnCell(lookup, x, z);
			} catch (Unavailable cold) {
				try (var land = readLand()) {
					return columnCell(lookup, x, z);
				}
			}
		}
	}

	public static boolean debug() {
		return current().debug;
	}

	/**
	 * A search for structures under the same rules as {@link #openBiomeLocate}. It reads what chunk generation will read
	 * ({@link Reading#GENERATED}), or {@link #readLand}.
	 *
	 * @param level the level of the overlay; null only without a server
	 * @param cancelled asked again and again; true ends the search with {@link Limit}
	 */
	public static Scope openStructureLocate(@Nullable ServerLevel level, FluvialOverlay overlay, BooleanSupplier cancelled) {
		Query query = new Query(level, overlay, true, cancelled, null, new Column(false));
		query.asksForHydrology = false;
		query.reading = Reading.GENERATED;
		query.tiles = new DecidedTiles();
		query.land = new CellSamples(false, null);
		return enter(query);
	}

	/**
	 * For a place whose hydrology is not decided: until it is closed, the search on this thread reads the land without any river
	 * ({@link raccoonman.reterraforged.world.worldgen.cell.heightmap.Heightmap#applyLand}), which nothing has to be decided for.
	 */
	public static Scope readLand() {
		return read(Reading.LAND);
	}

	/**
	 * For a place whose hydrology is decided: until it is closed, the search on this thread reads the terrain as it is before the tile
	 * filters ({@link Reading#UNFILTERED}), for which no tile has to be made.
	 */
	public static Scope readUnfiltered() {
		return read(Reading.UNFILTERED);
	}

	private static Scope read(Reading reading) {
		Query query = current();
		Reading before = query.reading;
		query.reading = reading;
		return () -> {
			query.reading = before;
			query.column.lookup = null;
		};
	}

	/** A biome search can reject a column only after trying all the outcomes of its ground vote. */
	static Scope glance() {
		Query query = current();
		if (query == null) return NO_SCOPE;
		if (query.glance == null) query.glance = new BiomeGlance();
		return query.glance.active() ? NO_SCOPE : query.glance.begin();
	}

	public static @Nullable BiomeGlance alternatives() {
		Query query = current();
		return query != null && query.glance != null && query.glance.active() ? query.glance : null;
	}

	public static boolean glances() {
		return alternatives() != null;
	}

	/** One unfiltered bank window for this search only. A different lookup has a different source. */
	public static BiomePatches.Window banks(WorldLookup lookup, int x, int z) {
		Query query = current();
		if (query.banks == null || query.bankOwner != lookup) {
			query.banks = lookup.searchBanks(query.glance != null);
			query.bankOwner = lookup;
		}
		return query.banks.at(x, z);
	}

	/** Gives the land read last within {@link #readLand} the climate of water in the same place, for the reads that follow there. */
	static void setClimate(float erosion, float weirdness) {
		Cell land = current().column.cell;
		land.erosion = erosion;
		land.weirdness = weirdness;
	}

	/** Whether the search on this thread reads the land without rivers now. */
	public static boolean readsLand() {
		Query query = current();
		return query != null && query.reading == Reading.LAND;
	}

	/** The land that the structure search on this thread keeps, while it reads that; null for every other read. */
	public static @Nullable CellSamples landSamples() {
		Query query = current();
		return query != null && query.reading == Reading.LAND ? query.land : null;
	}

	/** How the search on this thread reads the terrain with this overlay, or null when no search here does. */
	public static @Nullable Reading reading(@Nullable FluvialOverlay overlay) {
		if (overlay == null) return null;
		Query query = current();
		// The level cache has only coordinates. Its first terrain read identifies the dimension.
		if (query != null && query.roadCost && query.overlay == null) {
			query.overlay = overlay;
			query.resident = overlay.searchOwner();
		}
		return query != null && query.overlay == overlay ? query.reading : null;
	}

	/** The search's own tiles. Only while {@link #reading} is {@link Reading#GENERATED}. */
	public static DecidedTiles decidedTiles() {
		return current().tiles;
	}

	public static void submitColdRequest(Runnable request) {
		Query query = current();
		if (query != null && query.background != null) query.background.accept(request);
		else request.run();
	}

	static Scope open(boolean command, LongSupplier clock) {
		return enter(new Query(null, null, command, clock));
	}

	public static Scope open(FluvialOverlay overlay, boolean command) {
		return open(overlay, command, System::nanoTime);
	}

	static Scope open(FluvialOverlay overlay, boolean command, LongSupplier clock) {
		return enter(new Query(null, overlay, command, clock));
	}

	/**
	 * Independent nested searches get their own token. When one closes incomplete, the command's search around it is incomplete too. Any other
	 * search around it is not marked: it would return nothing then, also where it has found something itself.
	 */
	public static Scope openSearch(ServerLevel level) {
		Query query = current();
		if (query != null && query.level == level && query.command && !query.inBackend) {
			query.inBackend = true;
			return () -> query.inBackend = false;
		}
		Query nested = new Query(level, overlay(level), false, System::nanoTime);
		nested.outerCommand = query == null || query.command ? query : query.outerCommand;
		Scope scope = enter(nested);
		return () -> {
			scope.close();
			if (nested.incomplete && nested.outerCommand != null) nested.outerCommand.incomplete = true;
		};
	}

	private static Scope enter(Query query) {
		return enter(new Frame(query.owner, query, null, null));
	}

	private static Scope enter(Frame frame) {
		Frame previous = CURRENT.get();
		// Counted for the whole time that the frame can be found, so a thread never misses its own search.
		OPEN.incrementAndGet();
		CURRENT.set(frame);
		return new Scope() {
			private boolean closed;

			@Override
			public void close() {
				// A second close must not take a search of another thread out of the count.
				if (this.closed) return;
				this.closed = true;
				restore(previous);
				OPEN.decrementAndGet();
			}
		};
	}

	/** Managed work can run on the search thread, but must not borrow this search's token. */
	public static Scope suspend() {
		Frame previous = CURRENT.get();
		if (previous == null) return NO_SCOPE;
		CURRENT.remove();
		return () -> restore(previous);
	}

	private static void restore(Frame previous) {
		if (previous == null) CURRENT.remove();
		else CURRENT.set(previous);
	}

	private static Query current() {
		if (OPEN.get() == 0) return null;
		Frame frame = CURRENT.get();
		return frame != null && frame.query != null && frame.owner == frame.query.owner && frame.query.thread == Thread.currentThread() ? frame.query : null;
	}

	public static Token token() {
		Query query = current();
		return query == null ? null : query.owner;
	}

	public static boolean owns(Token token) {
		Query query = current();
		return query != null && query.owner == token;
	}

	public static boolean active() { return current() != null; }

	public static boolean active(LevelHeightAccessor level) {
		Query query = current();
		return query != null && query.level == level;
	}

	public static boolean active(ChunkGeneratorStructureState structures) {
		Query query = current();
		return query != null && query.structures == structures;
	}

	public static boolean active(BiomeSource biomes) {
		Query query = current();
		return query != null && query.biomes == biomes;
	}

	/** Whether the search on this thread keeps its reads of the terrain with this overlay apart from those of generation. */
	public static boolean active(FluvialOverlay overlay) {
		Reading reading = reading(overlay);
		return reading != null && reading != Reading.GENERATED;
	}

	public static boolean activeResident(FluvialOverlay overlay) {
		Query query = current();
		return query != null && query.resident == overlay;
	}

	public static boolean incomplete() {
		Query query = current();
		return query != null && query.incomplete;
	}

	public static boolean timedOut() {
		Query query = current();
		return query != null && query.timedOut;
	}

	public static boolean isCommand() {
		Query query = current();
		return query != null && query.command;
	}

	public static void checkTime() {
		Query query = current();
		if (query != null && query.ended.getAsBoolean()) {
			query.incomplete = true;
			query.timedOut = true;
			throw LIMIT;
		}
	}

	/**
	 * What another thread makes for a search that runs beside the server thread. Never on the server thread.
	 *
	 * @throws Limit when nobody needs the answer any more
	 * @throws CompletionException with the cause for which it could not be made
	 */
	public static <T> T await(CompletableFuture<T> made) {
		for (;;) {
			checkTime();
			try {
				return Uninterruptibles.getUninterruptibly(made, CANCEL_POLL_MILLIS, TimeUnit.MILLISECONDS);
			} catch (TimeoutException notYet) {
				continue;
			} catch (ExecutionException failed) {
				throw new CompletionException(failed.getCause());
			} catch (CancellationException cancelled) {
				throw new CompletionException(cancelled);
			}
		}
	}

	public static void markIncomplete() {
		Query query = current();
		if (query != null) query.incomplete = true;
	}

	public static void skip() {
		throw unavailable();
	}

	public static Unavailable unavailable() {
		markIncomplete();
		return UNAVAILABLE;
	}

	public static boolean request(FluvialOverlay overlay, int cellX, int cellZ) {
		var query = current();
		checkTime();
		return query != null && query.asksForHydrology && query.resident == overlay
			&& query.requests.size() < MAX_REQUESTS && query.requests.add(new Request(overlay, cellX, cellZ));
	}
}
