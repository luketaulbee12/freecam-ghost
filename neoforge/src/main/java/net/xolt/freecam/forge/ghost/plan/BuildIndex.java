package net.xolt.freecam.forge.ghost.plan;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * The blueprint's blocks grouped by 16x16x16 section, each with a cached status, so the auto-builder never has
 * to walk the whole blueprint (the old way, several full passes per tick, froze the game on big builds).
 * <p>
 * Statuses are worked out by a {@link Classifier} (in game: the real world and Minecraft's rules; in tests: a
 * simulated world) and refreshed only where things can change: near the player every tick, plus a few sections
 * in rotation so changes made elsewhere are picked up. Counts and the lowest pending layer are kept per section,
 * so "how much is left" and "what's the lowest unfinished layer" are cheap.
 */
public final class BuildIndex {
    public static final byte UNKNOWN = 0, DONE = 1, PLACE = 2, WAIT = 3, DIG = 4, SKIP = 5;

    /** Status of entry {@code i} right now (UNKNOWN if its chunk isn't loaded). */
    public interface Classifier {
        byte classify(int i);
    }

    public final int n;
    public final int[] x, y, z, state;
    public final byte[] status;
    private final boolean[] skipped;
    public final List<String> palette;
    private final Map<Long, Section> sections = new HashMap<>();
    private final Section[] order;
    private int rotate;

    public static final class Section {
        public final long key;
        public final int sx, sy, sz;
        public int[] entries = new int[16];
        public int count;
        public int pending, place, dig, wait;
        public int minPendingY = Integer.MAX_VALUE;
        /** Lowest y with a PLACE entry, highest y with a DIG entry (MAX/MIN_VALUE if none). */
        public int minPlaceY = Integer.MAX_VALUE, maxDigY = Integer.MIN_VALUE;

        Section(long key, int sx, int sy, int sz) {
            this.key = key;
            this.sx = sx;
            this.sy = sy;
            this.sz = sz;
        }

        void add(int i) {
            if (count == entries.length) {
                entries = Arrays.copyOf(entries, count * 2);
            }
            entries[count++] = i;
        }
    }

    public static long key(int sx, int sy, int sz) {
        return ((long) (sx & 0x3FFFFF) << 42) | ((long) (sy & 0xFFFFF) << 22) | (sz & 0x3FFFFF);
    }

    /** Builds the index for a schematic placed with its origin at (ox, oy, oz). */
    public BuildIndex(Schematic s, int ox, int oy, int oz) {
        n = s.size;
        x = new int[n];
        y = new int[n];
        z = new int[n];
        state = Arrays.copyOf(s.state, n);
        status = new byte[n];
        skipped = new boolean[n];
        palette = s.palette;
        for (int i = 0; i < n; i++) {
            x[i] = s.x[i] + ox;
            y[i] = s.y[i] + oy;
            z[i] = s.z[i] + oz;
            int sx = x[i] >> 4, sy = y[i] >> 4, sz = z[i] >> 4;
            sections.computeIfAbsent(key(sx, sy, sz), k -> new Section(k, sx, sy, sz)).add(i);
        }
        order = sections.values().toArray(new Section[0]);
        // bottom-up, then by x/z: the order sections are refreshed in rotation
        Arrays.sort(order, (a, b) -> a.sy != b.sy ? Integer.compare(a.sy, b.sy)
                : a.sx != b.sx ? Integer.compare(a.sx, b.sx) : Integer.compare(a.sz, b.sz));
        for (Section sec : order) {
            sec.pending = sec.count; // unknown until classified: counts as left to do
        }
    }

    public Section[] sections() {
        return order;
    }

    public String stateOf(int i) {
        return palette.get(state[i]);
    }

    // ------------------------------------------------------------------ refreshing

    /** Re-classifies every entry in a section. */
    public void refresh(Section sec, Classifier c) {
        int pending = 0, place = 0, dig = 0, wait = 0, minY = Integer.MAX_VALUE;
        int minPlace = Integer.MAX_VALUE, maxDig = Integer.MIN_VALUE;
        for (int k = 0; k < sec.count; k++) {
            int i = sec.entries[k];
            byte st = skipped[i] ? SKIP : c.classify(i);
            status[i] = st;
            if (st == PLACE || st == WAIT || st == DIG || st == UNKNOWN) {
                pending++;
                if (st == PLACE) {
                    place++;
                    minPlace = Math.min(minPlace, y[i]);
                } else if (st == DIG) {
                    dig++;
                    maxDig = Math.max(maxDig, y[i]);
                } else if (st == WAIT) {
                    wait++;
                }
                if (st != UNKNOWN && y[i] < minY) {
                    minY = y[i];
                }
            }
        }
        sec.pending = pending;
        sec.place = place;
        sec.dig = dig;
        sec.wait = wait;
        sec.minPendingY = minY;
        sec.minPlaceY = minPlace;
        sec.maxDigY = maxDig;
    }

