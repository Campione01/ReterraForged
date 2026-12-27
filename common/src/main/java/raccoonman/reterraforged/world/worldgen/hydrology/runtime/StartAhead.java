package raccoonman.reterraforged.world.worldgen.hydrology.runtime;

import java.util.ArrayList;
import java.util.Collection;
import java.util.Comparator;
import java.util.List;
import java.util.Objects;

/**
 * Asks a lazy overlay for landmasses before anyone has to wait for them. The game tells it where the players are and where
 * they are about to be; it names the land near those places on the coarse land bitmap and the overlay starts what is not there
 * yet, in the background. Nothing here waits, and nothing here changes an answer: it only moves computations earlier.
 * <ul>
 * <li>Around every player: the landmasses with coarse land within the ring, {@link #RING_BLOCKS} unless the player's settings
 * name another distance or none.</li>
 * <li>Ahead of a moving player: those within {@link #ARRIVAL_BLOCKS} of the way from the player to twice the ring's distance
 * ({@link #LOOK_AHEAD_BLOCKS}) along the velocity, extended for work that needs an earlier start.</li>
 * <li>At a target the player is about to jump to: only the immediate landing area starts at
 * {@link LandmassPriority#ARRIVAL}. The actual portal lease covers the possible vanilla exits.</li>
 * </ul>
 * Positions are blocks of the dimension the overlay generates; whoever calls converts (a Nether portal's far side is eight
 * times the Nether's coordinates).
 */
public final class StartAhead {
	public static final int RING_BLOCKS = 2048;
	public static final int LOOK_AHEAD_BLOCKS = 2 * RING_BLOCKS;
	/** The width of the walking and flying look-ahead, including the landmass trigger distance. */
	public static final int ARRIVAL_BLOCKS = 1280;
	private static final int LANDING_HINT_BLOCKS = 48;
	private static final int COURSE_LOOK_AHEAD_SECONDS = 90;
	// Slower than this, in blocks per second, a player is not going anywhere.
	static final double MOVING = 1.0;
	// Positions are rounded to this many blocks, so that a player standing or walking a few blocks asks the same thing again.
	static final int STEP = 64;

	/** A negative view distance marks a hint without an independent course, such as a projected portal exit. */
	public record Player(double x, double z, double velocityX, double velocityZ, int viewBlocks) {
		public Player(double x, double z, double velocityX, double velocityZ) {
			this(x, z, velocityX, velocityZ, -1);
		}
	}

	/** Why a player is about to be somewhere else. */
	public enum Reason { PORTAL, TELEPORT, RESPAWN, OTHER }

	private final LazyFluvialOverlay overlay;

	public StartAhead(LazyFluvialOverlay overlay) {
		this.overlay = Objects.requireNonNull(overlay, "overlay");
	}

	/**
	 * The ring's radius now, the player's setting ({@link #RING_BLOCKS} in a new world): 0 means no start ahead of players, as the
	 * store's settings define it. Targets ({@link #target}) are asked for either way.
	 */
	public int ringBlocks() {
		return Math.max(0, this.overlay.exploration().settings().get().startAheadBlocks());
	}

	/**
	 * Where the players are now. Call it regularly, once a second is plenty: asking again for what is already asked for costs a
	 * scan of a few hundred coarse nodes on the overlay's own thread.
	 */
	public void players(Collection<Player> players) {
		this.players(players, LandmassPriority.START_AHEAD);
	}

	/** Locate the player's immediate course even when there is no idle time. */
	public void idlePlayers(Collection<Player> players) {
		this.players(players, LandmassPriority.IDLE);
	}

	private void players(Collection<Player> players, LandmassPriority priority) {
		int ring = this.ringBlocks();
		this.overlay.approach(ring == 0 ? List.of() : players);
		var settings = this.overlay.exploration().settings().get();
		if (ring == 0) return;
		for (Player player : players) {
			if (settings.paused() || player.viewBlocks() < 0) continue;
			this.overlay.enqueue(course(player));
		}
		int limit = priority == LandmassPriority.IDLE ? this.overlay.aheadLimit() : 0;
		boolean quick = limit > 0 && this.overlay.effectiveFastMode(settings);
		for (Player player : players) {
			int x = round(player.x()), z = round(player.z());
			this.overlay.enqueue(around(x, z, x, z, ring, priority, "RING", priority != LandmassPriority.IDLE));
			if (priority == LandmassPriority.IDLE && this.overlay.exploration().settings().get().idleNeighbourCount() > 0) {
				this.overlay.enqueue(around(x, z, x, z, ring, priority, "NEIGHBOURS", false));
			}
			double speed = Math.hypot(player.velocityX(), player.velocityZ());
			if (speed >= MOVING) {
				double reach = 2.0 * ring;
				if (limit > 0 && player.viewBlocks() >= 0) {
					// The longer speculative survey for a large island follows the player's course hints.
					double needed = speed * (quick ? 90 : 600) / limit + player.viewBlocks() + AheadBudget.SEA_MARGIN - ARRIVAL_BLOCKS;
					if (needed > reach) reach = needed + speed + Math.sqrt(2) * STEP;
				}
				int toX = round(player.x() + player.velocityX() / speed * reach), toZ = round(player.z() + player.velocityZ() / speed * reach);
				this.overlay.enqueue(around(x, z, toX, toZ, ARRIVAL_BLOCKS, priority, "LOOK_AHEAD", priority != LandmassPriority.IDLE));
			}
		}
	}

