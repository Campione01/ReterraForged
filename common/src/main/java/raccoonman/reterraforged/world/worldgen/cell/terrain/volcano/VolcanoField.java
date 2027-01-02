package raccoonman.reterraforged.world.worldgen.cell.terrain.volcano;

import java.util.concurrent.atomic.AtomicReferenceArray;
import java.util.function.Predicate;

import org.jetbrains.annotations.Nullable;

import raccoonman.reterraforged.data.worldgen.preset.settings.WorldSettings.ControlPoints;
import raccoonman.reterraforged.world.worldgen.cell.Cell;
import raccoonman.reterraforged.world.worldgen.cell.CellPopulator;
import raccoonman.reterraforged.world.worldgen.cell.continent.Continent;
import raccoonman.reterraforged.world.worldgen.cell.heightmap.Levels;
import raccoonman.reterraforged.world.worldgen.cell.terrain.ConeTerrain;
import raccoonman.reterraforged.world.worldgen.cell.terrain.TerrainType;
import raccoonman.reterraforged.world.worldgen.noise.NoiseUtil;
import raccoonman.reterraforged.world.worldgen.surface.CalderaCache;
import raccoonman.reterraforged.world.worldgen.util.PosUtil;

// Follows MetaRegionLayer.java and StratovolcanoFeature.java c2ad2d5e, MIT, FreeTerraForged Contributors.
public final class VolcanoField {
    public record Shape(float baseRadius, float height, float chance, float offshore, float live,
                        float erosion, float cones, float remnant, boolean detail) {}

    public record Vent(int x, int z, int seed, float rim) {}

    private record Square(int x, int z, Massif[] mountains, ConeTerrain.Palette[] palettes) {}
    private record Site(int x, int z, @Nullable Massif mountain) {}

    private final AtomicReferenceArray<Site> sites = new AtomicReferenceArray<>(256);
    private final AtomicReferenceArray<Square> squares = new AtomicReferenceArray<>(256);
    private final AtomicReferenceArray<Flank> flanks = new AtomicReferenceArray<>(8);
    private int oldest;
    private final CalderaCache calderas = new CalderaCache();

    public CalderaCache calderas() {
        return calderas;
    }
    private final int seed, spacing, headroom, ceiling;
    private final Levels levels;
    private final ControlPoints points;
    private final Continent continent;
    private final Shape shape;
    @Nullable private final RegionalPipes pipes;
    private final CellPopulator substrate;

    public VolcanoField(int seed, Shape shape, int top, Levels levels, ControlPoints points, Continent continent,
                        @Nullable RegionalPipes pipes, CellPopulator substrate) {
        this.seed = seed;
        this.shape = shape;
        this.levels = levels;
        this.points = points;
        this.continent = continent;
        this.pipes = pipes;
        this.substrate = substrate;
        spacing = Math.round(shape.baseRadius * 3.15f);
        headroom = top - levels.waterLevel - 32;
        ceiling = top - levels.waterY;
    }

    @Nullable
    Massif site(int ix, int iz) {
        int slot = (ix + 31 * iz) & 255;
        var hit = sites.get(slot);
        if (hit != null && hit.x == ix && hit.z == iz) return hit.mountain;
        var model = candidate(ix, iz);
        if (model == null) return null;
        var mountain = SummitFit.fit(this, model, ceiling);
        sites.set(slot, new Site(ix, iz, mountain));
        return mountain;
    }

    @Nullable
    private Massif candidate(int ix, int iz) {
        int key = NoiseUtil.hash2D(seed, ix, iz);
        float draw = Massif.roll(key);
        if (headroom < 24 || draw >= Math.max(shape.chance, shape.offshore)) return null;
        int x = ix * spacing + Math.round(spacing * (.26f + .48f * Massif.roll(key + 1)));
        int z = iz * spacing + Math.round(spacing * (.26f + .48f * Massif.roll(key + 2)));
        boolean marine = continent.getEdgeValue(x, z) < points.coast;
        if (draw >= (marine ? shape.offshore : shape.chance)) return null;
        float radius = shape.baseRadius * (.84f + .32f * Massif.roll(key - 1)) * (marine ? .88f : 1);
        float h = .889f + .052f * Massif.roll(key - 2);
        // Scale the share of available relief, leaving room for the irregular crest.
        float rise = headroom * h * shape.height / (1 + h * (shape.height - 1));
        return new Massif(x, z, key, radius, marine, rise, shape);
    }

