package net.xolt.freecam.forge.ghost.plan;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * A simulated survival builder over a simulated world, driven by the same {@link BuildIndex} and build-order
 * rules as the real auto-builder. It moves (teleports) to any spot it could stand on within reach of work,
 * pillars up on dirt when nothing is in reach, lays dirt chains to floating blocks, and cleans its scaffolding
 * up at the end. Every placement is checked against survival rules; any violation or anything left unbuilt is
 * reported, so a build order that would deadlock or cheat shows up in the tests.
 */
final class SimBuilder {
    static final double REACH = 4.5, EYE = 1.62;
    static final String DIRT = "minecraft:dirt";

    final SimWorld w;
    final BuildIndex idx;
    final List<String> violations = new ArrayList<>();
    final Map<String, Integer> skippedWhy = new LinkedHashMap<>();
    final List<String> examples = new ArrayList<>();
    final Set<Long> scaffolds = new HashSet<>();
    int fx, fy, fz;            // bot feet
    long placed, dug, moves, pillars, chainBlocks, steps;
    private long lastProgress;
    private int sameTarget = -1, sameTargetTries;
    double travel;
    long indexNanos;

    SimBuilder(SimWorld w, BuildIndex idx, int fx, int fy, int fz) {
        this.w = w;
        this.idx = idx;
        this.fx = fx;
        this.fy = fy;
        this.fz = fz;
    }

    // ------------------------------------------------------------------ rules

    private Traits[] targetTraits;

    Traits target(int i) {
        if (targetTraits == null) {
            targetTraits = new Traits[idx.palette.size()];
            for (int k = 0; k < targetTraits.length; k++) {
                targetTraits[k] = Traits.of(idx.palette.get(k));
            }
        }
        return targetTraits[idx.state[i]];
    }

    boolean hasSupport(int x, int y, int z) {
        for (int[] d : SimWorld.DIRS6) {
            if (w.traits(x + d[0], y + d[1], z + d[2]).support()) {
                return true;
            }
        }
        return false;
    }

    boolean needsMet(Traits t, int x, int y, int z) {
        if (t.needs != null) {
            Traits n = w.traits(x + t.needs[0], y + t.needs[1], z + t.needs[2]);
            if (!n.support() || !n.collides) {
                return false;
            }
        }
        if (t.gravity && !w.traits(x, y - 1, z).collides) {
            return false;
        }
        return true;
    }

    final BuildIndex.Classifier classifier = this::classify;

    private byte classify(int i) {
        Traits t = target(i);
        String real = w.get(idx.x[i], idx.y[i], idx.z[i]);
        Traits rt = Traits.of(real);
        if (t.air) {
            return rt.replaceable ? BuildIndex.DONE : BuildIndex.DIG;
        }
        if (real.equals(idx.stateOf(i)) || t.upperHalf) {
            return BuildIndex.DONE;
        }
        if (t.fluid) {
            return BuildIndex.DONE; // fluids are left to the player (buckets); not counted as work here
        }
        if (!rt.replaceable) {
            // Buried: solid ground already there and the cell will be enclosed on all sides when finished -
            // leave the terrain, don't dig it out to swap it for a block nobody will ever see.
            if (rt.fullCube && t.fullCube && buried(idx.x[i], idx.y[i], idx.z[i])) {
                return BuildIndex.DONE;
            }
            return BuildIndex.DIG;  // something else is in the way (terrain, scaffolding)
        }
        return hasSupport(idx.x[i], idx.y[i], idx.z[i]) && needsMet(t, idx.x[i], idx.y[i], idx.z[i])
                ? BuildIndex.PLACE : BuildIndex.WAIT;
    }

    /** Every neighbour is solid now or will be when the build is finished. */
    boolean buried(int x, int y, int z) {
        for (int[] d : SimWorld.DIRS6) {
            int nx = x + d[0], ny = y + d[1], nz = z + d[2];
            Integer b = w.buildAt(nx, ny, nz);
            boolean solid = b != null ? target(b).fullCube : w.traits(nx, ny, nz).fullCube;
            if (!solid) {
                return false;
            }
        }
        return true;
    }

    boolean standable(int x, int y, int z) {
        // Standing in a cell the build fills later is fine (work goes bottom-up; we move before that layer),
        // except cells on the layer being worked on right now.
        return w.traits(x, y - 1, z).collides && !w.traits(x, y, z).collides && !w.traits(x, y + 1, z).collides
                && !wantsNow(x, y, z) && !wantsNow(x, y + 1, z);
    }

    /** The build wants a solid block here and it's placeable now (standing there would block it). */
    private boolean wantsNow(int x, int y, int z) {
        Integer i = w.buildAt(x, y, z);
        return i != null && target(i).collides && idx.status[i] == BuildIndex.PLACE;
    }

