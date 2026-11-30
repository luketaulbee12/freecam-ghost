package net.xolt.freecam.forge.ghost;

import com.mojang.brigadier.arguments.StringArgumentType;
import com.mojang.brigadier.context.CommandContext;
import net.minecraft.ChatFormatting;
import net.minecraft.client.Minecraft;
import net.minecraft.commands.CommandSourceStack;
import net.minecraft.commands.Commands;
import net.minecraft.commands.SharedSuggestionProvider;
import net.minecraft.commands.arguments.blocks.BlockStateParser;
import net.minecraft.core.BlockPos;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.network.chat.Component;
import net.minecraft.world.level.block.Mirror;
import net.minecraft.world.level.block.Rotation;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.phys.BlockHitResult;
import net.minecraft.world.phys.HitResult;
import net.neoforged.api.distmarker.Dist;
import net.neoforged.bus.api.SubscribeEvent;
import net.neoforged.fml.common.EventBusSubscriber;
import net.neoforged.neoforge.client.event.RegisterClientCommandsEvent;
import net.xolt.freecam.forge.ghost.plan.Schematic;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.stream.Stream;

/**
 * Import schematics made elsewhere (Build Studio, WorldEdit, Litematica, Axiom, vanilla structure blocks) as
 * ghost blueprints:
 * <pre>
 *   /ghost files                                list what's in .minecraft/freecam_ghosts/import/
 *   /ghost import &lt;file&gt; [rotate] [mirror]     place it with its corner at the block you look at
 * </pre>
 * rotate = 0/90/180/270 (clockwise, seen from above); mirror = none/x/z. The result is an ordinary blueprint:
 * ghosts, the J menu and the auto-builder all work with it.
 */
@EventBusSubscriber(bus = EventBusSubscriber.Bus.GAME, value = Dist.CLIENT)
public final class ImportCommands {
    private static final Minecraft MC = Minecraft.getInstance();

    private ImportCommands() {}

    static Path importDir() {
        return GhostStorage.root().resolve("import");
    }

    private static List<String> files() {
        List<String> out = new ArrayList<>();
        try {
            Files.createDirectories(importDir());
            try (Stream<Path> s = Files.list(importDir())) {
                s.map(p -> p.getFileName().toString())
                        .filter(n -> n.endsWith(".schem") || n.endsWith(".litematic") || n.endsWith(".nbt") || n.endsWith(".schematic"))
                        .sorted().forEach(out::add);
            }
        } catch (Exception ignored) {
        }
        return out;
    }

    @SubscribeEvent
    public static void register(RegisterClientCommandsEvent event) {
        event.getDispatcher().register(Commands.literal("ghost")
                .then(Commands.literal("supply")
                        .then(Commands.literal("add").executes(c -> {
                            HitResult hit = MC.hitResult;
                            if (!(hit instanceof BlockHitResult bh) || hit.getType() != HitResult.Type.BLOCK || MC.level == null
                                    || MC.level.getBlockEntity(bh.getBlockPos()) == null) {
                                say(Component.literal("Look at a chest, barrel or shulker box first.").withStyle(ChatFormatting.RED));
                                return 0;
                            }
                            boolean added = SupplyChests.add(bh.getBlockPos());
                            say(Component.literal(added ? "Supply chest added at " + bh.getBlockPos().toShortString()
                                    + " - the auto-builder restocks there when it runs out (" + SupplyChests.all().size() + " total)."
                                    : "That one is already a supply chest."));
                            return 1;
                        }))
                        .then(Commands.literal("list").executes(c -> {
                            say(Component.literal(SupplyChests.all().isEmpty() ? "No supply chests. Look at one and /ghost supply add."
                                    : "Supply chests: " + SupplyChests.all().stream().map(BlockPos::toShortString).toList()));
                            return 1;
                        }))
                        .then(Commands.literal("clear").executes(c -> {
                            SupplyChests.clear();
                            say(Component.literal("Supply chests cleared."));
                            return 1;
                        })))
                .then(Commands.literal("files").executes(c -> {
                    List<String> f = files();
                    say(Component.literal(f.isEmpty() ? "No schematics in " + importDir() : "Schematics: " + String.join(", ", f)));
                    return 1;
                }))
                .then(Commands.literal("import")
                        .then(Commands.argument("file", StringArgumentType.string())
                                .suggests((c, b) -> SharedSuggestionProvider.suggest(files().stream().map(n -> "\"" + n + "\""), b))
                                .executes(c -> doImport(c, 0, "none"))
                                .then(Commands.argument("rotate", StringArgumentType.word())
                                        .suggests((c, b) -> SharedSuggestionProvider.suggest(new String[]{"0", "90", "180", "270"}, b))
                                        .executes(c -> doImport(c, Integer.parseInt(StringArgumentType.getString(c, "rotate")), "none"))
                                        .then(Commands.argument("mirror", StringArgumentType.word())
                                                .suggests((c, b) -> SharedSuggestionProvider.suggest(new String[]{"none", "x", "z"}, b))
                                                .executes(c -> doImport(c, Integer.parseInt(StringArgumentType.getString(c, "rotate")),
                                                        StringArgumentType.getString(c, "mirror"))))))));
    }

