package net.xolt.freecam.forge.ghost.plan;

import java.io.IOException;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.StringJoiner;

/**
 * A build as a flat list of blocks (parallel arrays, so a 1.6M-block cathedral stays compact), read from any of
 * the formats builders use: Sponge {@code .schem} (v2 and v3: WorldEdit, Axiom, Build Studio), Litematica
 * {@code .litematic} (all regions), vanilla structure {@code .nbt}, and this mod's own blueprint {@code .nbt}.
 * Air is dropped. Coordinates are relative to the schematic's origin unless {@link #absolute} (mod blueprints
 * store world positions).
 */
public final class Schematic {
    public int size;
    public int[] x = new int[1024], y = new int[1024], z = new int[1024], state = new int[1024];
    public final List<String> palette = new ArrayList<>();
    private final Map<String, Integer> index = new HashMap<>();
    public boolean absolute;
    public String format = "?";

    public int stateId(String s) {
        Integer i = index.get(s);
        if (i == null) {
            i = palette.size();
            palette.add(s);
            index.put(s, i);
        }
        return i;
    }

    public void add(int px, int py, int pz, int sid) {
        if (size == x.length) {
            int n = size * 2;
            x = java.util.Arrays.copyOf(x, n);
            y = java.util.Arrays.copyOf(y, n);
            z = java.util.Arrays.copyOf(z, n);
            state = java.util.Arrays.copyOf(state, n);
        }
        x[size] = px;
        y[size] = py;
        z[size] = pz;
        state[size] = sid;
        size++;
    }

    public static boolean isAir(String s) {
        return s.equals("minecraft:air") || s.equals("minecraft:cave_air") || s.equals("minecraft:void_air")
                || s.equals("minecraft:structure_void") || s.startsWith("minecraft:air[");
    }

    /** "minecraft:oak_stairs[facing=east,half=bottom]" from a {Name, Properties} compound. */
    static String stateString(Map<String, Object> c) {
        String name = Nbt.string(c, "Name", "minecraft:air");
        Map<String, Object> props = Nbt.compound(c, "Properties");
        if (props == null || props.isEmpty()) {
            return name;
        }
        StringJoiner j = new StringJoiner(",", name + "[", "]");
        for (Map.Entry<String, Object> e : props.entrySet()) {
            j.add(e.getKey() + "=" + e.getValue());
        }
        return j.toString();
    }

    public static Schematic read(Path file) throws IOException {
        Map<String, Object> root = Nbt.read(file);
        String name = file.getFileName().toString().toLowerCase();
        Map<String, Object> inner = Nbt.compound(root, "Schematic");
        if (inner != null && root.size() == 1) {
            root = inner; // WorldEdit v3 wraps everything in a "Schematic" compound
        }
        if (root.containsKey("Regions")) {
            return litematic(root);
        }
        if (root.containsKey("BlockData") || root.containsKey("Blocks") && Nbt.compound(root, "Blocks") != null) {
            return sponge(root);
        }
        if (root.containsKey("palette") && root.get("blocks") instanceof int[]) {
            return blueprint(root);
        }
        if (root.containsKey("palette") && root.containsKey("size")) {
            return structure(root);
        }
        throw new IOException("unrecognised schematic format: " + name);
    }

    // ------------------------------------------------------------------ Sponge v2 / v3

    private static Schematic sponge(Map<String, Object> root) throws IOException {
        Schematic s = new Schematic();
        int w = Nbt.integer(root, "Width", 0) & 0xffff, h = Nbt.integer(root, "Height", 0) & 0xffff,
                l = Nbt.integer(root, "Length", 0) & 0xffff;
        Map<String, Object> pal;
        byte[] data;
        Map<String, Object> blocks = Nbt.compound(root, "Blocks");
        if (blocks != null) {        // v3
            pal = Nbt.compound(blocks, "Palette");
            data = (byte[]) blocks.get("Data");
            s.format = "sponge v3";
        } else {                     // v2
            pal = Nbt.compound(root, "Palette");
            data = (byte[]) root.get("BlockData");
            s.format = "sponge v2";
        }
        if (pal == null || data == null) {
            throw new IOException("schematic has no palette/block data");
        }
        String[] byId = new String[pal.size() + 1];
        int maxId = 0;
        for (Map.Entry<String, Object> e : pal.entrySet()) {
            int id = ((Number) e.getValue()).intValue();
            maxId = Math.max(maxId, id);
            if (id >= byId.length) {
                byId = java.util.Arrays.copyOf(byId, id + 1);
            }
            byId[id] = e.getKey();
        }
        int[] sid = new int[byId.length];
        for (int i = 0; i < byId.length; i++) {
            sid[i] = byId[i] == null || isAir(byId[i]) ? -1 : s.stateId(byId[i]);
        }
        int pos = 0, idx = 0, total = w * h * l;
        while (idx < total && pos < data.length) {
            int v = 0, shift = 0, b;
            do {
                b = data[pos++] & 0xff;
                v |= (b & 0x7f) << shift;
                shift += 7;
            } while ((b & 0x80) != 0);
            if (v < sid.length && sid[v] >= 0) {
                int xx = idx % w, zz = (idx / w) % l, yy = idx / (w * l);
                s.add(xx, yy, zz, sid[v]);
            }
            idx++;
        }
        return s;
    }

