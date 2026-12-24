package raccoonman.reterraforged.world.worldgen.hydrology.preparation;

import java.util.function.BiConsumer;
import java.util.function.Consumer;
import raccoonman.reterraforged.world.worldgen.hydrology.preparation.NativeAdaptivePasses.Proof;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.AdaptiveDrainage.Bounds;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.AdaptiveDrainage.Kind;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.AdaptiveDrainage.Profile;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.AdaptiveDrainage.Reason;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.AdaptiveDrainage.Refusal;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.AdaptiveDrainage.Site;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.AdaptiveSamplingRows;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.ClimateRunoffControls;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.LiveSolveControl;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.Round6Contracts;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.SolveControl;

/** A full owned coarse cell with an owned D8 halo has no outlet competition in any descendant. */
final class NativeOwnedRoot implements AdaptiveSamplingRows.OwnedRoot {
    private final Bounds root;
    private final Profile profile;
    private final Runnable workerCheckpoint;
    private final BiConsumer<Bounds, Proof> accept;
    private final float[] heights, runoff;
    private final Proof[] proofs;
    private final int[] keys;
    private int written, read;

    static long bytes(Profile profile) {
        int side = profile.coarse(), mids = square(side / profile.middle()), fine = square(side / profile.thalweg());
        // Two staged floats, the maximum queue and pass, and one packed middle-tier height tile.
        long columns = 16L * square(side) + 4L * square(profile.middle());
        long metadata = (1L + mids + fine) * (224L + Long.BYTES + Integer.BYTES);
        long perimeter = 4L * ((4L * side - 4) + mids * (4L * profile.middle() - 4) + fine * (4L * profile.thalweg() - 4));
        return 8192 + columns + metadata + perimeter;
    }

    private static int square(int x) { return x * x; }

    record ClimateRunoff(ClimateRunoffControls controls) implements NativeAdaptivePasses.Height {
        @Override public float at(int x, int z) {
            try {
                return controls.weightAt(x, z);
            } catch (IllegalArgumentException missing) {
                throw new Refusal(Reason.MISSING_SURFACE, "no exact climate runoff at " + x + ", " + z);
            }
        }
    }

    static NativeOwnedRoot stage(Bounds root, Profile profile, Bounds frame, NativeAdaptiveCoverage coverage,
                                 Consumer<Bounds> prefill, NativeAdaptivePasses.Height height, NativeAdaptivePasses.Height runoff, SolveControl control,
                                 BiConsumer<Bounds, Proof> accept) {
        int side = profile.coarse();
        if (root.x1() - root.x0() != side || root.z1() - root.z0() != side
                || root.x0() <= frame.x0() || root.z0() <= frame.z0() || root.x1() >= frame.x1() || root.z1() >= frame.z1()) return null;
        // The immutable census stores maximal runs. No pin or sea-page lookup is needed inside this halo.
        for (int z = root.z0() - 1; z <= root.z1(); z++) {
            int run = coverage.runAt(root.x0() - 1, z);
            if (coverage.kind(run) != Kind.OWNED || coverage.end(run) <= root.x1()) return null;
        }
        var result = new NativeOwnedRoot(root, profile, control, accept);
        // Frame recollection, any cache writes and the legacy runoff sampler belong to the coordinator.
        prefill.accept(root);
        ClimateRunoffControls climate = runoff instanceof ClimateRunoff rain ? rain.controls : null;
        int at = 0;
        for (int z = root.z0(); z < root.z1(); z++) {
            control.check();
            if (climate != null && climate.tryFillRow(root.x0(), z, result.runoff, at, side)) {
                if (height instanceof NativeAdaptiveTerrain frames && frames.copyLoadedRow(root.x0(), z, result.heights, at, side)) {
                    at += side;
                } else {
                    for (int x = root.x0(); x < root.x1(); x++) result.heights[at++] = height.at(x, z);
                }
                continue;
            }
            // A missing control, or a stateful legacy sampler, uses the original callback order.
            for (int x = root.x0(); x < root.x1(); x++) {
                result.heights[at] = height.at(x, z);
                result.runoff[at++] = runoff.at(x, z);
            }
        }
        return result;
    }

    private NativeOwnedRoot(Bounds root, Profile profile,
                            SolveControl control, BiConsumer<Bounds, Proof> accept) {
        this.root = root;
        this.profile = profile;
        this.accept = accept;
        this.workerCheckpoint = control instanceof LiveSolveControl live
            ? () -> live.checkpoint(false) : NativeAdaptivePasses.NO_CHECKPOINT;
        int side = profile.coarse();
        this.heights = new float[square(side)];
        this.runoff = new float[heights.length];
        this.proofs = new Proof[1 + square(side / profile.middle()) + square(side / profile.thalweg())];
        this.keys = new int[proofs.length];
    }

    @Override
    public void evaluate() {
        prove(root, 0, new NativeAdaptivePasses(workerCheckpoint));
    }

    private int index(int x, int z) { return (z - root.z0()) * profile.coarse() + (x - root.x0()); }

    private void prove(Bounds box, int level, NativeAdaptivePasses passes) {
        Proof proof = passes.proveOwned(box, index(box.x0(), box.z0()), profile.coarse(), heights, runoff);
        if (proof == null) throw new Refusal(Reason.UNCERTIFIED_LEAF, "unresolved owned native support at " + box);
        keys[written] = (level << 16) | index(box.x0(), box.z0());
        proofs[written++] = proof;
        if (level == 2 || !proof.raisedBoundary()) return;
        int step = level == 0 ? profile.middle() : profile.thalweg();
        for (int z = box.z0(); z < box.z1(); z += step) {
            for (int x = box.x0(); x < box.x1(); x += step) {
                prove(new Bounds(x, z, x + step, z + step), level + 1, passes);
            }
        }
    }

    @Override
    public Site visit(Bounds box, int level) {
        if (read >= written || keys[read] != ((level << 16) | index(box.x0(), box.z0()))) {
            throw new IllegalStateException("owned native proof order differs from sampling at " + box);
        }
        Proof proof = proofs[read];
        proofs[read++] = null;
        accept.accept(box, proof);
        if (level < 2 && proof.raisedBoundary()) return null;
        return new Site(proof.x(), proof.z(), proof.sample(), Kind.OWNED, Round6Contracts.Terminal.NONE, Round6Contracts.NO_KEY);
    }
}
