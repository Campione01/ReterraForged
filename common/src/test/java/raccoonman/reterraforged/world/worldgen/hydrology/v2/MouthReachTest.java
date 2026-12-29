package raccoonman.reterraforged.world.worldgen.hydrology.v2;

import java.util.Arrays;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

class MouthReachTest {
    @Test void theBackOfTheThroatDiskCanRestOnTheRiversCap() {
        var lattice = new Lattice(101, 101, 1);
        var ground = new float[lattice.size];
        var kind = new byte[lattice.size];
        var driver = new float[lattice.size];
        Arrays.fill(driver, 1);
        for (int i = 0; i < kind.length; i++) {
            int x = i % lattice.width - 40, z = i / lattice.width - 50;
            boolean sea = x >= 16 || x >= 0 && Math.abs(z) < 4;
            ground[i] = sea ? 59 : 65;
            kind[i] = sea ? HydrologyInput.OCEAN : HydrologyInput.LAND;
        }
        var state = new ErosionState(lattice, ground, kind, driver, driver, 62);
        state.mouthKinds(kind);
        assertTrue(MouthReach.open(state, MouthReach.ocean(state), 40, 50, 36));
    }

    @Test void unmarkedFixedLandSeparatesThePondFromTheOceanInQuick() {
        var lattice = new Lattice(21, 21, 8);
        var ground = new float[lattice.size];
        var kind = new byte[lattice.size];
        var driver = new float[lattice.size];
        Arrays.fill(driver, 1);
        Arrays.fill(ground, 61);
        for (int i = 0; i < kind.length; i++) {
            if (Math.max(Math.abs(i % 21 - 10), Math.abs(i / 21 - 10)) == 6) {
                kind[i] = HydrologyInput.UNOWNED_LAND;
                ground[i] = 63;
            }
        }
        var state = new ErosionState(lattice, ground, new byte[lattice.size], driver, driver, 62);
        for (int i = 0; i < kind.length; i++) state.makeFixedOutlet(i, Math.max(62, ground[i]));
        state.mouthKinds(kind);
        assertFalse(state.hasBand());
        assertFalse(MouthReach.open(state, MouthReach.ocean(state), 80, 80, 24));
    }

    @Test void aLowFixedLandBandCannotOpenTheNetworkToADifferentSea() {
        var lattice = new Lattice(21, 21, 8);
        var ground = new float[lattice.size];
        var kind = new byte[lattice.size];
        var owned = new byte[lattice.size];
        var driver = new float[lattice.size];
        Arrays.fill(driver, 1);
        for (int i = 0; i < ground.length; i++) {
            boolean sea = i % lattice.width > 10;
            if (sea) owned[i] = 1;
            ground[i] = sea ? 61 : 62.005f;
            kind[i] = sea ? HydrologyInput.OCEAN : HydrologyInput.FOREIGN_LAND;
        }
        var state = new ErosionState(lattice, ground, new byte[lattice.size], driver, driver, 62);
        for (int i = 0; i < kind.length; i++) if (kind[i] != HydrologyInput.OCEAN) state.makeBandOutlet(i, ground[i]);
        state.mouthKinds(kind);
        var in = new HydrologyInput(0, 0, 8, 21, 21, 62, ground, kind, owned, driver, driver,
            ErosionParameters.builder().build(), new ChannelNetwork.Parameters(), new ReadParameters(), SolveControl.NONE);
        var network = MouthReach.ocean(state);
        var writer = DeltaMouths.openSea(kind, 21, 21);
        assertEquals(writer, network);
        assertFalse(network.get(10 * 21 + 10));
        assertFalse(MouthReach.open(state, network, 78, 80, 12));
        assertFalse(MouthReach.open(in, writer, 78, 80, 12));
    }

    @Test void aThirdWidthThroatCanTurnTwoCorners() {
        var lattice = new Lattice(101, 101, 1);
        var ground = new float[lattice.size];
        var land = new byte[lattice.size];
        var driver = new float[lattice.size];
        Arrays.fill(driver, 1);
        for (int i = 0; i < ground.length; i++) {
            int x = i % lattice.width - 30, z = i / lattice.width - 30;
            boolean wet = x >= 9 && z <= 26 && (x <= 23 && z >= -7 || z >= 12);
            ground[i] = wet ? 58 : 63;
            land[i] = (byte) (wet ? 0 : 1);
        }
        var state = new ErosionState(lattice, ground, land, driver, driver, 62);
        state.mouthKinds(land);
        assertTrue(MouthReach.open(state, MouthReach.ocean(state), 30, 30, 36));
    }

    @Test void aShortExtensionAcrossAPoolDoesNotProveASeaOpening() {
        var lattice = new Lattice(81, 81, 1);
        var ground = new float[lattice.size];
        var land = new byte[lattice.size];
        var driver = new float[lattice.size];
        Arrays.fill(driver, 1);
        for (int i = 0; i < ground.length; i++) {
            int x = i % lattice.width, z = i / lattice.width;
            boolean wet = x >= 64 || Math.hypot(x - 32, z - 40) < 6;
            ground[i] = wet ? 58 : 63;
            land[i] = (byte) (wet ? 0 : 1);
        }
        var state = new ErosionState(lattice, ground, land, driver, driver, 62);
        state.mouthKinds(land);
        var ocean = MouthReach.ocean(state);
        assertFalse(MouthReach.open(state, ocean, 32, 40, 15));
        assertFalse(MouthReach.open(state, ocean, 35, 40, 15));
        assertTrue(MouthReach.open(state, ocean, 64, 40, 15));
    }
}
