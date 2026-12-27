package raccoonman.reterraforged.world.worldgen.cell.rivermap.wetland;

import raccoonman.reterraforged.data.worldgen.preset.settings.RiverSettings;
import raccoonman.reterraforged.data.worldgen.preset.settings.WorldRules;
import raccoonman.reterraforged.world.worldgen.noise.NoiseUtil;
import raccoonman.reterraforged.world.worldgen.util.Variance;

public class WetlandConfig {
    /** One of this many rivers has a wetland: at a chance of 0.8 every second one. */
    public int skipSize;
    /** No river has one. The draws are still made, so that everything behind them stays the same. */
    public final boolean none;
    public Variance length;
    public Variance width;

    public WetlandConfig(RiverSettings.Wetland settings, int rulesVersion) {
        this.skipSize = Math.max(1, NoiseUtil.round((1.0F - settings.chance) * 10.0F));
        this.none = rulesVersion >= WorldRules.NO_WETLANDS && settings.chance <= 0.0F;
        this.length = Variance.of(settings.sizeMin, settings.sizeMax);
        this.width = Variance.of(50.0F, 150.0F);
    }
}
