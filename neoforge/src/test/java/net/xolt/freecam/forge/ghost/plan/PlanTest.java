package net.xolt.freecam.forge.ghost.plan;

import org.junit.jupiter.api.Test;

import java.nio.file.Path;
import java.nio.file.Paths;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Build-planning tests on real builds: two castles and a 1:1 cathedral (from Build Studio), each as a
 * structure-only schematic plus the terrain it stands on.
 */
class PlanTest {
    static Path res(String name) throws Exception {
        return Paths.get(PlanTest.class.getResource("/builds/" + name).toURI());
    }

    // ------------------------------------------------------------------ reading

    @Test
    void readsSchematics() throws Exception {
        for (String b : new String[]{"norman_castle", "rock_castle", "st_nikolai"}) {
            Schematic s = Schematic.read(res(b + "_building.schem"));
            Schematic t = Schematic.read(res(b + "_terrain.schem"));
            assertEquals("sponge v2", s.format);
            assertTrue(s.size > 10_000, b + " has blocks");
            assertTrue(t.size > 10_000, b + " has terrain");
            for (String p : s.palette) {
                assertFalse(Schematic.isAir(p), "air is dropped");
                assertTrue(p.startsWith("minecraft:"), p);
            }
            System.out.printf("%s: %,d build blocks, %,d terrain blocks, %d block states%n", b, s.size, t.size, s.palette.size());
        }
    }

    // ------------------------------------------------------------------ traits

    @Test
    void traitsKnowWhatHangsOnWhat() {
        assertEquals(-1, Traits.of("minecraft:wall_torch[facing=east]").needs[0], "wall torch hangs on the block behind (west)");
        assertEquals(1, Traits.of("minecraft:ladder[facing=west]").needs[0]);
        assertEquals(-1, Traits.of("minecraft:torch").needs[1], "standing torch needs the block below");
        assertEquals(1, Traits.of("minecraft:lantern[hanging=true]").needs[1]);
        assertEquals(-1, Traits.of("minecraft:lantern[hanging=false]").needs[1]);
        assertEquals(-1, Traits.of("minecraft:oak_door[facing=north,half=lower,hinge=left,open=false]").needs[1]);
        assertTrue(Traits.of("minecraft:oak_door[facing=north,half=upper,hinge=left,open=false]").upperHalf);
        assertFalse(Traits.of("minecraft:oak_stairs[facing=north,half=top,shape=straight]").upperHalf, "stairs' half isn't a door half");
        assertTrue(Traits.of("minecraft:gravel").gravity);
        assertTrue(Traits.of("minecraft:red_wall_banner[facing=south]").needs[2] == -1, "wall banner hangs on the block north");
        assertEquals(1, Traits.of("minecraft:bell[attachment=ceiling,facing=north]").needs[1]);
        assertNull(Traits.of("minecraft:stone_bricks").needs);
        assertTrue(Traits.of("minecraft:short_grass").replaceable);
        assertFalse(Traits.of("minecraft:stone_brick_slab[type=bottom]").fullCube);
        assertTrue(Traits.of("minecraft:stone_brick_slab[type=bottom]").collides);
        assertFalse(Traits.of("minecraft:torch").collides);
        assertEquals(-1, Traits.of("minecraft:vine[east=false,north=true,south=false,up=false,west=false]").needs[2]);
    }

    // ------------------------------------------------------------------ index scaling

