package net.xolt.freecam.forge.ghost.plan;

import java.util.HashMap;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/**
 * What the build order needs to know about a block, worked out from its state string alone (no Minecraft
 * classes, so it can be unit tested): does it fall, what must exist before it can go in (the block it hangs
 * on, or the block under it), is it the second half of a two-block thing, can you stand on it, can you walk
 * through it. In game the real {@code canSurvive} check is used as well; these traits drive the order and the
 * simulated tests.
 */
public final class Traits {
    public final String name;          // without "minecraft:"
    public final Map<String, String> props;
    public final boolean air, fluid, replaceable, gravity, upperHalf, collides, fullCube;
    /** Neighbour offset that must hold a solid block before this can be placed, or null. */
    public final int[] needs;

    private static final Map<String, Traits> CACHE = new ConcurrentHashMap<>();

    public static Traits of(String state) {
        return CACHE.computeIfAbsent(state, Traits::new);
    }

    private Traits(String state) {
        String s = state.startsWith("minecraft:") ? state.substring(10) : state;
        int b = s.indexOf('[');
        name = b < 0 ? s : s.substring(0, b);
        props = new HashMap<>();
        if (b >= 0 && s.endsWith("]")) {
            for (String kv : s.substring(b + 1, s.length() - 1).split(",")) {
                int e = kv.indexOf('=');
                if (e > 0) {
                    props.put(kv.substring(0, e), kv.substring(e + 1));
                }
            }
        }
        air = name.equals("air") || name.equals("cave_air") || name.equals("void_air") || name.equals("structure_void");
        fluid = name.equals("water") || name.equals("lava") || name.equals("bubble_column");
        replaceable = air || fluid || is("short_grass", "grass", "tall_grass", "fern", "large_fern", "dead_bush",
                "seagrass", "tall_seagrass", "vine", "glow_lichen", "light", "structure_void", "fire", "soul_fire")
                || (name.equals("snow") && "1".equals(props.getOrDefault("layers", "1")));
        gravity = is("sand", "red_sand", "gravel", "suspicious_sand", "suspicious_gravel", "anvil", "chipped_anvil",
                "damaged_anvil", "dragon_egg") || name.endsWith("_concrete_powder");
        upperHalf = "upper".equals(props.get("half")) && !name.endsWith("_stairs") && !name.endsWith("_trapdoor")
                || "head".equals(props.get("part")) && name.endsWith("_bed");
        boolean noCollision = air || fluid || replaceable || name.endsWith("torch") || name.endsWith("_sign")
                || name.endsWith("_banner") || name.endsWith("_button") || name.endsWith("pressure_plate")
                || name.endsWith("rail") || name.endsWith("_sapling") || name.endsWith("_carpet")
                || is("redstone_wire", "lever", "tripwire", "tripwire_hook", "cobweb", "sugar_cane", "wheat", "carrots",
                "potatoes", "beetroots", "sweet_berry_bush", "dandelion", "poppy", "blue_orchid", "allium", "azure_bluet",
                "red_tulip", "orange_tulip", "white_tulip", "pink_tulip", "oxeye_daisy", "cornflower", "lily_of_the_valley",
                "torchflower", "wither_rose", "sunflower", "lilac", "rose_bush", "peony", "brown_mushroom", "red_mushroom",
                "moss_carpet", "nether_portal", "kelp", "kelp_plant", "pink_petals", "hanging_roots", "spore_blossom");
        collides = !noCollision;
        fullCube = collides && !(name.endsWith("_stairs") || name.endsWith("_slab") || name.endsWith("_wall")
                || name.endsWith("_fence") || name.endsWith("_fence_gate") || name.endsWith("_pane") || name.endsWith("_bars")
                || name.endsWith("_door") || name.endsWith("_trapdoor") || name.endsWith("lantern") || name.endsWith("chain")
                || name.endsWith("candle") || name.endsWith("_bed") || name.equals("ladder") || name.equals("snow")
                || name.endsWith("_rod") || name.equals("bell") || name.endsWith("cauldron") || name.equals("lectern")
                || name.equals("campfire") || name.equals("soul_campfire") || name.equals("anvil") || name.equals("flower_pot")
                || name.startsWith("potted_") || name.endsWith("_head") || name.endsWith("_skull") || name.equals("cake")
                || name.equals("scaffolding") || name.equals("composter") || name.equals("grindstone") || name.equals("chest")
                || name.equals("trapped_chest") || name.equals("ender_chest") || name.equals("lily_pad") || name.equals("dirt_path")
                || name.equals("farmland") || name.equals("pointed_dripstone") || name.equals("end_rod") || name.contains("amethyst_bud")
                || name.equals("amethyst_cluster") || name.equals("cactus") || name.equals("bamboo"));
        needs = computeNeeds();
    }

