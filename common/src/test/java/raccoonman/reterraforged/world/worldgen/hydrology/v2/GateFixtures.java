package raccoonman.reterraforged.world.worldgen.hydrology.v2;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;

/**
 * Gate fixtures of the hydrology v2 package: plain Java, no libraries. Run with
 * {@code java -cp <classes> raccoonman.reterraforged.world.worldgen.hydrology.v2.GateFixtures}; prints one line per test and
 * exits with status 1 when any fails. Every parameter is named here explicitly, so a later change of a default does not move
 * a pinned hash; a parameter added to the package without being added here fails the coverage test.
 */
public final class GateFixtures {
    /** Content hash of the synthetic island fixture (any thread count). Revision 5a: version 5, the new read parameters in the header and the rock values; the other arrays are revision 4's (revision 4: bcb84ea6..., revision 3: cd5c5738...). */
    static final String PINNED_ISLAND = "ad358fa2ab2603161fb426eae7df265a2140c912ed9275c5c59d6cf86bec049d";
    /** Content hash of the cut-landmass fixture (any thread count). Revision 5a (revision 4: 05ce96b5..., revision 3: c7fbeb0b...). */
    static final String PINNED_CUT = "fecfa7aa17d89b9d71eb6d3adfaeafd7b10973551816969a9a8c25ce5c8ba253";
    /** Content hash of the outlet fixture with settling (since revision 3; the only fixture where the outlet settling acts). Revision 5a (revision 4: 26bd1e1a...). */
    static final String PINNED_OUTLET = "2f0f1c02de2eb4e54adc42e164ac96fbbec971342bc5a075e0b691c3e7aeb813";
    /** The outlet fixture with lakeSettleRounds 2 (the round cap stops it two rounds short of its fixed point). Revision 5a (revision 4: fa23fff9...). */
    static final String PINNED_OUTLET_CAP2 = "882acecd0b285453ee753be2a916b0c8db35a03b8605b551615ccfd490d778ac";

    /** Checksum of the revision-4 read layer over the island fixture (readChecksum; from the frozen revision-4 package, lab class
     * R5ParityPin): what a revision-5a reader with the off values must reproduce. */
    static final String PINNED_READ_REV4 = "d8ad5e5b21a9482193f64cc1cb3004e956924b2e81200c363b2b7e80ce2ec5ff";

    static final String[][] EROSION = {
        { "seed", "1" }, { "seaLevel", "63" }, { "epsilon", "0.001" },
        { "lakeMinDepth", "8" }, { "lakeMinArea", "9216" }, { "breachMaxDepth", "24" }, { "tarnMinDepth", "20" },
        { "lakeMinCompactness", "0" }, { "shallowLakeAreaFactor", "4" }, { "lakeMaxArms", "3" }, { "starFillMaxArea", "9216" }, { "breachMaxLength", "128" },
        { "lakeDrainMax", "6" }, { "lakeUpdateInterval", "5" }, { "lakeSettleRounds", "32" }, { "dither", "0.9" }, { "areaStable", "Infinity" },
        { "strength", "3" }, { "steps", "30" }, { "streamPowerThreshold", "15" }, { "thresholdRockExponent", "1" },
        { "channelHeadArea", "30000" }, { "maxIncision", "96" }, { "softIncisionCap", "true" },
        { "criticalSlopeHard", "1.4" }, { "criticalSlope", "0.9" }, { "criticalSlopeSoft", "0.6" },
        { "inheritedSlopeFactor", "1.5" }, { "cliffSlope", "4" }, { "diffusion", "0.08" }, { "areaHillslopeMax", "400000" },
        { "areaFloodplain", "250000" }, { "alluvialSlope", "0.02" }, { "channelWidthCoefficient", "0.004" },
        { "floodplainWidthFactor", "6" }, { "reachHeight", "8" }, { "floodplainRise", "0.01" }, { "lateralPerStep", "3" },
        { "gradedDrop", "0.5" }, { "floodplainWidthVariation", "0.4" }, { "bluffSlope", "0.4" }, { "bluffMarginNodes", "3" },
        { "areaChannel", "400000" }, { "threads", "1" },
        { "upliftFactor", "1" }, { "upliftSteps", "0" }, { "upliftAdditive", "false" }, { "stepSchedule", "" },
        // Revision 5b at its off values: every pin of revisions 4 and 5a holds with them (5b's own fixtures switch them on).
        { "sediment", "false" }, { "alluviumMax", "0" }, { "coverRatio", "3" }, { "transportCoefficient", "16" },
        { "depositionLength", "0.1" }, { "sedimentTolerance", "0.01" }, { "lakeFillDepth", "1" }, { "lakeDeltaLength", "0.33" },
        { "lakeFillShare", "0.25" }, { "lakeKeepDepth", "3" }, { "lakeKeepDepthShare", "0.5" }, { "lakeKeepMargin", "0" }, { "seaDepositShare", "0.5" },
        { "seaShoalDepth", "1.5" }, { "seaShoalNodes", "64" }, { "seaShoalSlope", "0.1" }, { "hillslopeRhoMax", "0" }, { "hillslopeCliffSlope", "2" },
        { "hillslopeZoneMargin", "2" },
        // Revision 5e at its off value (captureBudget 0; the rest at defaults).
        { "captureBudget", "0" }, { "capturesPerStep", "1" }, { "captureCandidates", "8" }, { "captureMinDrop", "4" }, { "captureMaxCut", "6" }, { "captureMaxLength", "144" }, { "captureVictimArea", "400000" }, { "captureHeadArea", "30000" }, { "captureFromStep", "0" }, { "stepReport", "false" }, { "captureReach", "96" },
    };
    static final String[][] NETWORK = {
        { "areaChannel", "400000" }, { "widthCoefficient", "0.008" }, { "minWidth", "3" }, { "maxWidth", "64" },
        { "depthBase", "1" }, { "depthCoefficient", "0.35" }, { "maxDepth", "6" }, { "freeboard", "1" }, { "wiggle", "0.25" },
        { "wiggleWavelength", "5" }, { "smoothingHalfWidth", "2" }, { "meanderWavelengthWidths", "11" },
        { "meanderAmplitudeWavelengths", "0.25" }, { "meanderMaxSlope", "0.02" }, { "meanderMinWidth", "5" },
        { "floodplainWidthFactor", "3.5" }, { "widthVariation", "0.25" }, { "mouthFlare", "1.8" }, { "mouthFlareWidths", "3" },
        { "mouthExtensionWidths", "1.5" }, { "mouthNodes", "2" }, { "bankBlendWidths", "0.75" }, { "minBankBlocks", "3" },
        { "seed", "1" },
    };
    static final String[][] READ = {
        { "freeboard", "1" }, { "bankBlendWidths", "0.75" }, { "minBankBlocks", "3" }, { "minHalfWidth", "0.75" },
        { "edgeDepth", "1" }, { "floorDetailKeep", "0.35" }, { "floorHollowDepth", "0.5" }, { "landAboveSea", "0.5" }, { "lakeMinWeight", "0.25" }, { "lakeShoreFall", "1" }, { "lakeShoreReach", "6" },
        { "waterSearch", "16" },
        { "sideReach", "16" }, { "sideBankSlope", "0.5" }, { "sideWallSlope", "1.5" }, { "sideRadius", "8" }, { "sideBenchFrom", "12" }, { "sideBenchWidths", "0.35" }, { "sideClimb", "1.5" }, { "sideApron", "3" },
        { "leveeSlope", "1.5" }, { "levelWindow", "2" }, { "bendInherit", "1" },
    };

    /** Fixture lattice: 384 x 384 nodes at 16 blocks. */
    static final int N = 384;
    static final double SPACING = 16.0;
    static final double SEA = 63.0;
    static final int OWN_RING = 8;

    private static final List<String> failures = new ArrayList<>();
    private static int passed;

    public static void assertLiftedLakeBed() {
        GateFixturesForcing.lakeNodeAboveLevel((name, ok, detail) -> {
            if (!ok) throw new AssertionError(name + " [" + detail + "]");
        });
    }

    public static void main(String[] args) {
        long t0 = System.nanoTime();
        GateFixtures5b.fluxOff();
        coverage();
        SyntheticIsland island = new SyntheticIsland(7, SEA, 3072.0, 3072.0, 2700.0);
        HydrologySolver.Detailed one = solve(island, 0.0, 1, false);
        HydrologySolver.Detailed many = solve(island, 0.0, 8, false);
        String h1 = one.result.contentHash;
        report("island hash 1 thread = pinned", legacyHash(one.result.stored).equals(PINNED_ISLAND), h1);
        report("island hash 8 threads = 1 thread", many.result.contentHash.equals(h1), many.result.contentHash);
        checks(one.result.statistics);
        quantisation(one);
        vectors(one.result.stored.vectors, one.network.params.minWidth);
        readerPaths(one.result, island);
        bankRelation(one.result, island);
        ownedQuery(one.result, "island");
        centrelines(one);
        revision4(one, island);
        bendRun(one.result);
        bendRun2(one.result);
        revision5a(one, island);
        steepStream(one.result);
        sideProfile(one.result);
        revision5aBetween();
        revision5aSteepReach();
        revision5aRing();
        revision5aSide();
        readParameterChecks();
        forcingB(island, one.result.contentHash);
        forcingBAdditive(island, one.result.contentHash);
        pitFillLocalEqualsWhole();
        rockValues(one, input(island, 1, false, null, null));
        filteredBase(one.result, island);
        GateFixturesForcing.run(island);
        GateFixtures5b.run(island, one);
        GateFixtures5e.run(island, one);

        SyntheticIsland edge = new SyntheticIsland(11, SEA, 400.0, 3072.0, 2700.0);
        HydrologySolver.Detailed cut1 = solve(edge, 0.0, 1, false);
        HydrologySolver.Detailed cut8 = solve(edge, 0.0, 8, false);
        String hc = cut1.result.contentHash;
        report("cut hash 1 thread = pinned", legacyHash(cut1.result.stored).equals(PINNED_CUT), hc);
        report("cut hash 8 threads = 1 thread", cut8.result.contentHash.equals(hc), cut8.result.contentHash);
        @SuppressWarnings("unchecked")
        Map<String, Object> out = (Map<String, Object>) cut1.result.statistics.get("11_outside");
        report("cut: land excluded", ((Number) out.get("excludedNodes")).intValue() > 0, String.valueOf(out));
        report("cut: max |dz| within the support of OUTSIDE = 0", ((Number) out.get("maxAbsDzInOutsideSupport")).doubleValue() == 0.0, "");
        report("cut: channels touching OUTSIDE = 0", ((Number) out.get("channelsTouchingOutside")).intValue() == 0, "");
        report("cut: pits = 0", passFlag(cut1.result.statistics, "1_pits"), "");
        outsideNotOwned(cut1);
        ownedQuery(cut1.result, "cut");

        HydrologySolver.Detailed empty = solve(island, 0.0, 1, true);
        report("all land beyond the cut: empty result", empty.result.empty && empty.result.stored.presentTiles() == 0,
            String.valueOf(empty.result.emptyReason));

        lakeOutlets(one, "island");
        outletSettling();
        narrowChannels();
        footprint(one.result);
        vectorFactory(one.result.stored.vectors);
        terrainTable();
        cancellation(island);
        threadFactory(island);
        statisticsOnRequest(island);
        pitCheckSkipped(island, edge, one, cut1);
        plantedPits();
        newDefaults();
        publicSettings();
        unownedLand();
        System.out.printf("%d passed, %d failed, %.1f s%n", passed, failures.size(), (System.nanoTime() - t0) / 1e9);
        for (String f : failures) System.out.println("FAILED " + f);
        System.exit(failures.isEmpty() ? 0 : 1);
    }

    /** Fixture terrain: the synthetic island with two closed bowls inland, so lakes and filled basins are exercised. */
    static double height(SyntheticIsland island, double x, double z) {
        double h = island.height(x, z);
        double[][] bowls = { { -1600, 800, 380, 80 }, { 1200, 1300, 300, 25 } };
        for (double[] b : bowls) {
            double bx = (x - island.centerX - b[0]) / b[2];
            double bz = (z - island.centerZ - b[1]) / b[2];
            double q = 1.0 + bx * bx + bz * bz;
            h -= b[3] / (q * q);
        }
        return h;
    }

    static void report(String name, boolean ok, String detail) {
        System.out.println((ok ? "PASS " : "FAIL ") + name + (detail.isEmpty() ? "" : "  [" + detail + "]"));
        if (ok) passed++;
        else failures.add(name);
    }

    // Delta14 selected the legacy bank equation outside the stored header. Recreate that wire format
    // only for comparisons to its archived hashes. The live reader and the worker comparisons keep their full keys.
    static String legacyHash(StoredForm form) {
        var h = form.header;
        var read = ReadParameters.stored();
        h.read.asMap().forEach((name, value) -> {
            if (!name.equals("bankCut") || ((Number) value).intValue() != DryBankCut.LEGACY.ordinal()) {
                read.set(name, value.toString());
            }
        });
        var header = new StoredForm.Header(h.version, h.originX, h.originZ, h.spacing, h.width, h.height, h.seaLevel, read)
            .withTerraceDrainage(h.terraceDrainage).withDrainageJoins(h.drainageJoins);
        return ContentHash.of(new StoredForm(header, form.tiles, form.vectors, form.captures, form.adaptiveFacts()));
    }

    static void coverage() {
        java.util.Set<String> e = new java.util.HashSet<>();
        for (String[] p : EROSION) e.add(p[0]);
        java.util.Set<String> n = new java.util.HashSet<>();
        for (String[] p : NETWORK) n.add(p[0]);
        java.util.Set<String> r = new java.util.HashSet<>();
        for (String[] p : READ) r.add(p[0]);
        report("fixture names every erosion parameter", e.equals(ErosionParameters.builder().build().asMap().keySet()), "");
        report("fixture names every network parameter", n.equals(new ChannelNetwork.Parameters().asMap().keySet()), "");
        report("fixture names every read parameter", r.equals(ReadParameters.stored().asMap().keySet()), "");
    }

    static HydrologySolver.Detailed solve(SyntheticIsland island, double unused, int threads, boolean allOutside) {
        return solve(island, threads, allOutside, null, null);
    }

    static HydrologySolver.Detailed solve(SyntheticIsland island, int threads, boolean allOutside, SolveControl control,
                                          java.util.concurrent.ThreadFactory factory) {
        return HydrologySolver.solveDetailed(input(island, threads, allOutside, control, factory));
    }

    static HydrologyInput input(SyntheticIsland island, int threads, boolean allOutside, SolveControl control,
                                java.util.concurrent.ThreadFactory factory) {
        int n = N * N;
        float[] z0 = new float[n];
        float[] k = new float[n];
        float[] rain = new float[n];
        byte[] kind = new byte[n];
        for (int j = 0; j < N; j++) {
            for (int i = 0; i < N; i++) {
                int q = j * N + i;
                double x = i * SPACING;
                double z = j * SPACING;
                z0[q] = (float) height(island, x, z);
                k[q] = (float) island.erodibility(x, z);
                rain[q] = Drivers.rain((float) island.moisture(x, z), 0f, 1f);
                kind[q] = HydrologyInput.LAND;
            }
        }
        if (!allOutside) {
            // Ocean: at or below sea level and connected to the lattice border; enclosed low basins stay land.
            int[] queue = new int[n];
            int tail = 0;
            for (int q = 0; q < n; q++) {
                int i = q % N;
                int j = q / N;
                if ((i == 0 || j == 0 || i == N - 1 || j == N - 1) && z0[q] <= SEA) {
                    kind[q] = HydrologyInput.OCEAN;
                    queue[tail++] = q;
                }
            }
            for (int head = 0; head < tail; head++) {
                int c = queue[head];
                int i = c % N;
                int j = c / N;
                int[] nb = { i > 0 ? c - 1 : -1, i < N - 1 ? c + 1 : -1, j > 0 ? c - N : -1, j < N - 1 ? c + N : -1 };
                for (int q : nb) {
                    if (q < 0 || kind[q] == HydrologyInput.OCEAN || z0[q] > SEA) continue;
                    kind[q] = HydrologyInput.OCEAN;
                    queue[tail++] = q;
                }
            }
        }
        byte[] owned = new byte[n];
        for (int q = 0; q < n; q++) {
            if (kind[q] == HydrologyInput.OCEAN) {
                int i = q % N;
                int j = q / N;
                for (int dj = -OWN_RING; dj <= OWN_RING && owned[q] == 0; dj++) {
                    for (int di = -OWN_RING; di <= OWN_RING; di++) {
                        int ii = i + di;
                        int jj = j + dj;
                        if (ii >= 0 && jj >= 0 && ii < N && jj < N && kind[jj * N + ii] == HydrologyInput.LAND) {
                            owned[q] = 1;
                            break;
                        }
                    }
                }
            } else {
                owned[q] = 1;
            }
        }
        ErosionParameters.Builder b = ErosionParameters.builder();
        for (String[] p : EROSION) b.set(p[0], p[1]);
        b.set("threads", String.valueOf(threads));
        ChannelNetwork.Parameters np = new ChannelNetwork.Parameters();
        for (String[] p : NETWORK) np.set(p[0], p[1]);
        ReadParameters rp = new ReadParameters();
        for (String[] p : READ) rp.set(p[0], p[1]);
        return new HydrologyInput(0.0, 0.0, SPACING, N, N, SEA, z0, kind, owned, k, rain, b.build(), np, rp, control, factory);
    }

    static boolean passFlag(Map<String, Object> s, String key) {
        Object m = s.get(key);
        return m instanceof Map<?, ?> mm && Boolean.TRUE.equals(mm.get("pass"));
    }

    @SuppressWarnings("unchecked")
    static Map<String, Object> map(Map<String, Object> s, String key) {
        return (Map<String, Object>) s.get(key);
    }

    static double num(Map<String, Object> m, String key) {
        return ((Number) m.get(key)).doubleValue();
    }

    /** One test per section-6 check (and the added checks 9 to 11). */
    static void checks(Map<String, Object> s) {
        report("check 1 pits: none", passFlag(s, "1_pits"), String.valueOf(s.get("1_pits")));
        report("check 2 water monotonicity: no violation", passFlag(s, "2_waterMonotonicity"), "");
        Map<String, Object> sa = map(s, "3_slopeArea");
        // Known weakness, reported and not gated: with breach cuts the regression sees long epsilon-graded plains reaches.
        System.out.println("INFO check 3 slope-area concavity (with breach cuts): " + sa.get("concavity") + ", in [0.3, 0.7] " + sa.get("inRange"));
        report("check 3 is information (no pass flag), 3b is the gate", !sa.containsKey("pass") && sa.containsKey("inRange")
            && Boolean.TRUE.equals(sa.get("information")) && map(s, "3b_slopeAreaWithoutBreachCuts").containsKey("pass"), "");
        report("check 3b slope-area without breach cuts in [0.3, 0.7]", passFlag(s, "3b_slopeAreaWithoutBreachCuts"),
            "concavity " + map(s, "3b_slopeAreaWithoutBreachCuts").get("concavity"));
        Map<String, Object> r = map(s, "4_relief");
        Map<String, Object> sm = (Map<String, Object>) (Map<?, ?>) r.get("summits480");
        report("check 4 relief: summits keep their height (mean dz at summits > -2)", num(sm, "dzMean") > -2.0, String.valueOf(sm));
        report("check 4 relief: valleys cut (dz P01 < -5)", num(r, "dzP01") < -5.0, "P01 " + r.get("dzP01"));
        Map<String, Object> net = map(s, "5_network");
        report("check 5 network: reaches and mouths exist", num(net, "reaches") > 0 && num(net, "oceanMouths") > 0, String.valueOf(net));
        Map<String, Object> an = map(s, "6_anisotropy");
        double card = num(an, "cardinalShareChannels");
        report("check 6 anisotropy: cardinal share of channel links in [0.35, 0.65]", card >= 0.35 && card <= 0.65, String.valueOf(card));
        Map<String, Object> ws = map(s, "7_wallSlopes");
        report("check 7 wall slopes: share above Slim < 0.25", num(ws, "shareAboveSlim") < 0.25, String.valueOf(ws.get("shareAboveSlim")));
        Map<String, Object> tm = map(s, "8_timing");
        report("check 8 timing: stages reported", tm.get("stagesSeconds") instanceof Map, "");
        report("check 9 lake shapes: no lake above lakeMaxArms", passFlag(s, "9_lakeShapes"), String.valueOf(s.get("9_lakeShapes")));
        Map<String, Object> au = map(s, "10_shapeAudit");
        Map<String, Object> bd = (Map<String, Object>) (Map<?, ?>) au.get("i_boundary");
        report("check 10 shape audit: no river ends on non-sea base, no active border node",
            num(bd, "riversEndingOnNonSeaBase") == 0 && num(bd, "activeNodesOnLatticeBorder") == 0, String.valueOf(bd));
        report("check 11 outside: pass", passFlag(s, "11_outside"), String.valueOf(s.get("11_outside")));
        report("check 13 lake exits: no lake's outflow stands more than 0.01 above its level", passFlag(s, "13_lakeExits"), String.valueOf(s.get("13_lakeExits")));
    }

    /** Stored correction against the solver's: at most half a quantum apart. */
    static void quantisation(HydrologySolver.Detailed d) {
        ErosionState st = d.state;
        float[] zf = st.finalElevation();
        StoredForm sf = d.result.stored;
        double worst = 0;
        for (StoredForm.Tile t : sf.tiles) {
            if (t == null) continue;
            for (int b = StoredForm.APRON_LO; b < StoredForm.APRON_LO + StoredForm.TILE; b++) {
                int j = t.tz * StoredForm.TILE - StoredForm.APRON_LO + b;
                if (j >= N) continue;
                for (int a = StoredForm.APRON_LO; a < StoredForm.APRON_LO + StoredForm.TILE; a++) {
                    int i = t.tx * StoredForm.TILE - StoredForm.APRON_LO + a;
                    if (i >= N) continue;
                    int q = j * N + i;
                    double dz = st.active(q) ? zf[q] - st.z0[q] : 0.0;
                    worst = Math.max(worst, Math.abs(t.dz[b * StoredForm.EDGE + a] * StoredForm.DZ_QUANTUM - dz));
                }
            }
        }
        report("stored dz within half a quantum (1/64 block)", worst <= StoredForm.DZ_QUANTUM / 2 + 1e-6, "max error " + worst);
    }

    static void vectors(ChannelVectors v, double minWidth) {
        int rises = 0;
        int narrow = 0;
        for (int s = 0; s < v.streamCount; s++) {
            for (int q = v.start[s]; q + 1 < v.start[s + 1]; q++) if (v.water[q + 1] > v.water[q]) rises++;
            for (int q = v.start[s]; q < v.start[s + 1]; q++) if (!(v.width[q] >= minWidth)) narrow++;
        }
        report("vectors: levels never rise downstream", rises == 0, rises + " rises");
        report("vectors: every vertex has a width >= minWidth", narrow == 0, narrow + " narrower");
    }

    /** The same block through a shared in-memory tile source, through fresh tile copies per call and from 4 threads. */
    static void readerPaths(HydrologyResult r, SyntheticIsland island) {
        FluvialReader shared = r.reader();
        StoredForm sf = r.stored;
        TileSource copies = (tx, tz) -> {
            StoredForm.Tile t = sf.source().tile(tx, tz);
            return t == null ? null : new StoredForm.Tile(t.tx, t.tz, t.dz.clone(), t.zFinal == null ? null : t.zFinal.clone(),
                t.flags.clone(), t.lake == null ? null : t.lake.clone(), t.rock == null ? null : t.rock.clone());
        };
        FluvialReader single = new FluvialReader(sf.header, copies, sf.vectors);
        int x0 = 1200;
        int z0 = 1200;
        int size = 512;
        long[] a = new long[size * size * 3];
        long[] b = new long[size * size * 3];
        BlockSample s = new BlockSample();
        for (int z = 0; z < size; z++) {
            for (int x = 0; x < size; x++) {
                double base = height(island, x0 + x, z0 + z);
                shared.sample(x0 + x, z0 + z, base, s);
                int q = 3 * (z * size + x);
                a[q] = Double.doubleToRawLongBits(s.height);
                a[q + 1] = Double.doubleToRawLongBits(s.water);
                a[q + 2] = s.landform;
                single.sample(x0 + x, z0 + z, base, s);
                b[q] = Double.doubleToRawLongBits(s.height);
                b[q + 1] = Double.doubleToRawLongBits(s.water);
                b[q + 2] = s.landform;
            }
        }
        report("reader: cached tiles and fresh copies give identical bits", java.util.Arrays.equals(a, b), "");
        long[] c = new long[size * size * 3];
        java.util.stream.IntStream.range(0, size).parallel().forEach(z -> {
            BlockSample t = new BlockSample();
            for (int x = size - 1; x >= 0; x--) {
                shared.sample(x0 + x, z0 + z, height(island, x0 + x, z0 + z), t);
                int q = 3 * (z * size + x);
                c[q] = Double.doubleToRawLongBits(t.height);
                c[q + 1] = Double.doubleToRawLongBits(t.water);
                c[q + 2] = t.landform;
            }
        });
        report("reader: parallel sampling in another order gives identical bits", java.util.Arrays.equals(a, c), "");
    }

    /** Over the whole fixture at block scale with the exact base: no dry 4-neighbour of a wetted cell below its water. */
    static void bankRelation(HydrologyResult r, SyntheticIsland island) {
        FluvialReader reader = r.reader();
        int size = (int) ((N - 1) * SPACING);
        int[] counts = new int[5];
        double[] worst = new double[1];
        java.util.stream.IntStream.range(0, size / 256 + 1).parallel().forEach(band -> {
            BlockSample s = new BlockSample();
            int za = band * 256;
            int zb = Math.min(size, za + 256);
            int w = size;
            int rows = zb - za + 2;
            float[] h = new float[rows * w];
            float[] wl = new float[rows * w];
            byte[] cls = new byte[rows * w];
            boolean[] ringRaised = new boolean[rows * w];
            for (int zz = 0; zz < rows; zz++) {
                int z = za - 1 + zz;
                for (int x = 0; x < w; x++) {
                    reader.sample(x, z, height(island, x, z), s);
                    int q = zz * w + x;
                    h[q] = (float) s.height;
                    wl[q] = (float) s.water;
                    cls[q] = s.landform;
                    ringRaised[q] = s.absolute && Double.isNaN(s.water) && s.lake >= 0 && s.height > s.relative
                        && s.height == r.stored.vectors.lakeLevel[s.lake];
                }
            }
            int raised = 0;
            int lonely = 0;
            int pinholes = 0;
            for (int zz = 1; zz < rows - 1; zz++) {
                for (int x = 1; x < w - 1; x++) {
                    int q = zz * w + x;
                    if (cls[q] != BlockSample.LAKE && cls[q] != BlockSample.CHANNEL && cls[q] != BlockSample.SEA
                        && cls[q - 1] == BlockSample.LAKE && cls[q + 1] == BlockSample.LAKE && cls[q - w] == BlockSample.LAKE
                        && cls[q + w] == BlockSample.LAKE) pinholes++;
                    if (!ringRaised[q]) continue;
                    raised++;
                    if (cls[q - 1] != BlockSample.LAKE && cls[q + 1] != BlockSample.LAKE && cls[q - w] != BlockSample.LAKE
                        && cls[q + w] != BlockSample.LAKE) lonely++;
                }
            }
            int wet = 0;
            int bad = 0;
            double badMax = 0;
            for (int zz = 1; zz < rows - 1; zz++) {
                for (int x = 1; x < w - 1; x++) {
                    int q = zz * w + x;
                    if (cls[q] != BlockSample.CHANNEL && cls[q] != BlockSample.LAKE) continue;
                    wet++;
                    int[] nb = { q - 1, q + 1, q - w, q + w };
                    for (int j : nb) {
                        byte c = cls[j];
                        if (c == BlockSample.CHANNEL || c == BlockSample.LAKE || c == BlockSample.SEA) continue;
                        double dip = wl[q] - h[j];
                        if (dip > 1e-3) {
                            bad++;
                            badMax = Math.max(badMax, dip);
                        }
                    }
                }
            }
            synchronized (counts) {
                counts[0] += wet;
                counts[1] += bad;
                counts[2] += raised;
                counts[3] += lonely;
                counts[4] += pinholes;
                worst[0] = Math.max(worst[0], badMax);
            }
        });
        report("block scale: wetted cells exist", counts[0] > 1000, counts[0] + " wetted cells");
        report("block scale: no dry 4-neighbour below the water of a wetted cell", counts[1] == 0,
            counts[1] + " dips, max " + worst[0]);
        report("lake shore: dry cells raised to a lake level all touch a wetted lake cell", counts[2] > 0 && counts[3] == 0,
            counts[2] + " raised to the level, " + counts[3] + " without a wetted lake 4-neighbour");
        report("lake shore: no single dry block inside a lake", counts[4] == 0, counts[4] + " dry blocks with four lake 4-neighbours");
    }

