/*
 * Copyright (c) Rune Skovbo Johansen (runevision)
 * Copyright (c) 2026 FreeTerraForged Contributors
 * SPDX-License-Identifier: MPL-2.0
 *
 * Source: https://www.shadertoy.com/view/wXcfWn
 * Upstream source: https://github.com/ETcodehome/FreeTerraForged/blob/9055574501ad0caa4ab7869d56ef0b7fdda64521/common/src/main/java/etcodehome/freeterraforged/world/worldgen/cell/filter/Erosion.java
 * Upstream commit: 9055574501ad0caa4ab7869d56ef0b7fdda64521
 *
 * This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/.
 *
 * Modified for ReTerraForged: adapted to RTF Cell, Levels and Filterable APIs.
 */
package raccoonman.reterraforged.world.worldgen.densityfunction.tile.filter;

import raccoonman.reterraforged.data.worldgen.preset.settings.FilterSettings;
import raccoonman.reterraforged.world.worldgen.cell.Cell;
import raccoonman.reterraforged.world.worldgen.cell.heightmap.Levels;
import raccoonman.reterraforged.world.worldgen.densityfunction.tile.Size;
import raccoonman.reterraforged.world.worldgen.noise.NoiseUtil;
import raccoonman.reterraforged.world.worldgen.util.Seed;

/**
 * Single-pass procedural erosion based on Runevision's Phacelle Noise algorithm.
 * The calculation is deterministic in absolute world coordinates and runs in blocks
 * until its final delta is converted to RTF's normalized height units.
 */
public class Erosion implements Filter {
    private static final float BASE_WAVELENGTH_BLOCKS = 300.0F;
    private static final int ENVELOPE_RADIUS = 3;
    private static final int GATE_SMOOTH_RADIUS = 2;
    private static final int SLOPE_STENCIL_RADIUS = 1;
    /** The carve gate reaches two smoothing windows plus the one-cell slope stencil. */
    private static final int EROSION_RADIUS = Math.max(ENVELOPE_RADIUS,
        2 * GATE_SMOOTH_RADIUS + SLOPE_STENCIL_RADIUS);
    private static final float ENVELOPE_MARGIN_BLOCKS = 1.5F;

    /** Radius needed so every published height has a complete source neighborhood. */
    public static int requiredRadius(FilterSettings settings) {
        int smoothingRadius = NoiseUtil.round(settings.smoothing.smoothingRadius + 0.5F);
        return EROSION_RADIUS + smoothingRadius * settings.smoothing.iterations;
    }
    private static final float FLAT_SLOPE_START = 0.05F;
    private static final float FLAT_SLOPE_FULL = 0.15F;
    private static final float MAX_DEPTH_PER_SLOPE = 0.08F;
    private static final float MAX_SLOPE_FOR_CAP = 3.0F;
    private static final float RIDGE_SLOPE_SCALE = 0.01F;
    private static final float RIDGE_MASK_MAX = 0.98F;
    private static final float HEIGHT_MIDPOINT = 0.5F;
    private static final float ROUNDING_DECAY_PER_OCTAVE = 0.001F;
    private static final float MIN_SEDIMENT_MODIFIER = 0.2F;
    private static final float TAU = 6.2831855F;
    private static final int SEED_OFFSET = 12768;
    private static final ThreadLocal<Scratch> SCRATCH = ThreadLocal.withInitial(Scratch::new);

    private final int mapSize;
    private final Modifier modifier;
    private final Levels levels;
    private final float scaleBlocks;
    private final float worldHeight;
    private final float strength;
    private final float gullyWeight;
    private final int octaves;
    private final float lacunarity;
    private final float gain;
    private final float phacelleScale;
    private final float phacelleOffset;
    private final float phacelleNormalization;
    private final float slopeOnsetBase;
    private final float slopeOnsetRidge;
    private final float slopeOnsetOctave;
    private final float roundingMin;
    private final float roundingMax;
    private final int seed;

