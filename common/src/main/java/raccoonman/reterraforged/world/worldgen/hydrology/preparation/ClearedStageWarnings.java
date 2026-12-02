package raccoonman.reterraforged.world.worldgen.hydrology.preparation;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;

import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;

/**
 * At its bound a finishing stage of the core takes back all of its lift, not only the lift around the hollow that is left: the
 * belt restoration (outletLiftCleared) and the terrace attenuation (treadsCleared). The solve goes on; each clear is reported once.
 */
final class ClearedStageWarnings {
	private static final Logger LOGGER = LogManager.getLogger("ReTerraForged");

	private ClearedStageWarnings() {
	}

	static List<String> of(Map<String, ?> statistics, String landmass) {
		List<String> messages = new ArrayList<>(2);
		if (statistics.get("13_sediment") instanceof Map<?, ?> sediment && sediment.get("beltRestoration") instanceof Map<?, ?> belt
			&& Boolean.TRUE.equals(belt.get("outletLiftCleared"))) {
			messages.add("landmass " + landmass + ": the belt restoration took all of its lift back after " + belt.get("outletRounds")
				+ " measures; the belt reads as planed");
		}
		if (statistics.get("18_terraceDrainage") instanceof Map<?, ?> terrace && Boolean.TRUE.equals(terrace.get("treadsCleared"))) {
			messages.add("landmass " + landmass + ": the terrace attenuation took all treads back after " + terrace.get("rounds")
				+ " measures; the landmass has no terraces");
		}
		return messages;
	}

	static void log(Map<String, ?> statistics, String landmass) {
		for (String message : of(statistics, landmass)) LOGGER.warn("REALISTIC hydrology: {}", message);
	}
}
