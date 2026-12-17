package raccoonman.reterraforged.world.worldgen.hydrology.v2;

import java.util.Arrays;
import java.util.concurrent.CancellationException;
import java.util.function.LongConsumer;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.AdaptiveDrainage.Bounds;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.AdaptiveDrainage.Coverage;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.AdaptiveDrainage.Domain;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.AdaptiveDrainage.GraphAdmission;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.AdaptiveDrainage.Kind;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.AdaptiveDrainage.Profile;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.AdaptiveDrainage.Reason;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.AdaptiveDrainage.Refusal;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.AdaptiveDrainage.Site;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.Round6Contracts.Terminal;

/** Exact coverage of disjoint, world-aligned adaptive sampling supports. */
final class AdaptiveSurfaceSampling {
    // Builder, its short-lived coverage/site records, and the four nested traversal frames.
    private static final long BUILDER_BYTES = 2048;

    private static long terminalLimit(long slots) { return slots - (slots >>> 2); }

    static long terminalPeak(int terminals) {
        long capacity = 16;
        while (terminalLimit(capacity) < terminals) capacity *= 2;
        return BUILDER_BYTES + AdaptiveIntPages.bytes(capacity) + AdaptiveIntPages.bytes(capacity / 2);
    }

    record Hierarchy(Profile profile, Bounds bounds, AdaptiveLeaves leaves, Coverage coverage, int sampledNodes,
                     AdaptiveLeafLocator locator, int terminalCount) {
        Hierarchy(Profile profile, Bounds bounds, AdaptiveLeaves leaves, Coverage coverage, int sampledNodes,
                  AdaptiveLeafLocator locator) {
            this(profile, bounds, leaves, coverage, sampledNodes, locator, 0);
        }

        void releaseLocator() { locator.release(); }
    }

    static long minimumBytes(Bounds bounds, Profile profile, int nodeLimit) {
        int shift = Integer.numberOfTrailingZeros(profile.coarse());
        long width = ((bounds.x1() - 1) >> shift) - (long) (bounds.x0() >> shift) + 1;
        long depth = ((bounds.z1() - 1) >> shift) - (long) (bounds.z0() >> shift) + 1;
        int minimum = (int) Math.min(width * depth, nodeLimit);
        return AdaptiveLeaves.minimumBytes(bounds, nodeLimit, minimum)
            + Math.max(BUILDER_BYTES, AdaptiveLeafLocator.buildBytes(minimum));
    }

    static Hierarchy sample(Domain domain, SolveControl control) {
        try {
            control.check();
            int nodeLimit = domain.nodeLimit();
            int initialLimit = domain.source() instanceof AdaptiveSamplingRows rows ? rows.initialSamplingLimit(nodeLimit) : nodeLimit;
            if (initialLimit <= 0 || initialLimit > nodeLimit) throw new IllegalArgumentException("invalid initial sampling limit");
            GraphAdmission.reserve(domain.graphAdmission(), minimumBytes(domain.bounds(), domain.profile(), initialLimit), 0);
            Builder builder = new Builder(domain, control, initialLimit);
            Coverage expected = builder.coverage(domain.bounds());
            Coverage counted = builder.roots();
            if (!expected.equals(counted)) {
                throw new Refusal(Reason.UNCERTIFIED_COVERAGE, "adaptive roots disagree with domain coverage");
            }
            builder.terminalSlots = null;
            var locator = new AdaptiveLeafLocator(domain.bounds(), builder.leaves, builder.sampledNodes, domain.graphAdmission(), control);
            return new Hierarchy(domain.profile(), domain.bounds(), builder.leaves, counted, builder.sampledNodes,
                locator, builder.terminalCount);
        } catch (ArithmeticException overflow) {
            throw new Refusal(Reason.UNCERTIFIED_COVERAGE, "adaptive coverage exceeds supported area");
        }
    }

    private static final class Builder {
        private final Domain domain;
        private final SolveControl control;
        private final int initialLimit;
        private final int[] steps;
        private final int finestTier;
        private final AdaptiveLeaves leaves;
        private final LongConsumer beforeGrowth;
        private AdaptiveIntPages terminalSlots;
        private int terminalCount;
        private int sampledNodes;
        private long stagingBytes;
        private AdaptiveRootCoverage[] staged;
        private AdaptiveRootCoverage currentRoot;

        Builder(Domain domain, SolveControl control, int initialLimit) {
            this.domain = domain;
            this.control = control;
            this.initialLimit = initialLimit;
            Profile profile = domain.profile();
            steps = new int[]{profile.coarse(), profile.middle(), profile.thalweg(), 1};
            finestTier = steps.length - 2;
            leaves = new AdaptiveLeaves(domain.bounds(), profile, initialLimit, domain.nodeLimit());
            beforeGrowth = this::reserveGrowth;
        }

