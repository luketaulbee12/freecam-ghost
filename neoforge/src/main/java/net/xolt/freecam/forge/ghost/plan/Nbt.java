package net.xolt.freecam.forge.ghost.plan;

import java.io.BufferedInputStream;
import java.io.ByteArrayInputStream;
import java.io.DataInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.zip.GZIPInputStream;

/**
 * A small NBT reader with no Minecraft dependency (so schematic import and the build planner can be unit
 * tested without starting the game). Compounds become {@code Map<String, Object>}, lists {@code List<Object>},
 * arrays {@code byte[]}/{@code int[]}/{@code long[]}, and numbers their boxed Java types.
 */
public final class Nbt {
    private Nbt() {}

    /** Reads a (gzipped or plain) NBT file; returns the root compound. */
    public static Map<String, Object> read(Path file) throws IOException {
        byte[] raw = Files.readAllBytes(file);
        InputStream in = new ByteArrayInputStream(raw);
        if (raw.length > 2 && (raw[0] & 0xff) == 0x1f && (raw[1] & 0xff) == 0x8b) {
            in = new GZIPInputStream(in, 1 << 16);
        }
        try (DataInputStream d = new DataInputStream(new BufferedInputStream(in, 1 << 16))) {
            int type = d.readUnsignedByte();
            if (type != 10) {
                throw new IOException("not an NBT compound (tag " + type + ")");
            }
            readString(d); // root name
            @SuppressWarnings("unchecked")
            Map<String, Object> root = (Map<String, Object>) readPayload(d, 10, 0);
            return root;
        }
    }

    private static String readString(DataInputStream d) throws IOException {
        int len = d.readUnsignedShort();
        byte[] b = new byte[len];
        d.readFully(b);
        return new String(b, StandardCharsets.UTF_8);
    }

    private static Object readPayload(DataInputStream d, int type, int depth) throws IOException {
        if (depth > 512) {
            throw new IOException("NBT nested too deep");
        }
        switch (type) {
            case 1: return d.readByte();
            case 2: return d.readShort();
            case 3: return d.readInt();
            case 4: return d.readLong();
            case 5: return d.readFloat();
            case 6: return d.readDouble();
            case 7: {
                byte[] a = new byte[d.readInt()];
                d.readFully(a);
                return a;
            }
            case 8: return readString(d);
            case 9: {
                int et = d.readUnsignedByte();
                int n = d.readInt();
                List<Object> list = new ArrayList<>(Math.max(0, n));
                for (int i = 0; i < n; i++) {
                    list.add(readPayload(d, et, depth + 1));
                }
                return list;
            }
            case 10: {
                Map<String, Object> m = new LinkedHashMap<>();
                while (true) {
                    int t = d.readUnsignedByte();
                    if (t == 0) {
                        return m;
                    }
                    String name = readString(d);
                    m.put(name, readPayload(d, t, depth + 1));
                }
            }
            case 11: {
                int[] a = new int[d.readInt()];
                for (int i = 0; i < a.length; i++) {
                    a[i] = d.readInt();
                }
                return a;
            }
            case 12: {
                long[] a = new long[d.readInt()];
                for (int i = 0; i < a.length; i++) {
                    a[i] = d.readLong();
                }
                return a;
            }
            default:
                throw new IOException("unknown NBT tag type " + type);
        }
    }

    // ------------------------------------------------------------------ typed getters

    @SuppressWarnings("unchecked")
    public static Map<String, Object> compound(Map<String, Object> m, String key) {
        Object o = m.get(key);
        return o instanceof Map ? (Map<String, Object>) o : null;
    }

    @SuppressWarnings("unchecked")
    public static List<Object> list(Map<String, Object> m, String key) {
        Object o = m.get(key);
        return o instanceof List ? (List<Object>) o : List.of();
    }

    public static int integer(Map<String, Object> m, String key, int dflt) {
        Object o = m.get(key);
        return o instanceof Number n ? n.intValue() : dflt;
    }

    public static String string(Map<String, Object> m, String key, String dflt) {
        Object o = m.get(key);
        return o instanceof String s ? s : dflt;
    }
}
