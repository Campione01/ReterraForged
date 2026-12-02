package raccoonman.reterraforged.world.worldgen.hydrology.v2;

import java.io.PrintStream;
import java.nio.ByteBuffer;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.List;
import java.util.Objects;
import java.util.Random;
import java.util.concurrent.CancellationException;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/** Shared-reader test using the canonical D17 tile digest format. */
public final class SharedReaderIdentity {
    public static final int WORKERS = 16;
    private static final long[] SEEDS = {0x5c5d205L, 0x5c5d206L, 0x5c5d207L};
    private static final int FIELD_BYTES = 101;
    private static final HexFormat HEX = HexFormat.of();

    private SharedReaderIdentity() {}

    /** Concurrent calls return read-only row-major tiles; null means absent and NaN means an absent column. */
    @FunctionalInterface
    public interface TileLoader {
        float[] load(int tx, int tz) throws Exception;
    }

    public record BaseGrid(int x, int z, int tilesX, int tilesZ, int edge, TileLoader loader) {
        public BaseGrid {
            if (tilesX < 1 || tilesZ < 1 || edge < 1) throw new IllegalArgumentException("Empty base grid");
            Math.multiplyExact(tilesX, tilesZ);
            Math.multiplyExact(edge, edge);
            Math.addExact(x, Math.multiplyExact(tilesX, edge) - 1);
            Math.addExact(z, Math.multiplyExact(tilesZ, edge) - 1);
            Objects.requireNonNull(loader);
        }

        private float[] load(int index) throws Exception {
            float[] heights = loader.load(index % tilesX, index / tilesX);
            if (heights != null && heights.length != edge * edge) {
                throw new IllegalArgumentException("Base tile length " + heights.length + ", expected " + edge * edge);
            }
            return heights;
        }
    }

    public record TileDigest(int tx, int tz, int columns, String sha256) {}

    /** Derive the single-thread oracle from this reader, check it against the accepted pins, then run three trials. */
    public static void verify(String name, FluvialReader reader, BaseGrid base, List<TileDigest> pins,
                              PrintStream log) throws InterruptedException {
        verifyAgainstPins(name, reader, base, serial(name, reader, base, pins, true, log), log);
    }

    /** Capture a new single-thread oracle with the same populated tiles and column counts as the prior pins. */
    public static List<TileDigest> captureSerial(String name, FluvialReader reader, BaseGrid base,
                                                 List<TileDigest> prior, PrintStream log) {
        return serial(name, reader, base, prior, false, log);
    }

    private static List<TileDigest> serial(String name, FluvialReader reader, BaseGrid base, List<TileDigest> pins,
                                            boolean compareDigests, PrintStream log) {
        Reference pinned = reference(base, pins);
        Pass pass = new Pass(name, base, log, 0, 0);
        pass.begin(pinned.indices.length);
        var serial = new Worker(reader, base);
        var canonical = new ArrayList<TileDigest>(pinned.indices.length);
        long columns = 0;
        for (int index = 0; index < pinned.digests.length; index++) {
            TileDigest actual;
            try {
                actual = serial.scan(index, base.load(index));
            } catch (Exception failure) {
                throw pass.failure(index, index, failure);
            }
            pass.compare(index, index, pinned.digests[index], actual, compareDigests);
            if (actual != null) {
                canonical.add(actual);
                columns += actual.columns;
                pass.progress(canonical.size(), columns);
            }
        }
        pass.success(canonical.size(), columns);
        return List.copyOf(canonical);
    }

    /** Run the three seeded trials against a supplied serial oracle. */
    public static void verifyAgainstPins(String name, FluvialReader reader, BaseGrid base, List<TileDigest> pins,
                                         PrintStream log) throws InterruptedException {
        concurrent(name, reader, base, reference(base, pins), log);
    }

    private record Reference(int[] indices, TileDigest[] digests) {}

    private static Reference reference(BaseGrid base, List<TileDigest> pins) {
        if (pins.size() < WORKERS) throw new IllegalArgumentException("At least " + WORKERS + " pinned tiles required");
        var canonical = new TileDigest[base.tilesX * base.tilesZ];
        var indices = new int[pins.size()];
        int previous = -1;
        for (int i = 0; i < pins.size(); i++) {
            TileDigest pin = pins.get(i);
            if (pin.tx < 0 || pin.tx >= base.tilesX || pin.tz < 0 || pin.tz >= base.tilesZ
                || pin.columns < 1 || pin.columns > base.edge * base.edge || !pin.sha256.matches("[0-9a-f]{64}")) {
                throw new IllegalArgumentException("Invalid digest pin at row " + (i + 2) + ": " + pin);
            }
            int index = pin.tz * base.tilesX + pin.tx;
            if (index <= previous) throw new IllegalArgumentException("Digest pins out of z,x order at row " + (i + 2));
            previous = index;
            indices[i] = index;
            canonical[index] = pin;
        }
        return new Reference(indices, canonical);
    }

