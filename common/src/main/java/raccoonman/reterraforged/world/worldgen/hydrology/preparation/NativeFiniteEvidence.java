package raccoonman.reterraforged.world.worldgen.hydrology.preparation;

import java.util.Arrays;
import java.util.BitSet;
import java.util.LinkedHashMap;
import java.util.function.Predicate;

import org.jetbrains.annotations.Nullable;

import raccoonman.reterraforged.world.worldgen.hydrology.v2.AdaptiveDrainage;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.AdaptiveDrainage.Bounds;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.AdaptiveDrainage.Reason;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.AdaptiveDrainage.Refusal;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.ChangeSet;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.SolveControl;

/**
 * Coordinator-owned RESOLVE predicate for one immutable FULL view. The original
 * ExactProfileAssembly.valleySide walk still checks reader ownership and valley
 * membership and calls this once per request, left before right. No pre-walk,
 * candidate consumption, elevation or light-patch evidence is exposed.
 */
final class NativeFiniteEvidence implements AutoCloseable {
    @FunctionalInterface interface Owned {
        boolean at(int x, int z);
    }

    @FunctionalInterface interface FullRenderer {
        /** A complete normalized core in z,x order, borrowed only during this call. */
        float[] render(int tileX, int tileZ);
    }

    enum State { UNKNOWN, REJECTED, PROVED, RENDERED }

    private static final class Page {
        State state = State.UNKNOWN;
        boolean ownershipCertified, inputEnvelopeCertified, filterArithmeticCertified;
        BitSet checkedCoast;
        BitSet exceptions;

        void rendered(float[] core) {
            BitSet bad = null;
            for (int i = 0; i < core.length; i++) {
                if (Float.isFinite(core[i])) continue;
                if (bad == null) bad = new BitSet(core.length);
                bad.set(i);
            }
            exceptions = bad;
            checkedCoast = null;
            state = State.RENDERED;
        }

        boolean answer(int i, int x, int z) {
            if (exceptions != null && exceptions.get(i)) {
                throw new Refusal(Reason.MISSING_SURFACE, "Nonfinite filtered native terrain at " + x + ", " + z);
            }
            return true;
        }
    }

    private final FiniteProofKey key;
    private final ChangeSet.Lease lease;
    private final FilterFiniteProof proof;
    private final Owned owned;
    private final Predicate<Bounds> admits;
    private final FullRenderer renderer;
    private final SolveControl control;
    private final int side, halo, capacity;
    private final LinkedHashMap<Long, Page> pages = new LinkedHashMap<>(4, 0.75F, true);
    private boolean closed;
    private long lookups, unknown, fallbacks, proved, renderedHits;
    private int firstX, firstZ;

    NativeFiniteEvidence(FiniteProofKey key, ChangeSet.Lease lease, @Nullable FilterFiniteProof proof,
                         Owned owned, Predicate<Bounds> admits, FullRenderer renderer,
                         SolveControl control, int capacity) {
        this.key = key;
        this.lease = lease;
        this.proof = proof;
        this.owned = owned;
        this.admits = admits;
        this.renderer = renderer;
        this.control = control;
        this.capacity = capacity;
        this.side = key.layout().blocks().size();
        this.halo = key.layout().blocks().border();
        check();
    }

    /**
     * E3 supplies the same padded admission as NativePublicationSurvey.certified
     * and a borrowed FULL worker, never HybridPublication.worker. Worker lifetime,
     * page grant and the filter snapshot barrier remain with the survey.
     */
    static NativeFiniteEvidence open(FiniteProofKey key, ChangeSet.Lease lease, FilterFiniteProof proof,
                                     AdaptiveDrainage.Source domain, Predicate<Bounds> admits,
                                     NativePublicationSurvey.Renderer worker, SolveControl control, int capacity) {
        int area = key.layout().blocks().size() * key.layout().blocks().size();
        return new NativeFiniteEvidence(key, lease, proof, (x, z) -> {
            var site = domain.exactSample(x, z);
            return site != null && site.kind() == AdaptiveDrainage.Kind.OWNED;
        }, admits, (tx, tz) -> {
            var page = new NativePublicationSurvey.Page(tx, tz, address(tx, tz), area / Long.SIZE);
            Arrays.fill(page.bits, -1L);
            page.columns = page.count();
            page.values = new float[page.columns];
            worker.generate(page, control::check);
            return page.values;
        }, control, capacity);
    }