    public Erosion(int seed, int mapSize, Modifier modifier, Levels levels, FilterSettings.Erosion settings) {
        this.seed = seed;
        this.mapSize = mapSize;
        this.modifier = modifier;
        this.levels = levels;
        this.scaleBlocks = settings.scale * BASE_WAVELENGTH_BLOCKS;
        this.worldHeight = levels.worldHeight;
        this.strength = 0.20F * settings.strengthMultiplier;
        this.gullyWeight = settings.gullySharpness;
        this.octaves = settings.octaves;
        this.lacunarity = settings.lacunarity;
        this.gain = settings.gain;
        this.phacelleScale = settings.phacelleScale;
        this.phacelleOffset = settings.phacelleOffset;
        this.phacelleNormalization = settings.phacelleNormalization;
        this.slopeOnsetBase = settings.slopeOnset;
        this.slopeOnsetRidge = settings.slopeOnsetLength;
        this.slopeOnsetOctave = settings.slopeOnsetPower;
        this.roundingMin = settings.roundingMin;
        this.roundingMax = settings.roundingMax;
    }
    
    public int getSize() {
        return this.mapSize;
    }
    
    @Override
    public void apply(Filterable map, int regionX, int regionZ, int iterationsPerChunk) {
        this.applyInternal(map, regionX, regionZ, -1, -1, Integer.MAX_VALUE);
    }

    /** Computes only the requested output neighborhood while retaining the complete erosion halo. */
    void applyForTarget(Filterable map, int regionX, int regionZ, int targetX, int targetZ, int targetRadius) {
        this.applyInternal(map, regionX, regionZ, targetX, targetZ, targetRadius);
    }

