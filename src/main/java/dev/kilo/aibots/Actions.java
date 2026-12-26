package dev.kilo.aibots;

import org.bukkit.Bukkit;
import org.bukkit.GameMode;
import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.World;
import org.bukkit.block.Block;
import org.bukkit.block.BlockFace;
import org.bukkit.entity.Player;
import org.bukkit.plugin.Plugin;
import org.bukkit.inventory.ItemStack;
import org.bukkit.scheduler.BukkitRunnable;

import java.util.EnumMap;
import java.util.Locale;
import java.util.Map;

/** Executes the "!" actions the LLM emits, against the bot's physical body. */
final class Actions {

    private final Bot bot;

    Actions(Bot bot) {
        this.bot = bot;
    }

    /** @return true if the token was a known action */
    boolean execute(String line) {
        String[] parts = line.trim().split("\\s+");
        if (parts.length == 0 || !parts[0].startsWith("!")) return false;
        String action = parts[0].substring(1).toLowerCase(Locale.ROOT);
        switch (action) {
            case "goto" -> gotoAction(parts);
            case "follow" -> followAction(parts);
            case "stop" -> bot.walker().stop();
            case "craft" -> craft(parts.length > 1 ? parts[1] : "", parts.length > 2 ? num(parts[2]) : 1);
            case "mine" -> mineAction(line);
            case "up" -> upAction(parts);
            case "break" -> breakAction(parts);
            case "build" -> build();
            case "place" -> place(parts.length > 1 ? parts[1] : "");
            case "give" -> give(parts);
            case "drop" -> drop(parts.length > 1 ? parts[1] : "", parts.length > 2 ? num(parts[2]) : 1);
            case "inventory" -> bot.speak("我背包里有：" + bot.inventorySummary());
            case "tp", "teleport" -> tp(parts);
            case "command" -> command(line.substring(line.indexOf(' ') + 1));
            default -> {
                return false;
            }
        }
        return true;
    }

    private void gotoAction(String[] parts) {
        try {
            Location cur = bot.body().location();
            Location target;
            if (parts.length >= 3) {
                int x = Integer.parseInt(parts[1]);
                int z = Integer.parseInt(parts[parts.length - 1]);
                int y = parts.length >= 4 ? Integer.parseInt(parts[2]) : cur.getBlockY();
                target = new Location(cur.getWorld(), x + 0.5, y, z + 0.5);
            } else if (parts.length == 2) {
                Player p = Bukkit.getPlayerExact(parts[1]);
                if (p == null) {
                    bot.speak("找不到叫 " + parts[1] + " 的人，走不过去。");
                    return;
                }
                target = p.getLocation();
            } else {
                bot.speak("用法：!goto <x> <z> 或 !goto <玩家>");
                return;
            }
            bot.walker().walkTo(target);
        } catch (NumberFormatException e) {
            bot.speak("这坐标我看不懂。");
        }
    }

    private void followAction(String[] parts) {
        if (parts.length < 2) return;
        Player p = Bukkit.getPlayerExact(parts[1]);
        if (p == null || !p.isOnline()) {
            bot.speak("现在看不到 " + parts[1] + "。");
            return;
        }
        bot.walker().follow(p);
        bot.speak("跟着 " + p.getName() + " 走。");
    }

    private void craft(String materialName, int count) {
        Material result = Material.matchMaterial(materialName);
        if (result == null) {
            bot.speak("我不知道怎么合成 " + materialName + "。");
            return;
        }
        boolean creative = bot.settings().gamemode() == GameMode.CREATIVE;
        for (var recipe : recipesFor(result)) {
            Map<Material, Integer> needed = ingredientsOf(recipe);
            if (needed.isEmpty()) continue;
            if (!creative && !bot.hasItems(needed)) continue;
            int batches = creative ? count : Math.min(count, maxBatches(needed));
            if (batches <= 0) continue;
            if (!creative) bot.takeItems(needed, batches);
            ItemStack out = recipe.getResult().clone();
            out.setAmount(Math.min(out.getAmount() * batches, out.getMaxStackSize() * 4));
            bot.giveItem(out);
            bot.speak("合成了 " + describe(out) + "。");
            return;
        }
        bot.speak(creative
                ? ("嗯，不知道 " + pretty(result) + " 的配方。")
                : ("手里的材料合不出 " + pretty(result) + "。背包：" + bot.inventorySummary()));
    }

