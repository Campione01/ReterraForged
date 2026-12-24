package raccoonman.reterraforged.world.worldgen.hydrology.v2;

import java.util.Arrays;
import java.util.Map;
import java.util.Random;

import raccoonman.reterraforged.world.worldgen.hydrology.v2.SpillCases.Terrain;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.SpillCases.World;

import static raccoonman.reterraforged.world.worldgen.hydrology.v2.SpillCases.DRY;
import static raccoonman.reterraforged.world.worldgen.hydrology.v2.SpillCases.WET;
import static raccoonman.reterraforged.world.worldgen.hydrology.v2.SpillCases.require;

/** The stitched spill and its fill plan against an independent whole-rectangle flood. */
public final class D223StitchFixtures {
    public static void main(String[] args) {
        corridors();
        halfBlock();
        separated();
        randomGrids();
        randomEnclosures();
        stages();
        renewed();
        reviewCases();
    }

    private static void corridors() {
        var grid = new RegionalSpill.Grid(-1025, 256, 512, 3, 1);
        var old = new Terrain(grid, 30.0f);
        for (int x = 100; x <= 1050; x++) old.dry(old.at(x, 50), 10.0f);
        old.wet(old.at(1050, 50), 10.0f, 0.0f);
        var formed = old.copy();
        formed.dry(formed.at(1039, 50), 11.555555f);
        formed.dry(formed.at(1040, 50), 16.222222f);
        formed.dry(formed.at(1041, 50), 11.555555f);
        float[] before = SpillCases.oracle(old);
        require(before[old.at(1035, 50)] == 10.0f, "R1 real old crest");
        require(SpillCases.oracle(formed)[formed.at(1035, 50)] == 16.222222f, "R1 real shaped crest");
        boolean[] changed = SpillCases.changed(old, formed);
        require(!changed[0] && !changed[1] && changed[2], "R1 only the outlet panel differs");
        var plan = check("R1 950-block corridor", old, formed);
        require(plan.fresh() == 940 && plan.deepened() == 0 && plan.deepest() > 6.22f, "R1 exact fill edit count");
        require(plan.panels().selected() == 1 && plan.panels().read() == 3 && plan.panels().recovered() == 3,
            "R1 the closure behind an unchanged panel border must be read");
        System.out.println("PASS D223 R1 stitched 950-block corridor | edits=940 residual additions=0 panels read=3");

        old = new Terrain(grid, 30.0f);
        for (int x = 100; x <= 1100; x++) old.dry(old.at(x, 50), 10.0f);
        formed = old.copy();
        formed.dry(formed.at(799, 50), 16.222222f);
        before = SpillCases.oracle(old);
        require(before[old.at(790, 50)] == 30 && SpillCases.oracle(formed)[formed.at(790, 50)] == 30,
            "N1 real unchanged crest");
        plan = check("N1 old closed corridor", old, formed);
        require(plan.heights().isEmpty(), "N1 existing closed corridor must stay intact");
        System.out.println("PASS D223 N1 old closed basin | edits=0 true crest=30");
    }

    /** A column exactly half a block below its spill is not closed. */
    private static void halfBlock() {
        var grid = new RegionalSpill.Grid(0, 0, 8, 1, 1);
        var old = new Terrain(grid, 30.0f);
        old.dry(old.at(2, 4), 9.5f);
        old.dry(old.at(3, 4), 9.0f);
        old.wet(old.at(4, 4), 8.0f, 8.0f);
        var formed = old.copy();
        formed.dry(formed.at(3, 4), 10.0f);
        require(check("half block", old, formed).heights().isEmpty(), "a depth of exactly 0.5 is not a closure");
        formed.dry(formed.at(3, 4), Math.nextUp(10.0f));
        var plan = check("above half a block", old, formed);
        require(plan.heights().equals(Map.of(DrainageJoins.key(2, 4), (double) Math.nextUp(10.0f))),
            "one float step above 0.5 is a closure");
        System.out.println("PASS D227 closure depth strictly above 0.5");

        // An old hollow three blocks deep. A rim rise of exactly half a block leaves it alone.
        old = new Terrain(grid, 30.0f);
        old.dry(old.at(2, 4), 5.0f);
        old.dry(old.at(3, 4), 8.0f);
        old.wet(old.at(4, 4), 7.0f, 7.0f);
        formed = old.copy();
        formed.dry(formed.at(3, 4), 8.5f);
        require(check("old hollow at half a block", old, formed).heights().isEmpty(),
            "an old hollow deepened by exactly 0.5 is left");
        formed.dry(formed.at(3, 4), Math.nextUp(8.5f));
        plan = check("old hollow above half a block", old, formed);
        require(plan.deepened() == 1 && plan.grown() == 1
            && plan.heights().equals(Map.of(DrainageJoins.key(2, 4), (double) (Math.nextUp(8.5f) - 3.0f))),
            "one float step above 0.5 raises the old hollow by the rise of its rim");
        System.out.println("PASS D227 an old hollow is raised only when deepened by more than 0.5");
        oldPits();
    }

