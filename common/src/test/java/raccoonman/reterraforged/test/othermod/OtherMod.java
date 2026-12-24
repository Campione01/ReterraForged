package raccoonman.reterraforged.test.othermod;

import java.util.HashMap;
import java.util.List;
import java.util.Map;

import net.minecraft.core.BlockPos;
import net.minecraft.core.Holder;
import net.minecraft.world.level.levelgen.structure.Structure;

/** Stands for the mods that put structures of their own in the place of others, also where the generator searches for them. */
public final class OtherMod {
	/** It changes what the generator's search looks for, as YUNG's API does. */
	public static final Map<Holder<Structure>, Holder<Structure>> SWAPPED = new HashMap<>();
	/** It ends the generator's search with the first result of these searches of its own, as Moog's Structure Lib does with one. */
	public static final Map<Holder<Structure>, List<Search>> SEARCHED = new HashMap<>();

	/** It answers the game's check of a place itself, as BiomeSpy does, and does not pass it on. */
	public static boolean answersChecks;

	/** @param radius in steps of a placement's spacing */
	public record Search(Holder<Structure> structure, BlockPos origin, int radius) { }

	private OtherMod() {}
}