    /** Would the build put a solid block here (so standing there blocks it)? */
    private boolean idxWants(int x, int y, int z) {
        Integer i = w.buildAt(x, y, z);
        return i != null && target(i).collides && !w.get(x, y, z).equals(idx.stateOf(i));
    }

    boolean inReach(int x, int y, int z) {
        double dx = x + 0.5 - (fx + 0.5), dy = y + 0.5 - (fy + EYE), dz = z + 0.5 - (fz + 0.5);
        return dx * dx + dy * dy + dz * dz <= REACH * REACH;
    }

    // ------------------------------------------------------------------ actions

    void place(int i) {
        int x = idx.x[i], y = idx.y[i], z = idx.z[i];
        Traits t = target(i);
        if (!inReach(x, y, z)) {
            violations.add("placed out of reach " + t + " at " + x + "," + y + "," + z);
        }
        if (!w.traits(x, y, z).replaceable) {
            violations.add("placed into a non-empty cell " + t + " at " + x + "," + y + "," + z);
        }
        if (!hasSupport(x, y, z)) {
            violations.add("placed without anything to click against " + t + " at " + x + "," + y + "," + z);
        }
        if (!needsMet(t, x, y, z)) {
            violations.add("placed before what it hangs on / stands on: " + t + " at " + x + "," + y + "," + z);
        }
        if ((x == fx && z == fz && (y == fy || y == fy + 1)) && t.collides) {
            violations.add("placed into the bot's own body " + t);
        }
        w.set(x, y, z, idx.stateOf(i));
        touched(x, y, z);
        if (t.name.endsWith("_door") || t.name.equals("tall_grass") || t.name.equals("large_fern")
                || t.name.equals("sunflower") || t.name.equals("lilac") || t.name.equals("rose_bush") || t.name.equals("peony")) {
            Integer up = w.buildAt(x, y + 1, z);
            if (up != null) {
                w.set(x, y + 1, z, idx.stateOf(up)); // the item places both halves
                touched(x, y + 1, z);
            }
        }
        placed++;
    }

    void dig(int x, int y, int z) {
        w.set(x, y, z, "minecraft:air");
        touched(x, y, z);
        dug++;
    }

    void moveTo(int x, int y, int z) {
        travel += Math.sqrt((double) (x - fx) * (x - fx) + (double) (y - fy) * (y - fy) + (double) (z - fz) * (z - fz));
        fx = x;
        fy = y;
        fz = z;
        moves++;
    }

    void refreshNear() {
        // after moving, nothing changed in the world: statuses are still valid (actions refresh their own box)
    }

    void touched(int x, int y, int z) {
        long t0 = System.nanoTime();
        idx.refreshBox(x, y, z, 1, classifier);
        indexNanos += System.nanoTime() - t0;
    }

    // ------------------------------------------------------------------ the loop

    /** Builds until done or stuck. Returns true if everything got built. */
    boolean run(long maxSteps) {
        long t0 = System.nanoTime();
        idx.refreshAll(classifier);
        indexNanos += System.nanoTime() - t0;
        while (steps++ < maxSteps) {
            refreshNear();
            if (workInReach()) {
                continue;
            }
            if (goToWork()) {
                continue;
            }
            // nothing placeable anywhere: floating blocks need a dirt chain, or we're done
            if (idx.pending() == 0 || !supportSomething()) {
                break;
            }
        }
        cleanUpScaffolds();
        idx.refreshAll(classifier);
        return idx.pending() == 0;
    }

    /** Do every job reachable from here, lowest layers first (digs before placements). */
    private boolean workInReach() {
        int[] best = {-1};
        double[] bestScore = {Double.MAX_VALUE};
        int r = (int) Math.ceil(REACH) + 1;
        idx.forEachNear(fx, fy + 1, fz, r, BuildIndex.mask(BuildIndex.PLACE, BuildIndex.DIG), i -> {
            int x = idx.x[i], y = idx.y[i], z = idx.z[i];
            if (!inReach(x, y, z) || (x == fx && z == fz && (y == fy || y == fy + 1))) {
                return;
            }
            if (idx.status[i] == BuildIndex.DIG && x == fx && z == fz && y == fy - 1) {
                return; // don't dig out the floor under ourselves
            }
            double dist = Math.abs(x - fx) + Math.abs(y - fy) + Math.abs(z - fz);
            double score = idx.status[i] == BuildIndex.DIG ? -y * 100.0 + dist : 1e6 + y * 100.0 + dist;
            if (score < bestScore[0]) {
                bestScore[0] = score;
                best[0] = i;
            }
        });
        if (best[0] < 0) {
            return false;
        }
        int i = best[0];
        if (idx.status[i] == BuildIndex.DIG) {
            dig(idx.x[i], idx.y[i], idx.z[i]);
        } else {
            place(i);
        }
        return true;
    }