    /**
     * An old pit keeps its depth when only its rim rises: it is base terrain. An old pit inside a new
     * closure fills to the level with it.
     */
    private static void oldPits() {
        var grid = new RegionalSpill.Grid(0, 0, 16, 1, 1);
        // A pit of nine columns, 3.4 deep below a rim at 20. The ground east of it falls to water.
        var old = new Terrain(grid, 30.0f);
        for (int z = 6; z <= 10; z++) {
            for (int x = 6; x <= 10; x++) old.dry(old.at(x, z), 20.0f);
        }
        for (int z = 7; z <= 9; z++) {
            for (int x = 7; x <= 9; x++) old.dry(old.at(x, z), 16.6f);
        }
        for (int x = 11; x <= 13; x++) old.dry(old.at(x, 8), 19.0f);
        old.wet(old.at(14, 8), 10.0f, 12.0f);
        // The rim rises by 0.55.
        var formed = old.copy();
        for (int z = 6; z <= 10; z++) {
            for (int x = 6; x <= 10; x++) {
                if (x == 6 || x == 10 || z == 6 || z == 10) formed.dry(formed.at(x, z), 20.55f);
            }
        }
        var plan = check("old pit under a raised rim", old, formed);
        float kept = 20.55f - (20.0f - 16.6f);
        require(plan.fresh() == 0 && plan.deepened() == 9 && plan.grown() == 9 && plan.heights().size() == 9
            && plan.heights().get(DrainageJoins.key(8, 8)) == (double) kept && plan.deepest() == kept - 16.6f,
            "an old pit under a raised rim rises by the rise, not to the rim | " + plan.heights());

        // The same pit inside a new closure: a new sill at 24 closes the ground around it.
        formed = old.copy();
        formed.dry(formed.at(13, 8), 24.0f);
        plan = check("old pit inside a new closure", old, formed);
        require(plan.deepened() == 9 && plan.grown() == 0 && plan.fresh() == 16 + 2
            && plan.heights().get(DrainageJoins.key(8, 8)) == 24.0,
            "an old pit inside a new closure fills to the level with it | fresh=" + plan.fresh() + " grown=" + plan.grown());
        System.out.println("PASS D238 an old pit rises by the rise of its rim, and fills to the level inside a new closure");
        margins();
    }

    /**
     * A new closure fills with the columns up to half a block below its level that are connected to it, so
     * the fill ends on ground at its own level and not half a block above its rim. The margin runs on
     * through panel seams. Shallow ground that no new closure touches stays.
     */
    private static void margins() {
        // One panel: a floor lowered to 10 inside a flat at 13.6, behind a sill raised to 14.
        var grid = new RegionalSpill.Grid(0, 0, 16, 1, 1);
        var old = new Terrain(grid, 30.0f);
        for (int z = 5; z <= 9; z++) {
            for (int x = 5; x <= 9; x++) old.dry(old.at(x, z), 13.6f);
        }
        for (int x = 10; x <= 12; x++) old.dry(old.at(x, 7), 13.6f - 0.1f * (x - 9));
        old.wet(old.at(13, 7), 10.0f, 12.0f);
        // A dimple that no closure touches.
        old.dry(old.at(3, 12), 29.7f);
        var formed = old.copy();
        for (int z = 6; z <= 8; z++) {
            for (int x = 6; x <= 8; x++) formed.dry(formed.at(x, z), 10.0f);
        }
        formed.dry(formed.at(10, 7), 14.0f);
        var plan = check("margin in one panel", old, formed);
        require(plan.fresh() == 9 && plan.margin() == 16 && plan.heights().size() == 25
            && plan.heights().get(DrainageJoins.key(5, 5)) == 14.0 && !plan.heights().containsKey(DrainageJoins.key(3, 12)),
            "the flat around the new closure fills to its level | fresh=" + plan.fresh() + " margin=" + plan.margin());

        // Three panels: the new closure lies in the first, its shallow margin runs east through both seams.
        grid = new RegionalSpill.Grid(0, 0, 16, 3, 1);
        old = new Terrain(grid, 30.0f);
        for (int x = 10; x <= 40; x++) old.dry(old.at(x, 7), 13.6f);
        for (int x = 41; x <= 43; x++) old.dry(old.at(x, 7), 13.6f - 0.1f * (x - 40));
        old.wet(old.at(44, 7), 10.0f, 12.0f);
        formed = old.copy();
        for (int x = 10; x <= 13; x++) formed.dry(formed.at(x, 7), 10.0f);
        formed.dry(formed.at(41, 7), 14.0f);
        plan = check("margin through two seams", old, formed);
        require(plan.fresh() == 4 && plan.margin() == 27 && plan.heights().get(DrainageJoins.key(40, 7)) == 14.0,
            "the margin runs on through the seams | fresh=" + plan.fresh() + " margin=" + plan.margin());

        // Without a new closure the same shallow ground stays: the sill rises, the floor is not lowered.
        formed = old.copy();
        formed.dry(formed.at(41, 7), 14.0f);
        plan = check("shallow ground without a new closure", old, formed);
        require(plan.heights().isEmpty(), "shallow ground alone is no fill | " + plan.heights().size());

        // The sill stood at 14 before, so only the first panel reads or drains differently. The margin
        // still runs on into the two panels that no recovery visits by itself.
        old.dry(old.at(41, 7), 14.0f);
        formed = old.copy();
        for (int x = 10; x <= 13; x++) formed.dry(formed.at(x, 7), 10.0f);
        plan = check("margin into panels that read the same", old, formed);
        require(plan.fresh() == 4 && plan.margin() == 27 && plan.panels().recovered() == 1,
            "the margin runs on where nothing differs | fresh=" + plan.fresh() + " margin=" + plan.margin()
                + " recovered=" + plan.panels().recovered());
        System.out.println("PASS D238 a new closure fills with its margin, through panel seams | margin=16, 27 and 27");
        enclosed();
    }

    /**
     * A flat at 13 with a pit one block deep in it, the given columns. The flat drains east over a sill to
     * water, so the pit is an old hollow and the flat is not.
     */
    private static Terrain flat(RegionalSpill.Grid grid, int lo, int hi, int x0, int x1, int z0, int z1) {
        var old = new Terrain(grid, 30.0f);
        for (int z = lo; z <= hi; z++) {
            for (int x = lo; x <= hi; x++) old.dry(old.at(x, z), x >= x0 && x <= x1 && z >= z0 && z <= z1 ? 12.0f : 13.0f);
        }
        old.dry(old.at(hi + 1, (lo + hi) / 2), 12.9f);
        old.wet(old.at(hi + 2, (lo + hi) / 2), 10.0f, 12.0f);
        return old;
    }

