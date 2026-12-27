package raccoonman.reterraforged.world.worldgen.hydrology.v2;

import java.util.Arrays;

/** A constant-width former channel opening west. Its water cuts through the bank at a fractional height. */
public final class DrawnLoop {
    private DrawnLoop() {}

    public static FluvialReader reader(boolean surface, boolean plants) {
        var ground = GateFixtures.flatForm(0, null, 0, 0);
        var net = ChannelNetwork.loopGeometry(new ChannelNetwork.Parameters());
        var parent = new ChannelNetwork.Stream();
        parent.x = new double[] {4, 4};
        parent.z = new double[] {12, 116};
        parent.water = new double[] {74, 74};
        parent.bed = new double[] {71, 71};
        parent.width = new double[] {8, 8};
        parent.reaches = new int[] {0};
        net.reaches.add(new ChannelNetwork.Reach());
        net.streams.add(parent);

        var loop = new Planform.Relict();
        loop.kind = Planform.OXBOW;
        loop.x = new double[] {16, 72, 89, 96, 89, 72, 16};
        loop.z = new double[] {40, 40, 47, 64, 81, 88, 88};
        loop.width = new double[loop.x.length];
        loop.depth = new double[loop.x.length];
        Arrays.fill(loop.width, 8);
        Arrays.fill(loop.depth, 2);
        loop.level = 74.625;
        net.relicts.add(loop);

        var grid = new Lattice(128, 128, 1);
        var empty = new float[grid.size];
        var state = new ErosionState(grid, empty, new byte[grid.size], empty, empty, 40);
        var read = ground.header.read.copy();
        read.riverTable = true;
        var v = ChannelVectors.build(net, state, read, 0, 0);
        return GateFixtures.readerWith(ground, v.withTable(RiverTable.neutral(v, 1)),
            "riverTable", "1", "riverSurface", surface ? "1" : "0", "riverPlants", plants ? "1" : "0");
    }
}
