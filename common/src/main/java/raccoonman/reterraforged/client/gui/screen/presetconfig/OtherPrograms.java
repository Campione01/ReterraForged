package raccoonman.reterraforged.client.gui.screen.presetconfig;

import java.lang.management.ManagementFactory;

import com.sun.management.OperatingSystemMXBean;

/** How much of the processors other programs take. The JVM asks the system for both values; no program is looked at. */
final class OtherPrograms {
	private OtherPrograms() {
	}

	/** The share of all processors other programs have used since the last call, from 0 to 1; 0 where the system does not say. */
	static double share() {
		if (!(ManagementFactory.getOperatingSystemMXBean() instanceof OperatingSystemMXBean system)) return 0.0;
		return share(system.getCpuLoad(), system.getProcessCpuLoad());
	}

	/** Both loads are shares of all processors, below zero or NaN where they are unknown. */
	static double share(double all, double own) {
		return all >= 0.0 && own >= 0.0 ? Math.clamp(all - own, 0.0, 1.0) : 0.0;
	}
}
