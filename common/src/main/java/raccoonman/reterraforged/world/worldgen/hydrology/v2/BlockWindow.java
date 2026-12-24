package raccoonman.reterraforged.world.worldgen.hydrology.v2;

/** Canonical signed block columns for affected windows and sparse block edits. */
record BlockWindow(int x0, int z0, int width, int height) {
    BlockWindow {
        if (width <= 0 || height <= 0 || (long) width * height > Integer.MAX_VALUE
                || (long) x0 + width - 1 > Integer.MAX_VALUE || (long) z0 + height - 1 > Integer.MAX_VALUE) {
            throw new IllegalArgumentException("Invalid block window");
        }
    }

    int size() { return width * height; }
    int x(int i) { return x0 + i % width; }
    int z(int i) { return z0 + i / width; }

    int at(int x, int z) {
        long u = (long) x - x0, v = (long) z - z0;
        return u < 0 || u >= width || v < 0 || v >= height ? -1 : (int) v * width + (int) u;
    }

    int neighbor(int at, int direction) {
        return switch (direction) {
            case 0 -> at >= width ? at - width : -1;
            case 1 -> at % width > 0 ? at - 1 : -1;
            case 2 -> at % width + 1 < width ? at + 1 : -1;
            case 3 -> at < size() - width ? at + width : -1;
            default -> throw new IndexOutOfBoundsException(direction);
        };
    }

    static long key(int x, int z) {
        return ((long) z << 32) | Integer.toUnsignedLong(x ^ Integer.MIN_VALUE);
    }

    static int x(long key) { return (int) key ^ Integer.MIN_VALUE; }
    static int z(long key) { return (int) (key >> 32); }
}