	// The round ends add the view and sea margin once, including when the player stands still.
	static LazyFluvialOverlay.Wanted course(Player player) {
		int x = block(player.x()), z = block(player.z());
		int toX = block(player.x() + COURSE_LOOK_AHEAD_SECONDS * player.velocityX());
		int toZ = block(player.z() + COURSE_LOOK_AHEAD_SECONDS * player.velocityZ());
		return around(x, z, toX, toZ, player.viewBlocks() + AheadBudget.SEA_MARGIN, LandmassPriority.START_AHEAD, "PLAYER_COURSE", true);
	}

	static boolean courseOrRing(LazyFluvialOverlay.Wanted hint) {
		return hint.radius() >= 0 && (hint.priority() == LandmassPriority.START_AHEAD || hint.priority() == LandmassPriority.IDLE)
			&& ("PLAYER_COURSE".equals(hint.reason()) || "LOOK_AHEAD".equals(hint.reason()) || "RING".equals(hint.reason()));
	}

	record Site(int x, int z, double first, double distance) {}

	/** When the advancing disc first touches each coarse site, in blocks along the course. */
	static List<Site> sites(LazyFluvialOverlay.Wanted hint, int seaReach) {
		int step = CoarseLandBitmap.SPACING;
		// A cell inside the corridor can need a LAND site outside it for sea ownership.
		int radius = hint.radius() + seaReach;
		int minX = Math.ceilDiv(Math.min(hint.fromX(), hint.toX()) - radius, step);
		int maxX = Math.floorDiv(Math.max(hint.fromX(), hint.toX()) + radius, step);
		int minZ = Math.ceilDiv(Math.min(hint.fromZ(), hint.toZ()) - radius, step);
		int maxZ = Math.floorDiv(Math.max(hint.fromZ(), hint.toZ()) + radius, step);
		double dx = hint.toX() - hint.fromX(), dz = hint.toZ() - hint.fromZ();
		double length = Math.hypot(dx, dz);
		List<Site> sites = new ArrayList<>();
		for (int z = minZ; z <= maxZ; z++) {
			for (int x = minX; x <= maxX; x++) {
				double px = (double) x * step - hint.fromX(), pz = (double) z * step - hint.fromZ();
				double along = length == 0 ? 0 : (px * dx + pz * dz) / length;
				double across = length == 0 ? Math.hypot(px, pz) : (px * dz - pz * dx) / length;
				if (Math.abs(across) > radius) continue;
				double half = Math.sqrt((double) radius * radius - across * across);
				if (along + half < 0 || along - half > length) continue;
				sites.add(new Site(x, z, Math.max(0, along - half), px * px + pz * pz));
			}
		}
		sites.sort(Comparator.comparingDouble(Site::first).thenComparingDouble(Site::distance));
		return sites;
	}

	/** A player is about to be at block (x, z): call it when a portal is entered or a teleport is decided, before the move. */
	public void target(double x, double z, Reason reason) {
		this.landing(x, z, reason.name());
	}

	/** A world is entered again at block (x, z): opens what is kept there. What is not kept starts when the player is there. */
	public void entry(double x, double z) {
		this.landing(x, z, LazyFluvialOverlay.KEPT_REQUEST);
	}

	private void landing(double x, double z, String reason) {
		boolean exact = this.overlay.hasCellDiscovery();
		int blockX = exact ? block(x) : round(x), blockZ = exact ? block(z) : round(z);
		int radius = exact ? LANDING_HINT_BLOCKS : ARRIVAL_BLOCKS;
		if (exact && this.overlay.ready(blockX - radius, blockZ - radius, blockX + radius, blockZ + radius)) return;
		this.overlay.enqueue(around(blockX, blockZ, blockX, blockZ, radius, LandmassPriority.ARRIVAL, reason, false));
	}

	private static int block(double coordinate) {
		return (int) Math.clamp(Math.floor(coordinate), -30_000_000.0, 30_000_000.0);
	}

	private static int round(double coordinate) {
		return (int) Math.clamp(Math.floor(coordinate / STEP) * STEP, -30_000_000.0, 30_000_000.0);
	}

	// The coarse nodes within the radius of the segment lie in the segment's box of nodes, widened by the radius.
	private static LazyFluvialOverlay.Wanted around(int fromX, int fromZ, int toX, int toZ, int radius, LandmassPriority priority, String reason, boolean nearPlayer) {
		return new LazyFluvialOverlay.Wanted(Math.floorDiv(Math.min(fromX, toX) - radius, CoarseLandBitmap.SPACING),
			Math.floorDiv(Math.min(fromZ, toZ) - radius, CoarseLandBitmap.SPACING), Math.ceilDiv(Math.max(fromX, toX) + radius, CoarseLandBitmap.SPACING),
			Math.ceilDiv(Math.max(fromZ, toZ) + radius, CoarseLandBitmap.SPACING), fromX, fromZ, toX, toZ, radius, priority, reason, 0, 0, 0, 0, null, nearPlayer);
	}
}