    private static void concurrent(String name, FluvialReader reader, BaseGrid base, Reference reference,
                                   PrintStream log) throws InterruptedException {
        try (var pool = Executors.newFixedThreadPool(WORKERS)) {
            try {
                for (int i = 0; i < SEEDS.length; i++) {
                    runTrial(new Pass(name, base, log, i + 1, SEEDS[i]), reader, reference, pool);
                }
            } finally {
                pool.shutdownNow();
            }
        }
    }

    private static void runTrial(Pass pass, FluvialReader reader, Reference reference, ExecutorService pool)
        throws InterruptedException {
        var shuffled = reference.indices.clone();
        var random = new Random(pass.seed);
        for (int i = shuffled.length - 1; i > 0; i--) {
            int other = random.nextInt(i + 1);
            int tile = shuffled[i];
            shuffled[i] = shuffled[other];
            shuffled[other] = tile;
        }

        var results = new ArrayList<CompletableFuture<TileDigest>>(shuffled.length);
        for (int i = 0; i < shuffled.length; i++) results.add(new CompletableFuture<>());
        var ready = new CountDownLatch(WORKERS);
        var start = new CountDownLatch(1);
        pass.begin(shuffled.length);
        for (int worker = 0; worker < WORKERS; worker++) {
            int first = worker;
            pool.execute(() -> runWorker(reader, pass.base, shuffled, results, first, ready, start));
        }
        ready.await();
        start.countDown();

        // Report the earliest failing slot in the seeded order, even if workers finish out of order.
        long columns = 0;
        for (int position = 0; position < shuffled.length; position++) {
            int index = shuffled[position];
            TileDigest actual;
            try {
                actual = results.get(position).get();
            } catch (ExecutionException failure) {
                throw pass.failure(position, index, failure.getCause());
            }
            pass.compare(position, index, reference.digests[index], actual, true);
            columns += actual.columns;
            pass.progress(position + 1, columns);
        }
        pass.success(shuffled.length, columns);
    }

    private static void runWorker(FluvialReader reader, BaseGrid base, int[] shuffled,
                                  List<CompletableFuture<TileDigest>> results, int position,
                                  CountDownLatch ready, CountDownLatch start) {
        boolean arrived = false;
        try {
            var worker = new Worker(reader, base);
            float[] first = base.load(shuffled[position]);
            ready.countDown();
            arrived = true;
            start.await();
            results.get(position).complete(worker.scan(shuffled[position], first));
            for (position += WORKERS; position < shuffled.length; position += WORKERS) {
                int index = shuffled[position];
                results.get(position).complete(worker.scan(index, base.load(index)));
            }
        } catch (Throwable failure) {
            results.get(position).completeExceptionally(failure);
        } finally {
            if (!arrived) ready.countDown();
        }
    }

    private record Pass(String name, BaseGrid base, PrintStream log, int trial, long seed) {
        private String label() {
            return "case=" + name + " phase=" + (trial == 0 ? "serial" : "concurrent") + " trial=" + trial
                + " seed=" + seed;
        }

        private void begin(int tiles) {
            log.printf("D205 BEGIN %s workers=%d tiles=%d%n", label(), trial == 0 ? 1 : WORKERS, tiles);
        }

        private void progress(int tiles, long columns) {
            if (tiles % 256 == 0) log.printf("D205 PROGRESS %s tiles=%d columns=%d%n", label(), tiles, columns);
        }

        private void success(int tiles, long columns) {
            long absent = (long) tiles * base.edge * base.edge - columns;
            log.printf("D205 PASS %s workers=%d tiles=%d columns=%d absentColumns=%d%n",
                label(), trial == 0 ? 1 : WORKERS, tiles, columns, absent);
        }

        private String location(int position, int index) {
            return "D205 FAIL " + label() + " worker=" + (trial == 0 ? 0 : position % WORKERS)
                + " orderIndex=" + position + " tileIndex=" + index + " tile=" + index % base.tilesX
                + "," + index / base.tilesX;
        }

        private static String digestText(TileDigest tile) {
            return tile == null ? "absent" : tile.columns + ":" + tile.sha256;
        }