    /** Sampling the old surface for the fit must never ask for that same fit.
     * Keep the regional recipe under the entire original footprint unchanged. */
    public boolean overlapsOriginal(int x0, int z0, int x1, int z1) {
        int east = Math.floorDiv(x1, spacing) + 1, south = Math.floorDiv(z1, spacing) + 1;
        for (int iz = Math.floorDiv(z0, spacing) - 1; iz <= south; iz++) {
            for (int ix = Math.floorDiv(x0, spacing) - 1; ix <= east; ix++) {
                var m = candidate(ix, iz);
                if (m != null && intersects(m, x0, z0, x1, z1)) return true;
            }
        }
        return false;
    }

    /** Every footprint extends less than one square from its centre. No cache ordering enters the blend. */
    private Square square(int ix, int iz) {
        int slot = (ix + 31 * iz) & 255;
        var hit = squares.get(slot);
        if (hit != null && hit.x == ix && hit.z == iz) return hit;
        var sites = new Massif[9];
        int count = 0;
        for (int row = iz - 1; row <= iz + 1; row++) {
            for (int col = ix - 1; col <= ix + 1; col++) {
                var m = site(col, row);
                if (m != null && intersects(m, ix * spacing, iz * spacing, (ix + 1) * spacing, (iz + 1) * spacing)) {
                    sites[count++] = m;
                }
            }
        }
        var palettes = new ConeTerrain.Palette[count];
        for (int i = 0; i < count; i++) palettes[i] = new ConeTerrain.Palette(sites[i].vent.seed(), sites[i].peak);
        var result = new Square(ix, iz, java.util.Arrays.copyOf(sites, count), palettes);
        // A simultaneous point and batch read of a cold square share terrain identities.
        var first = squares.compareAndExchange(slot, hit, result);
        if (first != null && first.x == ix && first.z == iz) return first;
        return result;
    }

    private static boolean intersects(Massif m, int x0, int z0, int x1, int z1) {
        float reach = m.radius * 1.55f;
        return m.vent.x + reach >= x0 && m.vent.x - reach <= x1 && m.vent.z + reach >= z0 && m.vent.z - reach <= z1;
    }

    public boolean intersects(int x0, int z0, int x1, int z1) {
        for (int iz = Math.floorDiv(z0, spacing); iz <= Math.floorDiv(z1, spacing); iz++) {
            for (int ix = Math.floorDiv(x0, spacing); ix <= Math.floorDiv(x1, spacing); ix++) {
                for (var m : square(ix, iz).mountains) if (intersects(m, x0, z0, x1, z1)) return true;
            }
        }
        return false;
    }

    /** The world's top in normalized height units. No cone that was fitted below it raises ground this far. */
    public float top() {
        return levels.water + ceiling * levels.unit;
    }

    /** Opposite corners in block space, including zoom and the rounding of large coordinates. */
    public boolean intersectsChunk(float x0, float z0, float x1, float z1) {
        if (Math.abs(x1 - x0) > spacing || Math.abs(z1 - z0) > spacing) return true;
        return intersects((int) Math.floor(Math.min(x0, x1)), (int) Math.floor(Math.min(z0, z1)),
            (int) Math.ceil(Math.max(x0, x1)), (int) Math.ceil(Math.max(z0, z1)));
    }

    private static float original(Cell cell) {
        return cell.height <= 0 ? Math.min(cell.height, cell.seabedHeight) : cell.height;
    }

