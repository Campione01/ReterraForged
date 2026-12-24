package raccoonman.reterraforged.world.worldgen.hydrology.landscape.world;

import net.minecraft.core.registries.Registries;
import net.minecraft.resources.ResourceKey;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.dimension.LevelStem;

/**
 * Defines which server levels may consume the precomputed world repository.
 *
 * Temporary levels created by other mods are not backed by a registered
 * LevelStem. They must not import a persistent world's REALISTIC bundle.
 */
public final class WorldFluvialInitializationPolicy {
    private WorldFluvialInitializationPolicy() {
    }

    public static boolean isPersistentServerLevel(ServerLevel level) {
        if (level == null) return false;
        ResourceKey<LevelStem> levelStem = ResourceKey.create(Registries.LEVEL_STEM, level.dimension().location());
        return level.registryAccess().registryOrThrow(Registries.LEVEL_STEM).containsKey(levelStem.location());
    }
}