    private static long address(int tx, int tz) {
        return ((long) tx << 32) | Integer.toUnsignedLong(tz);
    }

    private void check() {
        if (closed) throw new IllegalStateException("Retired finite evidence");
        key.surface().revision().require(lease.revision());
    }

    /** Rebind at a barrier on a mismatch. Neither positive nor negative evidence transfers. */
    boolean matches(FiniteProofKey current) {
        check();
        return key.equals(current);
    }

    private Page page(long id) {
        Page p = pages.get(id);
        if (p != null) return p;
        if (capacity > 0 && pages.size() >= capacity) pages.pollFirstEntry();
        p = new Page();
        if (capacity > 0) pages.put(id, p);
        return p;
    }

    /** Import only a completed FULL page at the original generation barrier.
     * A sparse page with a failed conjunction cannot locate the bad column. */
    boolean completed(FiniteProofKey source, NativePublicationSurvey.Page full) {
        if (!matches(source) || full.lightBits != null || !full.ready || full.rejected || full.failure != null
                || full.bits.length != side * side / Long.SIZE || capacity <= 0) return false;
        if (full.allFinite) {
            Page p = page(address(full.x, full.z));
            p.state = State.RENDERED;
            p.checkedCoast = p.exceptions = null;
            return true;
        }
        if (full.values == null || full.values.length != side * side) return false;
        for (long word : full.bits) if (word != -1L) return false;
        page(address(full.x, full.z)).rendered(full.values);
        return true;
    }

    boolean finiteHeight(int x, int z) {
        check();
        lookups++;
        if (!owned.at(x, z)) return false;
        control.check();
        if (!NativeAdaptivePlacementBase.unaliased(x, z)) return false;
        int tx = Math.floorDiv(x, side), tz = Math.floorDiv(z, side);
        int left = tx * side, top = tz * side;
        int index = (z - top) * side + x - left;
        long id = address(tx, tz);
        // A changed live snapshot cannot revive a rendered mask either. The
        // admitted FULL callback remains authoritative until the next barrier.
        boolean stale = proof != null && !proof.current();
        if (stale) pages.clear();
        Page p = stale ? new Page() : page(id);
        if (p.state == State.REJECTED) return false;
        if (!p.ownershipCertified || p.state == State.UNKNOWN) {
            Bounds box = new Bounds(left - halo, top - halo, left + side + halo, top + side + halo);
            if (!NativeAdaptivePlacementBase.unaliased(box.x0(), box.z0())
                    || !NativeAdaptivePlacementBase.unaliased(box.x1() - 1, box.z1() - 1)
                    || !admits.test(box)) {
                p.state = State.REJECTED;
                return false;
            }
            p.ownershipCertified = true;
            if (p.state == State.UNKNOWN) {
                unknown++;
                p.filterArithmeticCertified = !stale && proof != null && proof.supports(key);
                if (p.filterArithmeticCertified && proof.inputs(box, control)) {
                    p.inputEnvelopeCertified = true;
                    p.checkedCoast = new BitSet(side * side);
                    p.state = State.PROVED;
                }
            }
        }
        if (p.state == State.RENDERED) {
            renderedHits++;
            return p.answer(index, x, z);
        }
        if (p.state == State.PROVED && p.inputEnvelopeCertified
                && (p.checkedCoast.get(index) || proof.query(x, z))) {
            p.checkedCoast.set(index);
            proved++;
            return true;
        }

        // First unknown in ray order. Publication is atomic with respect to
        // rendering failure/cancellation. Do not throw for an unqueried NaN.
        if (fallbacks++ == 0) {
            firstX = x;
            firstZ = z;
        }
        float[] core = renderer.render(tx, tz);
        control.check();
        check();
        if (core.length != side * side) throw new IllegalStateException("Renderer did not return a complete core");
        p.rendered(core);
        return p.answer(index, x, z);
    }

    record Counts(long requests, long unknownPages, long proved, long fallbacks, long renderedHits,
                  int firstFallbackX, int firstFallbackZ, int retainedPages) {}

    Counts counts() {
        return new Counts(lookups, unknown, proved, fallbacks, renderedHits, firstX, firstZ, pages.size());
    }

    @Override public void close() {
        closed = true;
        pages.clear();
    }
}