    /** Walk to a spot in reach of the lowest placeable work (or dig work), pillaring up if needed. */
    private boolean goToWork() {
        long t0 = System.nanoTime();
        int digY = idx.highestDigY();
        int lowY = idx.lowestPlaceY();
        indexNanos += System.nanoTime() - t0;
        byte want = digY != Integer.MIN_VALUE ? BuildIndex.DIG : BuildIndex.PLACE;
        int layer = want == BuildIndex.DIG ? digY : lowY;
        if (layer == Integer.MAX_VALUE) {
            return false;
        }
        // nearest job on that layer (the index only opens the sections that hold that layer)
        t0 = System.nanoTime();
        int i = idx.nearestOnLayer(want, layer, fx, fy, fz);
        indexNanos += System.nanoTime() - t0;
        if (i < 0) {
            return false;
        }
        int tx = idx.x[i], ty = idx.y[i], tz = idx.z[i];
        // watchdog: the same job picked again and again without any progress -> skip it (and say why)
        if (i == sameTarget && placed + dug == lastProgress) {
            if (++sameTargetTries >= 3) {
                idx.skip(i);
                skippedWhy.merge("no progress after reaching it: " + target(i).name, 1, Integer::sum);
                sameTargetTries = 0;
                return true;
            }
        } else {
            sameTarget = i;
            sameTargetTries = 0;
            lastProgress = placed + dug;
        }
        int[] spot = spotNear(tx, ty, tz);
        if (spot != null) {
            moveTo(spot[0], spot[1], spot[2]);
            return true;
        }
        if (pillarTo(tx, ty, tz)) {
            return true;
        }
        idx.skip(i);
        skippedWhy.merge("no place to stand or pillar near " + target(i).name, 1, Integer::sum);
        if (examples.size() < 12) {
            StringBuilder col = new StringBuilder();
            for (int dy = -3; dy <= 3; dy++) {
                col.append(dy).append(':').append(w.traits(tx, ty + dy, tz).name).append(w.buildAt(tx, ty + dy, tz) != null ? "*" : "").append(' ');
            }
            examples.add("stand? " + target(i).name + " at " + tx + "," + ty + "," + tz + " column: " + col);
        }
        return true;
    }

    /** A standable cell within reach of (tx,ty,tz), nearest to the bot. */
    private int[] spotNear(int tx, int ty, int tz) {
        int[] best = null;
        double bd = Double.MAX_VALUE;
        for (int dy = -5; dy <= 3; dy++) {
            for (int dx = -4; dx <= 4; dx++) {
                for (int dz = -4; dz <= 4; dz++) {
                    int x = tx + dx, y = ty + dy, z = tz + dz;
                    if (x == tx && z == tz && (y == ty || y + 1 == ty || y - 1 == ty)) {
                        continue; // not in it, and not standing on it (we may have to dig it)
                    }
                    double ex = tx + 0.5 - (x + 0.5), ey = ty + 0.5 - (y + EYE), ez = tz + 0.5 - (z + 0.5);
                    if (ex * ex + ey * ey + ez * ez > (REACH - 0.3) * (REACH - 0.3) || !standable(x, y, z)) {
                        continue;
                    }
                    double d = Math.abs(x - fx) + Math.abs(y - fy) + Math.abs(z - fz);
                    if (d < bd) {
                        bd = d;
                        best = new int[]{x, y, z};
                    }
                }
            }
        }
        return best;
    }

    /** Build a dirt pillar beside the target, from the ground up, and stand on it. */
    private boolean pillarTo(int tx, int ty, int tz) {
        List<int[]> around = new ArrayList<>();
        for (int rr = 1; rr <= 3; rr++) {
            for (int dx = -rr; dx <= rr; dx++) {
                for (int dz = -rr; dz <= rr; dz++) {
                    if (Math.max(Math.abs(dx), Math.abs(dz)) == rr) {
                        around.add(new int[]{dx, dz});
                    }
                }
            }
        }
        around.add(new int[]{0, 0});
        for (int[] a : around) {
            int x = tx + a[0], z = tz + a[1];
            boolean under = a[0] == 0 && a[1] == 0;
            int top = under ? ty - 2 : ty - 1;   // beside: target at eye level; under it: just above our head
            int g = top;
            while (g > w.minY && !w.traits(x, g - 1, z).collides) {
                g--;
            }
            if (g <= w.minY) {
                continue;
            }
            boolean clear = true;
            for (int y = g; y <= top + 1; y++) {
                if (under && y > ty - 1) {
                    break;
                }
                if (w.traits(x, y, z).collides || w.buildAt(x, y, z) != null && target(w.buildAt(x, y, z)).collides) {
                    clear = false;
                    break;
                }
            }
            if (!clear || top - g > 60) {
                continue;
            }
            for (int y = g; y < top; y++) {
                w.set(x, y, z, DIRT);
                touched(x, y, z);
                scaffolds.add(SimWorld.pack(x, y, z));
                chainBlocks++;
            }
            pillars++;
            moveTo(x, top, z);
            return true;
        }
        return false;
    }

