package raccoonman.reterraforged.world.worldgen.hydrology.v2;

import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;
import java.util.Objects;

/** World-aligned runoff controls derived from overlay-free native climate and terrain. */
public final class ClimateRunoffControls {
    public static final int STEP = 64;
    private static final RunoffProfile PROFILE = RunoffProfile.CLIMATE_REDISTRIBUTED_V1;
    private static final int LOAD_RADIUS = 5;
    private static final int RELIEF_RADIUS = 2;
    private static final int[] SHADOW_DISTANCES = {256, 384, 512, 768, 1024, 1280};
    private static final int WEST_APRON = 1408 / STEP;
    private static final float[] LOAD_KERNEL = {
        1f / 36f, 2f / 36f, 3f / 36f, 4f / 36f, 5f / 36f, 6f / 36f,
        5f / 36f, 4f / 36f, 3f / 36f, 2f / 36f, 1f / 36f
    };
    private static final float[] RELIEF_KERNEL = {1f / 16f, 4f / 16f, 6f / 16f, 4f / 16f, 1f / 16f};
    private static final String DOMAIN = "raccoonman.reterraforged/fluvial/";

    private final ControlBounds bounds;
    private final float[] controls;
    /** ID of the biome at every site, null unless the rivers of new landmasses have kinds. Not part of the hash. */
    private final byte[] biomes;
    private final String controlSha256;

    private ClimateRunoffControls(ControlBounds bounds, float[] controls, byte[] biomes, String controlSha256) {
        this.bounds = bounds;
        this.controls = controls;
        this.biomes = biomes;
        this.controlSha256 = controlSha256;
    }

    public RunoffProfile profile() {
        return PROFILE;
    }

    /** Persistent environmental weights after the row filters used by build() have drained. */
    public long retainedPayloadBytes() {
        return (long) Float.BYTES * controls.length + (biomes == null ? 0 : biomes.length);
    }

    /** Native biome IDs pinned by name. A native producer maps its biome by name. */
    public enum Biome {
        TROPICAL_RAINFOREST(0), SAVANNA(1), DESERT(2), TEMPERATE_RAINFOREST(3), TEMPERATE_FOREST(4),
        GRASSLAND(5), COLD_STEPPE(6), STEPPE(7), TAIGA(8), TUNDRA(9), ALPINE(10);

        private final int id;
        private static final Biome[] BY_ID = new Biome[11];

        static {
            for (Biome biome : values()) BY_ID[biome.id] = biome;
        }

        Biome(int id) {
            this.id = id;
        }

        static Biome fromPinnedId(int id) {
            if (id < 0 || id >= BY_ID.length) throw new IllegalArgumentException("Unknown native biome ID " + id);
            return BY_ID[id];
        }
    }

    /** The producer fills one reused sample. Height is measured in blocks relative to sea level. */
    @FunctionalInterface
    public interface Source {
        void sample(int worldX, int worldZ, Sample sample);
    }

    public static final class Sample {
        private float temperature, moisture, heightAboveSea;
        private Biome biome;

        private Sample() {}

        public void set(float temperature, float moisture, float heightAboveSea, Biome biome) {
            this.temperature = temperature;
            this.moisture = moisture;
            this.heightAboveSea = heightAboveSea;
            this.biome = biome;
        }
    }

    /** A rectangular range of controls, including both endpoints, in world blocks and control counts. */
    public record ControlBounds(int originX, int originZ, int width, int height) {
        public ControlBounds {
            if (width < 1 || height < 1 || Math.floorMod(originX, STEP) != 0 || Math.floorMod(originZ, STEP) != 0
                || originX + (long) (width - 1) * STEP > Integer.MAX_VALUE
                || originZ + (long) (height - 1) * STEP > Integer.MAX_VALUE) {
                throw new IllegalArgumentException("Invalid world-aligned runoff control bounds");
            }
        }

