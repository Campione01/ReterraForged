package raccoonman.reterraforged.world.worldgen.hydrology.v2;

import java.util.Collection;
import java.util.Map;

import raccoonman.reterraforged.world.worldgen.hydrology.v2.SpillCases.Terrain;

import static raccoonman.reterraforged.world.worldgen.hydrology.v2.SpillCases.require;

/** Lift retraction of a rise-only stage on the old drainage route. */
final class D226RaiseFixtures {
    private static final RegionalSpill.Grid GRID = new RegionalSpill.Grid(-24, -8, 8, 3, 1);
    private static final int ROW = 4, FIRST = 2, SILL = 17, OUTLET = 22;
    private static final int ROW_OPEN = 8;

    public static void main(String[] args) {
        retainNewPocketFloor();
        retainRealAlternative();
        leaveOldBasin();
        keepOldBasinDepth();
        leaveShallowPocket();
        routeBehindUnchangedPanel();
        outletOnUnreadSeam();
        routeAlongOldValley();
        secondRound();
        waterAboveTheCeiling();
        cheapestRetraction();
        knollInTheOldValley();
        rounds();
        liftedInlet();
        sunken();
    }

    private static void retainNewPocketFloor() {
        var old = surface(8, 8, false);
        var formed = surface(10, 16, false);
        long plug = DrainageJoins.key(GRID.x0() + SILL, GRID.z0() + ROW);
        for (boolean[] changed : new boolean[][]{null, SpillCases.changed(old, formed)}) {
            var plan = SpillCases.caps(old, formed, changed, 4);
            if (!plan.limits().equals(Map.of(plug, 10.0f)) || plan.unresolved() != 0)
                throw new AssertionError("Only the restored support across the actual drainage should retract | " + plan);
        }
        // The reference corridor rises from 8 to 10. Removing the new excess at the
        // single observed obstruction leaves its whole drain at 10, with water at 0.
        var capped = formed.copy();
        capped.dry(capped.at(SILL, ROW), 10);
        require(SpillCases.plan(old, capped, null, 1).heights().isEmpty(), "the capped sill leaves no closure");
        System.out.println("PASS D226 no deep closure after retraction | retained floor=10 sill=10 water=0");
    }

    private static void retainRealAlternative() {
        var plan = SpillCases.caps(surface(8, 8, true), surface(10, 16, true), null, 4);
        if (!plan.limits().isEmpty()) throw new AssertionError("Real alternate outlet should avoid source edits");
        System.out.println("PASS D226 a genuine lower outlet leaves the restored belt");
    }

    private static void leaveOldBasin() {
        var plan = SpillCases.caps(surface(8, 16, false), surface(10, 16, false), null, 4);
        if (!plan.limits().isEmpty()) throw new AssertionError("A pre-existing closed basin should not be regraded");
        System.out.println("PASS D226 pre-existing hollow gets no source edit");
    }

    /** A rim lifted over an old hollow retracts to the old spill level, so the hollow keeps its depth. */
    private static void keepOldBasinDepth() {
        var old = surface(8, 12, false);
        long plug = DrainageJoins.key(GRID.x0() + SILL, GRID.z0() + ROW);
        var plan = SpillCases.caps(old, surface(8, 20, false), null, 4);
        require(plan.limits().equals(Map.of(plug, 12.0f)) && plan.unresolved() == 0,
            "the rim over an old hollow retracts to its old spill level | " + plan);
        require(SpillCases.caps(old, surface(8, 12.5f, false), null, 4).limits().isEmpty(),
            "a rim rise within the closure depth leaves the old hollow alone");
        // Without the retraction the join would raise the whole old hollow by the rise of its rim.
        var fill = SpillCases.plan(old, surface(8, 20, false), null, 1);
        require(fill.deepened() == SILL - FIRST && fill.grown() == SILL - FIRST && fill.fresh() == 0
            && fill.deepest() == 8.0f, "the unretracted old hollow rises with its rim | " + fill.heights().size());
        System.out.println("PASS D227 a rim lifted over an old hollow retracts to the old spill level");
    }

