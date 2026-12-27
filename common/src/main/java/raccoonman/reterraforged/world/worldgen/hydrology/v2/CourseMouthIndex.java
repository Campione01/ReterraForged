package raccoonman.reterraforged.world.worldgen.hydrology.v2;

/** Only the end point goes in the index. The query includes the reach of the largest delta. */
final class CourseMouthIndex {
    private record Mouth(double x, double z, Mouth next) {}

    private final Mouth[] heads;
    private int size;

    CourseMouthIndex(int rivers) {
        heads = new Mouth[Math.max(1, rivers)];
    }

    static long bytes(int rivers) {
        return 32L + AdaptiveLeaves.arrayBytes(8L * Math.max(1, rivers)) + 48L * rivers;
    }

    private static int cell(double coordinate) {
        return (int) Math.floor(coordinate / DeltaMouths.FARTHEST);
    }

    private int bucket(int x, int z) {
        return Math.floorMod(PlanformGeometry.Grid.hash(x, z), heads.length);
    }

    void add(double x, double z) {
        int at = bucket(cell(x), cell(z));
        heads[at] = new Mouth(x, z, heads[at]);
        size++;
    }

    int size() { return size; }

    boolean covers(double x, double z, double need) {
        if (size == 0) return false;
        double reach = DeltaMouths.FARTHEST + need;
        int x0 = cell(x - reach), x1 = cell(x + reach), z0 = cell(z - reach), z1 = cell(z + reach);
        for (int j = z0; j <= z1; j++) for (int i = x0; i <= x1; i++) {
            for (Mouth m = heads[bucket(i, j)]; m != null; m = m.next) {
                if (Math.hypot(x - m.x, z - m.z) < reach) return true;
            }
        }
        return false;
    }
}
