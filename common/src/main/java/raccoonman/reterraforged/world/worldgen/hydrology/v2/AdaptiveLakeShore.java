package raccoonman.reterraforged.world.worldgen.hydrology.v2;

import java.util.BitSet;
import java.util.Objects;

/** Certifies fine lake membership at committed dry/wet interfaces using exact owned columns. */
public final class AdaptiveLakeShore {
    @FunctionalInterface
    public interface OwnedBase {
        /** Exact reader base in blocks. NaN denotes absent or uncertified owned support. */
        double height(int x, int z);

        /** Whether the column is owned. Workers ask this too: override it where {@link #height} belongs to the solving thread. */
        default boolean owns(int x, int z) { return Double.isFinite(height(x, z)); }
    }

    /** The fixed overlay makes the seed coordinates knowable before any component is visited.
     * A prefetch never consumes a survey column, settles membership or reports a deferred error. */
    public interface SeedPlan extends OwnedBase {
        void seed(int x, int z, double plane);
        void renderSeeds();

        /** Called once, after {@link #renderSeeds}, on the coordinator: a plan may render ahead the tiles that the
         * components of the seeds grow into. The ordered walk loads whatever is missing itself. */
        default void renderReach(LakeShoreReach reach) {}
    }

    /** Optional coordinator observation on the solve control. Reader, support and sample
     * are borrowed during the callback only. Never query the height source from a callback. */
    public interface Witness {
        default void begin(FluvialReader joined, LatticeSupport support, long limit) {}
        default void candidate(int x, int z, int lake, boolean seen, long remaining) {}
        default void request(int x, int z, long remainingBefore) {}
        /** A missing site has no sample. */
        default void observed(int x, int z, LakeShoreRefinement.Site site, BlockSample sample) {}
        default void member(int x, int z, int lake, double level, int size, Verdict verdict) {}
    }

    public enum Verdict { NO_ANCHOR, MIXED_LEVELS, NO_DRY_PERIMETER, OPEN, CORNER, CLOSED }

    public interface LatticeSupport {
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
                return state.lakeId.get(node);
            }

            @Override
            public double plane(int lake) {
                return state.lakeLevel[lake];
            }

            @Override
            public boolean holdsDry(int node) {
                return spills.get(node) || !state.active(node) || state.lakeId.get(node) < 0
                    && ((state.flags[node] & NodeFlags.LAKE_OUTLET) != 0
                        || state.floorRecord != null && state.floorRecord.step(node) != 0
                        || state.deposited != null && state.deposited.get(node) > 0f);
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
            return site(reader, support, originX, originZ, spacing, x, z, height, sampled);
        }, columnLimit, control);
        if (control instanceof Witness witness) witness.begin(reader, support, columnLimit);
        SeedPlan plan = base instanceof SeedPlan batched ? batched : null;
        for (int pass = plan == null ? 1 : 0; pass <= 1; pass++) {
            for (int row = (int) minRow; row <= maxRow; row++) {
                control.check();
                for (int col = (int) minCol; col <= maxCol; col++) {
                    int node = row * header.width + col;
                    int lake = seedLake(support, node, header.width);
                    if (lake < 0) continue;
                    int x = Math.toIntExact(originX + (long) col * spacing);
                    int z = Math.toIntExact(originZ + (long) row * spacing);
                    if (pass == 0) plan.seed(x, z, support.plane(lake));
                    else survey.include(x, z, lake);
                }
                if (pass == 1) PublicationProgress.report(control, PublicationProgress.Step.SHORE,
                    (int) (row - minRow + 1), (int) (maxRow - minRow + 1));
            }
            if (pass == 0) {
                plan.renderSeeds();
                plan.renderReach(new LakeShoreReach(reader, support, originX, originZ, spacing,
                    (int) minCol, (int) minRow, (int) maxCol, (int) maxRow, columnLimit));
            }
        }
        return survey.finish();
    }

    /** The exact site at a finite owned height, or null where the reader does not own the column. */
    static LakeShoreRefinement.Site site(FluvialReader reader, LatticeSupport support, int originX, int originZ, int spacing,
                                         int x, int z, double height, BlockSample sampled) {
        reader.sample(x, z, height, sampled);
        if (!sampled.owned) return null;
        boolean protectedDry = protectedSupport(reader.header(), support, originX, originZ, spacing, x, z)
            || sampled.landform == BlockSample.TERRACE || sampled.landform == BlockSample.DEPOSIT || sampled.relict >= 0;
        int lake = sampled.lake;
        double plane = lake >= 0 ? support.plane(lake) : Double.NaN;
        int candidate = lake >= 0 && !protectedDry && Double.isNaN(sampled.water)
            && height < plane && sampled.relative < plane ? lake : -1;
        return new LakeShoreRefinement.Site(height, candidate, protectedDry);
    }

    /** The lake whose components start at this lattice node, or -1. Few nodes have a lake beside them, so that is asked first. */
    static int seedLake(LatticeSupport support, int node, int width) {
        if (support.lakeAt(node) >= 0) return -1;
        int lake = adjacentLake(support, node, width);
        return lake < 0 || support.holdsDry(node) ? -1 : lake;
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
