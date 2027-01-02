package raccoonman.reterraforged.compat.hooks;

import java.lang.invoke.MethodHandle;
import java.lang.invoke.MethodHandleProxies;
import java.lang.invoke.MethodHandles;
import java.lang.invoke.MethodType;
import java.util.function.Consumer;

import com.mojang.logging.LogUtils;

import net.minecraft.nbt.Tag;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.chunk.ChunkAccess;
import raccoonman.reterraforged.world.worldgen.surface.fluvial.FluvialFreezeProtection;

/** ByePregen's raw saves bypass ChunkSerializer.write, including on C2ME's serializer thread. */
public final class ByePregenChunkSave {
	private static final String API = "com.moepus.byepregen.api.chunksave.";
	private static final String BRANCH = "byepregen-chunk-save";
	private static final String REGISTRY = API + "ChunkSaveHandlerRegistry";
	private static final String REGISTER = "(Lnet/minecraft/resources/ResourceLocation;Lcom/moepus/byepregen/api/chunksave/ChunkSaveHandler;)V";

	private ByePregenChunkSave() {
	}

	/** Called once in the NeoForge mod constructor, before any world can save. */
	public static void register(boolean serverRunning) {
		var log = LogUtils.getLogger();
		if (serverRunning) log.warn("[reterraforged] Late ByePregen registration for {} after server start", FluvialFreezeProtection.NBT_KEY);
		register(ByePregenChunkSave.class.getClassLoader(), ClassFiles::read, log::warn);
	}

	static void register(ClassLoader loader, OptionalHooks.ClassSource source, Consumer<String> warn) {
		var contract = new OptionalHooks.Contract("byepregen", BRANCH, REGISTRY.replace('.', '/'), "register", REGISTER);
		try {
			if (!contract.available(source, warn)) return;
			var registry = Class.forName(REGISTRY, false, loader);
			var handler = Class.forName(API + "ChunkSaveHandler", false, loader);
			var writer = Class.forName(API + "ChunkSaveWriter", false, loader);
			var putTag = MethodHandles.publicLookup().findVirtual(writer, "putTag", MethodType.methodType(void.class, String.class, Tag.class));
			var write = MethodHandles.lookup().findStatic(ByePregenChunkSave.class, "write",
				MethodType.methodType(void.class, MethodHandle.class, ServerLevel.class, ChunkAccess.class, Object.class));
			var callback = MethodHandleProxies.asInterfaceInstance(handler, write.bindTo(putTag));
			// The registry keeps the first handler and warns on an ID collision. Never unregister another mod's handler.
			var id = ResourceLocation.parse(FluvialFreezeProtection.NBT_KEY);
			registry.getMethod("register", ResourceLocation.class, handler).invoke(null, id, callback);
			LogUtils.getLogger().info("[reterraforged] Submitted ByePregen chunk save handler {}", id);
		} catch (ReflectiveOperationException | RuntimeException | LinkageError failure) {
			warn.accept("[reterraforged] hook unavailable: " + BRANCH + " -> " + failure);
		}
	}

	private static void write(MethodHandle putTag, ServerLevel level, ChunkAccess chunk, Object writer) throws Throwable {
		var tag = FluvialFreezeProtection.encode(chunk);
		if (tag != null) putTag.invoke(writer, FluvialFreezeProtection.NBT_KEY, tag);
	}
}
