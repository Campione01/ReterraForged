package raccoonman.reterraforged.world.worldgen.hydrology.landscape.world;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;

import raccoonman.reterraforged.world.worldgen.hydrology.runtime.StartAhead;

/**
 * The players as start-ahead wants them: positions, and velocities from the positions of the previous sample. A player seen for the
 * first time, back in this dimension, or moved faster than any travel ({@link #JUMP}, a teleport) stands still for that sample. For
 * one thread.
 */
final class PlayerMotion {
	/** Blocks per second beyond any vehicle of the game (an elytra dive is about 78). */
	static final double JUMP = 200.0;
	static final double TICKS_PER_SECOND = 20.0;

	/** One player where the game has them now: an id, the level they are in, and their block position. */
	record Sample(Object player, Object level, double x, double z, int viewBlocks) {
		Sample(Object player, Object level, double x, double z) {
			this(player, level, x, z, -1);
		}
	}

	private record Seen(Object level, double x, double z, long tick) {
	}

	private final Map<Object, Seen> seen = new HashMap<>();

	/** The players of this sample with their velocities; players not in it are forgotten. */
	List<StartAhead.Player> sample(List<Sample> samples, long tick) {
		List<StartAhead.Player> players = new ArrayList<>(samples.size());
		Set<Object> present = new HashSet<>();
		for (Sample sample : samples) {
			present.add(sample.player());
			Seen before = this.seen.put(sample.player(), new Seen(sample.level(), sample.x(), sample.z(), tick));
			double velocityX = 0.0, velocityZ = 0.0;
			if (before != null && Objects.equals(before.level(), sample.level()) && tick > before.tick()) {
				double seconds = (tick - before.tick()) / TICKS_PER_SECOND;
				velocityX = (sample.x() - before.x()) / seconds;
				velocityZ = (sample.z() - before.z()) / seconds;
				if (Math.hypot(velocityX, velocityZ) > JUMP) {
					velocityX = velocityZ = 0.0;
				}
			}
			players.add(new StartAhead.Player(sample.x(), sample.z(), velocityX, velocityZ, sample.viewBlocks()));
		}
		this.seen.keySet().retainAll(present);
		return players;
	}
}