        public static ControlBounds enclosing(double originX, double originZ, double spacing, int width, int height) {
            Axis x = Axis.of(originX, spacing, width);
            Axis z = Axis.of(originZ, spacing, height);
            int firstX = Math.floorDiv(x.origin, STEP);
            int firstZ = Math.floorDiv(z.origin, STEP);
            int lastX = Math.ceilDiv(x.at(width - 1), STEP);
            int lastZ = Math.ceilDiv(z.at(height - 1), STEP);
            return new ControlBounds(firstX * STEP, firstZ * STEP, lastX - firstX + 1, lastZ - firstZ + 1);
        }

        /** Native source sites in the exact order consumed by the control hash. */
        public ControlBounds withApron() {
            return new ControlBounds(Math.subtractExact(originX, WEST_APRON * STEP),
                Math.subtractExact(originZ, LOAD_RADIUS * STEP), Math.addExact(width, WEST_APRON + LOAD_RADIUS),
                Math.addExact(height, 2 * LOAD_RADIUS));
        }

        private ControlBounds withoutApron() {
            if (width <= WEST_APRON + LOAD_RADIUS || height <= 2 * LOAD_RADIUS) {
                throw new IllegalArgumentException("Insufficient climate runoff control apron");
            }
            return new ControlBounds(originX + WEST_APRON * STEP, originZ + LOAD_RADIUS * STEP,
                width - WEST_APRON - LOAD_RADIUS, height - 2 * LOAD_RADIUS);
        }
    }

    private record Axis(int origin, int spacing, int size) {
        static Axis of(double origin, double spacing, int size) {
            if (size < 1 || !(origin >= Integer.MIN_VALUE && origin <= Integer.MAX_VALUE) || origin != Math.rint(origin)
                || !(spacing >= 1 && spacing <= Integer.MAX_VALUE) || spacing != Math.rint(spacing)
                || origin + (size - 1.0) * spacing > Integer.MAX_VALUE) {
                throw new IllegalArgumentException("Climate runoff requires a lattice on integer world axes");
            }
            return new Axis((int) origin, (int) spacing, size);
        }

        int at(int index) {
            return (int) (origin + (long) index * spacing);
        }
    }

    /** Sample the enclosing controls and their full environmental apron in row-major order. */
    public static ClimateRunoffControls build(long worldSeed, String presetSha256, String producerVersion,
            ControlBounds enclosingControls, Source source, SolveControl control) {
        return buildFromApron(worldSeed, presetSha256, producerVersion, enclosingControls.withApron(), source, control);
    }

    private static void requireProducer(String producerVersion) {
        if (producerVersion == null || producerVersion.isBlank()) {
            throw new IllegalArgumentException("Climate runoff requires a control producer version");
        }
    }

    private static ControlHash controlHash(long worldSeed, String presetSha256, String producerVersion, ControlBounds apron) {
        ControlHash hash = new ControlHash("runoff-controls/v1", PROFILE);
        hash.putLong(worldSeed);
        hash.putSha256(presetSha256);
        hash.putString(producerVersion);
        hash.putAxes(apron.originX, apron.originZ, STEP, apron.width, apron.height);
        return hash;
    }

    static ClimateRunoffControls buildFromApron(long worldSeed, String presetSha256, String producerVersion,
            ControlBounds apron, Source source, SolveControl control) {
        requireProducer(producerVersion);
        ControlBounds bounds = apron.withoutApron();
        ControlHash hash = controlHash(worldSeed, presetSha256, producerVersion, apron);
        int rows = LOAD_KERNEL.length;
        float[][] relief = new float[rows][apron.width];
        float[][] aridX = new float[rows][bounds.width];
        float[][] wetX = new float[rows][bounds.width];
        float[] arid = new float[apron.width];
        float[] wet = new float[apron.width];
        float[] reliefZ = new float[apron.width];
        float[] ground = new float[apron.width];
        float[] runoff = new float[Math.multiplyExact(bounds.width, bounds.height)];
        byte[] biomes = keptBiomes(bounds);
        Sample sample = new Sample();

        for (int row = 0; row < apron.height; row++) {
            control.check();
            int bufferRow = row % rows;
            loadRow(apron, row, source, sample, hash, relief[bufferRow], arid, wet, bounds, biomes);
            filterLoadX(arid, aridX[bufferRow]);
            filterLoadX(wet, wetX[bufferRow]);
            if (row >= rows - 1) {
                filterRow(row - (rows - 1), relief, aridX, wetX, reliefZ, ground, runoff);
            }
        }
        return new ClimateRunoffControls(bounds, runoff, biomes, hash.finish());
    }