    private void place(String materialName) {
        BlockFace face = bot.body().bukkit().getTargetBlockFace(5);
        Block against = bot.body().bukkit().getTargetBlockExact(5);
        if (against == null || face == null) {
            bot.speak("够得着的地方没有能贴着放的方块。");
            return;
        }
        Block faceBlock = against.getRelative(face);
        Material mat = Material.matchMaterial(materialName);
        if (mat == null || mat.isAir()) {
            mat = bot.firstPlaceable();
            if (mat == null) {
                bot.speak("我手里没有可放的方块。");
                return;
            }
        }
        if (!faceBlock.getType().isAir()) {
            bot.speak("那儿放不下。");
            return;
        }
        if (bot.settings().gamemode() != GameMode.CREATIVE && !bot.hasItem(mat, 1)) {
            bot.speak("我没有 " + pretty(mat) + "。");
            return;
        }
        bot.swingBodyHand();
        faceBlock.setType(mat);
        if (bot.settings().gamemode() != GameMode.CREATIVE) bot.removeItem(mat, 1);
        bot.speak("放了一块 " + pretty(mat) + "。");
    }

    /**
     * Generic block breaking, like a real player: !break oak_log 4 breaks any
     * matching blocks within reach and pockets the drops. No material = mine
     * whatever the bot is looking at.
     */
    private void breakAction(String[] parts) {
        boolean survival = bot.settings().gamemode() == GameMode.SURVIVAL;
        if (parts.length < 2) {
            Block target = bot.body().bukkit().getTargetBlockExact(5);
            if (target == null || target.getType().isAir()) {
                bot.speak("够得着的地方没东西可挖。");
                return;
            }
            bot.swingBodyHand();
            if (survival) {
                for (ItemStack drop : target.getDrops()) bot.giveItem(drop);
            }
            Material was = target.getType();
            target.setType(Material.AIR);
            bot.speak("敲掉了 " + pretty(was) + "。");
            return;
        }

        Material wanted = matchLoose(parts[1]);
        int max = Math.min(16, parts.length > 2 ? num(parts[2]) : 1);
        if (wanted == null) {
            bot.speak("我不认识 " + parts[1] + " 是啥。");
            return;
        }
        int broken = breakInReach(wanted, max, survival);
        if (broken == 0) {
            walkToAndBreak(wanted, max, survival);
        } else {
            bot.speak("挖到 " + broken + " 个 " + pretty(wanted) + "。背包：" + bot.inventorySummary());
        }
    }

    /**
     * Digs a vertical shaft down from the bot's feet, pocketing stone/ores and
     * any ore exposed in the surrounding wall. The bot physically falls into
     * the hole it digs via Walker's gravity, so this is real survival mining.
     */
    private boolean mining = false;