    // ------------------------------------------------------------------ Litematica

    private static Schematic litematic(Map<String, Object> root) {
        Schematic s = new Schematic();
        s.format = "litematic";
        Map<String, Object> regions = Nbt.compound(root, "Regions");
        for (Object ro : regions.values()) {
            @SuppressWarnings("unchecked")
            Map<String, Object> r = (Map<String, Object>) ro;
            Map<String, Object> pos = Nbt.compound(r, "Position"), size = Nbt.compound(r, "Size");
            int px = Nbt.integer(pos, "x", 0), py = Nbt.integer(pos, "y", 0), pz = Nbt.integer(pos, "z", 0);
            int sx = Nbt.integer(size, "x", 0), sy = Nbt.integer(size, "y", 0), sz = Nbt.integer(size, "z", 0);
            // negative sizes extend the other way from the position
            int ox = sx < 0 ? px + sx + 1 : px, oy = sy < 0 ? py + sy + 1 : py, oz = sz < 0 ? pz + sz + 1 : pz;
            int ax = Math.abs(sx), ay = Math.abs(sy), az = Math.abs(sz);
            List<Object> pal = Nbt.list(r, "BlockStatePalette");
            int[] sid = new int[pal.size()];
            for (int i = 0; i < pal.size(); i++) {
                @SuppressWarnings("unchecked")
                String st = stateString((Map<String, Object>) pal.get(i));
                sid[i] = isAir(st) ? -1 : s.stateId(st);
            }
            long[] packed = (long[]) r.get("BlockStates");
            int bits = Math.max(2, 32 - Integer.numberOfLeadingZeros(Math.max(1, pal.size() - 1)));
            long mask = (1L << bits) - 1;
            long total = (long) ax * ay * az;
            for (long i = 0; i < total; i++) {
                long bit = i * bits;
                int word = (int) (bit >>> 6), off = (int) (bit & 63);
                long v = packed[word] >>> off;
                if (off + bits > 64) {
                    v |= packed[word + 1] << (64 - off);
                }
                int p = (int) (v & mask);
                if (p < sid.length && sid[p] >= 0) {
                    int xx = (int) (i % ax), zz = (int) ((i / ax) % az), yy = (int) (i / ((long) ax * az));
                    s.add(ox + xx, oy + yy, oz + zz, sid[p]);
                }
            }
        }
        return s;
    }

    // ------------------------------------------------------------------ vanilla structure / mod blueprint

    @SuppressWarnings("unchecked")
    private static Schematic structure(Map<String, Object> root) {
        Schematic s = new Schematic();
        s.format = "structure";
        List<Object> pal = Nbt.list(root, "palette");
        int[] sid = new int[pal.size()];
        for (int i = 0; i < pal.size(); i++) {
            String st = stateString((Map<String, Object>) pal.get(i));
            sid[i] = isAir(st) ? -1 : s.stateId(st);
        }
        for (Object bo : Nbt.list(root, "blocks")) {
            Map<String, Object> blk = (Map<String, Object>) bo;
            List<Object> p = Nbt.list(blk, "pos");
            int st = Nbt.integer(blk, "state", -1);
            if (st >= 0 && st < sid.length && sid[st] >= 0 && p.size() == 3) {
                s.add(((Number) p.get(0)).intValue(), ((Number) p.get(1)).intValue(), ((Number) p.get(2)).intValue(), sid[st]);
            }
        }
        return s;
    }

    @SuppressWarnings("unchecked")
    private static Schematic blueprint(Map<String, Object> root) {
        Schematic s = new Schematic();
        s.format = "ghost blueprint";
        s.absolute = true;
        List<Object> pal = Nbt.list(root, "palette");
        int[] sid = new int[pal.size()];
        for (int i = 0; i < pal.size(); i++) {
            String st = stateString((Map<String, Object>) pal.get(i));
            sid[i] = s.stateId(st); // keep air: in a blueprint, air means "dig this out"
        }
        int[] data = (int[]) root.get("blocks");
        for (int i = 0; i + 3 < data.length; i += 4) {
            int idx = data[i + 3];
            if (idx >= 0 && idx < sid.length) {
                s.add(data[i], data[i + 1], data[i + 2], sid[idx]);
            }
        }
        return s;
    }

    // ------------------------------------------------------------------ transforms

    /** Bounding box: {minX, minY, minZ, maxX, maxY, maxZ}. */
    public int[] bounds() {
        int[] b = {Integer.MAX_VALUE, Integer.MAX_VALUE, Integer.MAX_VALUE, Integer.MIN_VALUE, Integer.MIN_VALUE, Integer.MIN_VALUE};
        for (int i = 0; i < size; i++) {
            b[0] = Math.min(b[0], x[i]); b[1] = Math.min(b[1], y[i]); b[2] = Math.min(b[2], z[i]);
            b[3] = Math.max(b[3], x[i]); b[4] = Math.max(b[4], y[i]); b[5] = Math.max(b[5], z[i]);
        }
        return b;
    }
}
