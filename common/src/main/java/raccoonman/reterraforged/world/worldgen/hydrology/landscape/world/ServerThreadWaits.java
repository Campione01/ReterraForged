package raccoonman.reterraforged.world.worldgen.hydrology.landscape.world;

import java.lang.management.ManagementFactory;
import java.lang.management.ThreadInfo;
import java.util.List;
import java.util.function.Predicate;

import org.jetbrains.annotations.Nullable;

import net.minecraft.server.commands.LocateCommand;
import net.minecraft.server.level.ServerChunkCache;
import net.minecraft.util.thread.BlockableEventLoop;
import net.minecraft.world.entity.animal.Dolphin;
import net.minecraft.world.entity.npc.VillagerTrades;
import net.minecraft.world.item.EnderEyeItem;
import net.minecraft.world.level.StructureManager;
import net.minecraft.world.level.biome.BiomeSource;
import net.minecraft.world.level.chunk.ChunkGenerator;
import net.minecraft.world.level.levelgen.structure.StructureCheck;
import net.minecraft.world.level.storage.loot.functions.ExplorationMapFunction;

/**
 * Why the server thread waits for a landmass, read from its stack once the wait is over: the most telling caller on the stack
 * (a /locate, an eye of ender, a map, a structure or biome search, a chunk loaded on the server thread), and the first frame
 * outside ReTerraForged and the JDK, which names the caller on any loader.
 */
final class ServerThreadWaits {
	private record Cause(Class<?> type, boolean subclasses, String label) {
		boolean matches(Class<?> frame) {
			return this.subclasses ? this.type.isAssignableFrom(frame) : frame == this.type || frame.getName().startsWith(this.type.getName() + "$");
		}
	}

	// Most telling first: a /locate also has a structure search on its stack, and every search a chunk cache.
	private static final List<Cause> CAUSES = List.of(new Cause(LocateCommand.class, false, "a /locate command"), new Cause(EnderEyeItem.class, false, "an eye of ender"),
		new Cause(ExplorationMapFunction.class, false, "an explorer map"), new Cause(VillagerTrades.class, false, "a villager's map trade"),
		new Cause(Dolphin.class, false, "a dolphin's treasure search"), new Cause(ChunkGenerator.class, true, "a structure search"),
		new Cause(BiomeSource.class, true, "a biome search"), new Cause(StructureCheck.class, false, "a structure placement check"),
		new Cause(StructureManager.class, false, "a structure placement check"), new Cause(ServerChunkCache.class, false, "a chunk loaded on the server thread"));
	private static final StackWalker WALKER = StackWalker.getInstance(StackWalker.Option.RETAIN_CLASS_REFERENCE);

	/** A frame of a stack: its class and method. */
	record Frame(Class<?> type, String method) {
	}

	private ServerThreadWaits() {
	}

	private static final class ChunkWait {
		static final String EVENT_LOOP = BlockableEventLoop.class.getName();
		static final String CACHE = ServerChunkCache.class.getName();
		static final List<Predicate<StackTraceElement>> FRAMES = List.of(
			frame -> frame.getClassName().equals("java.util.concurrent.locks.LockSupport") && frame.getMethodName().equals("parkNanos"),
			frame -> frame.getClassName().equals(EVENT_LOOP) && named(frame, "waitForTasks", "method_20813"),
			frame -> frame.getClassName().equals(EVENT_LOOP) && named(frame, "managedBlock", "method_18857"),
			frame -> (frame.getClassName().equals(CACHE + "$MainThreadExecutor") || frame.getClassName().equals(CACHE + "$class_4212"))
				&& named(frame, "managedBlock", "method_18857"),
			frame -> frame.getClassName().equals(CACHE) && (named(frame, "getChunk", "method_12121") || named(frame, "getChunkFuture", "method_17299"))
		);
	}

	private static boolean named(StackTraceElement frame, String named, String intermediary) {
		String method = frame.getMethodName();
		return method.equals(named) || method.equals(intermediary);
	}

	static boolean chunkBlocked(@Nullable Thread server) {
		if (server == null || server.getState() != Thread.State.TIMED_WAITING) return false;
		ThreadInfo info = ManagementFactory.getThreadMXBean().getThreadInfo(server.threadId(), 32);
		return info != null && chunkBlocked(info.getThreadState(), info.getStackTrace());
	}

	// The vanilla and C2ME cache-miss paths park through this chain.
	static boolean chunkBlocked(Thread.State state, StackTraceElement[] stack) {
		if (state != Thread.State.TIMED_WAITING) return false;
		int matched = 0;
		for (StackTraceElement frame : stack) {
			if (ChunkWait.FRAMES.get(matched).test(frame) && ++matched == ChunkWait.FRAMES.size()) return true;
		}
		return false;
	}

	/** The reason of the calling thread's wait, from its own stack. */
	static String reason() {
		return reason(WALKER.walk(frames -> frames.map(frame -> new Frame(frame.getDeclaringClass(), frame.getMethodName())).toList()));
	}

	/** @param frames innermost first, as a stack walker gives them */
	static String reason(List<Frame> frames) {
		String label = null;
		for (Cause cause : CAUSES) {
			if (frames.stream().anyMatch(frame -> cause.matches(frame.type()))) {
				label = cause.label();
				break;
			}
		}
		String caller = frames.stream().filter(frame -> !ours(frame.type().getName())).findFirst().map(frame -> frame.type().getName() + "." + frame.method()).orElse(null);
		if (label == null) {
			return caller == null ? "no caller outside ReTerraForged" : caller;
		}
		return caller == null ? label : label + ", via " + caller;
	}

	// ReTerraForged's own frames and the JDK's say nothing about who asked.
	private static boolean ours(String name) {
		return name.startsWith("raccoonman.reterraforged.") || name.startsWith("java.") || name.startsWith("jdk.") || name.startsWith("sun.")
			|| name.startsWith("it.unimi.");
	}
}