    private void mineAction(String line) {
        if (mining) {
            bot.speak("已经在往下挖了。");
            return;
        }
        String[] parts = line.trim().split("\\s+");
        int depth = 12;
        if (parts.length >= 2) {
            try {
                depth = Math.max(1, Math.min(40, Integer.parseInt(parts[1])));
            } catch (NumberFormatException e) {
                bot.speak("深度得写数字，比如 !mine 12");
                return;
            }
        }
        boolean survival = bot.settings().gamemode() == GameMode.SURVIVAL;
        Location start = bot.body().location();
        World w = start.getWorld();
        int goalY = Math.max(w.getMinHeight() + 2, start.getBlockY() - depth);
        bot.walker().stop();
        mining = true;
        bot.speak("开始下矿，目标 " + goalY + " 层。");
        Plugin plugin = Bukkit.getPluginManager().getPlugin("AIBots");
        if (plugin == null) {
            mining = false;
            return;
        }
        new BukkitRunnable() {
            int ticks = 0;
            int blocks = 0;
            int ores = 0;
            boolean tunneling = false;
            int tunnelSteps = 0;
            int tunnelDir = 0;
            final int[][] DIRS = {{1, 0}, {-1, 0}, {0, 1}, {0, -1}};

            private void finish(String msg) {
                mining = false;
                cancel();
                if (msg != null) bot.speak(msg);
            }

            /** 到底/撞基岩后转为横向平巷挖矿：沿一个方向平挖 8 格，扫四周矿石 */
            private void tunnelStep(Location cur, World world, int x, int y, int z) {
                if (tunnelSteps == 0) {
                    tunnelDir = (int) (Math.abs(cur.getYaw()) / 90) % 4;
                }
                if (tunnelSteps >= 8) {
                    finish("横着挖了 " + tunnelSteps + " 格矿道，一共 " + blocks + " 块（含 " + ores
                            + " 块矿石）。背包：" + bot.inventorySummary()
                            + " 挖到底了，别再往下 !mine，想上去用 !up。");
                    return;
                }
                int dx = DIRS[tunnelDir][0], dz = DIRS[tunnelDir][1];
                int nx = x + dx, nz = z + dz;
                // 扫前方及上下左右露出来的矿石
                for (int oy = -1; oy <= 1; oy++) {
                    for (int o = -1; o <= 1; o++) {
                        Block b = world.getBlockAt(nx + (o * dz), y + oy, nz + (o * dx));
                        if (isOre(b.getType())) {
                            breakIntoInventory(b, survival);
                            ores++;
                        }
                    }
                }
                Block front = world.getBlockAt(nx, y, nz);
                Material fm = front.getType();
                if (fm == Material.BEDROCK || fm == Material.WATER || fm == Material.LAVA) {
                    finish("矿道前方碰到" + pretty(fm) + "，收工。一共 " + blocks + " 块（含 "
                            + ores + " 块矿石）。背包：" + bot.inventorySummary());
                    return;
                }
                if (fm.isAir()) {
                    bot.body().bukkit().teleport(new Location(world, nx + 0.5, y, nz + 0.5,
                            cur.getYaw(), cur.getPitch()));
                    tunnelSteps++;
                    return;
                }
                breakIntoInventory(front, survival);
                bot.swingBodyHand();
                blocks++;
                bot.body().bukkit().teleport(new Location(world, nx + 0.5, y, nz + 0.5,
                        cur.getYaw(), cur.getPitch()));
                tunnelSteps++;
            }

            @Override
            public void run() {
                ticks += 5;
                if (ticks > 1800 || !bot.body().bukkit().isOnline()) {
                    finish(null);
                    return;
                }
                Location cur = bot.body().location();
                int x = cur.getBlockX(), y = cur.getBlockY(), z = cur.getBlockZ();
                World world = cur.getWorld();
                if (!tunneling && Math.hypot(cur.getX() - start.getX(), cur.getZ() - start.getZ()) > 2.5) {
                    finish("走开了，先停下挖矿。");
                    return;
                }
                if (tunneling) {
                    tunnelStep(cur, world, x, y, z);
                    return;
                }
                if (y <= goalY) {
                    tunneling = true;
                    bot.speak("到目标层了，横着挖条矿道找矿。");
                    return;
                }
                // 顺手挖同层侧壁露出来的矿石
                for (int ox = -1; ox <= 1; ox++) {
                    for (int oz = -1; oz <= 1; oz++) {
                        if (ox == 0 && oz == 0) continue;
                        Block b = world.getBlockAt(x + ox, y, z + oz);
                        if (isOre(b.getType())) {
                            breakIntoInventory(b, survival);
                            ores++;
                        }
                    }
                }
                Block below = world.getBlockAt(x, y - 1, z);
                Material bm = below.getType();
                if (bm == Material.BEDROCK || bm == Material.WATER || bm == Material.LAVA) {
                    // 到底了不傻停，改为横向平巷找矿，避免反复 !mine 撞基岩死循环
                    tunneling = true;
                    bot.speak("脚下碰到" + pretty(bm) + "，改横着挖条矿道找矿。");
                    return;
                }
                if (bm.isAir()) {
                    descendOne(cur, world, x, y, z);
                    return;
                }
                breakIntoInventory(below, survival);
                bot.swingBodyHand();
                blocks++;
                descendOne(cur, world, x, y, z);
            }
        }.runTaskTimer(plugin, 5L, 5L);
    }

    /**
     * 逐格下沉：Paper 26.3 上假人的 onGround 反射失效，直接 move(0,-1,0) 会带出
     * 向下速度变成自由落体，来不及逐格挖；用 teleport 清零速度、稳稳下一格。
     */
    private void descendOne(Location cur, World world, int x, int y, int z) {
        bot.body().bukkit().teleport(new Location(world, x + 0.5, y - 1, z + 0.5,
                cur.getYaw(), cur.getPitch()));
    }

    private boolean climbing = false;

