package raccoonman.reterraforged.world.worldgen.hydrology.v2;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

final class D288BMaterialGrid implements Round6Contracts.Topology, Round6Contracts.Proposal, Round6Contracts.DriverFields {
    final Lattice lattice;
    final float[] rock, loose, supply;
    final double[] area, support, mobile;
    final boolean[] owned, mask;
    final long[] basin;
    final int[] receiver;
    int[] order = {};
    int epoch;
    Round6Contracts.Stage stage;
    final TestLedger book = new TestLedger();

    D288BMaterialGrid(int width, int height, double spacing) {
        lattice = new Lattice(width, height, spacing);
        int n = lattice.size;
        rock = new float[n];
        loose = new float[n];
        supply = new float[n];
        area = new double[n];
        support = new double[n];
        mobile = new double[n];
        owned = new boolean[n];
        mask = new boolean[n];
        basin = new long[n];
        receiver = new int[n];
        Arrays.fill(support, lattice.cellArea());
        Arrays.fill(owned, true);
        Arrays.fill(receiver, Round6Contracts.NO_NODE);
        Arrays.fill(supply, 0.5f);
    }

    @Override public Round6Contracts.EpochKey key() { return new Round6Contracts.EpochKey("b-test", 30, epoch); }
    @Override public int nodeCount() { return lattice.size; }
    @Override public long nodeKey(int node) { return node; }
    @Override public double x(int node) { return (node % lattice.width) * lattice.spacing; }
    @Override public double z(int node) { return (node / lattice.width) * lattice.spacing; }
    @Override public double ownedArea(int node) { return owned[node] ? support[node] : 0; }
    @Override public boolean owned(int node) { return owned[node]; }
    @Override public int receiver(int node) { return receiver[node]; }
    @Override public Round6Contracts.Terminal terminal(int node) {
        return lattice.onBorder(node) ? Round6Contracts.Terminal.SEA : Round6Contracts.Terminal.NONE;
    }
    @Override public long basinKey(int node) { return basin[node]; }
    @Override public float spill(int node) { return ground(node); }
    @Override public int flatRank(int node) { return 0; }
    @Override public double geometricArea(int node) { return area[node]; }
    @Override public double weightedArea(int node) { return area[node]; }
    @Override public int orderedCount() { return order.length; }
    @Override public int downstreamFirst(int at) { return order[at]; }
    @Override public int saddleCount() { return 0; }
    @Override public Round6Contracts.Saddle saddle(int at) { throw new IndexOutOfBoundsException(at); }

    @Override public Round6Contracts.Stage stage() { return stage; }
    @Override public Round6Contracts.Topology entryFlow() { return this; }
    @Override public Round6Contracts.Settings settings() { return Round6Contracts.Settings.defaults(); }
    @Override public Round6Contracts.DriverFields drivers() { return this; }
    @Override public boolean writeAllowed(int node) { return mask[node]; }
    @Override public float ground(int node) { return rock[node] + loose[node]; }
    @Override public float bedrock(int node) { return rock[node]; }
    @Override public float cover(int node) { return loose[node]; }
    @Override public double mobileCubicBlocks(int node) { return mobile[node]; }
    @Override public void putLayers(int node, float bedrockY, float coverBlocks) {
        if (!writeAllowed(node) || !owned(node) || !Float.isFinite(bedrockY) ||
            !Float.isFinite(coverBlocks) || coverBlocks < 0) throw new AssertionError("Illegal fixture write " + node);
        rock[node] = bedrockY;
        loose[node] = coverBlocks;
    }
    @Override public void adjustMobile(int node, double cubicBlocks) {
        double balance = mobile[node] + cubicBlocks;
        if (!Double.isFinite(balance) || balance < -1e-12) throw new AssertionError("Negative mobile balance " + balance);
        mobile[node] = Math.max(0, balance);
    }
    @Override public Round6Contracts.Ledger ledger() { return book; }
    @Override public void checkCancelled() {}

    @Override public float erodibility(int node) { return 1.3f; }
    @Override public float runoff(int node) { return 1; }
    @Override public float bankResistance(int node) { return node % lattice.width == 1 ? 0.9f : 0.25f; }
    @Override public float sedimentSupply(int node) { return supply[node]; }
    @Override public Round6Contracts.ReliefHistory baseLevelHistory() { return settings().b85(); }
    @Override public double upliftRate() { return 0; }
    @Override public double climatePulse() { return 0; }

    record Transfer(Round6Contracts.MaterialTransfer kind, long source, long target, double volume) {}

    final class TestLedger implements Round6Contracts.Ledger {
        final List<Transfer> transfers = new ArrayList<>();
        final java.util.TreeMap<Long, Double> held = new java.util.TreeMap<>();

        @Override public void transfer(Round6Contracts.MaterialTransfer kind, long from, long to, double volume) {
            if (!Double.isFinite(volume) || volume <= 0) throw new AssertionError("Invalid ledger transfer " + volume);
            transfers.add(new Transfer(kind, from, to, volume));
        }

        @Override public boolean reserve(long allowance, long source, double volume) {
            if (!(volume > 0) || mobile[(int) source] < volume || held.containsKey(allowance)) return false;
            held.put(allowance, volume);
            return true;
        }

        @Override public void settle(long allowance, double spent) {
            Double reserved = held.remove(allowance);
            if (reserved == null || !Double.isFinite(spent) || spent < 0 || spent > reserved + 1e-12) {
                throw new AssertionError("Invalid settlement " + allowance);
            }
        }
    }
}