    private static byte[] keptBiomes(ControlBounds bounds) {
        return RiverPieces.TYPES.on() ? new byte[Math.multiplyExact(bounds.width, bounds.height)] : null;
    }

    /**
     * The coordinator still reads and hashes the source in row-major order. Only independent
     * filter rows are handed to the caller's executor. Including the result, the six arrays
     * here use at most 24 bytes of float payload per apron site.
     */
    public static ClimateRunoffControls buildParallel(long worldSeed, String presetSha256, String producerVersion,
            ControlBounds bounds, Source source, SolveControl control, RowParallel.BatchExecutor parallel) {
        ControlBounds apron = bounds.withApron();
        requireProducer(producerVersion);
        ControlHash hash = controlHash(worldSeed, presetSha256, producerVersion, apron);
        float[][] relief = new float[apron.height][apron.width];
        float[][] arid = new float[apron.height][apron.width];
        float[][] wet = new float[apron.height][apron.width];
        byte[] biomes = keptBiomes(bounds);
        Sample sample = new Sample();
        for (int row = 0; row < apron.height; row++) {
            control.check();
            loadRow(apron, row, source, sample, hash, relief[row], arid[row], wet[row], bounds, biomes);
        }
        String sha = hash.finish();
        float[][] aridX = new float[apron.height][bounds.width];
        float[][] wetX = new float[apron.height][bounds.width];
        parallel.forRows(apron.height, (from, to) -> {
            for (int row = from; row < to; row++) {
                filterLoadX(arid[row], aridX[row]);
                filterLoadX(wet[row], wetX[row]);
            }
        });
        float[] runoff = new float[Math.multiplyExact(bounds.width, bounds.height)];
        parallel.forRows(bounds.height, (from, to) -> {
            // The horizontal filter has drained, so its two input rows can now serve as scratch.
            for (int row = from; row < to; row++) {
                filterRow(row, relief, aridX, wetX, arid[row], wet[row], runoff);
            }
        });
        control.check();
        return new ClimateRunoffControls(bounds, runoff, biomes, sha);
    }

    private static void filterRow(int row, float[][] relief, float[][] aridX, float[][] wetX,
            float[] reliefZ, float[] ground, float[] runoff) {
        smoothRelief(relief, row + LOAD_RADIUS, reliefZ, ground);
        int width = aridX[0].length;
        for (int col = 0; col < width; col++) {
            float aridLoad = 0f;
            float wetLoad = 0f;
            for (int tap = 0; tap < LOAD_KERNEL.length; tap++) {
                // Only the scalar builder wraps: it stores an eleven-row ring.
                int sourceRow = (row + tap) % aridX.length;
                aridLoad += LOAD_KERNEL[tap] * aridX[sourceRow][col];
                wetLoad += LOAD_KERNEL[tap] * wetX[sourceRow][col];
            }
            float exposure = orography(ground, WEST_APRON + col);
            runoff[row * width + col] = Math.clamp((aridLoad + 1.065f * wetLoad) * exposure, 0.025f, 2.6f);
        }
    }

