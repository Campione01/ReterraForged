package raccoonman.reterraforged.world.worldgen.hydrology.current;

import static org.junit.jupiter.api.Assertions.*;

import org.junit.jupiter.api.Test;
import raccoonman.reterraforged.world.worldgen.cell.Cell;

class ChunkCurrentTest {
    @Test
    void axesAndMagnitudeAreEncoded() {
        byte east = ChunkCurrent.pack(1, 0, 1);
        byte north = ChunkCurrent.pack(0, -1, 0.4);
        assertEquals(1, ChunkCurrent.x(east), 1e-9);
        assertEquals(-1, ChunkCurrent.z(north), 1e-9);
        assertEquals(3.0 / 7, ChunkCurrent.strength(north));
        assertEquals(0, ChunkCurrent.pack(0, 0, 1));
        assertEquals(0, ChunkCurrent.pack(1, 0, Double.NaN));
    }

    @Test
    void roundTripIsImmutableAndSignedAtNegativeChunkEdges() {
        byte[] directions = new byte[ChunkCurrent.COLUMNS];
        byte east = ChunkCurrent.pack(1, 0, 1);
        directions[ChunkCurrent.index(-1, -1)] = east;
        directions[ChunkCurrent.index(-16, -16)] = east;
        ChunkCurrent first = ChunkCurrent.settle(directions, i -> i == 255 ? -320 : 1024);
        byte[] bytes = first.encode();
        ChunkCurrent second = ChunkCurrent.decode(bytes);
        bytes[1] = 0;
        assertEquals(east, second.flow(0));
        assertEquals(-320, second.surface(255));
        assertEquals(1024, second.surface(0));
        assertEquals(ChunkCurrent.NO_SURFACE, second.surface(1));
        assertArrayEquals(first.encode(), second.encode());
    }

    @Test
    void absentWaterAndMalformedDataDoNotProduceCurrents() {
        byte[] directions = new byte[ChunkCurrent.COLUMNS];
        directions[255] = ChunkCurrent.pack(1, 0, 1);
        assertTrue(ChunkCurrent.settle(directions, i -> ChunkCurrent.NO_SURFACE).isEmpty());
        var current = ChunkCurrent.settle(directions, i -> 42);
        byte[] bytes = current.encode();
        bytes[2] = 1;
        assertTrue(ChunkCurrent.decode(bytes).isEmpty());
        bytes[2] = 0;
        bytes[0] = 2;
        assertTrue(ChunkCurrent.decode(bytes).isEmpty());
        assertTrue(ChunkCurrent.decode(new byte[ChunkCurrent.BYTES + 1]).isEmpty());
    }

    @Test
    void upstreamPaddlingAndFastDownstreamMotionKeepVanillaMovement() {
        byte east = ChunkCurrent.pack(1, 0, 1);
        assertTrue(CurrentHooks.paddlingUpstream(east, -1, 0));
        assertFalse(CurrentHooks.paddlingUpstream(east, 1, 0));
        assertEquals(0.3, CurrentHooks.stepLift(east, true, true, true), 1e-9);
        assertEquals(0, CurrentHooks.stepLift(east, false, true, true));
        assertEquals(0, CurrentHooks.stepLift(east, true, false, true));
        assertEquals(0, CurrentHooks.stepLift(east, true, true, false));
        assertEquals(0, CurrentHooks.stepLift((byte) 0, true, true, true));
        assertEquals(0, CurrentHooks.push(east, 0, 0, -1, 0));
        assertEquals(0, CurrentHooks.push(east, 0.1, 0, 1, 0));
        assertEquals(0, CurrentHooks.push((byte)0, 0, 0, 0, 0));
        assertEquals(0.008, CurrentHooks.push(east, 0, 0, 0, 0), 1e-9);
        assertEquals(0.005, CurrentHooks.push(east, 0.06, 0, 0, 0), 1e-9);
    }

    @Test
    void pooledCellsCopyAndClearPresentationData() {
        var source = new Cell();
        var target = new Cell();
        source.fluvialCurrent = ChunkCurrent.pack(1, 0, 1);
        target.copyFrom(source);
        assertEquals(source.fluvialCurrent, target.fluvialCurrent);
        assertEquals(0, target.reset().fluvialCurrent);
    }
}
