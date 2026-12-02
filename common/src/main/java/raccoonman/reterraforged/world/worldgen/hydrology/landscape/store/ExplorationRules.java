package raccoonman.reterraforged.world.worldgen.hydrology.landscape.store;

/**
 * The versions of the rules by which a world computes a landmass the first time something touches it. They are written into the
 * world record when the world is created and belong to its identity: the budget rule turns a node budget and a landmass's size into
 * its lattice spacing, the ring rule decides which sea a landmass owns. A build that changes a rule gives it a new version and
 * keeps reading worlds of the versions it still implements.
 * <p>
 * The node budget itself is not a rule: it is the exploration quality, which follows the world's preset unless the player chose
 * another in game ({@link LandmassWorldSettings}), and may change during a world's life. Each entry records the budget it was
 * computed with.
 */
public record ExplorationRules(int budgetRuleVersion, int ringRuleVersion) {
	public static final int BUDGET_RULE_VERSION = 1;
	public static final int RING_RULE_VERSION = 1;
	/** The rules a world created by this build gets, and the only ones this build computes by. */
	public static final ExplorationRules CURRENT = new ExplorationRules(BUDGET_RULE_VERSION, RING_RULE_VERSION);

	public ExplorationRules {
		if (budgetRuleVersion < 1 || ringRuleVersion < 1) {
			throw new IllegalArgumentException("Exploration rule versions are positive");
		}
	}
}
