package raccoonman.reterraforged.mixin;

import com.llamalad7.mixinextras.injector.wrapmethod.WrapMethod;
import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import net.minecraft.core.RegistryAccess;
import net.minecraft.world.level.StructureManager;
import net.minecraft.world.level.WorldGenLevel;
import net.minecraft.world.level.chunk.ChunkAccess;
import net.minecraft.world.level.chunk.ChunkGenerator;
import net.minecraft.world.level.chunk.ChunkGeneratorStructureState;
import net.minecraft.world.level.levelgen.structure.templatesystem.StructureTemplateManager;
import org.spongepowered.asm.mixin.Mixin;
import raccoonman.reterraforged.world.worldgen.util.WorldGenTracker;
import raccoonman.reterraforged.world.worldgen.util.WorldGenTracker.Stage;

@Mixin(ChunkGenerator.class)
abstract class MixinChunkGeneratorTiming {
    @WrapMethod(method = "createStructures", require = 1)
    private void reterraforged$structures(RegistryAccess registries, ChunkGeneratorStructureState state,
            StructureManager structures, ChunkAccess chunk, StructureTemplateManager templates, Operation<Void> original) {
        WorldGenTracker tracker = WorldGenTracker.of(structures.level.getServer());
        long start = tracker == null ? 0 : tracker.begin();
        boolean success = false;
        try {
            original.call(registries, state, structures, chunk, templates);
            success = true;
        } finally {
            if (tracker != null) tracker.end(Stage.STRUCTURES, start, success, chunk);
        }
    }

    @WrapMethod(method = "applyBiomeDecoration", require = 1)
    private void reterraforged$features(WorldGenLevel level, ChunkAccess chunk, StructureManager structures, Operation<Void> original) {
        WorldGenTracker tracker = WorldGenTracker.of(level.getServer());
        long start = tracker == null ? 0 : tracker.begin();
        boolean success = false;
        try {
            original.call(level, chunk, structures);
            success = true;
        } finally {
            if (tracker != null) tracker.end(Stage.FEATURES, start, success, chunk);
        }
    }
}
