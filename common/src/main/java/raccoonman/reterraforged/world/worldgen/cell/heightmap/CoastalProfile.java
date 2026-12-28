package raccoonman.reterraforged.world.worldgen.cell.heightmap;

import java.util.Arrays;
import java.util.concurrent.ExecutionException;

import com.google.common.cache.Cache;
import com.google.common.cache.CacheBuilder;

import raccoonman.reterraforged.data.worldgen.preset.settings.WorldSettings.ControlPoints;
import raccoonman.reterraforged.world.worldgen.cell.Cell;
import raccoonman.reterraforged.world.worldgen.cell.terrain.populator.OceanPopulator;
import raccoonman.reterraforged.world.worldgen.noise.NoiseUtil;

/** The submerged profile, sampled from the original coastline on a world-aligned grid. */
public final class CoastalProfile {
    static final int STEP = 32;
    private static final int SPAN = 256;
    /** Blocks a side of one cached window. Far fewer windows are kept than a whole island touches, so finish one before the next. */
    public static final int WINDOW_BLOCKS = SPAN;
    // One extra knot on either side supplies identical three-knot support in adjacent patches.
    private static final int CORE = SPAN / STEP + 3;
    private static final int REACH = 384;
    // The deepest minimum-depth curve plus its rounded knee is below this depth.
    private static final float SHORE_DEPTH_LIMIT = 17.32F;
    private static final float LOW_BANK_DEPTH = 12.0F;
    private static final float SURFACE_INTERPOLATION_MARGIN = 3.0F;
    private static final float SHELF_START_MARGIN = 0.03F;
    private static final float SHELF_END_MARGIN = 0.04F;
    private static final int SEA_STEPS = REACH / STEP;
    private static final int EXPOSURE_STEPS = 2;
    // Keep the physical variance of the 16-block filter on the coarser grid.
    private static final int[] SHELF_WEIGHTS = {1, 8, 14, 8, 1};
    private static final int SHELF_RADIUS = SHELF_WEIGHTS.length / 2;
    // Include the exposure probes and the footprint of the shelf filter beyond each shared knot.
    private static final int HALO = SEA_STEPS + EXPOSURE_STEPS + SHELF_RADIUS + 1;
    static final int SIDE = CORE + 2 * HALO;
    private static final float DIAGONAL = STEP * 1.41421356F;
    private static final float REACH_SQUARED = (float) (REACH / STEP) * (REACH / STEP);
    static final float SOFT = 2.0F;
    private static final int[] DX = {-1, 1, 0, 0, -1, 1, -1, 1};
    private static final int[] DZ = {0, 0, -1, 1, -1, -1, 1, 1};
    // Overlapping windows share their original-surface samples in tiles of 16 by 16 grid points.
    private static final int TILE_SHIFT = 4;
    private static final int TILE = 1 << TILE_SHIFT;
    private static final int TILE_MASK = TILE - 1;
    private static final byte SAMPLED = 1;
    private static final byte ROCK = 2;
    private static final byte SEA = 4;
    // At most about 3.2 KB per patch and 1.4 KB per tile, about 26 MB of cached values.
    private static final int MAX_PATCHES = 1024;
    private static final int MAX_TILES = 16384;

    private final OceanPopulator openOcean;
    private final float terrainFrequency;
    private final Cache<Long, Patch> patches;
    private final Cache<Long, Tile> surface;
    private final Cache<Long, Tile> midpoints;
    private final Cache<Long, Tile> anchors;
    private final ThreadLocal<RecentPatch> recent = ThreadLocal.withInitial(RecentPatch::new);

    CoastalProfile(OceanPopulator openOcean, float terrainFrequency) {
        this(openOcean, terrainFrequency, MAX_PATCHES, MAX_TILES);
    }

    private CoastalProfile(OceanPopulator openOcean, float terrainFrequency, int maxPatches, int maxTiles) {
        this.openOcean = openOcean;
        this.terrainFrequency = terrainFrequency;
        this.patches = CacheBuilder.newBuilder().maximumSize(maxPatches).build();
        int surfaceTiles = maxTiles / 2;
        int bankTiles = maxTiles / 4;
        this.surface = CacheBuilder.newBuilder().maximumSize(surfaceTiles).build();
        this.midpoints = CacheBuilder.newBuilder().maximumSize(bankTiles).build();
        this.anchors = CacheBuilder.newBuilder().maximumSize(maxTiles - surfaceTiles - bankTiles).build();
    }

    /** The same profile with empty caches of other bounds. */
    CoastalProfile withCapacity(int maxPatches, int maxTiles) {
        return new CoastalProfile(this.openOcean, this.terrainFrequency, maxPatches, maxTiles);
    }

    static boolean mayAffect(Levels levels, ControlPoints points, Cell cell) {
        if (cell.height >= levels.water) return false;
        if ((levels.water - cell.height) * levels.worldHeight >= SHORE_DEPTH_LIMIT) {
            float edge = cell.continentEdgeBeforeBay;
            if (!hasContinentalShelf(points, edge)) {
                return false;
            }
        }
        return !cell.terrain.isLake() && !cell.terrain.isWetland();
    }

