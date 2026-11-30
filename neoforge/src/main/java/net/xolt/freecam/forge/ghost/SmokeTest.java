package net.xolt.freecam.forge.ghost;

import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.screens.PauseScreen;
import net.minecraft.client.gui.screens.TitleScreen;
import net.minecraft.core.BlockPos;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.core.registries.Registries;
import net.minecraft.world.Difficulty;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.GameRules;
import net.minecraft.world.level.GameType;
import net.minecraft.world.level.LevelSettings;
import net.minecraft.world.level.WorldDataConfiguration;
import net.minecraft.world.level.block.Mirror;
import net.minecraft.world.level.block.Rotation;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.block.state.properties.BlockStateProperties;
import net.minecraft.world.level.block.state.properties.DoubleBlockHalf;
import net.minecraft.world.level.levelgen.WorldOptions;
import net.minecraft.world.level.levelgen.presets.WorldPresets;
import net.neoforged.api.distmarker.Dist;
import net.neoforged.bus.api.SubscribeEvent;
import net.neoforged.fml.common.EventBusSubscriber;
import net.neoforged.neoforge.client.event.ClientTickEvent;
import net.neoforged.neoforge.client.event.ScreenEvent;
import net.xolt.freecam.forge.ghost.builder.AutoBuilder;
import net.xolt.freecam.forge.ghost.plan.Schematic;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Properties;

/**
 * Automated in-game test of the auto-builder (dev client only). Off unless {@code run/smoke.txt} exists:
 * <pre>
 *   schematic=/abs/path/test_cottage.schem
 *   rate=200            # /tick rate (20 = normal speed)
 *   mode=survival       # or creative
 *   timeout_minutes=30
 * </pre>
 * It creates a flat world with cheats on, imports the schematic in front of the player, gives the materials,
 * tools and scaffold dirt, switches game mode, speeds the game up, starts the auto-builder, and when it stops
 * writes {@code run/smoke_report.txt} (built %, what was skipped and why, game time) and quits.
 */
@EventBusSubscriber(bus = EventBusSubscriber.Bus.GAME, value = Dist.CLIENT)
public final class SmokeTest {
    private static final Minecraft MC = Minecraft.getInstance();
    private static final org.slf4j.Logger LOG = org.slf4j.LoggerFactory.getLogger("freecam-smoke");
    private static Properties cfg;
    private static boolean worldRequested, started, finished;
    private static int ticks, startTick;
    private static long startMillis;
    private static Blueprints.Blueprint bp;
    private static int total;
    /** The blueprint as imported (autoClear trims the live one as blocks get built). */
    private static Map<BlockPos, BlockState> original = Map.of();
    private static int finishTick = -1;
    private static int[] box;

    private SmokeTest() {}

    private static Properties config() {
        if (cfg == null) {
            cfg = new Properties();
            Path f = MC.gameDirectory.toPath().resolve("smoke.txt");
            if (Files.isRegularFile(f)) {
                try (var r = Files.newBufferedReader(f)) {
                    cfg.load(r);
                } catch (Exception e) {
                    LOG.error("[smoke] can't read {}", f, e);
                }
            }
        }
        return cfg;
    }

    private static boolean enabled() {
        return config().containsKey("schematic");
    }

    @SubscribeEvent
    public static void onScreen(ScreenEvent.Init.Post event) {
        if (!enabled() || worldRequested || !(event.getScreen() instanceof TitleScreen title)) {
            return;
        }
        worldRequested = true;
        String name = "smoke_" + System.currentTimeMillis();
        LOG.info("[smoke] creating flat test world {}", name);
        LevelSettings settings = new LevelSettings(name, GameType.CREATIVE, false, Difficulty.PEACEFUL, true,
                new GameRules(), WorldDataConfiguration.DEFAULT);
        MC.createWorldOpenFlows().createFreshLevel(name, settings, new WorldOptions(20261129L, false, false),
                ra -> ra.registryOrThrow(Registries.WORLD_PRESET).getHolderOrThrow(WorldPresets.FLAT).value().createWorldDimensions(),
                title);
    }