    private void applyInternal(Filterable map, int regionX, int regionZ, int targetX, int targetZ, int targetRadius) {
        int total = map.getBlockSize().total();
        if (total < 2) return;
        Cell[] cells = map.getBacking();
        Scratch scratch = SCRATCH.get();
        scratch.reserve(cells.length);
        float[] heights = scratch.heights;
        float[] envHi = scratch.envHi;
        float[] slopeX = scratch.slopeX;
        float[] slopeZ = scratch.slopeZ;
        float[] gateSlope = scratch.gateSlope;
        float[] temp = scratch.temp;
        float[] noise = scratch.noise;

        for (int i = 0; i < cells.length; ++i) {
            heights[i] = cells[i].height;
            envHi[i] = Float.isFinite(heights[i]) ? heights[i] : Float.NEGATIVE_INFINITY;
        }
        windowMax(envHi, temp, total, ENVELOPE_RADIUS);

        float slopeScale = this.worldHeight;
        int last = total - 1;
        for (int z = 0; z < total; ++z) {
            int row = z * total;
            slopeX[row] = (heights[row + 1] - heights[row]) * slopeScale;
            for (int x = 1; x < last; ++x) {
                int index = row + x;
                float current = heights[index];
                slopeX[index] = minmod(current - heights[index - 1], heights[index + 1] - current) * slopeScale;
            }
            slopeX[row + last] = (heights[row + last] - heights[row + last - 1]) * slopeScale;
            if (z == 0) {
                int next = row + total;
                for (int x = 0; x < total; ++x) slopeZ[row + x] = (heights[next + x] - heights[row + x]) * slopeScale;
            } else if (z == last) {
                int previous = row - total;
                for (int x = 0; x < total; ++x) slopeZ[row + x] = (heights[row + x] - heights[previous + x]) * slopeScale;
            } else {
                int previous = row - total;
                int next = row + total;
                for (int x = 0; x < total; ++x) {
                    int index = row + x;
                    float current = heights[index];
                    slopeZ[index] = minmod(current - heights[previous + x], heights[next + x] - current) * slopeScale;
                }
            }
        }

        for (int i = 0; i < cells.length; ++i) {
            float sx = slopeX[i];
            float sz = slopeZ[i];
            float value = (float) Math.sqrt(sx * sx + sz * sz + 1.0e-10F);
            gateSlope[i] = Float.isFinite(value) ? value : 0.0F;
        }
        if (GATE_SMOOTH_RADIUS > 0) {
            windowMin(gateSlope, temp, total, GATE_SMOOTH_RADIUS);
            boxBlur(gateSlope, temp, total, GATE_SMOOTH_RADIUS);
        }

        int worldBlockX = map.getBlockX() - map.getBlockSize().border();
        int worldBlockZ = map.getBlockZ() - map.getBlockSize().border();
        float gateRange = Math.max(1.0e-5F, FLAT_SLOPE_FULL - FLAT_SLOPE_START);
        for (int z = 0; z < total; ++z) {
            int row = z * total;
            float worldZ = worldBlockZ + z;
            for (int x = 0; x < total; ++x) {
                int index = row + x;
                if (targetX >= 0 && (Math.abs(x - targetX) > targetRadius || Math.abs(z - targetZ) > targetRadius)) continue;
                Cell cell = cells[index];
                float baseHeight = heights[index];
                if (cell.erosionMask || !Float.isFinite(baseHeight) || baseHeight <= this.levels.ground) continue;

                float rawSlopeX = slopeX[index];
                float rawSlopeZ = slopeZ[index];
                float slopeLength = (float) Math.sqrt(rawSlopeX * rawSlopeX + rawSlopeZ * rawSlopeZ + 1.0e-10F);
                float heightFade = NoiseUtil.clamp((baseHeight - HEIGHT_MIDPOINT) * 2.0F, -1.0F, 1.0F);
                float ridgeMask = Math.min(RIDGE_MASK_MAX, easeOut(slopeLength * RIDGE_SLOPE_SCALE * this.slopeOnsetRidge));
                float rawGate = NoiseUtil.clamp((slopeLength - FLAT_SLOPE_START) / gateRange, 0.0F, 1.0F);
                if (rawGate <= 0.0F) {
                    cell.sediment = NoiseUtil.clamp(cell.sediment + heightFade * (1.0F - ridgeMask), -1.0F, 1.0F);
                    continue;
                }

                float smoothSlope = gateSlope[index];
                float amplitude = NoiseUtil.clamp((smoothSlope - FLAT_SLOPE_START) / gateRange, 0.0F, 1.0F);
                float flatGate = amplitude * amplitude * (3.0F - 2.0F * amplitude);
                float erosionFactor = this.modifier.modify(cell, 1.0F);
                float worldX = worldBlockX + x;
                float currentStrength = this.strength * this.scaleBlocks;
                float frequency = 1.0F / (this.scaleBlocks * this.phacelleScale);
                float roundingInput = lerp(this.roundingMin, this.roundingMax,
                    NoiseUtil.clamp(heightFade + 0.5F, 0.0F, 1.0F));
                float combinationMask = easeOut(smoothStart(slopeLength * this.slopeOnsetBase,
                    roundingInput * this.slopeOnsetBase));
                float ridgeFade = heightFade;
                float gullyX = rawSlopeX;
                float gullyZ = rawSlopeZ;
                float accumulated = 0.0F;
                float roundingMultiplier = 1.0F;
                float fadeTarget = 0.0F;

                for (int octave = 0; octave < this.octaves; ++octave) {
                    float gullyLength = (float) Math.sqrt(gullyX * gullyX + gullyZ * gullyZ);
                    float directionX = gullyLength > 1.0e-10F ? gullyX / gullyLength : 0.0F;
                    float directionZ = gullyLength > 1.0e-10F ? gullyZ / gullyLength : 0.0F;
                    samplePhacelleNoise((float) worldX * frequency, worldZ * frequency, directionX, directionZ,
                        this.phacelleScale, this.phacelleOffset, this.phacelleNormalization, this.seed + octave, noise);
                    float phacelleX = noise[0];
                    float phacelleY = noise[1];
                    float phacelleZ = noise[2];
                    float phacelleW = noise[3];
                    float sloping = Math.abs(phacelleY);
                    float gradient = currentStrength * TAU * this.phacelleScale * frequency;
                    float sign = Math.signum(phacelleY);
                    gullyX += sign * phacelleZ * gradient * this.gullyWeight;
                    gullyZ += sign * phacelleW * gradient * this.gullyWeight;
                    float noiseTerm = phacelleX * this.gullyWeight;
                    float faded = lerp(fadeTarget, noiseTerm, combinationMask);
                    accumulated += faded * currentStrength;
                    fadeTarget = faded;
                    float octaveRounding = lerp(this.roundingMin, this.roundingMax,
                        NoiseUtil.clamp(phacelleX + 0.5F, 0.0F, 1.0F)) * roundingMultiplier;
                    float newMask = easeOut(smoothStart(sloping * this.slopeOnsetBase,
                        octaveRounding * this.slopeOnsetBase));
                    combinationMask = powInv(combinationMask, 3.0F) * newMask;
                    ridgeFade = lerp(ridgeFade, phacelleX, ridgeMask);
                    ridgeMask = Math.min(RIDGE_MASK_MAX, ridgeMask * easeOut(sloping * this.slopeOnsetOctave));
                    currentStrength *= this.gain;
                    frequency *= this.lacunarity;
                    roundingMultiplier *= ROUNDING_DECAY_PER_OCTAVE;
                }

                if (!Float.isFinite(accumulated)) continue;
                cell.sediment = NoiseUtil.clamp(cell.sediment + ridgeFade * (1.0F - ridgeMask), -1.0F, 1.0F);
                if (flatGate <= 0.0F || erosionFactor <= 0.0F) continue;
                float sedimentModifier = Math.max(MIN_SEDIMENT_MODIFIER, 1.0F - cell.sediment);
                float maxDepth = MAX_DEPTH_PER_SLOPE * Math.min(smoothSlope, MAX_SLOPE_FOR_CAP) * this.scaleBlocks;
                float deltaBlocks = NoiseUtil.clamp(accumulated * flatGate * sedimentModifier, -maxDepth, maxDepth);
                if (deltaBlocks > 0.0F) {
                    float headroom = (envHi[index] - baseHeight) * this.worldHeight + ENVELOPE_MARGIN_BLOCKS;
                    deltaBlocks = deltaBlocks * headroom / (deltaBlocks + headroom);
                }
                float change = erosionFactor * deltaBlocks / this.worldHeight;
                if (Float.isFinite(change)) {
                    cell.heightErosion += change;
                    cell.height += change;
                }
            }
        }

        for (int i = 0; i < cells.length; ++i) {
            Cell cell = cells[i];
            boolean wasLand = heights[i] > this.levels.water;
            if (wasLand && cell.height <= this.levels.water) {
                cell.heightErosion += this.levels.ground - cell.height;
                cell.height = this.levels.ground;
            }
            float waterLevel = cell.fluvialWaterLevel > 0.0F ? cell.fluvialWaterLevel : this.levels.water;
            boolean water = cell.erosionMask || cell.height <= this.levels.ground
                || (cell.terrain.isRiver() && cell.height <= waterLevel)
                || (cell.terrain.isLake() && cell.height <= waterLevel)
                || (cell.terrain.isWetland() && cell.height <= waterLevel);
            if (water) cell.sediment = -0.5F;
        }
    }

