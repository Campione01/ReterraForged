package raccoonman.reterraforged.world.worldgen.hydrology.v2;

import java.util.List;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

class AdaptivePackedBoundsTest {
    @Test void emptySurveyIsChargedUntilNormalized() {
        var empty = new LakeShoreRefinement(List.of());
        assertEquals(64, LakeShoreRefinement.actualShoreBytes(empty));
        assertEquals(64, LakeShoreRefinement.aprioriShoreBytes(0, 1));
        assertEquals(0, LakeShoreRefinement.actualShoreBytes(null));
        assertSame(AdaptiveFacts.EMPTY, AdaptiveFacts.of(empty, List.of(), null));
    }

    private static BlockFacts.Column row() {
        return new BlockFacts.Column(0, 0, 4, Round6Contracts.NO_Y, Round6Contracts.WetKind.DRY,
            Round6Contracts.Material.BASE, 0, Round6Contracts.NO_KEY, false, Round6Contracts.NO_KEY, null, List.of());
    }

    @Test void ordinaryPackedColumnKeepsTheDirectoryAndPage() {
        var block = BlockFacts.of(List.of(row()));
        assertEquals(960, block.bytes());
        assertEquals(960, AdaptiveFacts.actualBlockBytes(block));
        assertEquals(1040, AdaptiveFacts.EMPTY.withBlockFacts(block).bytes());
    }

    @Test void nestedBlockLengthRejectsOverflowBeforeAllocatingTheRow() throws ReflectiveOperationException {
        // Simulate the final append without materializing an impossible preceding payload.
        try (var writer = new BlockFacts.Packer(1, BlockCompositionAssembly.Lease.none(), "overflow")) {
            var position = BlockFacts.Packer.class.getDeclaredField("position");
            position.setAccessible(true);
            position.setLong(writer, Long.MAX_VALUE - (1L << 34) + 1);
            assertThrows(ArithmeticException.class, () -> writer.begin(row(), 8, 1_010_580_529));
        }
        var facts = AdaptiveFacts.EMPTY.withBlockFacts(BlockFacts.of(List.of(row())));
        assertEquals(16 + 8 + 4 + 47, AdaptiveFacts.actualEncodedBytes(facts));
        assertEquals(facts.encode().length, facts.encodedBytes());
    }
}