    // Invariant (Heightmap.applyTerrainAboveWater relies on it): a dry column is left alone, and a submerged one stays below the
    // water, since the shaped depth is at least min(depth, 0.02) when the bed rises (the shelf replacement is at least 0.02
    // deep) and at least the depth otherwise.
    void apply(Heightmap heightmap, Cell cell, float x, float z) {
        Levels levels = heightmap.levels();
        float depth = (levels.water - cell.height) * levels.worldHeight;
        if (depth <= 0.0F || cell.terrain.isLake() || cell.terrain.isWetland()) {
            return;
        }
        ControlPoints points = heightmap.controlPoints();
        float edge = cell.continentEdgeBeforeBay;
        boolean shelf = hasContinentalShelf(points, edge);
        if (!shelf && depth >= SHORE_DEPTH_LIMIT) return;
        float continental = shelf ? continentalShelfWeight(points, edge) : 0.0F;

        int px = (int) Math.floor(x / SPAN);
        int pz = (int) Math.floor(z / SPAN);
        long key = ((long) px << 32) | (pz & 0xffffffffL);
        RecentPatch local = this.recent.get();
        if (local.patch == null || local.key != key) {
            try {
                local.patch = this.patches.get(key, () -> this.build(heightmap, px, pz));
                local.key = key;
            } catch (ExecutionException e) {
                throw new IllegalStateException("Cannot sample the coastline", e.getCause());
            }
        }
        Patch patch = local.patch;
        float sx = (x - px * SPAN) / STEP + 0.5F;
        float sz = (z - pz * SPAN) / STEP + 0.5F;
        int ix = (int) sx;
        int iz = (int) sz;
        int index = iz * CORE + ix;
        boolean open = depth >= 2.0F && patch.openOcean[index];
        if (open && continental == 0.0F) return;
        float fx = sx - ix;
        float fz = sz - iz;
        float west = halfSquare(1.0F - fx);
        float east = halfSquare(fx);
        float centreX = 1.0F - west - east;
        float north = halfSquare(1.0F - fz);
        float south = halfSquare(fz);
        float centreZ = 1.0F - north - south;
        if (open) {
            // All nine knots reach the seaward end of the taper with full marine support.
            float ocean = interpolate(this.oceanDepth(patch, levels, px * SPAN, pz * SPAN), index,
                west, centreX, east, north, centreZ, south);
            float target = islandShelf(ocean, depth, cell.coastalIslandRelief * levels.worldHeight);
            float river = NoiseUtil.lerp(0.35F, 1.0F, smooth(0.18F, 0.85F, cell.riverMask));
            float reshaped = depth + continental * (Math.max(0.02F, target) - depth) * river;
            cell.height -= (reshaped - depth) * levels.unit;
            return;
        }
        float marine = interpolate(patch.marine, index, west, centreX, east, north, centreZ, south);
        if (depth >= 2.0F && marine <= 0.0F) return;

        float offshore = Math.max(0.0F,
            interpolate(patch.distance, index, west, centreX, east, north, centreZ, south));
        if (depth >= 2.0F && offshore >= REACH && continental == 0.0F) return;

        // Fade the normalization to zero where the sampled wet support vanishes.
        float connection = 0.0F;
        if (marine > 0.0F) {
            float wet = interpolate(patch.wet, index, west, centreX, east, north, centreZ, south);
            connection = Math.min(1.0F, marine / wet) * smooth(0.0F, 0.25F, wet);
        }
        float openness = interpolate(patch.exposure, index, west, centreX, east, north, centreZ, south);
        float rock = interpolate(patch.rock, index, west, centreX, east, north, centreZ, south);
        float sandDepth = NoiseUtil.lerp(Profiles.SHELTERED_SAND.depthAt(offshore), Profiles.EXPOSED_SAND.depthAt(offshore), openness);
        float rockDepth = NoiseUtil.lerp(Profiles.SHELTERED_ROCK.depthAt(offshore), Profiles.EXPOSED_ROCK.depthAt(offshore), openness);
        float exposed = NoiseUtil.lerp(sandDepth, rockDepth, rock);
        // A shallow depression is only a tidal flat where marine connectivity and shelter both support it.
        float shelter = connection * (1.0F - rock) * (1.0F - smooth(0.15F, 0.42F, openness));
        float mouth = connection * (1.0F - smooth(0.18F, 0.72F, cell.riverMask));
        float shoreface = NoiseUtil.lerp(exposed, Profiles.TIDAL_FLAT.depthAt(offshore), shelter);
        float profileDepth = NoiseUtil.lerp(shoreface, Profiles.MOUTH.depthAt(offshore), mouth);
        float shoreline = Math.max(smooth(0.0F, 0.025F, depth), smooth(3.0F, 12.0F, offshore));
        float river = NoiseUtil.lerp(0.35F, 1.0F, smooth(0.18F, 0.85F, cell.riverMask));

        // Keep the ordinary minimum-depth shore shape outside the continental shelf.
        float taper = 1.0F - smooth(304.0F, REACH, offshore);
        float change = softPositive(profileDepth - depth) * taper * marine;
        if (continental > 0.0F) {
            // Land corners contribute no marine evidence. Normalize over the wet corners at this wet column.
            // Retain a naturally steep rock toe in the first few metres of water.
            float toe = smooth(0.35F, 0.75F, rock) * (1.0F - smooth(6.0F, 20.0F, offshore));
            float shelfDepth = Math.max(profileDepth,
                NoiseUtil.lerp(profileDepth, Math.min(depth, 1.25F), toe));
            if (offshore > 240.0F) {
                float oceanDepth = interpolate(this.oceanDepth(patch, levels, px * SPAN, pz * SPAN), index,
                    west, centreX, east, north, centreZ, south);
                shelfDepth = NoiseUtil.lerp(profileDepth, oceanDepth, smooth(240.0F, REACH, offshore));
            }
            float target = islandShelf(shelfDepth, depth, cell.coastalIslandRelief * levels.worldHeight);
            float replacement = (Math.max(0.02F, target) - depth) * connection;
            change = NoiseUtil.lerp(change, replacement, continental);
        }
        float reshaped = depth + change * shoreline * river;
        // The beach-face width also applies to broad, shallow region-border water that the bounded marine flood misses.
        if (depth < 2.0F) {
            float thickness = 1.0F - smooth(1.0F, 2.0F, depth);
            // A shoaled column must tend to the shaped bed as the shallow correction fades out.
            float face = NoiseUtil.lerp(Math.min(depth, reshaped), Math.min(2.5F, profileDepth), shoreline * thickness);
            reshaped = Math.max(reshaped, face);
        }
        cell.height -= (reshaped - depth) * levels.unit;
    }

