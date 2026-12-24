package raccoonman.reterraforged.world.worldgen.structure.locate;

import org.jetbrains.annotations.Nullable;
import org.slf4j.Logger;

import com.mojang.logging.LogUtils;

import net.minecraft.core.BlockPos;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.saveddata.maps.MapId;

/** Trace the first range-ready milestone reported for an exploration-map request. */
final class ExplorerMapTiming {
	private static final Logger LOGGER = LogUtils.getLogger();

	private ExplorerMapTiming() { }

	static boolean reportReady(ServerLevel level, @Nullable MapId id, BlockPos origin,
			StructureLocateService service, StructureLocateService.Request request) {
		if (!LocateTrace.ENABLED) return false;
		var progress = service.progress(request);
		if (!progress.requiredRangesReady()) return false;
		LOGGER.info("RTF_EXPLORER_READY mapId={} originX={} originY={} originZ={} readyTick={} observedTick={} status={} blockedCandidate={}",
			id == null ? "warm" : id.id(), origin.getX(), origin.getY(), origin.getZ(), progress.lastProgressTick(),
			level.getServer().getTickCount(), progress.status(), progress.blockedCandidate());
		return true;
	}
}