    private static int doImport(CommandContext<CommandSourceStack> c, int rotate, String mirror) {
        String name = StringArgumentType.getString(c, "file");
        Path file = importDir().resolve(name);
        if (!Files.isRegularFile(file)) {
            say(Component.literal("No such file: " + file).withStyle(ChatFormatting.RED));
            return 0;
        }
        BlockPos anchor = anchor();
        if (anchor == null || MC.level == null) {
            say(Component.literal("Look at a block (or stand where it should go) first.").withStyle(ChatFormatting.RED));
            return 0;
        }
        try {
            long t0 = System.currentTimeMillis();
            Schematic s = Schematic.read(file);
            Rotation rot = switch (((rotate % 360) + 360) % 360) {
                case 90 -> Rotation.CLOCKWISE_90;
                case 180 -> Rotation.CLOCKWISE_180;
                case 270 -> Rotation.COUNTERCLOCKWISE_90;
                default -> Rotation.NONE;
            };
            Mirror mir = mirror.equals("x") ? Mirror.FRONT_BACK : mirror.equals("z") ? Mirror.LEFT_RIGHT : Mirror.NONE;
            Map<BlockPos, BlockState> blocks = transform(s, rot, mir, anchor);
            String stem = name.replaceFirst("\\.[^.]+$", "");
            Blueprints.Blueprint bp = Blueprints.importBlueprint(stem, blocks);
            say(Component.literal(String.format("Imported %s (%s): %,d blocks at %s in %d ms - blueprint \"%s\" (J menu).",
                    name, s.format, blocks.size(), anchor.toShortString(), System.currentTimeMillis() - t0, bp.name())));
            return 1;
        } catch (Exception e) {
            say(Component.literal("Import failed: " + e.getMessage()).withStyle(ChatFormatting.RED));
            return 0;
        }
    }

    /** The block above the one you're looking at, or your feet. */
    private static BlockPos anchor() {
        HitResult hit = MC.hitResult;
        if (hit instanceof BlockHitResult bh && hit.getType() == HitResult.Type.BLOCK) {
            return bh.getBlockPos().above();
        }
        return MC.player == null ? null : MC.player.blockPosition();
    }

    /** Schematic -> world blocks: mirror, then rotate about the origin, then put the min corner at the anchor. */
    static Map<BlockPos, BlockState> transform(Schematic s, Rotation rot, Mirror mir, BlockPos anchor) {
        BlockState[] states = new BlockState[s.palette.size()];
        Map<String, BlockState> parsed = new HashMap<>();
        for (int i = 0; i < states.length; i++) {
            String st = s.palette.get(i);
            BlockState b = parsed.computeIfAbsent(st, ImportCommands::parse);
            states[i] = b == null ? null : b.mirror(mir).rotate(rot);
        }
        int n = s.size;
        int[] xs = new int[n], zs = new int[n];
        int minX = Integer.MAX_VALUE, minY = Integer.MAX_VALUE, minZ = Integer.MAX_VALUE;
        for (int i = 0; i < n; i++) {
            int x = s.x[i], z = s.z[i];
            if (mir == Mirror.FRONT_BACK) {
                x = -x;
            } else if (mir == Mirror.LEFT_RIGHT) {
                z = -z;
            }
            int rx = x, rz = z;
            switch (rot) {
                case CLOCKWISE_90 -> { rx = -z; rz = x; }
                case CLOCKWISE_180 -> { rx = -x; rz = -z; }
                case COUNTERCLOCKWISE_90 -> { rx = z; rz = -x; }
                default -> { }
            }
            xs[i] = rx;
            zs[i] = rz;
            minX = Math.min(minX, rx);
            minZ = Math.min(minZ, rz);
            minY = Math.min(minY, s.y[i]);
        }
        Map<BlockPos, BlockState> out = new HashMap<>(n * 2);
        for (int i = 0; i < n; i++) {
            BlockState b = states[s.state[i]];
            if (b != null) {
                out.put(new BlockPos(anchor.getX() + xs[i] - minX, anchor.getY() + s.y[i] - minY, anchor.getZ() + zs[i] - minZ), b);
            }
        }
        return out;
    }

    private static BlockState parse(String state) {
        try {
            return BlockStateParser.parseForBlock(BuiltInRegistries.BLOCK.asLookup(), state, false).blockState();
        } catch (Exception e) {
            return null; // unknown block (newer version / modded): left out
        }
    }

    private static void say(Component msg) {
        if (MC.player != null) {
            MC.player.displayClientMessage(msg, false);
        }
    }
}