    private static boolean hasContinentalShelf(ControlPoints points, float edge) {
        // NaN denotes open ocean without a continental edge in this cell.
        return edge > points.deepOcean - SHELF_START_MARGIN && edge < points.inland + SHELF_END_MARGIN;
    }

    private static float continentalShelfWeight(ControlPoints points, float edge) {
        if (edge >= points.deepOcean && edge <= points.inland) return 1.0F;
        float start = points.deepOcean - SHELF_START_MARGIN;
        float end = points.inland + SHELF_END_MARGIN;
        return smooth(start, points.deepOcean, edge) * (1.0F - smooth(points.inland, end, edge));
    }

    private Patch build(Heightmap heightmap, int px, int pz) {
        int length = SIDE * SIDE;
        float[] heights = new float[length];
        byte[] kinds = new byte[length];
        this.gather(heightmap, px, pz, heights, kinds);
        boolean open = true;
        for (int i = 0; i < length && open; i++) {
            open = heights[i] <= 0.0F && (kinds[i] & SEA) != 0;
        }
        if (open) {
            Patch patch = new Patch(CORE * CORE);
            Arrays.fill(patch.distance, REACH);
            Arrays.fill(patch.wet, 1.0F);
            Arrays.fill(patch.marine, 1.0F);
            Arrays.fill(patch.openOcean, true);
            return patch;
        }
        float[] centres = new float[length];
        byte[] centreKinds = new byte[length];
        this.refineLowBanks(heightmap, px, pz, heights, kinds, centres, centreKinds);
        float[] rockTypes = new float[length];
        byte[] sea = new byte[length];
        int[] queue = new int[length];
        int end = 0;
        Arrays.fill(sea, (byte) (SEA_STEPS + 1));
        for (int i = 0; i < length; i++) {
            rockTypes[i] = (kinds[i] & ROCK) != 0 ? 0.72F : 0.0F;
            if (heights[i] <= 0.0F && (kinds[i] & SEA) != 0) {
                sea[i] = 0;
            }
        }

        // Only the wet neighbours of marine seeds can advance the flood.
        for (int i = 0; i < length; i++) {
            if (sea[i] == 0 || !(heights[i] <= 0.0F)) continue;
            int x = i % SIDE;
            if ((x > 0 && sea[i - 1] == 0) || (x < SIDE - 1 && sea[i + 1] == 0)
                || (i >= SIDE && sea[i - SIDE] == 0) || (i < length - SIDE && sea[i + SIDE] == 0)) {
                sea[i] = 1;
                queue[end++] = i;
            }
        }

        // A bounded four-connected flood keeps lakes and depressions away from the marine profile.
        for (int head = 0; head < end; head++) {
            int from = queue[head];
            if (sea[from] == SEA_STEPS) continue;
            int x = from % SIDE;
            int z = from / SIDE;
            for (int d = 0; d < 4; d++) {
                int nx = x + DX[d];
                int nz = z + DZ[d];
                if (!inside(nx, nz)) continue;
                int to = nz * SIDE + nx;
                if (sea[to] > SEA_STEPS && heights[to] <= 0.0F) {
                    sea[to] = (byte) (sea[from] + 1);
                    queue[end++] = to;
                }
            }
        }

        float[] distance = new float[length];
        float[] rock = new float[length];
        float[] exposure = new float[length];
        shoreDistances(heights, rockTypes, distance, rock, exposure, centres, centreKinds);

        int coreLength = CORE * CORE;
        Patch patch = new Patch(coreLength);
        boolean soften = false;
        for (int z = 0; z < CORE; z++) {
            for (int x = 0; x < CORE; x++) {
                int from = (z + HALO) * SIDE + x + HALO;
                int to = z * CORE + x;
                patch.distance[to] = heights[from] > 0.0F ? inlandDistance(heights, from) : distance[from];
                patch.rock[to] = rock[from];
                patch.exposure[to] = exposure[from];
                patch.wet[to] = heights[from] <= 0.0F ? 1.0F : 0.0F;
                patch.marine[to] = patch.wet[to] * (1.0F - smooth(320.0F, REACH, sea[from] * STEP));
                soften |= patch.wet[to] > 0.0F && distance[from] > 18.0F;
            }
        }
        if (soften) softenShelf(patch, heights, distance, rock, exposure);
        for (int z = 0; z < CORE - 2; z++) {
            for (int x = 0; x < CORE - 2; x++) {
                int at = z * CORE + x;
                patch.openOcean[at] = isOpenRow(patch, at) && isOpenRow(patch, at + CORE) && isOpenRow(patch, at + 2 * CORE);
            }
        }
        return patch;
    }

