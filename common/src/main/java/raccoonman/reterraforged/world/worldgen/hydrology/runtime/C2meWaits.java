package raccoonman.reterraforged.world.worldgen.hydrology.runtime;

import java.lang.invoke.MethodHandle;
import java.lang.invoke.MethodHandles;
import java.lang.invoke.MethodType;
import java.util.IdentityHashMap;
import java.util.concurrent.CompletableFuture;
import java.util.function.Function;

import org.jetbrains.annotations.Nullable;

import net.minecraft.server.level.GenerationChunkHolder;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.chunk.status.ChunkStatus;

/** Optional C2ME 0.4.0-alpha.0.124. Link public getters on the waiting side. No member lookup on the server query. */
final class C2meWaits {
	private static final String BASE = "com.ishland.c2me.base.common.threadstate.";
	private static final String SYSTEM = "com.ishland.c2me.rewrites.chunksystem.common.";
	private static final String FLOW = "com.ishland.flowsched.scheduler.";
	private static final @Nullable C2meWaits ACCESS = link();

	private final Class<?> wrapper = type(SYSTEM + "NewChunkHolderVanillaInterface");
	private final Class<?> task = type(SYSTEM + "threadstate.ChunkTaskWork");
	private final MethodHandle thread = getter(type(BASE + "ThreadInstrumentation"), "get", Thread.class);
	private final MethodHandle stack = getter(type(BASE + "ThreadState"), "toArray");
	private final MethodHandle level = getter(this.task, "world");
	private final MethodHandle chunk = getter(this.task, "chunkPos");
	private final MethodHandle step = getter(this.task, "status");
	private final MethodHandle upgrade = getter(this.task, "isUpgrade");
	private final MethodHandle backing = getter(this.wrapper, "getBackingHolder");
	private final MethodHandle full = getter(type(SYSTEM + "NewChunkStatus"), "fromVanillaStatus", ChunkStatus.class);
	private final MethodHandle effective = getter(type(SYSTEM + "NewChunkStatus"), "getEffectiveVanillaStatus");
	private final Flow flow = new Flow();

	private C2meWaits() throws ReflectiveOperationException {}

	private static @Nullable C2meWaits link() {
		try {
			return new C2meWaits();
		} catch (ReflectiveOperationException | LinkageError absent) {
			return null;
		}
	}

	private static Class<?> type(String name) throws ClassNotFoundException {
		return Class.forName(name, false, C2meWaits.class.getClassLoader());
	}

	private static MethodHandle getter(Class<?> type, String name, Class<?>... arguments) throws ReflectiveOperationException {
		var handle = MethodHandles.publicLookup().unreflect(type.getMethod(name, arguments));
		return handle.asType(MethodType.genericMethodType(handle.type().parameterCount()));
	}

	static @Nullable Task current() {
		if (ACCESS == null) return null;
		try {
			Object state = ACCESS.thread.invokeExact((Object) Thread.currentThread());
			if (state == null) return null;
			var work = (Object[]) (Object) ACCESS.stack.invokeExact(state);
			if (work.length == 0 || !ACCESS.task.isInstance(work[0]) || !Boolean.TRUE.equals((Object) ACCESS.upgrade.invokeExact(work[0]))) return null;
			Object step = ACCESS.step.invokeExact(work[0]);
			if (step == null) return null;
			return new Task(ACCESS.level.invokeExact(work[0]), (ChunkPos) (Object) ACCESS.chunk.invokeExact(work[0]), step);
		} catch (RuntimeException | LinkageError missing) {
			return null;
		} catch (Throwable unexpected) {
			throw propagate(unexpected);
		}
	}

	private static Error propagate(Throwable cause) {
		return cause instanceof Error error ? error : new AssertionError(cause);
	}

	record Task(Object level, ChunkPos chunk, Object step) {
		boolean reachedFrom(Object level, RiverWaits.Visible visible, GenerationChunkHolder target) {
			if (level != this.level || !ACCESS.wrapper.isInstance(target)) return false;
			try {
				Object required = ACCESS.full.invokeExact((Object) ChunkStatus.FULL);
				var persisted = target.getPersistedStatus();
				if (persisted == null || persisted == ChunkStatus.FULL) return false;
				var source = visible.reterraforged$visible(this.chunk.toLong());
				var stage = (ChunkStatus) (Object) ACCESS.effective.invokeExact(this.step);
				if (!ACCESS.wrapper.isInstance(source) || stage == null) return false;
				var disk = source.getPersistedStatus();
				if (disk == null || !disk.isBefore(stage)) return false;
				return ACCESS.flow.reaches(ACCESS.backing.invokeExact((Object) target), required, this.chunk, this.step,
					pos -> ACCESS.resident(visible, pos));
			} catch (RuntimeException | LinkageError missing) {
				return false;
			} catch (Throwable unexpected) {
				throw propagate(unexpected);
			}
		}
	}