    private static void loadRow(ControlBounds apron, int row, Source source, Sample sample, ControlHash hash,
            float[] relief, float[] arid, float[] wet, ControlBounds bounds, byte[] biomes) {
        int z = apron.originZ + row * STEP;
        int siteRow = (z - bounds.originZ) / STEP, firstColumn = (bounds.originX - apron.originX) / STEP;
        boolean kept = biomes != null && z >= bounds.originZ && siteRow < bounds.height;
        for (int col = 0; col < apron.width; col++) {
            int x = apron.originX + col * STEP;
            sample.biome = null;
            source.sample(x, z, sample);
            if (sample.biome == null || !Float.isFinite(sample.temperature)
                || !Float.isFinite(sample.moisture) || !Float.isFinite(sample.heightAboveSea)) {
                throw new IllegalArgumentException("Invalid native runoff control at " + x + ", " + z);
            }
            float h = Math.max(0f, sample.heightAboveSea);
            relief[col] = h;
            hash.putFloat(sample.temperature);
            hash.putFloat(sample.moisture);
            hash.putFloat(h);
            hash.putInt(sample.biome.id);
            if (kept && col >= firstColumn && col < firstColumn + bounds.width) {
                biomes[siteRow * bounds.width + col - firstColumn] = (byte) sample.biome.id;
            }

            float moisture = Math.clamp((sample.moisture + 0.70f) / 1.35f, 0f, 1f);
            arid[col] = 0f;
            wet[col] = 0f;
            switch (sample.biome) {
                case DESERT -> arid[col] = 0.035f + 0.030f * moisture;
                case SAVANNA -> arid[col] = 0.23f + 0.29f * moisture;
                default -> {
                    float hot = Math.clamp((sample.temperature - 0.05f) / 0.73f, 0f, 1f);
                    float dry = 1f - moisture;
                    wet[col] = (0.25f + 1.75f * moisture) * (1f - 0.15f * hot * (dry * dry));
                }
            }
        }
    }

    private static void filterLoadX(float[] source, float[] filtered) {
        for (int col = 0; col < filtered.length; col++) {
            int first = col + WEST_APRON - LOAD_RADIUS;
            float sum = 0f;
            for (int tap = 0; tap < LOAD_KERNEL.length; tap++) sum += LOAD_KERNEL[tap] * source[first + tap];
            filtered[col] = sum;
        }
    }

    private static void smoothRelief(float[][] relief, int row, float[] reliefZ, float[] ground) {
        for (int col = 0; col < reliefZ.length; col++) {
            float sum = 0f;
            for (int tap = 0; tap < RELIEF_KERNEL.length; tap++) {
                int sourceRow = (row - RELIEF_RADIUS + tap) % relief.length;
                sum += RELIEF_KERNEL[tap] * relief[sourceRow][col];
            }
            reliefZ[col] = sum;
        }
        for (int col = RELIEF_RADIUS; col < ground.length - RELIEF_RADIUS; col++) {
            float sum = 0f;
            for (int tap = 0; tap < RELIEF_KERNEL.length; tap++) {
                sum += RELIEF_KERNEL[tap] * reliefZ[col - RELIEF_RADIUS + tap];
            }
            ground[col] = sum;
        }
    }

    private static float orography(float[] ground, int column) {
        float here = ground[column];
        float lift = Math.clamp((here - ground[column - 256 / STEP]) / 48f, 0f, 1f);
        float shelter = 0f;
        for (int distance : SHADOW_DISTANCES) {
            shelter = Math.max(shelter, ground[column - distance / STEP] - here - 0.022f * distance);
        }
        float exponential = (float) StrictMath.exp(-shelter / 52f);
        return 1f + 0.10f * lift - 0.18f * (1f - exponential);
    }

    /** As the sampler below, on the calling thread alone. */
    public Sampled sample(double originX, double originZ, double spacing, int width, int height, SolveControl control) {
        return sample(originX, originZ, spacing, width, height, control, null);
    }

