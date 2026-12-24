package raccoonman.reterraforged.world.worldgen.hydrology.v2;

import java.lang.reflect.Array;
import java.lang.reflect.Modifier;
import java.util.ArrayList;
import java.util.BitSet;
import java.util.Collections;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;

/** The arrays that objects of the solver reach through their fields, each once, with the way to them. */
final class HeldArrays {
    /** Objects with an account of their own: the settled routes, the graph and the material rows. */
    private static final Set<Class<?>> APART = Set.of(Lattice.class, FlowRouting.class, AdaptiveMaterialRouting.class,
        EpochDrainage.SaddleRows.class, ValleyGradeProjection.Pending.class, HydrologyInput.class);
    private final Set<Object> seen = Collections.newSetFromMap(new IdentityHashMap<>());
    private final Map<String, Long> bytes = new TreeMap<>();
    private record Column(int length, long bytes) {}
    private final List<Column> arrays = new ArrayList<>();

    /** {@code known} are arrays or objects that somebody else counts. */
    HeldArrays(Object... known) {
        for (Object value : known) if (value != null) seen.add(value);
    }

    HeldArrays from(Object... roots) {
        for (Object root : roots) visit(root.getClass().getSimpleName(), root);
        return this;
    }

    long bytes() { return bytes.values().stream().mapToLong(Long::longValue).sum(); }

    /** Bytes of the arrays with an entry for each of {@code nodes} nodes. */
    long columns(int nodes) { return arrays.stream().filter(array -> array.length == nodes).mapToLong(Column::bytes).sum(); }

    /** What regions of this kind leave empty behind the arrays, or behind those of {@link #columns}. */
    long ends(HeapRegions regions) { return arrays.stream().mapToLong(array -> regions.end(array.bytes)).sum(); }

    long ends(HeapRegions regions, int nodes) {
        return arrays.stream().filter(array -> array.length == nodes).mapToLong(array -> regions.end(array.bytes)).sum();
    }

    static Object field(Object owner, String name) {
        try {
            var field = owner.getClass().getDeclaredField(name);
            field.setAccessible(true);
            return field.get(owner);
        } catch (ReflectiveOperationException failure) {
            throw new AssertionError(failure);
        }
    }

    @Override public String toString() { return bytes.toString(); }

    private void visit(String path, Object value) {
        if (value == null || value instanceof Enum || value instanceof SolveControl || !seen.add(value)) return;
        var type = value.getClass();
        if (value instanceof BitSet bits) bytes.merge(path, (long) bits.size() / Byte.SIZE, Long::sum);
        else if (value instanceof Object[] elements) for (Object element : elements) visit(path, element);
        else if (type.isArray()) {
            int length = Array.getLength(value);
            long size = (long) length * width(type.getComponentType());
            bytes.merge(path, size, Long::sum);
            arrays.add(new Column(length, size));
        } else if (type.getPackage() == HeldArrays.class.getPackage() && !type.isHidden() && !APART.contains(type)) {
            for (Class<?> level = type; level != Object.class; level = level.getSuperclass()) {
                for (var field : level.getDeclaredFields()) {
                    if (Modifier.isStatic(field.getModifiers()) || field.getType().isPrimitive()) continue;
                    field.setAccessible(true);
                    try {
                        visit(path + "." + field.getName(), field.get(value));
                    } catch (IllegalAccessException failure) {
                        throw new AssertionError(failure);
                    }
                }
            }
        }
    }

    private static int width(Class<?> component) {
        if (component == boolean.class || component == byte.class) return 1;
        if (component == short.class || component == char.class) return 2;
        return component == int.class || component == float.class ? 4 : 8;
    }
}