	private @Nullable Object resident(RiverWaits.Visible visible, ChunkPos pos) {
		Object holder = visible.reterraforged$visible(pos.toLong());
		if (!this.wrapper.isInstance(holder)) return null;
		try {
			return this.backing.invokeExact(holder);
		} catch (RuntimeException | LinkageError missing) {
			return null;
		} catch (Throwable unexpected) {
			throw propagate(unexpected);
		}
	}

	/** A held chunk may be between upgrades. Its FULL future spans the handover. */
	static boolean pendingFull(GenerationChunkHolder target) {
		if (ACCESS == null || !ACCESS.wrapper.isInstance(target)) return false;
		try {
			Object required = ACCESS.full.invokeExact((Object) ChunkStatus.FULL);
			return ACCESS.flow.pending(ACCESS.backing.invokeExact((Object) target), required);
		} catch (RuntimeException | LinkageError missing) {
			return false;
		} catch (Throwable unexpected) {
			throw propagate(unexpected);
		}
	}

	/** Follow only the array published by getDependencyFuture0 for a current, unfinished upgrade. */
	static final class Flow {
		private static final int REMOVED_OR_BROKEN = 1 | 2;
		private final Class<?> holder = type(FLOW + "ItemHolder");
		private final Class<?> status = type(FLOW + "ItemStatus");
		private final Class<?> pair = type(FLOW + "KeyStatusPair");
		private final MethodHandle key = getter(this.holder, "getKey");
		private final MethodHandle flags = getter(this.holder, "getFlags");
		private final MethodHandle current = getter(this.holder, "getStatus");
		private final MethodHandle target = getter(this.holder, "getTargetStatus");
		private final MethodHandle change = getter(this.holder, "changingStatusTo");
		private final MethodHandle future = getter(this.holder, "getFutureForStatus0", this.status);
		private final MethodHandle requested = getter(this.holder, "getDependencies", this.status);
		private final MethodHandle ordinal = getter(this.status, "ordinal");
		private final MethodHandle neighbor = getter(this.pair, "key");
		private final MethodHandle need = getter(this.pair, "status");

		Flow() throws ReflectiveOperationException {}

		boolean reaches(Object root, Object required, ChunkPos chunk, Object step, Function<ChunkPos, Object> resident) throws Throwable {
			return visit(root, required, chunk, step, resident, new IdentityHashMap<>());
		}

		private int rank(Object status) throws Throwable { return (int) (Object) this.ordinal.invokeExact(status); }

		boolean pending(Object node, Object required) throws Throwable {
			synchronized (node) {
				if (((int) (Object) this.flags.invokeExact(node) & REMOVED_OR_BROKEN) != 0) return false;
				if (rank(this.target.invokeExact(node)) < rank(required) || rank(this.current.invokeExact(node)) >= rank(required)) return false;
				var result = (CompletableFuture<?>) (Object) this.future.invokeExact(node, required);
				return result != null && !result.isDone();
			}
		}

		private boolean visit(Object node, Object required, ChunkPos end, Object step, Function<ChunkPos, Object> resident,
				IdentityHashMap<Object, Boolean> visited) throws Throwable {
			if (node == null || visited.containsKey(node)) return false;
			Object next;
			Object[] links;
			CompletableFuture<?> pending;
			synchronized (node) {
				if (((int) (Object) this.flags.invokeExact(node) & REMOVED_OR_BROKEN) != 0) return false;
				if (rank(this.target.invokeExact(node)) < rank(required)) return false;
				next = this.change.invokeExact(node);
				if (next == null || rank(next) > rank(required) || rank(next) <= rank(this.current.invokeExact(node))) return false;
				pending = (CompletableFuture<?>) (Object) this.future.invokeExact(node, required);
				if (pending == null || pending.isDone()) return false;
				if (end.equals((Object) this.key.invokeExact(node))) return next == step;
				links = (Object[]) (Object) this.requested.invokeExact(node, next);
			}
			if (links == null) return false;
			visited.put(node, true);
			int minimum = rank(step);
			for (Object link : links) {
				Object dependency = this.need.invokeExact(link);
				int wanted = rank(dependency);
				if (wanted < minimum) continue;
				var pos = (ChunkPos) (Object) this.neighbor.invokeExact(link);
				// Neighbours of a generation step require strictly earlier steps.
				if (wanted == minimum && !pos.equals(end)) continue;
				if (!visit(resident.apply(pos), dependency, end, step, resident, visited)) continue;
				// Never nest holder monitors. A cancellation can detach the array while we inspect the child.
				synchronized (node) {
					return !pending.isDone() && ((int) (Object) this.flags.invokeExact(node) & REMOVED_OR_BROKEN) == 0
						&& rank(this.target.invokeExact(node)) >= rank(required)
						&& next == (Object) this.change.invokeExact(node) && links == (Object) this.requested.invokeExact(node, next);
				}
			}
			return false;
		}
	}
}