    /**
     * The flat lowered to the floor of the pit, behind the sill raised to 13.4. The flat is a new closure
     * 1.4 deep. The pit is as deep, which is 0.4 more than before: it has no rim left, and no rule but the
     * enclosing one fills it.
     */
    private static Terrain lowered(Terrain old, int lo, int hi) {
        var formed = old.copy();
        for (int z = lo; z <= hi; z++) {
            for (int x = lo; x <= hi; x++) formed.dry(formed.at(x, z), 12.0f);
        }
        formed.dry(formed.at(hi + 1, (lo + hi) / 2), 13.4f);
        return formed;
    }

    /**
     * An old hollow that grew by no more than half a block is left as it is. Inside a new closure that
     * leaves a pit in the level fill, with a wall that the fill made. Such a hollow fills to the level, also
     * across panel seams, where a part of it rose by its growth, and where only the margin of a new closure
     * lies around it. It stays where water lies in it, where it reaches the ground around the fill, and
     * where it is deeper than a join fill may be.
     */
    private static void enclosed() {
        var grid = new RegionalSpill.Grid(0, 0, 16, 1, 1);
        var old = flat(grid, 4, 12, 7, 9, 7, 9);
        var plan = check("a rimless old pit inside a new closure", old, lowered(old, 4, 12));
        require(plan.fresh() == 72 && plan.enclosed() == 9 && plan.deepened() == 0 && plan.heights().size() == 81
            && plan.heights().get(DrainageJoins.key(8, 8)) == (double) 13.4f && plan.deepest() == 13.4f - 12.0f,
            "a rimless old pit inside a new closure fills to its level | fresh=" + plan.fresh() + " enclosed="
                + plan.enclosed() + " deepest=" + plan.deepest());

        // The pit at the north edge of the flat: the ground around the flat bounds it there, not the fill.
        old = flat(grid, 4, 12, 7, 9, 4, 6);
        plan = check("an old hollow at the edge of a new closure", old, lowered(old, 4, 12));
        require(plan.fresh() == 72 && plan.enclosed() == 0 && plan.heights().size() == 72
            && !plan.heights().containsKey(DrainageJoins.key(8, 4)),
            "an old hollow that the fill does not enclose stays | fresh=" + plan.fresh() + " enclosed=" + plan.enclosed());

        // The same pit around a pond whose water stands at the level of the flat. The flat is lowered around it.
        old = new Terrain(grid, 30.0f);
        for (int z = 4; z <= 12; z++) {
            for (int x = 4; x <= 12; x++) old.dry(old.at(x, z), x >= 7 && x <= 9 && z >= 7 && z <= 9 ? 12.0f : 13.4f);
        }
        old.wet(old.at(8, 8), 11.0f, 13.4f);
        var formed = old.copy();
        for (int z = 4; z <= 12; z++) {
            for (int x = 4; x <= 12; x++) {
                if (formed.type[formed.at(x, z)] == DRY) formed.dry(formed.at(x, z), 12.0f);
            }
        }
        plan = check("an old hollow around water inside a new closure", old, formed);
        require(plan.fresh() == 72 && plan.enclosed() == 0 && plan.heights().size() == 72
            && !plan.heights().containsKey(DrainageJoins.key(7, 8)),
            "an old hollow with water in it stays | fresh=" + plan.fresh() + " enclosed=" + plan.enclosed());

        // The first pit around a column that stands above the fill: the pit does not lie below the level as a whole.
        old = flat(grid, 4, 12, 7, 9, 7, 9);
        old.dry(old.at(8, 8), 14.0f);
        formed = lowered(old, 4, 12);
        formed.dry(formed.at(8, 8), 14.0f);
        plan = check("an old hollow around higher ground inside a new closure", old, formed);
        require(plan.fresh() == 72 && plan.enclosed() == 0 && plan.heights().size() == 72
            && !plan.heights().containsKey(DrainageJoins.key(7, 8)),
            "an old hollow around higher ground stays | fresh=" + plan.fresh() + " enclosed=" + plan.enclosed());

        // Panels of four columns: a pit of eleven by eleven holds whole panels that no fill touches.
        grid = new RegionalSpill.Grid(0, 0, 4, 6, 6);
        old = flat(grid, 2, 22, 7, 17, 7, 17);
        plan = check("an enclosed old hollow across panel seams", old, lowered(old, 2, 22));
        require(plan.fresh() == 320 && plan.enclosed() == 121 && plan.heights().get(DrainageJoins.key(12, 12)) == (double) 13.4f,
            "an enclosed old hollow fills across panel seams | fresh=" + plan.fresh() + " enclosed=" + plan.enclosed());

        // The same pit up to the north edge of the flat: open in the first row of panels only.
        old = flat(grid, 2, 22, 7, 17, 2, 12);
        plan = check("an old hollow at the edge of a new closure, across panel seams", old, lowered(old, 2, 22));
        require(plan.fresh() == 320 && plan.enclosed() == 0 && plan.heights().size() == 320,
            "a hollow that is open in one panel stays in all | fresh=" + plan.fresh() + " enclosed=" + plan.enclosed());

        // A pit of five by five whose middle the formed surface also lowers by 0.3: the middle deepens by 0.7
        // and would rise by its growth only, the ring around it by 0.4 and would stay.
        grid = new RegionalSpill.Grid(0, 0, 16, 1, 1);
        old = flat(grid, 3, 13, 6, 10, 6, 10);
        formed = lowered(old, 3, 13);
        for (int z = 7; z <= 9; z++) {
            for (int x = 7; x <= 9; x++) formed.dry(formed.at(x, z), 11.7f);
        }
        plan = check("an old hollow whose deeper part rose by its growth, inside a new closure", old, formed);
        require(plan.fresh() == 96 && plan.deepened() == 9 && plan.grown() == 0 && plan.enclosed() == 16
            && plan.heights().size() == 121 && plan.heights().get(DrainageJoins.key(8, 8)) == (double) 13.4f
            && plan.heights().get(DrainageJoins.key(6, 6)) == (double) 13.4f,
            "the whole old hollow fills to the level | fresh=" + plan.fresh() + " deepened=" + plan.deepened()
                + " grown=" + plan.grown() + " enclosed=" + plan.enclosed());

        // Without the new closure the same hollow keeps its shape: only its sill rises, the middle rises by
        // its growth and the ring stays.
        formed = old.copy();
        formed.dry(formed.at(14, 8), 13.4f);
        for (int z = 7; z <= 9; z++) {
            for (int x = 7; x <= 9; x++) formed.dry(formed.at(x, z), 11.7f);
        }
        plan = check("the same hollow without a new closure", old, formed);
        require(plan.fresh() == 0 && plan.deepened() == 9 && plan.grown() == 9 && plan.enclosed() == 0
            && plan.heights().size() == 9 && plan.heights().get(DrainageJoins.key(8, 8)) == (double) (13.4f - 1.0f),
            "without a new closure nothing is enclosed | deepened=" + plan.deepened() + " grown=" + plan.grown()
                + " enclosed=" + plan.enclosed() + " " + plan.heights().get(DrainageJoins.key(8, 8)));

        // The flat stays at 13 behind the higher sill, and only its west column is lowered into a new closure.
        // The rest of the flat is the margin of that closure, 0.4 deep, and nothing but margin lies around the pit.
        old = flat(grid, 4, 12, 7, 9, 7, 9);
        formed = old.copy();
        formed.dry(formed.at(13, 8), 13.4f);
        for (int z = 4; z <= 12; z++) formed.dry(formed.at(4, z), 12.6f);
        plan = check("an old hollow inside the margin of a new closure", old, formed);
        require(plan.fresh() == 9 && plan.margin() == 63 && plan.enclosed() == 9 && plan.heights().size() == 81
            && plan.heights().get(DrainageJoins.key(8, 8)) == (double) 13.4f,
            "an old hollow that only a margin surrounds fills to the level | fresh=" + plan.fresh() + " margin="
                + plan.margin() + " enclosed=" + plan.enclosed());

        // The first pit, five blocks deep before and 5.4 now: no new closure can be that deep, and no fill shall be.
        old = flat(grid, 4, 12, 7, 9, 7, 9);
        for (int z = 7; z <= 9; z++) {
            for (int x = 7; x <= 9; x++) old.dry(old.at(x, z), 8.0f);
        }
        formed = lowered(old, 4, 12);
        for (int z = 7; z <= 9; z++) {
            for (int x = 7; x <= 9; x++) formed.dry(formed.at(x, z), 8.0f);
        }
        plan = check("an enclosed old hollow deeper than a join fill may be", old, formed);
        require(plan.fresh() == 72 && plan.enclosed() == 0 && plan.heights().size() == 72
            && !plan.heights().containsKey(DrainageJoins.key(8, 8)) && plan.deepest() == 13.4f - 12.0f,
            "an enclosed old hollow deeper than four blocks stays | fresh=" + plan.fresh() + " enclosed="
                + plan.enclosed() + " deepest=" + plan.deepest());

        // The deepest column is across the x=12 seam, in a panel with no direct neighbour filled to level.
        grid = new RegionalSpill.Grid(0, 0, 4, 6, 6);
        old = flat(grid, 2, 22, 7, 17, 7, 17);
        formed = lowered(old, 2, 22);
        int x = 13, z = 10;
        old.dry(old.at(x, z), 13.4f - 4f);
        formed.dry(formed.at(x, z), 13.4f - 4f);
        plan = check("an enclosed old hollow exactly four blocks deep across a seam", old, formed);
        require(plan.enclosed() == 121 && plan.deepest() == 4f
            && plan.heights().get(DrainageJoins.key(x, z)) == (double) 13.4f,
            "the four-block hollow fills to the level");
        int atLimit = plan.enclosed();

        old.dry(old.at(x, z), 13.4f - 4.125f);
        formed.dry(formed.at(x, z), 13.4f - 4.125f);
        plan = check("an enclosed old hollow 4.125 blocks deep across a seam", old, formed);
        require(plan.enclosed() == 0 && plan.fresh() == 320
            && !plan.heights().containsKey(DrainageJoins.key(x, z))
            && !plan.heights().containsKey(DrainageJoins.key(8, z)),
            "one over-depth column keeps the hollow open in every panel");
        System.out.printf("PASS D260 the enclosure depth bound across a panel seam | at 4.000=%d at 4.125=%d%n",
            atLimit, plan.enclosed());
        System.out.println("PASS D257 an old hollow that the fills enclose rises to their level | enclosed=9, 121, 16 and 9");
    }

