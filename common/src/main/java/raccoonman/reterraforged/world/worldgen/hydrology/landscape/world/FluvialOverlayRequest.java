package raccoonman.reterraforged.world.worldgen.hydrology.landscape.world;

import java.nio.file.Path;

import org.jetbrains.annotations.Nullable;

import net.minecraft.core.HolderGetter;
import net.minecraft.server.packs.resources.ResourceManager;
import raccoonman.reterraforged.data.worldgen.preset.settings.Preset;
import raccoonman.reterraforged.world.worldgen.noise.module.Noise;

/**
 * What a level asks its landscape for.
 *
 * @param worldRoot the save folder of the world
 * @param resources the server's resource manager (datapacks may carry a landscape)
 * @param dimension the level's dimension id, such as minecraft:overworld
 * @param seed the world's full 64-bit seed
 * @param preset the RTF preset the level generates with
 * @param noises the world's noise registry, which a landscape that follows exploration computes its landmasses with; null for a
 *        request that only reads what the store has ({@link FluvialOverlaySource#open})
 */
public record FluvialOverlayRequest(Path worldRoot, ResourceManager resources, String dimension, long seed, Preset preset,
	@Nullable HolderGetter<Noise> noises) {
	/** A request without the noise registry: the landscape is read, never computed. */
	public FluvialOverlayRequest(Path worldRoot, ResourceManager resources, String dimension, long seed, Preset preset) {
		this(worldRoot, resources, dimension, seed, preset, null);
	}
}