    // Extend distance onto land at the wet/dry crossing. With zero-valued dry knots the spline
    // would count part of a coarse wet interval twice and steepen even a sandy beach face.
    private static float inlandDistance(float[] heights, int at) {
        float height = heights[at];
        float nearest = 1.0F;
        for (int d = 0; d < DX.length; d++) {
            float next = heights[at + DX[d] + DZ[d] * SIDE];
            if (next > 0.0F) continue;
            float fraction = height / (height - next);
            float squared = fraction * fraction * (d < 4 ? 1.0F : 2.0F);
            nearest = Math.min(nearest, squared);
        }
        return -(float) Math.sqrt(nearest) * STEP;
    }

    private static boolean isOpenRow(Patch patch, int at) {
        return patch.distance[at] >= REACH - 0.001F && patch.marine[at] == 1.0F
            && patch.distance[at + 1] >= REACH - 0.001F && patch.marine[at + 1] == 1.0F
            && patch.distance[at + 2] >= REACH - 0.001F && patch.marine[at + 2] == 1.0F;
    }

    /**
     * For a window of SIDE by SIDE grid heights (relative to the water): each wet point's distance in blocks to the nearest
     * shoreline crossing, at most REACH, with the rock and exposure found at that crossing.
     */
    static void shoreDistances(float[] heights, float[] rockTypes, float[] distance, float[] rock, float[] exposure) {
        shoreDistances(heights, rockTypes, distance, rock, exposure, null, null);
    }

    private static void shoreDistances(float[] heights, float[] rockTypes, float[] distance, float[] rock, float[] exposure,
        float[] centres, byte[] centreKinds) {
        int length = SIDE * SIDE;
        // The nearest shoreline crossing of each wet point, in window grid units, and its squared distance.
        float[] nearX = new float[length];
        float[] nearZ = new float[length];
        float[] reach = new float[length];
        Arrays.fill(reach, REACH_SQUARED);
        // Each row fits in one word. Only wet knots adjacent to a dry one can seed a crossing.
        long[] dryRows = new long[SIDE];
        for (int z = 0; z < SIDE; z++) {
            long dry = 0;
            for (int x = 0; x < SIDE; x++) {
                if (heights[z * SIDE + x] > 0.0F) dry |= 1L << x;
            }
            dryRows[z] = dry;
        }
        long[] extraBanks = new long[SIDE];
        if (centres != null) {
            for (int z = 0; z < SIDE - 1; z++) {
                long banks = 0;
                for (int x = 0; x < SIDE - 1; x++) {
                    if (centres[z * SIDE + x] > 0.0F) banks |= 1L << x;
                }
                // Mark the four knots that can see each sampled bank.
                extraBanks[z] |= banks | banks << 1;
                extraBanks[z + 1] |= banks | banks << 1;
            }
        }
        long interior = (1L << (SIDE - 1)) - 2;
        boolean crossings = false;
        for (int z = 1; z < SIDE - 1; z++) {
            long bands = dryRows[z - 1] | dryRows[z] | dryRows[z + 1];
            long seeds = (bands | bands << 1 | bands >>> 1 | extraBanks[z]) & ~dryRows[z] & interior;
            crossings |= seeds != 0;
            for (; seeds != 0; seeds &= seeds - 1) {
                int x = Long.numberOfTrailingZeros(seeds);
                int i = z * SIDE + x;
                float h = heights[i];
                int dry = -1;
                float bankHeight = 0.0F;
                float bankRock = 0.0F;
                float bankStep = 1.0F;
                int direction = 0;
                float fraction = 0.0F;
                for (int d = 0; d < DX.length; d++) {
                    int j = i + DZ[d] * SIDE + DX[d];
                    float bank = heights[j];
                    float material = rockTypes[j];
                    float portion = 1.0F;
                    if (d >= 4 && centres != null) {
                        int middle = (z + Math.min(0, DZ[d])) * SIDE + x + Math.min(0, DX[d]);
                        float between = centres[middle];
                        if (between > 0.0F) {
                            bank = between;
                            material = (centreKinds[middle] & ROCK) != 0 ? 0.72F : 0.0F;
                            portion = 0.5F;
                        }
                    }
                    if (bank <= 0.0F) continue;
                    float t = portion * (-h / (bank - h));
                    float squared = t * t * (d < 4 ? 1.0F : 2.0F);
                    if (squared < reach[i]) {
                        reach[i] = squared;
                        dry = j;
                        bankHeight = bank;
                        bankRock = material;
                        bankStep = portion;
                        direction = d;
                        fraction = t;
                    }
                }
                if (dry < 0) continue;
                nearX[i] = x + DX[direction] * fraction;
                nearZ[i] = z + DZ[direction] * fraction;

                float slope = bankHeight / ((direction < 4 ? STEP : DIAGONAL) * bankStep);
                int landX = x + 2 * DX[direction];
                int landZ = z + 2 * DZ[direction];
                if (inside(landX, landZ)) {
                    float inland = heights[landZ * SIDE + landX];
                    slope = Math.max(slope, inland / (direction < 4 ? 2 * STEP : 2 * DIAGONAL));
                }
                rock[i] = Math.max(bankRock, smooth(0.14F, 0.48F, slope));
                int wet = 0;
                for (int d = 0; d < DX.length; d++) {
                    int sx = x + EXPOSURE_STEPS * DX[d];
                    int sz = z + EXPOSURE_STEPS * DZ[d];
                    if (inside(sx, sz) && heights[sz * SIDE + sx] <= 0.0F) wet++;
                }
                exposure[i] = NoiseUtil.clamp((wet - 2) / 4.0F, 0.0F, 1.0F);
            }
        }

        if (!crossings) {
            Arrays.fill(distance, REACH);
            return;
        }

        // Two passes hand each wet point the nearest crossing its neighbours know, with that crossing's properties, so the
        // distance is Euclidean and the depth contours round the coast instead of following octagons.
        for (int z = 1; z < SIDE - 1; z++) {
            for (int x = 1; x < SIDE - 1; x++) {
                relax(heights, reach, nearX, nearZ, rock, exposure, x, z, -1, -SIDE);
            }
        }
        for (int z = SIDE - 2; z > 0; z--) {
            for (int x = SIDE - 2; x > 0; x--) {
                relax(heights, reach, nearX, nearZ, rock, exposure, x, z, 1, SIDE);
            }
        }
        for (int i = 0; i < length; i++) {
            distance[i] = reach[i] < REACH_SQUARED ? (float) Math.sqrt(reach[i]) * STEP : REACH;
        }
    }