    private static float minmod(float backward, float forward) {
        if (backward * forward <= 0.0F) return 0.0F;
        return Math.abs(backward) < Math.abs(forward) ? backward : forward;
    }

    private static void windowMax(float[] values, float[] temp, int size, int radius) {
        int last = size - 1;
        for (int z = 0; z < size; ++z) {
            int row = z * size;
            for (int x = 0; x < size; ++x) {
                int lo = Math.max(0, x - radius), hi = Math.min(last, x + radius);
                float max = values[row + lo];
                for (int k = lo + 1; k <= hi; ++k) max = Math.max(max, values[row + k]);
                temp[row + x] = max;
            }
        }
        for (int z = 0; z < size; ++z) {
            int lo = Math.max(0, z - radius), hi = Math.min(last, z + radius);
            for (int x = 0; x < size; ++x) {
                float max = temp[lo * size + x];
                for (int k = lo + 1; k <= hi; ++k) max = Math.max(max, temp[k * size + x]);
                values[z * size + x] = max;
            }
        }
    }

    private static void windowMin(float[] values, float[] temp, int size, int radius) {
        int last = size - 1;
        for (int z = 0; z < size; ++z) {
            int row = z * size;
            for (int x = 0; x < size; ++x) {
                int lo = Math.max(0, x - radius), hi = Math.min(last, x + radius);
                float min = values[row + lo];
                for (int k = lo + 1; k <= hi; ++k) min = Math.min(min, values[row + k]);
                temp[row + x] = min;
            }
        }
        for (int z = 0; z < size; ++z) {
            int lo = Math.max(0, z - radius), hi = Math.min(last, z + radius);
            for (int x = 0; x < size; ++x) {
                float min = temp[lo * size + x];
                for (int k = lo + 1; k <= hi; ++k) min = Math.min(min, temp[k * size + x]);
                values[z * size + x] = min;
            }
        }
    }

