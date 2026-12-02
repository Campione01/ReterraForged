package raccoonman.reterraforged.world.worldgen.hydrology.preparation;

import java.util.Locale;
import java.util.Map;

import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;

/**
 * The belt restoration releases a column that it lowered into a hollow below its old spill level: the supports of the column lose
 * all lift and are planed nodes again, and the ground beside them can then read a little above both the restored and the planed
 * ground. A solve reports its release count once and includes any positive residual raise.
 */
final class ReleasedOutlets {
	private static final Logger LOGGER = LogManager.getLogger("ReTerraForged");

	private ReleasedOutlets() {
	}

	static String of(Map<String, ?> statistics, String landmass) {
		if (statistics.get("13_sediment") instanceof Map<?, ?> sediment && sediment.get("beltRestoration") instanceof Map<?, ?> belt
			&& belt.get("outletsReleased") instanceof Number released && released.intValue() > 0) {
			int count = released.intValue();
			String message = count + (count == 1 ? " outlet column" : " outlet columns") + " released on landmass " + landmass;
			if (belt.get("outletLargestRaise") instanceof Number raise && raise.doubleValue() > 0.0) {
				return message + String.format(Locale.ROOT, ", largest raise left %.2f blocks", raise.doubleValue());
			}
			return message;
		}
		return null;
	}

	static void log(Map<String, ?> statistics, String landmass) {
		String message = of(statistics, landmass);
		if (message != null) LOGGER.info("REALISTIC hydrology: {}", message);
	}
}