    // Block heights relative to sea level. Bury the foot of an older range without lowering its crest.
    static float bed(Massif m, float dx, float dz, float nativeY) {
        float cone = m.surface(dx, dz);
        float thickness = cone - nativeY;
        if (thickness <= 0) return nativeY;
        if (thickness >= 125) return cone;
        float drifts = Massif.wave(dx, dz, m.vent.seed() + 212, .003f)
            + .39f * Massif.wave(dx, dz, m.vent.seed() + 213, .009f);
        float burial = (34 + 20 * drifts) * (1 - Massif.smooth(25, 125, thickness));
        return nativeY + thickness * thickness / (thickness + burial);
    }

    float sampleNative(Massif m, Cell scratch, float dx, float dz) {
        substrate.apply(scratch.reset(), m.vent.x + dx, m.vent.z + dz);
        return (original(scratch) - levels.water) * levels.worldHeight;
    }

    // Only potentially over-height columns need the exact burial and routed material.
    float crestHeight(Massif site, Cell scratch, ConeTerrain.Palette palette, int dx, int dz) {
        sampleNative(site, scratch, dx, dz);
        apply(scratch, site, palette, null, dx, dz, dx * dx + dz * dz);
        return (scratch.height - levels.water) * levels.worldHeight;
    }

    // A vent can occur in several squares. Only this small directory holds its completed arrays.
    private Flank flank(Massif m) {
        int key = m.vent.seed();
        for (int i = 0; i < flanks.length(); i++) {
            Flank found = flanks.get((key + i) & (flanks.length() - 1));
            if (found == null) break;
            if (found.vent().equals(m.vent)) return found;
        }
        return build(m);
    }

    // At most one workspace per field. The substrate used during construction has no volcanic layer.
    private synchronized Flank build(Massif m) {
        int mask = flanks.length() - 1;
        int slot = oldest;
        for (int i = 0; i < flanks.length(); i++) {
            int at = (m.vent.seed() + i) & mask;
            Flank found = flanks.get(at);
            if (found == null) {
                slot = at;
                break;
            }
            if (found.vent().equals(m.vent)) return found;
        }
        Flank result = new Drainage(m).evolve(this);
        if (flanks.get(slot) != null) oldest = (oldest + 1) & mask;
        flanks.set(slot, result);
        return result;
    }

    /** Block positions may be sparse or zoomed. The caller protects centred pipes at finalisation. */
    public void applyBatch(Cell[] cells, float[] x, float[] z, int n) {
        for (int first = 0; first < n;) {
            int ix = (int) Math.floor((double) x[first] / spacing);
            int iz = (int) Math.floor((double) z[first] / spacing);
            int x0 = ix * spacing, z0 = iz * spacing;
            int end = first + 1;
            while (end < n && x[end] >= (double) x0 && x[end] < (double) x0 + spacing
                    && z[end] >= (double) z0 && z[end] < (double) z0 + spacing) end++;
            var square = square(ix, iz);
            for (int k = 0; k < square.mountains.length; k++) {
                Massif m = square.mountains[k];
                Flank grid = null;
                float reach = m.radius * 1.55f;
                for (int i = first; i < end; i++) {
                    float dx = x[i] - m.vent.x, dz = z[i] - m.vent.z;
                    float distance = dx * dx + dz * dz;
                    if (distance < reach * reach) grid = apply(cells[i], m, square.palettes[k], grid, dx, dz, distance);
                }
            }
            first = end;
        }
    }

    public void apply(Cell cell, float x, float z) {
        var square = square((int) Math.floor((double) x / spacing), (int) Math.floor((double) z / spacing));
        for (int k = 0; k < square.mountains.length; k++) {
            Massif m = square.mountains[k];
            float dx = x - m.vent.x, dz = z - m.vent.z;
            float distance = dx * dx + dz * dz;
            float reach = m.radius * 1.55f;
            if (distance < reach * reach) apply(cell, m, square.palettes[k], null, dx, dz, distance);
        }
        protectPipe(cell);
    }

