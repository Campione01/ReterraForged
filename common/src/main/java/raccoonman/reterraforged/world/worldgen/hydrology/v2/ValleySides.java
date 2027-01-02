package raccoonman.reterraforged.world.worldgen.hydrology.v2;

/** One dry section from the sealed edge of the water to the shoulder of the valley. */
final class ValleySides {
    private ValleySides() {}

    static void shape(FluvialReader r, ChannelWindow window, StoredForm.Tile tile, int x, int z,
                      double surface, BlockSample out) {
        int q = window.nearest;
        double edge = window.nearestEdge, width = window.nearestWidth;
        if (q < 0 || surface <= r.h.seaLevel || window.remaining <= 0
                || !SideField.water(r, q) || ChannelBanks.gorge(r.v, q)) return;

        SideField f = out.sides;
        if (f == null) out.sides = f = new SideField(SideSteps.rowSize(out));
        f.sample(r, x, z, r.rp.softWaters ? q : -1);
        if (f.allow <= 0) return;
        // At a fall the nearest chord can swap between a pinned lip and a
        // free bank. Where the common water profile spans the drop, use the
        // moving distance saved by locateBank, before the chord's allowance
        // for a returning wall. A steady grade still needs that allowance.
        double remaining = window.remaining;
        if (r.rp.softWaters && f.steep > 0 && width > 8) {
            double water = r.v.water[q] + window.nearestT * (r.v.water[q + 1] - r.v.water[q]);
            double drop = Planform.smooth((Math.abs(f.level - water) - 1) / 2);
            double move = drop * f.steep * Planform.smooth((width - 8) / 4) * (out.highEdge - edge);
            edge += move;
            remaining -= move;
        }
        // Follow the local plane at the water. Farther up the bank the common profile
        // spreads a plunge or a short, high spring across the neighbouring sections.
        double level = f.level;
        double plane = level;
        if (edge < 8) {
            plane = r.sectionLevel(q, window.nearestT);
            double slack = 1.75 + 0.7 * edge;
            double local = Math.clamp(level, plane - slack, plane + slack);
            level = local + Planform.smooth((edge - 1) / 7) * (level - local);
            // The first dry creek step rises from the actual water block. Even a
            // flat reach can average just below its integer level at the controls.
            if (r.rp.softWaters && width < 8 && edge == 0) level = Math.max(level, Math.floor(plane));
        }
        double relief = surface - level;
        double creek = Planform.smooth((8 - f.width) * 0.5);
        double tall = Planform.smooth((relief - 8) / 8);
        double energetic = 1 - (1 - f.rapid) * (1 - f.steep);
        double broad = Math.max(f.outlet, Planform.smooth((f.width - 12) / 8));
        double bank = broad * Planform.smooth((relief - 3) / 3);
        double active = 1 - (1 - energetic) * (1 - tall) * (1 - creek) * (1 - bank);
        if (active <= 0) return;
        // A nearer, narrower tributary does not end the wider valley. Both the closest
        // distance and the remaining run vary continuously across the handoff.
        double reach = edge + remaining;
        double protectedLand = r.rp.softWaters && unprotected(tile, out.rockRow) ? 0 : protection(tile, out);
        double strength = active * f.allow * (1 - protectedLand * Planform.smooth(edge / Math.max(12, relief)));
        if (strength <= 0) return;
        if (r.v.table != null && edge < 3 && surface <= plane + 3) {
            double row = RiverSection.row(r.v, r.arcAt, r.streamAt[q], q, window.nearestT);
            if (BankLobe.at(r, r.streamAt[q], q, row, width * 0.5,
                    RiverSection.right(r.v, q, x, z), x, z) > edge) return;
        }

        double rock = tile.rock == null ? 0 : RasterStencil.hardness(tile, out.rockRow, out.wu, out.wv);
        double hard = f.hard + (1 - f.hard) * rock;
        double strip = 2 + Planform.smooth((f.width - 10) / 16);
        strip += (CreekSides.REACH - strip) * creek;
        double crest = 1 + (1 - creek) * 2 * Math.max(0, f.face);
        double grade = 0.35 + 0.15 * f.face;
        if (creek > 0) grade += creek * (CreekSides.grade(x, z) - grade);
        double toe = level + crest + grade * strip;
        double d = edge - strip, run = reach - strip;
        double apron = f.apron;
        double target = level + crest + grade * edge;
        if (d > 0) {
            double slope = 1.2 + 0.2 * f.face + hard * (0.9 + 0.1 * f.face);
            double rise = rise(d, apron, slope);
            double plain = rise;
            // No ledge starts before the lowest possible start at drift zero.
            if (hard > 0 && d > apron && d >= Math.max(3, apron + 0.18 * (run - apron))) {
                double drift = ValueNoise.at(617, x / 42.0, z / 42.0);
                double shelf = ledge(out, d, run, toe, surface - toe, apron, slope, rise, drift);
                rise += hard * (shelf - rise);
                if (hard < 0.5) out.columnClass &= ~ColumnClass.LEDGE;
            }
            if (relief > 20 && edge > 10 && apron + strip > 10) {
                int seed = r.streamAt[q];
                if (r.rp.gradedFills && !RiverSection.right(r, q, x, z)) seed = ~seed;
                double cut = SideGullies.cut(seed, f.along, edge, apron + strip, rise, relief) * (1 - hard);
                if (cut > 0) {
                    rise -= cut;
                    out.columnClass |= ColumnClass.GULLY;
                }
            }
            if (d <= apron && rise <= 0.7 * d) {
                out.columnClass |= ColumnClass.of(ColumnClass.GRAIN_LEAVE, ColumnClass.PLACE_SCREE, 0, 0);
            }
            target = toe + rise;
            // Above the moving bank the rise can meet a descending hillside on the same
            // chord. Round that intersection in height, whatever the angle of the turn.
            if (r.rp.softWaters && edge > 16 && relief > 6 && plain - rise < 0.5 && protectedLand < 1) {
                double room = Planform.smooth((edge - 16) / 6) * Planform.smooth(remaining / 6)
                    * Planform.smooth((relief - 6) / 8) * Planform.smooth(1 - protectedLand)
                    * Planform.smooth(1 - 2 * (plain - rise));
                room *= terraceRoom(r, tile, out.rockRow, x, z);
                if (room > 0) {
                    double noise = ShoreCurve.noise(1891, x, z, 17);
                    double shift = room * Math.min(4, edge * 0.1) * noise * (1.5 - 0.5 * noise * noise);
                    target += rise(d + shift, apron, slope) - plain;
                    target = meeting(surface, target, room * Math.min(10, edge * 0.25));
                }
            }
        }
        // Ease only the last block into the hillside. Keep a full block of
        // rise over the preceding step even if its grade was steeper.
        // CreekSides.grade changes by at most 5/1024 per cardinal move.
        if (r.rp.softWaters && creek > 0 && edge > 1 && edge < CreekSides.REACH
                && relief > 2 && Math.abs(surface - target) < 1) {
            double spare = Math.max(0, grade - 1 - CreekSides.REACH * (5.0 / 1024));
            if (spare > 0 && protectedLand < 1) {
                double room = creek * Planform.smooth((edge - 1) / 4) * Planform.smooth((relief - 2) / 4)
                    * Planform.smooth((CreekSides.REACH - edge) / 4) * Planform.smooth(1 - protectedLand)
                    * terraceRoom(r, tile, out.rockRow, x, z);
                target -= room * spare * Planform.smooth(1 + target - surface);
            }
        }
        // The hillside has a grade of its own. Both the incision and its derivative
        // vanish at the rim so the section meets that grade.
        double cut = taper(surface - target, edge, reach);
        if (r.rp.looseBanks && hard < 0.5 && edge < 20 && width >= 8) {
            double hill = surface - strength * cut;
            double loose = LooseBank.target(r, q, window.nearestT, x, z, width, edge, plane, hill, strength);
            if (loose < hill) {
                cut = Math.max(surface - hill, taper(surface - loose, edge, reach));
                strength = 1;
            }
        }
        out.sideShare = Math.min(1, strength);
        out.sideWide = cut;
        if (r.rp.softWaters && f.outlet > 0 && edge < 24 && cut > 0) {
            double room = Planform.smooth(f.outlet) * terraceRoom(r, tile, out.rockRow, x, z);
            if (room > 0) OutletRapid.back(r, window, x, z, surface, room, out);
        }
        // The remaining reach includes the bank zone of every overlapping stream.
        // Do not lose the wider bank where a tributary becomes the nearer channel.
        if (edge > SideSteps.BANK && remaining < r.rp.sideReach) {
            out.shoulderDistance = (int) Math.ceil(edge);
        }
        out.rockHard = hard;
        out.shape |= ColumnComposer.VALLEY_SIDE;
        if (creek > 0.5 && edge <= CreekSides.REACH) out.shape |= ColumnComposer.CREEK_SIDE;
    }

