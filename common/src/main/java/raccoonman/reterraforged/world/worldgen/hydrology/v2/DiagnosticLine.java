package raccoonman.reterraforged.world.worldgen.hydrology.v2;

/**
 * Writes one diagnostic line to stderr. A line built with {@code +} at its call site makes C2 inline the number
 * formatting of every operand into the caller: over 11,000 bytecodes and more than 100 MB of compiler memory for one hot method.
 */
final class DiagnosticLine {
    private DiagnosticLine() {}

    /** @param parts the pieces of the line in order, each written as {@code String.valueOf} gives it; null prints "null" */
    static void print(Object... parts) {
        System.err.println(join(parts));
    }

    static String join(Object... parts) {
        var line = new StringBuilder();
        for (Object part : parts) line.append(part);
        return line.toString();
    }
}