    /** !up [格数]：竖直往上爬，挖掉头顶、脚下垫方块，从矿井回到地表。 */
    private void upAction(String[] parts) {
        if (climbing || mining) {
            bot.speak("正在挖矿或往上爬，等一下。");
            return;
        }
        int steps = 40;
        if (parts.length >= 2) {
            try {
                steps = Math.max(1, Math.min(80, Integer.parseInt(parts[1])));
            } catch (NumberFormatException e) {
                bot.speak("高度得写数字，比如 !up 40");
                return;
            }
        }
        boolean survival = bot.settings().gamemode() == GameMode.SURVIVAL;
        Location start = bot.body().location();
        World world = start.getWorld();
        int goalY = Math.min(world.getMaxHeight() - 3, start.getBlockY() + steps);
        bot.walker().stop();
        climbing = true;
        bot.speak("往上爬，目标 " + goalY + " 层。");
        Plugin plugin = Bukkit.getPluginManager().getPlugin("AIBots");
        if (plugin == null) {
            climbing = false;
            return;
        }
        new BukkitRunnable() {
            int ticks = 0;
            int climbed = 0;

            private void finish(String msg) {
                climbing = false;
                cancel();
                if (msg != null) bot.speak(msg);
            }

            @Override
            public void run() {
                ticks += 5;
                if (ticks > 900 || !bot.body().bukkit().isOnline()) {
                    finish(null);
                    return;
                }
                Location cur = bot.body().location();
                int x = cur.getBlockX(), y = cur.getBlockY(), z = cur.getBlockZ();
                World w = cur.getWorld();
                if (y >= goalY) {
                    finish("爬到 " + y + " 层了，上来啦。背包：" + bot.inventorySummary());
                    return;
                }
                Block above = w.getBlockAt(x, y + 1, z);
                Material am = above.getType();
                if (am == Material.BEDROCK) {
                    finish("头顶是基岩，换个位置再 !up。");
                    return;
                }
                if (!am.isAir()) {
                    breakIntoInventory(above, survival);
                    bot.swingBodyHand();
                }
                Block below = w.getBlockAt(x, y - 1, z);
                if (below.getType().isAir()) {
                    Material pad = bot.firstPlaceable();
                    if (pad != null) {
                        below.setType(pad);
                        if (survival) bot.removeItem(pad, 1);
                    }
                }
                bot.body().bukkit().teleport(new Location(w, x + 0.5, y + 1, z + 0.5,
                        cur.getYaw(), cur.getPitch()));
                climbed++;
            }
        }.runTaskTimer(plugin, 5L, 5L);
    }

    private static boolean isOre(Material m) {
        return m.name().endsWith("_ORE");
    }

    private void breakIntoInventory(Block b, boolean survival) {
        if (survival) {
            for (ItemStack drop : b.getDrops()) bot.giveItem(drop);
        }
        b.setType(Material.AIR);
    }

    /** Breaks matching blocks within the bot's immediate reach (the original 9x9x5 box). */
    private int breakInReach(Material wanted, int max, boolean survival) {
        return breakInReachAt(bot.body().location(), wanted, max, survival);
    }

    private int breakInReachAt(Location base, Material wanted, int max, boolean survival) {
        World w = base.getWorld();
        int broken = 0;
        outer:
        for (int dy = -1; dy <= 3; dy++) {
            for (int dx = -4; dx <= 4; dx++) {
                for (int dz = -4; dz <= 4; dz++) {
                    Block b = w.getBlockAt(base.getBlockX() + dx, base.getBlockY() + dy, base.getBlockZ() + dz);
                    if (b.getType() != wanted) continue;
                    bot.swingBodyHand();
                    if (survival) {
                        for (ItemStack drop : b.getDrops()) bot.giveItem(drop);
                    }
                    b.setType(Material.AIR);
                    if (++broken >= max) break outer;
                }
            }
        }
        return broken;
    }