    // The two tangents are untouched outside the blend. The most it takes is span / 4.
    static double meeting(double ground, double cut, double span) {
        double overlap = span - Math.abs(ground - cut);
        return overlap > 0 ? Math.min(ground, cut) - overlap * overlap / (4 * span) : Math.min(ground, cut);
    }

    // The composer reserves a complete four-by-four stencil for a terrace. Use the
    // extra node on each side of the apron to fade before that stencil is reached.
    static double terraceRoom(FluvialReader r, StoredForm.Tile tile, int first, int x, int z) {
        byte[] marks = tile.support2;
        if (marks == null) return 1;
        if ((marks[first] & StoredForm.TERRACE_MASK) != 0) return 0;
        double u = (x - r.h.originX) * r.invSpacing, v = (z - r.h.originZ) * r.invSpacing;
        double fx = u - Math.floor(u), fz = v - Math.floor(v), room = 4 * r.invSpacing;
        for (int dz = -1; dz <= 1; dz++) {
            double b = dz < 0 ? fz : dz > 0 ? 1 - fz : 0;
            if (b >= room) continue;
            for (int dx = -1; dx <= 1; dx++) {
                if ((marks[first + dz * StoredForm.EDGE + dx] & StoredForm.TERRACE_MASK) == 0) continue;
                double a = dx < 0 ? fx : dx > 0 ? 1 - fx : 0;
                room = Math.min(room, Math.max(a, b));
            }
        }
        return Planform.smooth(room * r.h.spacing / 4);
    }