    /** A new hollow no deeper than the limit stays for the join's fill. */
    private static void leaveShallowPocket() {
        var old = surface(8, 8, false);
        var formed = surface(8, 12, false);
        require(SpillCases.caps(old, formed, null, 4).limits().isEmpty(), "a four-block hollow is within the limit");
        long plug = DrainageJoins.key(GRID.x0() + SILL, GRID.z0() + ROW);
        require(SpillCases.caps(old, formed, null, 3.5f).limits().equals(Map.of(plug, 8.0f)),
            "the same hollow retracts under a lower limit");
        System.out.println("PASS D227 hollows within the depth limit are left to the fill");
    }

    /** The lifted rim is in one panel and the hollow it closes lies behind two unchanged panels. */
    private static void routeBehindUnchangedPanel() {
        var grid = new RegionalSpill.Grid(0, 0, 16, 4, 1);
        var old = new Terrain(grid, 35);
        for (int x = 3; x <= 60; x++) old.dry(old.at(x, 5), 8);
        old.wet(old.at(60, 5), 8, 0);
        var formed = old.copy();
        formed.dry(formed.at(55, 5), 20);
        boolean[] changed = SpillCases.changed(old, formed);
        require(!changed[0] && !changed[1] && !changed[2] && changed[3], "only the last panel differs");
        var plan = SpillCases.caps(old, formed, changed, 4);
        require(plan.limits().equals(Map.of(DrainageJoins.key(55, 5), 8.0f)) && plan.unresolved() == 0
            && plan.panels().read() == 4, "the route from the far hollow retracts the one lifted column | " + plan);
        System.out.println("PASS D227 retraction for a hollow behind unchanged panels | panels read=4");
    }

    /**
     * The lifted floor stands above an old ridge that separates the hollow from the water by the short
     * way. The retraction stays in the old valley, which goes around the ridge.
     */
    private static void routeAlongOldValley() {
        var grid = new RegionalSpill.Grid(0, 0, 16, 2, 1);
        var old = new Terrain(grid, 35);
        // The old valley: east to x=6, south to z=12, east to x=12, north to the water at (12,8).
        for (int x = 4; x <= 6; x++) old.dry(old.at(x, 8), 8);
        for (int z = 9; z <= 12; z++) old.dry(old.at(6, z), 8);
        for (int x = 7; x <= 12; x++) old.dry(old.at(x, 12), 8);
        for (int z = 9; z <= 11; z++) old.dry(old.at(12, z), 8);
        old.wet(old.at(12, 8), 8, 0);
        // The short way east has a ridge at x=8.
        old.dry(old.at(7, 8), 8);
        old.dry(old.at(8, 8), 12);
        for (int x = 9; x <= 11; x++) old.dry(old.at(x, 8), 8);
        var formed = old.copy();
        for (int p = 0; p < formed.type.length; p++) {
            if (formed.type[p] == SpillCases.DRY && formed.ground[p] == 8) formed.ground[p] = 22;
        }
        formed.dry(formed.at(8, 8), 27);
        formed.dry(formed.at(6, 12), 30);
        var plan = SpillCases.caps(old, formed, null, 4);
        require(plan.limits().equals(Map.of(DrainageJoins.key(6, 12), 22.0f)) && plan.unresolved() == 0,
            "the lip in the old valley retracts, not the old ridge | " + plan.limits());
        System.out.println("PASS D227 the retraction follows the old valley around an old ridge");
    }

    /**
     * The first round keeps the lifted floor and retracts the sill to it. The retraction takes the floor
     * down with it, so the hollow is closed again. The second round retracts the whole route to the old
     * spill level, which no floor can fall below.
     */
    private static void secondRound() {
        var old = surface(8, 8, false);
        var formed = surface(14, 24, false);
        long sill = DrainageJoins.key(GRID.x0() + SILL, GRID.z0() + ROW);
        try (var pool = new RowParallel(1, null, SolveControl.NONE)) {
            var rounds = new StitchedRaiseCaps.Rounds(GRID, RegionalSpill.Surface.of(old), SpillCases.changed(old, formed),
                4, new RegionalSpill.Workers(pool, null, SolveControl.NONE), null);
            var first = rounds.first(RegionalSpill.Surface.of(formed));
            require(first.limits().equals(Map.of(sill, 14.0f)), "the first round keeps the lifted floor | " + first.limits());
            var lowered = formed.copy();
            lowered.dry(lowered.at(SILL, ROW), 14);
            for (int x = FIRST; x < SILL; x++) lowered.dry(lowered.at(x, ROW), 9);
            var second = rounds.next(RegionalSpill.Surface.of(lowered), SpillCases.changed(formed, lowered));
            require(second.limits().size() == OUTLET - FIRST && second.unresolved() == 0,
                "the second round retracts the whole route | " + second.limits());
            for (float limit : second.limits().values()) require(limit == 8.0f, "the second round uses the old spill level");
            var open = old.copy();
            var third = rounds.next(RegionalSpill.Surface.of(open), SpillCases.changed(lowered, open));
            require(third.limits().isEmpty() && third.retained() == 0, "the retracted route leaves no outlet");
        }
        System.out.println("PASS D227 a second round retracts the route to the old spill level | columns=" + (OUTLET - FIRST));
    }

