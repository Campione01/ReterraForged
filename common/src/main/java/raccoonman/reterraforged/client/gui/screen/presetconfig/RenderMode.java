package raccoonman.reterraforged.client.gui.screen.presetconfig;

import java.awt.Color;

import raccoonman.reterraforged.world.worldgen.cell.Cell;
import raccoonman.reterraforged.world.worldgen.cell.heightmap.Levels;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.PreviewProjection;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.Round6Contracts;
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
    },
    FLUVIAL_EROSION,
    FLUVIAL_LANDFORM,
    FLUVIAL_PALEOCHANNEL,
    FLUVIAL_DEPOSIT,
    // Where the water goes: channels by how much they carry, the depressions that hold lakes, and the river mouths.
    FLUVIAL_FLOW;

    static final int FLOW_LAND = rgba(55, 61, 65);
    static final int FLOW_SEA = rgba(28, 42, 66);
    static final int FLOW_LAKE = rgba(168, 98, 222);
    static final int FLOW_WETLAND = rgba(104, 88, 126);
    static final int FLOW_OUTLET = rgba(246, 212, 58);
    // Channel widths from one block to this many map from the dimmest to the brightest channel colour, on a log scale.
    static final double FLOW_FULL_WIDTH = 32.0;
    // Runoff areas in square blocks span several orders of magnitude, so the same colour ramp runs on a log scale between these two.
    static final double FLOW_DIM_AREA = 1024.0;
    static final double FLOW_FULL_AREA = 4194304.0;

    public int getColor(Cell cell, Levels levels) {
        if (!this.handlesWater() && cell.height < levels.water) {
            return getWaterColor();
        }
        float bands = 10.0F;
        float alpha = 0.2F;
        float elevation = (cell.height - levels.water) / (1.0F - levels.water);
        int band = NoiseUtil.round(elevation * bands);
        float scale = 1.0F - alpha;
        float bias = alpha * (band / bands);
        return getColor(cell, levels, scale, bias);
    }

    public int getColor(Cell cell, Levels levels, float scale, float bias) {
        return HYPSOMETRIC.getColor(cell, levels, scale, bias);
    }

    boolean fluvialFacts() {
        return this == FLUVIAL_EROSION || this == FLUVIAL_LANDFORM || this == FLUVIAL_PALEOCHANNEL || this == FLUVIAL_DEPOSIT
            || this == FLUVIAL_FLOW;
    }

    /** A channel of this width in blocks; the width stands for how much water it carries, since wider channels carry more. */
    static int flowChannel(double width) {
        return flowChannel(width, Float.NaN);
    }

    /** A channel by the area that drains into it; without a usable area it falls back to its width. */
    static int flowChannel(double width, float runoffArea) {
        double t;
        if (Float.isFinite(runoffArea) && runoffArea > 0.0F) {
            t = Math.min(1.0, Math.max(0.0, Math.log(runoffArea / FLOW_DIM_AREA) / Math.log(FLOW_FULL_AREA / FLOW_DIM_AREA)));
        } else {
            t = Double.isFinite(width) && width > 1.0 ? Math.min(1.0, Math.log(width) / Math.log(FLOW_FULL_WIDTH)) : 0.0;
        }
        return rgba((int) Math.round(38 + (92 - 38) * t), (int) Math.round(118 + (238 - 118) * t), (int) Math.round(128 + (250 - 128) * t));
    }

    int fluvialColor(PreviewProjection.Pixel pixel) {
        return switch (this) {
            case FLUVIAL_EROSION -> intensity(pixel.erosionDepth(), 16, 230, 88, 52);
            case FLUVIAL_DEPOSIT -> intensity(pixel.deposited(), 6, 238, 193, 65);
            case FLUVIAL_PALEOCHANNEL -> pixel.relict() == Round6Contracts.NO_KEY ? rgba(55, 61, 65)
                : intensity(Double.isFinite(pixel.relictEdge()) ? 1.0 - Math.min(0.0, pixel.relictEdge()) : 1.0, 6, 189, 116, 221);
            case FLUVIAL_LANDFORM -> switch (pixel.legend()) {
                case BED_GRAVEL -> rgba(144, 156, 160);
                case BEDROCK_GORGE_WALL -> rgba(98, 102, 113);
                case COLLUVIAL_SLOPE, TALUS -> rgba(162, 118, 88);
                case ALLUVIAL_PLAIN -> rgba(108, 161, 107);
                case TERRACE_GRAVEL -> rgba(213, 163, 101);
                case OXBOW_WETLAND, WETLAND_MUD -> rgba(67, 143, 145);
                case DRY_PALEOCHANNEL -> rgba(178, 114, 207);
                default -> rgba(55, 61, 65);
            };
            // The flow view needs a pixel's neighbours and its channel width; ReadyPreviewFacts colours it for the whole frame.
            default -> throw new IllegalArgumentException("Mode has no fluvial colour");
        };
    }

    private static int intensity(double value, int full, int red, int green, int blue) {
        double t = Math.min(1.0, Math.max(0.0, value / full));
        return rgba((int) Math.round(55 + (red - 55) * t), (int) Math.round(61 + (green - 61) * t),
            (int) Math.round(65 + (blue - 65) * t));
    }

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