    private static double taper(double depth, double edge, double reach) {
        if (depth <= 0) return 0;
        double u = edge / reach, left = 1 - u;
        // Shallow cuts can follow the entire profile. Ease out that allowance too
        // when returning to the original slope.
        double free = 0.45 * reach * left * left;
        if (depth <= free) return depth;
        return free + (depth - free) * left * left * (1 + u);
    }

    private static boolean unprotected(StoredForm.Tile tile, int first) {
        int marks = tile.support2 == null ? 0 : tile.support2[first];
        return (marks & (StoredForm.ENTRENCHED | StoredForm.TERRACE_MASK | StoredForm.CORRIDOR)) == 0
            && (RasterStencil.footprintFlags(tile.flags, first) & (StoredForm.LAKE | StoredForm.FILLED | StoredForm.FLOODPLAIN)) == 0;
    }

    private static double protection(StoredForm.Tile tile, BlockSample out) {
        double share = 0;
        for (int b = 0; b < 4; b++) {
            int row = out.rockRow + b * StoredForm.EDGE;
            for (int a = 0; a < 4; a++) {
                int i = row + a;
                int flags = tile.flags[i];
                int extra = tile.flags2 == null ? 0 : tile.flags2[i];
                double hold = (flags & (StoredForm.LAKE | StoredForm.FILLED)) != 0
                    || (extra & (StoredForm.ENTRENCHED | StoredForm.TERRACE_MASK | StoredForm.CORRIDOR)) != 0
                    ? 1 : (flags & StoredForm.FLOODPLAIN) != 0 ? 0.75 : 0;
                share += hold * out.wu[a] * out.wv[b];
            }
        }
        return Math.min(1, share);
    }

    // The wall can keep a shelf only when the upper slope can meet the shoulder again.
    static double ledge(BlockSample out, double d, double run, double toe, double relief,
                        double apron, double slope, double target) {
        return ledge(out, d, run, toe, relief, apron, slope, target, 0.5);
    }

    private static double ledge(BlockSample out, double d, double run, double toe, double relief,
                               double apron, double slope, double target, double drift) {
        double start = Math.max(3, apron + (0.18 + 0.2 * drift) * (run - apron));
        double span = Math.min(3 + 2 * drift, (run - apron) * 0.24);
        double end = start + span;
        if (span <= 1 || d < start) return target;
        // Resume the same grade above a bench, without catching up the lost rise in a short step.
        double bench = 0.6 * apron + slope * (start - apron);
        if (span >= 2 && d <= end && bench < relief && shoulder(end, run, relief) <= bench) {
            out.columnClass = ColumnClass.LEDGE;
        }
        double shelf = Math.min(target, bench + slope * Math.max(0, d - end));
        return target + Planform.smooth(span - 1) * (shelf - target);
    }

    /** Positive exposure is the outside of the turn. The long alternating reaches matter only near zero curvature. */
    static double exposure(double bank, double along, int seed, boolean right) {
        double bend = Math.clamp(bank * 4, -1, 1);
        double phase = along / (320 + (seed & 127)) + ((seed >>> 8) & 255) / 256.0;
        double straight = Math.clamp(12 * Math.abs(phase - Math.floor(phase) - 0.5) - 3, -1, 1);
        double share = Planform.smooth(Math.abs(bend));
        return bend * share + (right ? straight : -straight) * (1 - share);
    }

    static double apron(double width, double face, double along, int seed) {
        double phase = along / (54 + (seed & 15)) + ((seed >>> 16) & 255) / 256.0;
        double drift = Planform.smooth(Math.abs(2 * (phase - Math.floor(phase)) - 1));
        double mild = 8 + 10 * drift, steep = 6 * drift;
        return (mild + (steep - mild) * (0.5 + 0.5 * face)) * (width < 8 ? 0.5 : 1);
    }

    private static double rise(double d, double apron, double slope) {
        return d < apron ? d * (0.5 + 0.1 * d / apron) : 0.6 * apron + slope * (d - apron);
    }

    static double wall(double d, double run, double relief, double apron, double slope) {
        return Math.min(relief, Math.max(rise(d, apron, slope), shoulder(d, run, relief)));
    }

    // Return to the uncut ground without forcing the remaining rise into the last few blocks.
    private static double shoulder(double d, double run, double relief) {
        return relief - 2.7 * (run - d);
    }
}