    /**
     * Bilinear evaluation and weight provenance for one solve lattice.
     *
     * @param spacing blocks between two nodes
     * @param workers evaluate the rows; null for the calling thread
     */
    public Sampled sample(double originX, double originZ, double spacing, int width, int height, SolveControl control,
                          RowParallel workers) {
        Axis x = Axis.of(originX, spacing, width);
        Axis z = Axis.of(originZ, spacing, height);
        if (x.origin < bounds.originX || z.origin < bounds.originZ
            || (long) x.at(x.size - 1) - bounds.originX > (long) (bounds.width - 1) * STEP
            || (long) z.at(z.size - 1) - bounds.originZ > (long) (bounds.height - 1) * STEP) {
            throw new IllegalArgumentException("Insufficient climate runoff control apron for the solve lattice");
        }

        ControlHash hash = new ControlHash("runoff-weights/v1", PROFILE);
        hash.putAxes(x.origin, z.origin, x.spacing, width, height);
        int[] leftColumn = new int[width];
        double[] fractionX = new double[width];
        for (int col = 0; col < width; col++) {
            long offset = (long) x.at(col) - bounds.originX;
            leftColumn[col] = (int) (offset / STEP);
            fractionX[col] = (offset % STEP) / (double) STEP;
        }
        float[] weights = new float[Math.multiplyExact(width, height)];
        RowParallel.RowTask fill = (from, to) -> {
            for (int row = from; row < to; row++) {
                long offset = (long) z.at(row) - bounds.originZ;
                int front = (int) (offset / STEP);
                int next = Math.min(front + 1, bounds.height - 1);
                double v = (offset % STEP) / (double) STEP;
                int top = front * bounds.width;
                int bottom = next * bounds.width;
                for (int col = 0; col < width; col++) {
                    int left = leftColumn[col];
                    int right = Math.min(left + 1, bounds.width - 1);
                    weights[row * width + col] = interpolate(top, bottom, left, right, fractionX[col], v);
                }
            }
        };
        if (workers != null) workers.forRows(height, fill);
        for (int row = 0; row < height; row++) {
            control.check();
            if (workers == null) fill.run(row, row + 1);
            hash.putFloats(weights, row * width, width);
        }
        return new Sampled(weights, new Receipt(PROFILE, controlSha256, hash.finish()));
    }

    /** Same canonical field as the lattice sampler, evaluated only on admitted subgrid support. */
    public float weightAt(int x, int z) {
        long dx = (long) x - bounds.originX;
        long dz = (long) z - bounds.originZ;
        if (dx < 0 || dz < 0 || dx > (long) (bounds.width - 1) * STEP || dz > (long) (bounds.height - 1) * STEP) {
            throw new IllegalArgumentException("Insufficient climate runoff control apron at the working column");
        }
        int left = (int) (dx / STEP);
        int front = (int) (dz / STEP);
        int top = front * bounds.width;
        int bottom = Math.min(front + 1, bounds.height - 1) * bounds.width;
        return interpolate(top, bottom, left, Math.min(left + 1, bounds.width - 1),
            (dx % STEP) / (double) STEP, (dz % STEP) / (double) STEP);
    }

    /** Biome of the site nearest to a block, null where they were not kept. Outside the controls the nearest border answers. */
    Biome biomeAt(int x, int z) {
        if (biomes == null) return null;
        int column = Math.clamp(Math.round(((double) x - bounds.originX) / STEP), 0, bounds.width - 1);
        int row = Math.clamp(Math.round(((double) z - bounds.originZ) / STEP), 0, bounds.height - 1);
        return Biome.fromPinnedId(biomes[row * bounds.width + column]);
    }

    /** Fill consecutive unit-spaced columns. A row outside the control bounds leaves the destination untouched. */
    public boolean tryFillRow(int x, int z, float[] destination, int offset, int length) {
        Objects.checkFromIndexSize(offset, length, destination.length);
        if (length == 0) return true;
        long dx = (long) x - bounds.originX;
        long dz = (long) z - bounds.originZ;
        if (dx < 0 || dx + length - 1 > (long) (bounds.width - 1) * STEP
                || dz < 0 || dz > (long) (bounds.height - 1) * STEP) return false;
        int front = (int) (dz / STEP);
        int top = front * bounds.width;
        int bottom = Math.min(front + 1, bounds.height - 1) * bounds.width;
        double v = (dz % STEP) / (double) STEP;
        int left = (int) (dx / STEP), phase = (int) (dx % STEP);
        int end = offset + length;
        while (offset < end) {
            int right = Math.min(left + 1, bounds.width - 1);
            double west = controls[top + left] * (1.0 - v) + controls[bottom + left] * v;
            double east = controls[top + right] * (1.0 - v) + controls[bottom + right] * v;
            // The builder clamps binary32 controls to [0.025, 2.6], hence multiples of 2^-29.
            // Both unit-grid fractions are multiples of 1/64. All bilinear intermediates here
            // and in interpolate() are therefore multiples of 2^-41 with magnitude below 4,
            // exact in binary64. The final float conversion is the same sole rounding step.
            double step = (east - west) / STEP;
            double weight = west + phase * step;
            int stop = offset + Math.min(end - offset, STEP - phase);
            for (; offset < stop; offset++, weight += step) destination[offset] = (float) weight;
            left++;
            phase = 0;
        }
        return true;
    }