    /** The world's tile filters lower its base by up to a few blocks in downslope rills: stripes 0 to 3 blocks deep. */
    static double filterCut(int x, int z) {
        return 1.5 + 1.5 * StrictMath.sin(2.0 * Math.PI * (x + 0.3 * z) / 9.0);
    }

    /**
     * Revision 3, over the whole fixture at block scale with the base cut by filterCut: no dry owned block whose base is at or
     * above sea level ends below it; on full floors no dry block outside a bank zone lies more than floorHollowDepth below
     * B(zFinal); the bank
     * relation still holds. The same base read with the revision-2 rules (no land guard, unlimited hollows) is reported.
     */
    static void filteredBase(HydrologyResult r, SyntheticIsland island) {
        StoredForm sf = r.stored;
        ReadParameters old = sf.header.read.copy();
        old.set("landAboveSea", "0");
        old.set("floorHollowDepth", "1e9");
        StoredForm.Header oh = sf.header;
        FluvialReader rev2 = new FluvialReader(new StoredForm.Header(oh.originX, oh.originZ, oh.spacing, oh.width, oh.height, oh.seaLevel, old),
            sf.source(), sf.vectors);
        FluvialReader rev3 = r.reader();
        ReadParameters noGuard = sf.header.read.copy();
        noGuard.set("landAboveSea", "0");
        FluvialReader unguarded = new FluvialReader(new StoredForm.Header(oh.originX, oh.originZ, oh.spacing, oh.width, oh.height, oh.seaLevel,
            noGuard), sf.source(), sf.vectors);
        double guardHeight = SEA + sf.header.read.landAboveSea;
        double keep = sf.header.read.floorDetailKeep;
        double hollow = sf.header.read.floorHollowDepth;
        int size = (int) ((N - 1) * SPACING);
        long[] c = new long[16];
        double[] worst = new double[1];
        java.util.stream.IntStream.range(0, size / 256 + 1).parallel().forEach(band -> {
            BlockSample s = new BlockSample();
            BlockSample o = new BlockSample();
            BlockSample u = new BlockSample();
            double[] wu = new double[4];
            double[] wv = new double[4];
            long[] local = new long[16];
            double localWorst = 0;
            int za = band * 256;
            int zb = Math.min(size, za + 256);
            int w = size;
            int rows = zb - za + 2;
            float[] h = new float[rows * w];
            float[] wl = new float[rows * w];
            byte[] cls = new byte[rows * w];
            for (int zz = 0; zz < rows; zz++) {
                int z = za - 1 + zz;
                for (int x = 0; x < w; x++) {
                    double base = height(island, x, z) - filterCut(x, z);
                    rev3.sample(x, z, base, s);
                    int q = zz * w + x;
                    h[q] = (float) s.height;
                    wl[q] = (float) s.water;
                    cls[q] = s.landform;
                    if (zz == 0 || zz == rows - 1 || !s.owned) continue;
                    boolean wet = s.landform == BlockSample.CHANNEL || s.landform == BlockSample.LAKE;
                    if (!wet && base >= SEA && s.height < SEA) local[0]++;
                    double fw = floorParts(sf, x, z, wu, wv);
                    if (!wet && fw >= 2.0 / 3.0 && s.sideCut > 0.0) {
                        local[14]++;
                        if (!withinSideCap(sf.vectors, sf.header.read, x, z)) local[15]++;
                    }
                    if (!wet && s.landform != BlockSample.BANK && fw >= 2.0 / 3.0 && !Double.isNaN(wu[0]) && s.sideCut == 0.0) {
                        double zf = wu[0];
                        if (s.relative < zf - sf.header.read.floorHollowDepth - 1e-9) {
                            local[1]++;
                            localWorst = Math.max(localWorst, zf - s.relative);
                        }
                    }
                    rev2.sample(x, z, base, o);
                    boolean wet2 = o.landform == BlockSample.CHANNEL || o.landform == BlockSample.LAKE;
                    if (!wet2 && base >= SEA && o.height < SEA) local[2]++;
                    if (!wet2 && o.landform != BlockSample.BANK && fw >= 2.0 / 3.0 && !Double.isNaN(wu[0]) && o.relative < wu[0] - 0.5 - 1e-9) local[3]++;
                    // The floor rule on every floor, partial ones included: from the revision-2 damping d0 = h0 + a (zF - h0),
                    // a = w (1 - floorDetailKeep), w = min(1, 1.5 floorW), revision 3 keeps max(d0, h0 + w (zF - floorHollowDepth - h0)).
                    if (!wet && s.landform != BlockSample.BANK && fw > 0.0 && !Double.isNaN(wu[0]) && s.sideCut == 0.0 && o.sideCut == 0.0) {
                        double zf = wu[0];
                        double wgt = Math.min(1.0, 1.5 * fw);
                        double a = wgt * (1.0 - keep);
                        double d0 = o.relative;
                        double h0 = (d0 - a * zf) / (1.0 - a);
                        double expected = h0 < zf ? Math.max(d0, h0 + wgt * (zf - hollow - h0)) : d0;
                        local[13]++;
                        if (Math.abs(s.relative - expected) > 1e-6) local[11]++;
                        if (wgt < 1.0 && expected > d0 + 1e-3) local[12]++;
                    }
                    // The guard against the same rules with the guard off: it acts only on dry land whose base is at or above
                    // sea level and that would end below it, and sets exactly sea level + landAboveSea, absolute (unless a
                    // bank or shore floor already lifted the column to or above sea level); every other block is identical.
                    unguarded.sample(x, z, base, u);
                    boolean wetU = u.landform == BlockSample.CHANNEL || u.landform == BlockSample.LAKE;
                    if (!wetU && base >= SEA && u.height < SEA) {
                        if (s.absolute && s.height == guardHeight) local[6]++;
                        else if (s.absolute && s.height >= SEA && s.height == s.floor) local[7]++;
                        else local[8]++;
                    } else if (Double.doubleToRawLongBits(s.height) != Double.doubleToRawLongBits(u.height) || s.landform != u.landform
                        || s.absolute != u.absolute || Double.doubleToRawLongBits(s.water) != Double.doubleToRawLongBits(u.water)) {
                        local[9]++;
                    } else if (!wetU && base >= SEA && u.height < guardHeight) {
                        local[10]++;
                    }
                }
            }
            for (int zz = 1; zz < rows - 1; zz++) {
                for (int x = 1; x < w - 1; x++) {
                    int q = zz * w + x;
                    if (cls[q] != BlockSample.CHANNEL && cls[q] != BlockSample.LAKE) continue;
                    local[4]++;
                    for (int j : new int[] { q - 1, q + 1, q - w, q + w }) {
                        byte k = cls[j];
                        if (k == BlockSample.CHANNEL || k == BlockSample.LAKE || k == BlockSample.SEA) continue;
                        if (wl[q] - h[j] > 1e-3) local[5]++;
                    }
                }
            }
            synchronized (c) {
                for (int k = 0; k < 16; k++) c[k] += local[k];
                worst[0] = Math.max(worst[0], localWorst);
            }
        });
        System.out.println("INFO filtered base read with the revision-2 rules: " + c[2] + " land blocks below sea, " + c[3]
            + " floor blocks more than 0.5 below B(zFinal)");
        report("filtered base: no dry block with base at or above sea ends below it", c[0] == 0 && c[2] > 0, c[0] + " (revision 2: " + c[2] + ")");
        report("filtered base: no floor block more than floorHollowDepth below B(zFinal), the floors a valley side lowered apart",
            c[1] == 0 && c[3] > 0, c[1] + ", worst " + worst[0] + " (revision 2: " + c[3] + ")");
        report("revision 5a, filtered base: full floors lowered by a valley side lie within sideReach + the bank zone of a segment's wetted edge "
            + "(the true distance)", c[14] > 0 && c[15] == 0, c[14] + " floor blocks lowered, " + c[15] + " of them beyond the reach");
        report("filtered base: no dry 4-neighbour below the water of a wetted cell", c[5] == 0 && c[4] > 1000, c[5] + " dips over " + c[4] + " wetted cells");
        report("filtered base: guarded land stands at exactly sea level + landAboveSea and is absolute; nothing else differs from the read "
            + "with the guard off", c[6] > 0 && c[8] == 0 && c[9] == 0 && c[10] > 0, c[6] + " guarded, " + c[7] + " lifted by a floor instead, "
            + c[8] + " wrong, " + c[9] + " other blocks changed, " + c[10] + " land blocks in [sea, sea + landAboveSea) left alone");
        report("filtered base: floor rule on every floor a valley side left alone (hollow limit blended by min(1, 1.5 floor weight), partial floors included)",
            c[11] == 0 && c[12] > 0, c[11] + " of " + c[13] + " floor blocks off the rule, " + c[12] + " partial-floor blocks where the limit binds");
    }

    /** B-spline floor weight at block (x, z); wu[0] receives B(zFinal) in blocks (NaN without zFinal). */
    static double floorParts(StoredForm sf, int x, int z, double[] wu, double[] wv) {
        StoredForm.Header hd = sf.header;
        double u = (x - hd.originX) / hd.spacing;
        double v = (z - hd.originZ) / hd.spacing;
        int iu = (int) Math.floor(u);
        int iv = (int) Math.floor(v);
        StoredForm.Tile t = sf.source().tile(iu / StoredForm.TILE, iv / StoredForm.TILE);
        if (t == null) {
            wu[0] = Double.NaN;
            return 0;
        }
        int ox = t.tx * StoredForm.TILE - StoredForm.APRON_LO;
        int oz = t.tz * StoredForm.TILE - StoredForm.APRON_LO;
        CubicBSpline.weights(u - iu, wu);
        CubicBSpline.weights(v - iv, wv);
        double fw = 0;
        double zf = 0;
        for (int b = 0; b < 4; b++) {
            for (int a = 0; a < 4; a++) {
                int e = (iv - 1 + b - oz) * StoredForm.EDGE + (iu - 1 + a - ox);
                double wt = wu[a] * wv[b];
                if ((t.flags[e] & (StoredForm.FLOODPLAIN | StoredForm.FILLED)) != 0) fw += wt;
                if (t.zFinal != null) zf += wt * t.zFinal[e];
            }
        }
        wu[0] = t.zFinal != null ? zf * StoredForm.Z_QUANTUM : Double.NaN;
        return fw;
    }

    /** owned(x, z) is exactly sample(...).owned on a block grid across the lattice edges and at negative coordinates. */
    static void ownedQuery(HydrologyResult r, String name) {
        FluvialReader reader = r.reader();
        BlockSample s = new BlockSample();
        int extent = (int) ((N - 1) * SPACING);
        int tested = 0;
        int differ = 0;
        int ownedCount = 0;
        int[] edges = { -17, -1, 0, 1, 7, 8, 9, 15, 16, extent - 9, extent - 8, extent - 7, extent - 1, extent, extent + 1,
            extent + 7, extent + 8, extent + 9, extent + 17 };
        java.util.List<Integer> coords = new java.util.ArrayList<>();
        for (int c = -64; c <= extent + 64; c += 37) coords.add(c);
        for (int e : edges) coords.add(e);
        for (int z : coords) {
            for (int x : coords) {
                reader.sample(x, z, 100.0, s);
                boolean o = reader.owned(x, z);
                tested++;
                if (o) ownedCount++;
                if (o != s.owned) differ++;
            }
        }
        report(name + ": owned(x, z) equals sample(...).owned on " + tested + " blocks", differ == 0 && ownedCount > 0
            && ownedCount < tested, ownedCount + " owned, " + differ + " differ");
    }

    /** No centreline folds (more than 150 degrees of turning within 12 blocks) and every tributary snapped onto its receiver in
     * the network still ends on a vertex of the receiver, at that vertex's level, after thinning. */
    static void centrelines(HydrologySolver.Detailed d) {
        ChannelVectors v = d.result.stored.vectors;
        int folds = 0;
        StringBuilder where = new StringBuilder();
        for (int s = 0; s < v.streamCount; s++) {
            int a = v.start[s];
            int b = v.start[s + 1];
            for (int i = a + 1; i < b - 1; i++) {
                double acc = 0.0;
                double arc = 0.0;
                for (int j = i; j < b - 1 && arc <= 12.0; j++) {
                    double ax = v.x[j] - v.x[j - 1];
                    double az = v.z[j] - v.z[j - 1];
                    double bx = v.x[j + 1] - v.x[j];
                    double bz = v.z[j + 1] - v.z[j];
                    acc += Math.atan2(ax * bz - az * bx, ax * bx + az * bz);
                    if (Math.abs(acc) > Math.toRadians(150.0)) {
                        folds++;
                        if (where.length() < 300) where.append(" stream ").append(s).append(" at ").append(Math.round(v.x[i])).append(',').append(Math.round(v.z[i]))
                            .append(" width ").append(v.width[i]).append(';');
                        break;
                    }
                    arc += Math.sqrt(bx * bx + bz * bz);
                }
            }
        }
        report("vectors: no centreline folds (150 degrees within 12 blocks)", folds == 0, folds + " folds" + where);
        java.util.List<ChannelNetwork.Stream> streams = d.network.streams;
        int snapped = 0;
        int kept = 0;
        for (int s = 0; s < streams.size(); s++) {
            ChannelNetwork.Stream sm = streams.get(s);
            if (sm.receivingStream < 0) continue;
            ChannelNetwork.Stream rv = streams.get(sm.receivingStream);
            int last = sm.x.length - 1;
            boolean onVertex = false;
            for (int q = 0; q < rv.x.length; q++) if (rv.x[q] == sm.x[last] && rv.z[q] == sm.z[last]) onVertex = true;
            if (!onVertex) continue;
            snapped++;
            int lq = v.start[s + 1] - 1;
            int r = v.receiving[s];
            for (int q = v.start[r]; q < v.start[r + 1]; q++) {
                if (v.x[q] == v.x[lq] && v.z[q] == v.z[lq] && v.water[q] == v.water[lq]) {
                    kept++;
                    break;
                }
            }
        }
        report("vectors: tributaries end on a kept vertex of their receiver at its level", snapped > 0 && kept == snapped,
            kept + " of " + snapped);
    }

    /** Network parameters of the fixture with some changed. */
    static ChannelNetwork.Parameters network(String... changes) {
        ChannelNetwork.Parameters np = new ChannelNetwork.Parameters();
        for (String[] p : NETWORK) np.set(p[0], p[1]);
        for (int k = 0; k + 1 < changes.length; k += 2) np.set(changes[k], changes[k + 1]);
        return np;
    }

    /** The solve's channels drawn again with other network parameters, read through the same header and tiles. */
    static FluvialReader redrawn(HydrologySolver.Detailed d, ChannelNetwork net) {
        StoredForm sf = d.result.stored;
        return new FluvialReader(sf.header, sf.source(), ChannelVectors.build(net, d.state, sf.header.read, 0.0, 0.0));
    }

    /** The final elevation the reader composes floors toward (zFinal as stored, before quantisation), all nodes. */
    static float[] storedFinal(ErosionState st) {
        float[] zf = st.finalElevation();
        for (int i = 0; i < zf.length; i++) if (!st.active(i)) zf[i] = st.z0[i];
        return zf;
    }

    /**
     * Revision 4 (items A, B, D) over the whole fixture at block scale, against the same solve drawn without them (no
     * meanders, constant width, no flare, no extension) and read without any channel (the composed ground):
     * a channel block's bed lies at or below the composed ground wherever that ground is below its water (D, reader);
     * every channel block that only revision 4 wets lies where B(zFinal) is at most level + freeboard + ROOM_TOLERANCE plus
     * ROOM_SLACK (A and B stay on the planed floor; the slack covers the 0.5-block probe and the line between vertices);
     * widths stay within their bounds and vary; ocean mouths continue into the sea at sea level; narrow channels meander;
     * along every stored centreline the water never rises downstream within a stream and the wetted blocks stay 4-connected.
     */
    static void revision4(HydrologySolver.Detailed d, SyntheticIsland island) {
        StoredForm sf = d.result.stored;
        ChannelNetwork.Parameters plainParams = network("meanderMaxSlope", "0", "widthVariation", "0", "mouthFlare", "1",
            "mouthExtensionWidths", "0");
        FluvialReader r4 = d.result.reader();
        FluvialReader plain = redrawn(d, ChannelNetwork.extract(d.state, d.solve.routing, plainParams, 0.0, 0.0));
        ChannelVectors none = new ChannelVectors(new int[1], new float[0], new float[0], new float[0], new float[0], new float[0],
            new int[0], new int[0], new byte[0], sf.vectors.lakeLevel, sf.vectors.lakeNodes, 0.0, 0.0, 1, 1, new int[2], new int[0]);
        FluvialReader ground = new FluvialReader(sf.header, sf.source(), none);
        float[] zf = storedFinal(d.state);
        double limitAbove = sf.header.read.freeboard + ChannelNetwork.ROOM_TOLERANCE + ROOM_SLACK;
        int size = (int) ((N - 1) * SPACING);
        long[] c = new long[8];
        double[] worst = new double[2];
        String[] worstAt = { "" };
        long[] edges = new long[1];
        java.util.stream.IntStream.range(0, size / 256 + 1).parallel().forEach(band -> {
            BlockSample s = new BlockSample();
            BlockSample g = new BlockSample();
            BlockSample p = new BlockSample();
            long[] local = new long[8];
            double localWorst = Double.NEGATIVE_INFINITY;
            String localAt = "";
            double localBed = 0;
            long localEdge = 0;
            for (int z = band * 256; z < Math.min(size, band * 256 + 256); z++) {
                for (int x = 0; x < size; x++) {
                    double base = height(island, x, z);
                    r4.sample(x, z, base, s);
                    if (s.landform != BlockSample.CHANNEL) continue;
                    local[0]++;
                    if (!(s.bed < s.water)) local[4]++;
                    ground.sample(x, z, base, g);
                    if (!Double.isNaN(g.relative) && g.relative < s.water) {
                        local[1]++;
                        if (s.bed > g.relative + 1e-9) {
                            local[2]++;
                            localBed = Math.max(localBed, s.bed - g.relative);
                        }
                        if (s.bed == g.relative) local[3]++;
                    }
                    plain.sample(x, z, base, p);
                    if (p.landform == BlockSample.CHANNEL || p.landform == BlockSample.LAKE) continue;
                    local[5]++;
                    double above = CubicBSpline.sample(zf, N, N, x / SPACING, z / SPACING) - s.water;
                    int node = (int) Math.floor(z / SPACING + 0.5) * N + (int) Math.floor(x / SPACING + 0.5);
                    if ((d.state.flags[node] & NodeFlags.FLOODPLAIN) != 0) {
                        local[7]++;
                        continue;
                    }
                    // A block beside one the plain drawing wets is a band-edge flip of the 0.15-block thinning, not a moved band.
                    boolean edge = false;
                    for (int k = 0; k < 4 && !edge; k++) {
                        int nx = x + (k == 0 ? 1 : k == 1 ? -1 : 0);
                        int nz = z + (k == 2 ? 1 : k == 3 ? -1 : 0);
                        plain.sample(nx, nz, height(island, nx, nz), g);
                        edge = g.landform == BlockSample.CHANNEL || g.landform == BlockSample.LAKE;
                    }
                    if (edge) {
                        localEdge++;
                        continue;
                    }
                    if (above > localWorst) {
                        localWorst = above;
                        localAt = x + "," + z + " stream " + s.stream + " width " + s.channelWidth;
                    }
                    if (above > limitAbove) local[6]++;
                }
            }
            synchronized (c) {
                for (int k = 0; k < 8; k++) c[k] += local[k];
                edges[0] += localEdge;
                worst[0] = Math.max(worst[0], localBed);
                if (localWorst > worst[1]) {
                    worst[1] = localWorst;
                    worstAt[0] = localAt;
                }
            }
        });
        report("mouth bed: a channel block's bed is at or below the composed ground wherever that lies below its water, and below "
            + "the water", c[2] == 0 && c[3] > 0 && c[4] == 0, c[2] + " above the ground (worst " + worst[0] + "), " + c[3]
            + " beds on the ground, of " + c[1] + " channel blocks over ground below their water, " + c[4] + " not below the water");
        report("meander and width room: channel blocks wetted only by items A, B and D lie on planed floor (FLOODPLAIN node), beside the plain band, or where "
            + "B(zFinal) <= level + freeboard + " + ChannelNetwork.ROOM_TOLERANCE + " + " + ROOM_SLACK, c[6] == 0 && c[5] > 0, c[5]
            + " new channel blocks (" + c[7] + " over planed floor, " + edges[0] + " beside a block the plain drawing wets), " + c[6]
            + " above the limit, highest B(zFinal) - level " + worst[1] + " at " + worstAt[0]);

        ChannelNetwork.Parameters np = d.network.params;
        long total = 0;
        long varied = 0;
        long bad = 0;
        double lowest = 1e9;
        double highest = 0;
        int mouths = 0;
        int extended = 0;
        int flared = 0;
        int extensionBad = 0;
        for (ChannelNetwork.Stream sm : d.network.streams) {
            boolean mouth = sm.receivingStream < 0;
            for (int q = 0; q < sm.width.length; q++) {
                double w = sm.width[q];
                double w0 = sm.baseWidth[q];
                double ratio = w / w0;
                total++;
                if (Math.abs(ratio - 1.0) > 0.05) varied++;
                lowest = Math.min(lowest, ratio);
                highest = Math.max(highest, ratio);
                double hi = (1.0 + np.widthVariation) * w0 * (mouth ? np.mouthFlare : 1.0);
                if (w < np.minWidth || w < Math.max(np.minWidth, (1.0 - np.widthVariation) * w0) - 1e-9 || w > hi + 1e-9) bad++;
            }
            ChannelNetwork.Reach last = d.network.reaches.get(sm.reaches[sm.reaches.length - 1]);
            if (!last.oceanMouth) continue;
            mouths++;
            int m = sm.x.length;
            if (sm.mouthVertex < m - 1) extended++;
            // At the mouth vertex itself the flare ramp reaches mouthFlare (the extension beyond it carries it regardless).
            if (sm.width[sm.mouthVertex] >= 1.5 * sm.baseWidth[sm.mouthVertex]) flared++;
            for (int q = sm.mouthVertex + 1; q < m; q++) {
                int i = (int) Math.floor(sm.x[q] / SPACING);
                int j = (int) Math.floor(sm.z[q] / SPACING);
                boolean sea = sm.water[q] == SEA;
                for (int k = 0; k < 4 && sea; k++) {
                    int node = (j + (k >> 1)) * N + i + (k & 1);
                    sea = (d.state.flags[node] & NodeFlags.BASE) != 0 && d.state.z[node] <= SEA + 0.01;
                }
                if (!sea) extensionBad++;
            }
        }
        report("width: within [max(minWidth, (1 - widthVariation) w0), (1 + widthVariation) w0], times mouthFlare on mouth streams, "
            + "and varying", bad == 0 && varied * 10 > total, bad + " out of bounds, " + varied + " of " + total
            + " vertices more than 5 % off w0, w / w0 from " + lowest + " to " + highest);
        report("mouth: ocean mouths continue into the sea at sea level over open sea, and flare", extended > 0 && extensionBad == 0
            && flared > 0, extended + " of " + mouths + " extended, " + extensionBad + " extension vertices off the sea, " + flared + " flared");
        // Amendment (independent review m3): the whole band of an extension lies over open sea, not only its line. Channel blocks
        // of a mouth stream that project past its mouth vertex, on the exact base; block-scale relief inside a lattice cell whose
        // four corners are sea may rise a little above the sea, so the limit is 1.5 blocks.
        long extBlocks = 0;
        long extLand = 0;
        double extHighest = Double.NEGATIVE_INFINITY;
        BlockSample es = new BlockSample();
        for (int si = 0; si < d.network.streams.size(); si++) {
            ChannelNetwork.Stream sm = d.network.streams.get(si);
            ChannelNetwork.Reach last = d.network.reaches.get(sm.reaches[sm.reaches.length - 1]);
            int m = sm.x.length;
            if (!last.oceanMouth || sm.mouthVertex >= m - 1) continue;
            double minX = 1e18;
            double minZ = 1e18;
            double maxX = -1e18;
            double maxZ = -1e18;
            double hwMax = 0;
            for (int q = sm.mouthVertex; q < m; q++) {
                minX = Math.min(minX, sm.x[q]);
                maxX = Math.max(maxX, sm.x[q]);
                minZ = Math.min(minZ, sm.z[q]);
                maxZ = Math.max(maxZ, sm.z[q]);
                hwMax = Math.max(hwMax, 0.5 * sm.width[q]);
            }
            for (int bz = (int) Math.floor(minZ - hwMax - 1); bz <= (int) Math.ceil(maxZ + hwMax + 1); bz++) {
                for (int bx = (int) Math.floor(minX - hwMax - 1); bx <= (int) Math.ceil(maxX + hwMax + 1); bx++) {
                    boolean inside = false;
                    for (int q = sm.mouthVertex; q + 1 < m && !inside; q++) {
                        double ex = sm.x[q + 1] - sm.x[q];
                        double ez = sm.z[q + 1] - sm.z[q];
                        double l2 = ex * ex + ez * ez;
                        double t = l2 > 0 ? Math.max(0, Math.min(1, ((bx - sm.x[q]) * ex + (bz - sm.z[q]) * ez) / l2)) : 0;
                        if (q == sm.mouthVertex && t <= 0) continue;
                        double dist = Math.hypot(sm.x[q] + t * ex - bx, sm.z[q] + t * ez - bz);
                        inside = dist < 0.5 * (sm.width[q] + t * (sm.width[q + 1] - sm.width[q]));
                    }
                    if (!inside) continue;
                    double base = height(island, bx, bz);
                    r4.sample(bx, bz, base, es);
                    if (es.landform != BlockSample.CHANNEL || es.stream != si) continue;
                    extBlocks++;
                    if (base >= SEA) extLand++;
                    extHighest = Math.max(extHighest, base - SEA);
                }
            }
        }
        report("mouth: the band of every extension lies over open sea (no extension channel block on base more than 1.5 above sea level)",
            extBlocks > 0 && extHighest <= 1.5, extBlocks + " extension channel blocks, " + extLand + " on base at or above sea level, highest "
                + extHighest + " above it");

        ChannelNetwork still = ChannelNetwork.extract(d.state, d.solve.routing, network("meanderMaxSlope", "0"), 0.0, 0.0);
        double narrowKm = 0;
        double narrowMoved = 0;
        for (int k = 0; k < d.network.streams.size(); k++) {
            ChannelNetwork.Stream a = d.network.streams.get(k);
            ChannelNetwork.Stream b = still.streams.get(k);
            for (int q = 0; q + 1 < a.x.length; q++) {
                if (0.5 * (a.width[q] + a.width[q + 1]) >= 9.0) continue;
                double len = Math.hypot(a.x[q + 1] - a.x[q], a.z[q + 1] - a.z[q]);
                narrowKm += len / 1000.0;
                if (distanceTo(b, 0.5 * (a.x[q] + a.x[q + 1]), 0.5 * (a.z[q] + a.z[q + 1])) > 1.0) narrowMoved += len / 1000.0;
            }
        }
        report("meanders: channels narrower than 9 blocks meander (centreline moved > 1 block against no meanders on at least a "
            + "quarter of their length)", narrowMoved >= 0.25 * narrowKm && narrowKm > 0.0,
            String.format(java.util.Locale.ROOT, "%.2f of %.2f km", narrowMoved, narrowKm));

        ChannelVectors v = sf.vectors;
        BlockSample s = new BlockSample();
        BlockSample connector = new BlockSample();
        long pairs = 0;
        long rises = 0;
        long topRises = 0;
        String firstRise = "";
        long diagonal = 0;
        long gaps = 0;
        long dry = 0;
        for (int st = 0; st < v.streamCount; st++) {
            int lx = Integer.MIN_VALUE;
            int lz = Integer.MIN_VALUE;
            double lw = Double.NaN;
            boolean lastMine = false;
            for (int q = v.start[st]; q + 1 < v.start[st + 1]; q++) {
                double len = Math.hypot(v.x[q + 1] - v.x[q], v.z[q + 1] - v.z[q]);
                int steps = Math.max(1, (int) Math.ceil(len / 0.5));
                for (int t = 0; t <= steps; t++) {
                    double f = (double) t / steps;
                    int bx = (int) Math.floor(v.x[q] + f * (v.x[q + 1] - v.x[q]) + 0.5);
                    int bz = (int) Math.floor(v.z[q] + f * (v.z[q + 1] - v.z[q]) + 0.5);
                    if (bx == lx && bz == lz) continue;
                    r4.sample(bx, bz, height(island, bx, bz), s);
                    boolean wet = s.landform == BlockSample.CHANNEL || s.landform == BlockSample.LAKE || s.landform == BlockSample.SEA;
                    if (!wet) dry++;
                    boolean mine = s.landform == BlockSample.CHANNEL && s.stream == st;
                    if (mine && lastMine) {
                        pairs++;
                        if (s.water > lw + 1e-4) {
                            rises++;
                            if (firstRise.isEmpty()) firstRise = " (first " + lx + "," + lz + " " + lw + " -> " + bx + "," + bz + " " + s.water + " stream " + st + ")";
                        }
                        if (Math.floor(s.water) > Math.floor(lw)) topRises++;
                    }
                    if (lx != Integer.MIN_VALUE && bx != lx && bz != lz) {
                        diagonal++;
                        if (!wetAt(r4, island, bx, lz, connector) && !wetAt(r4, island, lx, bz, connector)) gaps++;
                    }
                    lx = bx;
                    lz = bz;
                    lastMine = mine;
                    lw = s.water;
                }
            }
        }
        report("centreline walk: water never rises downstream within a stream, nor its top block; wetted blocks 4-connected along every stream",
            rises == 0 && topRises == 0 && dry == 0 && gaps == 0 && pairs > 0, pairs + " pairs, " + rises + " rises, " + topRises
                + " top-block rises" + firstRise + ", " + dry + " walk blocks dry, " + gaps + " of " + diagonal + " diagonal steps without a wet 4-connector");
        double[] k = curvature(v);
        System.out.println("INFO curvature of the stored lines: " + (long) k[0] + " points, " + (long) k[1] + " tighter than 1.5 widths, "
            + (long) k[2] + " tighter than 2 widths, largest width / radius " + k[3] + curvatureWhere);
    }

