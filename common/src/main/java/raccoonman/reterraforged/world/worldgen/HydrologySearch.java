package raccoonman.reterraforged.world.worldgen;

import java.util.HashSet;
import java.util.Set;
import java.util.concurrent.TimeUnit;
import java.util.function.Consumer;
import java.util.function.LongSupplier;
import java.util.function.Predicate;

import org.jetbrains.annotations.Nullable;

import net.minecraft.core.Holder;
import net.minecraft.core.QuartPos;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.tags.BiomeTags;
import net.minecraft.world.level.LevelHeightAccessor;
import net.minecraft.world.level.biome.Biome;
import net.minecraft.world.level.biome.BiomeSource;
import net.minecraft.world.level.biome.Biomes;
import net.minecraft.world.level.chunk.ChunkGeneratorStructureState;
import raccoonman.reterraforged.world.worldgen.cell.Cell;
import raccoonman.reterraforged.world.worldgen.cell.fluvial.FluvialOverlay;
import raccoonman.reterraforged.world.worldgen.cell.heightmap.WorldLookup;
import raccoonman.reterraforged.world.worldgen.densityfunction.CellSampler;
import raccoonman.reterraforged.world.worldgen.structure.locate.LocateTickAccounting;

/** Limits a synchronous search to authoritative hydrology already available to that search. */
public final class HydrologySearch {
	private static final long BUDGET_NANOS = TimeUnit.SECONDS.toNanos(1);
	private static final int MAX_REQUESTS = 4;
	private static final ThreadLocal<Frame> CURRENT = new ThreadLocal<>();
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

	private record Request(FluvialOverlay overlay, int cellX, int cellZ) { }
	private record Frame(Token owner, Query query) { }

	private static final class Query {
		final Token owner = new Token();
		final Thread thread = Thread.currentThread();
		final ServerLevel level;
		final FluvialOverlay overlay;
		final FluvialOverlay resident;
		final BiomeSource biomes;
		final ChunkGeneratorStructureState structures;
		final boolean command;
		final LongSupplier clock;
		final long deadline;
		final @Nullable Consumer<Runnable> background;
		final Set<Request> requests = new HashSet<>(MAX_REQUESTS);
		@Nullable OceanColumn ocean;
		boolean incomplete;
		boolean timedOut;
		boolean inBackend;

		Query(ServerLevel level, FluvialOverlay overlay, boolean command, LongSupplier clock) {
			this(level, overlay, command, clock, clock.getAsLong() + BUDGET_NANOS, null);
		}

		Query(ServerLevel level, FluvialOverlay overlay, boolean command, LongSupplier clock,
				long deadline, @Nullable Consumer<Runnable> background) {
			this.level = level;
			this.overlay = overlay;
			this.resident = overlay == null ? null : overlay.searchOwner();
			this.biomes = level == null ? null : level.getChunkSource().getGenerator().getBiomeSource();
			this.structures = level == null ? null : level.getChunkSource().getGeneratorState();
			this.command = command;
			this.clock = clock;
			this.deadline = deadline;
			this.background = background;
		}
	}

	/** One successful terrain read for the climate axes and heights of the current vanilla search column. */
	private static final class OceanColumn {
		final CellSampler.Cache2d sampler = new CellSampler.Cache2d();
		@Nullable WorldLookup lookup;
		Cell cell;
		int x, z;

		Cell sample(FluvialOverlay overlay, WorldLookup lookup, int x, int z) {
			checkTime();
			boolean hit = this.lookup == lookup && this.x == x && this.z == z;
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
		if (ocean) query.ocean = new OceanColumn();
		return ocean;
	}

	public static @Nullable Cell oceanCell(WorldLookup lookup, int blockX, int blockZ) {
		Query query = current();
		if (query == null || query.ocean == null || !lookup.inBoundedSearch()) return null;
		return query.ocean.sample(query.overlay, lookup,
			QuartPos.toBlock(QuartPos.fromBlock(blockX)), QuartPos.toBlock(QuartPos.fromBlock(blockZ)));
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

	/** A locate/preview slice reads resident data and sends cold requests through its background mailbox. */
	public static Scope openLocate(ServerLevel level, Consumer<Runnable> background) {
		return openLocate(level, background, System::nanoTime, LocateTickAccounting.deadlineNanos(level));
	}

	/** A caller already timing a slice can share its exact deadline with nested biome lookups. */
	public static Scope openLocate(ServerLevel level, Consumer<Runnable> background, LongSupplier clock, long deadline) {
		return enter(new Query(level, overlay(level), false, clock, deadline, background));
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

	/** Independent nested searches get their own token. */
	public static Scope openSearch(ServerLevel level) {
		Query query = current();
		if (query != null && query.level == level && query.command && !query.inBackend) {
			query.inBackend = true;
			return () -> query.inBackend = false;
		}
		return open(level, false);
	}

	private static Scope enter(Query query) {
		Frame previous = CURRENT.get();
		CURRENT.set(new Frame(query.owner, query));
		return () -> restore(previous);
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
		Frame frame = CURRENT.get();
		return frame != null && frame.owner == frame.query.owner && frame.query.thread == Thread.currentThread() ? frame.query : null;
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

	public static boolean active(FluvialOverlay overlay) {
		Query query = current();
		return query != null && query.overlay == overlay;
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
		if (query != null && query.clock.getAsLong() - query.deadline >= 0L) {
			query.incomplete = true;
			query.timedOut = true;
			throw LIMIT;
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
		return query != null && query.resident == overlay
			&& query.requests.size() < MAX_REQUESTS && query.requests.add(new Request(overlay, cellX, cellZ));
	}
}
