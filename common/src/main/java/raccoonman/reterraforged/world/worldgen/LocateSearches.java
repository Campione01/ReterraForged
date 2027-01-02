package raccoonman.reterraforged.world.worldgen;

import java.util.ArrayDeque;
import java.util.List;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.FutureTask;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.function.BooleanSupplier;
import java.util.function.Consumer;
import java.util.function.Supplier;

import org.jetbrains.annotations.Nullable;
import org.slf4j.Logger;

import com.google.common.util.concurrent.Uninterruptibles;
import com.mojang.logging.LogUtils;

import net.minecraft.commands.CommandResultCallback;
import net.minecraft.commands.CommandSourceStack;
import net.minecraft.network.chat.Component;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import raccoonman.reterraforged.concurrent.ThreadPools;

/**
 * The searches of {@code /locate} and {@code /rtf locate} that run beside the server thread.
 * They run one at a time, in the order they were asked, whatever they look for. Everything in here belongs to the server thread, except
 * {@link Search#run}.
 */
public final class LocateSearches {
	private static final Logger LOGGER = LogUtils.getLogger();
	/** How long a command waits for its answer before it says that the search goes on. */
	static final long ANSWER_AT_ONCE_NANOS = TimeUnit.MILLISECONDS.toNanos(5);
	/** How long a stopping server waits for a cancelled search, which first finishes the river map it may be making. */
	private static final long STOP_WAIT_SECONDS = 5L;

	private final ArrayDeque<Job<?>> jobs = new ArrayDeque<>();
	private @Nullable Thread searcher;

	/** The server, which keeps its one service. */
	public interface Host {
		/** Made on first use. Server thread only. */
		LocateSearches reterraforged$locateSearches();
	}

	public static LocateSearches of(MinecraftServer server) {
		return ((Host) server).reterraforged$locateSearches();
	}

	/** One search for an answer of type {@code A}. */
	@FunctionalInterface
	public interface Search<A> {
		/**
		 * The whole search, on a thread of its own.
		 *
		 * @param cancelled true once nobody waits for the answer any more; the search then ends as soon as it can
		 */
		A run(BooleanSupplier cancelled);

		/** Server thread, including time in the queue. Only a search with a deadline supplies a timeout answer. */
		default @Nullable A expired() { return null; }

		/** Every server tick while the search runs, on the server thread: does for it what only that thread may do, and never waits. */
		default void tick() { }

		/**
		 * Once, on the server thread, when the search has ended or nobody waits for it any more: gives back what {@link #tick} took, and
		 * never throws. {@link #run} may not have returned yet.
		 */
		default void release() { }
	}

	public enum Presence {
		HERE, OTHER_DIMENSION,
		/** The asker is still there, but no longer the world of the question: a reload has taken its place. Only a biome area search asks for this. */
		WORLD_REPLACED,
		GONE
	}

	/**
	 * Someone an answer still reaches after the command has returned.
	 *
	 * @param identity what makes two commands come from the same one: a player's connection, or the server for its console
	 * @param source where the answer is sent
	 * @param presence looked up on the server thread before anything is sent
	 */
	public record Asker(Object identity, CommandSourceStack source, Supplier<Presence> presence) {

		/** Null for a source that needs the result as the command returns: command blocks, functions, {@code execute store}, rcon. */
		public static @Nullable Asker of(CommandSourceStack source, ServerLevel level) {
			MinecraftServer server = source.getServer();
			if (server.isStopped() || source.isSilent() || source.callback() != CommandResultCallback.EMPTY) return null;
			// The source object has no getter, but withSource returns the same stack only for the source it already has.
			if (source.withSource(server) == source) return new Asker(server, source, () -> Presence.HERE);
			for (ServerPlayer player : server.getPlayerList().getPlayers()) {
				if (source.withSource(player) == source) return of(source, level, player);
			}
			return null;
		}

		private static Asker of(CommandSourceStack source, ServerLevel level, ServerPlayer player) {
			MinecraftServer server = source.getServer();
			var connection = player.connection;
			var dimension = player.level().dimension();
			return new Asker(connection, source, () -> {
				// A respawn makes a new player on the same connection.
				ServerPlayer now = server.getPlayerList().getPlayer(player.getUUID());
				if (now == null || now.connection != connection) return Presence.GONE;
				boolean stayed = now.level().dimension() == dimension && server.getLevel(level.dimension()) == level;
				return stayed ? Presence.HERE : Presence.OTHER_DIMENSION;
			});
		}
	}