    /**
     * Revision 4 round 3, bend runs: one hand-drawn stream at the island's centre (no lake there), read through the island's
     * header and tiles: 60 blocks east, a right-angle turn, 60 blocks south, vertices every 4 blocks, width 10, depth 2, the
     * water falling 0.8 per block of arc. The bend's zone is (5 + BEND_MARGIN) tan(45 degrees) = 8 blocks each side of the
     * turn, so its run is arc [52, 68] at the level of vertex 17 (arc 68). Along the centreline the water never rises nor its
     * top block; every channel block within 4 blocks of the turn (its projection lies inside the run on either segment) carries
     * the run level; no two 4-adjacent channel blocks differ by 4 or more top blocks (the run's 12.8-block drop is spread over
     * its lead-in at BEND_LEAD_SLOPE).
     */
    static void bendRun(HydrologyResult r) {
        StoredForm sf = r.stored;
        double cx = 3072.0;
        double cz = 3072.0;
        int n = 31;
        float[] x = new float[n];
        float[] z = new float[n];
        float[] water = new float[n];
        float[] depth = new float[n];
        float[] width = new float[n];
        for (int q = 0; q < n; q++) {
            double arc = 4.0 * q;
            x[q] = (float) (q <= 15 ? cx - 60.0 + arc : cx);
            z[q] = (float) (q <= 15 ? cz : cz + arc - 60.0);
            water[q] = (float) (200.0 - 0.8 * arc);
            depth[q] = 2.0f;
            width[q] = 10.0f;
        }
        int cells = 8;
        double ox = cx - 128.0;
        double oz = cz - 128.0;
        int[] cellStart = new int[cells * cells + 1];
        int[] cellSegment = new int[cells * cells * (n - 1)];
        for (int c = 0; c < cells * cells; c++) {
            for (int q = 0; q < n - 1; q++) cellSegment[c * (n - 1) + q] = q;
            cellStart[c + 1] = (c + 1) * (n - 1);
        }
        ChannelVectors iv = sf.vectors;
        ChannelVectors v = ChannelVectors.of(new int[] { 0, n }, x, z, water, depth, width, new int[] { 1 }, new int[] { -1 },
            new byte[] { ChannelVectors.END_OCEAN }, iv.lakeLevel, iv.lakeNodes, ox, oz, cells, cells, cellStart, cellSegment);
        FluvialReader rd = new FluvialReader(sf.header, sf.source(), v);
        BlockSample s = new BlockSample();
        long pairs = 0;
        long rises = 0;
        long topRises = 0;
        int lx = Integer.MIN_VALUE;
        int lz = Integer.MIN_VALUE;
        double lw = Double.NaN;
        boolean last = false;
        for (int q = 0; q + 1 < n; q++) {
            for (int t = 0; t <= 8; t++) {
                int bx = (int) Math.floor(x[q] + t / 8.0 * (x[q + 1] - x[q]) + 0.5);
                int bz = (int) Math.floor(z[q] + t / 8.0 * (z[q + 1] - z[q]) + 0.5);
                if (bx == lx && bz == lz) continue;
                rd.sample(bx, bz, 100.0, s);
                boolean mine = s.landform == BlockSample.CHANNEL && s.stream == 0;
                if (mine && last) {
                    pairs++;
                    if (s.water > lw + 1e-4) rises++;
                    if (Math.floor(s.water) > Math.floor(lw)) topRises++;
                }
                lx = bx;
                lz = bz;
                lw = s.water;
                last = mine;
            }
        }
        report("bend run: no rise along a hand-drawn steep right-angle bend, nor of its top block", pairs > 100 && rises == 0 && topRises == 0,
            pairs + " pairs, " + rises + " rises, " + topRises + " top-block rises");
        // Independent review (M1): outside the run and its lead-in the water is the stored level. The lead-in binds only where
        // run level + BEND_LEAD_SLOPE x (52 - arc) is below the stored 200 - 0.8 arc, that is for arc above 41.4.
        long plain = 0;
        long lowered = 0;
        double worstLowered = 0.0;
        for (int arc = 4; arc <= 116; arc++) {
            if (arc > 40 && arc < 70) continue;
            int bx = arc <= 60 ? (int) cx - 60 + arc : (int) cx;
            int bz = arc <= 60 ? (int) cz : (int) cz + arc - 60;
            rd.sample(bx, bz, 100.0, s);
            if (s.landform != BlockSample.CHANNEL) continue;
            plain++;
            double stored = 200.0 - 0.8 * arc;
            if (Math.abs(s.water - stored) > 1e-3) {
                lowered++;
                worstLowered = Math.max(worstLowered, Math.abs(s.water - stored));
            }
        }
        report("bend run: outside the run and its lead-in the water is the stored level", plain > 60 && lowered == 0,
            plain + " centreline blocks, " + lowered + " off the stored level (worst " + worstLowered + ")");
        double runLevel = water[17];
        double zone = (5.0 + FluvialReader.BEND_MARGIN) * 1.0;
        int r0 = 64;
        int side = 2 * r0 + 1;
        double[] wl = new double[side * side];
        long near = 0;
        long off = 0;
        double worstOff = 0.0;
        for (int j = 0; j < side; j++) {
            for (int i = 0; i < side; i++) {
                int bx = (int) cx - r0 + i;
                int bz = (int) cz - r0 + j;
                rd.sample(bx, bz, 100.0, s);
                wl[j * side + i] = s.landform == BlockSample.CHANNEL ? s.water : Double.NaN;
                if (s.landform == BlockSample.CHANNEL && Math.hypot(bx - cx, bz - cz) <= 4.0) {
                    near++;
                    if (Math.abs(s.water - runLevel) > 1e-6) {
                        off++;
                        worstOff = Math.max(worstOff, Math.abs(s.water - runLevel));
                    }
                }
            }
        }
        report("bend run: every channel block within 4 blocks of the turn carries the run level (zone " + zone + " blocks each side)",
            near > 20 && off == 0, near + " blocks, " + off + " off the run level " + runLevel + " (worst " + worstOff + ")");
        long adjacent = 0;
        long four = 0;
        double largest = 0.0;
        for (int j = 0; j < side; j++) {
            for (int i = 0; i < side; i++) {
                double a = wl[j * side + i];
                if (Double.isNaN(a)) continue;
                for (int d = 0; d < 2; d++) {
                    int e = d == 0 ? (i + 1 < side ? j * side + i + 1 : -1) : (j + 1 < side ? (j + 1) * side + i : -1);
                    if (e < 0 || Double.isNaN(wl[e])) continue;
                    adjacent++;
                    largest = Math.max(largest, Math.abs(a - wl[e]));
                    if (Math.abs(Math.floor(a) - Math.floor(wl[e])) >= 4) four++;
                }
            }
        }
        report("bend run: no step of 4 or more top blocks between 4-adjacent channel blocks (lead-in before the run)",
            adjacent > 1000 && four == 0, adjacent + " pairs, " + four + " with a step of 4 or more, largest level difference " + largest);
    }

    /**
     * Revision 4 amendment, bend runs 2 (independent review M1): a second hand-drawn stream at the island's centre, x east and z
     * south from it, vertices every 4 blocks, water 200 - 0.3 x arc, depth 2: east 40 to B, a right-angle turn south, 16 to C,
     * a right-angle turn east, 20 to D (width 10 up to D), a right-angle turn south with the next vertex 16 wide (16 from there),
     * 40 to E, a 135-degree turn to the north-east, 10 steps of (4, -4). Zones: B [32, 48] and C [48, 64] touch and form one run;
     * D's zone takes the widest neighbouring width, (8 + 3) x 1 = 11, so [65, 87]; E's is (8 + 3) tan(67.5 degrees) = 26.6
     * blocks each side (above the tangent 1 of a right angle). Lines: no rise along the centreline nor of its top block; the
     * channel blocks within 7 blocks of B and of C carry one level, within 10 of D one level, within 15 of E one level; and the
     * B-C run is lowered to D's lead-in: its level is min(stored level at its end 64, D's level + BEND_LEAD_SLOPE x 1).
     */
    static void bendRun2(HydrologyResult r) {
        StoredForm sf = r.stored;
        double cx = 3072.0;
        double cz = 3072.0;
        List<double[]> pts = new ArrayList<>();
        for (int i = 0; i <= 10; i++) pts.add(new double[] { 4 * i, 0, 10 });
        for (int i = 1; i <= 4; i++) pts.add(new double[] { 40, 4 * i, 10 });
        for (int i = 1; i <= 5; i++) pts.add(new double[] { 40 + 4 * i, 16, 10 });
        for (int i = 1; i <= 10; i++) pts.add(new double[] { 60, 16 + 4 * i, 16 });
        for (int i = 1; i <= 10; i++) pts.add(new double[] { 60 + 4 * i, 56 - 4 * i, 16 });
        int n = pts.size();
        float[] x = new float[n];
        float[] z = new float[n];
        float[] water = new float[n];
        float[] depth = new float[n];
        float[] width = new float[n];
        double arc = 0.0;
        int at64 = -1;
        for (int q = 0; q < n; q++) {
            if (q > 0) arc += Math.hypot(pts.get(q)[0] - pts.get(q - 1)[0], pts.get(q)[1] - pts.get(q - 1)[1]);
            if (arc == 64.0) at64 = q;
            x[q] = (float) (cx + pts.get(q)[0]);
            z[q] = (float) (cz + pts.get(q)[1]);
            water[q] = (float) (200.0 - 0.3 * arc);
            depth[q] = 2.0f;
            width[q] = (float) pts.get(q)[2];
        }
        int cells = 8;
        int[] cellStart = new int[cells * cells + 1];
        int[] cellSegment = new int[cells * cells * (n - 1)];
        for (int c = 0; c < cells * cells; c++) {
            for (int q = 0; q < n - 1; q++) cellSegment[c * (n - 1) + q] = q;
            cellStart[c + 1] = (c + 1) * (n - 1);
        }
        ChannelVectors iv = sf.vectors;
        ChannelVectors v = ChannelVectors.of(new int[] { 0, n }, x, z, water, depth, width, new int[] { 1 }, new int[] { -1 },
            new byte[] { ChannelVectors.END_OCEAN }, iv.lakeLevel, iv.lakeNodes, cx - 128.0, cz - 128.0, cells, cells, cellStart, cellSegment);
        FluvialReader rd = new FluvialReader(sf.header, sf.source(), v);
        BlockSample s = new BlockSample();
        long pairs = 0;
        long rises = 0;
        long topRises = 0;
        int lx = Integer.MIN_VALUE;
        int lz = Integer.MIN_VALUE;
        double lw = Double.NaN;
        boolean last = false;
        for (int q = 0; q + 1 < n; q++) {
            for (int t = 0; t <= 12; t++) {
                int bx = (int) Math.floor(x[q] + t / 12.0 * (x[q + 1] - x[q]) + 0.5);
                int bz = (int) Math.floor(z[q] + t / 12.0 * (z[q + 1] - z[q]) + 0.5);
                if (bx == lx && bz == lz) continue;
                rd.sample(bx, bz, 100.0, s);
                boolean mine = s.landform == BlockSample.CHANNEL && s.stream == 0;
                if (mine && last) {
                    pairs++;
                    if (s.water > lw + 1e-4) rises++;
                    if (Math.floor(s.water) > Math.floor(lw)) topRises++;
                }
                lx = bx;
                lz = bz;
                lw = s.water;
                last = mine;
            }
        }
        report("bend run 2: no rise along two right-angle bends, a widening bend and a 135-degree bend on a fall, nor of the top block",
            pairs > 150 && rises == 0 && topRises == 0, pairs + " pairs, " + rises + " rises, " + topRises + " top-block rises");
        double[][] centres = { { 40, 0, 7 }, { 40, 16, 7 }, { 60, 16, 10 }, { 60, 56, 15 } };
        double[] lo = new double[4];
        double[] hi = new double[4];
        long[] count = new long[4];
        for (int k = 0; k < 4; k++) {
            lo[k] = Double.POSITIVE_INFINITY;
            hi[k] = Double.NEGATIVE_INFINITY;
            int rr = (int) centres[k][2];
            for (int j = -rr; j <= rr; j++) {
                for (int i = -rr; i <= rr; i++) {
                    if (i * i + j * j > rr * rr) continue;
                    rd.sample((int) (cx + centres[k][0]) + i, (int) (cz + centres[k][1]) + j, 100.0, s);
                    if (s.landform != BlockSample.CHANNEL) continue;
                    count[k]++;
                    lo[k] = Math.min(lo[k], s.water);
                    hi[k] = Math.max(hi[k], s.water);
                }
            }
        }
        boolean bc = count[0] > 20 && count[1] > 20 && lo[0] == hi[0] && lo[1] == hi[1] && lo[0] == lo[1];
        report("bend run 2: the touching zones of the two right-angle bends form one run (one level within 7 blocks of both)", bc,
            count[0] + " and " + count[1] + " blocks, levels " + lo[0] + ".." + hi[0] + " and " + lo[1] + ".." + hi[1]);
        report("bend run 2: a bend's zone takes the widest neighbouring width (one level within 10 blocks of the widening bend)",
            count[2] > 30 && lo[2] == hi[2], count[2] + " blocks, levels " + lo[2] + ".." + hi[2]);
        report("bend run 2: a turn above 90 degrees has a zone beyond the tangent 1 (one level within 15 blocks of the 135-degree bend)",
            count[3] > 60 && lo[3] == hi[3], count[3] + " blocks, levels " + lo[3] + ".." + hi[3]);
        // Revision 5a: the lead-in of the run below lowers a run by at most that run's own drop (D: 22 blocks of arc at 0.3)
        // plus bendInherit, and by no more than that run lies below the stored level at its start (arc 65).
        double lead = Math.min((double) water[at64], lo[2] + FluvialReader.BEND_LEAD_SLOPE * (65.0 - 64.0));
        double inherit = Math.min(0.3 * 22.0 + sf.header.read.bendInherit, (200.0 - 0.3 * 65.0) - lo[2]);
        double expected = Math.max(lead, water[at64] - inherit);
        report("bend run 2: a run is lowered to the lead-in of the run below it, by at most that run's own drop plus bendInherit (B-C run = "
            + "max(min(stored level at its end, D's level + BEND_LEAD_SLOPE x 1), stored level at its end - min(6.6 + bendInherit, D below "
            + "the stored level at its start)))", at64 > 0 && Math.abs(lo[0] - expected) < 1e-4 && expected < water[at64] - 1.0
            && lead < expected - 1.0, "B-C run " + lo[0] + ", expected " + expected + ", lead-in alone " + lead + ", stored at its end "
            + water[at64] + ", D's run " + lo[2]);
        ReadParameters unlimited = sf.header.read.copy();
        unlimited.set("bendInherit", "-1");
        StoredForm.Header uh = sf.header;
        FluvialReader r4 = new FluvialReader(new StoredForm.Header(uh.originX, uh.originZ, uh.spacing, uh.width, uh.height, uh.seaLevel,
            unlimited), sf.source(), v);
        r4.sample((int) cx + 40, (int) cz, 100.0, s);
        double bOff = s.water;
        r4.sample((int) cx + 60, (int) cz + 16, 100.0, s);
        double dOff = s.water;
        report("bend run 2, bendInherit -1: revision 4's unlimited inheritance (B-C run = min(stored level at its end, D's level + "
            + "BEND_LEAD_SLOPE x 1)), lower than with the limit", Math.abs(bOff - Math.min((double) water[at64], dOff + FluvialReader.BEND_LEAD_SLOPE))
            < 1e-9 && bOff < lo[0] - 1.0, "B-C run " + bOff + ", D's run " + dOff + " (with the limit " + lo[0] + ")");
    }

