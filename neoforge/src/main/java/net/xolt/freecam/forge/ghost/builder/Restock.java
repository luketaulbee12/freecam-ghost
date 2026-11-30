package net.xolt.freecam.forge.ghost.builder;

import net.minecraft.client.Minecraft;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.core.BlockPos;
import net.minecraft.world.entity.player.Inventory;
import net.minecraft.world.inventory.AbstractContainerMenu;
import net.minecraft.world.inventory.ClickType;
import net.minecraft.world.inventory.Slot;
import net.minecraft.world.item.DiggerItem;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.item.SwordItem;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.block.state.properties.BedPart;
import net.minecraft.world.level.block.state.properties.BlockStateProperties;
import net.minecraft.world.level.block.state.properties.DoubleBlockHalf;
import net.xolt.freecam.forge.ghost.plan.BuildIndex;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Survival restocking from supply chests: decides what to take (what the lowest unfinished layers need, up to
 * the free inventory slots) and what to put away (anything the rest of the build doesn't use), then does it one
 * shift-click per tick in the open chest, like a player would.
 */
final class Restock {
    private static final Minecraft MC = Minecraft.getInstance();

    /** Items we looked for in every supply chest and didn't find (so we stop walking back for them). */
    static final Set<Item> unavailable = new HashSet<>();

    private final Map<Item, Integer> want;
    private final Set<Item> keep;
    private int clicks;

    private Restock(Map<Item, Integer> want, Set<Item> keep) {
        this.want = want;
        this.keep = keep;
    }

    static Item itemFor(BlockState s) {
        if (s.isAir() || (s.hasProperty(BlockStateProperties.DOUBLE_BLOCK_HALF)
                && s.getValue(BlockStateProperties.DOUBLE_BLOCK_HALF) == DoubleBlockHalf.UPPER)
                || (s.hasProperty(BlockStateProperties.BED_PART) && s.getValue(BlockStateProperties.BED_PART) == BedPart.HEAD)) {
            return Items.AIR;
        }
        return s.getBlock().asItem();
    }

    /** Plan a visit: what the build still needs (lowest layers first) that fits in our free slots. */
    static Restock plan(LiveIndex live, LocalPlayer player) {
        // remaining work, lowest first
        List<int[]> rows = new ArrayList<>();   // {y, entry}
        live.idx.forEachPending(BuildIndex.mask(BuildIndex.PLACE, BuildIndex.WAIT, BuildIndex.UNKNOWN, BuildIndex.SKIP),
                i -> rows.add(new int[]{live.positions[i].getY(), i}));
        rows.sort((a, b) -> Integer.compare(a[0], b[0]));
        Set<Item> keep = new HashSet<>();
        Map<Item, Integer> stillNeeded = new HashMap<>();
        for (int[] r : rows) {
            Item it = itemFor(live.targets[r[1]]);
            if (it != Items.AIR) {
                keep.add(it);
                stillNeeded.merge(it, 1, Integer::sum);
            }
        }
        Inventory inv = player.getInventory();
        int free = 0;
        Map<Item, Integer> have = new HashMap<>();
        for (int s = 0; s < 36; s++) {
            ItemStack st = inv.getItem(s);
            if (st.isEmpty()) {
                free++;
            } else {
                have.merge(st.getItem(), st.getCount(), Integer::sum);
                if (!keep.contains(st.getItem()) && !isTool(st) && !st.is(Items.DIRT)) {
                    free++; // will be put away
                }
            }
        }
        free = Math.max(0, free - 1); // leave one slot for whatever we dig up
        Map<Item, Integer> want = new HashMap<>();
        int stacks = 0;
        // scaffold dirt first: two stacks' worth (pillars, bridges, support chains)
        int dirt = have.getOrDefault(Items.DIRT, 0);
        if (dirt < 128 && !unavailable.contains(Items.DIRT) && free >= 2) {
            want.put(Items.DIRT, 128 - dirt);
            stacks += (128 - dirt + 63) / 64;
        }
        Map<Item, Integer> counted = new HashMap<>();
        for (int[] r : rows) {
            Item it = itemFor(live.targets[r[1]]);
            if (it == Items.AIR || unavailable.contains(it)) {
                continue;
            }
            int c = counted.merge(it, 1, Integer::sum);
            if (c <= have.getOrDefault(it, 0)) {
                continue; // already carrying enough for this one
            }
            int w = want.merge(it, 1, Integer::sum);
            if ((w - 1) % it.getDefaultMaxStackSize() == 0) {
                if (++stacks > free) {
                    want.merge(it, -1, Integer::sum);
                    break;
                }
            }
        }
        want.values().removeIf(v -> v <= 0);
        return new Restock(want, keep);
    }

    static boolean isTool(ItemStack st) {
        return st.getItem() instanceof DiggerItem || st.getItem() instanceof SwordItem || st.is(Items.SHEARS);
    }

    boolean wantsAnything() {
        return !want.isEmpty();
    }

    /**
     * One click in the open container. Returns true when finished (nothing left to move). Put-aways first, then
     * takes; items wanted but absent from the chest are remembered as unavailable when the visit ends.
     */
    boolean step(LocalPlayer player) {
        AbstractContainerMenu menu = player.containerMenu;
        if (menu == player.inventoryMenu || ++clicks > 200) {
            return true;
        }
        // 1. put away what the build doesn't need
        for (Slot slot : menu.slots) {
            if (slot.container instanceof Inventory && slot.getContainerSlot() < 36 && slot.hasItem()) {
                ItemStack st = slot.getItem();
                if (!keep.contains(st.getItem()) && !isTool(st) && !st.is(Items.DIRT)) {
                    MC.gameMode.handleInventoryMouseClick(menu.containerId, slot.index, 0, ClickType.QUICK_MOVE, player);
                    return false;
                }
            }
        }
        // 2. take what we want (whole stacks; the chest is the store, overshooting a little is fine)
        for (Slot slot : menu.slots) {
            if (!(slot.container instanceof Inventory) && slot.hasItem()) {
                ItemStack st = slot.getItem();
                Integer w = want.get(st.getItem());
                if (w != null && w > 0) {
                    if (!hasRoom(player.getInventory(), st)) {
                        return true; // full
                    }
                    want.put(st.getItem(), w - st.getCount());
                    MC.gameMode.handleInventoryMouseClick(menu.containerId, slot.index, 0, ClickType.QUICK_MOVE, player);
                    return false;
                }
            }
        }
        return true;
    }

    /** Call when the visit ends: anything still wanted wasn't in this chest. */
    void finish(boolean lastChest) {
        if (lastChest) {
            for (Map.Entry<Item, Integer> e : want.entrySet()) {
                if (e.getValue() > 0) {
                    unavailable.add(e.getKey());
                }
            }
        }
    }

    Set<Item> stillWanted() {
        Set<Item> out = new HashSet<>();
        want.forEach((k, v) -> {
            if (v > 0) {
                out.add(k);
            }
        });
        return out;
    }

    private static boolean hasRoom(Inventory inv, ItemStack st) {
        for (int s = 0; s < 36; s++) {
            ItemStack h = inv.getItem(s);
            if (h.isEmpty() || (ItemStack.isSameItemSameComponents(h, st) && h.getCount() < h.getMaxStackSize())) {
                return true;
            }
        }
        return false;
    }

    static BlockPos nearest(List<BlockPos> chests, BlockPos from) {
        BlockPos best = null;
        for (BlockPos c : chests) {
            if (best == null || c.distSqr(from) < best.distSqr(from)) {
                best = c;
            }
        }
        return best;
    }
}