    private float interpolate(int top, int bottom, int left, int right, double u, double v) {
        double north = controls[top + left] * (1.0 - u) + controls[top + right] * u;
        double south = controls[bottom + left] * (1.0 - u) + controls[bottom + right] * u;
        return (float) (north * (1.0 - v) + south * v);
    }

    public static final class Sampled {
        private final float[] weights;
        private final Receipt receipt;

        private Sampled(float[] weights, Receipt receipt) {
            this.weights = weights;
            this.receipt = receipt;
        }

        /** Solver-owned array. The receipt describes the environmental weights before ownership is applied. */
        float[] weights() {
            return weights;
        }

        public float weight(int node) {
            return weights[node];
        }

        public Receipt receipt() {
            return receipt;
        }
    }

    public record Receipt(RunoffProfile profile, String controlSha256, String weightSha256) {
        public String bindSampledInput(String originalSha256) {
            return bind("runoff-sampled-input/v1", originalSha256);
        }

        public String bindDriverControls(String originalSha256) {
            return bind("runoff-driver-input/v1", originalSha256);
        }

        private String bind(String domain, String originalSha256) {
            ControlHash hash = new ControlHash(domain, profile);
            hash.putSha256(originalSha256);
            hash.putSha256(controlSha256);
            hash.putSha256(weightSha256);
            return hash.finish();
        }
    }

    static MessageDigest sha256() {
        try {
            return MessageDigest.getInstance("SHA-256");
        } catch (NoSuchAlgorithmException ex) {
            throw new IllegalStateException(ex);
        }
    }

    static byte[] sha256Bytes(String value) {
        if (value == null || !value.matches("[0-9a-f]{64}")) {
            throw new IllegalArgumentException("Expected canonical SHA-256");
        }
        return HexFormat.of().parseHex(value);
    }

    /** Canonical big-endian hash preimages, buffered independently of the lattice size. */
    private static final class ControlHash {
        private final MessageDigest digest = sha256();
        private final ByteBuffer buffer = ByteBuffer.allocate(8192);

        ControlHash(String domain, RunoffProfile profile) {
            putString(DOMAIN + domain);
            putString(Objects.requireNonNull(profile).getSerializedName());
        }

        void putAxes(int x, int z, int step, int width, int height) {
            putInt(x);
            putInt(z);
            putInt(step);
            putInt(width);
            putInt(height);
        }

        void putFloat(float value) {
            putInt(Float.floatToRawIntBits(value));
        }

        void putFloats(float[] values, int from, int count) {
            while (count > 0) {
                if (buffer.remaining() < Float.BYTES) flush();
                int run = Math.min(count, buffer.remaining() / Float.BYTES);
                buffer.asFloatBuffer().put(values, from, run);
                buffer.position(buffer.position() + run * Float.BYTES);
                from += run;
                count -= run;
            }
        }

        void putLong(long value) {
            if (buffer.remaining() < Long.BYTES) flush();
            buffer.putLong(value);
        }

        void putInt(int value) {
            if (buffer.remaining() < Integer.BYTES) flush();
            buffer.putInt(value);
        }

        void putString(String value) {
            byte[] bytes = value.getBytes(StandardCharsets.UTF_8);
            putInt(bytes.length);
            flush();
            digest.update(bytes);
        }

        void putSha256(String value) {
            flush();
            digest.update(sha256Bytes(value));
        }

        private void flush() {
            digest.update(buffer.array(), 0, buffer.position());
            buffer.clear();
        }

        String finish() {
            flush();
            return HexFormat.of().formatHex(digest.digest());
        }
    }
}