    /**
     * Nothing in reach: find the closest matching block within 16 blocks, walk to a
     * standable spot beside it, then break it. Keeps the bot from standing still and
     * repeating "!break" forever when the tree is just a couple of blocks away.
     */
    private void walkToAndBreak(Material wanted, int max, boolean survival) {
        Location base = bot.body().location();
        World w = base.getWorld();
        int R = 16;
        Block best = null;
        double bestD = Double.MAX_VALUE;
        for (int dy = -3; dy <= 4; dy++) {
            for (int dx = -R; dx <= R; dx++) {
                for (int dz = -R; dz <= R; dz++) {
                    Block b = w.getBlockAt(base.getBlockX() + dx, base.getBlockY() + dy, base.getBlockZ() + dz);
                    if (b.getType() != wanted) continue;
                    double d = dx * dx + dz * dz + dy * dy * 4.0;
                    if (d < bestD) { bestD = d; best = b; }
                }
            }
        }
        if (best == null) {
            bot.speak("附近没找到 " + pretty(wanted) + "，得再走远点看看。");
            return;
        }
        Location stand = findStandSpot(best, w, base);
        if (stand == null) {
            bot.speak("看见了 " + pretty(wanted) + "，但旁边找不到能站的地方。");
            return;
        }
        final Location standLoc = stand;
        final Material target = wanted;
        bot.speak("够不着 " + pretty(wanted) + "，走过去挖。");
        bot.walker().walkTo(standLoc);
        Plugin plugin = Bukkit.getPluginManager().getPlugin("AIBots");
        if (plugin == null) return;
        new BukkitRunnable() {
            int ticks = 0;

            @Override
            public void run() {
                ticks += 5;
                Location cur = bot.body().location();
                double horiz = Math.hypot(cur.getX() - standLoc.getX(), cur.getZ() - standLoc.getZ());
                boolean arrived = horiz < 1.2 && Math.abs(cur.getY() - standLoc.getY()) < 2.5;
                if (arrived || ticks > 300) {
                    cancel();
                    int broke = breakInReachAt(cur, target, max, survival);
                    if (broke == 0) broke = breakInReachAt(standLoc, target, max, survival);
                    if (broke > 0) {
                        bot.speak("挖到 " + broke + " 个 " + pretty(target) + "。背包：" + bot.inventorySummary());
                    } else {
                        bot.speak("走到 " + pretty(target) + " 旁边了，但没挖动。");
                    }
                    return;
                }
                if (ticks > 20 && !bot.walker().isBusy()) {
                    cancel();
                    bot.speak("找不到通往 " + pretty(target) + " 的路。");
                }
            }
        }.runTaskTimer(plugin, 5L, 5L);
    }

    /**
     * Finds any standable spot from which {@link #breakInReach} can reach the target.
     * The old version only tried the 4 orthogonally adjacent columns with a solid floor
     * right underneath, so trees on slopes or inside leaf canopies made the bot repeat
     * "can't find a spot to stand next to it" forever without ever getting a log.
     */
    private static Location findStandSpot(Block target, World w, Location from) {
        int tx = target.getX(), ty = target.getY(), tz = target.getZ();
        Location best = null;
        double bestScore = Double.MAX_VALUE;
        for (int dx = -4; dx <= 4; dx++) {
            for (int dz = -4; dz <= 4; dz++) {
                for (int fy = ty - 3; fy <= ty + 1; fy++) {
                    int x = tx + dx, z = tz + dz;
                    if (x == tx && z == tz && fy == ty) continue; // never stand inside the log
                    int relY = ty - fy; // target height relative to feet
                    if (relY < -1 || relY > 3) continue; // must lie in breakInReach's dy -1..3 box
                    if (!walkable(w, x, fy, z)) continue;
                    boolean supported = isSupport(w.getBlockAt(x, fy - 1, z).getType());
                    double distFrom = Math.hypot(x + 0.5 - from.getX(), z + 0.5 - from.getZ())
                            + Math.abs(fy - from.getY()) * 0.5;
                    // Strongly prefer hugging the trunk so small walking overshoot stays in reach
                    double score = distFrom + Math.hypot(dx, dz) * 3.0 + (supported ? 0 : 12);
                    if (score < bestScore) {
                        bestScore = score;
                        best = new Location(w, x + 0.5, fy, z + 0.5);
                    }
                }
            }
        }
        return best;
    }

    /** Leaves and tall grass are clearable for the bot, not solid walls. */
    private static boolean passable(Material m) {
        return !m.isSolid() || m.name().endsWith("_LEAVES") || m.name().endsWith("_GRASS");
    }

    private static boolean walkable(World w, int x, int y, int z) {
        return passable(w.getBlockAt(x, y, z).getType())
                && passable(w.getBlockAt(x, y + 1, z).getType())
                && passable(w.getBlockAt(x, y + 2, z).getType());
    }

    private static boolean isSupport(Material m) {
        return m.isSolid() && !m.name().endsWith("_LEAVES") && !m.name().endsWith("_GRASS");
    }