    // Patch origins share a world-aligned grid, with overlap for the spline and the halo.
    private void gather(Heightmap heightmap, int px, int pz, float[] heights, byte[] kinds) {
        int west = px * (SPAN / STEP) - HALO - 1;
        int north = pz * (SPAN / STEP) - HALO - 1;
        Levels levels = heightmap.levels();
        Cell sample = new Cell.GeometrySample();
        for (int tz = north >> TILE_SHIFT; tz <= (north + SIDE - 1) >> TILE_SHIFT; tz++) {
            int fromZ = Math.max(north, tz << TILE_SHIFT);
            int toZ = Math.min(north + SIDE, (tz + 1) << TILE_SHIFT);
            for (int tx = west >> TILE_SHIFT; tx <= (west + SIDE - 1) >> TILE_SHIFT; tx++) {
                int fromX = Math.max(west, tx << TILE_SHIFT);
                int toX = Math.min(west + SIDE, (tx + 1) << TILE_SHIFT);
                Tile tile = tile(this.surface, tx, tz);
                synchronized (tile) {
                    if (tile.completeRows == null) tile.completeRows = new int[TILE];
                    Tile corners = null;
                    int count = toX - fromX;
                    int firstColumn = fromX & TILE_MASK;
                    int mask = ((1 << count) - 1) << firstColumn;
                    int coarseWest = fromX >> 1;
                    int coarseNorth = fromZ >> 1;
                    int coarseWidth = (toX >> 1) - coarseWest + 1;
                    int coarseHeight = (toZ >> 1) - coarseNorth + 1;
                    for (int gz = fromZ; gz < toZ; gz++) {
                        int row = gz & TILE_MASK;
                        int missing = mask & ~tile.completeRows[row];
                        if (missing != 0) {
                            if (corners == null) {
                                corners = new Tile();
                                this.gatherAnchors(heightmap, sample, levels, corners,
                                    coarseWest, coarseNorth, coarseWidth, coarseHeight);
                            }
                            int cornerRow = ((gz >> 1) - coarseNorth) * coarseWidth;
                            for (int bits = missing; bits != 0; bits &= bits - 1) {
                                int column = Integer.numberOfTrailingZeros(bits);
                                int gx = (tx << TILE_SHIFT) + column;
                                int first = cornerRow + (gx >> 1) - coarseWest;
                                fillSurfaceSample(heightmap, sample, levels, tile, corners, row * TILE + column,
                                    first, coarseWidth, gx, gz);
                            }
                            tile.completeRows[row] |= mask;
                        }
                        int at = row * TILE + firstColumn;
                        int i = (gz - north) * SIDE + fromX - west;
                        System.arraycopy(tile.heights, at, heights, i, count);
                        System.arraycopy(tile.kinds, at, kinds, i, count);
                    }
                }
            }
        }
    }