        private void compare(int position, int index, TileDigest expected, TileDigest actual, boolean compareDigests) {
            if (Objects.equals(expected, actual)) return;
            boolean coverageMismatch = expected == null || actual == null || expected.columns != actual.columns;
            if (!coverageMismatch && !compareDigests) return;
            String reason = coverageMismatch ? "coverage" : "digest";
            String receipt = location(position, index) + " reason=" + reason + " expected=" + digestText(expected)
                + " actual=" + digestText(actual);
            log.println(receipt);
            throw new IllegalStateException(receipt);
        }

        private IllegalStateException failure(int position, int index, Throwable failure) {
            String detail = "reason=worker exception=" + failure.getClass().getName();
            if (failure instanceof SampleFailure sample) {
                Throwable cause = sample.getCause();
                detail = "reason=sample column=" + sample.x + "," + sample.z + " columnIndex=" + sample.columnIndex
                    + " exception=" + cause.getClass().getName();
                StackTraceElement[] stack = cause.getStackTrace();
                if (stack.length != 0) detail += " site=" + stack[0];
            }
            String receipt = location(position, index) + " " + detail;
            log.println(receipt);
            return new IllegalStateException(receipt, failure);
        }
    }

    private static final class SampleFailure extends RuntimeException {
        private final int x, z, columnIndex;

        private SampleFailure(int x, int z, int columnIndex, RuntimeException cause) {
            super(cause);
            this.x = x;
            this.z = z;
            this.columnIndex = columnIndex;
        }
    }

    private static final class Worker {
        private final FluvialReader reader;
        private final BaseGrid base;
        private final BlockSample sample = new BlockSample();
        private final MessageDigest digest = sha256();
        private final ByteBuffer row;

        private Worker(FluvialReader reader, BaseGrid base) {
            this.reader = reader;
            this.base = base;
            this.row = ByteBuffer.allocate(Math.multiplyExact(base.edge, 1 + FIELD_BYTES));
        }

        private TileDigest scan(int index, float[] heights) {
            if (Thread.currentThread().isInterrupted()) throw new CancellationException();
            if (heights == null) return null;
            int tx = index % base.tilesX;
            int tz = index / base.tilesX;
            int edge = base.edge;
            int x0 = base.x + tx * edge;
            int z0 = base.z + tz * edge;
            int columns = 0;
            digest.reset();
            for (int j = 0; j < edge; j++) {
                if (Thread.currentThread().isInterrupted()) throw new CancellationException();
                row.clear();
                for (int i = 0; i < edge; i++) {
                    int column = j * edge + i;
                    float height = heights[column];
                    if (Float.isNaN(height)) {
                        row.put((byte) 0);
                        continue;
                    }
                    try {
                        reader.sample(x0 + i, z0 + j, height, sample);
                    } catch (RuntimeException e) {
                        throw new SampleFailure(x0 + i, z0 + j, column, e);
                    }
                    encode(row, sample);
                    columns++;
                }
                digest.update(row.array(), 0, row.position());
            }
            return new TileDigest(tx, tz, columns, HEX.formatHex(digest.digest()));
        }
    }

    private static MessageDigest sha256() {
        try {
            return MessageDigest.getInstance("SHA-256");
        } catch (NoSuchAlgorithmException e) {
            throw new AssertionError(e);
        }
    }

    /** A present marker followed by the 101 big-endian raw D17 field bytes. */
    private static void encode(ByteBuffer target, BlockSample sample) {
        target.put((byte) 1);
        target.put((byte) (sample.owned ? 1 : 0));
        target.putLong(Double.doubleToRawLongBits(sample.height));
        target.put((byte) (sample.absolute ? 1 : 0));
        target.putLong(Double.doubleToRawLongBits(sample.correction));
        target.put(sample.landform);
        target.putLong(Double.doubleToRawLongBits(sample.water));
        target.putLong(Double.doubleToRawLongBits(sample.bed));
        target.putLong(Double.doubleToRawLongBits(sample.channelWidth));
        target.putInt(sample.stream);
        target.putInt(sample.lake);
        target.putInt(sample.relict);
        target.put(sample.terraceLevel);
        target.putInt(sample.entrenched);
        target.put((byte) (sample.cliffBand ? 1 : 0));
        target.putLong(Double.doubleToRawLongBits(sample.relative));
        target.putLong(Double.doubleToRawLongBits(sample.floor));
        target.putLong(Double.doubleToRawLongBits(sample.distanceToWater));
        target.putLong(Double.doubleToRawLongBits(sample.sideCut));
        target.putLong(Double.doubleToRawLongBits(sample.alluvium));
    }
}