    /** Water that stands above the ceiling is no way out: the route stays in the old valley under the lifted rim. */
    private static void waterAboveTheCeiling() {
        var grid = new RegionalSpill.Grid(0, 0, 32, 2, 1);
        var old = new Terrain(grid, 90);
        for (int x = 3; x < 40; x++) old.dry(old.at(x, 10), 50 - 0.01f * x);
        old.wet(old.at(40, 10), 39, 40);
        // A pond perched beside the valley, above its old spill level, with a low valley beyond it.
        old.wet(old.at(11, 9), 54, 55);
        for (int z = 3; z < 9; z++) old.dry(old.at(11, z), 45 - 0.1f * (9 - z));
        old.wet(old.at(11, 2), 39, 40);
        var formed = old.copy();
        for (int x = 12; x < 40; x++) formed.dry(formed.at(x, 10), 70);
        var plan = SpillCases.caps(old, formed, null, 4);
        boolean valley = plan.limits().size() == 28 && plan.unresolved() == 0;
        for (long column : plan.limits().keySet()) valley &= (int) (column >> 32) == 10 && (int) column >= 12;
        require(valley, "the route may not leave through water above the ceiling | limits=" + plan.limits().size());
        System.out.println("PASS D238 water above the ceiling is no route step | limits=28");
    }

    /** Two old branches of equal length lead to water. The retraction takes the one under the smaller lift. */
    private static void cheapestRetraction() {
        var grid = new RegionalSpill.Grid(0, 0, 32, 1, 1);
        var old = new Terrain(grid, 40);
        old.dry(old.at(10, 16), 20);
        for (int x = 11; x <= 20; x++) old.dry(old.at(x, 16), 20 - 0.01f * (x - 10));
        for (int x = 9; x >= 1; x--) old.dry(old.at(x, 16), 20 - 0.01f * (10 - x));
        old.wet(old.at(21, 16), 10, 15);
        old.dry(old.at(0, 16), 19.9f);
        old.wet(old.at(0, 15), 10, 15);
        var formed = old.copy();
        for (int x = 11; x <= 20; x++) formed.dry(formed.at(x, 16), 26);
        for (int x = 1; x <= 9; x++) formed.dry(formed.at(x, 16), 50);
        var plan = SpillCases.caps(old, formed, null, 4);
        boolean east = plan.limits().size() == 10 && plan.unresolved() == 0;
        for (long column : plan.limits().keySet()) east &= (int) column > 10;
        require(east, "the retraction takes the branch under the six-block lift | " + plan.limits());
        System.out.println("PASS D238 the route cost counts the lift it retracts | limits=10 on the east branch");
    }

