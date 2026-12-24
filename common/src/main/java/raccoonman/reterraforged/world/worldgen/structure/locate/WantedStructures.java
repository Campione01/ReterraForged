package raccoonman.reterraforged.world.worldgen.structure.locate;

import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.Map;
import java.util.Set;

import org.jetbrains.annotations.Nullable;

import net.minecraft.core.BlockPos;
import net.minecraft.core.Holder;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.levelgen.structure.Structure;
import net.minecraft.world.level.levelgen.structure.placement.StructurePlacement;
import raccoonman.reterraforged.world.worldgen.HydrologySearch;

/**
 * What one {@code /locate structure} looks for. While its scope is open on the server thread
 * ({@link HydrologySearch#open(ServerLevel, WantedStructures)}), a search of the generator still finds out where its structures can be
 * placed, and other mods can still answer it, give it other structures or start a search of their own. Every one of these searches ends
 * there, and {@link StructureLocate} does the looking.
 */
public final class WantedStructures {
	private final Map<StructurePlacement, Set<Holder<Structure>>> placements = new LinkedHashMap<>();
	private @Nullable LocateCursor.Plan plan;
	private boolean severalOrigins;

	/**
	 * A search of the generator has the placements of its structures.
	 *
	 * @param seed of the level's structure placement
	 * @param radius in steps of a placement's spacing; concentric rings are always searched as a whole
	 * @return whether that search is to stop now
	 */
	public boolean placed(Map<StructurePlacement, Set<Holder<Structure>>> placements, long seed, BlockPos origin, int radius) {
		if (placements.isEmpty()) return false;
		this.severalOrigins |= this.plan != null && !this.plan.origin().equals(origin);
		if (this.severalOrigins) {
			// The place nearest to one of them need not be the nearest to the others.
			this.plan = null;
			HydrologySearch.markIncomplete();
			return true;
		}
		// Another mod can make several searches of one. They are done together, so that nothing it looks for gets lost.
		placements.forEach((rule, structures) -> this.placements.computeIfAbsent(rule, key -> new LinkedHashSet<>()).addAll(structures));
		int farthest = this.plan == null ? radius : Math.max(this.plan.radius(), radius);
		this.plan = LocateCursor.Plan.capture(this.placements, seed, origin.immutable(), farthest);
		return true;
	}

	/**
	 * The search that is left to do. Null when no search of the generator had anything to look for, and when they had different origins; the
	 * command's own search is incomplete then.
	 */
	public @Nullable StructureLocate search(ServerLevel level) {
		return this.plan == null ? null : StructureLocate.of(level, this.plan);
	}
}
