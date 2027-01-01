package gr.parea.mind.core;

import gr.parea.mind.MindConfig;
import gr.parea.mind.PareaMind;
import gr.parea.mind.ai.LlmClient;
import gr.parea.mind.memory.PersistentMemory;
import gr.parea.mind.memory.SkillLibrary;

import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.Locale;
import java.util.Map;

/** Holds every configured mind. */
public final class MindRegistry {

    private final PareaMind plugin;
    private final MindConfig cfg;
    private final LlmClient llm;
    private final PersistentMemory memory;
    private final SkillLibrary skills;

    private final Map<String, Mind> minds = new LinkedHashMap<>();

    public MindRegistry(PareaMind plugin, MindConfig cfg, LlmClient llm,
                        PersistentMemory memory, SkillLibrary skills) {
        this.plugin = plugin;
        this.cfg = cfg;
        this.llm = llm;
        this.memory = memory;
        this.skills = skills;
        reloadMinds();
    }

    public void reloadMinds() {
        minds.clear();
        for (String name : cfg.personalities().keySet()) {
            if (name.startsWith("default")) continue;
            minds.put(name, new Mind(plugin, cfg, llm, memory, skills, name));
        }
        if (minds.isEmpty()) {
            plugin.getLogger().warning("No minds configured. Add them under 'minds:' in config.yml.");
        }
    }

    public Collection<Mind> minds() {
        return minds.values();
    }

    /** Find a mind by exact name, case-insensitively. */
    public Mind byName(String name) {
        if (name == null) return null;
        Mind direct = minds.get(name);
        if (direct != null) return direct;
        for (Map.Entry<String, Mind> e : minds.entrySet()) {
            if (e.getKey().equalsIgnoreCase(name)) return e.getValue();
        }
        return null;
    }

    /**
     * Which mind is being addressed in a chat line? Null when none.
     *
     * <p>THE BUG THIS CLOSES: this used to look for the whole configured name
     * inside the line. A player typing "pinellopi", "ai_pinelopi" or "AI" was
     * talking to the mind and the mind never heard it — the log showed five
     * lines addressed to it and not one reply. People do not spell a bot's
     * name carefully. So three shapes match now: the full name, the name
     * without its leading tag, and the bare name with one character of slack.
     */
    public Mind addressedIn(String message) {
        if (message == null) return null;
        // Underscores, dashes, dots and spaces are noise in a chat line:
        // "AI_pinellopi", "ai-pinellopi" and "ai pinellopi" are one name.
        String flat = message.toLowerCase(Locale.ROOT).replaceAll("[_\\-.\\s]", "");

        for (Map.Entry<String, Mind> e : minds.entrySet()) {
            String key = e.getKey().toLowerCase(Locale.ROOT).replaceAll("[_\\-.\\s]", "");
            if (flat.contains(key)) return e.getValue();

            // "ai_pinellopi" -> "pinellopi": the name without its leading tag.
            String bare = key.replaceFirst("^(ai|bot|npc)", "");
            if (bare.length() >= 4 && flat.contains(bare)) return e.getValue();

            // One character of slack, because "pinelopi" is what a human types.
            if (bare.length() >= 5 && nearMiss(flat, bare)) return e.getValue();
        }
        return null;
    }

    /** True when the bare name appears in the line with at most one typo. */
    private boolean nearMiss(String flat, String bare) {
        for (int i = 0; i + bare.length() <= flat.length(); i++) {
            if (oneEditAway(flat.substring(i, i + bare.length()), bare)) return true;
        }
        return false;
    }

    /** True when a and b are the same length and differ by at most one letter. */
    private boolean oneEditAway(String a, String b) {
        if (a.length() != b.length()) return false;
        int edits = 0;
        for (int i = 0; i < a.length(); i++) {
            if (a.charAt(i) != b.charAt(i) && ++edits > 1) return false;
        }
        return true;
    }

    public String names() {
        return minds.isEmpty() ? "(none)" : String.join(", ", minds.keySet());
    }
}