    private boolean is(String... names) {
        for (String n : names) {
            if (name.equals(n)) {
                return true;
            }
        }
        return false;
    }

    private static int[] dir(String facing) {
        return switch (facing == null ? "" : facing) {
            case "north" -> new int[]{0, 0, -1};
            case "south" -> new int[]{0, 0, 1};
            case "east" -> new int[]{1, 0, 0};
            case "west" -> new int[]{-1, 0, 0};
            case "up" -> new int[]{0, 1, 0};
            case "down" -> new int[]{0, -1, 0};
            default -> null;
        };
    }

    private static int[] neg(int[] d) {
        return d == null ? null : new int[]{-d[0], -d[1], -d[2]};
    }

    private static final int[] BELOW = {0, -1, 0}, ABOVE = {0, 1, 0};

    private int[] computeNeeds() {
        if (air || fluid) {
            return null;
        }
        String facing = props.get("facing");
        // hung on the block behind it (the "facing" side points away from the wall)
        if (name.endsWith("wall_torch") || name.endsWith("_wall_banner") || name.endsWith("_wall_sign")
                || name.endsWith("_wall_hanging_sign") || name.equals("ladder") || name.endsWith("_wall_head")
                || name.endsWith("_wall_skull") || name.equals("tripwire_hook") || name.endsWith("_wall_fan")) {
            return neg(dir(facing));
        }
        if (name.equals("cocoa")) {
            return dir(facing);
        }
        if (name.endsWith("_button") || name.equals("lever") || name.equals("grindstone")) {
            String face = props.getOrDefault("face", "wall");
            return face.equals("floor") ? BELOW : face.equals("ceiling") ? ABOVE : neg(dir(facing));
        }
        if (name.equals("bell")) {
            String a = props.getOrDefault("attachment", "floor");
            return a.equals("floor") ? BELOW : a.equals("ceiling") ? ABOVE : neg(dir(facing));
        }
        if (name.endsWith("lantern")) {
            return "true".equals(props.get("hanging")) ? ABOVE : BELOW;
        }
        if (name.equals("pointed_dripstone")) {
            return "down".equals(props.get("vertical_direction")) ? ABOVE : BELOW;
        }
        if (name.equals("vine") || name.equals("glow_lichen")) {
            for (String side : new String[]{"north", "south", "east", "west"}) {
                if ("true".equals(props.get(side))) {
                    return dir(side);
                }
            }
            return "true".equals(props.get("up")) ? ABOVE : null;
        }
        if (name.endsWith("_hanging_sign") || name.equals("hanging_roots") || name.equals("spore_blossom")) {
            return ABOVE;
        }
        // stand on the block below
        if (name.equals("torch") || name.equals("soul_torch") || name.equals("redstone_torch") || name.endsWith("_carpet")
                || name.endsWith("pressure_plate") || name.endsWith("rail") || name.equals("redstone_wire")
                || name.equals("repeater") || name.equals("comparator") || (name.endsWith("_door") && !upperHalf)
                || name.endsWith("_sapling") || name.endsWith("candle") || name.endsWith("_banner") || name.endsWith("_sign")
                || name.equals("snow") || name.equals("sugar_cane") || name.equals("cactus") || name.equals("bamboo")
                || name.equals("lily_pad") || name.equals("cake") || name.equals("flower_pot") || name.startsWith("potted_")
                || name.equals("sweet_berry_bush") || name.equals("wheat") || name.equals("carrots") || name.equals("potatoes")
                || name.equals("beetroots") || name.equals("pink_petals")
                || (!collides && !replaceable && !name.endsWith("torch") && !name.equals("tripwire") && !name.equals("cobweb")
                && !name.equals("nether_portal"))) {
            return BELOW;
        }
        if (name.equals("short_grass") || name.equals("fern") || name.equals("tall_grass") || name.equals("large_fern")
                || name.equals("dead_bush")) {
            return upperHalf ? null : BELOW;
        }
        return null;
    }

    /** A block you can click against to place another (not air, liquid, or plants/snow that get replaced). */
    public boolean support() {
        return !replaceable;
    }

    @Override
    public String toString() {
        return name;
    }
}
