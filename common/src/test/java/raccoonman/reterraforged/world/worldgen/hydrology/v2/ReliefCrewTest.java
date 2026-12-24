package raccoonman.reterraforged.world.worldgen.hydrology.v2;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CancellationException;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicIntegerArray;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import raccoonman.reterraforged.world.worldgen.hydrology.preparation.ProductionBatches;
import static org.junit.jupiter.api.Assertions.*;

class ReliefCrewTest {
    private static final TerraceDrainage.ParallelHeightSource FLAT = new TerraceDrainage.ParallelHeightSource() {
        @Override public float height(int x, int z) { return 160; }
        @Override public TerraceDrainage.HeightSource pointSampler() { return this; }
    };

    private static ReliefCrew crew(RowParallel pool, SolveControl control) {
        var stats = new ValleyGradeProjection.Counts();
        stats.pool = pool;
        return new ReliefCrew(FLAT, control, stats);
    }

    /** The allowance also rises above the lanes of the pool. */
    @ParameterizedTest
    @ValueSource(ints = {1, 3, 6})
    void aLaneFinishesWhatItBeganWhileTheAllowanceMoves(int limit) {
        int[] allowances = {5, 2, 0, 1, 16, 3, 0, 9};
        int lanes = 6, units = 90, turns = 4;
        var probes = new AtomicInteger();
        var running = new AtomicInteger();
        var parked = new AtomicInteger();
        var live = new LiveAllowance() {
            @Override int allowance(boolean await) {
                int now = allowances[Math.floorMod(probes.getAndIncrement() / 11, allowances.length)];
                if (!await || now > 0) return now;
                assertEquals(0, running.get(), "a pause waits for the running turns");
                parked.incrementAndGet();
                return 1;
            }
        };
        var busy = new AtomicIntegerArray(limit);
        var owner = new AtomicIntegerArray(units);
        var done = new AtomicIntegerArray(units);
        var begun = new AtomicInteger();
        try (var pool = new RowParallel(lanes, ProductionBatches.of(live), live)) {
            crew(pool, live).run(limit, units, (lane, unit) -> {
                running.incrementAndGet();
                assertEquals(1, busy.incrementAndGet(lane), "two turns on one lane");
                if (done.get(unit) == 0) {
                    owner.set(unit, lane);
                    begun.incrementAndGet();
                }
                assertEquals(owner.get(unit), lane);
                Thread.yield();
                boolean finished = done.incrementAndGet(unit) == turns;
                busy.decrementAndGet(lane);
                running.decrementAndGet();
                return finished;
            });
        }
        assertTrue(parked.get() > 0, "the allowances include pauses");
        assertEquals(units, begun.get());
        for (int unit = 0; unit < units; unit++) assertEquals(turns, done.get(unit));
    }

    @Test void aCrewUsesNoMoreLanesThanItHas() {
        int lanes = 4, units = 40;
        var live = new LiveAllowance() {
            @Override int allowance(boolean await) { return 12; }
        };
        var most = new AtomicInteger();
        var done = new AtomicIntegerArray(units);
        // All lanes have to be at work at once, and then one more gets its chance.
        var all = new CountDownLatch(lanes);
        var more = new CountDownLatch(lanes + 1);
        try (var pool = new RowParallel(lanes, ProductionBatches.of(live), live)) {
            crew(pool, live).run(9, units, (lane, unit) -> {
                most.accumulateAndGet(lane, Math::max);
                all.countDown();
                more.countDown();
                try {
                    assertTrue(all.await(60, TimeUnit.SECONDS), "a lane never began");
                    more.await(50, TimeUnit.MILLISECONDS);
                } catch (InterruptedException stop) {
                    throw new IllegalStateException(stop);
                }
                done.incrementAndGet(unit);
                return true;
            });
        }
        assertEquals(lanes - 1, most.get());
        for (int unit = 0; unit < units; unit++) assertEquals(1, done.get(unit));
    }

    /** Every site here is long enough to end a turn, and two of them are not finished by then. */
    @Test void aRunGoesOnWhereItsTurnEnded() {
        var visits = new ArrayList<Integer>();
        try (var pool = new RowParallel(2, null, SolveControl.NONE)) {
            var runs = new SiteRuns(crew(pool, SolveControl.NONE), 64, 6);
            // Two runs, on squares side by side.
            for (int tag = 0; tag < 6; tag++) runs.add(tag < 3 ? tag : 16 + tag, tag);
            runs.cut();
            assertEquals(2, runs.count);
            runs.run(1, (lane, tag) -> {
                visits.add(tag);
                try {
                    Thread.sleep(105);
                } catch (InterruptedException stop) {
                    throw new IllegalStateException(stop);
                }
                return tag != 1 && tag != 3 || visits.indexOf(tag) < visits.size() - 1;
            });
        }
        assertEquals(List.of(0, 1, 1, 2, 3, 3, 4, 5), visits);
    }

    @Test void aLowerAllowanceHoldsTheNextTurn() {
        int lanes = 4, units = 60, turns = 5;
        var allowance = new AtomicInteger(lanes);
        var started = new AtomicInteger();
        var running = new AtomicInteger();
        var atPause = new AtomicInteger(-1);
        var resumed = new AtomicBoolean();
        var most = new AtomicInteger();
        var live = new LiveAllowance() {
            @Override int allowance(boolean await) {
                if (await && allowance.get() == 0) {
                    assertEquals(0, running.get(), "a pause waits for the running turns");
                    // Each of the other lanes may have been admitted to one more turn before the pause.
                    assertTrue(started.get() <= atPause.get() + lanes - 1, started + " turns, pause after " + atPause);
                    resumed.set(true);
                    allowance.set(1);
                }
                return allowance.get();
            }
        };
        int[] done = new int[units];
        try (var pool = new RowParallel(lanes, ProductionBatches.of(live), live)) {
            crew(pool, live).run(lanes, units, (lane, unit) -> {
                int number = started.incrementAndGet(), now = running.incrementAndGet();
                if (resumed.get()) most.accumulateAndGet(now, Math::max);
                if (number == 40) {
                    allowance.set(0);
                    atPause.set(started.get());
                }
                Thread.yield();
                boolean finished = ++done[unit] == turns;
                running.decrementAndGet();
                return finished;
            });
        }
        assertTrue(resumed.get(), "the pause came after the last turn");
        assertEquals(units * turns, started.get());
        assertEquals(1, most.get(), "turns at once after the allowance fell to one");
    }

    @Test void aFailedTurnEndsTheRunAndLeavesNoneBehind() {
        var running = new AtomicInteger();
        try (var pool = new RowParallel(4, ProductionBatches.of(SolveControl.NONE), SolveControl.NONE)) {
            var crew = crew(pool, SolveControl.NONE);
            assertThrows(CancellationException.class, () -> crew.run(4, 200, (lane, unit) -> {
                running.incrementAndGet();
                try {
                    if (unit == 37) throw new CancellationException("stop");
                    Thread.yield();
                    return true;
                } finally {
                    running.decrementAndGet();
                }
            }));
            assertEquals(0, running.get());
        }
    }

    @Test void oneLaneWorksOnTheCallersThreadInOrder() {
        var caller = Thread.currentThread();
        var order = new StringBuilder();
        int[] turns = new int[3];
        crew(null, SolveControl.NONE).run(8, 3, (lane, unit) -> {
            assertSame(caller, Thread.currentThread());
            assertEquals(0, lane);
            order.append(unit);
            return ++turns[unit] == 2;
        });
        assertEquals("001122", order.toString());
    }
}
