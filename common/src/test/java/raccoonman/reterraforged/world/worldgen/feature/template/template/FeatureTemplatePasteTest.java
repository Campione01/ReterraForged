package raccoonman.reterraforged.world.worldgen.feature.template.template;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.lang.reflect.Proxy;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;

import net.minecraft.core.BlockPos;
import net.minecraft.world.level.LevelAccessor;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.Mirror;
import net.minecraft.world.level.block.Rotation;
import org.junit.jupiter.api.Test;

import raccoonman.reterraforged.world.worldgen.TestContexts;
import raccoonman.reterraforged.world.worldgen.feature.template.paste.PasteConfig;

class FeatureTemplatePasteTest {
    @Test
    void uncheckedPasteDoesNotUpdateBlocksSkippedByTheNextTemplate() {
        TestContexts.bootstrapMinecraft();
        var reads = new AtomicInteger();
        var world = (LevelAccessor) Proxy.newProxyInstance(LevelAccessor.class.getClassLoader(),
                new Class<?>[] {LevelAccessor.class}, (proxy, method, args) -> switch (method.getName()) {
                    case "getBlockState" -> {
                        reads.incrementAndGet();
                        yield Blocks.AIR.defaultBlockState();
                    }
                    case "setBlock" -> true;
                    default -> throw new AssertionError(method);
                });
        TemplateContext context = (pos, state) -> {};
        var config = new PasteConfig(0, false, false, true, true);
        var first = new FeatureTemplate(List.of(new BlockInfo(BlockPos.ZERO.above(), Blocks.STONE.defaultBlockState())));
        var second = new FeatureTemplate(List.of(new BlockInfo(BlockPos.ZERO.above(), Blocks.AIR.defaultBlockState())));

        assertTrue(first.pasteWorldGen(world, context, BlockPos.ZERO, Mirror.NONE, Rotation.NONE, null, config));
        assertTrue(reads.get() > 0, "the first paste must run its neighbor updates");
        reads.set(0);
        assertFalse(second.pasteWorldGen(world, context, new BlockPos(16, 0, 0), Mirror.NONE, Rotation.NONE, null, config));
        assertEquals(0, reads.get(), "the skipped block must not inherit the previous paste's index");
    }
}
