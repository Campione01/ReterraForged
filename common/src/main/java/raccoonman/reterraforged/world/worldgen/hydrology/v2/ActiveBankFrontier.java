package raccoonman.reterraforged.world.worldgen.hydrology.v2;

import java.util.Arrays;

import static raccoonman.reterraforged.world.worldgen.hydrology.v2.Round6Contracts.NO_NODE;
import static raccoonman.reterraforged.world.worldgen.hydrology.v2.Round6Contracts.NO_Y;

/** Measures and audits the physical cardinal dry boundary of resolved active sections. */
final class ActiveBankFrontier {
    private ActiveBankFrontier() {}

    enum Contact { DRY, ACTIVE, LAKE, SEA, OTHER_WATER, MISSING }

    @FunctionalInterface
    interface RegisteredContact {
        boolean allowed(int active, int adjoiningWater);
    }

    /** Wet stations are assigned from the one already interned connected channel window. */
    record Geometry(BlockWindow window, int[] station, int[] solidTop, Contact[] contact, int sections) {
        Geometry {
            int n = window.size();
            if (station.length != n || solidTop.length != n || contact.length != n || sections < 0) {
                throw new IllegalArgumentException("Bank frontier shape");
            }
        }
    }

    static int[] banks(Geometry g, RegisteredContact registered) {
        int[] result = new int[g.sections];
        Arrays.fill(result, NO_Y);
        for (int at = 0; at < g.window.size(); at++) {
            int section = g.station[at];
            if (section == NO_NODE) continue;
            if (section < 0 || section >= g.sections || g.contact[at] != Contact.ACTIVE || g.solidTop[at] == NO_Y) {
                throw new IllegalArgumentException("Invalid active section member");
            }
            for (int side = 0; side < 4; side++) {
                int q = g.window.neighbor(at, side);
                if (q < 0 || g.contact[q] == Contact.MISSING || g.solidTop[q] == NO_Y) {
                    throw new IllegalStateException("Active bank is missing from the exact footprint");
                }
                if (g.contact[q] == Contact.ACTIVE && g.station[q] == NO_NODE) {
                    throw new IllegalStateException("Active water contact is missing its section");
                }
                if (g.contact[q] == Contact.DRY) {
                    result[section] = includeDryBank(result[section], g.solidTop[q]);
                } else if (g.contact[q] != Contact.ACTIVE
                        && ((g.contact[q] != Contact.LAKE && g.contact[q] != Contact.SEA) || !registered.allowed(at, q))) {
                    throw new IllegalStateException("Unregistered active water contact");
                }
            }
        }
        return result;
    }

    static void audit(Geometry resolved, ExactChannelProfile.Profile profile, RegisteredContact registered) {
        int[] banks = banks(resolved, registered);
        if (profile.size() != banks.length) throw new IllegalArgumentException("Profile section shape");
        for (int q = 0; q < resolved.window.size(); q++) {
            int section = resolved.station[q];
            if (section == NO_NODE) continue;
            int water = profile.waterY(section), bank = banks[section];
            if (!containsWater(resolved.solidTop[q], water, bank)) {
                throw new IllegalStateException("Placed active bed or cardinal bank breaches water cap");
            }
        }
    }

    static int includeDryBank(int bank, int solid) {
        if (solid == NO_Y) throw new IllegalArgumentException("Missing physical dry bank height");
        return bank == NO_Y ? solid : Math.min(bank, solid);
    }

    static boolean containsWater(int bed, int water, int bank) {
        return bed != NO_Y && water != NO_Y && bed < water && (bank == NO_Y || water < bank);
    }

    /** Signed transverse extents of the occupied blocks and their observed dry boundary. */
    static final class SectionSurvey {
        private int bank = NO_Y;
        private double left, right;

        void observe(double offset) {
            left = Math.max(left, offset);
            right = Math.max(right, -offset);
        }

        void dry(int solid, double offset) {
            bank = includeDryBank(bank, solid);
            observe(offset);
        }

        int bank() { return bank; }

        BlockFacts.Section section(int floor) {
            return new BlockFacts.Section(bank, floor, left, right);
        }
    }
}
