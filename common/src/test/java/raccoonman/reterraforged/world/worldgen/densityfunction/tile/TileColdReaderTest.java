package raccoonman.reterraforged.world.worldgen.densityfunction.tile;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertSame;

import java.util.Arrays;

import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import raccoonman.reterraforged.concurrent.SimpleResource;
import raccoonman.reterraforged.world.worldgen.cell.Cell;

class TileColdReaderTest {
    @ParameterizedTest
    @CsvSource({
            "-1024,-1024",    // -16384 blocks on both axes, at the lower tile boundary
            "4095,3071",      // far northeast at the upper tile boundary
            "-2049,2048",
            "2048,-2049"
    })
    void coldReaderUsesWorldCoordinatesAndTileRelativeCells(int chunkX, int chunkZ) {
        int factor = 2;
        int border = 1;
        Size blockSize = Size.blocks(factor, border);
        Size chunkSize = Size.chunks(factor, border);
        Cell[] backing = new Cell[blockSize.arraySize()];
        Arrays.setAll(backing, index -> new Cell());
        Tile tile = new Tile(chunkX >> factor, chunkZ >> factor, factor, border, blockSize, chunkSize,
                new SimpleResource<>(backing, ignored -> {}),
                new SimpleResource<>(new Tile.Chunk[chunkSize.arraySize()], ignored -> {}));

        // Seed the cells first. No writer has made the chunk handle.
        Tile.Chunk reader = tile.getChunkReader(chunkX, chunkZ);
        assertEquals(chunkX, reader.getChunkX(), "cold reader world chunk X");
        assertEquals(chunkZ, reader.getChunkZ(), "cold reader world chunk Z");
        assertEquals(chunkX << 4, reader.getBlockX(), "cold reader world block X");
        assertEquals(chunkZ << 4, reader.getBlockZ(), "cold reader world block Z");
        for (int dz = 0; dz < 16; dz++) {
            for (int dx = 0; dx < 16; dx++) {
                int x = (chunkX << 4) + dx;
                int z = (chunkZ << 4) + dz;
                assertSame(tile.lookup(x, z), reader.getCell(x, z), "cold reader tile-relative cell");
            }
        }
        assertSame(reader, tile.getChunkWriter(border + chunkSize.mask(chunkX), border + chunkSize.mask(chunkZ)),
                "reader and writer use the same slot");
    }
}