    private static void boxBlur(float[] values, float[] temp, int size, int radius) {
        int last = size - 1;
        for (int z = 0; z < size; ++z) {
            int row = z * size;
            for (int x = 0; x < size; ++x) {
                int lo = Math.max(0, x - radius), hi = Math.min(last, x + radius);
                float sum = 0.0F;
                for (int k = lo; k <= hi; ++k) sum += values[row + k];
                temp[row + x] = sum / (hi - lo + 1);
            }
        }
        for (int z = 0; z < size; ++z) {
            int lo = Math.max(0, z - radius), hi = Math.min(last, z + radius);
            for (int x = 0; x < size; ++x) {
                float sum = 0.0F;
                for (int k = lo; k <= hi; ++k) sum += temp[k * size + x];
                values[z * size + x] = sum / (hi - lo + 1);
            }
        }
    }

    static void samplePhacelleNoise(float px, float pz, float directionX, float directionZ,
            float frequency, float offset, float normalization, int seed, float[] result) {
        float sideX = -directionZ * frequency * TAU;
        float sideZ = directionX * frequency * TAU;
        float phaseOffset = offset * TAU;
        int integerX = (int) Math.floor(px), integerZ = (int) Math.floor(pz);
        float fractionX = px - integerX, fractionZ = pz - integerZ;
        float phaseX = 0.0F, phaseZ = 0.0F, weightSum = 0.0F;
        for (int i = -1; i <= 2; ++i) {
            for (int j = -1; j <= 2; ++j) {
                int cellX = integerX + i, cellZ = integerZ + j;
                float hashX = hash(cellX, cellZ, seed) * 0.5F;
                float hashZ = hash(cellX, cellZ, seed + 1013) * 0.5F;
                float vectorX = fractionX - i - hashX, vectorZ = fractionZ - j - hashZ;
                float distance = vectorX * vectorX + vectorZ * vectorZ;
                if (distance >= 2.25F) continue;
                float weight = (float) Math.exp(-distance * 2.0F) - 0.01111F;
                if (weight <= 0.0F) continue;
                weightSum += weight;
                float input = vectorX * sideX + vectorZ * sideZ + phaseOffset;
                phaseX += NoiseUtil.cos(input) * weight;
                phaseZ += NoiseUtil.sin(input) * weight;
            }
        }
        float inverseWeight = 1.0F / Math.max(weightSum, 1.0e-5F);
        float interpolatedX = phaseX * inverseWeight, interpolatedZ = phaseZ * inverseWeight;
        float magnitude = Math.max(1.0F - normalization,
            (float) Math.sqrt(interpolatedX * interpolatedX + interpolatedZ * interpolatedZ));
        result[0] = interpolatedX / magnitude;
        result[1] = interpolatedZ / magnitude;
        result[2] = sideX / (frequency * TAU + 1.0e-5F);
        result[3] = sideZ / (frequency * TAU + 1.0e-5F);
    }

    private static float hash(int x, int z, int seed) {
        int value = x * 374761393 + z * 668265263 + seed * 144677219;
        value = (value ^ (value >> 13)) * 1274126177;
        return ((value ^ (value >> 16)) & 0x7FFFFFFF) / (float) 0x7FFFFFFF - 0.5F;
    }

    private static float lerp(float a, float b, float t) { return a + t * (b - a); }
    private static float easeOut(float t) { float v = 1.0F - NoiseUtil.clamp(t, 0.0F, 1.0F); return 1.0F - v * v; }
    private static float powInv(float t, float power) { return 1.0F - (float) Math.pow(1.0F - NoiseUtil.clamp(t, 0.0F, 1.0F), power); }
    private static float smoothStart(float t, float smoothing) {
        return t >= smoothing ? t - 0.5F * smoothing : 0.5F * t * t / Math.max(smoothing, 1.0e-5F);
    }

    /** Converts the complete world seed with the upstream routine and appends its fixed salt. */
    static int seedForWorld(long worldSeed) {
        return Seed.toInt(worldSeed) + SEED_OFFSET;
    }

    private static final class Scratch {
        float[] heights = new float[0];
        float[] envHi = new float[0];
        float[] slopeX = new float[0];
        float[] slopeZ = new float[0];
        float[] gateSlope = new float[0];
        float[] temp = new float[0];
        final float[] noise = new float[4];

        void reserve(int length) {
            if (this.heights.length >= length) return;
            this.heights = new float[length];
            this.envHi = new float[length];
            this.slopeX = new float[length];
            this.slopeZ = new float[length];
            this.gateSlope = new float[length];
            this.temp = new float[length];
        }
    }
}