    /** Two dry regions with a wet panel seam between them. A change in one leaves the other unread. */
    private static void separated() {
        var grid = new RegionalSpill.Grid(0, 0, 16, 3, 1);
        var old = new Terrain(grid, 20.0f);
        for (int z = 0; z < grid.height(); z++) old.wet(old.at(16, z), 5.0f, 6.0f);
        for (int x = 20; x <= 44; x++) old.dry(old.at(x, 8), 10.0f);
        old.wet(old.at(44, 8), 10.0f, 0.0f);
        var formed = old.copy();
        formed.dry(formed.at(40, 8), 14.0f);
        var plan = check("separated regions", old, formed);
        require(plan.fresh() == 20 && plan.panels().selected() == 1 && plan.panels().read() == 2,
            "the region beyond the wet seam must stay unread | " + plan.panels() + " fills=" + plan.fresh());
        System.out.println("PASS D227 a wet panel seam bounds the read set | panels read=2 of 3");
    }

    private static Terrain randomTerrain(Random random, RegionalSpill.Grid grid, boolean slope, boolean moat) {
        var old = new Terrain(grid, 0.0f);
        for (int p = 0; p < old.ground.length; p++) {
            old.ground[p] = slope ? (p % grid.width() + 2 * (p / grid.width())) / 3 + random.nextInt(2)
                : random.nextInt(13) - 6;
            int seed = random.nextInt(slope ? 60 : 16);
            if (seed == 1) old.wet(p, old.ground[p], old.ground[p] + random.nextInt(3) - 1);
            else if (seed == 2) old.missing(p);
        }
        if (!moat) return old;
        // Whole panel seams of water or missing columns divide the dry ground.
        for (int k = 1; k < grid.tilesX(); k++) {
            if (random.nextInt(2) != 0) continue;
            boolean missing = random.nextBoolean();
            for (int z = 0; z < grid.height(); z++) {
                int p = old.at(k * grid.stride(), z);
                if (missing) old.missing(p);
                else old.wet(p, -9.0f, random.nextInt(5) - 2);
            }
        }
        for (int k = 1; k < grid.tilesZ(); k++) {
            if (random.nextInt(2) != 0) continue;
            for (int x = 0; x < grid.width(); x++) old.wet(old.at(x, k * grid.stride()), -9.0f, random.nextInt(5) - 2);
        }
        return old;
    }