        private void reserveGrowth(long allocation) {
            long existing = BUILDER_BYTES + leaves.retainedBytes();
            long resident = leaves.payloadBytes();
            if (terminalSlots != null) {
                existing += AdaptiveIntPages.bytes(terminalSlots.length);
                resident += terminalSlots.payloadBytes();
            }
            if (stagingBytes != 0) {
                try {
                    AdaptiveDrainage.AllocationAdmission.optional(domain.graphAdmission(), existing + allocation + stagingBytes, resident);
                    return;
                } catch (CancellationException cancel) {
                    throw cancel;
                } catch (RuntimeException refused) {
                    // An optional batch must not displace a required leaf or terminal page.
                    // Workers have all returned before any owner allocation callback.
                    if (staged != null) Arrays.fill(staged, null);
                    currentRoot = null;
                    stagingBytes = 0;
                }
            }
            GraphAdmission.reserve(domain.graphAdmission(), existing + allocation, resident);
        }

        Coverage coverage(Bounds support) {
            Coverage area = domain.source().coverage(support);
            if (area == null || area.area() != support.area()) {
                throw new Refusal(Reason.UNCERTIFIED_COVERAGE, "uncertified owner or guard area at " + support);
            }
            return area;
        }

        private Coverage roots() {
            Bounds frame = domain.bounds();
            if (!(domain.source() instanceof AdaptiveSamplingRows source) || source.samplingRows().threads() <= 1) {
                return subdivide(frame, 0);
            }
            int step = steps[0];
            long left = frame.x0() & -step, top = frame.z0() & -step;
            long across = Math.ceilDiv(frame.x1() - left, step);
            long total = across * Math.ceilDiv(frame.z1() - top, step);
            long perRoot = Math.addExact(AdaptiveRootCoverage.bytes(domain.profile()), source.ownedRootBytes(domain.profile()));
            int batch = (int) Math.min(Math.min(total, source.samplingRows().threads()), Math.min(16, (24L << 20) / perRoot));
            if (batch < 2) return subdivide(frame, 0);
            stagingBytes = 1024 + batch * perRoot;
            reserveGrowth(0);
            if (stagingBytes == 0) return subdivide(frame, 0);
            Coverage counted = new Coverage(0, 0, 0, 0);
            var roots = staged = new AdaptiveRootCoverage[batch];
            for (long first = 0; first < total; first += batch) {
                AdaptiveBootstrapProgress.advance(control, 10, 30, first, total);
                int count = (int) Math.min(batch, total - first);
                if (stagingBytes != 0) {
                    for (int i = 0; i < count; i++) {
                        Bounds box = rootBox(frame, step, left, top, across, first + i);
                        roots[i] = new AdaptiveRootCoverage(box, domain.profile());
                    }
                    prepare(source, roots, count);
                }
                for (int i = 0; i < count; i++) {
                    currentRoot = roots[i];
                    Bounds box = currentRoot == null ? rootBox(frame, step, left, top, across, first + i) : currentRoot.root;
                    counted = counted.plus(add(box, 0));
                    currentRoot = null;
                    roots[i] = null;
                }
            }
            stagingBytes = 0;
            staged = null;
            return counted;
        }

        private static Bounds rootBox(Bounds frame, int step, long left, long top, long across, long number) {
            long x = left + number % across * step, z = top + number / across * step;
            return new Bounds((int) Math.max(frame.x0(), x), (int) Math.max(frame.z0(), z),
                (int) Math.min(frame.x1(), x + step), (int) Math.min(frame.z1(), z + step));
        }

        private void prepare(AdaptiveSamplingRows source, AdaptiveRootCoverage[] roots, int count) {
            source.samplingRows().forTasks(count, i -> {
                try {
                    roots[i].read(source);
                } catch (Refusal refused) {
                    roots[i] = null;
                }
            });
            // A mixed predecessor could visit every block. Do not fetch terrain for a later root
            // unless the remaining node allowance covers even that ordering of the entire batch.
            int coarse = steps[0], middle = coarse / steps[1], fine = coarse / steps[2];
            int maximumVisits = 1 + middle * middle + fine * fine + coarse * coarse;
            int horizon = sampledNodes < initialLimit ? initialLimit : domain.nodeLimit();
            if ((long) maximumVisits * count > horizon - sampledNodes) return;
            boolean proofs = false;
            for (int i = 0; i < count; i++) {
                var root = roots[i];
                if (root != null && root.allOwned()) {
                    control.check();
                    try {
                        root.prepared = source.stageOwnedRoot(root.root, domain.profile());
                    } catch (Refusal refused) {
                        // Replay this root through the normal source at its position, including node-limit precedence.
                        root.prepared = null;
                    }
                    proofs |= root.prepared != null;
                }
            }
            if (proofs) source.samplingRows().forTasks(count, i -> {
                var root = roots[i];
                if (root != null && root.prepared != null) {
                    try {
                        root.prepared.evaluate();
                    } catch (Refusal refused) {
                        root.prepared = null;
                    }
                }
            });
        }