    /** Centred live pipes need their cap even in chunks outside all stratovolcano footprints. */
    public void protectPipe(Cell cell) {
        if (cell.terrain == TerrainType.VOLCANO_PIPE && cell.height > levels.water) cell.erosionMask = true;
    }

    @Nullable
    private Flank apply(Cell cell, Massif site, ConeTerrain.Palette palette, @Nullable Flank grid, float dx, float dz, float distance) {
        float rock = 1.6f * site.vent.rim + 8;
        if (site.active && distance <= rock * rock) cell.erosionMask = true;
        Massif m = site.model;
        if (site != m) {
            dx /= site.scale;
            dz /= site.scale;
            distance = dx * dx + dz * dz;
        }
        float d = (float) StrictMath.sqrt(distance);
        float r = d / m.radius;
        float weight = 1 - Massif.smooth(1.04f, 1.55f, r);
        float original = original(cell);
        float nativeY = (original - levels.water) * levels.worldHeight;
        float top = bed(m, dx, dz, site == m ? nativeY : nativeY / site.scale);
        int i = -1;
        float a = 0, b = 0, change = 0, basalt = 0;
        float mix = r < Flank.EDGE ? m.transition(dx, dz, d) * (1 - Massif.smooth(.92f, Flank.EDGE, r)) : 0;
        if (mix > 0) {
            if (grid == null) grid = flank(site);
            float u = gridX(grid, dx, dz), v = gridZ(grid, dx, dz);
            i = ((int) v - 1) * grid.side() + (int) u - 1;
            a = u - (int) u;
            b = v - (int) v;
            long sample = grid.sample(i, a, b);
            change = PosUtil.unpackLeftf(sample);
            basalt = PosUtil.unpackRightf(sample);
            top += mix * Flank.detail(m, dx, dz, change, basalt);
        }
        top *= site.scale;
        if (top <= nativeY) return grid;
        float height = original + weight * (top - nativeY) * levels.unit;
        if (height <= 0) {
            cell.seabedHeight = height;
            return grid;
        }
        cell.height = height;
        cell.seabedHeight = 0;
        float relief = Math.max(0, height - Math.max(0, original));
        cell.coastalIslandRelief += relief;
        if (height > levels.water) {
            float edge = points.coast + (points.inland - points.coast)
                * Massif.smooth(0, 18, (height - levels.water) * levels.worldHeight);
            cell.continentEdge = Math.max(cell.continentEdge, edge);
            if (!Float.isNaN(cell.continentEdgeBeforeBay)) {
                cell.continentEdgeBeforeBay = Math.max(cell.continentEdgeBeforeBay, edge);
            }
            if (m.active && d <= 1.15f * m.vent.rim) cell.terrain = TerrainType.VOLCANO_PIPE;
            else if (relief >= levels.unit || cell.terrain.isSubmerged()) {
                float rise = (height - levels.water) * levels.worldHeight / site.peak;
                cell.terrain = i < 0 ? ash(palette, rise)
                    : FlankCover.at(palette, grid, i, a, b, dx, dz, rise, mix * change, mix * basalt);
            }
        }
        return grid;
    }

    private static float gridX(Flank grid, float dx, float dz) {
        return grid.side() / 2 + dx / grid.step() + Flank.shift(dx, dz, grid.vent().seed() + 45, grid.step());
    }

    private static float gridZ(Flank grid, float dx, float dz) {
        return grid.side() / 2 + dz / grid.step() + Flank.shift(dx, dz, grid.vent().seed() + 46, grid.step());
    }

    private static ConeTerrain ash(ConeTerrain.Palette palette, float rise) {
        return palette.at(rise, .5F, 0, ConeTerrain.Surface.ASH);
    }

