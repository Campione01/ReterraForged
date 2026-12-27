package raccoonman.reterraforged.world.worldgen.util;

import java.util.Locale;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.AtomicLongArray;

import org.jetbrains.annotations.Nullable;

import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.WorldGenRegion;
import net.minecraft.world.level.WorldGenLevel;
import net.minecraft.world.level.chunk.ChunkGeneratorStructureState;
import net.minecraft.world.level.levelgen.RandomState;
import raccoonman.reterraforged.world.worldgen.GeneratorContext;
import raccoonman.reterraforged.world.worldgen.RTFRandomState;

/** One server, across the dimensions whose random states acquired a generator context. */
public final class WorldGenTracker {
	public interface Host {
		WorldGenTracker reterraforged$generation();
	}

	public interface Fill {
		void reterraforged$beginFill(WorldGenTracker tracker);
		void reterraforged$failFill();
		long reterraforged$fillStart();
	}

	public interface Chunk {
		long reterraforged$noiseStart();
	}

	public enum Stage { STRUCTURES, NOISE, SURFACE, FEATURES }

	private final long created = System.nanoTime();
	private final AtomicLongArray elapsed = new AtomicLongArray(Stage.values().length);
	private final AtomicLong chunks = new AtomicLong();
	private final AtomicLong failures = new AtomicLong();
	private final AtomicInteger active = new AtomicInteger();
	private final AtomicInteger peak = new AtomicInteger();
	private final AtomicLong first = new AtomicLong(Long.MAX_VALUE);
	private final AtomicLong last = new AtomicLong(Long.MIN_VALUE);
	private final AtomicLong firstJoin = new AtomicLong(Long.MAX_VALUE);
	private final AtomicLong exploration = new AtomicLong(-1);
	private final AtomicBoolean reported = new AtomicBoolean();
	private volatile boolean enabled;
	private volatile long startup = -1;
	private volatile long spawn = -1;

	public void bind(GeneratorContext context) {
		enabled = true;
		context.generationTracker = this;
	}

	@Nullable
	public static WorldGenTracker of(RandomState state) {
		var context = (Object) state instanceof RTFRandomState rtf ? rtf.generatorContext() : null;
		return context == null ? null : context.generationTracker;
	}

	@Nullable
	public static WorldGenTracker of(ChunkGeneratorStructureState state) {
		return of(state.randomState());
	}

	@Nullable
	public static WorldGenTracker of(WorldGenLevel level) {
		return level instanceof WorldGenRegion || level instanceof ServerLevel ? of(level.getLevel().getChunkSource().randomState()) : null;
	}

	public void playerJoined() {
		if (enabled) firstJoin.compareAndSet(Long.MAX_VALUE, System.nanoTime());
	}

	public void serverReady() {
		if (enabled) startup = System.nanoTime() - created;
	}

	public boolean enabled() {
		return enabled;
	}

	public void preparedSpawn(long nanos) {
		spawn = nanos;
	}

	public long begin() {
		int count = active.incrementAndGet();
		peak.accumulateAndGet(count, Math::max);
		return System.nanoTime();
	}

	public void failed() {
		active.decrementAndGet();
		failures.incrementAndGet();
	}

	public void end(Stage stage, long start, @Nullable Object chunk) {
		long now = System.nanoTime();
		active.decrementAndGet();
		first.accumulateAndGet(start, Math::min);
		last.accumulateAndGet(now, Math::max);
		elapsed.addAndGet(stage.ordinal(), now - start);
		if (stage == Stage.NOISE) {
			chunks.incrementAndGet();
		} else if (stage == Stage.FEATURES && exploration.get() < 0 && chunk instanceof Chunk sample) {
			long fill = sample.reterraforged$noiseStart();
			if (fill != 0 && fill >= firstJoin.get() && now >= fill) exploration.compareAndSet(-1, now - fill);
		}
	}

	private static String millis(long nanos) {
		return nanos < 0 ? "n/a" : String.format(Locale.ROOT, "%.3f", nanos / 1e6);
	}

	@Nullable
	public String finish() {
		if (!enabled || !reported.compareAndSet(false, true)) return null;
		long count = chunks.get();
		long total = 0;
		for (Stage stage : Stage.values()) total += elapsed.get(stage.ordinal());
		int threads = peak.get();
		long wall = first.get() == Long.MAX_VALUE ? 0 : last.get() - first.get();
		double perThread = total > 0 ? count * 1e9 / total : 0;
		double actual = wall > 0 ? count * 1e9 / wall : 0;
		double ideal = perThread * threads;
		return String.format(Locale.ROOT, """
			ReTerraForged world generation (RTF dimensions)
			Stage times are elapsed per worker, not CPU time. Wall time includes idle gaps.
			Successful noise fills          %d
			Structures (ms)                 %s
			Noise interpolation (ms)        %s
			Surface (ms)                    %s
			Features (ms)                   %s
			Total worker time (ms)          %s
			Worker time per chunk (ms)      %.3f
			Chunks per worker second        %.2f
			Peak concurrent workers         %d
			Wall time (ms)                  %s
			Chunks per wall second          %.2f
			Estimated peak chunks/s         %.2f
			Parallel efficiency             %.1f%%
			Failed stages                   %d
			Unfinished stages               %d
			Server start to ready (ms)      %s
			Spawn preparation (ms)          %s
			First post-join chunk (ms)      %s (noise start to features end)""",
			count, millis(elapsed.get(Stage.STRUCTURES.ordinal())), millis(elapsed.get(Stage.NOISE.ordinal())),
			millis(elapsed.get(Stage.SURFACE.ordinal())), millis(elapsed.get(Stage.FEATURES.ordinal())),
			millis(total), count > 0 ? total / 1e6 / count : 0, perThread, threads, millis(wall), actual, ideal,
			ideal > 0 ? actual * 100 / ideal : 0, failures.get(), active.get(), millis(startup), millis(spawn), millis(exploration.get()));
	}
}
