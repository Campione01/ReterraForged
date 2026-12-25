package raccoonman.reterraforged.mixin;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.InputStream;
import java.util.List;
import java.util.stream.Stream;

import org.junit.jupiter.api.Test;
import org.objectweb.asm.ClassReader;
import org.objectweb.asm.tree.AnnotationNode;
import org.objectweb.asm.tree.ClassNode;
import org.objectweb.asm.tree.MethodInsnNode;
import org.objectweb.asm.tree.MethodNode;

/** Bytecode-level contracts for the two opt-in hooks; avoids requiring a live server region. */
class WorldgenOptimizationMixinShapeTest {
    @Test
    void regionCacheWrapsWholeLookupAndChecksOption() throws Exception {
        ClassNode mixin = read("raccoonman/reterraforged/mixin/MixinWorldGenRegionCache");
        assertTrue(mixin.fields.stream().anyMatch(field -> field.name.contains("last") && field.desc.contains("RegionChunkMemo")));
        MethodNode lookup = mixin.methods.stream().filter(method -> method.name.contains("lookup")).findFirst().orElseThrow();
        assertWrapsMethod(lookup);
        assertCallsOption(lookup, "regionCache");
    }

    @Test
    void batchHeightmapsPreservesPartialFillsAndPrimesFullFill() throws Exception {
        ClassNode mixin = read("raccoonman/reterraforged/mixin/MixinNoiseBasedChunkGeneratorHeightmaps");
        MethodNode select = mixin.methods.stream().filter(method -> method.name.contains("selectBatch")).findFirst().orElseThrow();
        assertInjects(select, "HEAD");
        assertCallsOption(select, "batchHeightmaps");
        assertTrue(instructions(select).stream().anyMatch(call -> call.owner.equals("net/minecraft/world/level/chunk/UpgradeData") && call.name.equals("isEmpty")));

        MethodNode update = mixin.methods.stream().filter(method -> method.name.contains("update")).findFirst().orElseThrow();
        assertTrue(instructions(update).stream().anyMatch(call -> call.owner.equals("net/minecraft/world/level/levelgen/Heightmap") && call.name.equals("update")));
        MethodNode prime = mixin.methods.stream().filter(method -> method.name.contains("prime")).findFirst().orElseThrow();
        assertInjects(prime, "RETURN");
        assertTrue(instructions(prime).stream().anyMatch(call -> call.owner.equals("net/minecraft/world/level/levelgen/Heightmap") && call.name.equals("primeHeightmaps")));
    }

    private static void assertInjects(MethodNode method, String atValue) {
        AnnotationNode inject = Stream.concat(annotations(method.visibleAnnotations), annotations(method.invisibleAnnotations))
                .filter(annotation -> annotation.desc.endsWith("/Inject;")).findFirst().orElseThrow();
        Object at = value(inject, "at");
        AnnotationNode point = at instanceof List<?> points ? (AnnotationNode) points.getFirst() : (AnnotationNode) at;
        assertEquals(atValue, value(point, "value"));
    }

    private static void assertWrapsMethod(MethodNode method) {
        AnnotationNode wrap = Stream.concat(annotations(method.visibleAnnotations), annotations(method.invisibleAnnotations))
                .filter(annotation -> annotation.desc.endsWith("/WrapMethod;")).findFirst().orElseThrow();
        assertEquals("getChunk(IILnet/minecraft/world/level/chunk/status/ChunkStatus;Z)Lnet/minecraft/world/level/chunk/ChunkAccess;", value(wrap, "method"));
    }

    private static void assertCallsOption(MethodNode method, String name) {
        assertTrue(instructions(method).stream().anyMatch(call -> call.owner.equals("raccoonman/reterraforged/config/WorldgenOptions") && call.name.equals(name)));
    }

    private static List<MethodInsnNode> instructions(MethodNode method) {
        return java.util.Arrays.stream(method.instructions.toArray()).filter(MethodInsnNode.class::isInstance).map(MethodInsnNode.class::cast).toList();
    }

    private static ClassNode read(String name) throws Exception {
        try (InputStream input = WorldgenOptimizationMixinShapeTest.class.getClassLoader().getResourceAsStream(name + ".class")) {
            if (input == null) throw new AssertionError(name);
            ClassNode node = new ClassNode();
            new ClassReader(input).accept(node, ClassReader.SKIP_DEBUG | ClassReader.SKIP_FRAMES);
            return node;
        }
    }

    private static Stream<AnnotationNode> annotations(List<AnnotationNode> all) { return all == null ? Stream.empty() : all.stream(); }
    private static Object value(AnnotationNode node, String key) { int i = node.values.indexOf(key); return i < 0 ? null : node.values.get(i + 1); }
}
