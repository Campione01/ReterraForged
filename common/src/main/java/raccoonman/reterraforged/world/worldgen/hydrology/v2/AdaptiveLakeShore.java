package raccoonman.reterraforged.world.worldgen.hydrology.v2;

import java.util.BitSet;
import java.util.Objects;

/** Certifies fine lake membership at committed dry/wet interfaces using exact owned columns. */
public final class AdaptiveLakeShore {
    @FunctionalInterface
    public interface OwnedBase {
        /** Exact reader base in blocks. NaN denotes absent or uncertified owned support. */
        double height(int x, int z);
    }

    /** The fixed overlay makes the seed coordinates knowable before any component is visited.
     * A prefetch never consumes a survey column, settles membership or reports a deferred error. */
    public interface SeedPlan extends OwnedBase {
        void seed(int x, int z, double plane);
        void renderSeeds();
    }

    interface LatticeSupport {
        int lakeAt(int node);
        double plane(int lake);
        boolean holdsDry(int node);
    }

    private AdaptiveLakeShore() {}

    public static LakeShoreRefinement recover(FluvialReader reader, ErosionState state, OwnedBase base,
                                              long surveyColumnLimit, SolveControl control) {
        Objects.requireNonNull(base, "exact owned base");
        var header = reader.header();
        if (header.originX != state.epochOriginX || header.originZ != state.epochOriginZ
                || header.spacing != state.lattice.spacing || header.width != state.lattice.width || header.height != state.lattice.height) {
            throw new IllegalArgumentException("shore reader and epoch lattice disagree");
        }
        if (surveyColumnLimit < 1) throw new IllegalArgumentException("invalid shore column limit");
        if (state.lakeCount == 0) return LakeShoreRefinement.combine(java.util.List.of());

        var spills = new BitSet(state.lattice.size);
        for (int lake = 0; lake < state.lakeCount; lake++) {
            if (state.lakeOutlet[lake] >= 0) spills.set(state.lakeOutlet[lake]);
        }
        var support = new LatticeSupport() {
            @Override
            public int lakeAt(int node) {
                return state.lakeId[node];
            }

            @Override
            public double plane(int lake) {
                return state.lakeLevel[lake];
            }

            @Override
            public boolean holdsDry(int node) {
                return spills.get(node) || !state.active(node) || state.lakeId[node] < 0
                    && ((state.flags[node] & NodeFlags.LAKE_OUTLET) != 0
                        || state.floorRecord != null && state.floorRecord.step(node) != 0
                        || state.deposited != null && state.deposited[node] > 0f);
            }
        };
        return recoverFromLattice(reader, base, support, null, surveyColumnLimit, control);
    }

    /** The seed window limits candidate discovery. Perimeter evidence still comes from the exact owned base. */
    static LakeShoreRefinement recoverFromLattice(FluvialReader reader, OwnedBase base, LatticeSupport support,
                                                  LakeShoreRefinement.Window seedWindow, long columnLimit, SolveControl control) {
        Objects.requireNonNull(base, "exact owned base");
        var header = reader.header();
        int spacing = exactInt(header.spacing);
        int originX = exactInt(header.originX), originZ = exactInt(header.originZ);
        if (spacing < 1) throw new IllegalArgumentException("invalid shoreline grid spacing");
        long minCol = 1, minRow = 1, maxCol = header.width - 2, maxRow = header.height - 2;
        if (seedWindow != null) {
            long dx = (long) seedWindow.minX() - originX, dz = (long) seedWindow.minZ() - originZ;
            minCol = Math.max(minCol, -Math.floorDiv(-dx, spacing));
            minRow = Math.max(minRow, -Math.floorDiv(-dz, spacing));
            maxCol = Math.min(maxCol, Math.floorDiv(dx + seedWindow.width() - 1, spacing));
            maxRow = Math.min(maxRow, Math.floorDiv(dz + seedWindow.depth() - 1, spacing));
        }
        if (minCol > maxCol || minRow > maxRow) return LakeShoreRefinement.combine(java.util.List.of());
        var survey = new LakeShoreRefinement.Survey(reader, (x, z, sampled) -> {
            double height = base.height(x, z);
            if (!Double.isFinite(height)) return null;
            reader.sample(x, z, height, sampled);
            if (!sampled.owned) return null;
            boolean protectedDry = protectedSupport(header, support, originX, originZ, spacing, x, z)
                || sampled.landform == BlockSample.TERRACE || sampled.landform == BlockSample.DEPOSIT || sampled.relict >= 0;
            int lake = sampled.lake;
            double plane = lake >= 0 ? support.plane(lake) : Double.NaN;
            int candidate = lake >= 0 && !protectedDry && Double.isNaN(sampled.water)
                && height < plane && sampled.relative < plane ? lake : -1;
            return new LakeShoreRefinement.Site(height, candidate, protectedDry);
        }, columnLimit, control);
        SeedPlan plan = base instanceof SeedPlan batched ? batched : null;
        for (int pass = plan == null ? 1 : 0; pass <= 1; pass++) {
            for (int row = (int) minRow; row <= maxRow; row++) {
                control.check();
                for (int col = (int) minCol; col <= maxCol; col++) {
                    int node = row * header.width + col;
                    if (support.lakeAt(node) >= 0 || support.holdsDry(node)) continue;
                    int lake = adjacentLake(support, node, header.width);
                    if (lake < 0) continue;
                    int x = Math.toIntExact(originX + (long) col * spacing);
                    int z = Math.toIntExact(originZ + (long) row * spacing);
                    if (pass == 0) plan.seed(x, z, support.plane(lake));
                    else survey.include(x, z, lake);
                }
                if (pass == 1) PublicationProgress.report(control, PublicationProgress.Step.SHORE,
                    (int) (row - minRow + 1), (int) (maxRow - minRow + 1));
            }
            if (pass == 0) plan.renderSeeds();
        }
        return survey.finish();
    }

    private static int adjacentLake(LatticeSupport support, int node, int width) {
        int west = support.lakeAt(node - 1), east = support.lakeAt(node + 1);
        int north = support.lakeAt(node - width), south = support.lakeAt(node + width);
        int lake = Math.max(Math.max(west, east), Math.max(north, south));
        return (west < 0 || west == lake) && (east < 0 || east == lake) && (north < 0 || north == lake) && (south < 0 || south == lake)
            ? lake : -1;
    }

    private static boolean protectedSupport(StoredForm.Header header, LatticeSupport support, int ox, int oz, int spacing, int x, int z) {
        long dx = (long) x - ox, dz = (long) z - oz;
        long col = Math.floorDiv(dx, spacing), row = Math.floorDiv(dz, spacing);
        if (col < 0 || row < 0 || col >= header.width - 1 || row >= header.height - 1) return true;
        int node = (int) row * header.width + (int) col;
        boolean offX = dx % spacing != 0, offZ = dz % spacing != 0;
        return support.holdsDry(node) || offX && support.holdsDry(node + 1)
            || offZ && support.holdsDry(node + header.width)
            || offX && offZ && support.holdsDry(node + header.width + 1);
    }

    private static int exactInt(double value) {
        int result = (int) value;
        if (result != value) throw new IllegalArgumentException("nonintegral shoreline grid");
        return result;
    }
}