    /**
     * Builds a 3x3 shelter (2-high walls with a doorway + roof) out of carried blocks.
     * Works on uneven / forested terrain by treating leaves as clearable and allowing
     * per-column ground heights; if the current spot has no room, walk to the closest
     * buildable clearing within 12 blocks and build there instead of idling on "!build".
     */
    private void build() {
        Material m = bot.firstPlaceable();
        if (m == null) {
            bot.speak("这儿盖不了，没方块可用。背包：" + bot.inventorySummary());
            return;
        }
        Location feet = bot.body().location();
        World w = feet.getWorld();
        int bx = feet.getBlockX(), by = feet.getBlockY(), bz = feet.getBlockZ();

        int direct = tryBuildShelter(w, bx, by, bz, m);
        if (direct >= 6) {
            bot.speak("搭了个小避难所（" + direct + " 块）。背包：" + bot.inventorySummary());
            return;
        }

        Location target = findBuildSpot(w, bx, by, bz, 12, m);
        if (target == null) {
            bot.speak(direct > 0
                    ? "搭了个小避难所（" + direct + " 块）。背包：" + bot.inventorySummary()
                    : "这儿盖不了，周围没空地。");
            return;
        }
        final Location spot = target;
        bot.speak("这儿太挤，找块空地再盖。");
        bot.walker().walkTo(spot);
        Plugin plugin = Bukkit.getPluginManager().getPlugin("AIBots");
        if (plugin == null) return;
        new BukkitRunnable() {
            int ticks = 0;

            @Override
            public void run() {
                ticks += 5;
                Location cur = bot.body().location();
                double horiz = Math.hypot(cur.getX() - spot.getX(), cur.getZ() - spot.getZ());
                boolean arrived = horiz < 3.5 || !bot.walker().isBusy();
                if (!arrived && ticks < 200) return;
                cancel();
                Material mat = bot.firstPlaceable();
                if (mat == null) {
                    bot.speak("到了，但方块不够盖了。");
                    return;
                }
                int n = tryBuildShelter(w, spot.getBlockX(), spot.getBlockY(), spot.getBlockZ(), mat);
                if (n < 6) {
                    n += tryBuildShelter(w, cur.getBlockX(), cur.getBlockY(), cur.getBlockZ(), mat);
                }
                bot.speak(n > 0
                        ? "搭了个小避难所（" + n + " 块）。背包：" + bot.inventorySummary()
                        : "这儿盖不了，没空地或没方块。");
            }
        }.runTaskTimer(plugin, 5L, 5L);
    }

    /** 3x3 walls (2 tall, one doorway) + flat roof; returns the number of blocks placed. */
    private int tryBuildShelter(World w, int cx, int cy, int cz, Material m) {
        boolean survival = bot.settings().gamemode() == GameMode.SURVIVAL;
        int[][] ring = {{-1, -1}, {0, -1}, {1, -1}, {-1, 0}, {1, 0}, {-1, 1}, {0, 1}, {1, 1}};
        int placed = 0;
        for (int dy = 0; dy <= 1; dy++) {
            for (int[] off : ring) {
                if (dy == 1 && off[0] == 0 && off[1] == 1) continue; // doorway
                if (placeIfFree(w, cx + off[0], cy + dy, cz + off[1], m, survival)) placed++;
            }
        }
        for (int dx = -1; dx <= 1; dx++)
            for (int dz = -1; dz <= 1; dz++)
                if (placeIfFree(w, cx + dx, cy + 2, cz + dz, m, survival)) placed++;
        return placed;
    }

    private boolean placeIfFree(World w, int x, int y, int z, Material m, boolean survival) {
        Block spot = w.getBlockAt(x, y, z);
        Material cur = spot.getType();
        // Air or leaves/tall grass are clearable; solid blocks are not overwritten.
        if (!cur.isAir() && !cur.name().endsWith("_LEAVES") && !cur.name().endsWith("_GRASS")) return false;
        boolean supported = hasSupport(spot);
        if (!supported) return false;
        bot.swingBodyHand();
        spot.setType(m);
        if (survival) bot.removeItem(m, 1);
        return true;
    }

    /** A block can be placed if ground is solid within 2 blocks below or a neighbour is solid. */
    private static boolean hasSupport(Block spot) {
        for (int d = 1; d <= 2; d++)
            if (spot.getRelative(BlockFace.DOWN, d).getType().isSolid()) return true;
        for (BlockFace f : new BlockFace[]{BlockFace.NORTH, BlockFace.SOUTH, BlockFace.EAST, BlockFace.WEST})
            if (spot.getRelative(f).getType().isSolid()) return true;
        return false;
    }

