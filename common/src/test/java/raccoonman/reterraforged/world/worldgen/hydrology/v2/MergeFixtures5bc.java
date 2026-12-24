package raccoonman.reterraforged.world.worldgen.hydrology.v2;

import java.lang.reflect.Field;
import java.lang.reflect.Modifier;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * Fixtures of the merge of increment 5c onto 5b (r5c\tools\merge-5bc.sh copies this file into the merged core's tests):
 * what holds only where both increments are present. Run after GateFixtures, PlanformFixtures and RelictFixtures.
 */
public final class MergeFixtures5bc {
    private static int passed;
    private static final List<String> failures = new ArrayList<>();

    public static void main(String[] args) throws Exception {
        long t0 = System.nanoTime();
        landforms();
        relictsOverDeposits();
        System.out.println(passed + " passed, " + failures.size() + " failed in " + String.format(Locale.ROOT, "%.1f", (System.nanoTime() - t0) / 1e9) + " s");
        for (String f : failures) System.out.println("FAILED: " + f);
        System.exit(failures.isEmpty() ? 0 : 1);
    }

    static void report(String name, boolean ok, String detail) {
        System.out.println((ok ? "PASS " : "FAIL ") + name + (detail.isEmpty() ? "" : "  [" + detail + "]"));
        if (ok) passed++;
        else failures.add(name);
    }

    /** Both increments added landforms to BlockSample; no two may share a number. */
    static void landforms() throws Exception {
        Map<Byte, String> seen = new HashMap<>();
        String clash = "";
        int count = 0;
        for (Field f : BlockSample.class.getFields()) {
            if (!Modifier.isStatic(f.getModifiers()) || f.getType() != byte.class) continue;
            count++;
            String other = seen.put(f.getByte(null), f.getName());
            if (other != null) clash += other + " = " + f.getName() + " = " + f.getByte(null) + "; ";
        }
        boolean named = seen.containsValue("DEPOSIT") && seen.containsValue("OPEN_BRANCH") && seen.containsValue("OXBOW") && seen.containsValue("WETLAND")
            && seen.containsValue("PALEOCHANNEL");
        report("merge: every landform of BlockSample has its own number (the DEPOSIT of 5b and the relict landforms of 5c among them)", clash.isEmpty() && named && count >= 13,
            count + " landforms; " + (clash.isEmpty() ? "no two alike" : clash));
    }

    /**
     * A flat form at 101 whose nodes around the relict reaches of RelictFixtures are DEPOSIT nodes with two blocks of
     * alluvium: a relict reach keeps its class over them and reports the alluvium; the ground beside it reads DEPOSIT.
     */
    static void relictsOverDeposits() {
        ReadParameters rp = new ReadParameters();
        for (String[] p : GateFixtures.READ) rp.set(p[0], p[1]);
        int n = GateFixtures.FLAT_N;
        StoredForm.Header h = new StoredForm.Header(0.0, 0.0, GateFixtures.FLAT_SPACING, n, n, GateFixtures.FLAT_SEA, rp);
        float[] dz = new float[n * n];
        float[] zf = new float[n * n];
        byte[] flags = new byte[n * n];
        byte[] alluvium = new byte[n * n];
        byte[] flags2 = new byte[n * n];
        for (int j = 0; j < n; j++) {
            for (int i = 0; i < n; i++) {
                int q = j * n + i;
                flags[q] = StoredForm.OWNED;
                zf[q] = 101f;
                double x = i * GateFixtures.FLAT_SPACING, z = j * GateFixtures.FLAT_SPACING;
                if (x >= 200 && x <= 800 && z >= 440 && z <= 560) {
                    flags2[q] = (byte) (StoredForm.DEPOSIT | StoredForm.RAISED);
                    alluvium[q] = 8;
                }
            }
        }
        StoredForm.Tile[] tiles = StoredForm.buildTiles(h, dz, zf, flags, new short[n * n], new byte[n * n], alluvium, flags2);
        ChannelVectors none = ChannelVectors.of(new int[] { 0 }, new float[0], new float[0], new float[0], new float[0], new float[0], new int[0], new int[0],
            new byte[0], new float[0], new int[0], 0.0, 0.0, 1, 1, new int[2], new int[0]);
        StoredForm form = new StoredForm(h, tiles, none);
        byte[] kinds = { RelictFixtures.A, ChannelVectors.KIND_OXBOW, ChannelVectors.KIND_WETLAND, ChannelVectors.KIND_PALEOCHANNEL };
        ChannelVectors v = RelictFixtures.vectors(form, kinds, new int[] { -1, 0, 0, 0 }, RelictFixtures.river(), RelictFixtures.oxbow(), RelictFixtures.wetland(0.0, 460),
            RelictFixtures.paleo());
        FluvialReader r = GateFixtures.readerWith(form, v);
        BlockSample s = new BlockSample();
        r.sample(700, 520, 101.0, s);
        boolean groove = s.landform == BlockSample.PALEOCHANNEL && Double.isNaN(s.water) && s.relict == 3 && s.alluvium == 2.0 && Math.abs(101.0 - s.height - 1.5) < 1e-6;
        String d1 = "groove centre: landform " + s.landform + " height " + s.height + " alluvium " + s.alluvium + " relict " + s.relict;
        r.sample(290, 460, 101.0, s);
        boolean marsh = s.landform == BlockSample.WETLAND && Double.isNaN(s.water) && s.relict == 2 && s.alluvium == 2.0 && Math.abs(s.height - 101.0) < 1e-6;
        d1 += "; dry wetland: landform " + s.landform + " height " + s.height + " alluvium " + s.alluvium;
        r.sample(500, 480, 101.0, s);
        boolean water = s.landform == BlockSample.OXBOW && (float) s.water == 99.0f && s.relict == 1 && s.alluvium == 2.0;
        d1 += "; oxbow: landform " + s.landform + " water " + s.water + " alluvium " + s.alluvium;
        report("merge: over DEPOSIT nodes a groove is PALEOCHANNEL, a dry wetland WETLAND, oxbow water OXBOW at its level, each with the alluvium of its node", groove && marsh
            && water, d1);
        int beside = 0, deposit = 0, wrong = 0;
        for (int z = 500; z <= 540; z++) {
            for (int x = 600; x <= 640; x++) {
                r.sample(x, z, 101.0, s);
                beside++;
                if (s.landform == BlockSample.DEPOSIT) deposit++;
                if (s.relict != -1 || s.alluvium != 2.0 || Math.abs(s.height - 101.0) > 1e-6 || !Double.isNaN(s.water)) wrong++;
            }
        }
        r.sample(700, 400, 101.0, s);
        boolean off = s.landform != BlockSample.DEPOSIT && s.alluvium == 0.0;
        report("merge: the ground beside a relict reach on DEPOSIT nodes reads DEPOSIT with its alluvium, the ground off the deposit does not", deposit == beside && wrong == 0
            && off, deposit + " of " + beside + " DEPOSIT, " + wrong + " off; off the deposit: landform " + s.landform + " alluvium " + s.alluvium);
    }
}