    /** A knoll three quarters of a block above the old spill level is no part of the old valley. */
    private static void knollInTheOldValley() {
        var grid = new RegionalSpill.Grid(0, 0, 16, 2, 1);
        var old = new Terrain(grid, 35);
        for (int x = 4; x <= 6; x++) old.dry(old.at(x, 8), 8);
        for (int z = 9; z <= 12; z++) old.dry(old.at(6, z), 8);
        for (int x = 7; x <= 12; x++) old.dry(old.at(x, 12), 8);
        for (int z = 9; z <= 11; z++) old.dry(old.at(12, z), 8);
        old.wet(old.at(12, 8), 8, 0);
        old.dry(old.at(7, 8), 8);
        old.dry(old.at(8, 8), 8.75f);
        for (int x = 9; x <= 11; x++) old.dry(old.at(x, 8), 8);
        var formed = old.copy();
        for (int q = 0; q < formed.type.length; q++) {
            if (formed.type[q] == SpillCases.DRY && formed.ground[q] < 9) formed.ground[q] = 22;
        }
        formed.dry(formed.at(8, 8), 27);
        formed.dry(formed.at(6, 12), 30);
        var plan = SpillCases.caps(old, formed, null, 4);
        require(plan.limits().equals(Map.of(DrainageJoins.key(6, 12), 22.0f)) && plan.unresolved() == 0,
            "the route may not cross ground above the old spill level | " + plan.limits());
        System.out.println("PASS D238 the old valley ends at the old spill level, with no tolerance");
    }

    /**
     * A chain of pockets. Every retraction takes the floor of the next pocket upstream down with it, so that
     * pocket is closed in the next round: twelve pockets need fourteen measures.
     */
    private static final class Chain implements StitchedRaiseCaps.Lift {
        static final RegionalSpill.Grid GRID = new RegionalSpill.Grid(0, 0, 16, 3, 1);
        static final int POCKETS = 12, ROW = 8;
        /** How many of retract, remove and clear change nothing, in that order. */
        final int dead;
        final Terrain old = new Terrain(GRID, 35);
        Terrain now;
        int spoiled = POCKETS, retractions, whole, removals, clears;

        Chain(int dead) {
            this.dead = dead;
            for (int x = 2; x < 2 + 3 * POCKETS; x++) old.dry(old.at(x, ROW), 8);
            old.wet(old.at(2 + 3 * POCKETS, ROW), 8, 0);
            now = old.copy();
            for (int x = 2; x < 2 + 3 * POCKETS; x++) now.dry(now.at(x, ROW), 14);
            now.dry(now.at(sill(POCKETS), ROW), 24);
        }

        static int sill(int pocket) {
            return 4 + 3 * (pocket - 1);
        }

        @Override
        public RegionalSpill.Surface formed() {
            return RegionalSpill.Surface.of(now);
        }

        @Override
        public boolean[] retract(Map<Long, Float> limits, boolean all) {
            Terrain before = now;
            retractions++;
            if (all) whole++;
            if (dead >= 1) return SpillCases.changed(before, now);
            now = now.copy();
            for (var limit : limits.entrySet()) {
                int q = now.at((int) (long) limit.getKey(), (int) (limit.getKey() >> 32));
                now.dry(q, all ? old.ground[q] : Math.min(now.ground[q], limit.getValue()));
            }
            // The floor beside the retracted supports goes down too, behind a sill that still stands.
            if (spoiled >= 1) {
                now.dry(now.at(sill(spoiled) - 2, ROW), 9);
                now.dry(now.at(sill(spoiled) - 1, ROW), 9);
                spoiled--;
            }
            return SpillCases.changed(before, now);
        }

        @Override
        public boolean[] remove(Collection<Long> columns) {
            Terrain before = now;
            removals++;
            if (dead < 2) now = old.copy();
            return SpillCases.changed(before, now);
        }

        @Override
        public boolean[] clear() {
            Terrain before = now;
            clears++;
            if (dead < 3) now = old.copy();
            return SpillCases.changed(before, now);
        }
    }

    private static StitchedRaiseCaps.Outcome chain(Chain lift, int whole, int bound) {
        try (var pool = new RowParallel(1, null, SolveControl.NONE)) {
            var rounds = new StitchedRaiseCaps.Rounds(Chain.GRID, RegionalSpill.Surface.of(lift.old),
                SpillCases.changed(lift.old, lift.now), 4, new RegionalSpill.Workers(pool, null, SolveControl.NONE), null);
            return rounds.run(lift, whole, bound);
        }
    }

    private static boolean drained(Chain lift) {
        return SpillCases.caps(lift.old, lift.now, null, 4).limits().isEmpty()
            && SpillCases.plan(lift.old, lift.now, null, 1).deepest() <= 4.0f;
    }

