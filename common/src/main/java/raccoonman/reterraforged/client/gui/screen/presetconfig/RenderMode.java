package raccoonman.reterraforged.client.gui.screen.presetconfig;

import java.awt.Color;

import raccoonman.reterraforged.world.worldgen.cell.Cell;
import raccoonman.reterraforged.world.worldgen.cell.heightmap.Levels;
import raccoonman.reterraforged.world.worldgen.noise.NoiseUtil;

public enum RenderMode {
    BIOME_TYPE {
    	
        @Override
        public boolean handlesWater() {
            return true;
        }

        @Override
        public int getColor(Cell cell, Levels levels, float scale, float bias) {
            switch (cell.terrain.getCategory()) {
                case DEEP_OCEAN:
                    return rgba(0.63F, 0.65F, 0.8F);
                case SHALLOW_OCEAN:
                    return rgba(0.6F, 0.6F, 0.8F);
                case BEACH:
                    return rgba(0.2F, 0.4F, 0.75F);
                default:
                    if (cell.height < levels.water) {
                        return RenderMode.getWaterColor();
                    } else {
                        Color color = cell.biome.getColor();
                        float[] hsb = Color.RGBtoHSB(color.getRed(), color.getGreen(), color.getBlue(), new float[3]);
                        return rgba(hsb[0], hsb[1], (hsb[2] * scale) + bias);
                    }
            }
        }
    },
    // The final Minecraft biome each cell resolves to through the world's own biome source, sampled with the same climate values
    // the world generator feeds it (see PreviewBiomes). The colour is the biome's grass colour, which is what the player sees on
    // the ground there; bodies of water keep the water colour, and a cell whose biome cannot be resolved (a modded biome source
    // without a climate table) keeps this mode's fallback, the intermediate BiomeType colour.
    GAME_BIOME {

        @Override
        public int getColor(Cell cell, Levels levels, float scale, float bias) {
            return BIOME_TYPE.getColor(cell, levels, scale, bias);
        }
    },
    TRANSITION_POINTS {
    	
        @Override
        public boolean handlesWater() {
            return true;
        }

        @Override
        public int getColor(Cell cell, Levels levels, float scale, float bias) {
            switch (cell.terrain.getCategory()) {
                case DEEP_OCEAN:
                    return rgba(0.63F, 0.65F, 0.8F);
                case SHALLOW_OCEAN:
                    return rgba(0.6F, 0.6F, 0.8F);
                case BEACH:
                    return rgba(0.2F, 0.4F, 0.75F);
                case COAST:
                    return rgba(0.35F, 0.75F, 0.65F);
                default:
                    if (cell.terrain.isRiver() || cell.terrain.isWetland()) {
                        return rgba(0.6F, 0.6F, 0.8F);
                    }
                    return rgba(0.3F, 0.7F, 0.5F);
            }
        }
    },
    TEMPERATURE {
    	
        @Override
        public int getColor(Cell cell, Levels levels, float scale, float bias) {
            float saturation = 0.7F;
            float brightness = 0.8F;
            return rgba(step(1 - cell.regionTemperature, 8) * 0.65F, saturation, brightness);
        }
    },
    MOISTURE {
    	
        @Override
        public int getColor(Cell cell, Levels levels, float scale, float bias) {
            float saturation = 0.7F;
            float brightness = 0.8F;
            return rgba(step(cell.regionMoisture, 8) * 0.65F, saturation, brightness);
        }
    },
    BIOME {
    	
        @Override
        public int getColor(Cell cell, Levels levels, float scale, float bias) {
            float saturation = 0.7F;
            float brightness = 0.8F;
            return rgba(cell.biomeRegionId, saturation, brightness);
        }
    },
    MACRO_NOISE {
    	
        @Override
        public int getColor(Cell cell, Levels levels, float scale, float bias) {
            float saturation = 0.7F;
            float brightness = 0.8F;
            return rgba(cell.macroBiomeId, saturation, brightness);
        }
    },
    HYPSOMETRIC {

        @Override
        public int getColor(Cell cell, Levels levels, float scale, float bias) {
            float elevation = NoiseUtil.clamp(levels.elevation(cell.height), 0.0F, 1.0F);
            float hue = NoiseUtil.lerp(0.34F, 0.0F, elevation);
            float brightness = NoiseUtil.lerp(0.55F, 0.95F, elevation);
            return rgba(hue, 0.75F, brightness);
        }
    },
    TOPOGRAPHIC {

        @Override
        public int getColor(Cell cell, Levels levels, float scale, float bias) {
            float elevation = NoiseUtil.clamp(levels.elevation(cell.height), 0.0F, 1.0F);
            float contour = Math.abs((elevation * 24.0F) - (float) Math.floor(elevation * 24.0F) - 0.5F);
            if (contour > 0.44F) {
                return rgba(55, 48, 38);
            }
            return rgba(0.29F, 0.55F, NoiseUtil.lerp(0.45F, 0.9F, elevation));
        }
    },
    TERRAIN_REGION {
    	
        @Override
        public int getColor(Cell cell, Levels levels, float scale, float bias) {
            float saturation = 0.7F;
            float brightness = 0.8F;
            return rgba(cell.terrain.getRenderHue(), saturation, brightness);
        }
    };

    public int getColor(Cell cell, Levels levels) {
        if (!this.handlesWater() && cell.height < levels.water) {
            if ((this == HYPSOMETRIC || this == TOPOGRAPHIC) && levels instanceof PreviewLevels preview) {
                float depth = preview.depth(cell.height);
                if (this == TOPOGRAPHIC) depth = step(depth, 24);
                return rgba(0.58F, 0.8F, NoiseUtil.lerp(0.9F, 0.35F, depth));
            }
            return getWaterColor();
        }
        float bands = 10.0F;
        float alpha = 0.2F;
        float elevation = levels.elevation(cell.height);
        int band = NoiseUtil.round(elevation * bands);
        float scale = 1.0F - alpha;
        float bias = alpha * (band / bands);
        return getColor(cell, levels, scale, bias);
    }

    public abstract int getColor(Cell cell, Levels levels, float scale, float bias);

    public boolean handlesWater() {
        return false;
    }

    // The colour of water in every mode; the previews paint narrow REALISTIC channels with it.
    public static int waterColor() {
        return getWaterColor();
    }

    private static int getWaterColor() {
        return rgba(40, 140, 200);
    }

    private static float step(float value, int steps) {
        return ((float) NoiseUtil.round(value * steps)) / steps;
    }

    private static int rgba(float h, float s, float b) {
        int argb = Color.HSBtoRGB(h, s, b);
        int red = (argb >> 16) & 0xFF;
        int green = (argb >> 8) & 0xFF;
        int blue =  argb & 0xFF;
        return rgba(red, green, blue);
    }

    private static int rgba(int r, int g, int b) {
        return r + (g << 8) + (b << 16) + (255 << 24);
    }
}
