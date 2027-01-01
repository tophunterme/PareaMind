package gr.parea.mind.memory;

import gr.parea.mind.MindConfig;

import org.bukkit.configuration.file.YamlConfiguration;
import org.bukkit.plugin.java.JavaPlugin;

import java.io.File;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Persistent memory, one YAML file per mind, kept forever.
 *
 * <p>Nothing is ever deleted except exact duplicates: the same line seen again
 * increments a counter instead of adding a row. That is what makes the mind
 * "learn" cheaply — repetition is compressed, novel facts stay.
 *
 * <p>Lines are stored as a YAML <b>list</b> of {@code count\u0001text}, never as
 * YAML keys: memory lines contain dots and commas ("iron vein at 3285,110,-1265")
 * and those are illegal in a configuration path.
 *
 * <p>Categories: facts, goals, places, mistakes, lessons, trades, log.
 */
public final class PersistentMemory {

    public static final String FACTS = "facts";
    public static final String GOALS = "goals";
    public static final String PLACES = "places";
    public static final String MISTAKES = "mistakes";
    public static final String LESSONS = "lessons";
    public static final String TRADES = "trades";
    public static final String LOG = "log";

    private static final String[] CATEGORIES = {
            FACTS, GOALS, PLACES, MISTAKES, LESSONS, TRADES, LOG
    };

    /** Separator between the repeat count and the text. Not printable, never in chat. */
    private static final String SEP = "\u0001";

    private final JavaPlugin plugin;
    private final MindConfig cfg;
    private final File dir;

    private final Map<String, MindFile> files = new LinkedHashMap<>();

    public PersistentMemory(JavaPlugin plugin, MindConfig cfg) {
        this.plugin = plugin;
        this.cfg = cfg;
        this.dir = new File(plugin.getDataFolder(), "memory");
        if (!dir.exists()) dir.mkdirs();
    }

    /** One mind's on-disk memory. */
    private static final class MindFile {
        final File file;
        final YamlConfiguration yml;
        /** category -> (line -> count) */
        final Map<String, LinkedHashMap<String, Integer>> data = new LinkedHashMap<>();
        boolean dirty = false;

        MindFile(File file, YamlConfiguration yml) {
            this.file = file;
            this.yml = yml;
        }
    }

    private MindFile fileFor(String mind) {
        return files.computeIfAbsent(mind, m -> {
            File f = new File(dir, m + ".yml");
            YamlConfiguration y = f.exists() ? YamlConfiguration.loadConfiguration(f) : new YamlConfiguration();
            if (!y.isSet("created")) y.set("created", LocalDate.now().toString());

            MindFile mf = new MindFile(f, y);
            for (String cat : CATEGORIES) {
                LinkedHashMap<String, Integer> lines = new LinkedHashMap<>();

                // New format: a list of "count\u0001text".
                List<String> raw = y.getStringList("memory." + cat);
                for (String entry : raw) {
                    int sep = entry.indexOf(SEP);
                    if (sep > 0) {
                        try {
                            int count = Integer.parseInt(entry.substring(0, sep));
                            lines.put(entry.substring(sep + 1), Math.max(1, count));
                            continue;
                        } catch (NumberFormatException ignored) {
                            // fall through to the old-format reader
                        }
                    }
                    // A bare string (very old file) — keep it.
                    if (!entry.isBlank()) lines.put(entry, 1);
                }

                // Old format: each line was a YAML key with the count as its value.
                var legacy = y.getConfigurationSection("memory." + cat);
                if (legacy != null) {
                    for (String key : legacy.getKeys(false)) {
                        if (!lines.containsKey(key)) {
                            lines.put(key, Math.max(1, legacy.getInt(key, 1)));
                        }
                    }
                }

                mf.data.put(cat, lines);
            }
            return mf;
        });
    }