    // A low, non-ocean corner can belong to a small bank between the 32-block knots.
    private void refineLowBanks(Heightmap heightmap, int px, int pz, float[] heights, byte[] kinds,
        float[] centres, byte[] centreKinds) {
        int west = px * (SPAN / STEP) - HALO - 1;
        int north = pz * (SPAN / STEP) - HALO - 1;
        Levels levels = heightmap.levels();
        Cell sample = new Cell.GeometrySample();
        for (int z = 0; z < SIDE - 1; z++) {
            long needed = 0;
            for (int x = 0; x < SIDE - 1; x++) {
                int i = z * SIDE + x;
                int below = i + SIDE;
                if (heights[i] > 0.0F || heights[i + 1] > 0.0F || heights[below] > 0.0F
                    || heights[below + 1] > 0.0F) continue;
                if (!lowBank(heights, kinds, i) && !lowBank(heights, kinds, i + 1)
                    && !lowBank(heights, kinds, below) && !lowBank(heights, kinds, below + 1)) continue;
                needed |= 1L << x;
            }
            // A shallow row can need every midpoint. Take each tile once, still in increasing x.
            int gz = north + z;
            while (needed != 0) {
                int start = Long.numberOfTrailingZeros(needed);
                int gx = west + start;
                long part = needed & ((1L << (start + TILE - (gx & TILE_MASK))) - 1);
                needed ^= part;
                Tile tile = tile(this.midpoints, gx >> TILE_SHIFT, gz >> TILE_SHIFT);
                synchronized (tile) {
                    for (; part != 0; part &= part - 1) {
                        int x = Long.numberOfTrailingZeros(part);
                        int at = ((gz & TILE_MASK) << TILE_SHIFT) | ((west + x) & TILE_MASK);
                        if (tile.kinds[at] == 0) {
                            sampleSurface(heightmap, sample, levels, tile, at, (west + x) * STEP + STEP / 2, gz * STEP + STEP / 2);
                        }
                        centres[z * SIDE + x] = tile.heights[at];
                        centreKinds[z * SIDE + x] = tile.kinds[at];
                    }
                }
            }
        }
    }

    private static boolean lowBank(float[] heights, byte[] kinds, int i) {
        return heights[i] >= -LOW_BANK_DEPTH && (kinds[i] & SEA) == 0;
    }

    // Refine mixed or shallow cells on the 32-block grid. Farther from water, use the matching 64-block corners.
    private static void fillSurfaceSample(Heightmap heightmap, Cell sample, Levels levels, Tile tile, Tile corners,
        int at, int a, int coarseWidth, int gx, int gz) {
        int b = a + (gx & 1);
        int c = a + (gz & 1) * coarseWidth;
        int d = c + (gx & 1);
        byte kind = corners.kinds[a];
        float ha = corners.heights[a], hb = corners.heights[b], hc = corners.heights[c], hd = corners.heights[d];
        boolean high = ha > SURFACE_INTERPOLATION_MARGIN && hb > SURFACE_INTERPOLATION_MARGIN
            && hc > SURFACE_INTERPOLATION_MARGIN && hd > SURFACE_INTERPOLATION_MARGIN;
        boolean low = ha < -SURFACE_INTERPOLATION_MARGIN && hb < -SURFACE_INTERPOLATION_MARGIN
            && hc < -SURFACE_INTERPOLATION_MARGIN && hd < -SURFACE_INTERPOLATION_MARGIN;
        if (a == d || ((high || low) && corners.kinds[b] == kind && corners.kinds[c] == kind && corners.kinds[d] == kind)) {
            tile.heights[at] = 0.25F * (ha + hb + hc + hd);
            tile.kinds[at] = kind;
        } else {
            sampleSurface(heightmap, sample, levels, tile, at, gx * STEP, gz * STEP);
        }
    }

    // Adjacent surface tiles share their last row and column of 64-block anchors.
    private void gatherAnchors(Heightmap heightmap, Cell sample, Levels levels, Tile corners, int west, int north, int width, int height) {
        int east = west + width, south = north + height;
        for (int tz = north >> TILE_SHIFT; tz <= (south - 1) >> TILE_SHIFT; tz++) {
            int fromZ = Math.max(north, tz << TILE_SHIFT), toZ = Math.min(south, (tz + 1) << TILE_SHIFT);
            for (int tx = west >> TILE_SHIFT; tx <= (east - 1) >> TILE_SHIFT; tx++) {
                int fromX = Math.max(west, tx << TILE_SHIFT), toX = Math.min(east, (tx + 1) << TILE_SHIFT);
                Tile tile = tile(this.anchors, tx, tz);
                synchronized (tile) {
                    for (int z = fromZ; z < toZ; z++) {
                        for (int x = fromX; x < toX; x++) {
                            int at = (z & TILE_MASK) * TILE + (x & TILE_MASK);
                            if (tile.kinds[at] == 0) {
                                sampleSurface(heightmap, sample, levels, tile, at, x * (STEP * 2), z * (STEP * 2));
                            }
                            int target = (z - north) * width + x - west;
                            corners.heights[target] = tile.heights[at];
                            corners.kinds[target] = tile.kinds[at];
                        }
                    }
                }
            }
        }
    }