    /** Changes within the first columns and rows only when the reach is below the grid size. */
    private static Terrain reshape(Random random, Terrain from, int reach) {
        var formed = from.copy();
        int width = from.grid.width();
        for (int p = 0; p < formed.ground.length; p++) {
            if (p % width >= reach || p / width >= reach) continue;
            int change = random.nextInt(40);
            if (formed.type[p] == DRY && change < 6) formed.ground[p] += 1 + random.nextInt(3);
            else if (formed.type[p] == DRY && change == 6) formed.ground[p] -= 1 + random.nextInt(3);
            else if (formed.type[p] == DRY && change == 7) formed.wet(p, formed.ground[p], random.nextInt(13) - 6);
            else if (formed.type[p] == WET && change == 8) formed.dry(p, formed.ground[p]);
            else if (formed.type[p] == WET && change == 9) formed.water[p] += 1;
        }
        return formed;
    }

    private static void randomGrids() {
        var random = new Random(257L);
        int fills = 0, deepened = 0, restricted = 0;
        for (int test = 0; test < 120; test++) {
            int stride = 2 + random.nextInt(9);
            var grid = new RegionalSpill.Grid(-100, -999, stride, 1 + random.nextInt(4), 1 + random.nextInt(4));
            // Every other pair of cases is a noisy slope, which mostly drains before it is formed.
            var old = randomTerrain(random, grid, (test & 2) != 0, test % 3 == 0);
            // Half of the cases change only one corner of the grid.
            var formed = reshape(random, old, (test & 1) == 1 ? Math.max(2, grid.width() / 3) : Integer.MAX_VALUE);
            var plan = check("random grid " + test, old, formed);
            fills += plan.fresh();
            deepened += plan.deepened();
            if (plan.panels().read() < grid.panels()) restricted++;
        }
        require(fills > 300 && deepened > 50 && restricted > 10, "random grids lost their coverage | fills=" + fills
            + " deepened=" + deepened + " restricted=" + restricted);
        System.out.println("PASS D223 exact regional spill against 120 unwindowed random grids | fills=" + fills
            + " deepened hollows=" + deepened + " grids with unread panels=" + restricted);
    }

    /**
     * The random grids above hold no old hollow inside a fill. These do: a flat with old pits, islands and
     * ponds scattered over it is lowered to the floor of the pits behind a raised sill, on panels of three to
     * eight columns. Some pits the fill encloses, some reach an island, a pond or the ground around the
     * flat, and some deepen and would rise by their growth only.
     */
    private static void randomEnclosures() {
        var random = new Random(2570L);
        int enclosed = 0, left = 0, relevelled = 0, cases = 0;
        for (int test = 0; test < 60; test++) {
            int stride = 3 + random.nextInt(6), tiles = 2 + random.nextInt(4);
            var grid = new RegionalSpill.Grid(-40 + random.nextInt(9), 17 * test, stride, tiles, tiles);
            int lo = 2, hi = grid.width() - 4, mid = (lo + hi) / 2;
            var old = new Terrain(grid, 30.0f);
            for (int z = lo; z <= hi; z++) {
                for (int x = lo; x <= hi; x++) {
                    int roll = random.nextInt(100), p = old.at(x, z);
                    if (roll < 3) old.wet(p, 11.0f, 13.4f);
                    else old.dry(p, roll < 8 ? 14.0f : roll < 38 ? 12.0f : 13.0f);
                }
            }
            old.dry(old.at(hi + 1, mid), 12.9f);
            old.wet(old.at(hi + 2, mid), 10.0f, 12.0f);
            var formed = old.copy();
            for (int z = lo; z <= hi; z++) {
                for (int x = lo; x <= hi; x++) {
                    int p = formed.at(x, z);
                    if (formed.type[p] != DRY) continue;
                    if (formed.ground[p] == 13.0f) formed.dry(p, 12.0f);
                    else if (formed.ground[p] == 12.0f && random.nextInt(8) == 0) formed.dry(p, 11.7f);
                }
            }
            formed.dry(formed.at(hi + 1, mid), 13.4f);
            var plan = check("random flat " + test, old, formed);
            enclosed += plan.enclosed();
            relevelled += plan.deepened() - plan.grown();
            if (plan.enclosed() != 0) cases++;
            // Old pits that the plan leaves: they reach an island, a pond or the ground around the flat.
            for (int z = lo; z <= hi; z++) {
                for (int x = lo; x <= hi; x++) {
                    int p = formed.at(x, z);
                    if (formed.type[p] == DRY && formed.ground[p] == 12.0f && old.ground[p] == 12.0f
                        && !plan.heights().containsKey(DrainageJoins.key(grid.x0() + x, grid.z0() + z))) left++;
                }
            }
        }
        require(enclosed > 1000 && cases > 40 && left > 300 && relevelled > 50, "random flats lost their coverage | enclosed="
            + enclosed + " in " + cases + " cases, left=" + left + " relevelled=" + relevelled);
        System.out.println("PASS D257 enclosed old hollows against the whole-grid oracle on 60 random flats | enclosed="
            + enclosed + " in " + cases + " cases, old pits left=" + left + " deepened pits at the level=" + relevelled);
    }