    /**
     * Remember one line.
     *
     * <p>If the same line already exists, its counter goes up instead of a new
     * row — this is the "keep everything, collapse repetitions" rule.
     */
    public void remember(String mind, String category, String line) {
        if (line == null || line.isBlank()) return;
        String clean = line.trim().replaceAll("\\s+", " ").replace(SEP, " ");
        if (clean.length() > 300) clean = clean.substring(0, 300);

        String cat = normalise(category);
        MindFile mf = fileFor(mind);
        LinkedHashMap<String, Integer> lines = mf.data.get(cat);

        lines.merge(clean, 1, Integer::sum);
        mf.dirty = true;

        int cap = cfg.maxLinesPerCategory();
        if (cap > 0 && lines.size() > cap) {
            List<String> keys = new ArrayList<>(lines.keySet());
            int toDrop = lines.size() - cap;
            for (int i = 0; i < toDrop && i < keys.size(); i++) {
                lines.remove(keys.get(i));
            }
        }
    }

    /** All lines of one category, oldest first. */
    public List<String> lines(String mind, String category) {
        return new ArrayList<>(fileFor(mind).data.get(normalise(category)).keySet());
    }

    /** Everything, formatted for the prompt. Capped by config.context-lines. */
    public String digest(String mind) {
        MindFile mf = fileFor(mind);
        StringBuilder sb = new StringBuilder();
        int budget = cfg.contextLines();
        int used = 0;

        for (String cat : CATEGORIES) {
            LinkedHashMap<String, Integer> lines = mf.data.get(cat);
            if (lines == null || lines.isEmpty()) continue;

            sb.append("[").append(cat).append("]\n");
            List<String> keys = new ArrayList<>(lines.keySet());
            int start = Math.max(0, keys.size() - Math.max(1, budget / 3));
            for (int i = start; i < keys.size() && used < budget; i++) {
                String k = keys.get(i);
                int n = lines.get(k);
                sb.append("  - ").append(k);
                if (n > 1) sb.append("  (x").append(n).append(")");
                sb.append("\n");
                used++;
            }
        }

        return used == 0 ? "(nothing remembered yet)\n" : sb.toString();
    }

    /** Total remembered lines for one mind. */
    public int size(String mind) {
        MindFile mf = fileFor(mind);
        int total = 0;
        for (LinkedHashMap<String, Integer> l : mf.data.values()) total += l.size();
        return total;
    }

    /** Stop repeating something that no longer applies. Removes it entirely. */
    public boolean forget(String mind, String category, String line) {
        String cat = normalise(category);
        MindFile mf = fileFor(mind);
        LinkedHashMap<String, Integer> lines = mf.data.get(cat);
        boolean removed = lines != null
                && lines.remove(line.trim().replaceAll("\\s+", " ")) != null;
        if (removed) mf.dirty = true;
        return removed;
    }

    public void clear(String mind) {
        MindFile mf = fileFor(mind);
        for (LinkedHashMap<String, Integer> l : mf.data.values()) l.clear();
        mf.dirty = true;
        save(mind, mf);
    }

    public void saveAll() {
        for (Map.Entry<String, MindFile> e : files.entrySet()) {
            save(e.getKey(), e.getValue());
        }
    }

    public void save(String mind) {
        MindFile mf = files.get(mind);
        if (mf != null) save(mind, mf);
    }

    /**
     * Write one mind's memory.
     *
     * <p>Each category is a LIST of "count\u0001text" strings. Using a list rather
     * than YAML keys is what keeps lines containing dots and commas from throwing
     * "Cannot set to an empty path".
     */
    private void save(String mind, MindFile mf) {
        if (!mf.dirty) return;
        try {
            for (String cat : CATEGORIES) {
                LinkedHashMap<String, Integer> lines = mf.data.get(cat);
                if (lines == null || lines.isEmpty()) {
                    mf.yml.set("memory." + cat, null);
                    continue;
                }

                List<String> out = new ArrayList<>();
                for (Map.Entry<String, Integer> l : lines.entrySet()) {
                    out.add(l.getValue() + SEP + l.getKey());
                }
                mf.yml.set("memory." + cat, out);
            }

            mf.yml.set("updated", LocalDate.now().toString());
            mf.yml.set("total-lines", size(mind));
            mf.yml.save(mf.file);
            mf.dirty = false;

        } catch (Exception ex) {
            plugin.getLogger().warning("Could not save memory for " + mind + ": " + ex.getMessage());
        }
    }

    private static String normalise(String category) {
        if (category == null) return LOG;
        String c = category.toLowerCase().trim();
        for (String valid : CATEGORIES) {
            if (valid.equals(c)) return valid;
        }
        return LOG;
    }
}