    private static void sampleSurface(Heightmap heightmap, Cell cell, Levels levels, Tile tile, int at, int x, int z) {
        heightmap.sampleOriginalSurface(cell.reset(), x, z);
        tile.heights[at] = (cell.height - levels.water) * levels.worldHeight;
        tile.kinds[at] = (byte) (SAMPLED
            | (cell.terrain.isMountain() || cell.terrain.isVolcano() ? ROCK : 0)
            | (cell.terrain.isDeepOcean() || cell.terrain.isShallowOcean() ? SEA : 0));
    }

    private static Tile tile(Cache<Long, Tile> cache, int tx, int tz) {
        try {
            return cache.get(((long) tx << 32) | (tz & 0xffffffffL), Tile::new);
        } catch (ExecutionException e) {
            throw new IllegalStateException("Cannot sample the coastline", e.getCause());
        }
    }

    // Blend repeated nearest-shore values over the submerged shelf while retaining the local beach face.
    private static void softenShelf(Patch patch, float[] heights, float[] distance, float[] rock, float[] exposure) {
        int rows = CORE + 2 * SHELF_RADIUS;
        float[] support = new float[rows * CORE];
        float[] distances = new float[support.length];
        float[] rocks = new float[support.length];
        float[] exposures = new float[support.length];
        for (int z = 0; z < rows; z++) {
            for (int x = 0; x < CORE; x++) {
                int to = z * CORE + x;
                int start = (z + HALO - SHELF_RADIUS) * SIDE + x + HALO - SHELF_RADIUS;
                for (int k = 0; k < SHELF_WEIGHTS.length; k++) {
                    int from = start + k;
                    if (heights[from] > 0.0F) continue;
                    int weight = SHELF_WEIGHTS[k];
                    support[to] += weight;
                    distances[to] += weight * distance[from];
                    rocks[to] += weight * rock[from];
                    exposures[to] += weight * exposure[from];
                }
            }
        }
        for (int z = 0; z < CORE; z++) {
            for (int x = 0; x < CORE; x++) {
                int to = z * CORE + x;
                float blend = smooth(18.0F, 54.0F, patch.distance[to]);
                if (patch.wet[to] == 0.0F || blend == 0.0F) continue;
                float sum = 0.0F;
                float distanceSum = 0.0F;
                float rockSum = 0.0F;
                float exposureSum = 0.0F;
                for (int k = 0; k < SHELF_WEIGHTS.length; k++) {
                    int from = to + k * CORE;
                    int weight = SHELF_WEIGHTS[k];
                    sum += support[from] * weight;
                    distanceSum += distances[from] * weight;
                    rockSum += rocks[from] * weight;
                    exposureSum += exposures[from] * weight;
                }
                // The centre of this window is wet, so its support is positive.
                float inverse = 1.0F / sum;
                patch.distance[to] = NoiseUtil.lerp(patch.distance[to], distanceSum * inverse, blend);
                patch.rock[to] = NoiseUtil.lerp(patch.rock[to], rockSum * inverse, blend);
                patch.exposure[to] = NoiseUtil.lerp(patch.exposure[to], exposureSum * inverse, blend);
            }
        }
    }

    private float[] oceanDepth(Patch patch, Levels levels, int originX, int originZ) {
        float[] depths = patch.oceanDepth;
        if (depths != null) return depths;
        synchronized (patch) {
            depths = patch.oceanDepth;
            if (depths == null) {
                depths = new float[CORE * CORE];
                for (int z = 0; z < CORE; z++) {
                    float sampleZ = (originZ + (z - 1) * STEP) * this.terrainFrequency;
                    for (int x = 0; x < CORE; x++) {
                        float sampleX = (originX + (x - 1) * STEP) * this.terrainFrequency;
                        float bed = Math.max(this.openOcean.seabedLimit(), this.openOcean.height().compute(sampleX, sampleZ, 0));
                        depths[z * CORE + x] = Math.max(0.02F, (levels.water - bed) * levels.worldHeight);
                    }
                }
                patch.oceanDepth = depths;
            }
        }
        return depths;
    }

    private static void relax(float[] heights, float[] reach, float[] nearX, float[] nearZ, float[] rock, float[] exposure,
        int x, int z, int dx, int dz) {
        int i = z * SIDE + x;
        if (heights[i] > 0.0F) return;
        propagate(reach, nearX, nearZ, rock, exposure, x, z, i, i + dx);
        propagate(reach, nearX, nearZ, rock, exposure, x, z, i, i + dz);
        propagate(reach, nearX, nearZ, rock, exposure, x, z, i, i + dz - 1);
        propagate(reach, nearX, nearZ, rock, exposure, x, z, i, i + dz + 1);
    }

    private static void propagate(float[] reach, float[] nearX, float[] nearZ, float[] rock, float[] exposure, int x, int z, int to,
        int from) {
        if (reach[from] >= REACH_SQUARED) return;
        float ex = x - nearX[from];
        float ez = z - nearZ[from];
        float candidate = ex * ex + ez * ez;
        if (candidate < reach[to]) {
            reach[to] = candidate;
            nearX[to] = nearX[from];
            nearZ[to] = nearZ[from];
            rock[to] = rock[from];
            exposure[to] = exposure[from];
        }
    }

