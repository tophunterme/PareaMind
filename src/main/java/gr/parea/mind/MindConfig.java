package gr.parea.mind;

import org.bukkit.configuration.ConfigurationSection;
import org.bukkit.configuration.file.FileConfiguration;
import org.bukkit.plugin.java.JavaPlugin;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** Typed view over config.yml. */
public final class MindConfig {

    private final JavaPlugin plugin;
    private FileConfiguration raw;

    private String baseUrl, apiKey, model;
    private int timeoutSeconds, maxTokens;
    private double temperature;

    private int cycleSeconds, observeSeconds, maxCommandsPerCycle;
    private boolean autonomousWhenAlone;
    private int sleepFromHour, sleepToHour;

    private String commandPrefix, sayPrefix;
    private boolean respondToPlayers;
    private int cooldownSeconds;
    private boolean showCommandsInChat;

    private boolean collapseDuplicates;
    private int maxLinesPerCategory, contextLines;

    private List<String> blockedCommands;
    private double maxWanderDistance;

    private final Map<String, String> personalities = new LinkedHashMap<>();

    public MindConfig(JavaPlugin plugin) {
        this.plugin = plugin;
        load();
    }

    public void load() {
        plugin.reloadConfig();
        raw = plugin.getConfig();

        baseUrl = raw.getString("llm.base-url", "https://api.groq.com/openai/v1");
        apiKey = raw.getString("llm.api-key", "");
        model = raw.getString("llm.model", "openai/gpt-oss-20b");
        timeoutSeconds = raw.getInt("llm.timeout-seconds", 40);
        maxTokens = raw.getInt("llm.max-tokens", 500);
        temperature = raw.getDouble("llm.temperature", 0.8);

        cycleSeconds = Math.max(15, raw.getInt("brain.cycle-seconds", 45));
        observeSeconds = Math.max(3, raw.getInt("brain.observe-seconds", 10));
        maxCommandsPerCycle = Math.max(1, raw.getInt("brain.max-commands-per-cycle", 2));
        autonomousWhenAlone = raw.getBoolean("brain.autonomous-when-alone", true);
        sleepFromHour = raw.getInt("brain.sleep-from-hour", 2);
        sleepToHour = raw.getInt("brain.sleep-to-hour", 6);

        commandPrefix = raw.getString("chat.command-prefix", "@");
        sayPrefix = raw.getString("chat.say-prefix", "");
        respondToPlayers = raw.getBoolean("chat.respond-to-players", true);
        cooldownSeconds = Math.max(0, raw.getInt("chat.cooldown-seconds", 8));

        collapseDuplicates = raw.getBoolean("memory.collapse-duplicates", true);
        maxLinesPerCategory = raw.getInt("memory.max-lines-per-category", 0);
        contextLines = Math.max(5, raw.getInt("memory.context-lines", 40));

        blockedCommands = new ArrayList<>(raw.getStringList("limits.blocked-commands"));
        maxWanderDistance = raw.getDouble("limits.max-wander-distance", 300);

        personalities.clear();
        ConfigurationSection sec = raw.getConfigurationSection("minds");
        if (sec != null) {
            for (String key : sec.getKeys(false)) {
                String p = sec.getString(key + ".personality");
                if (p != null && !p.isBlank()) personalities.put(key, p.trim());
            }
        }
    }

    public String personalityFor(String mind) {
        return personalities.getOrDefault(mind,
                "You are an independent AI player on a small Minecraft server. "
              + "You are openly an AI. You set your own goals and work on them.");
    }

    public boolean apiKeyIsPlaceholder() {
        return apiKey == null || apiKey.isBlank() || apiKey.contains("PUT-YOUR-KEY");
    }

    /** True when the model must never issue this command. */
    public boolean isBlocked(String command) {
        String c = command.toLowerCase().trim();
        if (c.startsWith("/")) c = c.substring(1);
        if (c.startsWith(commandPrefix)) c = c.substring(commandPrefix.length());
        c = c.trim();
        String root = c.split("\\s+")[0];
        for (String b : blockedCommands) {
            if (root.equalsIgnoreCase(b.trim())) return true;
        }
        return false;
    }

    public boolean withinSleepHours(int hour) {
        if (sleepFromHour < 0 || sleepToHour < 0) return false;
        if (sleepFromHour == sleepToHour) return false;
        if (sleepFromHour < sleepToHour) return hour >= sleepFromHour && hour < sleepToHour;
        return hour >= sleepFromHour || hour < sleepToHour;  // wraps midnight
    }

    public String baseUrl() { return baseUrl; }
    public String apiKey() { return apiKey; }
    public String model() { return model; }
    public int timeoutSeconds() { return timeoutSeconds; }
    public int maxTokens() { return maxTokens; }
    public double temperature() { return temperature; }
    public int cycleSeconds() { return cycleSeconds; }
    public int observeSeconds() { return observeSeconds; }
    public int maxCommandsPerCycle() { return maxCommandsPerCycle; }
    public boolean autonomousWhenAlone() { return autonomousWhenAlone; }
    public String commandPrefix() { return commandPrefix; }
    public String sayPrefix() { return sayPrefix; }
    public boolean respondToPlayers() { return respondToPlayers; }
    public int cooldownSeconds() { return cooldownSeconds; }
    public boolean collapseDuplicates() { return collapseDuplicates; }
    public int maxLinesPerCategory() { return maxLinesPerCategory; }
    public int contextLines() { return contextLines; }
    public double maxWanderDistance() { return maxWanderDistance; }
    public Map<String, String> personalities() { return personalities; }
    public boolean showCommandsInChat() { return showCommandsInChat; }

}