    /**
     * Three stages hand their plates on, as the belt, terrace and join stages do. Every staged result
     * equals the result without kept plates.
     */
    private static void stages() {
        var random = new Random(4099L);
        int reused = 0;
        for (int test = 0; test < 60; test++) {
            int stride = 2 + random.nextInt(9);
            var grid = new RegionalSpill.Grid(40, -70, stride, 1 + random.nextInt(4), 1 + random.nextInt(4));
            int corner = Math.max(2, grid.width() / 3);
            var under = randomTerrain(random, grid, (test & 2) != 0, test % 3 == 0);
            var raised = reshape(random, under, (test & 1) == 1 ? corner : Integer.MAX_VALUE);
            var plain = reshape(random, under, corner);
            var treads = reshape(random, plain, corner);
            var reference = reshape(random, treads, (test & 4) != 0 ? corner : Integer.MAX_VALUE);
            var cache = new RegionalSpill.Cache();
            String name = "staged grid " + test;

            var first = SpillCases.caps(under, raised, SpillCases.changed(under, raised), 0.5f, cache, true);
            require(first.limits().equals(SpillCases.caps(under, raised, null, 0.5f).limits()), name + ": first stage");

            cache.stale(grid, SpillCases.changed(under, treads));
            var second = SpillCases.caps(plain, treads, SpillCases.changed(plain, treads), 0.5f, cache, false);
            require(second.limits().equals(SpillCases.caps(plain, treads, null, 0.5f).limits()), name + ": second stage");

            var formed = reshape(random, treads, 2);
            cache.stale(grid, SpillCases.changed(treads, formed));
            boolean[] changed = SpillCases.changed(reference, formed);
            var third = SpillCases.plan(reference, formed, changed, 2, cache);
            var alone = SpillCases.plan(reference, formed, changed, 2, null);
            require(third.heights().equals(alone.heights()) && third.deepened() == alone.deepened(), name + ": third stage");
            require(third.panels().built() <= alone.panels().built(), name + ": kept plates are not rebuilt");
            if (third.panels().built() < alone.panels().built()) reused++;
        }
        require(reused > 20, "staged grids lost their coverage | reused=" + reused);
        System.out.println("PASS D227 plates kept across three stages | grids with reused plates=" + reused + " of 60");
    }

    /**
     * A formed surface lowered on a few panels is measured again from the plates of the first measure.
     * Its levels equal the oracle. A panel it does not recover reads exactly as in the first measure.
     */
    private static void renewed() {
        var random = new Random(8191L);
        int renewals = 0, skipped = 0;
        for (int test = 0; test < 80; test++) {
            int stride = 2 + random.nextInt(9);
            var grid = new RegionalSpill.Grid(-7, 300, stride, 1 + random.nextInt(4), 1 + random.nextInt(4));
            var old = randomTerrain(random, grid, (test & 2) != 0, test % 3 == 0);
            var formed = old.copy();
            for (int p = 0; p < formed.ground.length; p++) {
                if (formed.type[p] == DRY && random.nextInt(4) == 0) formed.ground[p] += 1 + random.nextInt(4);
            }
            var lowered = formed.copy();
            int reach = Math.max(2, grid.width() / 3), width = grid.width();
            for (int p = 0; p < lowered.ground.length; p++) {
                if (p % width >= reach || p / width >= reach) continue;
                // Back toward the earlier ground, as a retraction does.
                if (lowered.ground[p] > old.ground[p] && random.nextInt(2) == 0)
                    lowered.ground[p] = old.ground[p] + random.nextInt((int) (lowered.ground[p] - old.ground[p]));
            }
            String name = "renewed grid " + test;
            boolean[] changed = SpillCases.changed(old, formed), stale = SpillCases.changed(formed, lowered);
            float[] before = SpillCases.oracle(old), after = SpillCases.oracle(lowered);
            try (var pool = new RowParallel(2, null, SolveControl.NONE)) {
                var first = SpillCases.spill(old, formed, changed, pool);
                var again = first.again(RegionalSpill.Surface.of(lowered), stale);
                require(again != null, name + ": lowering dry ground keeps the read set");
                var fresh = SpillCases.spill(old, lowered, changed, pool);
                var a = first.panel();
                var b = again.panel();
                int e = grid.edge();
                for (int tz = 0; tz < grid.tilesZ(); tz++) {
                    for (int tx = 0; tx < grid.tilesX(); tx++) {
                        require(again.covers(tx, tz) == fresh.covers(tx, tz), name + ": read set");
                        if (!again.covers(tx, tz)) continue;
                        again.load(tx, tz, b);
                        for (int p = 0; p < e * e; p++) {
                            int x = tx * grid.stride() + p % e, z = tz * grid.stride() + p / e;
                            compare(name, x, z, b.oldLevel[p], before[old.at(x, z)]);
                            compare(name, x, z, b.level[p], after[lowered.at(x, z)]);
                        }
                        if (again.recovers(tx, tz)) continue;
                        if (!fresh.recovers(tx, tz)) continue;
                        skipped++;
                        first.load(tx, tz, a);
                        for (int p = 0; p < e * e; p++) {
                            require(a.type[p] == b.type[p] && a.level[p] == b.level[p]
                                && (a.type[p] != DRY || a.ground[p] == b.ground[p]),
                                name + ": a panel left out of the recovery reads differently");
                        }
                    }
                }
                renewals++;
            }
        }
        require(renewals == 80 && skipped > 20, "renewed grids lost their coverage | skipped=" + skipped);
        System.out.println("PASS D227 renewed measure against the oracle | grids=" + renewals
            + " unchanged panels left out of the recovery=" + skipped);
    }