    /**
     * The rounds end with a measure that finds no outlet: by themselves, by whole retractions, by taking the
     * lift around what is left, or by taking all of it. Only a lift that ignores even that leaves origins.
     */
    private static void rounds() {
        var free = new Chain(0);
        var outcome = chain(free, 64, 64);
        require(outcome.rounds() == Chain.POCKETS + 2 && outcome.whole() == 0 && free.removals == 0 && free.clears == 0
            && !outcome.cleared() && outcome.left() == 0 && drained(free), "the chain needs one round per pocket | " + outcome);

        // From the eighth measure on the retractions are whole. The chain still ends by itself.
        var whole = new Chain(0);
        outcome = chain(whole, 8, 64);
        require(outcome.rounds() == Chain.POCKETS + 2 && outcome.whole() == Chain.POCKETS + 1 - 7 && whole.whole == outcome.whole()
            && whole.removals == 0 && whole.clears == 0 && outcome.left() == 0 && drained(whole),
            "whole retractions from the eighth measure | " + outcome);

        // At the bound all lift goes, and one more measure confirms it.
        var bounded = new Chain(0);
        outcome = chain(bounded, 8, 10);
        require(outcome.rounds() == 11 && bounded.retractions == 9 && bounded.removals == 0 && bounded.clears == 1
            && outcome.cleared() && outcome.left() == 0 && drained(bounded), "the bound takes all lift | " + outcome);

        // A retraction that changes nothing is followed by the removal around what is left, not by a measure.
        var inert = new Chain(1);
        outcome = chain(inert, 8, 64);
        require(outcome.rounds() == 2 && inert.retractions == 1 && inert.removals == 1 && inert.clears == 0
            && outcome.removedFor() > 0 && !outcome.cleared() && outcome.left() == 0 && drained(inert),
            "a retraction that changes nothing | " + outcome);

        var stubborn = new Chain(2);
        outcome = chain(stubborn, 8, 64);
        require(outcome.rounds() == 2 && stubborn.removals == 1 && stubborn.clears == 1 && outcome.cleared()
            && outcome.left() == 0 && drained(stubborn), "a removal that changes nothing takes all lift | " + outcome);

        // A lift that keeps its ground whatever is asked leaves its origins, and the outcome says so.
        var broken = new Chain(3);
        outcome = chain(broken, 8, 64);
        require(outcome.rounds() == 1 && broken.clears == 1 && outcome.cleared() && outcome.left() > 0 && !drained(broken),
            "origins that survive the clearing are reported | " + outcome);

        // An origin without a route: the water it drained to now stands above its ceiling.
        var grid = new RegionalSpill.Grid(0, 0, 16, 1, 1);
        var old = new Terrain(grid, 35);
        for (int x = 2; x <= 9; x++) old.dry(old.at(x, ROW_OPEN), 8);
        old.wet(old.at(10, ROW_OPEN), 4, 6);
        var risen = old.copy();
        risen.wet(risen.at(10, ROW_OPEN), 4, 20);
        var plan = SpillCases.caps(old, risen, null, 4);
        require(plan.limits().isEmpty() && plan.unresolved() == 8 && plan.open().size() == 8,
            "a hollow closed by risen water has no route | " + plan);
        var removed = new int[1];
        var lift = new StitchedRaiseCaps.Lift() {
            Terrain now = risen;

            @Override
            public RegionalSpill.Surface formed() {
                return RegionalSpill.Surface.of(now);
            }

            @Override
            public boolean[] retract(Map<Long, Float> limits, boolean all) {
                throw new AssertionError("no limit, so nothing to retract");
            }

            @Override
            public boolean[] remove(Collection<Long> columns) {
                removed[0] = columns.size();
                Terrain before = now;
                now = old;
                return SpillCases.changed(before, now);
            }

            @Override
            public boolean[] clear() {
                throw new AssertionError("the removal was enough");
            }
        };
        try (var pool = new RowParallel(1, null, SolveControl.NONE)) {
            outcome = new StitchedRaiseCaps.Rounds(grid, RegionalSpill.Surface.of(old), SpillCases.changed(old, risen), 4,
                new RegionalSpill.Workers(pool, null, SolveControl.NONE), null).run(lift, 8, 64);
        }
        require(outcome.rounds() == 2 && outcome.unresolved() == 8 && outcome.removedFor() == 8 && removed[0] == 8
            && !outcome.cleared() && outcome.left() == 0, "origins without a route lose the lift around them | " + outcome);
        forgotten();
        System.out.println("PASS D238 the outlet rounds end with a confirming measure | free=" + (Chain.POCKETS + 2)
            + " whole=6 of 14, bound=11 cleared, inert=2 removed, stubborn=2 cleared, broken left, unresolved removed,"
            + " unvisited origin kept");
    }

