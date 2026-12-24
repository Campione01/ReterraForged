package raccoonman.reterraforged.world.worldgen.hydrology.v2;

import java.util.ArrayList;
import java.util.List;
import java.util.Random;
import java.util.SplittableRandom;
import java.util.TreeSet;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class ReliefWindowTest {
    /**
     * Sites with artificial answers. Each depends on every knot a panel of this radius reads and may write to any of
     * them. The real decisions seldom change the answer of a later site, so they would hide an order that is too loose.
     */
    private static final class Stage {
        final int width, rows, radius, spacing, reach;
        final long seed;
        final int[] knots, sites;
        int withdrawn, rounds, writes;

        Stage(long seed) {
            this.seed = seed;
            var random = new Random(seed);
            spacing = 4 + random.nextInt(13);
            radius = spacing * (1 + random.nextInt(4)) + (random.nextBoolean() ? random.nextInt(spacing) : 0);
            reach = ReliefPanel.reach(radius, spacing);
            width = 16 + random.nextInt(70);
            rows = 12 + random.nextInt(50);
            knots = new int[width * rows];
            // Scattered, in chains, and at distances where the ranges of two sites just meet.
            var chosen = new TreeSet<Integer>();
            int kind = random.nextInt(4), x = random.nextInt(width), z = random.nextInt(rows);
            for (int n = 3 + random.nextInt(50); n > 0; n--) {
                chosen.add(z * width + x);
                int apart = kind == 1 ? random.nextInt(3) : 2 * reach - random.nextInt(4), side = random.nextInt(2 * apart + 1) - apart;
                boolean along = random.nextBoolean();
                x = kind == 0 ? random.nextInt(width) : Math.floorMod(x + (along ? apart : side), width);
                z = kind == 0 ? random.nextInt(rows) : Math.floorMod(z + (along ? side : apart), rows);
            }
            sites = chosen.stream().mapToInt(Integer::intValue).toArray();
        }

        /** Pairs of a knot and its new value, or null when the site needs no panel. */
        int[] answer(int[] knots, int site) {
            int fromX = Math.max(0, site % width - Math.ceilDiv(radius, spacing) - 1), toX = Math.min(width - 1, site % width + radius / spacing + 2);
            int fromZ = Math.max(0, site / width - Math.ceilDiv(radius, spacing) - 1), toZ = Math.min(rows - 1, site / width + radius / spacing + 2);
            long mix = seed ^ site;
            for (int z = fromZ; z <= toZ; z++) {
                for (int x = fromX; x <= toX; x++) {
                    mix = (mix ^ knots[z * width + x]) * 0x9E3779B97F4A7C15L;
                    mix ^= mix >>> 29;
                }
            }
            var random = new SplittableRandom(mix);
            if (random.nextInt(3) == 0) return null;
            int[] answer = new int[2 * random.nextInt(4)];
            for (int j = 0; j < answer.length; j += 2) {
                int x = random.nextInt(3) > 0 ? random.nextBoolean() ? fromX : toX : random.nextInt(fromX, toX + 1);
                int z = random.nextInt(3) > 0 ? random.nextBoolean() ? fromZ : toZ : random.nextInt(fromZ, toZ + 1);
                answer[j] = z * width + x;
                answer[j + 1] = random.nextInt();
            }
            return answer;
        }

        void loop(int[] knots, List<int[]> answers) {
            for (int site : sites) {
                int[] answer = answer(knots, site);
                answers.add(answer);
                for (int j = 0; answer != null && j < answer.length; j += 2) knots[answer[j]] = answer[j + 1];
            }
        }

        void window(int[] knots, List<int[]> reported) {
            var window = new ReliefWindow(width);
            var random = new Random(seed);
            for (int site : sites) window.anchors[window.size++] = site;
            var answers = new int[window.size][];
            var owner = new ReliefWindow.Owner() {
                @Override public void settle(int i) {
                    for (int j = 0; answers[i] != null && j < answers[i].length; j += 2) {
                        knots[answers[i][j]] = answers[i][j + 1];
                        writes++;
                        window.changed(i, answers[i][j], this);
                    }
                }
                @Override public void withdraw(int i) {
                    answers[i] = null;
                    withdrawn++;
                }
                @Override public void settled(int i) { reported.add(answers[i]); }
            };
            window.begin(reach);
            while (!window.done()) {
                assertTrue(rounds++ < 1000, "no end");
                int runs = window.split();
                for (int j = 0; j < window.runs[runs]; j++) {
                    int i = (int) window.order[j];
                    // Now and then a scan has too few tiles, or a panel has no room for its journal.
                    if (random.nextInt(8) == 0) continue;
                    window.scanned(i, 0, false, answer(knots, sites[i]) != null);
                }
                int picked = window.pick();
                for (int j = 0; j < picked; j++) {
                    int i = window.picked[j];
                    if (random.nextInt(8) == 0) continue;
                    answers[i] = answer(knots, sites[i]);
                    window.state[i] = ReliefWindow.READY;
                }
                window.commit(owner);
            }
        }
    }

    @Test void sitesSettleAsInALoopOverThem() {
        int withdrawn = 0, abreast = 0, writes = 0;
        for (long seed = 0; seed < 1000; seed++) {
            var stage = new Stage(seed);
            int[] expected = stage.knots.clone(), actual = stage.knots.clone();
            List<int[]> answers = new ArrayList<>(), reported = new ArrayList<>();
            stage.loop(expected, answers);
            stage.window(actual, reported);
            assertArrayEquals(expected, actual, "seed " + seed);
            assertArrayEquals(answers.toArray(), reported.toArray(), "seed " + seed);
            withdrawn += stage.withdrawn;
            writes += stage.writes;
            if (stage.rounds < stage.sites.length) abreast++;
        }
        assertTrue(withdrawn > 500 && writes > 10000 && abreast > 500, withdrawn + " withdrawn, " + writes + " writes, " + abreast + " abreast");
    }
}