    /**
     * The shelf depth at a column an island raised by relief blocks. The relief is measured from the deep floor the island rose
     * from, so it is not subtracted from the shelf: the island keeps only the part of its bed that stands above the shelf, and
     * its own shelf joins the continental one.
     */
    static float islandShelf(float shelfDepth, float depth, float relief) {
        return shelfDepth - smooth(0.0F, 4.0F, relief) * softPositive(shelfDepth - depth);
    }

    // The positive part with its knee rounded over SOFT blocks either side: where the profile meets the natural bed the depth
    // contours bend instead of kinking.
    static float softPositive(float value) {
        if (value >= SOFT) return value;
        if (value <= -SOFT) return 0.0F;
        float t = value + SOFT;
        return t * t / (4.0F * SOFT);
    }

    private static boolean inside(int x, int z) {
        return x >= 0 && z >= 0 && x < SIDE && z < SIDE;
    }

    private static float halfSquare(float value) {
        return 0.5F * value * value;
    }

    // Tensor-product quadratic B-spline with a continuous first derivative across the knot grid.
    private static float interpolate(float[] values, int i, float west, float centreX, float east,
        float north, float centreZ, float south) {
        return row(values, i, west, centreX, east) * north
            + row(values, i + CORE, west, centreX, east) * centreZ
            + row(values, i + 2 * CORE, west, centreX, east) * south;
    }

    private static float row(float[] values, int i, float west, float centre, float east) {
        return values[i] * west + values[i + 1] * centre + values[i + 2] * east;
    }

    static float smooth(float low, float high, float value) {
        float f = NoiseUtil.clamp((value - low) / (high - low), 0.0F, 1.0F);
        return f * f * (3.0F - 2.0F * f);
    }

    private static final class Patch {
        final float[] distance;
        final float[] rock;
        final float[] exposure;
        final float[] marine;
        final float[] wet;
        final boolean[] openOcean;
        // Only continental shelf samples in the seaward join need the second noise field.
        volatile float[] oceanDepth;

        Patch(int length) {
            this.distance = new float[length];
            this.rock = new float[length];
            this.exposure = new float[length];
            this.marine = new float[length];
            this.wet = new float[length];
            this.openOcean = new boolean[length];
        }
    }

    private static final class RecentPatch {
        private long key;
        private Patch patch;
    }

    // Guarded by its own monitor.
    private static final class Tile {
        // Present only for adaptive 32-block tiles. Anchor and bank tiles use individual sample flags.
        int[] completeRows;
        final float[] heights = new float[TILE * TILE];
        // Zero until sampled, then SAMPLED with the ROCK and SEA classes of the original surface.
        final byte[] kinds = new byte[TILE * TILE];
    }

    private static final class Profiles {
        private static final Profiles SHELTERED_SAND = new Profiles(0.15, 0.065, 12, 4.5, 0.010);
        private static final Profiles EXPOSED_SAND = new Profiles(0.20, 0.095, 10, 6.5, 0.014);
        private static final Profiles SHELTERED_ROCK = new Profiles(0.22, 0.22, 6, 5.5, 0.016);
        private static final Profiles EXPOSED_ROCK = new Profiles(0.31, 0.42, 6, 8.5, 0.022);
        private static final Profiles MOUTH = new Profiles(0.13, 0.028, 22, 4.0, 0.010);
        private static final Profiles TIDAL_FLAT = new Profiles(0.10, 0.0125, 65, 3.0, 0.008);
        private static final double SHELF_JOIN = 32.0;
        private final float[] depth = new float[REACH + 1];

        private Profiles(double a, double face, int faceWidth, double closure, double shelf) {
            double shift = Math.pow(2.0 * a / (3.0 * face), 3.0);
            double shiftPower = Math.pow(shift, 2.0 / 3.0);
            double atFace = face * faceWidth;
            double atClosure = Math.pow((closure - atFace) / a + shiftPower, 1.5);
            double closureX = faceWidth + atClosure - shift;
            double closureSlope = 2.0 * a / (3.0 * Math.cbrt(atClosure));
            for (int x = 0; x <= REACH; x++) {
                if (x <= faceWidth) {
                    this.depth[x] = (float) (face * x);
                } else if (x <= closureX) {
                    double u = Math.cbrt(x - faceWidth + shift);
                    this.depth[x] = (float) (atFace + a * (u * u - shiftPower));
                } else {
                    double t = x - closureX;
                    double blend = Math.min(t, SHELF_JOIN);
                    this.depth[x] = (float) (closure + closureSlope * blend
                        + (shelf - closureSlope) * blend * blend / (2.0 * SHELF_JOIN) + shelf * (t - blend));
                }
            }
        }

        private float depthAt(float metres) {
            if (metres >= REACH) return this.depth[REACH];
            int x = (int) metres;
            return NoiseUtil.lerp(this.depth[x], this.depth[x + 1], metres - x);
        }
    }
}