    /**
     * Two hollows in different panels. One has a route and is retracted. The other has none, and nothing
     * changes in its panel, so the renewed measure does not visit it. It must still count as an origin.
     */
    /**
     * A stage that lowers ground: a pit six blocks deep in a valley floor whose way out stands as it stood.
     * Its spill level is the old one, so no rim can be retracted for it and a plain measure does not count it.
     * The rounds of a stage that releases take it as an origin and give up the stage's work on its columns.
     */
    private static void sunken() {
        var grid = new RegionalSpill.Grid(0, 0, 16, 2, 1);
        var old = new Terrain(grid, 35);
        for (int x = 2; x <= 28; x++) old.dry(old.at(x, 8), 10);
        old.wet(old.at(29, 8), 8, 0);
        var dug = old.copy();
        for (int x = 10; x <= 14; x++) dug.dry(dug.at(x, 8), 4);
        var plain = SpillCases.caps(old, dug, null, 4);
        require(plain.limits().isEmpty() && plain.origins().isEmpty() && plain.sunken().isEmpty(),
            "a measure that does not release has no origin in the pit | " + plain);
        var lift = new StitchedRaiseCaps.Lift() {
            Terrain now = dug;
            int released;

            @Override
            public RegionalSpill.Surface formed() {
                return RegionalSpill.Surface.of(now);
            }

            @Override
            public boolean[] retract(Map<Long, Float> limits, boolean all) {
                throw new AssertionError("no rim was lifted, so nothing to retract");
            }

            @Override
            public boolean[] release(Collection<Long> columns) {
                Terrain before = now;
                now = now.copy();
                for (long column : columns) {
                    int q = now.at((int) column, (int) (column >> 32));
                    now.dry(q, old.ground[q]);
                }
                released += columns.size();
                return SpillCases.changed(before, now);
            }

            @Override
            public boolean[] remove(Collection<Long> columns) {
                throw new AssertionError("a pit below the old spill level is released, not its surroundings");
            }

            @Override
            public boolean[] clear() {
                throw new AssertionError("a pit below the old spill level is released, not everything");
            }
        };
        try (var pool = new RowParallel(1, null, SolveControl.NONE)) {
            var rounds = new StitchedRaiseCaps.Rounds(grid, RegionalSpill.Surface.of(old), SpillCases.changed(old, dug), 4,
                new RegionalSpill.Workers(pool, null, SolveControl.NONE), null).releasing();
            var outcome = rounds.run(lift, 8, 64);
            require(outcome.rounds() == 2 && outcome.released() == 5 && lift.released == 5 && outcome.left() == 0
                && !outcome.cleared() && outcome.removedFor() == 0,
                "a pit below the old spill level is released and the next measure confirms | " + outcome);
        }
        System.out.println("PASS D238 a pit below the old spill level is released | columns=5 rounds=2");
    }

    /**
     * A sea inlet behind a lifted rim, lifted dry itself. Its columns stood under water before, so they had
     * no hollow: the measure counts them as open ground that the stage closed. The water they drained to is
     * dry ground now, so they have no route. Behind a rim within the limit they are left to the fill.
     */
    private static void liftedInlet() {
        var grid = new RegionalSpill.Grid(0, 0, 16, 2, 1);
        var old = new Terrain(grid, 35);
        for (int x = 4; x <= 20; x++) old.wet(old.at(x, 8), -1, 0);
        var formed = old.copy();
        for (int x = 4; x <= 9; x++) formed.dry(formed.at(x, 8), 0.5f);
        for (int x = 10; x <= 12; x++) formed.dry(formed.at(x, 8), 9);
        var plan = SpillCases.caps(old, formed, null, 4);
        require(plan.origins().size() == 6 && plan.unresolved() == 6 && plan.open().size() == 6 && plan.limits().isEmpty()
            && plan.sunken().isEmpty(), "old water lifted dry behind a lifted rim is an origin | " + plan);
        var shallow = formed.copy();
        for (int x = 10; x <= 12; x++) shallow.dry(shallow.at(x, 8), 4.5f);
        require(SpillCases.caps(old, shallow, null, 4).origins().isEmpty(), "a rim four blocks above the lifted floor is within the limit");
        System.out.println("PASS D244 old water lifted dry behind a lifted rim counts as open ground | origins=6");
    }