    /**
     * Re-classifies only the entries inside the box around (cx, cy, cz) with half-size r (a placed or broken
     * block only changes its neighbours' status), then updates the touched sections' counts from the cache.
     * This is what runs every tick and after every action; it costs a handful of checks, not whole sections.
     */
    public void refreshBox(int cx, int cy, int cz, int r, Classifier c) {
        for (int sx = (cx - r) >> 4; sx <= (cx + r) >> 4; sx++) {
            for (int sy = (cy - r) >> 4; sy <= (cy + r) >> 4; sy++) {
                for (int sz = (cz - r) >> 4; sz <= (cz + r) >> 4; sz++) {
                    Section sec = sections.get(key(sx, sy, sz));
                    if (sec == null) {
                        continue;
                    }
                    boolean changed = false;
                    for (int k = 0; k < sec.count; k++) {
                        int i = sec.entries[k];
                        if (Math.abs(x[i] - cx) <= r && Math.abs(y[i] - cy) <= r && Math.abs(z[i] - cz) <= r) {
                            byte st = skipped[i] ? SKIP : c.classify(i);
                            if (st != status[i]) {
                                status[i] = st;
                                changed = true;
                            }
                        }
                    }
                    if (changed) {
                        recount(sec);
                    }
                }
            }
        }
    }

    /** Section counts and layer bounds from the cached statuses (no classification). */
    private void recount(Section sec) {
        int pending = 0, place = 0, dig = 0, wait = 0, minY = Integer.MAX_VALUE;
        int minPlace = Integer.MAX_VALUE, maxDig = Integer.MIN_VALUE;
        for (int k = 0; k < sec.count; k++) {
            int i = sec.entries[k];
            byte st = status[i];
            if (st == PLACE || st == WAIT || st == DIG || st == UNKNOWN) {
                pending++;
                if (st == PLACE) {
                    place++;
                    minPlace = Math.min(minPlace, y[i]);
                } else if (st == DIG) {
                    dig++;
                    maxDig = Math.max(maxDig, y[i]);
                } else if (st == WAIT) {
                    wait++;
                }
                if (st != UNKNOWN) {
                    minY = Math.min(minY, y[i]);
                }
            }
        }
        sec.pending = pending;
        sec.place = place;
        sec.dig = dig;
        sec.wait = wait;
        sec.minPendingY = minY;
        sec.minPlaceY = minPlace;
        sec.maxDigY = maxDig;
    }

    /** Re-classifies every section touching the box around (cx, cy, cz) with half-size r. */
    public void refreshNear(int cx, int cy, int cz, int r, Classifier c) {
        for (int sx = (cx - r) >> 4; sx <= (cx + r) >> 4; sx++) {
            for (int sy = (cy - r) >> 4; sy <= (cy + r) >> 4; sy++) {
                for (int sz = (cz - r) >> 4; sz <= (cz + r) >> 4; sz++) {
                    Section sec = sections.get(key(sx, sy, sz));
                    if (sec != null) {
                        refresh(sec, c);
                    }
                }
            }
        }
    }

    private int rollCursor;

    /**
     * Re-checks the next {@code count} entries in rotation (whole blueprint, bottom-up section order), so changes
     * made away from the player are picked up at a fixed, small cost per tick.
     */
    public void refreshRolling(int count, Classifier c) {
        if (n == 0) {
            return;
        }
        java.util.Set<Section> touched = new java.util.HashSet<>();
        int secIdx = rollCursor >>> 12, k = rollCursor & 0xFFF;  // packed (section, entry) cursor
        for (int done = 0; done < count; ) {
            if (secIdx >= order.length) {
                secIdx = 0;
                k = 0;
            }
            Section sec = order[secIdx];
            if (k >= sec.count) {
                secIdx++;
                k = 0;
                continue;
            }
            int i = sec.entries[k++];
            byte st = skipped[i] ? SKIP : c.classify(i);
            if (st != status[i]) {
                status[i] = st;
                touched.add(sec);
            }
            done++;
        }
        rollCursor = (secIdx << 12) | (k & 0xFFF);
        for (Section sec : touched) {
            recount(sec);
        }
    }

    /** Refreshes the next {@code count} sections in rotation (bottom-up), for changes made elsewhere. */
    public void refreshSome(int count, Classifier c) {
        for (int k = 0; k < count && order.length > 0; k++) {
            refresh(order[rotate++ % order.length], c);
        }
    }

    /** Refreshes everything (start of a build, or after loading). */
    public void refreshAll(Classifier c) {
        for (Section sec : order) {
            refresh(sec, c);
        }
    }

    /** Give up on an entry (until {@link #unskip}): it stops counting as work. */
    public void skip(int i) {
        skipped[i] = true;
        status[i] = SKIP;
        recount(sections.get(key(x[i] >> 4, y[i] >> 4, z[i] >> 4)));
    }

    public void unskip(int i) {
        skipped[i] = false;
        status[i] = UNKNOWN;
        recount(sections.get(key(x[i] >> 4, y[i] >> 4, z[i] >> 4)));
    }

    // ------------------------------------------------------------------ queries

