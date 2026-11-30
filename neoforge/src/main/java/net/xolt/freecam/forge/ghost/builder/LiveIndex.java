package net.xolt.freecam.forge.ghost.builder;

import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.core.BlockPos;
import net.minecraft.world.level.block.state.BlockState;
import net.xolt.freecam.forge.ghost.plan.BuildIndex;
import net.xolt.freecam.forge.ghost.plan.Schematic;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * The auto-builder's view of a blueprint: a {@link BuildIndex} (blocks by section, cached status) over the
 * blueprint's entries, classified against the live world with Minecraft's own rules. Built once when a build
 * starts; after that only sections near the player (and a few in rotation) are re-checked each tick.
 */
final class LiveIndex {
    final BuildIndex idx;
    final BlockState[] targets;          // per entry
    final BlockPos[] positions;          // per entry (immutable, for Task/BlockPos APIs)
    private final Map<BlockPos, Integer> byPos;
    private final BlockPos.MutableBlockPos scratch = new BlockPos.MutableBlockPos();

    interface Rules {
        /** null = nothing to do; TRUE = dig; FALSE = place (same contract as AutoBuilder.classify). */
        Boolean classify(ClientLevel level, BlockPos pos, BlockState target);

        boolean ready(ClientLevel level, BlockPos pos, BlockState target);

        boolean unbreakable(ClientLevel level, BlockPos pos);
    }

    LiveIndex(Map<BlockPos, BlockState> blocks) {
        Schematic s = new Schematic();
        List<BlockState> states = new ArrayList<>();
        Map<BlockState, Integer> sid = new HashMap<>();
        positions = new BlockPos[blocks.size()];
        int k = 0;
        for (Map.Entry<BlockPos, BlockState> e : blocks.entrySet()) {
            Integer id = sid.get(e.getValue());
            if (id == null) {
                id = states.size();
                states.add(e.getValue());
                sid.put(e.getValue(), id);
                s.stateId(e.getValue().toString() + "#" + id); // palette string only used for traits/materials
            }
            BlockPos p = e.getKey();
            s.add(p.getX(), p.getY(), p.getZ(), id);
            positions[k++] = p.immutable();
        }
        idx = new BuildIndex(s, 0, 0, 0);
        targets = new BlockState[idx.n];
        byPos = new HashMap<>(idx.n * 2);
        for (int i = 0; i < idx.n; i++) {
            targets[i] = states.get(idx.state[i]);
            byPos.put(positions[i], i);
        }
    }

    int indexOf(BlockPos p) {
        Integer i = byPos.get(p);
        return i == null ? -1 : i;
    }

    BuildIndex.Classifier classifier(ClientLevel level, Rules rules, Map<BlockPos, String> skipped) {
        return i -> {
            BlockPos p = positions[i];
            if (skipped.containsKey(p)) {
                return BuildIndex.SKIP;
            }
            if (!level.isLoaded(p)) {
                return BuildIndex.UNKNOWN;
            }
            Boolean dig = rules.classify(level, p, targets[i]);
            if (dig == null) {
                return BuildIndex.DONE;
            }
            if (dig) {
                return rules.unbreakable(level, p) ? BuildIndex.SKIP : BuildIndex.DIG;
            }
            return rules.ready(level, p, targets[i]) ? BuildIndex.PLACE : BuildIndex.WAIT;
        };
    }
}