    /** Checksum of a read layer over the fixture island: every fourth block of the lattice box on the exact base. */
    static String readChecksum(FluvialReader rd, SyntheticIsland island) {
        java.security.MessageDigest md;
        try {
            md = java.security.MessageDigest.getInstance("SHA-256");
        } catch (java.security.NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
        BlockSample s = new BlockSample();
        int size = (int) ((N - 1) * SPACING);
        java.nio.ByteBuffer b = java.nio.ByteBuffer.allocate(26);
        for (int z = 0; z < size; z += 4) {
            for (int x = 0; x < size; x += 4) {
                rd.sample(x, z, height(island, x, z), s);
                b.clear();
                b.putLong(Double.doubleToRawLongBits(s.height)).putLong(Double.doubleToRawLongBits(s.water))
                    .putLong(Double.doubleToRawLongBits(s.floor)).put(s.landform).put((byte) (s.absolute ? 1 : 0));
                md.update(b.array(), 0, b.position());
            }
        }
        StringBuilder sb = new StringBuilder();
        for (byte x : md.digest()) sb.append(Character.forDigit((x >> 4) & 15, 16)).append(Character.forDigit(x & 15, 16));
        return sb.toString();
    }

    /**
     * Amendment 2: whether block (x, z) lies within a valley side's farthest reach of some segment the stored index lists for
     * its cell: closer to the segment's wetted edge than sideReach + its bank zone (the side's reach of sideReach + the zone -
     * the bench, counted from the bench's outer edge). The true distance, not BlockSample.distanceToWater (which stops at
     * waterSearch).
     */
    static boolean withinSideCap(ChannelVectors v, ReadParameters rp, int x, int z) {
        int cx = (int) Math.floor((x - v.indexOriginX) / ChannelVectors.INDEX_CELL);
        int cz = (int) Math.floor((z - v.indexOriginZ) / ChannelVectors.INDEX_CELL);
        if (cx < 0 || cz < 0 || cx >= v.cellsX || cz >= v.cellsZ) return false;
        int c = cz * v.cellsX + cx;
        for (int k = v.cellStart[c]; k < v.cellStart[c + 1]; k++) {
            int q = v.cellSegment[k];
            double ex = v.x[q + 1] - v.x[q];
            double ez = v.z[q + 1] - v.z[q];
            double len2 = ex * ex + ez * ez;
            double tt = len2 > 0.0 ? Math.max(0.0, Math.min(1.0, ((x - v.x[q]) * ex + (z - v.z[q]) * ez) / len2)) : 0.0;
            double w = v.width[q] + tt * (v.width[q + 1] - v.width[q]);
            double e = Math.hypot(v.x[q] + tt * ex - x, v.z[q] + tt * ez - z) - Math.max(0.5 * w, rp.minHalfWidth);
            if (e < rp.sideReach + Math.max(rp.bankBlendWidths * w, rp.minBankBlocks)) return true;
        }
        return false;
    }

    /** A reader over the same stored arrays with some read parameters changed. */
    static FluvialReader readerWith(StoredForm sf, ChannelVectors v, String... nameValue) {
        return readerWith(sf, sf.source(), v, nameValue);
    }

    static FluvialReader readerWith(StoredForm sf, TileSource tiles, ChannelVectors v, String... nameValue) {
        ReadParameters p = sf.header.read.copy();
        for (int i = 0; i < nameValue.length; i += 2) p.set(nameValue[i], nameValue[i + 1]);
        StoredForm.Header h = sf.header;
        return new FluvialReader(new StoredForm.Header(h.originX, h.originZ, h.spacing, h.width, h.height, h.seaLevel, p), tiles, v);
    }

    /** The same tiles with every rock value set (0: soil slopes everywhere; 255: cliffs everywhere). */
    static TileSource withRock(TileSource tiles, int value) {
        java.util.concurrent.ConcurrentHashMap<Long, StoredForm.Tile> made = new java.util.concurrent.ConcurrentHashMap<>();
        byte[] rock = new byte[StoredForm.EDGE * StoredForm.EDGE];
        java.util.Arrays.fill(rock, (byte) value);
        return (tx, tz) -> {
            StoredForm.Tile t = tiles.tile(tx, tz);
            if (t == null) return null;
            return made.computeIfAbsent((long) tz << 32 | (tx & 0xffffffffL), k -> new StoredForm.Tile(t.tx, t.tz, t.dz, t.zFinal, t.flags, t.lake,
                value == 0 ? null : rock));
        };
    }

    /**
     * Revision 5a, rock: every stored rock value is Drivers.rockValue of its node (erodibility, rain, mean slope of the base), the
     * island has soil nodes and harder ones, and the reader's sideHardness is 0 where the 16 nodes around a block hold 0 and
     * 1 where they hold 255 (the island fixture has no such block; the profile fixture reads tiles of 255).
     */
    static void rockValues(HydrologySolver.Detailed d, HydrologyInput in) {
        StoredForm sf = d.result.stored;
        TileSource src = sf.source();
        FluvialReader reader = d.result.reader();
        long nodes = 0;
        long wrong = 0;
        long zero = 0;
        long full = 0;
        long between = 0;
        long readerOff = 0;
        long readerChecked = 0;
        boolean mapping = Drivers.sideHardness(Drivers.MOUNTAIN, 0.3f, 0f) == 1f && Drivers.sideHardness(Drivers.MOUNTAIN, 1.4f, 0f) == 0f
            && Drivers.sideHardness(1.0f, 0.3f, 0f) == 0f && Drivers.sideHardness(0.6f, 0.3f, 0f) == 1f
            && Math.abs(Drivers.sideHardness(0.8f, 0.3f, 0f) - 0.5f) < 1e-6f && Math.abs(Drivers.sideHardness(Drivers.MOUNTAIN, 0.85f, 0f) - 0.5f) < 1e-6f
            && Drivers.sideHardness(2.2f, 0.25f, 0f) == 0f && Drivers.sideHardness(Drivers.MOUNTAIN, 0.3f, 0.25f) == 1f
            && Drivers.sideHardness(Drivers.MOUNTAIN, 0.3f, 0.4f) == 0f && Math.abs(Drivers.sideHardness(Drivers.MOUNTAIN, 0.3f, 0.325f) - 0.5f) < 1e-6f;
        for (int j = 2; j < N - 3; j++) {
            for (int i = 2; i < N - 3; i++) {
                StoredForm.Tile t = src.tile(i / StoredForm.TILE, j / StoredForm.TILE);
                if (t == null) continue;
                int e = (j - (t.tz * StoredForm.TILE - StoredForm.APRON_LO)) * StoredForm.EDGE + (i - (t.tx * StoredForm.TILE - StoredForm.APRON_LO));
                int stored = t.rock == null ? 0 : t.rock[e] & 0xFF;
                int q = j * N + i;
                int want = Drivers.rockValue(in.baseElevation, in.erodibility, in.rain, N, N, SPACING, q);
                nodes++;
                if (stored != want) wrong++;
                if (want == 0) zero++;
                else if (want == 255) full++;
                else between++;
                // The block half a spacing beyond the node reads the 16 nodes i - 1 .. i + 2, j - 1 .. j + 2.
                boolean all0 = true;
                boolean all255 = true;
                for (int b = -1; b <= 2; b++) {
                    for (int a = -1; a <= 2; a++) {
                        int w = Drivers.rockValue(in.baseElevation, in.erodibility, in.rain, N, N, SPACING, q + b * N + a);
                        all0 &= w == 0;
                        all255 &= w == 255;
                    }
                }
                if (all0 || all255) {
                    readerChecked++;
                    double got = reader.sideHardness((int) (i * SPACING + SPACING / 2), (int) (j * SPACING + SPACING / 2));
                    if (Math.abs(got - (all0 ? 0.0 : 1.0)) > 1e-9) readerOff++;
                }
            }
        }
        report("revision 5a, rock: every stored rock value is Drivers.rockValue of its node (255 x sideHardness of erodibility, rain and the mean "
            + "slope of the base around); the island has soil nodes and harder ones; the reader's sideHardness is 0 among soil nodes (and 1 among "
            + "full cliff nodes, where there are any); in flat country mountain and plateau rock under an arid sky are 1, under a humid sky 0, "
            + "hills 0, rock or sky halfway 0.5; in country steeper than 0.4 everything is 0", mapping && nodes > 100000
            && wrong == 0 && zero > 1000 && full + between > 100 && readerChecked > 1000 && readerOff == 0, wrong + " of " + nodes
            + " nodes wrong; " + zero + " soil, " + full + " full cliff, " + between + " between; reader off at " + readerOff + " of "
            + readerChecked + " blocks");
    }

    /**
     * Revision 5a on the island. The off values (sideReach 0, bendInherit -1) read exactly as revision 4 did (the checksum
     * of the revision-4 read layer over this island, from the frozen revision-4 package, is pinned here). With the defaults:
     * at sideReach or more from every water a block differs from the off values only where the side beyond a wide channel's
     * bench lowered it or a floor raised it (revision 4's wider bank zone apart); the valley side only lowers, and only within its reach; the wetted set is unchanged and no channel water lies lower; a dry block
     * beside channel water stands at or above it and within freeboard + 3 of the highest water beside it.
     */
    static void revision5a(HydrologySolver.Detailed d, SyntheticIsland island) {
        StoredForm sf = d.result.stored;
        FluvialReader on = d.result.reader();
        FluvialReader off = readerWith(sf, sf.vectors, "sideReach", "0", "bendInherit", "-1");
        String sum = readChecksum(off, island);
        report("revision 5a, off values (sideReach 0, bendInherit -1) = the revision-4 read layer (pinned checksum of the frozen package)",
            sum.equals(PINNED_READ_REV4), sum);
        ReadParameters rp = sf.header.read;
        int size = (int) ((N - 1) * SPACING);
        long[] c = new long[10];
        double[] worst = new double[2];
        long[] where = new long[1];
        java.util.concurrent.atomic.AtomicLong benchFar = new java.util.concurrent.atomic.AtomicLong();
        double[] reachMost = new double[1];
        java.util.stream.IntStream.range(0, size / 256 + 1).parallel().forEach(band -> {
            BlockSample s = new BlockSample();
            BlockSample o = new BlockSample();
            long[] local = new long[10];
            double worstCut = 0.0;
            double worstRing = 0.0;
            long worstAt = 0;
            int za = band * 256;
            int zb = Math.min(size, za + 256);
            int w = size;
            int rows = zb - za + 2;
            float[] hgt = new float[rows * w];
            float[] wl = new float[rows * w];
            byte[] cls = new byte[rows * w];
            for (int zz = 0; zz < rows; zz++) {
                int z = za - 1 + zz;
                for (int x = 0; x < w; x++) {
                    double base = height(island, x, z);
                    on.sample(x, z, base, s);
                    int q = zz * w + x;
                    hgt[q] = (float) s.height;
                    wl[q] = (float) s.water;
                    cls[q] = s.owned ? s.landform : -1;
                    if (zz == 0 || zz == rows - 1 || !s.owned) continue;
                    off.sample(x, z, base, o);
                    boolean wet = s.landform == BlockSample.CHANNEL || s.landform == BlockSample.LAKE;
                    if (s.distanceToWater >= rp.sideReach && o.distanceToWater >= rp.sideReach && o.landform == BlockSample.BANK) local[9]++;
                    if (s.distanceToWater >= rp.sideReach && o.distanceToWater >= rp.sideReach && o.landform != BlockSample.BANK) {
                        local[0]++;
                        if (Double.doubleToRawLongBits(s.height) != Double.doubleToRawLongBits(o.height) || s.landform != o.landform
                            || s.absolute != o.absolute) {
                            if (s.sideCut > 0.0 || s.absolute) benchFar.incrementAndGet();
                            else local[1]++;
                        }
                    }
                    if (!wet && s.sideCut != 0.0) {
                        local[2]++;
                        if (!(s.sideCut > 0.0) || !withinSideCap(sf.vectors, rp, x, z)) local[3]++;
                        worstCut = Math.max(worstCut, s.sideCut);
                        synchronized (reachMost) {
                            reachMost[0] = Math.max(reachMost[0], s.sideWide);
                        }
                    }
                    if ((s.landform == BlockSample.CHANNEL) != (o.landform == BlockSample.CHANNEL)
                        || (s.landform == BlockSample.LAKE) != (o.landform == BlockSample.LAKE)) local[4]++;
                    if (s.landform == BlockSample.CHANNEL && s.water < o.water - 1e-12) local[5]++;
                }
            }
            for (int zz = 1; zz < rows - 1; zz++) {
                for (int x = 1; x < w - 1; x++) {
                    int q = zz * w + x;
                    if (cls[q] < 0 || cls[q] == BlockSample.CHANNEL || cls[q] == BlockSample.LAKE || cls[q] == BlockSample.SEA) continue;
                    double high = Double.NEGATIVE_INFINITY;
                    for (int j : new int[] { q - 1, q + 1, q - w, q + w }) if (cls[j] == BlockSample.CHANNEL) high = Math.max(high, wl[j]);
                    if (high == Double.NEGATIVE_INFINITY) continue;
                    local[6]++;
                    if (hgt[q] < high - 1e-3) local[7]++;
                    if (hgt[q] > high + rp.freeboard + 3.0) local[8]++;
                    if (hgt[q] - high > worstRing) {
                        worstRing = hgt[q] - high;
                        worstAt = (long) x << 32 | (za - 1 + zz);
                    }
                }
            }
            synchronized (c) {
                for (int k = 0; k < 10; k++) c[k] += local[k];
                worst[0] = Math.max(worst[0], worstCut);
                if (worstRing > worst[1]) {
                    worst[1] = worstRing;
                    where[0] = worstAt;
                }
            }
        });
        report("revision 5a: at sideReach or more from every water (the reported distance stops there) a block differs from the off values only "
            + "where a valley side lowered it (beyond a bench, or climbing further than sideReach) or a floor raised it (revision 4's bank zone of "
            + "0.75 widths apart)",
            c[0] > 1000000 && c[1] == 0 && c[9] > 1000, c[1] + " of " + c[0] + " blocks differ otherwise; " + benchFar.get() + " lowered or raised "
            + "beyond a bench; " + c[9] + " blocks in the old bank zone");
        System.out.println("INFO revision 5a on the island: largest reach of a side that lowered a block " + reachMost[0] + " (the least cap, "
            + "sideReach + minBankBlocks, is " + (rp.sideReach + rp.minBankBlocks) + ")");
        report("revision 5a: the valley side only lowers, and only within its reach (sideReach + the bank zone from some segment's wetted edge, "
            + "the true distance)", c[2] > 10000 && c[3] == 0, c[2] + " blocks lowered, " + c[3] + " not lowered or beyond the reach, largest cut "
            + worst[0]);
        report("revision 5a: the wetted set is that of the off values, and no channel water lies below theirs", c[4] == 0 && c[5] == 0,
            c[4] + " blocks wetted otherwise, " + c[5] + " channel blocks lower");
        report("revision 5a: a dry block beside channel water stands at or above it and within freeboard + 3 of the highest beside it",
            c[6] > 10000 && c[7] == 0 && c[8] == 0, c[6] + " ring blocks, " + c[7] + " below, " + c[8] + " above, highest " + worst[1] + " at " + (where[0] >> 32) + "," + (int) where[0]);
    }

    /**
     * Revision 5a, a steep stream drawn by hand at the island's centre through the island's header and tiles: a staircase of
     * six legs of 32 blocks, east and south in turn, vertices every 4 blocks, width 10, water 700 - 2.2 x arc (steeper than
     * the lead-in slope 2), depth 2. Every right-angle bend has a run of (5 + 3) x 1 = 8 blocks each side, so runs of 16 with
     * 16 between them and an own drop of 35.2 each. Lines: no rise along the centreline; the water lies at most two own drops
     * plus bendInherit below the stored level (with bendInherit -1, revision 4, it sinks further with every bend); no lead-in
     * lies further below the stored level than its run does at its start; in a slot
     * (base 40 above the nearest water) no dry block beside the water is below it, or 6 or more top blocks above the
     * highest water beside it unless the water itself falls 6 or more within 4 blocks, as it does below each run here (with the
     * off values there are such walls all along: their water lies up to 194 below the stored level); under a base of 800
     * the side only lowers and keeps the share e / sideReach of a rise of the base; over a pit
     * (ground far below the water) every raised block that is not beside water stands at most freeboard + leveeSlope per
     * block of distance (between block centres, with 2 blocks of tolerance for the bend bound inside a segment) above every
     * channel water within 16 blocks that lies across it from its own channel (amendment 2: the stream's own water along its
     * channel bounds no bank floor below the level beside it), and away from the stream's ends at most freeboard above the
     * stored level at its projection.
     */
    /** Steep-stream fixture: files the depth below the stored level of the centreline block at arc under the lead-in toward
     * run m (lead[m], arcs between the runs and before the first) or, at a run's first block, under that run (atRun[m]). */
    static void leadIn(double[] lead, double[] atRun, double arc, double depth) {
        double u = arc + 8.0;
        int j = (int) Math.floor(u / 32.0);
        double r = u - 32.0 * j;
        if (r == 0.0 && j >= 1 && j <= 5) atRun[j] = depth;
        else if ((r > 16.0 || j == 0) && j + 1 <= 5) lead[j + 1] = Math.max(lead[j + 1], depth);
    }

    static void steepStream(HydrologyResult r) {
        StoredForm sf = r.stored;
        double cx = 3072.0;
        double cz = 3072.0;
        List<double[]> pts = new ArrayList<>();
        pts.add(new double[] { -48, -48 });
        for (int leg = 0; leg < 6; leg++) {
            for (int i = 1; i <= 8; i++) {
                double[] last = pts.get(pts.size() - 1);
                pts.add(leg % 2 == 0 ? new double[] { last[0] + 4, last[1] } : new double[] { last[0], last[1] + 4 });
            }
        }
        int n = pts.size();
        float[] x = new float[n];
        float[] z = new float[n];
        float[] water = new float[n];
        float[] depth = new float[n];
        float[] width = new float[n];
        for (int q = 0; q < n; q++) {
            x[q] = (float) (cx + pts.get(q)[0]);
            z[q] = (float) (cz + pts.get(q)[1]);
            water[q] = (float) (700.0 - 2.2 * 4.0 * q);
            depth[q] = 2.0f;
            width[q] = 10.0f;
        }
        int cells = 8;
        int[] cellStart = new int[cells * cells + 1];
        int[] cellSegment = new int[cells * cells * (n - 1)];
        for (int c = 0; c < cells * cells; c++) {
            for (int q = 0; q < n - 1; q++) cellSegment[c * (n - 1) + q] = q;
            cellStart[c + 1] = (c + 1) * (n - 1);
        }
        ChannelVectors iv = sf.vectors;
        ChannelVectors v = ChannelVectors.of(new int[] { 0, n }, x, z, water, depth, width, new int[] { 1 }, new int[] { -1 },
            new byte[] { ChannelVectors.END_OCEAN }, iv.lakeLevel, iv.lakeNodes, cx - 128.0, cz - 128.0, cells, cells, cellStart, cellSegment);
        FluvialReader on = new FluvialReader(sf.header, withRock(sf.source(), 0), v);
        FluvialReader off = readerWith(sf, v, "sideReach", "0", "bendInherit", "-1");
        ReadParameters rp = sf.header.read;
        BlockSample s = new BlockSample();
        double own = 2.2 * 16.0;
        long pairs = 0;
        long rises = 0;
        long topRises = 0;
        double deepest = 0.0;
        double deepestOff = 0.0;
        double[][] lead = new double[2][6];
        double[][] atRun = new double[2][6];
        int lx = Integer.MIN_VALUE;
        int lz = Integer.MIN_VALUE;
        double lw = Double.NaN;
        boolean last = false;
        for (int q = 0; q + 1 < n; q++) {
            for (int t = 0; t <= 8; t++) {
                int bx = (int) Math.floor(x[q] + t / 8.0 * (x[q + 1] - x[q]) + 0.5);
                int bz = (int) Math.floor(z[q] + t / 8.0 * (z[q + 1] - z[q]) + 0.5);
                if (bx == lx && bz == lz) continue;
                double stored = 700.0 - 2.2 * (4.0 * q + 0.5 * t);
                on.sample(bx, bz, 800.0, s);
                boolean mine = s.landform == BlockSample.CHANNEL && s.stream == 0;
                if (mine && last) {
                    pairs++;
                    if (s.water > lw + 1e-4) rises++;
                    if (Math.floor(s.water) > Math.floor(lw)) topRises++;
                }
                if (mine) deepest = Math.max(deepest, stored - s.water);
                // The block lies on its axis-parallel segment: its own arc and the stored level there.
                double arc = 4.0 * q + Math.abs(bx - x[q]) + Math.abs(bz - z[q]);
                if (mine) leadIn(lead[0], atRun[0], arc, 700.0 - 2.2 * arc - s.water);
                lx = bx;
                lz = bz;
                lw = s.water;
                last = mine;
                off.sample(bx, bz, 800.0, s);
                if (s.landform == BlockSample.CHANNEL) deepestOff = Math.max(deepestOff, stored - s.water);
                if (s.landform == BlockSample.CHANNEL) leadIn(lead[1], atRun[1], arc, 700.0 - 2.2 * arc - s.water);
            }
        }
        report("revision 5a, steep stream: no rise along its centreline nor of its top block", pairs > 150 && rises == 0 && topRises == 0,
            pairs + " pairs, " + rises + " rises, " + topRises + " top-block rises");
        report("revision 5a, steep stream: the water lies at most two own drops of a run plus bendInherit below the stored level; with "
            + "bendInherit -1 it sinks further with every bend", deepest <= 2.0 * own + rp.bendInherit + 2.0 && deepestOff > 3.0 * own,
            "deepest " + deepest + " (limit " + (2.0 * own + rp.bendInherit) + " and 2 for the block's own place), revision 4 " + deepestOff);
        int[] deeper = new int[2];
        for (int k = 0; k < 2; k++) for (int m = 1; m <= 5; m++) if (lead[k][m] > atRun[k][m] + 1e-3) deeper[k]++;
        report("revision 5a, steep stream: no lead-in lies further below the stored level than its run does at its start (with bendInherit -1 "
            + "every one does)", deeper[0] == 0 && deeper[1] == 5 && atRun[0][1] > 1.0, deeper[0] + " of 5 lead-ins deeper than their run, with "
            + "bendInherit -1 " + deeper[1] + "; first run " + atRun[0][1] + " below the stored level at its start, its lead-in at most " + lead[0][1]);
        int x0 = (int) cx - 80;
        int z0 = (int) cz - 80;
        int w = 256;
        double[][] hgt = new double[3][w * w];
        double[][] wl = new double[3][w * w];
        byte[][] cls = new byte[3][w * w];
        boolean[] raised = new boolean[w * w];
        long cutBad = 0;
        long lowered = 0;
        long notMonotone = 0;
        long kept = 0;
        long keptBad = 0;
        BlockSample s2 = new BlockSample();
        for (int j = 0; j < w; j++) {
            for (int i = 0; i < w; i++) {
                int q = j * w + i;
                on.sample(x0 + i, z0 + j, 800.0, s);
                hgt[0][q] = s.height;
                wl[0][q] = s.water;
                cls[0][q] = s.landform;
                boolean dry = s.landform != BlockSample.CHANNEL && s.landform != BlockSample.LAKE && s.landform != BlockSample.SEA;
                if (dry && s.sideCut != 0.0) {
                    lowered++;
                    if (!(s.sideCut > 0.0)) cutBad++;
                }
                on.sample(x0 + i, z0 + j, 807.0, s2);
                if (dry && s2.height < s.height - 1e-9) notMonotone++;
                // The reported distance stops at waterSearch; the ground stands far above the water, so the reach is at its cap.
                if (dry && s.sideCut > 0.0 && s2.sideCut > 0.0 && !s.absolute && !s2.absolute && s.distanceToWater < rp.waterSearch) {
                    kept++;
                    if (Math.abs(s2.height - s.height - 7.0 * s.distanceToWater / profileReach(rp, 0.0, 10.0, 1000.0)) > 1e-9) keptBad++;
                }
                off.sample(x0 + i, z0 + j, 800.0, s);
                hgt[1][q] = s.height;
                wl[1][q] = s.water;
                cls[1][q] = s.landform;
                on.sample(x0 + i, z0 + j, 100.0, s);
                hgt[2][q] = s.height;
                wl[2][q] = s.water;
                cls[2][q] = s.landform;
                raised[q] = s.absolute && s.landform != BlockSample.CHANNEL && s.landform != BlockSample.LAKE && s.landform != BlockSample.SEA;
            }
        }
        // The slot of the wall line: its base stands 40 above the nearest water (of the defaults) within 17 blocks.
        for (int j = 0; j < w; j++) {
            for (int i = 0; i < w; i++) {
                int q = j * w + i;
                if (cls[0][q] == BlockSample.CHANNEL) continue;
                int near = Integer.MAX_VALUE;
                double level = Double.NaN;
                for (int dj = Math.max(-17, -j); dj <= 17 && j + dj < w; dj++) {
                    for (int di = Math.max(-17, -i); di <= 17 && i + di < w; di++) {
                        int a = (j + dj) * w + i + di;
                        if (cls[0][a] != BlockSample.CHANNEL || di * di + dj * dj >= near) continue;
                        near = di * di + dj * dj;
                        level = wl[0][a];
                    }
                }
                if (Double.isNaN(level)) continue;
                on.sample(x0 + i, z0 + j, level + 40.0, s);
                hgt[0][q] = s.height;
                off.sample(x0 + i, z0 + j, level + 40.0, s);
                hgt[1][q] = s.height;
            }
        }
        long[] ring = new long[3];
        long[] below = new long[3];
        long[] walls = new long[3];
        long[] wallsAway = new long[3];
        for (int k = 0; k < 3; k++) {
            for (int j = 1; j < w - 1; j++) {
                for (int i = 1; i < w - 1; i++) {
                    int q = j * w + i;
                    if (cls[k][q] == BlockSample.CHANNEL || cls[k][q] == BlockSample.LAKE || cls[k][q] == BlockSample.SEA) continue;
                    double high = Double.NEGATIVE_INFINITY;
                    for (int m : new int[] { q - 1, q + 1, q - w, q + w }) {
                        if (cls[k][m] != BlockSample.CHANNEL) continue;
                        high = Math.max(high, wl[k][m]);
                        if (hgt[k][q] < wl[k][m] - 1e-9) below[k]++;
                    }
                    if (high == Double.NEGATIVE_INFINITY) continue;
                    ring[k]++;
                    if (Math.floor(hgt[k][q]) - Math.floor(high) < 6.0) continue;
                    walls[k]++;
                    // A fall of the water itself (a step of 6 or more top blocks between wetted 4-neighbours) within 4 blocks.
                    boolean fall = false;
                    for (int dj = -4; dj <= 4 && !fall; dj++) {
                        for (int di = -4; di <= 4 && !fall; di++) {
                            int a = (j + dj) * w + i + di;
                            if (j + dj < 1 || i + di < 1 || j + dj >= w - 1 || i + di >= w - 1 || cls[k][a] != BlockSample.CHANNEL) continue;
                            for (int m : new int[] { a - 1, a + 1, a - w, a + w }) {
                                if (cls[k][m] == BlockSample.CHANNEL && Math.abs(Math.floor(wl[k][a]) - Math.floor(wl[k][m])) >= 6.0) fall = true;
                            }
                        }
                    }
                    if (!fall) wallsAway[k]++;
                }
            }
        }
        report("revision 5a, steep stream in a slot: no dry block beside the water is below it, or 6 or more top blocks above the highest "
            + "water beside it unless the water itself falls 6 or more within 4 blocks (the off values leave such walls all along)", ring[0] > 300 && below[0] == 0 && wallsAway[0] == 0 && wallsAway[1] > 100,
            ring[0] + " ring blocks, " + below[0] + " below, " + walls[0] + " walls, " + wallsAway[0] + " of them away from a fall of the water (off "
            + "values: " + walls[1] + " and " + wallsAway[1] + " of " + ring[1] + ")");
        report("revision 5a, steep stream in a slot: the side only lowers, within its reach; ground above it keeps the share e / reach of "
            + "its height (a base 7 higher ends 7 e / reach higher, the reach at its cap), so a higher base never ends lower", lowered > 5000 && cutBad == 0
            && notMonotone == 0 && kept > 5000 && keptBad == 0, lowered + " blocks lowered, " + cutBad + " not lowered or beyond the reach, "
            + notMonotone + " lower with the base 7 higher, " + keptBad + " of " + kept + " off the share");
        long capped = 0;
        long overCap = 0;
        long overLevel = 0;
        double worstOver = 0.0;
        for (int j = 17; j < w - 17; j++) {
            for (int i = 17; i < w - 17; i++) {
                int q = j * w + i;
                if (!raised[q]) continue;
                boolean beside = cls[2][q - 1] == BlockSample.CHANNEL || cls[2][q + 1] == BlockSample.CHANNEL || cls[2][q - w] == BlockSample.CHANNEL
                    || cls[2][q + w] == BlockSample.CHANNEL;
                if (beside) continue;
                capped++;
                // The block's projection on the drawn line (nearest point, the first segment on ties) and the stored level there.
                int bx = x0 + i;
                int bz = z0 + j;
                double best = Double.POSITIVE_INFINITY;
                double px = 0.0;
                double pz = 0.0;
                double arc = 0.0;
                for (int k = 0; k + 1 < n; k++) {
                    double ex = x[k + 1] - x[k];
                    double ez = z[k + 1] - z[k];
                    double tt = Math.max(0.0, Math.min(1.0, ((bx - x[k]) * ex + (bz - z[k]) * ez) / (ex * ex + ez * ez)));
                    double cxk = x[k] + tt * ex;
                    double czk = z[k] + tt * ez;
                    double dd = Math.hypot(cxk - bx, czk - bz);
                    if (dd < best) {
                        best = dd;
                        px = cxk - bx;
                        pz = czk - bz;
                        arc = 4.0 * (k + tt);
                    }
                }
                double cap = Double.POSITIVE_INFINITY;
                for (int dj = -16; dj <= 16; dj++) {
                    for (int di = -16; di <= 16; di++) {
                        int m = (j + dj) * w + i + di;
                        if (cls[2][m] != BlockSample.CHANNEL) continue;
                        if (di * di + dj * dj > 256) continue;
                        // Only water across the block from its own channel: the stream's other legs.
                        if (di * px + dj * pz >= 0.0) continue;
                        cap = Math.min(cap, wl[2][m] + rp.freeboard + rp.leveeSlope * Math.sqrt(di * di + dj * dj));
                    }
                }
                if (hgt[2][q] > cap + 2.0) {
                    overCap++;
                    worstOver = Math.max(worstOver, hgt[2][q] - cap);
                }
                if (arc >= 17.0 && arc <= 4.0 * (n - 1) - 17.0 && hgt[2][q] > 700.0 - 2.2 * arc + rp.freeboard + 0.1) overLevel++;
            }
        }
        // Grounds between the level far downstream and the local one: no floor reaches a block at sideReach or more from the water.
        long farSeen = 0;
        long farRaised = 0;
        for (double ground : new double[] { 300.0, 400.0, 500.0, 600.0 }) {
            for (int j = 0; j < w; j++) {
                for (int i = 0; i < w; i++) {
                    on.sample(x0 + i, z0 + j, ground, s);
                    if (s.landform == BlockSample.CHANNEL || s.landform == BlockSample.LAKE || s.landform == BlockSample.SEA) continue;
                    if (s.distanceToWater < rp.sideReach) continue;
                    farSeen++;
                    if (s.absolute) farRaised++;
                }
            }
        }
        report("revision 5a, steep stream over a pit: no dry block beside the water is below it; a raised block away from the water stands at "
            + "most freeboard + leveeSlope per block of distance (+ 2) above every channel water within 16 blocks across it from its own channel "
            + "(the stream's other legs), and, 17 blocks of arc or more from the stream's ends, at most freeboard (+ 0.1) above the stored level "
            + "at its projection; over four grounds between no block at sideReach or more from the water is raised", ring[2] > 300 && below[2] == 0
            && capped > 1000 && overCap == 0 && overLevel == 0 && farSeen > 100000 && farRaised == 0, ring[2] + " ring blocks, " + below[2]
            + " below; " + capped + " raised blocks away from the water, " + overCap + " above the bound across, worst " + worstOver + ", "
            + overLevel + " above their level; " + farRaised + " of " + farSeen + " far blocks raised");
    }

    /** Integral of the profile fixture's level from arc 0 to a: 600 to arc 96, a fall of 20 over the next 4, 580 beyond. */
    static double profileIntegral(double a) {
        if (a <= 96.0) return 600.0 * a;
        if (a <= 100.0) return 600.0 * a - 2.5 * (a - 96.0) * (a - 96.0);
        return 600.0 * 100.0 - 40.0 + 580.0 * (a - 100.0);
    }

    /** The profile fixture's level at arc a. */
    static double profileLevel(double a) {
        return a <= 96.0 ? 600.0 : a <= 100.0 ? 600.0 - 5.0 * (a - 96.0) : 580.0;
    }

    /** The reach of a stream's valley side beyond its bench under ground g, the stream w wide and at level there, written
     * out here on its own: the ground's height above the bank top / sideClimb, at least sideReach, at most sideReach + the
     * bank zone - the bench. */
    static double profileReach(ReadParameters rp, double level, double w, double g) {
        double zone = Math.max(rp.bankBlendWidths * w, rp.minBankBlocks);
        double bench = rp.sideBenchWidths * Math.max(0.0, w - rp.sideBenchFrom);
        double top = level + rp.freeboard;
        if (!(rp.sideClimb > 0.0) || !(g > top)) return rp.sideReach;
        return Math.min(rp.sideReach + zone - bench, Math.max(rp.sideReach, (g - top) / rp.sideClimb));
    }

    /** Where ground g ends under one stream's valley side, e from its wetted edge, written out here on its own. */
    static double profileSide(ReadParameters rp, double level, double w, double e, double g) {
        double far = Math.max(0.0, e - rp.sideBenchWidths * Math.max(0.0, w - rp.sideBenchFrom));
        double reach = profileReach(rp, level, w, g);
        if (far >= reach) return g;
        double line = level + rp.freeboard + profileRise(rp, far);
        return g > line ? line + (g - line) * far / reach : g;
    }

    /** The valley-side rise of the read parameters at distance e, written out here on its own. */
    static double profileRise(ReadParameters rp, double e) {
        double r = rp.sideRadius;
        double gain = rp.sideWallSlope - rp.sideBankSlope;
        return e <= r ? rp.sideBankSlope * e + gain * e * e / (2.0 * r) : rp.sideBankSlope * r + gain * r / 2.0 + rp.sideWallSlope * (e - r);
    }

    /**
     * Revision 5a, the valley-side rules on two straight streams drawn by hand at the island's centre (no bends, so no bend
     * runs; width 10, depth 2; vertices every 8 blocks). Stream A runs east along z = centre: water 600 down to its 96th
     * block (the centre), a fall of 20 over the next 4, 580 beyond. Stream B runs beside it 30 blocks to the south, level at
     * 590, stream C 16 blocks south of B, level at 560 (6 dry rows between their wetted edges). A dry block in row k north of A lies at e = k from A's wetted edge and sees A alone; a dry block between the
     * streams lies at e and 20 - e from the two edges. The ground before the channels is read through the same stored form
     * with both streams moved 100 blocks away.
     * Lines: (1) on the level reach, ground above the water ends at line + (ground - line) e / reach, line = level
     * + freeboard + rise(e), reach = the ground's height above the bank top / sideClimb between sideReach and sideReach +
     * the bank zone (three grounds: 100 above, about 30 above, 100 below), with the cut reported in sideCut, and nothing
     * changes from the reach on; (2) there, ground
     * 100 below the water is raised to the bank floor: level + freeboard (1 - e / zone) inside the bank zone, falling by
     * leveeSlope per block beyond it, nothing from sideReach on; (3) between the streams the ground ends at the lower of the two
     * streams' sides, and the bank floor is the higher of the two; (4) beside the
     * fall the level a row refers to is the mean over levelWindow x max(e, 1.5) blocks of arc each side, and a ring block
     * takes the higher of that and its own water; (5) so at e = 3 the side steps by less than 2 from block to block along
     * the fall, where a reader with levelWindow 0.001 steps by more than 3.5; (6) between B and C the bank floor of B does
     * not drop to C's cone at B's edge: it descends by the even grade from its own bank to C's bank top; (7) beside
     * stream D (32 wide, level at 650, 90.5 blocks north of A) ground above the bank top is lowered to it over a bench of
     * sideBenchWidths x (32 - sideBenchFrom) blocks, and the side starts at the bench's outer edge. Streams A, B and C are
     * 10 wide and have no bench; (8) on tiles whose rock says cliff, the ground beside A is lowered to the line over the
     * apron and left beyond it. All other lines read tiles whose rock is 0.
     */
    static void sideProfile(HydrologyResult r) {
        StoredForm sf = r.stored;
        double cx = 3072.0;
        double cz = 3072.0;
        List<double[]> pts = new ArrayList<>();
        for (int o = -96; o <= 0; o += 8) pts.add(new double[] { o, 0, 600 });
        for (int o = 4; o <= 92; o += 8) pts.add(new double[] { o, 0, 580 });
        int na = pts.size();
        for (int o = -96; o <= 96; o += 8) pts.add(new double[] { o, 30, 590 });
        int nb = pts.size();
        for (int o = -96; o <= 96; o += 8) pts.add(new double[] { o, 46, 560 });
        int nc = pts.size();
        for (int o = -96; o <= 96; o += 8) pts.add(new double[] { o, -90.5, 650, 32 });
        int n = pts.size();
        float[] x = new float[n];
        float[] z = new float[n];
        float[] zFar = new float[n];
        float[] water = new float[n];
        float[] depth = new float[n];
        float[] width = new float[n];
        for (int q = 0; q < n; q++) {
            x[q] = (float) (cx + pts.get(q)[0]);
            z[q] = (float) (cz + pts.get(q)[1]);
            zFar[q] = (float) (cz + pts.get(q)[1] - 200.0);
            water[q] = (float) pts.get(q)[2];
            depth[q] = 2.0f;
            width[q] = pts.get(q).length > 3 ? (float) pts.get(q)[3] : 10.0f;
        }
        int cells = 8;
        int per = n - 4;
        int[] cellStart = new int[cells * cells + 1];
        int[] cellSegment = new int[cells * cells * per];
        for (int c = 0; c < cells * cells; c++) {
            int k = c * per;
            for (int q = 0; q < n - 1; q++) if (q != na - 1 && q != nb - 1 && q != nc - 1) cellSegment[k++] = q;
            cellStart[c + 1] = (c + 1) * per;
        }
        ChannelVectors iv = sf.vectors;
        int[] start = { 0, na, nb, nc, n };
        int[] order = { 1, 1, 1, 1 };
        int[] receiving = { -1, -1, -1, -1 };
        byte[] end = { ChannelVectors.END_OCEAN, ChannelVectors.END_OCEAN, ChannelVectors.END_OCEAN, ChannelVectors.END_OCEAN };
        ChannelVectors v = ChannelVectors.of(start, x, z, water, depth, width, order, receiving, end, iv.lakeLevel, iv.lakeNodes,
            cx - 128.0, cz - 128.0, cells, cells, cellStart, cellSegment);
        ChannelVectors away = ChannelVectors.of(start, x, zFar, water, depth, width, order, receiving, end, iv.lakeLevel, iv.lakeNodes,
            cx - 128.0, cz - 128.0, cells, cells, cellStart, cellSegment);
        TileSource soil = withRock(sf.source(), 0);
        FluvialReader on = new FluvialReader(sf.header, soil, v);
        FluvialReader none = new FluvialReader(sf.header, soil, away);
        FluvialReader sharp = readerWith(sf, soil, v, "levelWindow", "0.001");
        FluvialReader cliff = new FluvialReader(sf.header, withRock(sf.source(), 255), v);
        FluvialReader halfCliff = new FluvialReader(sf.header, withRock(sf.source(), 128), v);
        ReadParameters rp = sf.header.read;
        double fb = rp.freeboard;
        double reach = rp.sideReach;
        double zone = Math.max(rp.bankBlendWidths * 10.0, rp.minBankBlocks);
        BlockSample s = new BlockSample();
        BlockSample g = new BlockSample();
        long[] count = new long[5];
        long[] bad = new long[5];
        double[] worst = new double[5];
        // (1), (2): rows north of A on the level reach; (3): rows between the streams there.
        long climbing = 0;
        for (int xo = -60; xo <= -40; xo++) {
            int bx = (int) cx + xo;
            for (int k = 0; k <= 25; k++) {
                int bz = (int) cz - 5 - k;
                none.sample(bx, bz, 700.0, g);
                // Three grounds: 100 above the water (the reach at its cap), about 30 above (the reach between sideReach and
                // the cap), 100 below (bank floors).
                double[] bases = { 700.0, 700.0 - (g.height - 631.0), 500.0 };
                // The far rows refer to a stretch long enough to take in the head of the fall.
                double half = rp.levelWindow * Math.max(k, 1.5);
                double level = (profileIntegral(96.0 + xo + half) - profileIntegral(96.0 + xo - half)) / (2.0 * half);
                for (int mode = 0; mode < 3; mode++) {
                    none.sample(bx, bz, bases[mode], g);
                    on.sample(bx, bz, bases[mode], s);
                    double want = g.height;
                    double cut = 0.0;
                    boolean ok = g.owned && !g.absolute;
                    if (mode < 2) {
                        double far = profileReach(rp, level, 10.0, g.height);
                        want = profileSide(rp, level, 10.0, k, g.height);
                        cut = g.height - want;
                        ok &= (cut > 0.0) == (k < far);
                        if (mode == 1 && far > reach + 1.0 && far < reach + zone - 1.0) climbing++;
                    } else if (k < reach) {
                        want = k < zone ? 600.0 + fb * (1.0 - k / zone) : 600.0 - rp.leveeSlope * (k - zone);
                        ok &= s.absolute;
                    }
                    double err = Math.max(Math.abs(s.height - want), Math.abs(s.sideCut - cut));
                    int line = mode < 2 ? 0 : 1;
                    count[line]++;
                    if (!(err <= 1e-6) || !ok) bad[line]++;
                    worst[line] = Math.max(worst[line], err);
                }
            }
            for (int k = 1; k <= 19; k++) {
                int bz = (int) cz + 5 + k;
                double ea = k;
                double eb = 20.0 - k;
                none.sample(bx, bz, 700.0, g);
                on.sample(bx, bz, 700.0, s);
                double want = Math.min(profileSide(rp, 600.0, 10.0, ea, g.height), profileSide(rp, 590.0, 10.0, eb, g.height));
                double err = Math.max(Math.abs(s.height - want), Math.abs(s.sideCut - (g.height - want)));
                none.sample(bx, bz, 500.0, g);
                on.sample(bx, bz, 500.0, s);
                double fa = ea >= reach ? Double.NEGATIVE_INFINITY : ea < zone ? 600.0 + fb * (1.0 - ea / zone) : 600.0 - rp.leveeSlope * (ea - zone);
                double fbank = eb >= reach ? Double.NEGATIVE_INFINITY : eb < zone ? 590.0 + fb * (1.0 - eb / zone) : 590.0 - rp.leveeSlope * (eb - zone);
                err = Math.max(err, Math.abs(s.height - Math.max(g.height, Math.max(fa, fbank))));
                count[2]++;
                if (!(err <= 1e-6)) bad[2]++;
                worst[2] = Math.max(worst[2], err);
            }
        }
        report("revision 5a, profile: beside a level reach ground above the side ends at line + (ground - line) e / reach, line = level + freeboard "
            + "+ rise(e), reach = its height above the bank top / sideClimb, at least sideReach and at most sideReach + the bank zone; sideCut reports "
            + "the cut; nothing changes from the reach on", count[0] == 21 * 26 * 2 && bad[0] == 0 && climbing == 21 * 26,
            bad[0] + " of " + count[0] + " blocks off, worst " + worst[0] + "; rise over the first block " + profileRise(rp, 1.0)
            + ", from sideRadius on " + (profileRise(rp, reach) - profileRise(rp, reach - 1.0)) + " per block; reach " + profileReach(rp, 600.0, 10.0, 631.0)
            + " under ground 30 above the bank top, " + profileReach(rp, 600.0, 10.0, 700.0) + " under ground 99 above it");
        report("revision 5a, profile: beside a level reach ground below the water is raised to the bank floor: level + freeboard (1 - e / zone) in "
            + "the bank zone, falling by leveeSlope per block beyond it, nothing from sideReach on", count[1] == 21 * 26 && bad[1] == 0,
            bad[1] + " of " + count[1] + " blocks off, worst " + worst[1]);
        report("revision 5a, profile: between two streams the ground ends at the lower of their two sides, the bank floor is the higher of the two",
            count[2] == 21 * 19 && bad[2] == 0, bad[2] + " of " + count[2] + " blocks off, worst " + worst[2]);
        // (8): the rows north of A again, on tiles whose rock says cliff (255) and half cliff (128).
        long countR = 0;
        long badR = 0;
        double worstR = 0.0;
        double face = 0.0;
        for (int xo = -60; xo <= -40; xo++) {
            int bx = (int) cx + xo;
            for (int k = 0; k <= 15; k++) {
                int bz = (int) cz - 5 - k;
                none.sample(bx, bz, 700.0, g);
                double soft = profileSide(rp, 600.0, 10.0, k, g.height);
                double line = 600.0 + fb + profileRise(rp, k);
                double hard = k < rp.sideApron ? line : g.height;
                for (int mode = 0; mode < 2; mode++) {
                    double part = mode == 0 ? 1.0 : 128.0 / 255.0;
                    (mode == 0 ? cliff : halfCliff).sample(bx, bz, 700.0, s);
                    double want = soft + part * (hard - soft);
                    double err = Math.max(Math.abs(s.height - want), Math.abs(s.sideCut - (g.height - want)));
                    countR++;
                    if (!(err <= 1e-6) || !(g.height > 680.0)) badR++;
                    worstR = Math.max(worstR, err);
                    if (mode == 0 && k == (int) rp.sideApron) face = s.height - (600.0 + fb + profileRise(rp, k - 1.0));
                }
            }
        }
        report("revision 5a, profile: where the rock says cliff, ground above the line is lowered to it over the apron of sideApron blocks and left "
            + "as it is beyond; at half the value the ground ends halfway between the soil slope and the cliff", countR == 21 * 16 * 2 && badR == 0
            && face > 50.0, badR + " of " + countR + " blocks off, worst " + worstR + "; the cliff stands " + rp.sideApron + " blocks from the water, "
            + face + " high above the last apron block");
        // Canyon country: the rock value the drivers give two small lattices of mountain rock under an arid sky, a V valley
        // (the ground rises 1 per block from a line) and flat ground, and the side a channel gets on tiles of that value.
        int lw = 24;
        float[] vBase = new float[lw * lw];
        float[] flatBase = new float[lw * lw];
        float[] hardRock = new float[lw * lw];
        float[] aridSky = new float[lw * lw];
        for (int q = 0; q < lw * lw; q++) {
            vBase[q] = (float) (100.0 + Math.abs(q % lw - 12) * 12.0);
            flatBase[q] = 200f;
            hardRock[q] = Drivers.MOUNTAIN;
            aridSky[q] = 0.28f;
        }
        int vMost = 0;
        int flatLeast = 255;
        for (int q = 0; q < lw * lw; q++) {
            vMost = Math.max(vMost, Drivers.rockValue(vBase, hardRock, aridSky, lw, lw, 12.0, q));
            flatLeast = Math.min(flatLeast, Drivers.rockValue(flatBase, hardRock, aridSky, lw, lw, 12.0, q));
        }
        FluvialReader inValley = new FluvialReader(sf.header, withRock(sf.source(), vMost), v);
        FluvialReader inCanyon = new FluvialReader(sf.header, withRock(sf.source(), flatLeast), v);
        long valleyOff = 0;
        long canyonOff = 0;
        long cliffBlocks = 0;
        for (int xo = -60; xo <= -40; xo++) {
            for (int k = 0; k <= 15; k++) {
                int bx = (int) cx + xo;
                int bz = (int) cz - 5 - k;
                on.sample(bx, bz, 700.0, g);
                inValley.sample(bx, bz, 700.0, s);
                if (Double.doubleToRawLongBits(s.height) != Double.doubleToRawLongBits(g.height)) valleyOff++;
                double soilHeight = g.height;
                cliff.sample(bx, bz, 700.0, g);
                inCanyon.sample(bx, bz, 700.0, s);
                if (Double.doubleToRawLongBits(s.height) != Double.doubleToRawLongBits(g.height)) canyonOff++;
                if (s.height > soilHeight + 1.0) cliffBlocks++;
            }
        }
        report("revision 5a, rock: a V valley in mountain rock under an arid sky stores no cliff (the ground around rises 1 per block), and a "
            + "channel in it has the soil side", vMost == 0 && valleyOff == 0, "largest stored value " + vMost + ", " + valleyOff
            + " of 336 blocks off the soil side");
        // Amendment 3 (review RV-8): the same valley turned a quarter, its ground rising in z: the mean slope takes both
        // components of the gradient.
        float[] vBaseZ = new float[lw * lw];
        for (int q = 0; q < lw * lw; q++) vBaseZ[q] = (float) (100.0 + Math.abs(q / lw - 12) * 12.0);
        int vMostZ = 0;
        float slopeZ = Float.POSITIVE_INFINITY;
        for (int q = 0; q < lw * lw; q++) {
            vMostZ = Math.max(vMostZ, Drivers.rockValue(vBaseZ, hardRock, aridSky, lw, lw, 12.0, q));
            slopeZ = Math.min(slopeZ, Drivers.meanSlope(vBaseZ, lw, lw, 12.0, q));
        }
        report("revision 5a, rock: the V valley turned a quarter (its ground rising in z, the valley running in x) stores no cliff either; "
            + "the mean slope of the base is at least 0.75 per block at every node", vMostZ == 0 && slopeZ >= 0.75f, "largest stored value "
            + vMostZ + ", least mean slope " + slopeZ);
        report("revision 5a, rock: flat country of the same rock under the same sky stores a full cliff, and a channel cut into it has the cliff "
            + "behind its talus apron", flatLeast == 255 && canyonOff == 0 && cliffBlocks > 200, "smallest stored value " + flatLeast + ", "
            + canyonOff + " of 336 blocks off the cliff side, " + cliffBlocks + " blocks stand more than a block above the soil side");
        // (6): the five rows between B (590) and C (560), 6 blocks from edge to edge.
        StringBuilder grade = new StringBuilder();
        for (int xo = -60; xo <= -40; xo++) {
            int bx = (int) cx + xo;
            for (int k = 1; k <= 5; k++) {
                int bz = (int) cz + 35 + k;
                double eb = k;
                double ec = 6.0 - k;
                for (int mode = 0; mode < 2; mode++) {
                    double base = mode == 0 ? 700.0 : 500.0;
                    none.sample(bx, bz, base, g);
                    on.sample(bx, bz, base, s);
                    double cutTo = Math.min(profileSide(rp, 590.0, 10.0, eb, g.height), profileSide(rp, 560.0, 10.0, ec, g.height));
                    double floor = 590.0 + fb * (1.0 - eb / zone);
                    double top = 560.0 + fb;
                    double bound = Math.max(top + rp.leveeSlope * ec, top + (floor - top) * ec / (ec + eb));
                    double want = Math.max(cutTo, Math.min(floor, bound));
                    double err = Math.abs(s.height - want);
                    count[4]++;
                    if (!(err <= 1e-6)) bad[4]++;
                    worst[4] = Math.max(worst[4], err);
                    if (mode == 1 && xo == -50) grade.append(k == 1 ? "" : ", ").append(Math.round(s.height * 100.0) / 100.0);
                }
            }
        }
        report("revision 5a, profile: between two streams 6 blocks apart and 30 apart in level the higher one's bank floor descends by the even "
            + "grade to the lower one's bank top, where that is above its cone of leveeSlope", count[4] == 21 * 5 * 2 && bad[4] == 0,
            bad[4] + " of " + count[4] + " blocks off, worst " + worst[4] + "; over a pit the five rows stand at " + grade + " between banks at 591 and 561");
        // (7): rows south of D (32 wide, level 650, half a block off the grid: row k lies k + 0.5 from its wetted edge): its
        // bench, then the side from the bench's outer edge; under ground 49 above the bank top and under ground about 11 above.
        double benchD = rp.sideBenchWidths * Math.max(0.0, 32.0 - rp.sideBenchFrom);
        double zoneD = Math.max(rp.bankBlendWidths * 32.0, rp.minBankBlocks);
        long countD = 0;
        long badD = 0;
        long benchRows = 0;
        long noBank = 0;
        double worstD = 0.0;
        for (int xo = -60; xo <= -40; xo++) {
            int bx = (int) cx + xo;
            for (int k = 0; k <= 41; k++) {
                int bz = (int) cz - 74 + k;
                none.sample(bx, bz, 700.0, g);
                double[] bases = { 700.0, 700.0 - (g.height - 662.0), 750.0 };
                for (int mode = 0; mode < 3; mode++) {
                    none.sample(bx, bz, bases[mode], g);
                    on.sample(bx, bz, bases[mode], s);
                    double e = k + 0.5;
                    double beyond = Math.max(0.0, e - benchD);
                    double far = profileReach(rp, 650.0, 32.0, g.height);
                    double want = profileSide(rp, 650.0, 32.0, e, g.height);
                    double err = Math.max(Math.abs(s.height - want), Math.abs(s.sideCut - (g.height - want)));
                    countD++;
                    // A block is a bank inside the bank zone (24 blocks here) only where a side reaches it.
                    boolean bank = s.landform == BlockSample.BANK;
                    if (!(err <= 1e-6) || (mode == 0 && !(g.height > 680.0)) || bank != (beyond < far && e < zoneD)) badD++;
                    if (mode == 1 && e < zoneD && !bank) noBank++;
                    worstD = Math.max(worstD, err);
                    if (mode == 0 && xo == -50 && Math.abs(s.height - (650.0 + fb)) <= 1e-6) benchRows++;
                }
            }
        }
        report("revision 5a, profile: beside a channel 32 wide ground above the bank top is lowered to it over a bench of sideBenchWidths x (width - "
            + "sideBenchFrom) blocks, the side starts at the bench's outer edge, its reach is at most sideReach + the bank zone - the bench, and "
            + "beyond its reach nothing changes and no block is a bank",
            countD == 21 * 42 * 3 && badD == 0 && benchD >= 1.0 && benchRows == (long) Math.floor(benchD - 0.5) + 1 && noBank == 21, badD + " of "
            + countD + " blocks off, worst " + worstD + "; bench " + benchD + " blocks, " + benchRows + " rows at the bank top 651; reach beyond the "
            + "bench " + profileReach(rp, 650.0, 32.0, 700.0) + " under ground 49 above the bank top, " + profileReach(rp, 650.0, 32.0, 662.0)
            + " under ground 11 above it, where " + noBank + " blocks inside the bank zone are no bank, " + profileReach(rp, 650.0, 32.0, 750.0)
            + " (the cap) under ground 99 above it");
        // (4), (5): rows north of A across the fall.
        double foot = Double.NaN;
        double stepOn = 0.0;
        double stepSharp = 0.0;
        double lastOn = Double.NaN;
        double lastSharp = Double.NaN;
        for (int xo = -24; xo <= 28; xo++) {
            int bx = (int) cx + xo;
            double a = 96.0 + xo;
            for (int k = 0; k <= 22; k++) {
                int bz = (int) cz - 5 - k;
                none.sample(bx, bz, 700.0, g);
                on.sample(bx, bz, 700.0, s);
                double half = rp.levelWindow * Math.max(k, 1.5);
                double level = (profileIntegral(a + half) - profileIntegral(a - half)) / (2.0 * half);
                if (k == 0) level = Math.max(level, profileLevel(a));
                double want = profileSide(rp, level, 10.0, k, g.height);
                double err = Math.abs(s.height - want);
                count[3]++;
                if (!(err <= 1e-6)) bad[3]++;
                worst[3] = Math.max(worst[3], err);
                if (k == 0) {
                    // Over ground below the water the ring block stands on its ring floor: the same level plus the freeboard.
                    on.sample(bx, bz, 500.0, g);
                    if (!(Math.abs(g.height - (level + fb)) <= 1e-6)) bad[3]++;
                }
                if (k == 0 && xo == 4) foot = s.height;
                if (k == 3) {
                    if (!Double.isNaN(lastOn)) stepOn = Math.max(stepOn, Math.abs(s.height - lastOn));
                    lastOn = s.height;
                    sharp.sample(bx, bz, 700.0, s);
                    if (!Double.isNaN(lastSharp)) stepSharp = Math.max(stepSharp, Math.abs(s.height - lastSharp));
                    lastSharp = s.height;
                }
            }
        }
        report("revision 5a, profile: beside a fall a row refers to the mean level over levelWindow x max(e, 1.5) blocks of arc each side, and a ring "
            + "block to the higher of that and its own water (its floor over ground below the water)", count[3] == 53 * 23 && bad[3] == 0, bad[3] + " of " + count[3]
            + " blocks off, worst " + worst[3] + "; the ring block at the foot of the fall stands at " + foot + " beside water at 580");
        report("revision 5a, profile: 3 blocks from the edge the side steps by less than 2 from block to block along a fall of 20 over 4 blocks (a "
            + "reader with levelWindow 0.001 steps by more than 3.5)", stepOn < 2.0 && stepSharp > 3.5, "largest step " + stepOn
            + ", with levelWindow 0.001 " + stepSharp);
        // Amendment 2: rows north of A near its head (arc 0, level 600) and its end (arc 188, level 580), where the window reaches
        // beyond the stream: the level of the end cell continues there.
        long countE = 0;
        long badE = 0;
        double worstE = 0.0;
        for (int xo = -96; xo <= 92; xo++) {
            if (xo > -80 && xo < 70) continue;
            int bx = (int) cx + xo;
            double a = 96.0 + xo;
            for (int k = 0; k <= 15; k++) {
                int bz = (int) cz - 5 - k;
                none.sample(bx, bz, 700.0, g);
                on.sample(bx, bz, 700.0, s);
                double half = rp.levelWindow * Math.max(k, 1.5);
                double level = (profileIntegral(a + half) - profileIntegral(a - half)) / (2.0 * half);
                if (k == 0) level = Math.max(level, profileLevel(a));
                double err = Math.abs(s.height - profileSide(rp, level, 10.0, k, g.height));
                countE++;
                if (!(err <= 1e-6)) badE++;
                worstE = Math.max(worstE, err);
            }
        }
        report("revision 5a, profile: near a stream's head and end the mean level continues with the end cell's level beyond the stream",
            countE == 40 * 16 && badE == 0, badE + " of " + countE + " blocks off, worst " + worstE);
    }

    /** Flat synthetic stored forms (amendment 2): FLAT_N x FLAT_N nodes at FLAT_SPACING blocks, sea level FLAT_SEA. */
    static final int FLAT_N = 128;
    static final double FLAT_SPACING = 8.0;
    static final double FLAT_SEA = 40.0;

    /**
     * A stored form without a solve: every node owned, correction 0, final elevation 300 (above every drawn water), the rock
     * value given everywhere; with lakeRect (node rectangle i0, j0, i1, j1) those nodes are lake 0 at lakeBed, its level
     * lakeLevel. Read parameters: READ, then the name-value pairs given.
     */
    static StoredForm flatForm(int rock, int[] lakeRect, double lakeBed, float lakeLevel, String... read) {
        ReadParameters rp = new ReadParameters();
        for (String[] p : READ) rp.set(p[0], p[1]);
        for (int i = 0; i < read.length; i += 2) rp.set(read[i], read[i + 1]);
        StoredForm.Header h = new StoredForm.Header(0.0, 0.0, FLAT_SPACING, FLAT_N, FLAT_N, FLAT_SEA, rp);
        int n = FLAT_N * FLAT_N;
        float[] dz = new float[n];
        float[] zf = new float[n];
        byte[] flags = new byte[n];
        short[] lake = new short[n];
        byte[] rk = new byte[n];
        int lakeCount = 0;
        for (int j = 0; j < FLAT_N; j++) {
            for (int i = 0; i < FLAT_N; i++) {
                int q = j * FLAT_N + i;
                flags[q] = StoredForm.OWNED;
                zf[q] = 300f;
                rk[q] = (byte) rock;
                if (lakeRect != null && i >= lakeRect[0] && i <= lakeRect[2] && j >= lakeRect[1] && j <= lakeRect[3]) {
                    flags[q] |= StoredForm.LAKE;
                    lake[q] = 1;
                    zf[q] = (float) lakeBed;
                    lakeCount++;
                }
            }
        }
        StoredForm.Tile[] tiles = StoredForm.buildTiles(h, dz, zf, flags, lake, rk);
        float[] levels = lakeRect == null ? new float[0] : new float[] { lakeLevel };
        int[] nodes = lakeRect == null ? new int[0] : new int[] { lakeCount };
        ChannelVectors none = ChannelVectors.of(new int[] { 0 }, new float[0], new float[0], new float[0], new float[0], new float[0],
            new int[0], new int[0], new byte[0], levels, nodes, 0.0, 0.0, 1, 1, new int[2], new int[0]);
        return new StoredForm(h, tiles, none);
    }

    /** A hand-drawn stream for the flat forms: vertices x, z, water, width, depth 2. */
    static final class Drawn {
        final List<double[]> v = new ArrayList<>();

        Drawn at(double x, double z, double water, double width) {
            v.add(new double[] { x, z, water, width, 2.0 });
            return this;
        }

        /** Straight on to (x, z) in equal steps of at most step blocks, water and width linear along it. */
        Drawn to(double x, double z, double water, double width, double step) {
            double[] a = v.get(v.size() - 1);
            int k = Math.max(1, (int) Math.ceil(Math.hypot(x - a[0], z - a[1]) / step - 1e-9));
            for (int i = 1; i <= k; i++) {
                double f = (double) i / k;
                v.add(new double[] { a[0] + f * (x - a[0]), a[1] + f * (z - a[1]), a[2] + f * (water - a[2]), a[3] + f * (width - a[3]), 2.0 });
            }
            return this;
        }
    }

    /** The drawn streams as vectors on a flat form, indexed as ChannelVectors.build indexes (every segment in each cell its
     * reach overlaps), ocean mouths, the form's lakes. */
    static ChannelVectors drawnVectors(StoredForm f, Drawn... streams) {
        int total = 0;
        for (Drawn d : streams) total += d.v.size();
        int m = streams.length;
        int[] start = new int[m + 1];
        float[] x = new float[total];
        float[] z = new float[total];
        float[] water = new float[total];
        float[] depth = new float[total];
        float[] width = new float[total];
        int g = 0;
        for (int k = 0; k < m; k++) {
            start[k] = g;
            for (double[] p : streams[k].v) {
                x[g] = (float) p[0];
                z[g] = (float) p[1];
                water[g] = (float) p[2];
                width[g] = (float) p[3];
                depth[g] = (float) p[4];
                g++;
            }
        }
        start[m] = total;
        int cells = (int) Math.ceil((FLAT_N - 1) * FLAT_SPACING / ChannelVectors.INDEX_CELL) + 1;
        int[] count = new int[cells * cells + 1];
        int[] seg = null;
        for (int pass = 0; pass < 2; pass++) {
            int[] fill = pass == 1 ? new int[cells * cells] : null;
            if (pass == 1) seg = new int[count[cells * cells]];
            for (int s = 0; s < m; s++) {
                for (int q = start[s]; q + 1 < start[s + 1]; q++) {
                    double r = ChannelVectors.reach(f.header.read, Math.max(width[q], width[q + 1]));
                    int ax = Math.max(0, (int) Math.floor((Math.min(x[q], x[q + 1]) - r) / ChannelVectors.INDEX_CELL));
                    int bx = Math.min(cells - 1, (int) Math.floor((Math.max(x[q], x[q + 1]) + r) / ChannelVectors.INDEX_CELL));
                    int az = Math.max(0, (int) Math.floor((Math.min(z[q], z[q + 1]) - r) / ChannelVectors.INDEX_CELL));
                    int bz = Math.min(cells - 1, (int) Math.floor((Math.max(z[q], z[q + 1]) + r) / ChannelVectors.INDEX_CELL));
                    for (int cz = az; cz <= bz; cz++) {
                        for (int cx = ax; cx <= bx; cx++) {
                            int c = cz * cells + cx;
                            if (pass == 0) count[c + 1]++;
                            else seg[count[c] + fill[c]++] = q;
                        }
                    }
                }
            }
            if (pass == 0) for (int c = 0; c < cells * cells; c++) count[c + 1] += count[c];
        }
        int[] order = new int[m];
        int[] receiving = new int[m];
        byte[] end = new byte[m];
        java.util.Arrays.fill(order, 1);
        java.util.Arrays.fill(receiving, -1);
        java.util.Arrays.fill(end, ChannelVectors.END_OCEAN);
        return ChannelVectors.of(start, x, z, water, depth, width, order, receiving, end, f.vectors.lakeLevel, f.vectors.lakeNodes, 0.0, 0.0,
            cells, cells, count, seg);
    }

    /** One window of blocks x0 .. x0 + n - 1, z0 .. z0 + m - 1 read with the given ground: height, water, landform, sideCut. */
    static final class Window {
        final int x0;
        final int z0;
        final int n;
        final int m;
        final double[] h;
        final double[] wl;
        final byte[] cls;
        final double[] cut;

        Window(FluvialReader r, int x0, int z0, int n, int m, java.util.function.DoubleBinaryOperator ground) {
            this.x0 = x0;
            this.z0 = z0;
            this.n = n;
            this.m = m;
            h = new double[n * m];
            wl = new double[n * m];
            cls = new byte[n * m];
            cut = new double[n * m];
            BlockSample s = new BlockSample();
            for (int j = 0; j < m; j++) {
                for (int i = 0; i < n; i++) {
                    int q = j * n + i;
                    r.sample(x0 + i, z0 + j, ground.applyAsDouble(x0 + i, z0 + j), s);
                    h[q] = s.height;
                    wl[q] = s.water;
                    cls[q] = s.landform;
                    cut[q] = s.sideCut;
                }
            }
        }

        int at(int x, int z) {
            return (z - z0) * n + (x - x0);
        }

        boolean dry(int q) {
            return cls[q] != BlockSample.CHANNEL && cls[q] != BlockSample.LAKE && cls[q] != BlockSample.SEA;
        }

        /** The highest channel water within Chebyshev distance r of block q (-infinity when none). */
        double near(int q, int r) {
            double best = Double.NEGATIVE_INFINITY;
            int i = q % n;
            int j = q / n;
            for (int dj = -r; dj <= r; dj++) {
                for (int di = -r; di <= r; di++) {
                    int ii = i + di;
                    int jj = j + dj;
                    if (ii < 0 || jj < 0 || ii >= n || jj >= m) continue;
                    int e = jj * n + ii;
                    if (cls[e] == BlockSample.CHANNEL) best = Math.max(best, wl[e]);
                }
            }
            return best;
        }
    }

    /**
     * Amendment 2 (M1), the hanging tributary of the review's probe P1 on a flat form: a trunk 10 wide falling from 100 to
     * 98.4 along z = 500, a tributary 4 wide at 130 to 129 along z = 490 (3 blocks of dry ground between their wetted edges)
     * that joins it at x 640. Lines: (1) on the tributary's far side no dry block lies more than 1 below the channel water
     * within 2 blocks (the trunk lies beyond the tributary's channel there and bounds none of its bank floors), over flat
     * ground at 150, over a relief of 150 +- 30 and over ground at 60; (2) over ground at 60 the gap descends from the
     * tributary's ring to the trunk's, and the trunk's ring blocks stand at their ring floor (its water + freeboard): no
     * other floor reaches a ring block; (3) beside a stream at 100 the bank zone stands at its own bank floor where another
     * stream, at 50, lies 18 or more blocks beyond (beyond sideReach: it bounds none of those floors).
     */
    static void revision5aBetween() {
        StoredForm f = flatForm(0, null, 0.0, 0f);
        ReadParameters rp = f.header.read;
        Drawn trunk = new Drawn().at(100, 500, 100, 10).to(900, 500, 98.4, 10, 4);
        Drawn trib = new Drawn().at(100, 490, 130, 4).to(600, 490, 129, 4, 4).to(640, 500, 98.92, 4, 2);
        FluvialReader on = new FluvialReader(f.header, f.source(), drawnVectors(f, trunk, trib));
        java.util.function.DoubleBinaryOperator[] grounds = { (x, z) -> 150.0, (x, z) -> 150.0 + 30.0 * Math.sin(x / 37.0) * Math.cos(z / 23.0),
            (x, z) -> 60.0 };
        long farSide = 0;
        long farBad = 0;
        double farWorst = 0.0;
        long gaps = 0;
        long gapBad = 0;
        long rings = 0;
        long ringBad = 0;
        for (int g = 0; g < grounds.length; g++) {
            Window w = new Window(on, 196, 466, 369, 49, grounds[g]);
            for (int x = 200; x <= 560; x++) {
                for (int z = 470; z <= 488; z++) {
                    int q = w.at(x, z);
                    if (!w.dry(q)) continue;
                    double near = w.near(q, 2);
                    if (near == Double.NEGATIVE_INFINITY) continue;
                    farSide++;
                    if (w.h[q] < near - 1.0) farBad++;
                    farWorst = Math.max(farWorst, near - w.h[q]);
                }
                if (g != 2) continue;
                gaps++;
                if (!(w.h[w.at(x, 492)] >= w.h[w.at(x, 493)] && w.h[w.at(x, 493)] >= w.h[w.at(x, 494)] && w.h[w.at(x, 494)] >= w.h[w.at(x, 495)])) gapBad++;
                int r = w.at(x, 495);
                int c = w.at(x, 496);
                if (w.cls[c] != BlockSample.CHANNEL || !w.dry(r)) continue;
                rings++;
                if (!(w.h[r] >= w.wl[c] - 1e-9 && w.h[r] <= w.wl[c] + rp.freeboard + 1e-3)) ringBad++;
            }
        }
        report("revision 5a, hanging tributary 3 blocks from its trunk and 30 above it: on its far side no dry block lies more than 1 below the "
            + "channel water within 2 blocks (the trunk, beyond its channel, bounds no bank floor there)", farSide > 1000 && farBad == 0,
            farBad + " of " + farSide + " blocks, deepest " + farWorst + " below");
        report("revision 5a, hanging tributary over low ground: the gap descends from the tributary's ring to the trunk's, and the trunk's ring "
            + "blocks stand at their ring floor (no other floor reaches a ring block)", gaps == 361 && gapBad == 0 && rings == 361 && ringBad == 0,
            gapBad + " of " + gaps + " columns of the gap not descending, " + ringBad + " of " + rings + " ring blocks off their ring floor");
        // A stream whose wetted edge lies sideReach or more from a block bounds none of its floors, not even by the grade.
        Drawn upper = new Drawn().at(100, 500, 100, 4).to(900, 500, 100, 4, 4);
        Drawn lower = new Drawn().at(100, 525, 50, 4).to(900, 525, 50, 4, 4);
        Window g = new Window(new FluvialReader(f.header, f.source(), drawnVectors(f, upper, lower)), 196, 500, 369, 6, (x, z) -> 45.0);
        double zone = Math.max(rp.bankBlendWidths * 4.0, rp.minBankBlocks);
        long rows = 0;
        long rowBad = 0;
        double worstRow = 0.0;
        for (int x = 200; x <= 560; x++) {
            for (int z = 503; z <= 505; z++) {
                double e = z - 502.0;
                double want = e < zone ? 100.0 + rp.freeboard * (1.0 - e / zone) : 100.0 - rp.leveeSlope * (e - zone);
                double err = Math.abs(g.h[g.at(x, z)] - want);
                rows++;
                if (!(err <= 1e-9)) rowBad++;
                worstRow = Math.max(worstRow, err);
            }
        }
        report("revision 5a, two streams 50 apart in level whose wetted edges lie 21 blocks apart: beside the higher one its bank zone stands at "
            + "its own bank floor (the lower stream, sideReach or more from those blocks, bounds none of them)", rows == 361 * 3 && rowBad == 0,
            rowBad + " of " + rows + " blocks off, worst " + worstRow);
    }

    /**
     * Amendment 2 (M1): a straight reach 6 wide falling 3 blocks per block (faster than leveeSlope) over ground far below it,
     * vertices every 4 blocks, its last 40 blocks one segment. Its own water a few blocks downstream bounds no bank floor
     * below the water beside it: every dry block of the bank zone (1 to 4 blocks from the wetted edge, the zone is 4.5)
     * stands at or above the level at its projection, which on this straight drawn reach is the stored level 700 - 3 (x -
     * 100). Beyond the zone the cone of its own water bounds the floor, beside the long last segment by that segment's
     * downstream end.
     */
    static void revision5aSteepReach() {
        StoredForm f = flatForm(0, null, 0.0, 0f);
        // The last 40 blocks are one segment: beside it only that segment's downstream end bounds the floor downstream.
        Drawn s = new Drawn().at(100, 500, 700, 6).to(260, 500, 220, 6, 4).to(300, 500, 100, 6, 40);
        FluvialReader on = new FluvialReader(f.header, f.source(), drawnVectors(f, s));
        Window w = new Window(on, 120, 490, 161, 21, (x, z) -> 50.0);
        long seen = 0;
        long bad = 0;
        double worst = 0.0;
        for (int x = 120; x <= 280; x++) {
            double level = 700.0 - 3.0 * (x - 100);
            for (int k = 4; k <= 7; k++) {
                for (int z : new int[] { 500 - k, 500 + k }) {
                    int q = w.at(x, z);
                    if (!w.dry(q)) continue;
                    seen++;
                    if (w.h[q] < level - 1e-9) bad++;
                    worst = Math.max(worst, level - w.h[q]);
                }
            }
        }
        report("revision 5a, straight reach falling 3 per block over a pit: no dry block of its bank zone lies below the water at its projection "
            + "(the stream's own water downstream bounds no bank floor below that)", seen == 161 * 8 && bad == 0,
            bad + " of " + seen + " blocks below, deepest " + worst);
        // Beyond the bank zone the stream's own water bounds the floor by the cone alone.
        Window far = new Window(on, 120, 470, 193, 61, (x, z) -> 50.0);
        long beyond = 0;
        long over = 0;
        double worstOver = 0.0;
        for (int x = 136; x <= 296; x++) {
            for (int k = 8; k <= 14; k++) {
                for (int z : new int[] { 500 - k, 500 + k }) {
                    int q = far.at(x, z);
                    if (!far.dry(q) || !(far.h[q] > 50.0)) continue;
                    beyond++;
                    double cap = Double.POSITIVE_INFINITY;
                    for (int dz = -16; dz <= 16; dz++) {
                        for (int dx = -16; dx <= 16; dx++) {
                            if (dx * dx + dz * dz > 256) continue;
                            int e = far.at(x + dx, z + dz);
                            if (far.cls[e] == BlockSample.CHANNEL) cap = Math.min(cap, far.wl[e] + f.header.read.freeboard + f.header.read.leveeSlope * Math.sqrt(dx * dx + dz * dz));
                        }
                    }
                    if (far.h[q] > cap + 2.0) {
                        over++;
                        worstOver = Math.max(worstOver, far.h[q] - cap);
                    }
                }
            }
        }
        report("revision 5a, straight reach falling 3 per block over a pit: beyond its bank zone a raised block stands at most freeboard + leveeSlope "
            + "per block of distance (+ 2) above the stream's water within 16 blocks", beyond > 500 && over == 0, over + " of " + beyond
            + " raised blocks above, worst " + worstOver);
    }

    /**
     * Amendment 2 (M2): the ring's rules on flat forms. (1) More than 32 segments can wet a 4-neighbour: a stream 1.5 wide
     * drawn with vertices every 0.04 blocks 1.5 blocks north of block (500, 500) at 100 and another 1.5 blocks south of it
     * at 120 (listed after the first's 45 near segments); the block stands at or above the water of each of its wetted
     * 4-neighbours. (2) A lake-wetted neighbour is no ring neighbour, even where a channel's band overlaps it: a stream at
     * 105 runs inside a lake at 100 along its shore (x = 718.5, 4 wide), a stream at 95 on land along x = 726; the dry
     * shore blocks x = 721 between them take no ring from the lake cells at x = 720, so their bank floor (the lake
     * stream's) is bounded toward the low stream: the even grade from that floor down to its bank top. (3) A cell two
     * streams wet at exactly the same relative distance is sampled with the first in index order, and a dry block beside
     * it takes that water as its ring: streams at 100 and 110, 4 wide, end side by side 2 blocks apart at z = 500; the
     * block (501, 502) beside the tied cell (501, 501) stands at that cell's water + at most the freeboard.
     */
    static void revision5aRing() {
        StoredForm f = flatForm(0, null, 0.0, 0f);
        ReadParameters rp = f.header.read;
        Drawn dense = new Drawn().at(400, 498.5, 100, 1.5).to(498.2, 498.5, 100, 1.5, 4);
        dense.to(501.8, 498.5, 100, 1.5, 0.04).to(600, 498.5, 100, 1.5, 4);
        Drawn other = new Drawn().at(400, 501.5, 120, 1.5).to(600, 501.5, 120, 1.5, 4);
        FluvialReader many = new FluvialReader(f.header, f.source(), drawnVectors(f, dense, other));
        Window w = new Window(many, 495, 495, 11, 11, (x, z) -> 50.0);
        int b = w.at(500, 500);
        int near = 0;
        int candidates = 0;
        ChannelVectors cv = drawnVectors(f, dense, other);
        for (int q = 0; q + 1 < cv.x.length; q++) {
            if (q + 1 == cv.start[1]) continue;
            double ex = cv.x[q + 1] - cv.x[q];
            double ez = cv.z[q + 1] - cv.z[q];
            double tt = Math.max(0.0, Math.min(1.0, ((500 - cv.x[q]) * ex + (500 - cv.z[q]) * ez) / (ex * ex + ez * ez)));
            if (Math.hypot(cv.x[q] + tt * ex - 500, cv.z[q] + tt * ez - 500) < Math.max(0.5 * Math.max(cv.width[q], cv.width[q + 1]), rp.minHalfWidth) + 1.0) candidates++;
        }
        boolean below = false;
        for (int e : new int[] { b - 1, b + 1, b - w.n, b + w.n }) {
            if (w.cls[e] != BlockSample.CHANNEL) continue;
            near++;
            if (w.h[b] < w.wl[e] - 1e-9) below = true;
        }
        report("revision 5a, ring with more than 32 candidate segments: the block stands at or above the water of each wetted 4-neighbour",
            candidates > 32 && near == 2 && w.dry(b) && !below, candidates + " candidate segments, " + near + " wetted 4-neighbours, block at "
            + w.h[b] + " beside water at " + w.wl[b - w.n] + " and " + w.wl[b + w.n]);

        // (2) the lake: nodes 70 .. 90 x 55 .. 75 (blocks 560 .. 720 x 440 .. 600), level 100, bed 90.
        StoredForm lake = flatForm(0, new int[] { 70, 55, 90, 75 }, 90.0, 100f);
        Drawn inLake = new Drawn().at(718.5, 450, 105, 4).to(718.5, 590, 105, 4, 4);
        Drawn onLand = new Drawn().at(726, 430, 95, 4).to(726, 610, 95, 4, 4);
        FluvialReader shore = new FluvialReader(lake.header, lake.source(), drawnVectors(lake, inLake, onLand));
        Window s = new Window(shore, 715, 470, 15, 101, (x, z) -> 50.0);
        double zone = Math.max(rp.bankBlendWidths * 4.0, rp.minBankBlocks);
        double eS = 2.5 - 2.0;
        double floorS = 105.0 + rp.freeboard * (1.0 - eS / zone);
        double topT = 95.0 + rp.freeboard;
        double edgeT = 5.0 - 2.0;
        double want = Math.max(Math.min(floorS, Math.max(topT + rp.leveeSlope * edgeT, topT + (floorS - topT) * edgeT / (edgeT + eS))), 100.0);
        long shoreBlocks = 0;
        long shoreBad = 0;
        for (int z = 470; z <= 570; z++) {
            int q = s.at(721, z);
            if (s.cls[q - 1] != BlockSample.LAKE || !s.dry(q)) {
                shoreBad++;
                continue;
            }
            shoreBlocks++;
            if (Math.abs(s.h[q] - want) > 1e-9) shoreBad++;
        }
        report("revision 5a, ring: a lake-wetted 4-neighbour is no ring neighbour where a channel's band overlaps it; the shore block's bank floor is "
            + "bounded toward the lower stream beside it by the even grade", shoreBlocks == 101 && shoreBad == 0, shoreBad + " of 101 shore blocks off "
            + want + " (block at " + s.h[s.at(721, 520)] + ")");

        // (3) the tie.
        Drawn left = new Drawn().at(500, 300, 100, 4).to(500, 500, 100, 4, 4);
        Drawn right = new Drawn().at(502, 300, 110, 4).to(502, 500, 110, 4, 4);
        FluvialReader tie = new FluvialReader(f.header, f.source(), drawnVectors(f, left, right));
        Window t = new Window(tie, 496, 496, 10, 10, (x, z) -> 50.0);
        int cell = t.at(501, 501);
        int blk = t.at(501, 502);
        boolean ok = t.cls[cell] == BlockSample.CHANNEL && t.wl[cell] == 100.0 && t.dry(blk) && t.h[blk] >= t.wl[cell] - 1e-9
            && t.h[blk] <= t.wl[cell] + rp.freeboard + 1e-9;
        report("revision 5a, ring: a cell two streams wet at the same relative distance is sampled with the first in index order, and the dry "
            + "block beside it takes that water as its ring", ok, "cell water " + t.wl[cell] + ", block " + t.h[blk]);
    }

    /** 5b study: active nodes of the fixture island that forcing B (0.85 over 20 of 30 steps) never changes. */
    static final long FORCING_B_UNTOUCHED = 2859;

    /**
     * 5b study, forcing B (relief scaled to 0.85 and grown back over the first 20 of 30 steps) on the fixture island: every
     * active node that no process ever changed (outside the zone the solver reports) ends bit-equal to its input height,
     * checked against the input itself; their number is pinned; 8 threads give the 1-thread hash; B differs from A.
     */
    static void forcingB(SyntheticIsland island, String hashA) {
        HydrologyInput[] ins = new HydrologyInput[2];
        for (int k = 0; k < 2; k++) {
            HydrologyInput in = input(island, k == 0 ? 1 : 8, false, null, null);
            ErosionParameters.Builder b = in.erosion.toBuilder();
            b.set("upliftFactor", "0.85");
            b.set("upliftSteps", "20");
            ins[k] = new HydrologyInput(in.originX, in.originZ, in.spacing, in.width, in.height, in.seaLevel, in.baseElevation, in.nodeKind,
                in.owned, in.erodibility, in.rain, b.build(), in.network, in.read, SolveControl.NONE, null);
        }
        HydrologySolver.Detailed d = HydrologySolver.solveDetailed(ins[0]);
        HydrologyResult d8 = HydrologySolver.solve(ins[1]);
        boolean[] touched = d.solve.upliftTouched;
        float[] zf = d.state.finalElevation();
        float[] base = ins[0].baseElevation;
        long untouched = 0;
        long off = 0;
        for (int i = 0; i < zf.length; i++) {
            if (!d.state.active(i) || touched[i]) continue;
            untouched++;
            if (Float.floatToRawIntBits(zf[i]) != Float.floatToRawIntBits(base[i])) off++;
        }
        boolean ok = touched != null && off == 0 && untouched == FORCING_B_UNTOUCHED && d8.contentHash.equals(d.result.contentHash)
            && !d.result.contentHash.equals(hashA);
        report("5b study, forcing B: every active node no process ever changed ends bit-equal to its RTF height (" + FORCING_B_UNTOUCHED
            + " such nodes on the fixture island); 8 threads = 1 thread; B differs from A", ok, "untouched " + untouched + ", not bit-equal "
            + off + ", active " + d.state.activeCount + ", rounding pits raised " + d.solve.upliftPitFixes + ", hash " + d.result.contentHash
            + ", 8 threads " + d8.contentHash.equals(d.result.contentHash));
    }

    /** Revision 5's default forcing (B additive 0.85 over 20 of 30 steps) on the fixture island: pinned results. */
    static final long FORCING_B_ADDITIVE_UNTOUCHED = 3001;
    static final long FORCING_B_ADDITIVE_RAISED = 40071;
    /** Lakes re-flooded at their sill (forcing B, LakeEvolution.relevel) on the fixture island. */
    static final int FORCING_B_ADDITIVE_RELEVELS = 58;
    static final String FORCING_B_ADDITIVE_HASH = "87ca3208f5edc0966a83a8d69472f08e3af73f7ae1db353d02e19911a227d31c";
    static final long FORCING_B_ADDITIVE_FLOORS = 179;
    static final double FORCING_B_ADDITIVE_THETA = 0.6033066082225383;
    static final double FORCING_B_ADDITIVE_THETA_WITH_FLOORS = 0.8917328690347047;

    /**
     * Revision 5's default forcing, B additive 0.85 (every node rises by its own base's rise, the relief grown back over the
     * first 20 of 30 steps), on the fixture island: untouched active nodes end bit-equal to their input height; their number,
     * the nodes the rounding-pit fill raised and the hash are pinned (the fill floods only the nodes that drain into a pit,
     * and must give the whole-lattice flood's result bit for bit); 8 threads give the 1-thread hash.
     */
    static void forcingBAdditive(SyntheticIsland island, String hashA) {
        HydrologyInput[] ins = new HydrologyInput[2];
        for (int k = 0; k < 2; k++) {
            HydrologyInput in = input(island, k == 0 ? 1 : 8, false, null, null);
            ErosionParameters.Builder b = in.erosion.toBuilder();
            b.set("upliftFactor", "0.85");
            b.set("upliftSteps", "20");
            b.set("upliftAdditive", "true");
            ins[k] = new HydrologyInput(in.originX, in.originZ, in.spacing, in.width, in.height, in.seaLevel, in.baseElevation, in.nodeKind,
                in.owned, in.erodibility, in.rain, b.build(), in.network, in.read, SolveControl.NONE, null);
        }
        HydrologySolver.Detailed d = HydrologySolver.solveDetailed(ins[0]);
        HydrologyResult d8 = HydrologySolver.solve(ins[1]);
        boolean[] touched = d.solve.upliftTouched;
        float[] zf = d.state.finalElevation();
        float[] base = ins[0].baseElevation;
        long untouched = 0;
        long off = 0;
        for (int i = 0; i < zf.length; i++) {
            if (!d.state.active(i) || touched[i]) continue;
            untouched++;
            if (Float.floatToRawIntBits(zf[i]) != Float.floatToRawIntBits(base[i])) off++;
        }
        boolean ok = touched != null && off == 0 && untouched == FORCING_B_ADDITIVE_UNTOUCHED && d.solve.upliftPitFixes == FORCING_B_ADDITIVE_RAISED
            && legacyHash(d.result.stored).equals(FORCING_B_ADDITIVE_HASH) && d8.contentHash.equals(d.result.contentHash) && !d.result.contentHash.equals(hashA);
        report("revision 5 default forcing, B additive 0.85: untouched active nodes end bit-equal to their RTF height; untouched "
            + FORCING_B_ADDITIVE_UNTOUCHED + ", rounding-pit raises " + FORCING_B_ADDITIVE_RAISED + " and the hash pinned; 8 threads = 1 thread", ok,
            "untouched " + untouched + ", not bit-equal " + off + ", raised " + d.solve.upliftPitFixes + ", hash " + d.result.contentHash
            + ", 8 threads " + d8.contentHash.equals(d.result.contentHash));
        Map<String, Object> g3 = map(d.result.statistics, "3b_slopeAreaWithoutBreachCuts");
        Object floors = g3.get("floorNodes");
        Object with = g3.get("concavityWithFloors");
        Object without = g3.get("concavity");
        boolean gOk = Long.valueOf(FORCING_B_ADDITIVE_FLOORS).equals(floors == null ? null : ((Number) floors).longValue())
            && with instanceof Double && without instanceof Double && Math.abs((Double) without - FORCING_B_ADDITIVE_THETA) < 1e-9
            && Math.abs((Double) with - FORCING_B_ADDITIVE_THETA_WITH_FLOORS) < 1e-9
            && Double.valueOf(1.5e-4).equals(g3.get("floorSlope"));
        report("gate 3b leaves out the epsilon floors (slope <= 1.5e-4) and reports the fit with them: B additive 0.85 on the fixture island, "
            + FORCING_B_ADDITIVE_FLOORS + " floor nodes, theta " + FORCING_B_ADDITIVE_THETA + " without them and " + FORCING_B_ADDITIVE_THETA_WITH_FLOORS + " with them", gOk, "floor nodes " + floors + ", theta " + without + ", with floors " + with);
        Map<String, Object> ex = map(d.result.statistics, "13_lakeExits");
        report("forcing B additive 0.85 on the fixture island: lakes whose sill rose above their level are re-flooded at it (" + FORCING_B_ADDITIVE_RELEVELS
            + " re-levellings) and no lake's outflow stands more than 0.01 above its level",
            passFlag(d.result.statistics, "13_lakeExits") && d.solve.upliftRelevels == FORCING_B_ADDITIVE_RELEVELS, String.valueOf(ex));
        // Relief back only after the last step: the rescale after the loop re-levels too.
        HydrologyInput in = input(island, 1, false, null, null);
        ErosionParameters.Builder lb = in.erosion.toBuilder();
        lb.set("upliftFactor", "0.85");
        lb.set("upliftSteps", String.valueOf(in.erosion.steps));
        lb.set("upliftAdditive", "true");
        HydrologySolver.Detailed late = HydrologySolver.solveDetailed(new HydrologyInput(in.originX, in.originZ, in.spacing, in.width, in.height,
            in.seaLevel, in.baseElevation, in.nodeKind, in.owned, in.erodibility, in.rain, lb.build(), in.network, in.read, SolveControl.NONE, null));
        long lateUntouched = 0;
        for (int i = 0; i < late.state.lattice.size; i++) if (late.state.active(i) && !late.solve.upliftTouched[i]) lateUntouched++;
        report("forcing B additive 0.85 with the relief back only after the last step (upliftSteps = steps): no lake's outflow stands more than 0.01 above its level; every untouched active node ends bit-equal to RTF",
            passFlag(late.result.statistics, "13_lakeExits") && late.solve.upliftOutsideNotEqual == 0 && lateUntouched > 0 && late.solve.upliftRescales == in.erosion.steps,
            "relevels " + late.solve.upliftRelevels + ", rescales " + late.solve.upliftRescales + ", untouched " + lateUntouched + ", not bit-equal "
                + late.solve.upliftOutsideNotEqual + ", " + late.result.statistics.get("13_lakeExits"));
        lakeRelevel();
        relevelInflowPit();
    }

    /**
     * The solver's re-levelling fills pits again: a tarn whose sill stands 0.4 above its level, all its nodes one ulp above
     * the sill, and an inflow north of x = 10 two ulps above it draining into the lake. The surface laid again from the sill
     * rises an ulp per link (x = 10 five ulps up), above the inflow; ErosionSolver.relevel raises the inflow (rounding-pit
     * fill) so that every active node still has a strictly lower neighbour.
     */
    static void relevelInflowPit() {
        int w = 22;
        ErosionParameters p = ErosionParameters.builder().build();
        Lattice lat = new Lattice(w, 5, 12.0);
        float[] z0 = new float[lat.size];
        byte[] land = new byte[lat.size];
        float[] k = new float[lat.size];
        float[] rain = new float[lat.size];
        java.util.Arrays.fill(k, 1f);
        java.util.Arrays.fill(rain, 1f);
        for (int x = 0; x < w; x++) {
            float m = x < 5 ? 210f - x : x < 15 ? 150f : x == 15 ? 170f : 160f - x;
            for (int r = 0; r < 5; r++) z0[r * w + x] = r == 2 ? m : m + 80f;
            land[2 * w + x] = (byte) (x > 0 && x < w - 1 ? 1 : 0);
        }
        int inflow = w + 10;
        land[inflow] = 1;
        z0[inflow] = 171f;
        ErosionState st = new ErosionState(lat, z0, land, k, rain, 63.0);
        int outlet = 2 * w + 15;
        int id = st.addLake(170f, outlet);
        float sill = 170.4f;
        for (int x = 5; x < 15; x++) {
            int i = 2 * w + x;
            st.flags[i] |= NodeFlags.LAKE;
            st.lakeId.set(i, id);
            st.z[i] = Math.nextUp(sill);
        }
        st.flags[outlet] |= NodeFlags.LAKE_OUTLET;
        st.z[outlet] = sill;
        st.z[inflow] = Math.nextUp(Math.nextUp(sill));
        st.initSlopeLimits(p);
        ErosionSolver.Result res = new ErosionSolver.Result();
        boolean[] touched = new boolean[lat.size];
        int relevelled;
        try (RowParallel parallel = new RowParallel(1)) {
            relevelled = ErosionSolver.relevel(st, p, new LakeEvolution(lat), parallel, touched, res);
        }
        float lakeAt10 = st.z[2 * w + 10];
        boolean routes;
        try {
            new FlowRouting(lat).computeReceivers(st, p, null, 0, lat.height);
            routes = true;
        } catch (IllegalStateException e) {
            routes = false;
        }
        boolean ok = relevelled == 1 && st.lakeLevel[id] == sill && lakeAt10 > Math.nextUp(Math.nextUp(sill)) && st.z[inflow] > Math.nextUp(Math.nextUp(sill))
            && res.upliftPitFixes > 0 && touched[inflow] && routes;
        report("forcing B re-levelling fills pits again: an inflow the re-laid lake surface rises over is raised by the rounding-pit fill and every node still drains",
            ok, String.format(java.util.Locale.ROOT, "re-levelled %d, level %.4f, lake at x = 10 %.6f, inflow %.6f, pit raises %d, inflow in the zone %b, routes %b",
                relevelled, st.lakeLevel[id], lakeAt10, st.z[inflow], res.upliftPitFixes, touched[inflow], routes));
    }

    /**
     * Forcing B's lake-exit fault on a hand-made tarn (10 nodes, bed 150, level 170, 20 deep): its outlet, and the lake's
     * routing surface behind it, stand 0.4 above the level, as a rescale and its pit fill leave them when the exit channel
     * rises more than the lake. Check 13 finds the lake (outflow 0.4 above); LakeEvolution.relevel re-floods it at the sill
     * (level 170.4, still a lake of 10 nodes) and check 13 passes. A sill 0.0005 above the level (rounding) is left alone,
     * and so is a tarn whose outlet is a base node standing at its level (the sill counts base nodes). A tarn at its level
     * whose routing surface is tilted (west end 0.5 up, as the additive rescale leaves a lake's shallow side) and spills
     * over a side node 0.2 above the water is found and re-flooded flat at 170 (its outflow over the outlet again); so is
     * one whose outlet already lies 0.03 below its level (draining, under update's 0.05): its level stays 170.
     */
    static void lakeRelevel() {
        float[] sills = { 170.4f, 170.0005f, 170f, 170f, 169.97f };
        int[] relevelled = new int[5];
        float[] level = new float[5];
        int[] lakeNodes = new int[5];
        int[] aboveBefore = new int[5];
        int[] aboveAfter = new int[5];
        double[] excessBefore = new double[5];
        double[] excessAfter = new double[5];
        boolean outletKept = true;
        int w = 22;
        for (int c = 0; c < 5; c++) {
            boolean baseOutlet = c == 2;
            boolean tilted = c >= 3;
            ErosionParameters p = ErosionParameters.builder().build();
            Lattice lat = new Lattice(w, 5, 12.0);
            float[] z0 = new float[lat.size];
            byte[] land = new byte[lat.size];
            float[] k = new float[lat.size];
            float[] rain = new float[lat.size];
            java.util.Arrays.fill(k, 1f);
            java.util.Arrays.fill(rain, 1f);
            for (int x = 0; x < w; x++) {
                float m = x < 5 ? 210f - x : x < 15 ? 150f : x == 15 ? 170f : 160f - x;
                for (int r = 0; r < 5; r++) z0[r * w + x] = r == 2 ? m : m + 80f;
                land[2 * w + x] = (byte) (x > 0 && x < w - 1 && !(baseOutlet && x == 15) ? 1 : 0);
            }
            if (tilted) {
                // A side node 0.2 above the water north of x = 6, draining north to a base node at 100.
                land[w + 6] = 1;
                z0[w + 6] = 170.2f;
                z0[6] = 100f;
            }
            ErosionState st = new ErosionState(lat, z0, land, k, rain, 63.0);
            int outlet = 2 * w + 15;
            int id = st.addLake(170f, outlet);
            for (int x = 5; x < 15; x++) {
                int i = 2 * w + x;
                st.flags[i] |= NodeFlags.LAKE;
                st.lakeId.set(i, id);
                st.z[i] = tilted && x < 8 ? 170.5f + (8 - x) * 1e-3f : sills[c] + (15 - x) * 1e-4f;
            }
            if (!baseOutlet) st.flags[outlet] |= NodeFlags.LAKE_OUTLET;
            st.z[outlet] = sills[c];
            st.initSlopeLimits(p);
            FlowRouting fr = new FlowRouting(lat);
            fr.computeReceivers(st, p, null, 0, lat.height);
            ErosionSolver.Result r = new ErosionSolver.Result();
            r.state = st;
            r.routing = fr;
            Map<String, Object> before = Checks.lakeExits(r);
            relevelled[c] = new LakeEvolution(lat).relevel(st);
            fr.computeReceivers(st, p, null, 0, lat.height);
            Map<String, Object> after = Checks.lakeExits(r);
            for (int x = 5; x < 15; x++) if ((st.flags[2 * w + x] & NodeFlags.LAKE) != 0) lakeNodes[c]++;
            level[c] = st.lakeLevel[st.lakeId.get(2 * w + 10) >= 0 ? st.lakeId.get(2 * w + 10) : id];
            aboveBefore[c] = ((Number) before.get("lakesAbove")).intValue();
            aboveAfter[c] = ((Number) after.get("lakesAbove")).intValue();
            excessBefore[c] = ((Number) before.get("maxExcess")).doubleValue();
            excessAfter[c] = ((Number) after.get("maxExcess")).doubleValue();
            if (!baseOutlet) outletKept &= (st.flags[outlet] & NodeFlags.LAKE_OUTLET) != 0;
        }
        // Check 13 counts the level of a lake the outflow reaches: a tarn at 170 whose outflow enters a lake recorded at 170.4.
        int downAbove;
        double downExcess;
        {
            ErosionParameters p = ErosionParameters.builder().build();
            Lattice lat = new Lattice(w, 5, 12.0);
            float[] z0 = new float[lat.size];
            byte[] land = new byte[lat.size];
            float[] k = new float[lat.size];
            float[] rain = new float[lat.size];
            java.util.Arrays.fill(k, 1f);
            java.util.Arrays.fill(rain, 1f);
            for (int x = 0; x < w; x++) {
                float m = x < 5 ? 210f - x : x < 15 ? 150f : x == 15 ? 170f : 160f - x;
                for (int r = 0; r < 5; r++) z0[r * w + x] = r == 2 ? m : m + 80f;
                land[2 * w + x] = (byte) (x > 0 && x < w - 1 ? 1 : 0);
            }
            ErosionState st = new ErosionState(lat, z0, land, k, rain, 63.0);
            int a = st.addLake(170f, 2 * w + 15);
            int b = st.addLake(170.4f, -1);
            for (int x = 5; x < 19; x++) {
                if (x == 15) continue;
                int i = 2 * w + x;
                st.flags[i] |= NodeFlags.LAKE;
                st.lakeId.set(i, x < 15 ? a : b);
                if (x < 15) st.z[i] = 170f + (15 - x) * 1e-4f;
            }
            st.initSlopeLimits(p);
            FlowRouting fr = new FlowRouting(lat);
            fr.computeReceivers(st, p, null, 0, lat.height);
            ErosionSolver.Result r = new ErosionSolver.Result();
            r.state = st;
            r.routing = fr;
            Map<String, Object> m = Checks.lakeExits(r);
            downAbove = ((Number) m.get("lakesAbove")).intValue();
            downExcess = ((Number) m.get("maxExcess")).doubleValue();
        }
        boolean ok = downAbove == 1 && Math.abs(downExcess - 0.4) < 1e-4 &&aboveBefore[0] == 1 && Math.abs(excessBefore[0] - 0.4) < 1e-4 && relevelled[0] == 1 && level[0] == 170.4f
            && lakeNodes[0] == 10 && aboveAfter[0] == 0 && excessAfter[0] == 0.0
            && aboveBefore[1] == 0 && relevelled[1] == 0 && level[1] == 170f && lakeNodes[1] == 10 && outletKept
            && aboveBefore[2] == 0 && relevelled[2] == 0 && level[2] == 170f && lakeNodes[2] == 10
            && aboveBefore[3] == 1 && Math.abs(excessBefore[3] - 0.2) < 1e-4 && relevelled[3] == 1 && level[3] == 170f && lakeNodes[3] == 10
            && aboveAfter[3] == 0 && excessAfter[3] == 0.0
            && aboveBefore[4] == 1 && relevelled[4] == 1 && level[4] == 170f && lakeNodes[4] == 10 && aboveAfter[4] == 0;
        report("forcing B lake exits: a tarn whose sill stands 0.4 above its level is found by check 13 and re-flooded at the sill (level 170.4, 10 lake nodes), then passes; a sill 0.0005 above and a base-node outlet at the level are left alone; a tilted surface spilling over a side 0.2 above is re-flooded flat (its level kept when its outlet is 0.03 below); an outflow into a lake 0.4 higher is found",
            ok, String.format(java.util.Locale.ROOT, "lifted 0.4: check 13 before %d lake(s) above (excess %.5f), re-levelled %d, level %.4f, %d lake nodes, after %d (excess %.5f); lifted 0.0005: before %d (excess %.5f), re-levelled %d, level %.4f, %d lake nodes; base outlet at the level: before %d, re-levelled %d, level %.4f, %d lake nodes; tilted: before %d (excess %.5f), re-levelled %d, level %.4f, %d lake nodes, after %d (excess %.5f); tilted, outlet 0.03 below: before %d, re-levelled %d, level %.4f, %d lake nodes, after %d; outlets kept %b; outflow into a lake 0.4 higher: %d above (excess %.5f)",
                aboveBefore[0], excessBefore[0], relevelled[0], level[0], lakeNodes[0], aboveAfter[0], excessAfter[0], aboveBefore[1], excessBefore[1], relevelled[1], level[1], lakeNodes[1],
                aboveBefore[2], relevelled[2], level[2], lakeNodes[2], aboveBefore[3], excessBefore[3], relevelled[3], level[3], lakeNodes[3], aboveAfter[3], excessAfter[3],
                aboveBefore[4], relevelled[4], level[4], lakeNodes[4], aboveAfter[4],
                outletKept, downAbove, downExcess));
    }

    /**
     * Forcing B's rounding-pit fill floods only the nodes without a strictly descending path to a base node; on 300 small
     * lattices with many equal heights (heights 60 to 66 in whole blocks; sea, border and wall nodes among them) it gives the
     * whole-lattice flood's heights, raised count and zone marks bit for bit. The reference here is that flood: a priority
     * flood from every base node that is not a wall, by (height, node index), raising a node not strictly above the node it is
     * reached from to the next float above it.
     */
    static void pitFillLocalEqualsWhole() {
        int w = 16;
        int h = 12;
        int n = w * h;
        Lattice lat = new Lattice(w, h, 8.0);
        float[] one = new float[n];
        java.util.Arrays.fill(one, 1f);
        ErosionParameters p = ErosionParameters.builder().build();
        int differ = 0;
        long raisedAll = 0;
        int withPits = 0;
        try (RowParallel parallel = new RowParallel(1)) {
            for (int seed = 1; seed <= 300; seed++) {
                java.util.Random rnd = new java.util.Random(seed);
                float[] z0 = new float[n];
                byte[] land = new byte[n];
                for (int i = 0; i < n; i++) {
                    z0[i] = 60f + rnd.nextInt(7);
                    land[i] = (byte) (rnd.nextInt(10) == 0 ? 0 : 1);
                }
                ErosionState st = new ErosionState(lat, z0, land, one, one, 62.0);
                for (int k = 0; k < 3; k++) {
                    int i = rnd.nextInt(n);
                    if (st.active(i)) st.makeWall(i);
                }
                float[] ref = st.z.clone();
                boolean[] refTouched = new boolean[n];
                long refRaised = wholeFlood(st, ref, refTouched);
                boolean[] touched = new boolean[n];
                long raised = ErosionSolver.unpit(st, p, parallel, touched);
                boolean same = raised == refRaised && java.util.Arrays.equals(touched, refTouched);
                for (int i = 0; i < n && same; i++) same = Float.floatToRawIntBits(st.z[i]) == Float.floatToRawIntBits(ref[i]);
                if (!same) differ++;
                if (refRaised > 0) withPits++;
                raisedAll += refRaised;
            }
        }
        report("forcing B's rounding-pit fill: the local flood equals the whole-lattice flood bit for bit on 300 lattices with equal heights",
            differ == 0 && withPits >= 250, "differing lattices " + differ + ", lattices with pits " + withPits + ", raised " + raisedAll);
    }

    /** The whole-lattice priority flood the local rounding-pit fill must equal (see pitFillLocalEqualsWhole). */
    private static long wholeFlood(ErosionState st, float[] z, boolean[] touched) {
        Lattice lat = st.lattice;
        int w = lat.width;
        int rows = lat.height;
        java.util.PriorityQueue<long[]> heap = new java.util.PriorityQueue<>((a, b) -> a[0] != b[0]
            ? Float.compare(Float.intBitsToFloat((int) a[0]), Float.intBitsToFloat((int) b[0])) : Long.compare(a[1], b[1]));
        boolean[] seen = new boolean[lat.size];
        for (int i = 0; i < lat.size; i++) {
            if (st.active(i) || st.wall(i)) continue;
            seen[i] = true;
            heap.add(new long[] { Float.floatToRawIntBits(z[i]), i });
        }
        long raised = 0;
        while (!heap.isEmpty()) {
            long[] top = heap.poll();
            int c = (int) top[1];
            float zc = Float.intBitsToFloat((int) top[0]);
            for (int k = 0; k < 8; k++) {
                int xx = c % w + Lattice.DX[k];
                int zz = c / w + Lattice.DZ[k];
                if (xx < 0 || zz < 0 || xx >= w || zz >= rows) continue;
                int j = zz * w + xx;
                if (seen[j] || !st.active(j)) continue;
                seen[j] = true;
                if (!(z[j] > zc)) {
                    z[j] = Math.nextUp(zc);
                    touched[j] = true;
                    raised++;
                }
                heap.add(new long[] { Float.floatToRawIntBits(z[j]), j });
            }
        }
        return raised;
    }

    /** Whether a reader with the fixture's read parameters, the name-value pairs given changed, refuses to be built. */
    static boolean refused(String... read) {
        StoredForm f = flatForm(0, null, 0.0, 0f, read);
        try {
            new FluvialReader(f.header, f.source(), drawnVectors(f, new Drawn().at(100, 500, 100, 4).to(200, 500, 99, 4, 4)));
            return false;
        } catch (IllegalArgumentException e) {
            return true;
        }
    }

    /**
     * Amendment 2 (m2): read parameters that would make samples NaN or break a rule are refused when the reader is built,
     * one line each (the review's probe: levelWindow 0 left 1,636 dry blocks below the water beside them, sideRadius 0 gave
     * walls of 8 or more at 420 of 1,636); with the valley side off (sideReach 0) the side's own parameters are not checked.
     */
    static void readParameterChecks() {
        report("read parameters: levelWindow 0 is refused while the valley side is on", refused("levelWindow", "0"), "");
        report("read parameters: sideRadius 0 is refused while the valley side is on", refused("sideRadius", "0"), "");
        report("read parameters: sideApron beyond sideReach is refused while the valley side is on", refused("sideApron", "16.5"), "");
        report("read parameters: a value that is not finite is refused (freeboard NaN)", refused("freeboard", "NaN"), "");
        report("read parameters: minBankBlocks 0 is refused", refused("minBankBlocks", "0"), "");
        report("read parameters: minHalfWidth 0 is refused", refused("minHalfWidth", "0"), "");
        report("read parameters: with the valley side off (sideReach 0) levelWindow 0, sideRadius 0 and sideApron 3 are accepted, and the defaults",
            !refused("sideReach", "0", "levelWindow", "0", "sideRadius", "0") && !refused(), "");
    }

    /** Largest step between dry 4-neighbours of the window that both lie 2 or more blocks (Chebyshev) from channel water. */
    static double dryStep(Window w) {
        double worst = 0.0;
        for (int j = 2; j < w.m - 3; j++) {
            for (int i = 2; i < w.n - 3; i++) {
                int q = j * w.n + i;
                for (int e : new int[] { q + 1, q + w.n }) {
                    if (!w.dry(q) || !w.dry(e) || w.near(q, 2) > Double.NEGATIVE_INFINITY || w.near(e, 2) > Double.NEGATIVE_INFINITY) continue;
                    worst = Math.max(worst, Math.abs(w.h[q] - w.h[e]));
                }
            }
        }
        return worst;
    }

    /** Amendment 3: the pool-into-chute probe's largest dry step under the final rule, 4.997 (amendment 2 15.44, candidate 3
     * 8.13 in the review's probe), and the reverse, 16.622 (amendment 2 16.62, candidate 3 29.33), each pinned to the
     * hundredth above; and the sum of the dry heights of the chute-into-pool window (where a wider segment's own bank top lies
     * below the stream's, so the higher of the two is taken). */
    static final double POOL_CHUTE_STEP = 5.0;
    static final double CHUTE_POOL_STEP = 16.63;
    static final double CHUTE_POOL_SUM = 2053472.478339;
    /** Delta check 2: the 14-to-40 widening on a slope, pinned to the hundredth above the final rule's 2.146 (the review's
     * RvProbe4: 2.15; without the wider clause of sideAt 7.098 here, 7.10 there). */
    static final double SLOPE_WIDEN_STEP = 2.15;

    /**
     * Amendment 2: the valley side of a stream whose width changes within a few blocks, on flat forms (level streams at
     * 100 along z = 500). (1) Width 4 to x 400, 30 from x 408 (the review's probe): over ground at 200 the side has no step
     * away from the water larger than the sides of streams 4 and 30 wide have (where the width grows within reach a
     * stream's side is the largest lowering over its segments within their cap); (2) the same stream drawn with
     * vertices every 0.04 blocks over 40 blocks gives the same heights (hundreds of segments within their cap); (3) over
     * ground at 50 every block's bank floor is that of the nearest segment among those within their own cap (sideReach +
     * the bank zone from the wetted edge), written out here on its own: beside the widening a segment of the narrow part
     * lies nearer but beyond its cap. (4) A stream 10 wide level at 600 that falls to 580 between arcs 96 and 97: the block
     * 28 blocks north of the vertex at arc 50.5 (23 from the wetted edge, beyond sideReach) under ground at 635.48 is
     * lowered by the exact share, its window [4.5, 96.5] taking half a cell of the fall: the lower bound of the reference
     * level that lets most blocks beyond sideReach skip it is taken beyond every window. (5) Amendment 3, the review's
     * probe: a pool 24 wide at 140 spilling into a chute 5 wide that falls 30 over 16 blocks, and the reverse, under ground
     * at 170: the largest dry step away from the water stays at the final rule's value.
     */
    static void revision5aSide() {
        StoredForm f = flatForm(0, null, 0.0, 0f);
        ReadParameters rp = f.header.read;
        Drawn widening = new Drawn().at(100, 500, 100, 4).to(400, 500, 100, 4, 4).to(408, 500, 100, 30, 2).to(900, 500, 100, 30, 4);
        Drawn narrow = new Drawn().at(100, 500, 100, 4).to(900, 500, 100, 4, 4);
        Drawn wide = new Drawn().at(100, 500, 100, 30).to(900, 500, 100, 30, 4);
        java.util.function.DoubleBinaryOperator high = (x, z) -> 200.0;
        double[] steps = new double[3];
        Drawn[] three = { widening, narrow, wide };
        for (int k = 0; k < 3; k++) steps[k] = dryStep(new Window(new FluvialReader(f.header, f.source(), drawnVectors(f, three[k])), 300, 440, 220, 120, high));
        report("revision 5a, side: where a stream widens from 4 to 30 within 8 blocks its side has no step away from the water larger than the "
            + "sides of streams 4 and 30 wide have", steps[0] <= Math.max(steps[1], steps[2]) + 1e-9, "largest step " + steps[0] + " (4 wide "
            + steps[1] + ", 30 wide " + steps[2] + ")");
        // Amendment 3: beside the narrow part of a stream widening from 8 to 10 (its cap 1.5 longer, under WIDER_STEP) the side
        // (within its cap) is that of a stream 8 wide throughout; widening to 14 (the cap 3.8 longer) the wider segments lower
        // blocks there.
        Drawn eight = new Drawn().at(100, 500, 100, 8).to(900, 500, 100, 8, 4);
        long[] same = new long[2];
        long[] lower = new long[2];
        long[] dryN = new long[2];
        Window plain = new Window(new FluvialReader(f.header, f.source(), drawnVectors(f, eight)), 340, 475, 58, 51, high);
        for (int k = 0; k < 2; k++) {
            Drawn grows = new Drawn().at(100, 500, 100, 8).to(400, 500, 100, 8, 4).to(408, 500, 100, k == 0 ? 10 : 14, 2)
                .to(900, 500, 100, k == 0 ? 10 : 14, 4);
            Window g = new Window(new FluvialReader(f.header, f.source(), drawnVectors(f, grows)), 340, 475, 58, 51, high);
            for (int q = 0; q < g.h.length; q++) {
                if (!g.dry(q)) continue;
                dryN[k]++;
                if (Double.doubleToRawLongBits(g.h[q]) == Double.doubleToRawLongBits(plain.h[q])) same[k]++;
                else if (g.h[q] < plain.h[q]) lower[k]++;
            }
        }
        report("revision 5a, side: a stream whose bench and cap grow by no more than WIDER_STEP among its segments within their cap is read at "
            + "its nearest segment alone (beside the narrow part of a widening from 8 to 10 the side of a stream 8 wide, bit for bit); growing more "
            + "(8 to 14) the wider segments lower blocks beside the narrow part", same[0] > 2000 && same[0] == dryN[0] && lower[1] > 100,
            "8 to 10: " + same[0] + " of " + dryN[0] + " dry blocks equal; 8 to 14: " + lower[1] + " lower, " + same[1] + " equal");
        // Delta check 2 (the review's RvProbe4): a stream widening from 14 to 40 over 8 blocks on a natural slope; beyond
        // sideReach of the narrow part's bench only the wider clause of sideAt lets the wider segments reach the block.
        Drawn slopeWide = new Drawn().at(100, 500, 100, 14).to(400, 500, 99, 14, 4).to(408, 500, 98.992, 40, 2).to(900, 500, 97, 40, 4);
        double slopeStep = dryStep(new Window(new FluvialReader(f.header, f.source(), drawnVectors(f, slopeWide)), 300, 440, 308, 120,
            (x, z) -> 100.0 + 0.8 * Math.abs(z - 500)));
        report("revision 5a, side: where a stream widens from 14 to 40 within 8 blocks on a slope of 0.8 the wider segments' sides reach the "
            + "blocks beyond sideReach of the narrow part: largest dry step away from the water at most " + SLOPE_WIDEN_STEP,
            slopeStep <= SLOPE_WIDEN_STEP, "largest step " + slopeStep);
        // Amendment 3 (the review's probe): a pool 24 wide at 140 spilling into a chute 5 wide that falls 30 over 16 blocks,
        // and the reverse, under ground at 170.
        Drawn pool = new Drawn().at(100, 500, 140, 24).to(400, 500, 139.5, 24, 4).to(408, 500, 139, 5, 2).to(424, 500, 109, 5, 2)
            .to(900, 500, 108, 5, 4);
        Drawn chute = new Drawn().at(100, 500, 140, 5).to(400, 500, 139.5, 5, 4).to(416, 500, 109.5, 5, 2).to(424, 500, 109, 24, 2)
            .to(900, 500, 108, 24, 4);
        double poolStep = dryStep(new Window(new FluvialReader(f.header, f.source(), drawnVectors(f, pool)), 300, 460, 200, 80, (x, z) -> 170.0));
        Window chuteWin = new Window(new FluvialReader(f.header, f.source(), drawnVectors(f, chute)), 300, 460, 200, 80, (x, z) -> 170.0);
        double chuteStep = dryStep(chuteWin);
        double chuteSum = 0.0;
        for (int q = 0; q < chuteWin.h.length; q++) if (chuteWin.dry(q)) chuteSum += chuteWin.h[q];
        report("revision 5a, side: where a wide pool spills into a narrow falling chute (and where the chute falls into the pool) the side of the "
            + "wider part refers to the higher of the stream's bank top and its own: largest dry step away from the water at most "
            + POOL_CHUTE_STEP + " (" + CHUTE_POOL_STEP + "); below the chute the dry heights sum to " + CHUTE_POOL_SUM + " (the pool's own, "
            + "lower bank top alone gives 2049998.43)", poolStep <= POOL_CHUTE_STEP && chuteStep <= CHUTE_POOL_STEP
            && Math.abs(chuteSum - CHUTE_POOL_SUM) < 1e-3, "pool into chute " + poolStep + ", chute into pool " + chuteStep + ", sum " + chuteSum);
        Drawn dense = new Drawn().at(100, 500, 100, 4).to(380, 500, 100, 4, 4).to(400, 500, 100, 4, 0.04).to(408, 500, 100, 30, 0.04)
            .to(420, 500, 100, 30, 0.04).to(900, 500, 100, 30, 4);
        Window a = new Window(new FluvialReader(f.header, f.source(), drawnVectors(f, widening)), 370, 460, 71, 81, high);
        Window b = new Window(new FluvialReader(f.header, f.source(), drawnVectors(f, dense)), 370, 460, 71, 81, high);
        long differ = 0;
        long lowered = 0;
        double worstD = 0.0;
        for (int q = 0; q < a.h.length; q++) {
            if (a.cut[q] > 0.0) lowered++;
            double dd = Math.abs(a.h[q] - b.h[q]);
            if (dd > 0.05 || a.cls[q] != b.cls[q]) differ++;
            worstD = Math.max(worstD, dd);
        }
        report("revision 5a, side: the widening drawn with vertices every 0.04 blocks (hundreds of segments within their cap in one index "
            + "cell, the wider ones last) has the side of the same widening drawn with vertices every 2 and 4 blocks (to 0.05: the denser "
            + "drawing samples the widening's edge at more points)",
            lowered > 1000 && differ == 0, differ + " of " + a.h.length + " blocks differ, worst " + worstD + "; " + lowered + " lowered");
        // (3) bank floors beside the widening over low ground.
        ChannelVectors wv = drawnVectors(f, widening);
        Window low = new Window(new FluvialReader(f.header, f.source(), wv), 350, 460, 101, 40, (x, z) -> 50.0);
        long floors = 0;
        long floorBad = 0;
        long beyondCap = 0;
        double worstF = 0.0;
        for (int z = 460; z <= 497; z++) {
            for (int x = 352; x <= 448; x++) {
                int q = low.at(x, z);
                if (!low.dry(q) || low.near(q, 1) > Double.NEGATIVE_INFINITY) continue;
                int nearQ = -1;
                double nearE = Double.POSITIVE_INFINITY;
                double nearW = 0.0;
                double uncappedE = Double.POSITIVE_INFINITY;
                boolean uncappedBeyond = false;
                for (int s = 0; s + 1 < wv.x.length; s++) {
                    double ex = wv.x[s + 1] - wv.x[s];
                    double ez = wv.z[s + 1] - wv.z[s];
                    double tt = Math.max(0.0, Math.min(1.0, ((x - wv.x[s]) * ex + (z - wv.z[s]) * ez) / (ex * ex + ez * ez)));
                    double w = wv.width[s] + tt * (wv.width[s + 1] - wv.width[s]);
                    double hw = Math.max(0.5 * w, rp.minHalfWidth);
                    double d = Math.sqrt((wv.x[s] + tt * ex - x) * (wv.x[s] + tt * ex - x) + (wv.z[s] + tt * ez - z) * (wv.z[s] + tt * ez - z));
                    if (d < hw) continue;
                    double zone = Math.max(rp.bankBlendWidths * w, rp.minBankBlocks);
                    if (d - hw < uncappedE) {
                        uncappedE = d - hw;
                        uncappedBeyond = d - hw >= rp.sideReach + zone;
                    }
                    if (d - hw < nearE && d - hw < rp.sideReach + zone) {
                        nearE = d - hw;
                        nearQ = s;
                        nearW = w;
                    }
                }
                double want = 50.0;
                if (nearQ >= 0 && Math.max(0.0, nearE - rp.sideBenchWidths * Math.max(0.0, nearW - rp.sideBenchFrom)) < rp.sideReach) {
                    double zone = Math.max(rp.bankBlendWidths * nearW, rp.minBankBlocks);
                    want = Math.max(want, nearE < zone ? 100.0 + rp.freeboard * (1.0 - nearE / zone) : 100.0 - rp.leveeSlope * (nearE - zone));
                }
                if (uncappedBeyond && nearQ >= 0) beyondCap++;
                floors++;
                double err = Math.abs(low.h[q] - want);
                if (err > 1e-9) floorBad++;
                worstF = Math.max(worstF, err);
            }
        }
        report("revision 5a, side: a stream's bank floor comes from its nearest segment among those within their own cap (sideReach + the bank "
            + "zone), also where a segment of its narrow part lies nearer beside a widening", floors > 2500 && floorBad == 0 && beyondCap > 50,
            floorBad + " of " + floors + " blocks off, worst " + worstF + "; " + beyondCap + " blocks whose nearest segment lies beyond its cap");
        // (4) the lower bound of the reference level.
        Drawn fall = new Drawn().at(99.5, 500, 600, 10).to(147.5, 500, 600, 10, 4).to(150, 500, 600, 10, 4).to(194, 500, 600, 10, 4)
            .to(195.5, 500, 600, 10, 4).to(196.5, 500, 580, 10, 4).to(296.5, 500, 580, 10, 4).to(299.5, 500, 580, 10, 4);
        BlockSample s = new BlockSample();
        new FluvialReader(f.header, f.source(), drawnVectors(f, fall)).sample(150, 472, 635.48, s);
        double ref = (600.0 * 96.0 + 0.5 * 590.0 - 600.0 * 4.5) / 92.0;
        double top = ref + rp.freeboard;
        double reach = Math.min(rp.sideReach + Math.max(rp.bankBlendWidths * 10.0, rp.minBankBlocks), Math.max(rp.sideReach, (635.48 - top) / rp.sideClimb));
        double cut = (635.48 - (top + profileRise(rp, 23.0))) * (1.0 - 23.0 / reach);
        report("revision 5a, side: beyond sideReach a block whose ground stands just more than sideClimb x far above the bank top is lowered by "
            + "the exact share where the stream falls at the far end of its level window", cut > 0.001 && Math.abs(s.sideCut - cut) < 1e-9,
            "sideCut " + s.sideCut + ", want " + cut);
    }

    /**
     * Curvature of the stored lines at the scale of their width: every stream resampled each block of arc; at each sample the
     * radius of the circle through the points half a width (at least 1.5 blocks) of arc before and after. Returns samples,
     * samples with radius under 1.5 widths, under 2 widths, and the largest width / radius.
     */
    static final StringBuilder curvatureWhere = new StringBuilder();

    static double[] curvature(ChannelVectors v) {
        double[] out = new double[4];
        for (int s = 0; s < v.streamCount; s++) {
            int a = v.start[s];
            int b = v.start[s + 1];
            if (b - a < 2) continue;
            double[] arc = new double[b - a];
            for (int q = a + 1; q < b; q++) arc[q - a] = arc[q - a - 1] + Math.hypot(v.x[q] - v.x[q - 1], v.z[q] - v.z[q - 1]);
            double total = arc[b - a - 1];
            for (double t = 0.0; t <= total; t += 1.0) {
                double w = along(v.width, v, a, arc, t);
                double h = Math.max(1.5, 0.5 * w);
                if (t - h < 0.0 || t + h > total) continue;
                double x0 = along(v.x, v, a, arc, t - h);
                double z0 = along(v.z, v, a, arc, t - h);
                double x1 = along(v.x, v, a, arc, t);
                double z1 = along(v.z, v, a, arc, t);
                double x2 = along(v.x, v, a, arc, t + h);
                double z2 = along(v.z, v, a, arc, t + h);
                double ax = x1 - x0;
                double az = z1 - z0;
                double bx = x2 - x1;
                double bz = z2 - z1;
                double d = Math.hypot(ax, az) * Math.hypot(bx, bz) * Math.hypot(x2 - x0, z2 - z0);
                double kappa = d > 0.0 ? Math.abs(2.0 * (ax * bz - az * bx) / d) : 0.0;
                out[0]++;
                if (kappa * 1.5 * w > 1.0) {
                    out[1]++;
                    if (curvatureWhere.length() < 600) curvatureWhere.append(String.format(java.util.Locale.ROOT, " stream %d at %.0f,%.0f arc %.0f of %.0f width %.2f w/R %.2f;",
                        s, x1, z1, t, total, w, kappa * w));
                }
                if (kappa * 2.0 * w > 1.0) out[2]++;
                out[3] = Math.max(out[3], kappa * w);
            }
        }
        return out;
    }

    /** Value of a float vertex row of stream starting at a, at arc length t (arc relative to the stream). */
    static double along(float[] row, ChannelVectors v, int a, double[] arc, double t) {
        int lo = 0;
        int hi = arc.length - 1;
        while (lo < hi) {
            int mid = (lo + hi + 1) >>> 1;
            if (arc[mid] <= t) lo = mid;
            else hi = mid - 1;
        }
        if (lo >= arc.length - 1) return row[a + arc.length - 1];
        double f = arc[lo + 1] > arc[lo] ? (t - arc[lo]) / (arc[lo + 1] - arc[lo]) : 0.0;
        return row[a + lo] + f * (row[a + lo + 1] - row[a + lo]);
    }

    /** Slack of the room line beyond ROOM_TOLERANCE, blocks. */
    static final double ROOM_SLACK = 1.0;

    static boolean wetAt(FluvialReader r, SyntheticIsland island, int x, int z, BlockSample s) {
        r.sample(x, z, height(island, x, z), s);
        return s.landform == BlockSample.CHANNEL || s.landform == BlockSample.LAKE || s.landform == BlockSample.SEA;
    }

    static double distanceTo(ChannelNetwork.Stream o, double x, double z) {
        double best = Double.POSITIVE_INFINITY;
        for (int q = 0; q + 1 < o.x.length; q++) {
            double ex = o.x[q + 1] - o.x[q];
            double ez = o.z[q + 1] - o.z[q];
            double l2 = ex * ex + ez * ez;
            double t = l2 > 0 ? Math.max(0, Math.min(1, ((x - o.x[q]) * ex + (z - o.z[q]) * ez) / l2)) : 0;
            best = Math.min(best, Math.hypot(o.x[q] + t * ex - x, o.z[q] + t * ez - z));
        }
        return best;
    }

    /**
     * Live lakes, lake outlets whose link to their receiver is steeper than the node's slope limit, and lakes with an active
     * non-lake neighbour more than 0.05 below their level (standing above their rim).
     */
    static int[] outletStats(HydrologySolver.Detailed d) {
        ErosionState st = d.state;
        FlowRouting fr = d.solve.routing;
        ErosionParameters.Builder pb = ErosionParameters.builder();
        for (String[] q : EROSION) pb.set(q[0], q[1]);
        ErosionParameters p = pb.build();
        int live = 0;
        int above = 0;
        int perched = 0;
        boolean[] high = new boolean[st.lakeCount];
        for (int i = 0; i < st.lattice.size; i++) {
            int id = st.lakeId.get(i);
            if (id < 0 || (st.flags[i] & NodeFlags.LAKE) == 0) continue;
            for (int k = 0; k < 8; k++) {
                int j = i + st.lattice.offset[k];
                if (st.lakeId.get(j) != id && st.active(j) && st.z[j] < st.lakeLevel[id] - 0.05f) high[id] = true;
            }
        }
        for (int id = 0; id < st.lakeCount; id++) {
            if (Float.isNaN(st.lakeLevel[id])) continue;
            live++;
            if (high[id]) perched++;
            int o = st.lakeOutlet[id];
            if (o < 0 || !st.active(o) || fr.receiver[o] < 0) continue;
            int r = fr.receiver[o];
            double dd = st.lattice.distance[fr.direction[o]];
            if ((st.z[o] - st.z[r]) / dd > st.slopeLimit(o, r, dd, p) + 1e-3) above++;
        }
        return new int[] { live, above, perched };
    }

    static void lakeOutlets(HydrologySolver.Detailed d, String name) {
        int[] s = outletStats(d);
        report(name + ": lake outlets within their slope limit, no lake above its rim", s[0] > 0 && s[1] == 0 && s[2] == 0,
            s[0] + " lakes, " + s[1] + " outlets above the limit, " + s[2] + " above their rim");
    }

    /** Outlet fixture: 64 x 48 nodes at 12 blocks; sea, a ramp up to a plateau at 200, a cliff-walled bowl 100 deep on it. */
    static final int OW = 64;
    static final int OH = 48;

    static float outletHeight(int i, int j) {
        if (i < 3) return 40f;
        double r2 = (i - 36) * (i - 36) + (j - 24) * (j - 24);
        if (r2 < 81.0) return (float) (100.0 + 70.0 * r2 / 81.0);
        double s = i < 26 ? 64.0 + 136.0 * (i - 3) / 23.0 : 200.0 + 0.5 * (i - 26);
        return (float) (s + 0.5 * Math.abs(j - 24));
    }

    static HydrologySolver.Detailed outletSolve(String rounds, int threads) {
        return HydrologySolver.solveDetailed(outletInput(rounds, threads));
    }

    static HydrologyInput outletInput(String rounds, int threads) {
        int n = OW * OH;
        float[] z0 = new float[n];
        float[] k = new float[n];
        float[] rain = new float[n];
        byte[] kind = new byte[n];
        byte[] owned = new byte[n];
        for (int j = 0; j < OH; j++) {
            for (int i = 0; i < OW; i++) {
                int q = j * OW + i;
                z0[q] = outletHeight(i, j);
                k[q] = 3f;
                rain[q] = 2f;
                kind[q] = i < 3 ? HydrologyInput.OCEAN : HydrologyInput.LAND;
                owned[q] = 1;
            }
        }
        ErosionParameters.Builder b = ErosionParameters.builder();
        for (String[] p : EROSION) b.set(p[0], p[1]);
        b.set("steps", "1").set("lakeSettleRounds", rounds).set("threads", String.valueOf(threads));
        ChannelNetwork.Parameters np = new ChannelNetwork.Parameters();
        for (String[] p : NETWORK) np.set(p[0], p[1]);
        ReadParameters rp = new ReadParameters();
        for (String[] p : READ) rp.set(p[0], p[1]);
        return new HydrologyInput(0.0, 0.0, 12.0, OW, OH, SEA, z0, kind, owned, k, rain, b.build(), np, rp, null, null);
    }

    /**
     * Revision 3: one erosion step cuts the tarn's outlet channel to the sea and its rim collapses; the step's lake update (the
     * last) drains the tarn to its inner lip and leaves that lip as the outlet at its bed, far above the cut rim. Without
     * settling the outlet link stays beyond its slope limit; with it the exposed nodes collapse and the lake follows, ring by
     * ring, until the outlet is graded and the lake stands on its rim.
     */
    static void outletSettling() {
        HydrologySolver.Detailed off = outletSolve("0", 1);
        HydrologySolver.Detailed on = outletSolve("32", 1);
        HydrologySolver.Detailed on4 = outletSolve("32", 4);
        int[] a = outletStats(off);
        int[] b = outletStats(on);
        report("outlet fixture without settling: the last lake update leaves an outlet beyond its slope limit", a[0] > 0 && a[1] > 0,
            a[0] + " lakes, " + a[1] + " outlets above the limit");
        report("outlet settling: outlets within their slope limit, no lake above its rim, lake kept, pits 0", b[0] > 0 && b[1] == 0
            && b[2] == 0 && on.solve.settleRounds >= 2 && on.solve.pits.localPits == 0 && on.solve.pits.floodRaised == 0,
            b[0] + " lakes, " + b[1] + " above the limit, " + b[2] + " above their rim, " + on.solve.settleRounds + " rounds, "
                + on.solve.settleLowered + " nodes lowered, " + on.solve.settleLakeUpdates + " re-floods");
        report("outlet fixture hash 1 thread = pinned", legacyHash(on.result.stored).equals(PINNED_OUTLET), on.result.contentHash);
        report("outlet fixture: 4 threads = 1 thread", on4.result.contentHash.equals(on.result.contentHash), on4.result.contentHash);
        // The round cap stops the settling silently; with a cap of 2 (the fixture needs 4) it must stop after exactly 2 rounds.
        HydrologySolver.Detailed cap2 = outletSolve("2", 1);
        report("outlet settling: the round cap holds (lakeSettleRounds 2: 2 rounds, pinned hash)", cap2.solve.settleRounds == 2
            && legacyHash(cap2.result.stored).equals(PINNED_OUTLET_CAP2), cap2.solve.settleRounds + " rounds, " + cap2.result.contentHash);
    }

    /** Revision 3: the new parameters' defaults (the mod takes them from the builder and from new ReadParameters()). */
    static void newDefaults() {
        ReadParameters rp = new ReadParameters();
        ErosionParameters ep = ErosionParameters.builder().build();
        report("defaults: landAboveSea 0.5, floorHollowDepth 0.5, lakeSettleRounds 32", rp.landAboveSea == 0.5 && rp.floorHollowDepth == 0.5
            && ep.lakeSettleRounds == 32, rp.landAboveSea + ", " + rp.floorHollowDepth + ", " + ep.lakeSettleRounds);
        boolean rejected = false;
        try {
            ErosionParameters.builder().set("lakeSettleRounds", "-1").build();
        } catch (IllegalArgumentException e) {
            rejected = true;
        }
        report("lakeSettleRounds below 0 is rejected", rejected, "");
    }

    /** solve(in) leaves the statistics out (stage timings only) and stores the same result. */
    static void statisticsOnRequest(SyntheticIsland island) {
        HydrologyResult r = HydrologySolver.solve(input(island, 1, false, null, null));
        boolean skipped = "not requested".equals(r.statistics.get("statistics")) && !r.statistics.containsKey("1_pits")
            && !r.statistics.containsKey("11_outside") && r.statistics.get("8_timing") instanceof Map;
        report("statistics: solve(in) computes none, same content hash", skipped && legacyHash(r.stored).equals(PINNED_ISLAND),
            String.valueOf(r.statistics.keySet()));
    }

    /**
     * Revision 3: solve(in) skips the pit check (no pitCheck stage) and stores what solveDetailed stores, on the island, the
     * cut landmass and the outlet fixture; solveDetailed and solve(in, true) still run it.
     */
    static void pitCheckSkipped(SyntheticIsland island, SyntheticIsland edge, HydrologySolver.Detailed islandDetailed,
                                HydrologySolver.Detailed cutDetailed) {
        HydrologyInput[] ins = { input(island, 1, false, null, null), input(edge, 1, false, null, null) };
        String[] detailed = { islandDetailed.result.contentHash, cutDetailed.result.contentHash };
        int same = 0;
        int skipped = 0;
        for (int k = 0; k < ins.length; k++) {
            HydrologyResult r = HydrologySolver.solve(ins[k]);
            if (r.contentHash.equals(detailed[k])) same++;
            if (!stages(r).containsKey("pitCheck")) skipped++;
        }
        HydrologySolver.Detailed outlet = outletSolve("32", 1);
        HydrologyResult game = HydrologySolver.solve(outletInput("32", 1));
        if (game.contentHash.equals(outlet.result.contentHash)) same++;
        if (!stages(game).containsKey("pitCheck")) skipped++;
        boolean kept = stages(islandDetailed.result).containsKey("pitCheck") && islandDetailed.solve.pits != null
            && stages(HydrologySolver.solve(ins[0], true)).containsKey("pitCheck");
        report("pit check: skipped in solve(in) with the same content hash (island, cut, outlet), kept in solveDetailed",
            same == 3 && skipped == 3 && kept, same + " same hash, " + skipped + " skipped, kept " + kept);
    }

    @SuppressWarnings("unchecked")
    static Map<String, Object> stages(HydrologyResult r) {
        return (Map<String, Object>) ((Map<String, Object>) r.statistics.get("8_timing")).get("stagesSeconds");
    }

    /** Check 1 stays honest: the pit check reports a planted single-node pit and a planted two-node flat. */
    static void plantedPits() {
        int w = 9;
        int h = 7;
        Lattice lat = new Lattice(w, h, 12.0);
        float[] z0 = new float[w * h];
        byte[] land = new byte[w * h];
        float[] one = new float[w * h];
        java.util.Arrays.fill(one, 1f);
        for (int j = 0; j < h; j++) {
            for (int i = 0; i < w; i++) {
                z0[j * w + i] = 70f + 2f * i;
                land[j * w + i] = 1;
            }
        }
        ErosionState st = new ErosionState(lat, z0, land, one, one, 63.0);
        st.z[3 * w + 2] = 60f;
        st.z[3 * w + 5] = 65f;
        st.z[3 * w + 6] = 65f;
        PitCheck.Report r = PitCheck.check(st);
        report("check 1 honest: planted pit and flat found (3 local pits, 3 flood-raised)", r.localPits == 3 && r.floodRaised == 3,
            r.localPits + " local, " + r.floodRaised + " flood-raised, max " + r.maxFloodRaise);
    }

    /** Mapping 2: 1.0 = MEDIUM, 0.5 = CONSERVATIVE, lakes 1.0 = FEW and 2.0 = MANY exactly; values outside are rejected. */
    static void publicSettings() {
        Map<String, Object> d = PublicSettings.apply(ErosionParameters.builder(), 1.0, 1.0, 1.0).build().asMap();
        Map<String, Object> c = PublicSettings.apply(ErosionParameters.builder(), 0.5, 1.0, 2.0).build().asMap();
        boolean ok = PublicSettings.LEGACY_MAPPING_VERSION == 2 && PublicSettings.MAPPING_VERSION == 3
            && num(d, "strength") == 3.0 && num(d, "maxIncision") == 96.0 && num(d, "channelHeadArea") == 30000.0
            && num(d, "floodplainWidthFactor") == 6.0 && num(d, "lakeMinDepth") == 8.0 && num(d, "lakeMinArea") == 9216.0
            && num(d, "lakeDrainMax") == 6.0 && num(d, "breachMaxDepth") == 24.0 && num(d, "shallowLakeAreaFactor") == 4.0
            && num(c, "strength") == 1.5 && num(c, "maxIncision") == 48.0 && num(c, "lakeMinDepth") == 4.0
            && num(c, "lakeMinArea") == 2304.0 && num(c, "lakeDrainMax") == 2.0 && num(c, "breachMaxDepth") == 12.0
            && num(c, "shallowLakeAreaFactor") == 2.0;
        ChannelNetwork.Parameters np = new ChannelNetwork.Parameters();
        for (String[] p : NETWORK) np.set(p[0], p[1]);
        boolean room = PublicSettings.apply(np, 1.0).floodplainWidthFactor == 3.5;
        int rejected = 0;
        double[][] bad = { { 1.01, 1, 1 }, { 0.49, 1, 1 }, { 1, 0.6, 1 }, { 1, 1.6, 1 }, { 1, 1, Math.nextDown(0.25) }, { 1, 1, 2.1 }, { Double.NaN, 1, 1 } };
        for (double[] v : bad) {
            try {
                PublicSettings.apply(ErosionParameters.builder(), v[0], v[1], v[2]);
            } catch (IllegalArgumentException e) {
                rejected++;
            }
        }
        report("public settings mappings: legacy 2 and production 3, measured levels exact, network room 3.5, out of range rejected",
            ok && room && rejected == bad.length, rejected + " of " + bad.length + " rejected");
        Map<String, Object> low = PublicSettings.apply(ErosionParameters.builder(), 1.0, 1.0, 0.25).build().asMap();
        Map<String, Object> half = PublicSettings.apply(ErosionParameters.builder(), 1.0, 1.0, 0.5).build().asMap();
        boolean lower = PublicSettings.LAKE_AMOUNT_MIN == 0.25 && PublicSettings.LAKE_AMOUNT_DEFAULT == 1.0
            && num(low, "lakeMinDepth") == 13.454342644059434 && num(low, "lakeMinArea") == 26066.784381660887
            && num(low, "lakeDrainMax") == 13.677042341728665 && num(low, "breachMaxDepth") == 40.3630279321783
            && num(low, "shallowLakeAreaFactor") == 6.727171322029717
            && Math.abs(num(half, "lakeMinDepth") - 11.31370849898476) < 1.0e-12
            && Math.abs(num(half, "lakeMinArea") - 18432.0) < 1.0e-9
            && Math.abs(num(half, "lakeDrainMax") - 10.392304845413264) < 1.0e-12
            && Math.abs(num(half, "breachMaxDepth") - 33.94112549695428) < 1.0e-12
            && Math.abs(num(half, "shallowLakeAreaFactor") - 5.65685424949238) < 1.0e-12;
        report("restricted lake profile and interior 0.5 map to the tie-study parameters", lower, "0.25 and 0.5");
    }

    /**
     * Core 4.1 (OWNED_DIVIDE): owned land drains east onto an unowned strip that lies partly below sea level. Every
     * UNOWNED_LAND node is a fixed base at its own height (not raised to sea level, no receiver, no wall) and is stored
     * OUTSIDE and not OWNED; the J line's tests leave both open.
     */
    static void unownedLand() {
        int w = 40;
        int h = 24;
        int n = w * h;
        float[] base = new float[n];
        byte[] kind = new byte[n];
        byte[] owned = new byte[n];
        float[] rock = new float[n];
        float[] rain = new float[n];
        java.util.Arrays.fill(rock, 1f);
        java.util.Arrays.fill(rain, 2f);
        int unowned = 0;
        for (int z = 0; z < h; z++) {
            for (int x = 0; x < w; x++) {
                int i = z * w + x;
                base[i] = 40f;
                if (x < 2 || z < 2 || x >= w - 2 || z >= h - 2 || x >= 24) continue;
                if (x < 20) {
                    kind[i] = HydrologyInput.LAND;
                    owned[i] = 1;
                    base[i] = 64f + 3f * (20 - x) + 2f * Math.abs(z - h / 2);
                } else {
                    kind[i] = HydrologyInput.UNOWNED_LAND;
                    base[i] = z < h / 2 ? 60f + 0.5f * (x - 20) : 64f + 0.5f * (24 - x);
                    unowned++;
                }
            }
        }
        String[] hashes = new String[2];
        int[] threads = { 1, 4 };
        HydrologySolver.Detailed d = null;
        for (int t = 0; t < 2; t++) {
            ErosionParameters p = ErosionParameters.builder().set("steps", "2").set("strength", "2").set("dither", "0")
                .set("breachMaxDepth", "0").set("diffusion", "0").set("lakeSettleRounds", "0").set("streamPowerThreshold", "0")
                .set("channelHeadArea", "0").set("areaFloodplain", "1.0e12").set("threads", String.valueOf(threads[t])).build();
            ChannelNetwork.Parameters np = new ChannelNetwork.Parameters();
            np.areaChannel = SPACING * SPACING;
            HydrologyInput in = new HydrologyInput(0.0, 0.0, SPACING, w, h, SEA, base, kind, owned, rock, rain, p, np,
                new ReadParameters(), null, null, HydrologyInput.BoundaryMode.OWNED_DIVIDE);
            HydrologySolver.Detailed r = HydrologySolver.solveDetailed(in);
            hashes[t] = r.result.contentHash;
            if (t == 0) d = r;
        }
        int notBase = 0;
        int belowSea = 0;
        int storedWrong = 0;
        for (int i = 0; i < n; i++) {
            if (kind[i] != HydrologyInput.UNOWNED_LAND) continue;
            if (base[i] < SEA) belowSea++;
            if (d.state.active(i) || d.state.wall(i) || d.state.z[i] != base[i] || d.solve.routing.receiver[i] != -1) notBase++;
            int x = i % w;
            int z = i / w;
            StoredForm.Tile tile = d.result.stored.source().tile(x / StoredForm.TILE, z / StoredForm.TILE);
            int e = (z % StoredForm.TILE + StoredForm.APRON_LO) * StoredForm.EDGE + x % StoredForm.TILE + StoredForm.APRON_LO;
            int f = tile == null ? -1 : tile.flags[e] & 0xff;
            if (f < 0 || (f & StoredForm.OUTSIDE) == 0 || (f & StoredForm.OWNED) != 0) storedWrong++;
        }
        int draining = d.partition.activeOwnedLandDrainingToUnownedNodes();
        report("core 4.1 unowned land: fixed base at its own height (also below sea), stored OUTSIDE not OWNED, 4 threads = 1",
            notBase == 0 && storedWrong == 0 && belowSea > 0 && draining > 0 && hashes[0].equals(hashes[1]),
            unowned + " unowned (" + belowSea + " below sea): " + notBase + " not base, " + storedWrong + " stored wrong; "
                + draining + " owned nodes drain to them");
    }

    static void outsideNotOwned(HydrologySolver.Detailed d) {
        StoredForm sf = d.result.stored;
        int ownedOutside = 0;
        for (StoredForm.Tile t : sf.tiles) {
            if (t == null) continue;
            for (int e = 0; e < t.flags.length; e++) {
                int f = t.flags[e];
                if ((f & StoredForm.OUTSIDE) != 0 && (f & StoredForm.OWNED) != 0) {
                    int a = e % StoredForm.EDGE;
                    int b = e / StoredForm.EDGE;
                    int i = t.tx * StoredForm.TILE - StoredForm.APRON_LO + a;
                    int j = t.tz * StoredForm.TILE - StoredForm.APRON_LO + b;
                    if (i >= 0 && j >= 0 && i < N && j < N && d.kinds[j * N + i] == HydrologyInput.OUTSIDE) ownedOutside++;
                }
            }
        }
        report("cut: OUTSIDE nodes are not owned", ownedOutside == 0, ownedOutside + " owned");
    }

    /** Straight 1- and 2-block streams at every whole-degree angle from 0 to 90 stay one 4-connected wetted line. */
    static void narrowChannels() {
        int n = 40;
        double s = 8.0;
        int broken = 0;
        String first = "";
        for (double width : new double[] { 1.0, 2.0 }) {
            for (int deg = 0; deg <= 90; deg++) {
                double ang = Math.toRadians(deg);
                double cx = 160.0;
                double cz = 160.0;
                double half = 100.0;
                double dx = StrictMath.cos(ang) * half;
                double dz = StrictMath.sin(ang) * half;
                float[] x = { (float) (cx - dx), (float) (cx + dx) };
                float[] z = { (float) (cz - dz), (float) (cz + dz) };
                ChannelVectors v = new ChannelVectors(new int[] { 0, 2 }, x, z, new float[] { 80f, 79f }, new float[] { 1.5f, 1.5f },
                    new float[] { (float) width, (float) width }, new int[] { 1 }, new int[] { -1 }, new byte[] { ChannelVectors.END_OCEAN },
                    new float[0], new int[0], 0.0, 0.0, 12, 12, index(12 * 12), new int[0]);
                // Every cell lists the single segment.
                int[] cellStart = new int[12 * 12 + 1];
                int[] cellSeg = new int[12 * 12];
                for (int c = 0; c < 12 * 12; c++) cellStart[c + 1] = c + 1;
                v = new ChannelVectors(v.start, v.x, v.z, v.water, v.depth, v.width, v.order, v.receiving, v.end, v.lakeLevel,
                    v.lakeNodes, 0.0, 0.0, 12, 12, cellStart, cellSeg);
                ReadParameters rp = new ReadParameters();
                for (String[] p : READ) rp.set(p[0], p[1]);
                StoredForm.Header h = new StoredForm.Header(0.0, 0.0, s, n, n, 63.0, rp);
                byte[] flags = new byte[StoredForm.EDGE * StoredForm.EDGE];
                java.util.Arrays.fill(flags, (byte) StoredForm.OWNED);
                StoredForm.Tile tile = new StoredForm.Tile(0, 0, new short[StoredForm.EDGE * StoredForm.EDGE], null, flags, null);
                FluvialReader r = new FluvialReader(h, (tx, tz) -> tx == 0 && tz == 0 ? tile : null, v);
                BlockSample b = new BlockSample();
                boolean[] wet = new boolean[320 * 320];
                for (int zz = 0; zz < 320; zz++) {
                    for (int xx = 0; xx < 320; xx++) {
                        r.sample(xx, zz, 90.0, b);
                        wet[zz * 320 + xx] = b.landform == BlockSample.CHANNEL;
                    }
                }
                int sx = (int) Math.round(x[0]);
                int sz = (int) Math.round(z[0]);
                int ex = (int) Math.round(x[1]);
                int ez = (int) Math.round(z[1]);
                if (!connected4(wet, 320, sx, sz, ex, ez)) {
                    broken++;
                    if (first.isEmpty()) first = "width " + width + " at " + deg + " degrees";
                }
            }
        }
        report("narrow channels: 1 and 2 block streams 4-connected at 0..90 degrees", broken == 0, broken + " broken " + first);
    }

    /** The footprint of a preview pixel sees narrow channels the pixel centre misses, and nothing far from water. */
    static void footprint(HydrologyResult r) {
        FluvialReader reader = r.reader();
        ChannelVectors v = r.stored.vectors;
        WaterFootprint f = new WaterFootprint();
        BlockSample s = new BlockSample();
        int seen = 0;
        int missedByCentre = 0;
        int tested = 0;
        for (int st = 0; st < v.streamCount; st++) {
            for (int q = v.start[st]; q < v.start[st + 1]; q += 50) {
                int px = (int) Math.floor(v.x[q] / 64.0) * 64;
                int pz = (int) Math.floor(v.z[q] / 64.0) * 64;
                reader.footprint(px, pz, px + 63, pz + 63, f);
                tested++;
                if (f.water != BlockSample.NONE) seen++;
                reader.sample(px + 32, pz + 32, 100.0, s);
                if (s.landform != BlockSample.CHANNEL && s.landform != BlockSample.LAKE && f.water != BlockSample.NONE) missedByCentre++;
            }
        }
        report("footprint: every 64-block pixel on a channel vertex reports water", seen == tested, seen + " of " + tested
            + ", " + missedByCentre + " missed by the pixel centre");
        int dry = 0;
        int wrong = 0;
        for (int z = 0; z < 6000; z += 97) {
            for (int x = 0; x < 6000; x += 97) {
                reader.footprint(x, z, x + 15, z + 15, f);
                if (f.water != BlockSample.NONE) continue;
                dry++;
                for (int zz = z; zz <= z + 15 && wrong == 0; zz++) {
                    for (int xx = x; xx <= x + 15; xx++) {
                        reader.sample(xx, zz, 100.0, s);
                        if (s.landform == BlockSample.CHANNEL || s.landform == BlockSample.LAKE) {
                            wrong++;
                            break;
                        }
                    }
                }
            }
        }
        report("footprint: no wetted block inside a square reported dry", wrong == 0, dry + " dry squares checked");
    }

    /** ChannelVectors.of rebuilds the same vectors (same hash contribution) and rejects inconsistent arrays. */
    static void vectorFactory(ChannelVectors v) {
        ChannelVectors w = ChannelVectors.of(v.start.clone(), v.x.clone(), v.z.clone(), v.water.clone(), v.depth.clone(), v.width.clone(),
            v.order.clone(), v.receiving.clone(), v.end.clone(), v.lakeLevel.clone(), v.lakeNodes.clone(), v.indexOriginX,
            v.indexOriginZ, v.cellsX, v.cellsZ, v.cellStart.clone(), v.cellSegment.clone());
        boolean same = java.util.Arrays.equals(v.x, w.x) && java.util.Arrays.equals(v.cellSegment, w.cellSegment);
        boolean rejected = false;
        try {
            ChannelVectors.of(v.start, v.x, v.z, v.water, v.depth, v.width, v.order, v.receiving, v.end, v.lakeLevel, v.lakeNodes,
                v.indexOriginX, v.indexOriginZ, v.cellsX + 1, v.cellsZ, v.cellStart, v.cellSegment);
        } catch (IllegalArgumentException e) {
            rejected = true;
        }
        report("ChannelVectors.of rebuilds from arrays and checks them", same && rejected, "");
    }

    static void terrainTable() {
        boolean ok = Drivers.TERRAIN_TYPES.length == 38 && Drivers.terrainTableMatches(Drivers.TERRAIN_TYPES.clone())
            && Drivers.erodibility(13) == Drivers.MOUNTAIN && "mountains_1".equals(Drivers.TERRAIN_TYPES[13])
            && Drivers.erodibility(12) == 1.0f && "hills".equals(Drivers.TERRAIN_TYPES[12]);
        String[] shifted = Drivers.TERRAIN_TYPES.clone();
        shifted[12] = "mountains_1";
        report("terrain table gate: matches itself, rejects a shifted table", ok && !Drivers.terrainTableMatches(shifted), "");
    }

    /** A cancel during conditioning stops the solve with CancellationException. */
    static void cancellation(SyntheticIsland island) {
        int[] calls = new int[1];
        SolveControl cancelInConditioning = new SolveControl() {
            boolean conditioning;

            @Override
            public boolean cancelled() {
                calls[0]++;
                return conditioning;
            }

            @Override
            public void progress(String stage, double fraction) {
                if (stage.equals("conditioning") && fraction == 0.0) conditioning = true;
            }
        };
        boolean stopped = false;
        try {
            solve(island, 1, false, cancelInConditioning, null);
        } catch (java.util.concurrent.CancellationException e) {
            stopped = true;
        }
        report("cancel: a cancel requested at the start of conditioning stops the solve", stopped, calls[0] + " checks");
    }

    /** Worker threads come from the caller's factory. */
    static void threadFactory(SyntheticIsland island) {
        java.util.concurrent.atomic.AtomicInteger made = new java.util.concurrent.atomic.AtomicInteger();
        java.util.concurrent.ThreadFactory f = r -> {
            Thread th = new Thread(r, "fixture-worker-" + made.incrementAndGet());
            th.setDaemon(true);
            th.setPriority(Thread.MIN_PRIORITY);
            return th;
        };
        HydrologySolver.Detailed d = solve(island, 4, false, null, f);
        report("threads: the solve uses the caller's thread factory, same result", made.get() >= 4
            && legacyHash(d.result.stored).equals(PINNED_ISLAND), made.get() + " threads made");
    }

    private static int[] index(int cells) {
        return new int[cells + 1];
    }

    private static boolean connected4(boolean[] wet, int w, int sx, int sz, int ex, int ez) {
        if (!wet[sz * w + sx] || !wet[ez * w + ex]) return false;
        boolean[] seen = new boolean[wet.length];
        int[] queue = new int[wet.length];
        int head = 0;
        int tail = 0;
        queue[tail++] = sz * w + sx;
        seen[sz * w + sx] = true;
        while (head < tail) {
            int c = queue[head++];
            if (c == ez * w + ex) return true;
            int x = c % w;
            int z = c / w;
            int[] nb = { x > 0 ? c - 1 : -1, x < w - 1 ? c + 1 : -1, z > 0 ? c - w : -1, z < w - 1 ? c + w : -1 };
            for (int j : nb) {
                if (j < 0 || seen[j] || !wet[j]) continue;
                seen[j] = true;
                queue[tail++] = j;
            }
        }
        return false;
    }
}
