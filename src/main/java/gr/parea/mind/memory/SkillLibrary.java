package gr.parea.mind.memory;

import gr.parea.mind.MindConfig;

import org.bukkit.configuration.ConfigurationSection;
import org.bukkit.configuration.file.YamlConfiguration;
import org.bukkit.plugin.java.JavaPlugin;

import java.io.File;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * The mind's skill library — the Voyager idea, in the shape this plugin can use.
 *
 * <p>Voyager learns by writing code and keeping every program that passed its
 * own critic. We do not have a frontier model writing JavaScript, and we do not
 * need one: our "program" is the ladder the code already executes. So a skill
 * here is a NAMED, ORDERED LIST OF COMMANDS that has actually worked —
 *
 * <pre>
 *   wooden_pickaxe
 *     needs  oak log x3
 *     steps  @mine oak_log | !craft oak_planks | !craft stick | !craft wooden_pickaxe
 *     worked 3   failed 0
 * </pre>
 *
 * <p>Once a skill is in here the mind does not ask the model how to make a
 * pickaxe again. It reads the steps and runs them. That is the whole gain: the
 * model stops being asked the questions we already know the answers to, the
 * prompt shrinks, and the knowledge stops being re-derived from scratch every
 * sixty seconds and lost on every death.
 *
 * <p>Unlike {@link PersistentMemory} this is NOT a list of prose lines that
 * expire: the store is keyed by skill name, the steps are kept exactly as they
 * were run, and nothing is dropped for being old. A skill leaves only when it
 * is proven wrong — {@link #markFailed} retires it after two failed runs — or
 * when it is superseded.
 */
public final class SkillLibrary {

    /** A skill the mind can run. */
    public static final class Skill {
        public String name;
        /** What it costs, in plain words, for the prompt ("oak log x3"). */
        public String needs;
        /** The commands, in order. Each is a full "@mine oak_log" / "!craft stick". */
        public List<String> steps = new ArrayList<>();
        /** How many times this ran to completion. */
        public int worked;
        /** How many times it ran and the goal was still not met. */
        public int failed;
        /** Last time it worked, epoch millis. */
        public long lastWorked;

        public boolean isRetired() {
            return failed >= RETIRE_AFTER_FAILURES;
        }
    }

    /** Two failed runs and a skill is not trusted any more. */
    public static final int RETIRE_AFTER_FAILURES = 2;

    /** Never let the library run away; the ones that work are kept (see {@link #prune}). */
    private static final int MAX_SKILLS_PER_MIND = 40;

    private final JavaPlugin plugin;
    private final File dir;

    private final Map<String, MindSkills> files = new LinkedHashMap<>();

    public SkillLibrary(JavaPlugin plugin, MindConfig cfg) {
        this.plugin = plugin;
        this.dir = new File(plugin.getDataFolder(), "skills");
        if (!dir.exists()) dir.mkdirs();
    }

    /** One mind's skills, loaded once and held in memory. */
    private static final class MindSkills {
        final File file;
        final YamlConfiguration yml;
        /** name -> skill, insertion ordered. */
        final LinkedHashMap<String, Skill> skills = new LinkedHashMap<>();
        boolean dirty = false;

        MindSkills(File file, YamlConfiguration yml) {
            this.file = file;
            this.yml = yml;
        }
    }

    private MindSkills fileFor(String mind) {
        return files.computeIfAbsent(mind, m -> {
            File f = new File(dir, m + ".yml");
            YamlConfiguration y = f.exists()
                    ? YamlConfiguration.loadConfiguration(f)
                    : new YamlConfiguration();
            if (!y.isSet("created")) y.set("created", LocalDate.now().toString());

            MindSkills ms = new MindSkills(f, y);

            ConfigurationSection root = y.getConfigurationSection("skills");
            if (root != null) {
                for (String name : root.getKeys(false)) {
                    ConfigurationSection s = root.getConfigurationSection(name);
                    if (s == null) continue;

                    Skill sk = new Skill();
                    sk.name = name;
                    sk.needs = s.getString("needs", "");
                    sk.steps = new ArrayList<>(s.getStringList("steps"));
                    sk.worked = s.getInt("worked", 0);
                    sk.failed = s.getInt("failed", 0);
                    sk.lastWorked = s.getLong("last-worked", 0L);
                    if (!sk.steps.isEmpty()) ms.skills.put(name, sk);
                }
            }
            return ms;
        });
    }

    /** Every skill this mind knows, trusted ones first. */
    public List<Skill> all(String mind) {
        List<Skill> out = new ArrayList<>(fileFor(mind).skills.values());
        out.removeIf(Skill::isRetired);
        return out;
    }

    /** One skill by name, or null. */
    public Skill get(String mind, String name) {
        if (name == null) return null;
        Skill s = fileFor(mind).skills.get(name);
        return (s == null || s.isRetired()) ? null : s;
    }

    /**
     * Find the skill that matches a goal, by name first and then by a word
     * overlap — the cheap stand-in for Voyager's embedding lookup. No vector
     * database, no second model call, and it runs in microseconds.
     */
    public Skill findFor(String mind, String goal) {
        if (goal == null || goal.isBlank()) return null;
        String g = goal.toLowerCase().trim();

        MindSkills ms = fileFor(mind);
        Skill best = null;
        int bestScore = 0;

        for (Skill s : ms.skills.values()) {
            if (s.isRetired()) continue;

            int score = 0;
            String n = s.name.toLowerCase();
            if (g.contains(n)) score += 100;                      // exact phrase wins
            for (String word : n.split("[_\\s]+")) {
                if (word.length() >= 4 && g.contains(word)) score += 10;
            }
            if (score > bestScore) { bestScore = score; best = s; }
        }
        return bestScore > 0 ? best : null;
    }

    /**
     * Record a skill that ran all the way through.
     *
     * <p>Same name and same steps seen again only bumps the counter — the
     * "collapse repetitions" rule from {@link PersistentMemory}, applied where
     * it protects knowledge instead of discarding it.
     */
    public void learn(String mind, String name, String needs, List<String> steps) {
        if (name == null || name.isBlank() || steps == null || steps.isEmpty()) return;

        String key = normalise(name);
        MindSkills ms = fileFor(mind);
        Skill existing = ms.skills.get(key);

        if (existing != null && existing.steps.equals(steps)) {
            existing.worked++;
            existing.failed = 0;
            existing.lastWorked = System.currentTimeMillis();
            ms.dirty = true;
            plugin.getLogger().info("skill: " + key + " worked again (x" + existing.worked + ")");
            return;
        }

        Skill sk = new Skill();
        sk.name = key;
        sk.needs = needs == null ? "" : needs;
        sk.steps = new ArrayList<>(steps);
        sk.worked = 1;
        sk.failed = 0;
        sk.lastWorked = System.currentTimeMillis();

        ms.skills.put(key, sk);
        ms.dirty = true;
        prune(ms);
        plugin.getLogger().info("skill: learned " + key + " — " + steps.size()
                + " steps: " + String.join(" | ", steps));
    }

    /** A skill ran and the goal was still not met. Two of those and it is retired. */
    public void markFailed(String mind, String name) {
        if (name == null) return;
        Skill s = fileFor(mind).skills.get(normalise(name));
        if (s == null) return;
        s.failed++;
        s.worked = Math.max(0, s.worked - 1);
        fileFor(mind).dirty = true;
        plugin.getLogger().info("skill: " + s.name + " failed (" + s.failed + "/"
                + RETIRE_AFTER_FAILURES + ")"
                + (s.isRetired() ? " — retired, the mind will work it out again" : ""));
    }

    /** Forget a skill outright (a bad ladder, a renamed item). */
    public boolean forget(String mind, String name) {
        MindSkills ms = fileFor(mind);
        boolean gone = ms.skills.remove(normalise(name)) != null;
        if (gone) ms.dirty = true;
        return gone;
    }

    /**
     * Drop retired skills when the library gets big, keeping the ones with a
     * record of working. This is the opposite of the memory's "drop the oldest":
     * a skill that works is never thrown away for being old.
     */
    private void prune(MindSkills ms) {
        ms.skills.values().removeIf(Skill::isRetired);
        if (ms.skills.size() <= MAX_SKILLS_PER_MIND) return;

        List<Skill> byValue = new ArrayList<>(ms.skills.values());
        byValue.sort(Comparator.comparingInt((Skill s) -> s.worked).reversed());
        List<Skill> keep = new ArrayList<>(byValue.subList(0, MAX_SKILLS_PER_MIND));
        ms.skills.values().removeIf(s -> !keep.contains(s));
        plugin.getLogger().info("skill: pruned to " + MAX_SKILLS_PER_MIND + " best-run skills");
    }

    /** The library as a prompt block. Compact: one line per skill, steps included. */
    public String digest(String mind) {
        MindSkills ms = fileFor(mind);
        StringBuilder sb = new StringBuilder();

        for (Skill s : ms.skills.values()) {
            if (s.isRetired()) continue;
            sb.append("  - ").append(s.name);
            if (!s.needs.isBlank()) sb.append(" (needs ").append(s.needs).append(")");
            if (s.worked > 1) sb.append(" [worked x").append(s.worked).append("]");
            sb.append(": ").append(String.join(" -> ", s.steps)).append("\n");
        }
        return sb.length() == 0 ? "" : sb.toString();
    }

    /** How many live skills one mind holds. */
    public int size(String mind) {
        int n = 0;
        for (Skill s : fileFor(mind).skills.values()) if (!s.isRetired()) n++;
        return n;
    }

    public void saveAll() {
        for (Map.Entry<String, MindSkills> e : files.entrySet()) save(e.getKey(), e.getValue());
    }

    public void save(String mind) {
        MindSkills ms = files.get(mind);
        if (ms != null) save(mind, ms);
    }

    private void save(String mind, MindSkills ms) {
        if (!ms.dirty) return;
        try {
            ms.yml.set("skills", null);                 // rewrite the whole block
            for (Skill s : ms.skills.values()) {
                String base = "skills." + s.name + ".";
                ms.yml.set(base + "needs", s.needs);
                ms.yml.set(base + "steps", s.steps);
                ms.yml.set(base + "worked", s.worked);
                ms.yml.set(base + "failed", s.failed);
                ms.yml.set(base + "last-worked", s.lastWorked);
            }
            ms.yml.set("updated", LocalDate.now().toString());
            ms.yml.set("total-skills", size(mind));
            ms.yml.save(ms.file);
            ms.dirty = false;

        } catch (Exception ex) {
            plugin.getLogger().warning("Could not save skills for " + mind + ": " + ex.getMessage());
        }
    }

    /** Skill names are YAML keys, so keep them plain: dots and spaces would break the path. */
    private static String normalise(String name) {
        return name.trim().toLowerCase().replaceAll("[^a-z0-9_]+", "_").replaceAll("^_+|_+$", "");
    }
}