        Coverage subdivide(Bounds parent, int level) {
            int step = steps[level];
            Coverage counted = new Coverage(0, 0, 0, 0);
            long xAnchor = (long) Math.floorDiv(parent.x0(), step) * step;
            long zAnchor = (long) Math.floorDiv(parent.z0(), step) * step;
            for (long z = zAnchor; z < parent.z1(); z += step) {
                if (level == 0) AdaptiveBootstrapProgress.advance(control, 10, 30, z - zAnchor, parent.z1() - zAnchor);
                for (long x = xAnchor; x < parent.x1(); x += step) {
                    Bounds support = new Bounds((int) Math.max(x, parent.x0()), (int) Math.max(z, parent.z0()),
                        (int) Math.min(x + step, parent.x1()), (int) Math.min(z + step, parent.z1()));
                    counted = counted.plus(add(support, level));
                }
            }
            return counted;
        }

        private Coverage add(Bounds support, int level) {
            if (sampledNodes == domain.nodeLimit()) {
                throw new Refusal(Reason.NODE_LIMIT, "adaptive sampling reached " + domain.nodeLimit() + " nodes");
            }
            if ((sampledNodes & 1023) == 0) control.check();
            sampledNodes++;
            Coverage area = currentRoot == null ? coverage(support) : currentRoot.coverage(support, level);
            if (currentRoot != null && currentRoot.prepared != null) {
                Site site = currentRoot.prepared.visit(support, level);
                if (site == null) {
                    if (level >= finestTier) throw new Refusal(Reason.UNCERTIFIED_LEAF, "unresolved owned root at " + support);
                    checkChildren(support, level, area);
                } else {
                    validateSite(support, area, site);
                    leaves.append(level, support, area, site, beforeGrowth);
                }
                return area;
            }
            int step = steps[level];
            boolean maySplit = level < finestTier;
            long columns = support.area();
            boolean mixed = columns != area.owned() && columns != area.sea()
                && columns != area.foreign() && columns != area.guard();
            if (maySplit && (mixed || domain.source().needsRefinement(support, step, area))) {
                checkChildren(support, level, area);
                return area;
            }

            Site site = domain.source().leafSite(support, area);
            if (site == null && (maySplit || level == finestTier && columns > 1
                    && domain.source().allowsBlockFallback(support, area))) {
                checkChildren(support, level, area);
                return area;
            }
            validateSite(support, area, site);
            leaves.append(level, support, area, site, beforeGrowth);
            return area;
        }

        private void checkChildren(Bounds support, int level, Coverage area) {
            if (!subdivide(support, level + 1).equals(area)) {
                throw new Refusal(Reason.UNCERTIFIED_COVERAGE, "adaptive children changed coverage at " + support);
            }
        }

        private void validateSite(Bounds support, Coverage coverage, Site site) {
            if (site == null || !support.contains(site.x(), site.z()) || coverage.area(site.kind()) == 0
                    || (coverage.owned() > 0 && site.kind() != Kind.OWNED)) {
                throw new Refusal(Reason.UNCERTIFIED_LEAF, "no exact representative for " + support);
            }
            if ((site.kind() == Kind.OWNED || site.terminal() != Terminal.NONE)
                    && !Float.isFinite(site.base().elevation())) {
                throw new Refusal(Reason.MISSING_SURFACE, "missing exact base elevation at " + support);
            }
            if (site.terminal() != Terminal.NONE) {
                registerTerminal(site);
            }
        }

        /** The table holds only one representative leaf ordinal per outlet. Its long label lives in the leaf. */
        private void registerTerminal(Site site) {
            if (terminalSlots == null) growTerminals(16);
            long slot = findTerminal(terminalSlots, site.outletId());
            int prior = terminalSlots.get(slot);
            if (prior != 0) {
                if (leaves.terminal(prior - 1) != site.terminal()) {
                    throw new Refusal(Reason.UNCERTIFIED_TERMINAL, "outlet " + site.outletId() + " has competing terminal classes");
                }
                return;
            }
            if (terminalCount >= terminalLimit(terminalSlots.length)) {
                growTerminals(terminalSlots.length * 2);
                slot = findTerminal(terminalSlots, site.outletId());
            }
            terminalSlots.set(slot, leaves.size() + 1);
            terminalCount++;
        }

        private long findTerminal(AdaptiveIntPages table, long label) {
            long bits = (label ^ (label >>> 33)) * 0xff51afd7ed558ccdL;
            bits = (bits ^ (bits >>> 33)) * 0xc4ceb9fe1a85ec53L;
            long mask = table.length - 1, slot = (bits ^ (bits >>> 33)) & mask;
            int prior;
            while ((prior = table.get(slot)) != 0 && leaves.outletId(prior - 1) != label) {
                slot = (slot + 1) & mask;
            }
            return slot;
        }

        private void growTerminals(long capacity) {
            reserveGrowth(AdaptiveIntPages.bytes(capacity));
            var grown = new AdaptiveIntPages(capacity);
            if (terminalSlots != null) {
                for (long i = 0; i < terminalSlots.length; i++) {
                    if ((i & 4095) == 0) control.check();
                    int entry = terminalSlots.get(i);
                    if (entry != 0) grown.set(findTerminal(grown, leaves.outletId(entry - 1)), entry);
                }
            }
            terminalSlots = grown;
        }
    }
}
