package raccoonman.reterraforged.world.worldgen.hydrology.preparation;

import raccoonman.reterraforged.world.worldgen.GeneratorContext;
import raccoonman.reterraforged.world.worldgen.cell.Cell;
import raccoonman.reterraforged.world.worldgen.cell.fluvial.FluvialOverlay;
import raccoonman.reterraforged.world.worldgen.cell.heightmap.Heightmap;
import raccoonman.reterraforged.world.worldgen.cell.heightmap.InlandTerrainBounds;
import raccoonman.reterraforged.world.worldgen.cell.terrain.TerrainType;
import raccoonman.reterraforged.world.worldgen.hydrology.landscape.repository.RealisticFluvialOverlay;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.AdaptiveDrainage.Bounds;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.SolveControl;

/**
 * C2 for the native FULL placement generator, never the hybrid light kernel.
 * Construct at the filter snapshot barrier. All scratch belongs to the ray coordinator.
 * Failure to certify any operand is a request for the actual filtered core.
 */
final class FilterFiniteProof {
    private final GeneratorContext context;
    private final Heightmap map;
    private final FluvialOverlay overlay;
    private final FiniteProofKey key;
    private final Cell cell = new Cell();
    private final boolean supported;
    private long rectangles, exactInputs, shoreChecks;

    FilterFiniteProof(FiniteProofKey key, GeneratorContext context, FluvialOverlay overlay) {
        this.key = key;
        this.context = context;
        this.map = context.generator.getHeightmap();
        this.overlay = overlay;
        var terrain = key.surface().revision().identity().terrain();
        this.supported = key.proofVersion() == FiniteProofKey.VERSION
            && key.surface().context().filterVersion().equals(FiniteProofKey.filterVersion())
            && key.inputs() instanceof FiniteProofKey.Inputs && key.inputs().equals(FiniteProofKey.Inputs.capture(context))
            && terrain.scaleBits() == Double.doubleToRawLongBits(map.levels().worldHeight)
            && terrain.seed() == context.seed.root()
            && context.fluvialOverlay() == null && overlay instanceof RealisticFluvialOverlay
            && map.oceanCoverage() instanceof InlandTerrainBounds && InlandTerrainBounds.oceanFor(map) != null
            && certifiedArithmetic(key);
    }

    boolean current() {
        var l = map.levels();
        return context.generator.getHeightmap() == map && context.levels == l
            && key.inputs() != null && key.inputs().current(map, context.preset.filters())
            && (!(key.inputs() instanceof FiniteProofKey.Inputs)
                || l.worldHeight == 256 && l.waterY == 62 && l.water == 62 / 256F && l.unit == 1 / 256F
                && l.ground == 63 / 256F && l.ground(15) == 78 / 256F
                && l.ground(1) == 64 / 256F && l.ground(120) == 183 / 256F);
    }

    boolean supports(FiniteProofKey source) {
        return supported && key.equals(source) && current();
    }

    /**
     * Audited Erosion / PackedErosion, Modifier.range and in-place Smoothing.
     * Let u=2^-24, c the fixed terrain multiplier. All-owned marking restores
     * filter height and keeps riverMask=1. Clamped edge interpolation keeps
     * 1/4 <= c <= 1 through every allowed terrain retag. Masked cells stay fixed.
     *
     * M = 1 + carried sediment + sum(unmasked h/c). For h >= ground(15)
     * an erode tap takes d=min(h,amount*w) >= 0, subtracts RN(c*d) <= d and
     * credits d. Three rounded operations cost <= 4u M including subnormal
     * slack. A lower or masked tap can credit at most 32 unpaid units.
     * Uphill deposits still happen at zero deposition rate. D <= carried,
     * four bilinear shares sum to D before rounding, the height factor is
     * <= 1, and masked shares are discarded. The complements, products,
     * subtraction and height adds cost <= 24u M (including absolute error).
     *
     * At most N=250*12*12*32 steps, 45 positive radius-four taps per step:
     * (1 + 128*192^2 + 32*45*N) * exp((45*4+24)*N*u) < 2^52.
     * Thus gradient squares fit, |delta| < 2^54, speed squared over 32 steps
     * stays below 2^61 (negative radicands reset speed to zero), capacity
     * below 2^87. No division by zero in normalization. Each smoothing pass
     * uses <= 9 nonnegative taps with unit center, a rounded average and
     * coefficient in [0,1/4]. Even allowing 64u relative growth of max(1,h)
     * per write, two passes keep every height below 2^54.
     */
    static boolean certifiedArithmetic(FiniteProofKey key) {
        var size = key.layout().blocks();
        return key.inputs() instanceof FiniteProofKey.Inputs p && p.boundedStrength() && p.units() == 256 && p.waterY() == 62
            && size.size() == 128 && size.border() == 32 && size.total() == 192
            && p.drops() == 250 && p.lifetime() == 32 && p.volume() == 0.20017183F
            && p.velocity() == 0.1F && p.erosion() == 1 && Float.floatToRawIntBits(p.deposition()) == 0
            && p.iterations() == 2 && p.radius() == 1.8F && p.smoothing() == 0.20017183F;
    }

