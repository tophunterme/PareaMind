package gr.parea.mind;

import gr.parea.mind.ai.LlmClient;
import gr.parea.mind.chat.ChatListener;
import gr.parea.mind.command.MindCommand;
import gr.parea.mind.core.Mind;
import gr.parea.mind.core.MindRegistry;
import gr.parea.mind.memory.PersistentMemory;
import gr.parea.mind.memory.SkillLibrary;

import org.bukkit.Bukkit;
import org.bukkit.plugin.java.JavaPlugin;
import org.bukkit.scheduler.BukkitTask;

/**
 * PareaMind — autonomous AI minds for real Minecraft clients.
 *
 * <p>Each "mind" is a real player on the server (run in Prism + Fabric + Baritone).
 * The mind issues commands in chat with a prefix ("@goto 100 64 -20") and the
 * client executes them through Baritone. This plugin never touches the client
 * directly — it only talks in chat and reads chat back.
 *
 * <p>Two things run in the background:
 * <ul>
 *   <li>a slow decision cycle per mind (LLM call),</li>
 *   <li>a fast observation cycle (no LLM) that updates the world picture.</li>
 * </ul>
 *
 * <p>A third store sits alongside the memory: the skill library. Memory is what
 * the mind has seen; skills are what it has learned to DO. Both are handed to
 * every mind and both are written back on shutdown.
 */
public final class PareaMind extends JavaPlugin {

    private static PareaMind instance;

    private MindConfig cfg;
    private LlmClient llm;
    private PersistentMemory memory;
    private SkillLibrary skills;
    private MindRegistry registry;

    private BukkitTask decisionTask;

    public static PareaMind get() {
        return instance;
    }

    @Override
    public void onEnable() {
        instance = this;

        saveDefaultConfig();
        cfg = new MindConfig(this);

        if (cfg.apiKeyIsPlaceholder()) {
            getLogger().severe("────────────────────────────────────────────────────");
            getLogger().severe("  PareaMind: no API key set.");
            getLogger().severe("  Edit plugins/PareaMind/config.yml (llm.api-key),");
            getLogger().severe("  then run /pm reload. Free key: console.groq.com/keys");
            getLogger().severe("────────────────────────────────────────────────────");
        }

        llm = new LlmClient(this, cfg);
        memory = new PersistentMemory(this, cfg);
        skills = new SkillLibrary(this, cfg);
        registry = new MindRegistry(this, cfg, llm, memory, skills);

        if (getCommand("pm") != null) {
            MindCommand cmd = new MindCommand(this, cfg, registry, memory);
            getCommand("pm").setExecutor(cmd);
            getCommand("pm").setTabCompleter(cmd);
        }

        Bukkit.getPluginManager().registerEvents(new ChatListener(this, cfg, registry, llm, memory), this);

        startDecisionLoop();

        getLogger().info("PareaMind enabled. Minds: " + registry.names()
                + " | cycle " + cfg.cycleSeconds() + "s");
    }

    @Override
    public void onDisable() {
        if (decisionTask != null) decisionTask.cancel();
        if (skills != null) skills.saveAll();
        if (memory != null) memory.saveAll();
        if (llm != null) llm.shutdown();
        instance = null;
    }

    /**
     * One repeating task drives every mind. Each mind decides on its own
     * schedule, so a slow model for one never delays the other.
     */
    private void startDecisionLoop() {
        long ticks = Math.max(20L, cfg.observeSeconds() * 20L);

        decisionTask = Bukkit.getScheduler().runTaskTimer(this, () -> {
            long now = System.currentTimeMillis();
            for (Mind mind : registry.minds()) {
                try {
                    if (mind.shouldDecide(now)) {
                        mind.decide(now);
                    } else {
                        mind.observe();
                    }
                } catch (Throwable t) {
                    getLogger().warning("Mind '" + mind.name() + "' cycle failed: " + t.getMessage());
                }
            }
        }, 100L, ticks);
    }

    /** Restart the loop after a config reload. */
    public void restartLoop() {
        if (decisionTask != null) decisionTask.cancel();
        startDecisionLoop();
    }

    public MindConfig cfg() { return cfg; }
    public LlmClient llm() { return llm; }
    public PersistentMemory memory() { return memory; }
    public SkillLibrary skills() { return skills; }
    public MindRegistry registry() { return registry; }

    public void reloadEverything() {
        reloadConfig();
        cfg.load();
        registry.reloadMinds();
        restartLoop();
        getLogger().info("PareaMind reloaded.");
    }
}