    @SubscribeEvent
    public static void onTick(ClientTickEvent.Post event) {
        if (!enabled() || MC.player == null || MC.level == null) {
            return;
        }
        // Unattended run: the window losing focus must not pause the world (or cover the screenshots).
        MC.options.pauseOnLostFocus = false;
        if (MC.screen instanceof PauseScreen) {
            MC.setScreen(null);
        }
        if (finished) {
            screenshots();
            return;
        }
        ticks++;
        var conn = MC.player.connection;
        if (ticks == 60) {
            for (String c : List.of("gamerule doDaylightCycle false", "time set noon", "gamerule doWeatherCycle false",
                    "weather clear", "gamerule doMobSpawning false", "gamerule doTileDrops false", "difficulty peaceful")) {
                conn.sendCommand(c);
            }
        } else if (ticks == 80) {
            importBuild();
        } else if (ticks == 100 && bp != null) {
            giveMaterials();
        } else if (ticks == 140 && bp != null) {
            String mode = config().getProperty("mode", "survival");
            conn.sendCommand("gamemode " + mode);
            conn.sendCommand("tick rate " + config().getProperty("rate", "200"));
        } else if (ticks == 160 && bp != null) {
            startTick = ticks;
            startMillis = System.currentTimeMillis();
            AutoBuilder.toggle(bp);
            started = AutoBuilder.isRunning();
            LOG.info("[smoke] auto-builder started: {}", started);
        } else if (started && ticks > 170) {
            long timeout = Long.parseLong(config().getProperty("timeout_minutes", "30")) * 60_000L;
            if (ticks % 400 == 0) {
                LOG.info("[smoke] still building: {} ticks, {} s", ticks - startTick, (System.currentTimeMillis() - startMillis) / 1000);
            }
            if (!AutoBuilder.isRunning() || System.currentTimeMillis() - startMillis > timeout) {
                if (AutoBuilder.isRunning()) {
                    AutoBuilder.toggle(null); // timed out: stop it so it reports
                }
                finish();
            }
        }
    }

    private static void importBuild() {
        try {
            Path file = Path.of(config().getProperty("schematic"));
            Schematic s = Schematic.read(file);
            BlockPos feet = MC.player.blockPosition();
            BlockPos anchor = feet.offset(4, 0, 4);
            Map<BlockPos, BlockState> blocks = ImportCommands.transform(s, Rotation.NONE, Mirror.NONE, anchor);
            String name = file.getFileName().toString().replaceFirst("\\.[^.]+$", "");
            bp = Blueprints.importBlueprint(name, blocks);
            original = new java.util.HashMap<>(blocks);
            total = blocks.size();
            box = new int[]{Integer.MAX_VALUE, Integer.MAX_VALUE, Integer.MAX_VALUE, Integer.MIN_VALUE, Integer.MIN_VALUE, Integer.MIN_VALUE};
            for (BlockPos p : blocks.keySet()) {
                box[0] = Math.min(box[0], p.getX()); box[1] = Math.min(box[1], p.getY()); box[2] = Math.min(box[2], p.getZ());
                box[3] = Math.max(box[3], p.getX()); box[4] = Math.max(box[4], p.getY()); box[5] = Math.max(box[5], p.getZ());
            }
            LOG.info("[smoke] imported {} ({} blocks) at {}", name, total, anchor.toShortString());
        } catch (Exception e) {
            LOG.error("[smoke] import failed", e);
            finish();
        }
    }

    /** /give everything the blueprint needs (one item per block; doors/beds count once), tools, scaffold dirt. */
    private static void giveMaterials() {
        Map<Item, Integer> need = new LinkedHashMap<>();
        for (BlockState st : bp.blocks.values()) {
            if (st.isAir() || (st.hasProperty(BlockStateProperties.DOUBLE_BLOCK_HALF)
                    && st.getValue(BlockStateProperties.DOUBLE_BLOCK_HALF) == DoubleBlockHalf.UPPER)) {
                continue;
            }
            Item item = st.getBlock().asItem();
            if (item != Items.AIR) {
                need.merge(item, 1, Integer::sum);
            }
        }
        var conn = MC.player.connection;
        boolean supply = Boolean.parseBoolean(config().getProperty("supply", "false"));
        for (String t : List.of("diamond_pickaxe", "diamond_shovel", "diamond_axe")) {
            conn.sendCommand("give @s minecraft:" + t);
        }
        conn.sendCommand("give @s minecraft:dirt 192");
        int stacks = 3 + 3;
        if (supply) {
            // materials go in supply chests behind the player instead: the builder has to restock
            BlockPos base = MC.player.blockPosition().offset(-3, 0, -3);
            int slot = 0, chest = 0;
            for (Map.Entry<Item, Integer> e : need.entrySet()) {
                int n = e.getValue() + 2;
                while (n > 0) {
                    if (slot == 27) {
                        slot = 0;
                        chest++;
                    }
                    BlockPos c = base.offset(-2 * chest, 0, 0);
                    if (slot == 0) {
                        conn.sendCommand("setblock " + c.getX() + " " + c.getY() + " " + c.getZ() + " minecraft:chest");
                        SupplyChests.add(c);
                    }
                    int take = Math.min(64, n);
                    conn.sendCommand("item replace block " + c.getX() + " " + c.getY() + " " + c.getZ() + " container." + slot
                            + " with " + BuiltInRegistries.ITEM.getKey(e.getKey()) + " " + take);
                    n -= take;
                    slot++;
                    stacks++;
                }
            }
            LOG.info("[smoke] stocked {} item types (~{} stacks) in {} supply chest(s)", need.size(), stacks, chest + 1);
            return;
        }
        for (Map.Entry<Item, Integer> e : need.entrySet()) {
            int n = e.getValue() + 2; // a couple spare for retries
            stacks += (n + 63) / 64;
            conn.sendCommand("give @s " + BuiltInRegistries.ITEM.getKey(e.getKey()) + " " + n);
        }
        LOG.info("[smoke] gave {} item types (~{} stacks; inventory holds 36)", need.size(), stacks);
    }