    /** A pipe keeps its terrain identity. Recover just its deposit when the surface or a trunk asks for it. */
    @Nullable
    public ConeTerrain wallCover(int x, int z, float height) {
        var square = square(Math.floorDiv(x, spacing), Math.floorDiv(z, spacing));
        for (int k = 0; k < square.mountains.length; k++) {
            var site = square.mountains[k];
            if (!liveWithin(site, x, z, 0)) continue;
            float dx = (x - site.vent.x) / site.scale, dz = (z - site.vent.z) / site.scale;
            // The whole crater is inside the untapered part of the flank.
            float mix = site.model.transition(dx, dz, Massif.distance(dx, dz));
            var palette = square.palettes[k];
            float rise = (height - levels.water) * levels.worldHeight / site.peak;
            if (mix == 0) return ash(palette, rise);
            var grid = flank(site);
            float u = gridX(grid, dx, dz), v = gridZ(grid, dx, dz);
            int i = ((int) v - 1) * grid.side() + (int) u - 1;
            float a = u - (int) u, b = v - (int) v;
            long sample = grid.sample(i, a, b);
            return FlankCover.at(palette, grid, i, a, b, dx, dz, rise, mix * PosUtil.unpackLeftf(sample), mix * PosUtil.unpackRightf(sample));
        }
        return null;
    }

    @Nullable
    public Vent liveNear(int x, int z, int padding) {
        int ix = Math.floorDiv(x, spacing), iz = Math.floorDiv(z, spacing);
        for (var m : square(ix, iz).mountains) {
            if (liveWithin(m, x, z, padding)) return m.vent;
        }
        // Centres are inset by 0.26 of a square before rounding. Even the widest
        // live disk uses under 0.031 (1.16 * 0.052 * 1.6 / 3.15), leaving a fifth clear.
        int extra = padding - spacing / 5;
        if (extra <= 0) return null;
        // Wide support can cross a boundary even when the mountain's footprint does not.
        int east = Math.floorDiv(x + extra, spacing), south = Math.floorDiv(z + extra, spacing);
        for (int row = Math.floorDiv(z - extra, spacing); row <= south; row++) {
            for (int col = Math.floorDiv(x - extra, spacing); col <= east; col++) {
                if (col == ix && row == iz) continue;
                var m = site(col, row);
                if (m != null && liveWithin(m, x, z, padding)) return m.vent;
            }
        }
        return null;
    }

    private static boolean liveWithin(Massif m, int x, int z, int padding) {
        if (!m.active) return false;
        float dx = x - m.vent.x, dz = z - m.vent.z, reach = m.vent.rim * 1.6f + padding;
        return dx * dx + dz * dz <= reach * reach;
    }

    /** A start normally occupies one square, but a large set of pieces can reach more than one vent. */
    public boolean anyLiveNear(int x0, int z0, int x1, int z1, Predicate<Vent> touches) {
        int east = Math.floorDiv(x1, spacing), south = Math.floorDiv(z1, spacing);
        for (int iz = Math.floorDiv(z0, spacing); iz <= south; iz++) {
            for (int ix = Math.floorDiv(x0, spacing); ix <= east; ix++) {
                for (var m : square(ix, iz).mountains) {
                    if (!m.active) continue;
                    var vent = m.vent;
                    // The entire spill disk lies inside the vent's own square. Ignore the flanks of neighbours.
                    if (Math.floorDiv(vent.x, spacing) != ix || Math.floorDiv(vent.z, spacing) != iz) continue;
                    double dx = vent.x - Math.clamp(vent.x, x0, x1), dz = vent.z - Math.clamp(vent.z, z0, z1);
                    double reach = Math.ceil(vent.rim * 1.6) + 2;
                    if (dx * dx + dz * dz <= reach * reach && touches.test(vent)) return true;
                }
            }
        }
        return false;
    }

    public boolean reserved(int x, int z, int padding) {
        if (liveNear(x, z, padding + 8) != null) return true;
        // A dormant central bowl supersedes any regional pipe in the old substrate.
        for (var m : square(Math.floorDiv(x, spacing), Math.floorDiv(z, spacing)).mountains) {
            float dx = x - m.vent.x, dz = z - m.vent.z;
            if (dx * dx + dz * dz < .09f * m.radius * m.radius) return false;
        }
        return pipes != null && pipes.reserved(x, z, padding);
    }
}
