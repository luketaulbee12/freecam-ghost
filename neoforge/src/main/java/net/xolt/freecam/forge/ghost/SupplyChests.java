package net.xolt.freecam.forge.ghost;

import net.minecraft.client.Minecraft;
import net.minecraft.core.BlockPos;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;

/**
 * Chests (or barrels, shulker boxes...) the survival auto-builder restocks from, per world and dimension:
 * {@code freecam_ghosts/<world>/<dimension>-supply.txt}, one "x y z" per line. Set with /ghost supply add.
 */
public final class SupplyChests {
    private static List<BlockPos> chests;
    private static Path loadedFrom;

    private SupplyChests() {}

    private static Path file() {
        Minecraft mc = Minecraft.getInstance();
        String dim = mc.level == null ? "overworld" : GhostStorage.sanitize(mc.level.dimension().location().toString());
        return GhostStorage.root().resolve(GhostStorage.worldId()).resolve(dim + "-supply.txt");
    }

    public static List<BlockPos> all() {
        Path f = file();
        if (chests == null || !f.equals(loadedFrom)) {
            chests = new ArrayList<>();
            loadedFrom = f;
            try {
                if (Files.isRegularFile(f)) {
                    for (String line : Files.readAllLines(f)) {
                        String[] p = line.trim().split("\\s+");
                        if (p.length == 3) {
                            chests.add(new BlockPos(Integer.parseInt(p[0]), Integer.parseInt(p[1]), Integer.parseInt(p[2])));
                        }
                    }
                }
            } catch (Exception ignored) {
            }
        }
        return chests;
    }

    public static boolean add(BlockPos p) {
        List<BlockPos> c = all();
        if (c.contains(p)) {
            return false;
        }
        c.add(p.immutable());
        save();
        return true;
    }

    public static void clear() {
        all().clear();
        save();
    }

    private static void save() {
        try {
            Path f = file();
            Files.createDirectories(f.getParent());
            StringBuilder sb = new StringBuilder();
            for (BlockPos p : chests) {
                sb.append(p.getX()).append(' ').append(p.getY()).append(' ').append(p.getZ()).append('\n');
            }
            Files.writeString(f, sb.toString());
        } catch (Exception ignored) {
        }
    }
}
