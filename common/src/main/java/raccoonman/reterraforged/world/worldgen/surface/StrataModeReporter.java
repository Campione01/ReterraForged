package raccoonman.reterraforged.world.worldgen.surface;

import java.lang.ref.WeakReference;
import java.util.Collections;
import java.util.Map;
import java.util.WeakHashMap;
import net.minecraft.resources.ResourceKey;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.TickTask;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.biome.BiomeManager;
import net.minecraft.world.level.levelgen.RandomState;
import raccoonman.reterraforged.RTFCommon;

/** Reports each level's first observed surface mode on its server thread. */
public final class StrataModeReporter {
	// Keep the server weak too: it can reach the state through its levels.
	private static final Map<RandomState, Pending> PENDING =
			Collections.synchronizedMap(new WeakHashMap<>());

	private record Pending(ResourceLocation dimension, boolean active, WeakReference<MinecraftServer> server) {}

	private StrataModeReporter() {}

	public static void arm(RandomState state, ResourceKey<Level> dimension, boolean active, MinecraftServer server) {
		PENDING.put(state, new Pending(dimension.location(), active, new WeakReference<>(server)));
	}

	public static void observe(RandomState state, BiomeManager manager) {
		Pending pending = PENDING.remove(state);
		if (pending == null) {
			return;
		}

		MinecraftServer server = pending.server().get();
		if (server == null) {
			return;
		}

		String mode;
		if (pending.active()) {
			mode = StrataBiomeExclusions.hasVanillaBounds(manager) ? "chunk_filter" : "exact";
		} else {
			mode = "inactive";
		}
		ResourceLocation dimension = pending.dimension();
		// tell always enqueues. execute can run inline on the caller after shutdown starts.
		server.tell(new TickTask(server.getTickCount(),
				() -> RTFCommon.LOGGER.info("RTF strata exclusions: mode={} dimension={}", mode, dimension)));
	}
}