	/**
	 * Searches, and waits a moment for the answer. A question that is already being searched for the same asker is not searched twice.
	 *
	 * @param question what makes two searches the same; compared with equals
	 * @param late gets the answer in a later server tick, if this returned null and the asker is still there
	 * @return the answer, or null while the search goes on
	 */
	public <A> @Nullable A ask(Asker asker, Object question, Search<A> search, Consumer<A> late) {
		for (Job<?> job : this.jobs) {
			if (job.asker.identity() == asker.identity() && job.question.equals(question)) return null;
		}
		var job = new Job<A>(asker, question, search, late);
		this.jobs.add(job);
		this.startNext();
		A answer = job.started ? job.answerAtOnce() : null;
		if (answer != null) {
			this.jobs.remove(job);
			search.release();
		}
		return answer;
	}

	/** The explicit command can stop only its own area searches, never a vanilla locate. */
	boolean cancelAreas(Asker asker) {
		return this.jobs.removeIf(job -> {
			if (job.asker.identity() != asker.identity() || !(job.question instanceof BiomeAreaLocate.Question)) return false;
			job.cancel();
			return true;
		});
	}

	/** Drops what nobody waits for any more, sends a finished answer, starts the next search and serves the running one. Server tick. */
	public void tick() {
		if (this.jobs.isEmpty()) return;
		for (Job<?> job : List.copyOf(this.jobs)) {
			Presence presence = job.asker.presence().get();
			if (presence == Presence.HERE) {
				this.expireIfDue(job);
				continue;
			}
			this.jobs.remove(job);
			job.cancel();
			if (presence == Presence.OTHER_DIMENSION) {
				job.asker.source().sendFailure(Component.translatable("reterraforged.command.locate.dimensionChanged"));
			} else if (presence == Presence.WORLD_REPLACED) {
				job.asker.source().sendFailure(BiomeAreaCommand.cancelled());
			}
		}
		Job<?> first = this.jobs.peek();
		if (first != null && first.work.isDone()) {
			this.jobs.remove();
			first.report();
		}
		this.startNext();
		Job<?> running = this.jobs.peek();
		if (running == null || !running.started) return;
		try {
			running.search.tick();
		} catch (RuntimeException failure) {
			this.jobs.remove();
			running.cancel();
			running.fail(failure);
		}
	}

	/** Ends every search without an answer. For a stopping server, before its levels close. */
	public void close() {
		for (Job<?> job : this.jobs) job.cancel();
		this.jobs.clear();
		if (this.searcher == null) return;
		Uninterruptibles.joinUninterruptibly(this.searcher, STOP_WAIT_SECONDS, TimeUnit.SECONDS);
		if (this.searcher.isAlive()) {
			LOGGER.warn("A cancelled /locate search still runs {} s after the server began to stop", STOP_WAIT_SECONDS);
		}
	}

	private void startNext() {
		Job<?> next = this.jobs.peek();
		if (next == null || next.started || this.searcher != null && this.searcher.isAlive()) return;
		next.started = true;
		// On a tie a climate lookup keeps the last match of its thread, so only a new thread always finds the same place.
		this.searcher = new Thread(ThreadPools.RTF_GROUP, next.work, "RTF locate");
		this.searcher.setDaemon(true);
		// Below the server thread, whose raised priority it would inherit, but not behind the worldgen workers: a player waits for it.
		this.searcher.setPriority(Thread.NORM_PRIORITY);
		this.searcher.start();
	}

	private <A> void expireIfDue(Job<A> job) {
		A timeout = job.search.expired();
		if (timeout == null || !this.jobs.remove(job)) return;
		job.cancel();
		try {
			job.late.accept(timeout);
		} catch (RuntimeException failure) {
			job.fail(failure);
		}
	}

	private static final class Job<A> {
		final Asker asker;
		final Object question;
		final Search<A> search;
		final Consumer<A> late;
		final FutureTask<A> work = new FutureTask<>(this::search);
		boolean started;

		Job(Asker asker, Object question, Search<A> search, Consumer<A> late) {
			this.asker = asker;
			this.question = question;
			this.search = search;
			this.late = late;
		}

		/** Runs on the search thread. */
		private A search() {
			return this.search.run(this.work::isCancelled);
		}

		void cancel() {
			this.work.cancel(false);
			this.search.release();
		}

		@Nullable A answerAtOnce() {
			try {
				return Uninterruptibles.getUninterruptibly(this.work, ANSWER_AT_ONCE_NANOS, TimeUnit.NANOSECONDS);
			} catch (TimeoutException | ExecutionException later) {
				// The next ticks send the answer or report the failure.
				return null;
			}
		}

		/** Sends the finished answer. */
		void report() {
			this.search.release();
			try {
				this.late.accept(Uninterruptibles.getUninterruptibly(this.work));
			} catch (ExecutionException | RuntimeException failure) {
				this.fail(failure);
			}
		}

		/** A failure is logged and told as for any command, and does not reach the server tick. */
		void fail(Exception failure) {
			LOGGER.error("A /locate search failed", failure);
			this.asker.source().sendFailure(Component.translatable("command.failed"));
		}
	}
}