    /**
     * Levels on every read panel, the fill plan and the joined surface against the oracle. The plan
     * from the exact changed panels equals the plan from every panel and from four workers.
     */
    private static StitchedFillPlan.Plan check(String name, Terrain old, Terrain formed) {
        float[] before = SpillCases.oracle(old), after = SpillCases.oracle(formed);
        boolean[] changed = SpillCases.changed(old, formed);
        levels(name, old, before, formed, after, null);
        levels(name, old, before, formed, after, changed);
        int[] deepened = new int[1], margins = new int[1], enclosed = new int[1];
        var expected = SpillCases.expected(old, before, formed, after, deepened, margins, enclosed);
        var plan = SpillCases.plan(old, formed, changed, 1);
        require(plan.heights().equals(expected), name + ": fill plan differs from the whole-grid oracle | plan="
            + plan.heights().size() + " oracle=" + expected.size());
        require(plan.deepened() == deepened[0], name + ": deepened old hollows");
        require(plan.margin() == margins[0], name + ": margins of new closures | " + plan.margin() + " oracle=" + margins[0]);
        require(plan.enclosed() == enclosed[0], name + ": columns of old hollows that the fills enclose | " + plan.enclosed()
            + " oracle=" + enclosed[0]);
        // The plan equals the oracle, so it stands for it from here on and the oracle's map can go: the
        // largest case has 660 000 fills, and four such maps do not fit the heap the mod gives a fixture.
        expected = null;
        var reference = plan.heights();
        require(SpillCases.plan(old, formed, null, 1).heights().equals(reference), name + ": plan from every panel");
        require(SpillCases.plan(old, formed, changed, 4).heights().equals(reference), name + ": plan from four workers");
        boolean[] wider = changed.clone();
        for (int p = 0; p < wider.length; p += 2) wider[p] = true;
        require(SpillCases.plan(old, formed, wider, 3).heights().equals(reference), name + ": plan from a wider selection");
        int[] residual = SpillCases.residual(old, before, formed.with(plan.heights()));
        require(residual[0] == 0, name + ": globally new closure after the fill | " + residual[0]);
        require(residual[1] == 0, name + ": old hollow deepened after the fill | " + residual[1]);
        return plan;
    }

    private static void levels(String name, Terrain old, float[] before, Terrain formed, float[] after, boolean[] changed) {
        var grid = old.grid;
        try (var pool = new RowParallel(1, null, SolveControl.NONE)) {
            var spill = SpillCases.spill(old, formed, changed, pool);
            var panel = spill.panel();
            int e = grid.edge();
            for (int tz = 0; tz < grid.tilesZ(); tz++) {
                for (int tx = 0; tx < grid.tilesX(); tx++) {
                    if (!spill.covers(tx, tz)) {
                        require(changed != null, name + ": every panel must be read");
                        continue;
                    }
                    spill.load(tx, tz, panel);
                    for (int p = 0; p < e * e; p++) {
                        int x = tx * grid.stride() + p % e, z = tz * grid.stride() + p / e;
                        compare(name, x, z, panel.oldLevel[p], before[old.at(x, z)]);
                        compare(name, x, z, panel.level[p], after[formed.at(x, z)]);
                    }
                }
            }
        }
    }

    private static void compare(String name, int x, int z, float level, float reference) {
        if (level != reference) {
            throw new AssertionError(name + ": Regional crest at (" + x + "," + z + ") is " + level
                + "; independent whole-grid crest is " + reference);
        }
    }

    private static World corridor(int row, int lo, int hi, int sill, int sea, boolean raised) {
        return (x, z, cell) -> {
            cell[0] = 30.0f;
            if (z != row || x < lo || x > hi) return DRY;
            if (x == sea) {
                cell[0] = -1.0f;
                cell[1] = 0.0f;
                return WET;
            }
            cell[0] = raised && x == sill ? (float) 16.2222222 : 10.0f;
            return DRY;
        };
    }

    /** Two pools that touch only at one panel corner, with a staircase escape through it. */
    private static World corner(boolean raised) {
        var channel = new boolean[1000 * 1000];
        for (int x = 300, z = 300; x != 700 || z != 700; ) {
            channel[z * 1000 + x] = true;
            if (x <= z) x++;
            else z++;
        }
        return (x, z, cell) -> {
            cell[0] = 30.0f;
            if (x >= 480 && x <= 512 && z >= 480 && z <= 512 || x >= 512 && x <= 560 && z >= 512 && z <= 560) {
                cell[0] = 10.0f;
            } else if (channel[z * 1000 + x]) {
                if (x + z < 962) cell[0] = raised && x == 400 && z == 400 ? 14.0f : 10.0f;
            } else if (x == 299 && z == 300) {
                cell[0] = -1.0f;
                cell[1] = 0.0f;
                return WET;
            } else if (z == 530 && x >= 561 && x <= 900) {
                if (x == 900) {
                    cell[0] = -1.0f;
                    cell[1] = 0.0f;
                    return WET;
                }
                cell[0] = x == 600 ? 20.0f : 10.0f;
            }
            return DRY;
        };
    }