    /** Finds the nearest center with >= 8 placeable shelter slots, scanning small height offsets. */
    private static Location findBuildSpot(World w, int bx, int by, int bz, int R, Material m) {
        Location best = null;
        double bestD = Double.MAX_VALUE;
        int[][] ring = {{-1, -1}, {0, -1}, {1, -1}, {-1, 0}, {1, 0}, {-1, 1}, {0, 1}, {1, 1}};
        for (int dx = -R; dx <= R; dx++) {
            for (int dz = -R; dz <= R; dz++) {
                int d2 = dx * dx + dz * dz;
                if (d2 >= bestD) continue;
                int cx = bx + dx, cz = bz + dz;
                for (int cy = Math.max(w.getMinHeight() + 2, by - 2);
                     cy <= Math.min(w.getMaxHeight() - 4, by + 2); cy++) {
                    int n = 0;
                    for (int dy = 0; dy <= 1; dy++)
                        for (int[] off : ring) {
                            if (dy == 1 && off[0] == 0 && off[1] == 1) continue;
                            if (canPlace(w, cx + off[0], cy + dy, cz + off[1])) n++;
                        }
                    for (int ox = -1; ox <= 1; ox++)
                        for (int oz = -1; oz <= 1; oz++)
                            if (canPlace(w, cx + ox, cy + 2, cz + oz)) n++;
                    if (n >= 8) {
                        best = new Location(w, cx + 0.5, cy, cz + 0.5);
                        bestD = d2;
                        break;
                    }
                }
            }
        }
        return best;
    }

    private static boolean canPlace(World w, int x, int y, int z) {
        Material t = w.getBlockAt(x, y, z).getType();
        return (t.isAir() || t.name().endsWith("_LEAVES") || t.name().endsWith("_GRASS"))
                && hasSupport(w.getBlockAt(x, y, z));
    }

    /** Loose name matching: "log" matches OAK_LOG/SPRUCE_LOG/etc. */
    private Material matchLoose(String token) {
        Material m = Material.matchMaterial(token);
        if (m != null) return m;
        String t = token.toUpperCase(Locale.ROOT);
        for (Material mat : Material.values()) {
            if (mat.isBlock() && mat.name().contains(t)) return mat;
        }
        return null;
    }

    private void give(String[] parts) {
        if (parts.length < 3) return;
        Player p = Bukkit.getPlayerExact(parts[1]);
        Material m = Material.matchMaterial(parts[2]);
        if (p == null || m == null) {
            bot.speak("找不到这个玩家或物品。");
            return;
        }
        int amount = parts.length > 3 ? num(parts[3]) : 1;
        if (bot.settings().gamemode() != GameMode.CREATIVE && !bot.hasItem(m, amount)) {
            bot.speak("手里不够 " + amount + " 个 " + pretty(m) + "。背包：" + bot.inventorySummary());
            return;
        }
        if (bot.settings().gamemode() != GameMode.CREATIVE) bot.removeItem(m, amount);
        p.getInventory().addItem(new ItemStack(m, Math.min(amount, m.getMaxStackSize())));
        bot.speak("给了 " + p.getName() + " " + amount + " 个 " + pretty(m) + "。");
    }

    private void drop(String materialName, int count) {
        Material m = Material.matchMaterial(materialName);
        if (m == null) return;
        if (bot.settings().gamemode() != GameMode.CREATIVE) {
            if (!bot.hasItem(m, count)) return;
            bot.removeItem(m, count);
        }
        Location loc = bot.body().location().add(0, 1, 0);
        bot.body().bukkit().getWorld().dropItemNaturally(loc, new ItemStack(m, count));
        bot.speak("丢了 " + count + " 个 " + pretty(m) + "。");
    }

    private void tp(String[] parts) {
        if (!bot.settings().allowCommands()) {
            bot.speak("不让我用命令，不能传送。");
            return;
        }
        if (parts.length < 2) return;
        try {
            Location cur = bot.body().location();
            Location target;
            Player p = Bukkit.getPlayerExact(parts[1]);
            if (p != null && p.isOnline()) {
                target = p.getLocation();
            } else if (parts.length >= 4) {
                target = new Location(cur.getWorld(), Double.parseDouble(parts[1]),
                        Double.parseDouble(parts[2]), Double.parseDouble(parts[3]));
            } else if (parts.length == 3) {
                target = new Location(cur.getWorld(), Double.parseDouble(parts[1]),
                        cur.getBlockY(), Double.parseDouble(parts[2]));
            } else {
                bot.speak("用法：!tp <x> <y> <z> 或 !tp <玩家>");
                return;
            }
            bot.walker().stop();
            bot.teleport(target);
            bot.speak("传送到 " + target.getBlockX() + " " + target.getBlockY() + " " + target.getBlockZ() + "。");
        } catch (NumberFormatException e) {
            bot.speak("这坐标我看不懂。");
        }
    }

    private void command(String cmd) {
        if (!bot.settings().allowCommands()) {
            bot.speak("不让我用命令。");
            return;
        }
        Bukkit.dispatchCommand(Bukkit.getConsoleSender(), cmd);
        bot.speak("好了。");
    }

    // ---------- helpers ----------

