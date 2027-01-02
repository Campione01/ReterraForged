package raccoonman.reterraforged.client.gui.screen.presetconfig;

import java.awt.Color;
import org.jetbrains.annotations.Nullable;

import net.minecraft.world.level.material.MapColor;
import raccoonman.reterraforged.world.worldgen.cell.Cell;
import raccoonman.reterraforged.world.worldgen.cell.heightmap.Levels;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.PreviewProjection;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.Round6Contracts;
import raccoonman.reterraforged.world.worldgen.noise.NoiseUtil;

public enum RenderMode {
    // The biomes of the world, whose colours come with the frame, from BiomeAtlasColors. The rough types here stay where nobody knows them.
    BIOME_TYPE {
    	
        @Override
        public boolean handlesWater() {
            return true;
        }

        @Override
        public int getColor(Cell cell, Levels levels, float scale, float bias) {
            int shore = waterOrBeach(cell, levels);
            if (shore != 0) return shore;
            Color color = cell.biome.getColor();
            float[] hsb = Color.RGBtoHSB(color.getRed(), color.getGreen(), color.getBlue(), new float[3]);
            return rgba(hsb[0], hsb[1], (hsb[2] * scale) + bias);
        }
    },
    // The colours come with the frame, from BiomeModMap: a cell alone does not know which biome of which mod it gets.
    BIOME_MOD {

        @Override
        public boolean handlesWater() {
            return true;
        }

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
                    if (cell.terrain.isRiver() || cell.terrain.isLake() || cell.terrain.isWetland()) {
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
            return hypsometricColor(NoiseUtil.clamp(levels.elevation(cell.height), 0.0F, 1.0F));
        }
    },
    TOPOGRAPHIC {

        @Override
        public int getColor(Cell cell, Levels levels, float scale, float bias) {
            return topographicColor(NoiseUtil.clamp(levels.elevation(cell.height), 0.0F, 1.0F));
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
    FLUVIAL_FLOW,
    ATLAS {
        @Override
        public boolean handlesWater() {
            return true;
        }

        @Override
        public int getColor(Cell cell, Levels levels, float scale, float bias) {
            return AtlasRelief.ground(cell, (PreviewSurfaceHeight.top(cell, true) - levels.water) * levels.worldHeight, 0);
        }
    };

    /** Into how many steps of height the colours of the land are divided. */
    private static final float HEIGHT_BANDS = 10.0F;
    /** The part of their brightness that these steps give. */
    static final float HEIGHT_STRENGTH = 0.2F;

    static final int FLOW_LAND = rgba(55, 61, 65);
    static final int FLOW_SEA = rgba(28, 42, 66);
    static final int FLOW_LAKE = rgba(168, 98, 222);
    static final int FLOW_WETLAND = rgba(104, 88, 126);
    static final int FLOW_OUTLET = rgba(246, 212, 58);
    static final int CONTOUR = rgba(55, 48, 38);
    // Channel widths from one block to this many map from the dimmest to the brightest channel colour, on a log scale.
    static final double FLOW_FULL_WIDTH = PreviewProjection.WIDEST_CHANNEL;

    public int getColor(Cell cell, Levels levels) {
        if (!this.handlesWater() && cell.height < levels.water) {
            return getWaterColor();
        }
        float scale = 1.0F - HEIGHT_STRENGTH;
        float bias = HEIGHT_STRENGTH * heightBand(cell, levels);
        return getColor(cell, levels, scale, bias);
    }

    /** The height of a cell from the water, 0, to the top of the world, 1, in steps. */
    static float heightBand(Cell cell, Levels levels) {
        float elevation = (cell.height - levels.water) / (1.0F - levels.water);
        return NoiseUtil.round(elevation * HEIGHT_BANDS) / HEIGHT_BANDS;
    }

    /** The colour of the sea, a beach or other water in the views that show biomes; 0 for land. */
    static int waterOrBeach(Cell cell, Levels levels) {
        return switch (cell.terrain.getCategory()) {
            case DEEP_OCEAN -> rgba(0.63F, 0.65F, 0.8F);
            case SHALLOW_OCEAN -> rgba(0.6F, 0.6F, 0.8F);
            case BEACH -> beachColor();
            default -> cell.height < levels.water ? getWaterColor() : 0;
        };
    }

    static int beachColor() {
        return rgba(0.2F, 0.4F, 0.75F);
    }

    public int getColor(Cell cell, Levels levels, float scale, float bias) {
        return HYPSOMETRIC.getColor(cell, levels, scale, bias);
    }

    boolean fluvialFacts() {
        return this == FLUVIAL_EROSION || this == FLUVIAL_LANDFORM || this == FLUVIAL_PALEOCHANNEL || this == FLUVIAL_DEPOSIT
            || this == FLUVIAL_FLOW;
    }

    /**
     * Whether a preview needs a new frame for this view, because the last one has not what it shows.
     *
     * @param asked the view that the last frame was asked for in, whether it has come or is still on its way
     */
    boolean needsFrame(RenderMode asked) {
        return this.fluvialFacts() || this.showsBiomes() && asked != this;
    }

    /** A finished Atlas can be recoloured. Leaving one in progress cancels its biome and relief passes. */
    boolean needsFrame(RenderMode asked, boolean pending) {
        return this.needsFrame(asked) || pending && asked == ATLAS && this != ATLAS;
    }

    /** Whether the biomes of the world come with the frame, as a {@link BiomeMap} in the colours of this view. */
    boolean showsBiomes() {
        return this == BIOME_TYPE || this == BIOME_MOD || this == ATLAS;
    }

    /** A channel of this width in blocks; the width stands for how much water it carries, since wider channels carry more. */
    static int flowChannel(double width) {
        return flowChannel(width, Float.NaN);
    }

    /**
     * A channel by its width, or else by the width a river with this catchment has. The catchment alone would do for its middle only: the cells
     * beside it, still under the same water, know no more than the bank that drains through them.
     */
    static int flowChannel(double width, float runoffArea) {
        double blocks = Double.isFinite(width) ? width
            : Float.isFinite(runoffArea) && runoffArea > 0.0F ? PreviewProjection.channelWidth(runoffArea) : 1.0;
        double t = Math.min(1.0, Math.log(Math.max(1.0, blocks)) / Math.log(FLOW_FULL_WIDTH));
        return rgba((int) Math.round(38 + (92 - 38) * t), (int) Math.round(118 + (238 - 118) * t), (int) Math.round(128 + (250 - 128) * t));
    }

    /**
     * What the line under the map reads where the colour does not tell it: the blocks worn away or laid down, as the bits of a float, or the
     * {@link Round6Contracts.Material#code} of the landform, below zero, or the presence of an old channel.
     */
    int fluvialReading(PreviewProjection.Pixel pixel) {
        return switch (this) {
            case FLUVIAL_EROSION -> Float.floatToIntBits((float) pixel.erosionDepth());
            case FLUVIAL_DEPOSIT -> Float.floatToIntBits((float) pixel.deposited());
            case FLUVIAL_LANDFORM -> -pixel.legend().code;
            case FLUVIAL_PALEOCHANNEL -> pixel.relict() == Round6Contracts.NO_KEY ? 0 : 1;
            default -> 0;
        };
    }

    int fluvialColor(PreviewProjection.Pixel pixel) {
        return this.fluvialColor(pixel, null);
    }

    int fluvialColor(PreviewProjection.Pixel pixel, @Nullable MapColor cover) {
        if (this == FLUVIAL_LANDFORM && cover != null) {
            int rgb = cover.col;
            return rgba(rgb >>> 16 & 255, rgb >>> 8 & 255, rgb & 255);
        }
        return switch (this) {
            case FLUVIAL_EROSION -> intensity(pixel.erosionDepth(), 16, 230, 88, 52);
            case FLUVIAL_DEPOSIT -> intensity(pixel.deposited(), 6, 238, 193, 65);
            case FLUVIAL_PALEOCHANNEL -> pixel.relict() == Round6Contracts.NO_KEY ? FLOW_LAND
                : intensity(Double.isFinite(pixel.relictEdge()) ? 1.0 - Math.min(0.0, pixel.relictEdge()) : 1.0, 6, 189, 116, 221);
            case FLUVIAL_LANDFORM -> switch (pixel.legend()) {
                case BED_GRAVEL -> pixel.surface() == null ? rgba(144, 156, 160) : FLOW_LAND;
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

    /** Land in the view of the heights, from the sea, 0, to the highest, 1. */
    static int hypsometricColor(float elevation) {
        return rgba(NoiseUtil.lerp(0.34F, 0.0F, elevation), 0.75F, NoiseUtil.lerp(0.55F, 0.95F, elevation));
    }

    /** Land between the lines in the view of the contours, from the sea, 0, to the highest, 1. */
    static int topographicColor(float elevation) {
        return rgba(0.29F, 0.55F, NoiseUtil.lerp(0.45F, 0.9F, elevation));
    }

    /** The sea by its depth, from the colour of water at the surface, 0, to a dark one at the deepest, 1. */
    static int seaColor(float depth) {
        float brightness = NoiseUtil.lerp(1.0F, 0.4F, depth);
        return rgba(Math.round(40 * brightness), Math.round(140 * brightness), Math.round(200 * brightness));
    }

    private static int getWaterColor() {
        return rgba(40, 140, 200);
    }

    private static float step(float value, int steps) {
        return ((float) NoiseUtil.round(value * steps)) / steps;
    }

    static int rgba(float h, float s, float b) {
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
