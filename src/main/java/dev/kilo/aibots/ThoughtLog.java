package dev.kilo.aibots;

import com.google.gson.JsonObject;
import org.bukkit.Bukkit;
import org.bukkit.Location;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.util.List;

/** 把每次 LLM 思考追加到 plugins/AIBots/thoughts.jsonl，供 BotViewer 插件读取展示。 */
public final class ThoughtLog {
    private static final int MAX_LINES = 300;

    private ThoughtLog() {}

    public static synchronized void record(String bot, String trigger, String heard,
                                           String reply, String reasoning, String error, Location loc) {
        try {
            JsonObject o = new JsonObject();
            o.addProperty("ts", System.currentTimeMillis());
            o.addProperty("bot", bot);
            o.addProperty("trigger", trigger);
            o.addProperty("heard", cut(heard, 800));
            if (reply != null) o.addProperty("reply", cut(reply, 600));
            if (reasoning != null) o.addProperty("reasoning", cut(reasoning, 1800));
            if (error != null) o.addProperty("error", cut(error, 300));
            if (loc != null) {
                o.addProperty("x", loc.getBlockX());
                o.addProperty("y", loc.getBlockY());
                o.addProperty("z", loc.getBlockZ());
            }
            Path dir = Bukkit.getPluginManager().getPlugin("AIBots").getDataFolder().toPath();
            Files.createDirectories(dir);
            Path file = dir.resolve("thoughts.jsonl");
            Files.writeString(file, o + "\n", StandardCharsets.UTF_8,
                    StandardOpenOption.CREATE, StandardOpenOption.APPEND);
            trim(file);
        } catch (Throwable t) {
            Bukkit.getLogger().warning("[AIBots] thought log failed: " + t.getMessage());
        }
    }

    private static void trim(Path file) throws IOException {
        List<String> lines = Files.readAllLines(file, StandardCharsets.UTF_8);
        if (lines.size() <= MAX_LINES) return;
        List<String> keep = lines.subList(lines.size() - MAX_LINES / 2, lines.size());
        Files.write(file, String.join("\n", keep).getBytes(StandardCharsets.UTF_8));
    }

    private static String cut(String s, int max) {
        if (s == null) return "";
        return s.length() <= max ? s : s.substring(0, max) + "…";
    }
}
