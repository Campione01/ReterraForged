package raccoonman.reterraforged.world.worldgen.cell.rivermap.river;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.util.Random;

import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import raccoonman.reterraforged.data.worldgen.preset.settings.WorldRules;
import raccoonman.reterraforged.world.worldgen.GeneratorContext;
import raccoonman.reterraforged.world.worldgen.TestContexts;
import raccoonman.reterraforged.world.worldgen.cell.continent.Continent;

class WetlandDrawsTest {
    @BeforeAll
    static void bootstrap() {
        TestContexts.bootstrapMinecraft();
    }

    /** Without wetlands the rivers that are drawn behind them stay where they are. */
    @Test
    void aChanceOfZeroLeavesTheRandomSourceWhereAWetlandWouldHaveLeftIt() {
        GeneratorContext context = TestContexts.cached(42);
        context.preset.rivers().wetlands.chance = 0.0F;
        // The first number of Random(0) below 10 is 0: this river is drawn for a wetland.
        Random before = new Random(0);
        Random now = new Random(0);
        assertEquals(1, wetlands(context, WorldRules.NO_WETLANDS - 1, before));
        assertEquals(0, wetlands(context, WorldRules.NO_WETLANDS, now));
        assertEquals(before.nextLong(), now.nextLong());
    }

    private static int wetlands(GeneratorContext context, int rulesVersion, Random random) {
        context.preset = TestContexts.withRules(context.preset, rulesVersion);
        var generator = new BaseRiverGenerator<Continent>(null, context) {};
        var settings = BaseRiverGenerator.creatSettings(new Random(1));
        var river = new RiverCarver(new River(0, 0, 3000, 0), RiverWarp.NONE, generator.main, settings, context.levels);
        var builder = Network.builder(river);
        generator.generateWetlands(builder, random);
        return builder.wetlands.size();
    }
}