    public int pending() {
        int p = 0;
        for (Section sec : order) {
            p += sec.pending;
        }
        return p;
    }

    public int count(byte st) {
        int c = 0;
        for (int i = 0; i < n; i++) {
            if (status[i] == st) {
                c++;
            }
        }
        return c;
    }

    /** Lowest y with a block that can be placed right now (PLACE), or MAX_VALUE. One pass over sections. */
    public int lowestPlaceY() {
        int min = Integer.MAX_VALUE;
        for (Section sec : order) {
            min = Math.min(min, sec.minPlaceY);
        }
        return min;
    }

    /** Highest y with a block to dig, or MIN_VALUE. */
    public int highestDigY() {
        int max = Integer.MIN_VALUE;
        for (Section sec : order) {
            max = Math.max(max, sec.maxDigY);
        }
        return max;
    }

    /**
     * The entry with status {@code st} on layer {@code layer} nearest to (px, py, pz): only sections whose cached
     * min place / max dig layer equals {@code layer} are opened, nearest section first, and the search stops once
     * no closer section can hold a better one. Returns -1 if there is none.
     */
    public int nearestOnLayer(byte st, int layer, int px, int py, int pz) {
        List<Section> cand = new ArrayList<>();
        for (Section sec : order) {
            if ((st == PLACE && sec.minPlaceY == layer) || (st == DIG && sec.maxDigY == layer)) {
                cand.add(sec);
            }
        }
        cand.sort((a, b) -> Double.compare(secDist(a, px, py, pz), secDist(b, px, py, pz)));
        int best = -1;
        double bd = Double.MAX_VALUE;
        for (Section sec : cand) {
            if (secDist(sec, px, py, pz) > bd) {
                break;
            }
            for (int k = 0; k < sec.count; k++) {
                int i = sec.entries[k];
                if (status[i] == st && y[i] == layer) {
                    double d = Math.abs(x[i] - px) + Math.abs(y[i] - py) + Math.abs(z[i] - pz);
                    if (d < bd) {
                        bd = d;
                        best = i;
                    }
                }
            }
        }
        return best;
    }

    /** Lower bound of the Manhattan distance from a point to anything in the section. */
    private static double secDist(Section s, int px, int py, int pz) {
        int x0 = s.sx << 4, y0 = s.sy << 4, z0 = s.sz << 4;
        return Math.max(0, Math.max(x0 - px, px - x0 - 15)) + Math.max(0, Math.max(y0 - py, py - y0 - 15))
                + Math.max(0, Math.max(z0 - pz, pz - z0 - 15));
    }

    public interface EntryVisitor {
        void visit(int i);
    }

    /** Visits entries with one of the given statuses inside the box around (cx, cy, cz), half-size r. */
    public void forEachNear(int cx, int cy, int cz, int r, int statusMask, EntryVisitor v) {
        for (int sx = (cx - r) >> 4; sx <= (cx + r) >> 4; sx++) {
            for (int sy = (cy - r) >> 4; sy <= (cy + r) >> 4; sy++) {
                for (int sz = (cz - r) >> 4; sz <= (cz + r) >> 4; sz++) {
                    Section sec = sections.get(key(sx, sy, sz));
                    if (sec == null || sec.pending == 0) {
                        continue;
                    }
                    for (int k = 0; k < sec.count; k++) {
                        int i = sec.entries[k];
                        if ((statusMask & (1 << status[i])) != 0 && Math.abs(x[i] - cx) <= r && Math.abs(y[i] - cy) <= r
                                && Math.abs(z[i] - cz) <= r) {
                            v.visit(i);
                        }
                    }
                }
            }
        }
    }

    /** Visits entries with the given statuses in every section that has some, sections in bottom-up order. */
    public void forEachPending(int statusMask, EntryVisitor v) {
        for (Section sec : order) {
            if (sec.pending == 0) {
                continue;
            }
            for (int k = 0; k < sec.count; k++) {
                int i = sec.entries[k];
                if ((statusMask & (1 << status[i])) != 0) {
                    v.visit(i);
                }
            }
        }
    }

    public static int mask(byte... statuses) {
        int m = 0;
        for (byte s : statuses) {
            m |= 1 << s;
        }
        return m;
    }

    /** Sections that still have work, as a list (for planners that rank regions). */
    public List<Section> openSections() {
        List<Section> out = new ArrayList<>();
        for (Section sec : order) {
            if (sec.pending > 0) {
                out.add(sec);
            }
        }
        return out;
    }

    /** Materials still needed: block name -> count, for entries waiting to be placed. */
    public Map<String, Integer> materialsLeft() {
        Map<String, Integer> out = new HashMap<>();
        for (int i = 0; i < n; i++) {
            if (status[i] == PLACE || status[i] == WAIT || status[i] == UNKNOWN) {
                Traits t = Traits.of(stateOf(i));
                if (!t.upperHalf && !t.air && !t.fluid) {
                    out.merge(t.name, 1, Integer::sum);
                }
            }
        }
        return out;
    }
}