    private static void finish() {
        finished = true;
        finishTick = ticks;
        int left = 0;
        Map<String, Integer> missing = new LinkedHashMap<>();
        StringBuilder where = new StringBuilder();
        if (MC.level != null) {
            for (Map.Entry<BlockPos, BlockState> e : original.entrySet()) {
                if (!GhostBlocks.isSatisfied(MC.level.getBlockState(e.getKey()), e.getValue())) {
                    left++;
                    missing.merge(e.getValue().getBlock().getName().getString(), 1, Integer::sum);
                    if (where.length() < 2000) {
                        BlockPos rel = e.getKey().offset(-box[0], -box[1], -box[2]);
                        where.append("  ").append(e.getValue()).append(" at ").append(rel.toShortString())
                                .append(" (world ").append(e.getKey().toShortString()).append(") is ")
                                .append(MC.level.getBlockState(e.getKey())).append('\n');
                    }
                }
            }
        }
        int dirtLeft = 0;
        if (MC.level != null && box != null) {
            for (BlockPos p : BlockPos.betweenClosed(box[0] - 3, box[1], box[2] - 3, box[3] + 3, box[4] + 2, box[5] + 3)) {
                if (MC.level.getBlockState(p).is(net.minecraft.world.level.block.Blocks.DIRT) && !original.containsKey(p)) {
                    dirtLeft++;
                }
            }
        }
        long secs = (System.currentTimeMillis() - startMillis) / 1000;
        String report = String.format("schematic: %s%nblocks: %d%nnot built: %d%nbuilt: %.1f%%%nscaffold dirt left in/around the build: %d%n"
                        + "game ticks: %d%nreal seconds: %d%nmode: %s%nmissing by block: %s%nmissing blocks (relative to the build's corner):%n%s"
                        + "auto-builder report:%n%s",
                config().getProperty("schematic"), total, left, total == 0 ? 0 : 100.0 * (total - left) / total, dirtLeft,
                ticks - startTick, secs, config().getProperty("mode", "survival"), missing, where, AutoBuilder.lastReport);
        try {
            Files.writeString(MC.gameDirectory.toPath().resolve("smoke_report.txt"), report);
        } catch (Exception e) {
            LOG.error("[smoke] can't write report", e);
        }
        LOG.info("[smoke] DONE\n{}", report);
        MC.player.connection.sendCommand("gamemode spectator");
    }

    /** After the report: three views of the result (saved to run/screenshots/smoke_*.png), then quit. */
    private static void screenshots() {
        int t = ticks++ - finishTick;
        if (box == null) {
            MC.stop();
            return;
        }
        double cx = (box[0] + box[3]) / 2.0 + 0.5, cy = (box[1] + box[4]) / 2.0, cz = (box[2] + box[5]) / 2.0 + 0.5;
        double span = Math.max(box[3] - box[0], Math.max(box[4] - box[1], box[5] - box[2])) + 6;
        double[][] views = {{0.6, 0.45, 0.75}, {-0.75, 0.5, -0.5}, {0.15, 1.3, 0.2}, {-0.4, 0.25, 0.6}};
        MC.options.hideGui = true; // no chat/HUD over the pictures
        int k = t / 40;
        if (k >= views.length) {
            MC.stop();
            return;
        }
        if (t % 40 == 0) {
            double ex = cx + views[k][0] * span, ey = cy + views[k][1] * span, ez = cz + views[k][2] * span;
            double dx = cx - ex, dy = cy - ey, dz = cz - ez;
            float yaw = (float) (Math.toDegrees(Math.atan2(dz, dx)) - 90.0);
            float pitch = (float) -Math.toDegrees(Math.atan2(dy, Math.sqrt(dx * dx + dz * dz)));
            MC.player.connection.sendCommand(String.format(java.util.Locale.ROOT, "tp @s %.1f %.1f %.1f %.1f %.1f", ex, ey, ez, yaw, pitch));
        } else if (t % 40 == 30) {
            net.minecraft.client.Screenshot.grab(MC.gameDirectory, "smoke_" + k + ".png", MC.getMainRenderTarget(), msg -> { });
        }
    }
}
