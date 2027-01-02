package raccoonman.reterraforged.world.worldgen.hydrology.v2;

import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class GlacierFlowTest {
    private static final GlacierPlan.Domain GRID = new GlacierPlan.Domain(0, 0, 513, 513, 12, 62, 0x37c125);
    private static final GlacierPlan.Settings ICE = new GlacierPlan.Settings(1, 0.5, 0.7, 0.5, 0.5, 0.5, true, true);

    private static class Fork implements GlacierPlan.Ground {
        @Override public float height(int x, int z) {
            double side = Math.abs(x - 3072);
            double off = side - Math.max(0, 2976 - z) * 0.54;
            double bottom = 182 + 0.24 * (3300 - z);
            return (float) Math.max(62, bottom + Math.min(330, off * off * 0.0018));
        }

        @Override public float regionalTemperature(int x, int z) {
            return raccoonman.reterraforged.world.worldgen.biome.Temperature.LEVEL_2.mid();
        }

        @Override public GlacierPlan.Climate climate(int x, int z) {
            boolean cold = z >= 1980 && z < 3100 && Math.abs(x - 3072) < 740;
            return new GlacierPlan.Climate(cold, false, cold ? -0.45f : 1f, 0.6f, 0.5f);
        }
    }

    private static Fork snowBasin() {
        return new Fork() {
            @Override public float height(int x, int z) {
                return Math.min(535, super.height(x, z));
            }
        };
    }

    @Test void tributariesWearOneValleyAndKeepTheDivide() {
        var fork = snowBasin();
        var valleys = GlacierPlan.choose(GRID, fork, ICE, null, SolveControl.NONE);
        assertEquals(1, valleys.size());
        var v = valleys.getFirst();
        assertTrue(v.area() >= 60000);
        assertTrue(v.supply() >= 34);
        int left = 0, right = 0, tongue = 0;
        for (int i = 0; i < v.bed().length; ++i) {
            int x = v.worldX(i), z = v.worldZ(i);
            assertEquals(fork.height(x, z), v.rock()[i]);
            assertTrue(v.bed()[i] <= v.rock()[i]);
            assertTrue(v.roof()[i] >= v.bed()[i]);
            if (z < 2420 && Math.abs(x - 3072) < 40) assertEquals(v.rock()[i], v.bed()[i]);
            if (v.roof()[i] - v.bed()[i] < 2) continue;
            if (z < 2770 && x < 2972) left++;
            if (z < 2770 && x > 3172) right++;
            if (z >= 2976 && Math.abs(x - 3072) < 100) tongue++;
        }
        assertTrue(left > 0 && right > 0 && tongue > 0, "left " + left + ", right " + right + ", tongue " + tongue);

        for (int end : new int[] {v.axis()[0], v.axis()[v.axis().length - 1]}) {
            var warm = new Fork() {
                @Override public float height(int x, int z) { return fork.height(x, z); }

                @Override public float regionalTemperature(int x, int z) {
                    return x == v.worldX(end) && z == v.worldZ(end) ? 0.375f : super.regionalTemperature(x, z);
                }
            };
            assertTrue(GlacierPlan.choose(GRID, warm, ICE, null, SolveControl.NONE).isEmpty());
        }
    }

    private static GlacierPlan.Valley only(GlacierPlan.Ground land, int step) {
        int side = 6144 / step + 1;
        var grid = new GlacierPlan.Domain(0, 0, side, side, step, GRID.sea(), GRID.seed());
        var valleys = GlacierPlan.choose(grid, land, ICE, null, SolveControl.NONE);
        assertEquals(1, valleys.size(), "step " + step);
        return valleys.getFirst();
    }

    private static double meanThickness(GlacierPlan.Valley v) {
        double sum = 0;
        int nodes = 0;
        for (int i = 0; i < v.bed().length; i++) {
            double ice = v.roof()[i] - v.bed()[i];
            if (ice < 1) continue;
            sum += ice;
            nodes++;
        }
        return sum / nodes;
    }

    @Test void theSameMountainCarriesTheSameIceOnEveryLattice() {
        double expected = meanThickness(only(snowBasin(), 12));
        var seen = new StringBuilder("12: " + expected);
        boolean equal = true;
        for (int step : new int[] {8, 16, 24, 32}) {
            double mean = meanThickness(only(snowBasin(), step));
            seen.append(", ").append(step).append(": ").append(mean);
            equal &= mean < 1.25 * expected && expected < 1.25 * mean;
        }
        assertTrue(equal, seen.toString());
    }

    @Test void theIceRunsOutBeforeTheFirstAndTheLastSurveyedLine() {
        for (int step : new int[] {12, 24, 32}) {
            var v = only(snowBasin(), step);
            var surface = new GlacierSurface(v, GRID.seed(), 0);
            var column = new GlacierSurface.Column();
            int w = (v.width() - 1) * step, h = (v.height() - 1) * step;
            double thickest = 0;
            for (int line : new int[] {step, w - step - 1}) for (int z = step; z < h - step; z++) {
                surface.sample(v.x() + line, v.z() + z, 0, column);
                thickest = Math.max(thickest, column.roof);
            }
            for (int line : new int[] {step, h - step - 1}) for (int x = step; x < w - step; x++) {
                surface.sample(v.x() + x, v.z() + line, 0, column);
                thickest = Math.max(thickest, column.roof);
            }
            assertTrue(thickest < 1, "step " + step + ": " + thickest);
        }
    }

    /** The eastern wall of the trunk is a rib one front high. Behind it the ground falls away. */
    private static Fork lowRib() {
        return new Fork() {
            @Override public float height(int x, int z) {
                double y = Math.min(535, super.height(x, z));
                double east = x - 3072;
                if (z < 2700 || east < 0) return (float) y;
                double floor = super.height(3072, z);
                double rib = floor + 22 - 0.0016 * (east - 96) * (east - 96);
                return (float) Math.max(62, east < 96 ? Math.min(y, floor + 22) : Math.min(y, rib));
            }
        };
    }

    @Test void iceFlowsOverALowRibInsteadOfStandingAboveIt() {
        for (int step : new int[] {12, 24, 32}) {
            var v = only(lowRib(), step);
            double worst = 0;
            int place = -1;
            for (int i = 0; i < v.bed().length; i++) {
                if (v.roof()[i] - v.bed()[i] < 1) continue;
                for (int n : new int[] {i - 1, i + 1, i - v.width(), i + v.width()}) {
                    if (v.roof()[n] - v.bed()[n] >= 1) continue;
                    double over = v.roof()[i] - Math.max(v.bed()[i], v.rock()[n]);
                    if (over > worst) {
                        worst = over;
                        place = i;
                    }
                }
            }
            assertTrue(worst < 40, "step " + step + ": " + worst + " at " + v.worldX(place) + "/" + v.worldZ(place));
        }
    }

    @Test void oneWarmNodeInTheMiddleOrOnTheOtherFeederRejectsTheWholeValley() {
        var fork = snowBasin();
        var v = GlacierPlan.choose(GRID, fork, ICE, null, SolveControl.NONE).getFirst();
        int[] axis = v.axis();
        int opposite = -1;
        for (int i = 0; i < v.bed().length; i++) {
            if (v.roof()[i] <= v.bed()[i] || v.worldZ(i) >= 2770) continue;
            if ((v.worldX(i) - 3072) * (v.worldX(axis[0]) - 3072) < 0 && Math.abs(v.worldX(i) - 3072) > 100) {
                opposite = i;
                break;
            }
        }
        assertTrue(opposite >= 0);
        for (int i : axis) assertNotEquals(opposite, i);
        for (int point : new int[] {axis[axis.length / 2], opposite}) {
            var crossing = new Fork() {
                @Override public float height(int x, int z) { return fork.height(x, z); }

                @Override public float regionalTemperature(int x, int z) {
                    return x == v.worldX(point) && z == v.worldZ(point) ? 0.2f : super.regionalTemperature(x, z);
                }
            };
            assertTrue(GlacierPlan.choose(GRID, crossing, ICE, null, SolveControl.NONE).isEmpty());
        }
    }

    @Test void aWarmPointBesideTheTongueVetoesOnlyIceThatReachesIt() {
        int w = 6, step = GRID.step(), middle = 2 * w + 2;
        float[] floor = new float[w * w];
        java.util.Arrays.fill(floor, 700);
        var valley = new GlacierPlan.Valley(0, 0, w, w, step, floor, floor, floor.clone(),
            new int[] {middle - w, middle, middle + w}, 0, 100, 0);
        var west = new Fork() {
            @Override public float regionalTemperature(int x, int z) {
                return x == step && z == 2 * step ? 0.2f : 0;
            }
        };
        for (int i : valley.axis()) valley.roof()[i] = 742;
        var point = new GlacierSurface.Column();
        new GlacierSurface(valley, GRID.seed(), 0).sample(step, 2 * step, 700, point);
        assertTrue(point.roof > 704);
        assertTrue(GlacierPlan.crossesExcludedGround(valley, west, null, GRID.seed(), ICE));

        // The same three neighbours now give 12 / 6, below the survey cutoff.
        for (int i : valley.axis()) valley.roof()[i] = 712;
        assertFalse(GlacierPlan.crossesExcludedGround(valley, west, null, GRID.seed(), ICE));
    }

    @Test void coldControlCannotMoveTheWarmBeltUpTheMountain() {
        assertTrue(GlacierPlan.admits(-0.30f, 0));
        assertFalse(GlacierPlan.admits(0.0f, 0));
        assertTrue(GlacierPlan.admits(0.0f, 0.5));
        assertTrue(GlacierPlan.admits(0.19f, 1));
        assertFalse(GlacierPlan.admits(0.20f, 1));
        assertFalse(GlacierPlan.admits(0.77f, 1));
    }

    @Test void aLiveConeCannotSupplyOrReceiveIce() {
        var hot = new Fork() {
            @Override public GlacierPlan.Climate climate(int x, int z) {
                return new GlacierPlan.Climate(true, true, -0.45f, 0.7f, 0.25f);
            }
        };
        assertTrue(GlacierPlan.choose(GRID, hot, ICE, null, SolveControl.NONE).isEmpty());
    }

    @Test void aVentBetweenNodesBesideOneTributaryVetoesTheValleyBeforeWear() {
        var fork = snowBasin();
        var v = GlacierPlan.choose(GRID, fork, ICE, (x, z, padding) -> false, SolveControl.NONE).getFirst();
        int west = -1;
        for (int i = 0; i < v.bed().length; i++) {
            if (v.roof()[i] > v.bed()[i] && (west < 0 || v.worldX(i) < v.worldX(west))) west = i;
        }
        // Half a cell off both axes, just outside the ice. Only the cubic support reaches it.
        int cx = v.worldX(west) - GRID.step() * 3 / 2;
        int cz = v.worldZ(west) + GRID.step() / 2;
        CraterReserve vent = (x, z, padding) -> Math.hypot(x - cx, z - cz) <= padding;
        assertTrue(GlacierPlan.choose(GRID, fork, ICE, vent, SolveControl.NONE).isEmpty());
    }
}