    /** Lay a dirt chain from the nearest solid block to a floating block that has nothing to click against. */
    private boolean supportSomething() {
        int[] best = {-1};
        idx.forEachPending(BuildIndex.mask(BuildIndex.WAIT), i -> {
            if (best[0] < 0 && !hasSupport(idx.x[i], idx.y[i], idx.z[i])) {
                best[0] = i;
            }
        });
        if (best[0] < 0) {
            // only blocks waiting for what they hang on, and nothing can provide it: give up on them
            int[] c = {0};
            idx.forEachPending(BuildIndex.mask(BuildIndex.WAIT), i -> {
                idx.skip(i);
                skippedWhy.merge("waits forever for what it hangs on: " + target(i).name, 1, Integer::sum);
                c[0]++;
            });
            return c[0] > 0;
        }
        int i = best[0];
        List<long[]> chain = chainTo(idx.x[i], idx.y[i], idx.z[i]);
        if (chain == null) {
            idx.skip(i);
            skippedWhy.merge("floating, no dirt chain possible: " + target(i).name, 1, Integer::sum);
            return true;
        }
        for (long[] c : chain) {
            w.set((int) c[0], (int) c[1], (int) c[2], DIRT);
            touched((int) c[0], (int) c[1], (int) c[2]);
            scaffolds.add(SimWorld.pack((int) c[0], (int) c[1], (int) c[2]));
            chainBlocks++;
        }
        return true;
    }

    private List<long[]> chainTo(int tx, int ty, int tz) {
        Map<Long, Long> parent = new HashMap<>();
        ArrayDeque<int[]> q = new ArrayDeque<>();
        for (int[] d : SimWorld.DIRS6) {
            int x = tx + d[0], y = ty + d[1], z = tz + d[2];
            if (w.traits(x, y, z).replaceable && w.buildAt(x, y, z) == null) {
                long k = SimWorld.pack(x, y, z);
                parent.put(k, Long.MIN_VALUE);
                q.add(new int[]{x, y, z});
            }
        }
        while (!q.isEmpty() && parent.size() < 20000) {
            int[] c = q.poll();
            if (hasSupport(c[0], c[1], c[2])) {
                List<long[]> out = new ArrayList<>();
                long k = SimWorld.pack(c[0], c[1], c[2]);
                while (k != Long.MIN_VALUE) {
                    int[] p = SimWorld.unpack(k);
                    out.add(new long[]{p[0], p[1], p[2]});
                    k = parent.get(k);
                }
                return out; // supported end first
            }
            for (int[] d : SimWorld.DIRS6) {
                int x = c[0] + d[0], y = c[1] + d[1], z = c[2] + d[2];
                long k = SimWorld.pack(x, y, z);
                if (!parent.containsKey(k) && w.inside(x, y, z) && w.traits(x, y, z).replaceable && w.buildAt(x, y, z) == null) {
                    parent.put(k, SimWorld.pack(c[0], c[1], c[2]));
                    q.add(new int[]{x, y, z});
                }
            }
        }
        return null;
    }

    /** Remove the dirt we placed, top-down, unless something in the build still hangs on it. */
    private void cleanUpScaffolds() {
        List<Long> order = new ArrayList<>(scaffolds);
        order.sort((a, b) -> Integer.compare(SimWorld.unpack(b)[1], SimWorld.unpack(a)[1]));
        for (long k : order) {
            int[] p = SimWorld.unpack(k);
            boolean needed = false;
            for (int[] d : SimWorld.DIRS6) {
                int x = p[0] + d[0], y = p[1] + d[1], z = p[2] + d[2];
                Traits t = w.traits(x, y, z);
                if (t.needs != null && x + t.needs[0] == p[0] && y + t.needs[1] == p[1] && z + t.needs[2] == p[2]) {
                    needed = true;
                }
                if (t.gravity && d[1] == 1) {
                    needed = true;
                }
            }
            if (!needed && w.get(p[0], p[1], p[2]).equals(DIRT)) {
                w.set(p[0], p[1], p[2], "minecraft:air");
                scaffolds.remove(k);
            }
        }
    }

    String report() {
        return String.format("placed %,d, dug %,d, moves %,d (%,.0f blocks walked), pillars %,d, scaffold/chain blocks %,d, "
                        + "scaffold left %,d, skipped %s, violations %d, index time %.0f ms",
                placed, dug, moves, travel, pillars, chainBlocks, scaffolds.size(), skippedWhy, violations.size(),
                indexNanos / 1e6);
    }
}
