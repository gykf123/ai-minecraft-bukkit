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
            case "mine", "break" -> breakAction(parts);
            case "build" -> build();
            case "place" -> place(parts.length > 1 ? parts[1] : "");
            case "give" -> give(parts);
            case "drop" -> drop(parts.length > 1 ? parts[1] : "", parts.length > 2 ? num(parts[2]) : 1);
            case "inventory" -> bot.speak("I'm carrying: " + bot.inventorySummary());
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
                    bot.speak("I can't find anyone called " + parts[1] + " to walk to.");
                    return;
                }
                target = p.getLocation();
            } else {
                bot.speak("Usage: !goto <x> <z> or !goto <player>");
                return;
            }
            bot.walker().walkTo(target);
        } catch (NumberFormatException e) {
            bot.speak("Those aren't coordinates I understand.");
        }
    }

    private void followAction(String[] parts) {
        if (parts.length < 2) return;
        Player p = Bukkit.getPlayerExact(parts[1]);
        if (p == null || !p.isOnline()) {
            bot.speak("I can't see " + parts[1] + " right now.");
            return;
        }
        bot.walker().follow(p);
        bot.speak("Following " + p.getName() + ".");
    }

    private void craft(String materialName, int count) {
        Material result = Material.matchMaterial(materialName);
        if (result == null) {
            bot.speak("I don't know how to craft " + materialName + ".");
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
            bot.speak("Crafted " + describe(out) + ".");
            return;
        }
        bot.speak(creative
                ? ("Hmm, I don't know a recipe for " + pretty(result) + ".")
                : ("I can't craft " + pretty(result) + " with what I'm carrying: " + bot.inventorySummary()));
    }

    private void place(String materialName) {
        BlockFace face = bot.body().bukkit().getTargetBlockFace(5);
        Block against = bot.body().bukkit().getTargetBlockExact(5);
        if (against == null || face == null) {
            bot.speak("Nothing in reach to place against.");
            return;
        }
        Block faceBlock = against.getRelative(face);
        Material mat = Material.matchMaterial(materialName);
        if (mat == null || mat.isAir()) {
            mat = bot.firstPlaceable();
            if (mat == null) {
                bot.speak("I have no blocks to place.");
                return;
            }
        }
        if (!faceBlock.getType().isAir()) {
            bot.speak("No room there.");
            return;
        }
        if (bot.settings().gamemode() != GameMode.CREATIVE && !bot.hasItem(mat, 1)) {
            bot.speak("I don't have any " + pretty(mat) + ".");
            return;
        }
        bot.swingBodyHand();
        faceBlock.setType(mat);
        if (bot.settings().gamemode() != GameMode.CREATIVE) bot.removeItem(mat, 1);
        bot.speak("Placed " + pretty(mat) + ".");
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
                bot.speak("There's nothing in reach to break.");
                return;
            }
            bot.swingBodyHand();
            if (survival) {
                for (ItemStack drop : target.getDrops()) bot.giveItem(drop);
            }
            Material was = target.getType();
            target.setType(Material.AIR);
            bot.speak("Broke the " + pretty(was) + ".");
            return;
        }

        Material wanted = matchLoose(parts[1]);
        int max = Math.min(16, parts.length > 2 ? num(parts[2]) : 1);
        if (wanted == null) {
            bot.speak("I don't know what a " + parts[1] + " is.");
            return;
        }
        int broken = breakInReach(wanted, max, survival);
        if (broken == 0) {
            walkToAndBreak(wanted, max, survival);
        } else {
            bot.speak("Broke " + broken + "x " + pretty(wanted) + ". Inventory: " + bot.inventorySummary());
        }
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
            bot.speak("No " + pretty(wanted) + " anywhere nearby - I'd have to explore further.");
            return;
        }
        Location stand = findStandSpot(best, w, base);
        if (stand == null) {
            bot.speak("I see " + pretty(wanted) + " but can't find a spot to stand next to it.");
            return;
        }
        final Location standLoc = stand;
        final Material target = wanted;
        bot.speak("No " + pretty(wanted) + " within reach - walking over to it.");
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
                        bot.speak("Broke " + broke + "x " + pretty(target) + ". Inventory: " + bot.inventorySummary());
                    } else {
                        bot.speak("Reached the " + pretty(target) + " but couldn't break it.");
                    }
                    return;
                }
                if (ticks > 20 && !bot.walker().isBusy()) {
                    cancel();
                    bot.speak("I couldn't find a way to the " + pretty(target) + ".");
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
            bot.speak("I can't build here - no blocks to build with. Inventory: " + bot.inventorySummary());
            return;
        }
        Location feet = bot.body().location();
        World w = feet.getWorld();
        int bx = feet.getBlockX(), by = feet.getBlockY(), bz = feet.getBlockZ();

        int direct = tryBuildShelter(w, bx, by, bz, m);
        if (direct >= 6) {
            bot.speak("Built a little shelter (" + direct + " blocks). Inventory: " + bot.inventorySummary());
            return;
        }

        Location target = findBuildSpot(w, bx, by, bz, 12, m);
        if (target == null) {
            bot.speak(direct > 0
                    ? "Built a little shelter (" + direct + " blocks). Inventory: " + bot.inventorySummary()
                    : "I can't build here - no space around me.");
            return;
        }
        final Location spot = target;
        bot.speak("No room right here - walking to a better spot to build.");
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
                    bot.speak("I got there but ran out of blocks to build with.");
                    return;
                }
                int n = tryBuildShelter(w, spot.getBlockX(), spot.getBlockY(), spot.getBlockZ(), mat);
                if (n < 6) {
                    n += tryBuildShelter(w, cur.getBlockX(), cur.getBlockY(), cur.getBlockZ(), mat);
                }
                bot.speak(n > 0
                        ? "Built a little shelter (" + n + " blocks). Inventory: " + bot.inventorySummary()
                        : "I can't build here - no space or nothing to build with.");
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
            bot.speak("Can't find that player or item.");
            return;
        }
        int amount = parts.length > 3 ? num(parts[3]) : 1;
        if (bot.settings().gamemode() != GameMode.CREATIVE && !bot.hasItem(m, amount)) {
            bot.speak("I only wish I had " + amount + "x " + pretty(m) + ". Inventory: " + bot.inventorySummary());
            return;
        }
        if (bot.settings().gamemode() != GameMode.CREATIVE) bot.removeItem(m, amount);
        p.getInventory().addItem(new ItemStack(m, Math.min(amount, m.getMaxStackSize())));
        bot.speak("Gave " + amount + "x " + pretty(m) + " to " + p.getName() + ".");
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
        bot.speak("Dropped " + count + "x " + pretty(m) + ".");
    }

    private void tp(String[] parts) {
        if (!bot.settings().allowCommands()) {
            bot.speak("I'm not allowed to use commands, so no teleporting for me.");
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
                bot.speak("Usage: !tp <x> <y> <z> or !tp <player>");
                return;
            }
            bot.walker().stop();
            bot.teleport(target);
            bot.speak("Teleported to " + target.getBlockX() + " " + target.getBlockY() + " " + target.getBlockZ() + ".");
        } catch (NumberFormatException e) {
            bot.speak("Those aren't coordinates I understand.");
        }
    }

    private void command(String cmd) {
        if (!bot.settings().allowCommands()) {
            bot.speak("I'm not allowed to run commands.");
            return;
        }
        Bukkit.dispatchCommand(Bukkit.getConsoleSender(), cmd);
        bot.speak("Done.");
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

    private String pretty(Material m) {
        return m.name().toLowerCase(Locale.ROOT).replace('_', ' ');
    }

    private String describe(ItemStack stack) {
        return stack.getAmount() + "x " + pretty(stack.getType());
    }
}