    private static void forgotten() {
        var grid = new RegionalSpill.Grid(0, 0, 16, 3, 1);
        var old = new Terrain(grid, 35);
        for (int x = 2; x <= 10; x++) old.dry(old.at(x, ROW_OPEN), 8);
        old.wet(old.at(11, ROW_OPEN), 8, 0);
        for (int x = 36; x <= 43; x++) old.dry(old.at(x, ROW_OPEN), 8);
        old.wet(old.at(44, ROW_OPEN), 4, 6);
        var formed = old.copy();
        formed.dry(formed.at(10, ROW_OPEN), 20);
        formed.wet(formed.at(44, ROW_OPEN), 4, 20);
        int[] calls = new int[2];
        var lift = new StitchedRaiseCaps.Lift() {
            Terrain now = formed;

            @Override
            public RegionalSpill.Surface formed() {
                return RegionalSpill.Surface.of(now);
            }

            @Override
            public boolean[] retract(Map<Long, Float> limits, boolean all) {
                calls[0]++;
                Terrain before = now;
                now = now.copy();
                for (var limit : limits.entrySet()) {
                    int q = now.at((int) (long) limit.getKey(), (int) (limit.getKey() >> 32));
                    now.dry(q, Math.min(now.ground[q], limit.getValue()));
                }
                return SpillCases.changed(before, now);
            }

            @Override
            public boolean[] remove(Collection<Long> columns) {
                calls[1]++;
                require(columns.size() == 8, "only the hollow without a route is left | " + columns.size());
                Terrain before = now;
                now = old;
                return SpillCases.changed(before, now);
            }

            @Override
            public boolean[] clear() {
                throw new AssertionError("the removal was enough");
            }
        };
        StitchedRaiseCaps.Outcome outcome;
        try (var pool = new RowParallel(1, null, SolveControl.NONE)) {
            outcome = new StitchedRaiseCaps.Rounds(grid, RegionalSpill.Surface.of(old), SpillCases.changed(old, formed), 4,
                new RegionalSpill.Workers(pool, null, SolveControl.NONE), null).run(lift, 8, 64);
        }
        require(outcome.rounds() == 3 && calls[0] == 1 && calls[1] == 1 && outcome.unresolved() == 16
            && outcome.removedFor() == 8 && outcome.left() == 0,
            "an origin in a panel the renewed measure did not visit must be kept | " + outcome);
    }

    /** The receiving water is a panel seam whose far panel is never read. */
    private static void outletOnUnreadSeam() {
        var grid = new RegionalSpill.Grid(0, 0, 16, 2, 1);
        var old = new Terrain(grid, 35);
        for (int z = 0; z < grid.height(); z++) old.wet(old.at(16, z), 5, 6);
        for (int x = 4; x <= 15; x++) old.dry(old.at(x, 8), 10);
        var formed = old.copy();
        formed.dry(formed.at(15, 8), 14);
        var plan = SpillCases.caps(old, formed, SpillCases.changed(old, formed), 0.5f);
        require(plan.panels().read() == 1, "the panel beyond the wet seam must stay unread | " + plan.panels());
        require(plan.limits().equals(Map.of(DrainageJoins.key(15, 8), 10.0f)) && plan.unresolved() == 0,
            "the route ends on the wet seam column | " + plan);
        System.out.println("PASS D227 a route ends on a wet seam whose far panel is unread | panels read=1");
    }

    private static Terrain surface(float grade, float sill, boolean alternate) {
        var t = new Terrain(GRID, 35);
        for (int x = FIRST; x <= OUTLET; x++) {
            int p = t.at(x, ROW);
            t.dry(p, x == SILL ? sill : grade);
            if (x == OUTLET || alternate && x == FIRST) t.wet(p, grade, 0);
        }
        return t;
    }
}
