package net.xolt.freecam.forge.ghost.plan;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/** A dense block world for tests: terrain from one schematic, the build's target positions from an index. */
final class SimWorld {
    static final int[][] DIRS6 = {{1, 0, 0}, {-1, 0, 0}, {0, 1, 0}, {0, -1, 0}, {0, 0, 1}, {0, 0, -1}};

    final int x0, y0, z0, sx, sy, sz, minY;
    private final int[] cells;
    private final List<String> palette = new ArrayList<>();
    private final Map<String, Integer> ids = new HashMap<>();
    private final Traits[] traitsById = new Traits[4096];
    private final int[] buildIdx;   // index entry at each cell, -1 if none

    SimWorld(int x0, int y0, int z0, int sx, int sy, int sz) {
        this.x0 = x0;
        this.y0 = y0;
        this.z0 = z0;
        this.sx = sx;
        this.sy = sy;
        this.sz = sz;
        this.minY = y0;
        cells = new int[sx * sy * sz];
        buildIdx = new int[sx * sy * sz];
        Arrays.fill(buildIdx, -1);
        id("minecraft:air");
    }

    private int id(String s) {
        Integer i = ids.get(s);
        if (i == null) {
            i = palette.size();
            palette.add(s);
            ids.put(s, i);
            traitsById[i] = Traits.of(s);
        }
        return i;
    }

    boolean inside(int x, int y, int z) {
        return x >= x0 && y >= y0 && z >= z0 && x < x0 + sx && y < y0 + sy && z < z0 + sz;
    }

    private int at(int x, int y, int z) {
        return ((y - y0) * sz + (z - z0)) * sx + (x - x0);
    }

    String get(int x, int y, int z) {
        return inside(x, y, z) ? palette.get(cells[at(x, y, z)]) : (y < y0 ? "minecraft:stone" : "minecraft:air");
    }

    Traits traits(int x, int y, int z) {
        if (!inside(x, y, z)) {
            return Traits.of(y < y0 ? "minecraft:stone" : "minecraft:air");
        }
        return traitsById[cells[at(x, y, z)]];
    }

    void set(int x, int y, int z, String s) {
        if (inside(x, y, z)) {
            cells[at(x, y, z)] = id(s);
        }
    }

    void load(Schematic s, int ox, int oy, int oz) {
        for (int i = 0; i < s.size; i++) {
            set(s.x[i] + ox, s.y[i] + oy, s.z[i] + oz, s.palette.get(s.state[i]));
        }
    }

    void indexBuild(BuildIndex idx) {
        for (int i = 0; i < idx.n; i++) {
            if (inside(idx.x[i], idx.y[i], idx.z[i])) {
                buildIdx[at(idx.x[i], idx.y[i], idx.z[i])] = i;
            }
        }
    }

    Integer buildAt(int x, int y, int z) {
        if (!inside(x, y, z)) {
            return null;
        }
        int i = buildIdx[at(x, y, z)];
        return i < 0 ? null : i;
    }

    static long pack(int x, int y, int z) {
        return ((long) (x & 0x3FFFFF) << 42) | ((long) (y & 0xFFFFF) << 22) | (z & 0x3FFFFF);
    }

    static int[] unpack(long k) {
        int x = (int) (k >> 42), y = (int) ((k >> 22) & 0xFFFFF), z = (int) (k & 0x3FFFFF);
        if ((x & 0x200000) != 0) x |= ~0x3FFFFF;
        if ((y & 0x80000) != 0) y |= ~0xFFFFF;
        if ((z & 0x200000) != 0) z |= ~0x3FFFFF;
        return new int[]{x, y, z};
    }
}