    @Test
    void indexHandlesTheWholeCathedralWithTerrain() throws Exception {
        Schematic t = Schematic.read(res("st_nikolai_terrain.schem"));
        Schematic s = Schematic.read(res("st_nikolai_building.schem"));
        // the whole thing as one blueprint: ~1.6M blocks
        Schematic all = new Schematic();
        for (Schematic part : new Schematic[]{t, s}) {
            for (int i = 0; i < part.size; i++) {
                all.add(part.x[i], part.y[i], part.z[i], all.stateId(part.palette.get(part.state[i])));
            }
        }
        long t0 = System.nanoTime();
        BuildIndex idx = new BuildIndex(all, 0, 0, 0);
        long build = System.nanoTime() - t0;
        BuildIndex.Classifier c = i -> (byte) ((i % 7 == 0) ? BuildIndex.PLACE : BuildIndex.DONE);
        t0 = System.nanoTime();
        idx.refreshAll(c);
        long full = System.nanoTime() - t0;
        // a tick's worth: refresh around the player + 4 sections in rotation, then look for work in reach
        t0 = System.nanoTime();
        int ticks = 2000;
        int[] found = {0};
        for (int k = 0; k < ticks; k++) {
            int px = 20 + (k * 7) % 180, pz = 20 + (k * 13) % 140, py = 46 + (k % 40);
            idx.refreshNear(px, py, pz, 7, c);
            idx.refreshSome(4, c);
            idx.forEachNear(px, py + 1, pz, 6, BuildIndex.mask(BuildIndex.PLACE, BuildIndex.DIG), i -> found[0]++);
        }
        long perTick = (System.nanoTime() - t0) / ticks;
        System.out.printf("cathedral+terrain: %,d blocks in %,d sections; index %.0f ms, full refresh %.0f ms, "
                        + "per tick %.3f ms (found %,d)%n", idx.n, idx.sections().length, build / 1e6, full / 1e6, perTick / 1e6, found[0]);
        assertEquals(all.size, idx.n);
        assertTrue(perTick < 2_000_000, "a tick's index work must stay well under 2 ms (was " + perTick / 1e6 + " ms)");
    }

    // ------------------------------------------------------------------ full simulated builds

    private SimBuilder simulate(String build) throws Exception {
        Schematic t = Schematic.read(res(build + "_terrain.schem"));
        Schematic s = Schematic.read(res(build + "_building.schem"));
        int[] bt = t.bounds(), bs = s.bounds();
        int minX = Math.min(bt[0], bs[0]) - 8, minY = Math.min(bt[1], bs[1]), minZ = Math.min(bt[2], bs[2]) - 8;
        int maxX = Math.max(bt[3], bs[3]) + 8, maxY = Math.max(bt[4], bs[4]) + 8, maxZ = Math.max(bt[5], bs[5]) + 8;
        SimWorld w = new SimWorld(minX, minY, minZ, maxX - minX + 1, maxY - minY + 1, maxZ - minZ + 1);
        w.load(t, 0, 0, 0);
        BuildIndex idx = new BuildIndex(s, 0, 0, 0);
        w.indexBuild(idx);
        // start standing on the ground at the build's south-west corner
        int sx = bs[0] - 4, sz = bs[2] - 4, sy = maxY;
        while (sy > minY + 1 && !w.traits(sx, sy - 1, sz).collides) {
            sy--;
        }
        SimBuilder bot = new SimBuilder(w, idx, sx, sy, sz);
        long t0 = System.nanoTime();
        boolean done = bot.run(20_000_000L);
        System.out.printf("%s: %s in %.1f s, all built: %s%n", build, bot.report(), (System.nanoTime() - t0) / 1e9, done);
        bot.violations.stream().limit(10).forEach(v -> System.out.println("  violation: " + v));
        bot.examples.forEach(e -> System.out.println("  " + e));
        return bot;
    }

    private void assertBuilt(SimBuilder bot) {
        assertBuilt(bot, 0.999);
    }

    private void assertBuilt(SimBuilder bot, double minShare) {
        assertTrue(bot.violations.isEmpty(), "survival rules broken: " + bot.violations.stream().limit(5).toList());
        long skipped = bot.skippedWhy.values().stream().mapToLong(Integer::longValue).sum();
        double built = bot.placed / (double) (bot.placed + skipped);
        assertTrue(built >= minShare, String.format("built %.3f%% - skipped %s", built * 100, bot.skippedWhy));
        assertTrue(bot.scaffolds.size() <= 20, "scaffolding left behind: " + bot.scaffolds.size());
    }

    @Test
    void buildsTheNormanCastle() throws Exception {
        assertBuilt(simulate("norman_castle"));
    }

    @Test
    void buildsTheCastleOnTheRock() throws Exception {
        // part terraforming: rock fill packed into carved cliff faces, some cells only reachable by digging in
        assertBuilt(simulate("rock_castle"), 0.998);
    }

    @Test
    void buildsTheCathedral() throws Exception {
        assertBuilt(simulate("st_nikolai"));
    }
}