    private java.util.List<org.bukkit.inventory.Recipe> recipesFor(Material result) {
        java.util.List<org.bukkit.inventory.Recipe> out = new java.util.ArrayList<>();
        for (var it = Bukkit.recipeIterator(); it.hasNext(); ) {
            var r = it.next();
            if (r.getResult().getType() == result
                    && (r instanceof org.bukkit.inventory.ShapedRecipe || r instanceof org.bukkit.inventory.ShapelessRecipe)) {
                out.add(r);
            }
        }
        return out;
    }

    private Map<Material, Integer> ingredientsOf(org.bukkit.inventory.Recipe recipe) {
        Map<Material, Integer> needed = new EnumMap<>(Material.class);
        if (recipe instanceof org.bukkit.inventory.ShapedRecipe shaped) {
            for (var choice : shaped.getChoiceMap().values()) {
                addChoice(needed, choice);
            }
        } else if (recipe instanceof org.bukkit.inventory.ShapelessRecipe shapeless) {
            for (var choice : shapeless.getChoiceList()) {
                addChoice(needed, choice);
            }
        }
        return needed;
    }

    private void addChoice(Map<Material, Integer> needed, org.bukkit.inventory.RecipeChoice choice) {
        if (choice instanceof org.bukkit.inventory.RecipeChoice.MaterialChoice mc) {
            for (Material m : mc.getChoices()) {
                if (!m.isAir()) {
                    needed.merge(m, 1, Integer::sum);
                    break; // one unit per recipe slot
                }
            }
        }
    }

    private int maxBatches(Map<Material, Integer> needed) {
        int min = Integer.MAX_VALUE;
        for (var e : needed.entrySet()) {
            min = Math.min(min, bot.count(e.getKey()) / e.getValue());
        }
        return min == Integer.MAX_VALUE ? 0 : min;
    }

    private int num(String s) {
        try {
            return Math.max(1, Integer.parseInt(s));
        } catch (NumberFormatException e) {
            return 1;
        }
    }

    private static final Map<String, String> CN_NAMES = Map.ofEntries(
            Map.entry("oak_log", "橡木原木"), Map.entry("spruce_log", "云杉原木"),
            Map.entry("birch_log", "白桦原木"), Map.entry("dark_oak_log", "深色橡木原木"),
            Map.entry("oak_planks", "橡木木板"), Map.entry("spruce_planks", "云杉木板"),
            Map.entry("birch_planks", "白桦木板"), Map.entry("stick", "木棍"),
            Map.entry("stone", "石头"), Map.entry("cobblestone", "圆石"),
            Map.entry("dirt", "泥土"), Map.entry("grass_block", "草方块"),
            Map.entry("coal_ore", "煤矿"), Map.entry("iron_ore", "铁矿"),
            Map.entry("copper_ore", "铜矿"), Map.entry("gold_ore", "金矿"),
            Map.entry("diamond_ore", "钻石矿"), Map.entry("redstone_ore", "红石矿"),
            Map.entry("emerald_ore", "绿宝石矿"), Map.entry("lapis_ore", "青金石矿"),
            Map.entry("coal", "煤炭"), Map.entry("raw_iron", "粗铁"),
            Map.entry("raw_copper", "粗铜"), Map.entry("raw_gold", "粗金"),
            Map.entry("diamond", "钻石"), Map.entry("iron_ingot", "铁锭"),
            Map.entry("crafting_table", "工作台"), Map.entry("furnace", "熔炉"),
            Map.entry("wooden_pickaxe", "木镐"), Map.entry("stone_pickaxe", "石镐"),
            Map.entry("iron_pickaxe", "铁镐"), Map.entry("wooden_axe", "木斧"),
            Map.entry("stone_axe", "石斧"), Map.entry("wooden_sword", "木剑"),
            Map.entry("stone_sword", "石剑"), Map.entry("torch", "火把"),
            Map.entry("sand", "沙子"), Map.entry("gravel", "沙砾"),
            Map.entry("oak_leaves", "橡树树叶"), Map.entry("water", "水"),
            Map.entry("lava", "岩浆"), Map.entry("bedrock", "基岩"),
            Map.entry("apple", "苹果"), Map.entry("bread", "面包"),
            Map.entry("raw_beef", "生牛肉"), Map.entry("cooked_beef", "熟牛肉"),
            Map.entry("wool", "羊毛"), Map.entry("white_wool", "白色羊毛"));

    static String pretty(Material m) {
        String key = m.name().toLowerCase(Locale.ROOT);
        return CN_NAMES.getOrDefault(key, key.replace('_', ' '));
    }

    private String describe(ItemStack stack) {
        return stack.getAmount() + "x " + pretty(stack.getType());
    }
}
