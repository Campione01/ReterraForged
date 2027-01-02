package raccoonman.reterraforged.compat.roadweaver;

import java.io.IOException;
import java.lang.invoke.MethodHandle;
import java.lang.invoke.MethodHandles;
import java.lang.invoke.MethodType;
import java.nio.file.Files;
import java.util.List;
import java.util.function.Supplier;

import org.jetbrains.annotations.Nullable;
import org.objectweb.asm.ClassReader;
import org.objectweb.asm.Opcodes;
import org.objectweb.asm.tree.ClassNode;
import org.objectweb.asm.tree.MethodInsnNode;
import org.objectweb.asm.tree.MethodNode;

import com.mojang.logging.LogUtils;

import net.minecraft.core.Vec3i;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.chunk.ChunkAccess;
import raccoonman.reterraforged.platform.ModLoaderUtil;
import raccoonman.reterraforged.world.worldgen.RTFRandomState;
import raccoonman.reterraforged.world.worldgen.RoadPrediction;

/** RoadWeaver's public entry points and the host mixin that calls them together. */
public final class RoadWeaverHooks {
	private static final String MOD_ID = "roadweaver";
	private static final String INJECTOR = "net.shiroha233.roadweaver.structures.precompute.StructureInjector";
	private static final String SIGN_TEXT = "net.shiroha233.roadweaver.features.path.decoration.text.SignTextService";
	private static final String SERVER_MIXIN = "net.shiroha233.roadweaver.mixin.neoforge.ServerLevelStructureMixin";
	private static final String INJECT = "injectPendingStructures";
	private static final String READY = "onChunkReady";
	private static final String LEVEL = "Lnet/minecraft/server/level/ServerLevel;";
	private static final String CHUNK = "Lnet/minecraft/world/level/chunk/ChunkAccess;";
	private static final String POS = "Lnet/minecraft/world/level/ChunkPos;";
	private static final String INJECT_DESC = "(" + LEVEL + CHUNK + ")V";
	private static final String READY_DESC = "(" + LEVEL + POS + ")V";

	private RoadWeaverHooks() { }

	public static boolean loaded() {
		return ModLoaderUtil.isLoaded(MOD_ID);
	}

	/** Called while configuring mixins, before the optional host classes are loaded. */
	public static boolean available() {
		return loaded() && Shape.AVAILABLE;
	}

	public static List<Object> predict(ServerLevel level, Supplier<List<Object>> host) {
		if ((Object) level.getChunkSource().randomState() instanceof RTFRandomState state) {
			var context = state.generatorContext();
			if (context != null && context.fluvialOverlay() != null) return RoadPrediction.run(host, RoadWeaverHooks::position);
		}
		return host.get();
	}

	/** StructureInfo.pos() is a block position. An unknown shape requires the host's ordinary pass. */
	static @Nullable Vec3i position(Object info) {
		try {
			Object pos = info.getClass().getMethod("pos").invoke(info);
			return pos instanceof Vec3i block ? block : null;
		} catch (NoSuchMethodException changed) {
			return null;
		} catch (ReflectiveOperationException failure) {
			throw new IllegalStateException("Cannot read RoadWeaver's structure position", failure);
		}
	}

	private static final class Shape {
		private static final boolean AVAILABLE = check();

		private static boolean check() {
			try {
				if (hasPublicStatic(INJECTOR, INJECT, INJECT_DESC) && hasPublicStatic(SIGN_TEXT, READY, READY_DESC)
						&& hasCombinedCallback()) return true;
			} catch (IOException | RuntimeException exception) {
				LogUtils.getLogger().debug("Could not read RoadWeaver callback bytecode", exception);
			}
			LogUtils.getLogger().warn("RoadWeaver's structure-start callback shape is unsupported; speculative overworld structure tickets are suspended");
			return false;
		}

		// ModLauncher's Mixin bytecode provider rejects requests for untransformed classes.
		// Read the original entry from the mod file selected by the loader during discovery.
		private static ClassNode readClass(String owner) throws IOException {
			String name = owner.replace('.', '/');
			var resource = ModLoaderUtil.findModResource(MOD_ID, name + ".class");
			if (resource == null) throw new IOException("Missing RoadWeaver class " + owner);
			try (var stream = Files.newInputStream(resource)) {
				var node = new ClassNode();
				new ClassReader(stream).accept(node, ClassReader.SKIP_DEBUG | ClassReader.SKIP_FRAMES);
				if (!name.equals(node.name)) throw new IOException("Unexpected class in RoadWeaver entry " + owner);
				return node;
			}
		}

		private static boolean hasPublicStatic(String owner, String name, String descriptor) throws IOException {
			int flags = Opcodes.ACC_PUBLIC | Opcodes.ACC_STATIC;
			return readClass(owner).methods.stream()
				.anyMatch(method -> method.name.equals(name) && method.desc.equals(descriptor) && (method.access & flags) == flags);
		}

		private static boolean hasCombinedCallback() throws IOException {
			String callback = "(" + CHUNK + "Lorg/spongepowered/asm/mixin/injection/callback/CallbackInfo;)V";
			for (MethodNode method : readClass(SERVER_MIXIN).methods) {
				if (!method.desc.equals(callback)) continue;
				boolean injected = false;
				for (var instruction : method.instructions) {
					if (!(instruction instanceof MethodInsnNode call) || call.getOpcode() != Opcodes.INVOKESTATIC) continue;
					if (matches(call, INJECTOR, INJECT, INJECT_DESC)) injected = true;
					if (injected && matches(call, SIGN_TEXT, READY, READY_DESC)) return true;
				}
			}
			return false;
		}

		private static boolean matches(MethodInsnNode call, String owner, String name, String descriptor) {
			return call.owner.equals(owner.replace('.', '/')) && call.name.equals(name) && call.desc.equals(descriptor);
		}
	}

	static void publish(ServerLevel level, ChunkAccess chunk) {
		try {
			RuntimeHooks.INJECT_PENDING.invokeExact(level, chunk);
			RuntimeHooks.SIGN_READY.invokeExact(level, chunk.getPos());
		} catch (RuntimeException | Error e) {
			throw e;
		} catch (Throwable e) {
			throw new IllegalStateException("RoadWeaver could not publish deferred structure starts", e);
		}
	}

	private static final class RuntimeHooks {
		private static final MethodHandle INJECT_PENDING = bind(INJECTOR, INJECT, ChunkAccess.class);
		private static final MethodHandle SIGN_READY = bind(SIGN_TEXT, READY, ChunkPos.class);

		private static MethodHandle bind(String owner, String name, Class<?> secondArgument) {
			try {
				Class<?> target = Class.forName(owner, false, RoadWeaverHooks.class.getClassLoader());
				return MethodHandles.publicLookup().findStatic(target, name, MethodType.methodType(void.class, ServerLevel.class, secondArgument));
			} catch (ReflectiveOperationException e) {
				throw new IllegalStateException("RoadWeaver callback changed after mixin configuration", e);
			}
		}
	}
}