    /** An old pit in a basin that closes, a ring inside an old closed basin, and a ring inside a basin that closes. */
    private static World nested(boolean raised) {
        return (x, z, cell) -> {
            cell[0] = 30.0f;
            if (x >= 100 && x <= 300 && z >= 100 && z <= 300) {
                cell[0] = x >= 190 && x <= 210 && z >= 190 && z <= 210 ? 7.0f : 10.0f;
            } else if (z == 200 && x >= 301 && x <= 400) {
                if (x == 400) return sea(cell);
                cell[0] = raised && x == 350 ? (float) 16.2222222 : 10.0f;
            } else if (x >= 600 && x <= 800 && z >= 100 && z <= 300) {
                boolean ring = (x == 650 || x == 750) && z >= 150 && z <= 250 || (z == 150 || z == 250) && x >= 650 && x <= 750;
                cell[0] = raised && ring ? 12.0f : 10.0f;
            } else if (x >= 100 && x <= 300 && z >= 600 && z <= 800) {
                boolean ring = (x == 150 || x == 250) && z >= 650 && z <= 750 || (z == 650 || z == 750) && x >= 150 && x <= 250;
                cell[0] = raised && ring ? 13.0f : 10.0f;
            } else if (x == 200 && z >= 801 && z <= 900) {
                if (z == 900) return sea(cell);
                cell[0] = raised && z == 850 ? (float) 16.2222222 : 10.0f;
            }
            return DRY;
        };
    }

    /** Level flats: two equal saddles on different seams, a bench at the spill and columns at exactly 0.5. */
    private static World ties(boolean raised) {
        return (x, z, cell) -> {
            cell[0] = 30.0f;
            if (x >= 400 && x <= 620 && z >= 400 && z <= 620) {
                if (x == 450 && z == 450) cell[0] = 15.5f;
                else if (x == 451 && z == 450) cell[0] = Math.nextDown(15.5f);
                else cell[0] = x >= 560 && x <= 600 && z >= 560 && z <= 600 ? 16.0f : 10.0f;
            } else if (z == 512 && x >= 621 && x <= 900) {
                if (x == 900) return sea(cell);
                cell[0] = raised && x == 700 ? 16.0f : 10.0f;
            } else if (x == 512 && z >= 621 && z <= 900) {
                if (z == 900) return sea(cell);
                cell[0] = raised && z == 700 ? 16.0f : 10.0f;
            }
            return DRY;
        };
    }

    /** A basin across three by two panels whose raised outlet leaves a lower saddle to other water. */
    private static World wide(boolean raised) {
        return (x, z, cell) -> {
            cell[0] = 30.0f;
            if (x >= 100 && x <= 1200 && z >= 200 && z <= 800) {
                cell[0] = (float) (10.0 + 0.001 * ((x * 7 + z * 13) % 5));
            } else if (z == 500 && x >= 1201 && x <= 1400) {
                if (x == 1400) return sea(cell);
                cell[0] = raised && x == 1300 ? 18.0f : 10.0f;
            } else if (x == 640 && z >= 100 && z <= 199) {
                if (z == 100) {
                    cell[0] = 5.0f;
                    cell[1] = 6.0f;
                    return WET;
                }
                cell[0] = z == 150 ? 17.5f : 10.0f;
            }
            return DRY;
        };
    }

    private static byte sea(float[] cell) {
        cell[0] = -1.0f;
        cell[1] = 0.0f;
        return WET;
    }

    private static void reviewCases() {
        review("A corridor 200..516 behind sill 517", corridor(50, 200, 526, 517, 526, false),
            corridor(50, 200, 526, 517, 526, true), 1000, 128, new int[][]{{0, 0}, {256, 0}, {-93, -611}}, 317, 0);
        review("B corridor 100..1039 behind sill 1040", corridor(50, 100, 1050, 1040, 1050, false),
            corridor(50, 100, 1050, 1040, 1050, true), 1200, 128, new int[][]{{0, 0}, {300, 0}}, 940, 0);
        review("C old closed corridor with belt sill 799", corridor(50, 100, 1100, 799, -1, false),
            corridor(50, 100, 1100, 799, -1, true), 1200, 128, new int[][]{{0, 0}, {256, 0}}, 0, 0);
        review("D corner pools with a staircase escape", corner(false), corner(true), 1000, 1000,
            new int[][]{{0, 0}, {128, 64}}, 3687, 0);
        review("E nested old pit, old basin and ring", nested(false), nested(true), 1000, 1000,
            new int[][]{{0, 0}, {200, 300}}, 80459, 441);
        review("F level flats and ties over a corner", ties(false), ties(true), 1000, 1000,
            new int[][]{{0, 0}, {-1, -1}}, 47317, 0);
        review("G basin across three by two panels", wide(false), wide(true), 1450, 900,
            new int[][]{{0, 0}, {333, 77}}, 661849, 0);
    }

    private static void review(String name, World before, World after, int width, int height, int[][] origins,
                               int fresh, int deepened) {
        // The plan of the first origin as sorted columns with their heights: two arrays, not a second map.
        long[] columns = null;
        double[] heights = null;
        float deepest = 0;
        for (int[] origin : origins) {
            var old = Terrain.of(before, width, height, origin[0], origin[1], 512);
            var formed = Terrain.of(after, width, height, origin[0], origin[1], 512);
            var plan = check(name, old, formed);
            require(plan.fresh() == fresh && plan.deepened() == deepened,
                name + ": expected " + fresh + " new and " + deepened + " deepened fills, got " + plan.fresh()
                    + " and " + plan.deepened());
            if (columns == null) {
                columns = new long[plan.heights().size()];
                int n = 0;
                for (long column : plan.heights().keySet()) columns[n++] = column;
                Arrays.sort(columns);
                heights = new double[n];
                for (int i = 0; i < n; i++) heights[i] = plan.heights().get(columns[i]);
            } else {
                boolean same = plan.heights().size() == columns.length;
                for (int i = 0; same && i < columns.length; i++) {
                    Double other = plan.heights().get(columns[i]);
                    same = other != null && other == heights[i];
                }
                require(same, name + ": the plan depends on the panel origin");
            }
            deepest = plan.deepest();
        }
        System.out.println("PASS D227 review case " + name + " | new=" + fresh + " deepened=" + deepened
            + " deepest=" + deepest + " origins=" + origins.length);
    }
}
