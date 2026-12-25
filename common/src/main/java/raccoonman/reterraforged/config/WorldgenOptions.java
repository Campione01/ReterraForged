package raccoonman.reterraforged.config;

/** Fixed for the lifetime of a JVM so a benchmark cannot switch algorithms during generation. */
public final class WorldgenOptions {
    private static final boolean ENABLED = Boolean.parseBoolean(System.getProperty("rtf.worldgen.optimizations", "true"));
    private static final boolean POINT = enabled("pointCache");
    private static final boolean CLIMATE = enabled("climateCache");
    private static final boolean REGION = enabled("regionCache");
    private static final boolean BATCH = enabled("batchHeightmaps");

    private WorldgenOptions() {}

    private static boolean enabled(String name) {
        return ENABLED && Boolean.parseBoolean(System.getProperty("rtf.worldgen." + name, "true"));
    }

    public static boolean pointCache() { return POINT; }
    public static boolean climateCache() { return CLIMATE; }
    public static boolean regionCache() { return REGION; }
    public static boolean batchHeightmaps() { return BATCH; }

    public static String summary() {
        return "pointCache=" + POINT + " climateCache=" + CLIMATE + " regionCache=" + REGION + " batchHeightmaps=" + BATCH;
    }
}
