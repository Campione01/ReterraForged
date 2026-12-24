package raccoonman.reterraforged.world.worldgen.hydrology.v2;

/** Per-source reservations on the integration owner's proposal ledger, in cubic blocks. */
final class SourceLedger {
    private SourceLedger() {}

    static final class Allowance {
        private final Round6Contracts.Proposal proposal;
        private final Round6Contracts.Topology flow;
        private final long id;
        private final int source;
        private final double reserved;
        private double spent;
        private boolean settled;

        private Allowance(Round6Contracts.Proposal proposal, Round6Contracts.Topology flow,
                          long id, int source, double reserved) {
            this.proposal = proposal;
            this.flow = flow;
            this.id = id;
            this.source = source;
            this.reserved = reserved;
        }

        static Allowance reserve(Round6Contracts.Proposal proposal, long id, int source, double requested) {
            if (!Double.isFinite(requested) || requested < 0.0 || id < 0) throw new IllegalArgumentException("Invalid sediment offer");
            if (requested == 0.0) return null;
            return reserve(proposal, proposal.entryFlow(), id, source, requested);
        }

        static Allowance reserve(Round6Contracts.Proposal proposal, Round6Contracts.Topology flow,
                                 long id, int source, double requested) {
            if (!Double.isFinite(requested) || requested < 0.0 || id < 0) {
                throw new IllegalArgumentException("Invalid sediment offer");
            }
            if (requested == 0.0 || !proposal.ledger().reserve(id, flow.nodeKey(source), requested)) {
                return null;
            }
            return new Allowance(proposal, flow, id, source, requested);
        }

        double remaining() { return reserved - spent; }
        double spent() { return spent; }

        /** Book only geometry actually placed. Both this debit and its corresponding geometry belong to the proposal. */
        void spend(Round6Contracts.MaterialTransfer kind, int target, double amount) {
            if (settled || !Double.isFinite(amount) || !(amount > 0.0) || amount > remaining()) {
                throw new IllegalStateException("Deposit exceeds remaining allowance");
            }
            proposal.ledger().transfer(kind, flow.nodeKey(source), flow.nodeKey(target), amount);
            proposal.adjustMobile(source, -amount);
            spent += amount;
        }

        /** Return everything that was reserved and not used to the source's still-open flux. */
        double settle() {
            if (settled) throw new IllegalStateException("Duplicate allowance settlement");
            proposal.ledger().settle(id, spent);
            settled = true;
            return remaining();
        }
    }

    /** Largest representable cover under all of the requested volume, cover and ground limits. */
    static float payableCover(float before, float rock, double area, double volume, double ceiling) {
        float top = (float) ceiling;
        if (top > ceiling) top = Math.nextDown(top);
        return fitCover(before, (double) top - rock, area, volume);
    }

    static float fitCover(float before, double coverCeiling, double area, double volume) {
        double limit = Math.min(before + volume / area, coverCeiling);
        if (limit <= before) return before;
        float after = (float) limit;
        if (after > limit) after = Math.nextDown(after);
        // The double height limit can itself round up to an unaffordable float step.
        while (after > before && coverDebit(before, after, area) > volume) after = Math.nextDown(after);
        return after;
    }

    static double coverDebit(float before, float after, double area) {
        return ((double) after - before) * area;
    }
}