    // Called only after native and reader certification of the entire half-open apron.
    // An overlay hole could admit legacy rivers and a non-unit river mask.
    boolean inputs(Bounds padded, SolveControl control) {
        for (int z = padded.z0(); z < padded.z1(); z++) {
            control.check();
            for (int x = padded.x0(); x < padded.x1(); x++) if (!overlay.owns(x, z)) return false;
        }
        for (int z = padded.z0(); z < padded.z1(); z += 32) {
            for (int x = padded.x0(); x < padded.x1(); x += 32) {
                if (!block(x, z, 32, control)) return false;
            }
        }
        return true;
    }

    private boolean block(int x, int z, int side, SolveControl control) {
        control.check();
        if (InlandTerrainBounds.provesFilterInputEnvelope(map, x, z, x + side, z + side)) {
            rectangles++;
            return true;
        }
        if (side > 8) {
            int half = side / 2;
            return block(x, z, half, control) && block(x + half, z, half, control)
                && block(x, z + half, half, control) && block(x + half, z + half, half, control);
        }
        for (int j = z; j < z + side; j++) {
            for (int i = x; i < x + side; i++) {
                exactInputs++;
                if (!sample(i, j)) return false;
            }
        }
        return true;
    }

    private boolean sample(int x, int z) {
        map.applyTerrainForFilters(cell.reset(), x, z);
        float c = cell.terrain.erosionModifier();
        return cell.height >= 0 && cell.height <= 32 && Float.isFinite(cell.terrainRegionEdge)
            && cell.riverMask == 1 && c >= 0.25F && c <= 1;
    }

    /**
     * An actual non-shelf shore evaluation at one block depth forces the
     * interpolation path, including wet normalization, without reading a
     * filtered value. At a fixed x,z the knots, weights and river mask are
     * independent of depth. Wet is binary, marine is in [0,1] and zero at
     * dry knots. At integral sites the spline weights are nonnegative binary
     * fractions (multiples of 1/2048 per axis). Positive marine implies
     * positive wet. Distance is capped at 384, rock and exposure come from
     * clamped values and normalized positive sums. Any NaN in the resulting
     * profile propagates through softPositive, lerp or the shoreline weight.
     *
     * With zero saved floor, all other non-shelf depths either return early
     * or use those same profile operands with 0 < depth < 17.32. A lake or
     * wetland retag can only skip shaping. Force an ordinary tag to cover
     * both possibilities. Shelf branches have a separate ocean-depth source
     * and are left to the FULL renderer.
     */
    boolean query(int x, int z) {
        shoreChecks++;
        if (!sample(x, z) || cell.seabedHeight != 0) return false;
        if (map.coastalProfile() == null) return true;
        float edge = cell.continentEdgeBeforeBay;
        var points = map.controlPoints();
        if (edge > points.deepOcean - 0.03F && edge < points.inland + 0.04F) return false;
        cell.terrain = TerrainType.FLATS;
        cell.height = map.levels().water(-1);
        map.shapeShore(cell, x, z);
        return Float.isFinite(cell.height) && Math.abs(cell.height) <= 32;
    }

    long rectangles() { return rectangles; }
    long exactInputs() { return exactInputs; }
    long shoreChecks() { return shoreChecks; }
}
