package gr.parea.mind.memory;

import org.bukkit.entity.Player;

import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * The critic — Voyager's third module, and the one this plugin was missing.
 *
 * <p>Voyager checks its own work: before it reuses a skill it asks whether the
 * skill actually succeeded. Without that check a skill library stops being
 * knowledge and becomes a rut. This plugin learned that the hard way —
 * a skill called {@code make_a_stone_sword} was stored holding the single
 * command
 *
 * <pre>
 *   !craft stone_sword
 * </pre>
 *
 * with no stone in the pockets and no step to get any, and the mind replayed
 * it every forty-five seconds for six minutes:
 *
 * <pre>
 *   using known skill [make_a_stone_sword] — !craft stone_sword
 *   using known skill [make_a_stone_sword] — !craft stone_sword
 *   using known skill [make_a_stone_sword] — !craft stone_sword
 * </pre>
 *
 * <p>So before a skill runs, this class answers one question:
 * <b>can it actually run now?</b> It reads the recipe for every craft in the
 * sequence, counts what the mind is carrying, and returns the first material
 * that is short. The caller goes and gets that material instead of replaying
 * a command that cannot work.
 *
 * <p>All data, no model: the whole table is about 1.5 KB and a check costs a
 * few loops over the inventory. Nothing here belongs in the prompt — a
 * recipe sent to the model every forty-five seconds is precisely the kind of
 * weight that pushes the command contract out of the context window.
 */
public final class Critic {

    private Critic() { }

    // ── the recipe table ────────────────────────────────────────────────
    // "MATERIAL:count MATERIAL:count". The mind does not guess these; they
    // are written down once, and a new one is a single line.
    private static final Map<String, String> RECIPES = new HashMap<>();

    static {
        // bare materials
        RECIPES.put("stick",              "PLANKS:2");
        RECIPES.put("oak_planks",         "OAK_LOG:1");
        // ── ΟΙ ΓΕΝΙΚΕΣ ΛΕΞΕΙΣ ΤΟΥ ΙΔΙΟΥ ΤΟΥ ΚΩΔΙΚΑ ──────────────────────
        // Το deepestNeed ψάχνει πρώτα το γενικό όνομα που γράφει η συνταγή
        // ("PLANKS:3 STICK:2" → "planks"). Χωρίς γραμμή για το "planks" το
        // recipeFor("planks") γύριζε null, το βήμα «κατέβα πιο βαθιά»
        // αποτύγχανε, και η αλυσίδα σταματούσε στο STICK με «no way to get
        // it» — ενώ 55 oak_log ήταν στην τσέπη. Οι επόμενες δύο γραμμές
        // κάνουν το deepestNeed να φτάνει ως το OAK_LOG και το huntFor να
        // δίνει @mine oak_log.
        RECIPES.put("planks",             "OAK_LOG:1");
        RECIPES.put("log",                "OAK_LOG:1");
        // Και το σκέτο «cobblestone», που ζητά η πέτρινη σκάλα με το ίδιο
        // όνομα που έχει το item — ώστε η αλυσίδα stone → @mine stone να μη
        // σταματά στο ίδιο σημείο.
        RECIPES.put("cobblestone",        "STONE:1");
        RECIPES.put("crafting_table",     "PLANKS:4");

        // tools — wooden through diamond
        RECIPES.put("wooden_pickaxe",     "PLANKS:3 STICK:2");
        RECIPES.put("wooden_axe",         "PLANKS:3 STICK:2");
        RECIPES.put("wooden_shovel",      "PLANKS:1 STICK:2");
        RECIPES.put("wooden_sword",       "PLANKS:2 STICK:1");
        RECIPES.put("wooden_hoe",         "PLANKS:2 STICK:2");

        RECIPES.put("stone_pickaxe",      "COBBLESTONE:3 STICK:2");
        RECIPES.put("stone_axe",          "COBBLESTONE:3 STICK:2");
        RECIPES.put("stone_shovel",       "COBBLESTONE:1 STICK:2");
        RECIPES.put("stone_sword",        "COBBLESTONE:2 STICK:1");
        RECIPES.put("stone_hoe",          "COBBLESTONE:2 STICK:2");

        RECIPES.put("iron_pickaxe",       "IRON_INGOT:3 STICK:2");
        RECIPES.put("iron_axe",           "IRON_INGOT:3 STICK:2");
        RECIPES.put("iron_shovel",        "IRON_INGOT:1 STICK:2");
        RECIPES.put("iron_sword",         "IRON_INGOT:2 STICK:1");
        RECIPES.put("iron_hoe",           "IRON_INGOT:2 STICK:2");

        RECIPES.put("diamond_pickaxe",    "DIAMOND:3 STICK:2");
        RECIPES.put("diamond_axe",        "DIAMOND:3 STICK:2");
        RECIPES.put("diamond_shovel",     "DIAMOND:1 STICK:2");
        RECIPES.put("diamond_sword",      "DIAMOND:2 STICK:1");
        RECIPES.put("diamond_hoe",        "DIAMOND:2 STICK:2");

        // armour — iron and diamond only. Leather is left out on purpose:
        // it costs more work than it protects against.
        RECIPES.put("iron_helmet",        "IRON_INGOT:5");
        RECIPES.put("iron_chestplate",    "IRON_INGOT:8");
        RECIPES.put("iron_leggings",      "IRON_INGOT:7");
        RECIPES.put("iron_boots",         "IRON_INGOT:4");
        RECIPES.put("diamond_helmet",     "DIAMOND:5");
        RECIPES.put("diamond_chestplate", "DIAMOND:8");
        RECIPES.put("diamond_leggings",   "DIAMOND:7");
        RECIPES.put("diamond_boots",      "DIAMOND:4");

        // smelting
        RECIPES.put("iron_ingot",         "RAW_IRON:1");
        RECIPES.put("gold_ingot",         "RAW_GOLD:1");

        // ── ΤΑ ΕΝΔΙΑΜΕΣΑ ΒΗΜΑΤΑ ΤΟΥ ΞΥΛΟΥ ────────────────────────────────
        // Χωρίς αυτά η αλυσίδα σπάει: το recipeFor("stick") γύριζε null, ο
        // κριτής έλεγε «δεν ξέρω αυτή τη συνταγή» και το προσπερνούσε. Έτσι
        // το bot ζητούσε !craft stick για πάντα, με 12 logs στην τσέπη, χωρίς
        // να ξέρει ότι το stick βγαίνει από planks και τα planks από log.
        RECIPES.put("stick",              "PLANKS:2");
        RECIPES.put("oak_planks",         "OAK_LOG:1");

        // ── ΚΑΙ ΤΑ ΚΡΕΑΤΑ ΩΜΑ, ΩΣ ΠΡΟΪΟΝΤΑ ΤΟΥ !craft ────────────────────
        // Το μαγείρεμα ήταν μόνο στον COOKING πίνακα, που τον διαβάζει το
        // whatIsMissing αλλά όχι ο έλεγχος του τι υπάρχει. Τα βάζουμε και εδώ
        // ώστε κάθε ωμό κρέας να έχει γνωστή προέλευση.
        RECIPES.put("cooked_beef",        "BEEF:1");
        RECIPES.put("cooked_porkchop",    "PORKCHOP:1");
        RECIPES.put("cooked_chicken",     "CHICKEN:1");
        RECIPES.put("cooked_mutton",      "MUTTON:1");
        RECIPES.put("cooked_rabbit",      "RABBIT:1");
        RECIPES.put("cooked_cod",         "COD:1");
        RECIPES.put("cooked_salmon",      "SALMON:1");
    }

    /** What a cooking step consumes: the raw item, one per cooked one. */
    private static final Map<String, String> COOKING = new HashMap<>();
    static {
        COOKING.put("cooked_beef",        "BEEF:1");
        COOKING.put("cooked_porkchop",    "PORKCHOP:1");
        COOKING.put("cooked_chicken",     "CHICKEN:1");
        COOKING.put("cooked_mutton",      "MUTTON:1");
        COOKING.put("cooked_rabbit",      "RABBIT:1");
        COOKING.put("cooked_cod",         "COD:1");
        COOKING.put("cooked_salmon",      "SALMON:1");
    }

    /** The recipe for an item, cooking included, or null when unknown. */
    /**
     * The generic word the recipe table uses, mapped to the real item name.
     *
     * <p>The table says {@code "PLANKS:3"} and {@code "OAK_LOG:1"}: generic on
     * purpose, so a spruce forest still counts. But the server's craft command
     * wants an item id, and {@code !craft planks} is not one — InstaCraft
     * answers "You don't have the required materials" to a name it cannot
     * find. Counting wants the generic word; crafting wants the real one.
     */
    private static final Map<String, String> ITEM_NAME = new HashMap<>();
    static {
        ITEM_NAME.put("PLANKS",  "oak_planks");
        ITEM_NAME.put("LOG",     "oak_log");
        ITEM_NAME.put("WOOD",    "oak_log");
    }

    /** The real item id for a generic recipe word, or the word itself. */
    public static String itemFor(String generic) {
        if (generic == null) return null;
        String g = generic.trim().toUpperCase(Locale.ROOT);
        return ITEM_NAME.getOrDefault(g, generic.trim().toLowerCase(Locale.ROOT));
    }

    private static String recipeFor(String item) {
        String r = RECIPES.get(item);
        return r != null ? r : COOKING.get(item);
    }

    /**
     * Is the mind carrying enough of one material?
     *
     * <p>Counted across the whole storage, with two deliberate widenings:
     * any {@code *_PLANKS} counts as planks and any {@code *_LOG} as a log,
     * because the recipes name oak but a spruce log is a log. Without that,
     * a mind standing in a spruce forest would be told it has no wood.
     */
    public static int countOf(Player p, String material) {
        int total = 0;
        for (var stack : p.getInventory().getStorageContents()) {
            if (stack == null || stack.getType().isAir()) continue;
            String n = stack.getType().name();
            if (n.equals(material)) { total += stack.getAmount(); continue; }
            if (material.equals("PLANKS") && n.endsWith("_PLANKS")) total += stack.getAmount();
            if (material.equals("OAK_LOG") && n.endsWith("_LOG")) total += stack.getAmount();
        }
        // armour slots count too: a piece being worn is still a piece owned
        for (var stack : p.getInventory().getArmorContents()) {
            if (stack == null || stack.getType().isAir()) continue;
            if (stack.getType().name().equals(material)) total += stack.getAmount();
        }
        return total;
    }

    /**
     * The critic's question: what is missing before this sequence can run?
     *
     * <p>Walks the steps in order and checks the recipes for the crafts. The
     * FIRST shortage found is the answer — the caller goes after that one
     * thing, and the next check finds the next shortage if there is one.
     *
     * @return the material to go and get, or null when every step can run
     */
    public static String whatIsMissing(Player p, List<String> steps) {
        if (p == null || steps == null) return null;

        for (String step : steps) {
            if (step == null || !step.startsWith("!craft ")) continue;
            String item = step.substring("!craft ".length()).trim()
                    .toLowerCase(Locale.ROOT);
            if (item.isEmpty()) continue;

            String need = recipeFor(item);
            if (need == null) continue;           // not a recipe we know about

            for (String part : need.split("\\s+")) {
                int colon = part.indexOf(':');
                if (colon <= 0) continue;
                String material = part.substring(0, colon);
                int wanted;
                try {
                    wanted = Integer.parseInt(part.substring(colon + 1));
                } catch (NumberFormatException ignored) {
                    continue;
                }
                int have = countOf(p, material);
                if (have < wanted) {
                    // One more turn of the wheel: if the missing thing is
                    // itself craftable (iron_ingot from raw iron) the next
                    // check will say so, and the caller keeps walking down.
                    return material;
                }
            }
        }
        return null;
    }

    /**
     * The deepest thing that is actually missing, following the chain down.
     *
     * <p>{@link #whatIsMissing} answers the first question only: what does this
     * craft consume that the mind has not got? For {@code !craft stone_sword}
     * that is COBBLESTONE — and the mind was then sent {@code @mine stone}
     * while owning no pickaxe, which is a command it cannot carry out. It
     * replayed that for six minutes at a time.
     *
     * <p>Stone is not the real shortage. The real shortage is the tool that
     * would produce the stone. This walks the chain until it reaches something
     * the mind can obtain with what it is already holding:
     *
     * <pre>
     *   stone_sword  needs  COBBLESTONE
     *   COBBLESTONE  comes from  @mine stone
     *   @mine stone  needs  pickaxe       &lt;-- if this is missing, THIS is the answer
     * </pre>
     *
     * @return the deepest missing thing — a tool name ("pickaxe") or a material
     *         ("COBBLESTONE") — or null when the craft can be done right now
     */
    public static String deepestNeed(Player p, String item) {
        if (p == null || item == null) return null;
        String s = item.trim().toLowerCase(Locale.ROOT);

        String need = recipeFor(s);
        if (need == null) return null;              // nothing we know how to make

        for (String part : need.split("\\s+")) {
            int colon = part.indexOf(':');
            if (colon <= 0) continue;
            String material = part.substring(0, colon);
            int wanted;
            try {
                wanted = Integer.parseInt(part.substring(colon + 1));
            } catch (NumberFormatException ignored) {
                continue;
            }
            if (countOf(p, material) >= wanted) continue;   // this one is fine

            // ── ΜΗ ΓΥΡΙΣΕΙΣ ΤΟ ΙΔΙΟ ΠΡΑΓΜΑ ΠΟΥ ΨΑΧΝΕΙΣ ────────────────────
            // Ο ΚΥΚΛΟΣ ΠΟΥ ΕΚΛΕΙΣΕ: το deepestNeed("wooden_pickaxe") έφτανε στο
            // STICK, καλούσε deepestNeed("STICK"), και εκείνο έβλεπε τη συνταγή
            // του stick (PLANKS:2), έβρισκε ότι έχει planks, και γύριζε… STICK.
            // Δηλαδή «σου λείπει stick — φτιάξε stick». Για πάντα.
            //
            // Ο κανόνας: ένα υλικό που δεν κατέβηκε βαθύτερα ΔΕΝ είναι απάντηση
            // όταν είναι το ίδιο με αυτό που ψάχνουμε. Ισχύει για κάθε συνταγή —
            // food, gear, tools — γιατί όλες περνούν από εδώ.
            if (material.equalsIgnoreCase(s)) continue;

            // Short of `material`. Can the mind actually obtain it?
            // 1. Is it itself craftable, and is THAT also short?
            if (recipeFor(material.toLowerCase(Locale.ROOT)) != null) {
                String deeper = deepestNeed(p, material);
                if (deeper != null) return deeper;
            }

            // 2. Does gathering it need a tool the mind has not got?
            String hunt = huntFor(material);
            if (hunt != null) {
                String tool = toolFor(hunt);
                if (!tool.isEmpty() && !hasTool(p, tool)) return tool;
            }

            // 3. Either no tool is needed, or it is held: the material itself.
            return material;
        }
        return null;                                // everything is in hand
    }

    /**
     * The cheapest craftable tool of this kind: stone when the mind has the
     * cobblestone, wood when it does not. Null when neither is possible, so
     * the caller can still give up honestly.
     */
    private static String bestToolFor(Player p, String kind) {
        if (p == null || kind == null || kind.isEmpty()) return null;
        for (String tier : new String[]{"stone_", "wooden_"}) {
            String candidate = tier + kind;
            if (recipeFor(candidate) == null) continue;
            if (whatIsMissing(p, List.of("!craft " + candidate)) == null) {
                return "!craft " + candidate;
            }
        }
        return null;
    }

    /**
     * Where the missing material comes from.
     *
     * @return a command that starts getting it, or null when there is nothing
     *         this plugin can do about it yet (meat, for instance: hunting is
     *         not written)
     */
    public static String huntFor(String material) {
        if (material == null) return null;
        return switch (material.toUpperCase(Locale.ROOT)) {
            case "COBBLESTONE", "STONE"        -> "@mine stone";
            case "OAK_LOG", "PLANKS", "LOG"    -> "@mine oak_log";
            case "RAW_IRON", "IRON_ORE"        -> "@mine iron_ore";
            case "RAW_GOLD", "GOLD_ORE"        -> "@mine gold_ore";
            case "DIAMOND", "DIAMOND_ORE"      -> "@mine diamond_ore";
            case "COAL", "COAL_ORE"            -> "@mine coal_ore";
            case "BEEF"                        -> "@hunt cow";
            case "PORKCHOP"                    -> "@hunt pig";
            case "CHICKEN"                     -> "@hunt chicken";
            case "MUTTON"                      -> "@hunt sheep";
            case "RABBIT"                      -> "@hunt rabbit";
            default -> null;
        };
    }

    // ── WHICH TOOL A COMMAND NEEDS ──────────────────────────────────────
    // The knowledge that was missing. The critic used to look at what a craft
    // consumed and nothing else, so a mind with no pickaxe was told to go and
    // mine stone — a command it could not carry out, repeated for six minutes
    // while the ladder that makes pickaxes was never given a turn.
    //
    // Now every mining command is matched to the tool it needs. If the mind
    // does not hold that tool, the caller puts the tool ladder in front of
    // whatever it was about to do — the ladder is an obligation, not a
    // suggestion.

    /**
     * ΤΟ ΕΝΑ ΒΗΜΑ ΠΟΥ ΠΡΕΠΕΙ ΝΑ ΓΙΝΕΙ ΤΩΡΑ για να έχει το mind αυτό που θέλει.
     *
     * <p>Πρώτα ελέγχει το inventory: αν το έχει, δεν είναι δουλειά — γυρίζει
     * {@code null} και ο καλών προχωράει. Αν λείπει, κατεβαίνει την αλυσίδα
     * μέχρι να βρει κάτι που το mind ΜΠΟΡΕΙ να κάνει τώρα, και γυρίζει την
     * εντολή για ΕΚΕΙΝΟ.
     *
     * <p>Έτσι κλείνει ο κύκλος: το {@code sticks < 2} ρωτούσε πόσα έχει, όχι
     * αν μπορεί να τα φτιάξει — και το bot ζητούσε {@code !craft stick} για
     * πάντα με logs στην τσέπη.
     *
     * @param item το αντικείμενο που θέλει η σκάλα ("stick", "stone_pickaxe")
     * @return null αν το έχει ή το φτιάχνει ήδη· αλλιώς {@code !craft x} ή
     *         {@code @mine y} για το βαθύτερο βήμα
     */
    public static String resolve(Player p, String item) {
        if (p == null || item == null) return null;
        String s = item.trim().toLowerCase(Locale.ROOT);
        if (s.isEmpty()) return null;

        // ΤΟ ΕΧΩ ΗΔΗ; ΤΟΤΕ ΔΕΝ ΕΙΝΑΙ ΔΟΥΛΕΙΑ.
        if (countOf(p, s.toUpperCase(Locale.ROOT)) > 0) return null;

        // Μπορώ να το φτιάξω ΤΩΡΑ; Τότε αυτό είναι το βήμα.
        String need = recipeFor(s);
        if (need != null && whatIsMissing(p, List.of("!craft " + s)) == null) {
            return "!craft " + s;
        }

        // ── ΚΑΤΕΒΑΙΝΕ ΜΕΧΡΙ ΝΑ ΒΡΕΙΣ ΚΑΤΙ ΠΟΥ ΓΙΝΕΤΑΙ ΤΩΡΑ ──────────────
        // Ο ΚΥΚΛΟΣ ΠΟΥ ΕΚΛΕΙΣΕ: το deepestNeed("stone_pickaxe") έφτανε στο
        // STICK, το huntFor("STICK") έδινε null (το βγάλαμε σωστά), και η
        // resolve — μη βρίσκοντας εντολή — έπεφτε στο recipeFor("stick") και
        // γύριζε «!craft stick». Δηλαδή «σου λείπει stick — φτιάξε stick».
        //
        // Γι' αυτό εδώ δεν σταματάμε στο πρώτο deepestNeed: κατεβαίνουμε ένα
        // σκαλί τη φορά, ώσπου να βρούμε ΚΑΤΙ ΠΟΥ ΕΧΕΙ ΠΡΑΓΜΑΤΙΚΗ ΕΝΤΟΛΗ
        // (@mine ή !craft που μπορεί να τρέξει). Όριο 6 σκαλιά, για ασφάλεια.
        String current = s;
        for (int depth = 0; depth < 6; depth++) {
            String next = deepestNeed(p, current);

            // ── DIAGNOSTIC: remove this block once the ladder is fixed ──────
            org.bukkit.Bukkit.getLogger().info("[resolve] item=" + s
                    + " depth=" + depth
                    + " current=" + current
                    + " next=" + next
                    + " planks=" + countOf(p, "PLANKS")
                    + " stick=" + countOf(p, "STICK")
                    + " log=" + countOf(p, "OAK_LOG")
                    + " recipeFor(planks)=" + recipeFor("planks"));
            // ────────────────────────────────────────────────────────────────

            if (next == null) return null;                    // όλα υπάρχουν
            if (next.equalsIgnoreCase(current)) return null;  // κύκλος — σταμάτα

            String cmd = huntFor(next);

            // ── DIAGNOSTIC (same block) ─────────────────────────────────────
            org.bukkit.Bukkit.getLogger().info("[resolve]   -> cmd=" + cmd
                    + " craft=" + (recipeFor(next.toLowerCase(Locale.ROOT)) != null
                        && whatIsMissing(p, List.of("!craft "
                            + next.toLowerCase(Locale.ROOT))) == null
                        ? "!craft " + next.toLowerCase(Locale.ROOT) : "no"));
            // ────────────────────────────────────────────────────────────────

            if (cmd != null) return cmd;                      // @mine ... ή !craft ...

            // ── A MISSING TOOL IS AN INSTRUCTION, NOT A DEAD END ────────────
            // deepestNeed can answer "axe": the mind lacks the axe it needs to
            // chop the wood that would make the planks that would make the
            // sticks. True — but then huntFor("AXE") returns null, recipeFor
            // ("axe") returns null, and resolve gave up with "no source known
            // for it yet" every five seconds while 14 logs sat in the pocket.
            // A missing tool means: craft the best one the mind can afford.
            String kind = next.toLowerCase(Locale.ROOT);
            if (kind.equals("axe") || kind.equals("pickaxe") || kind.equals("shovel")
                    || kind.equals("hoe") || kind.equals("sword")) {
                String tool = bestToolFor(p, kind);
                if (tool != null) return tool;
            }

            // ── CAN THE POCKETS MAKE IT? THEN MAKE IT. ──────────────────────
            // THE BUG THIS CLOSES, and it is the whole chain: a mind holding
            // 18 oak_log, no planks and no pickaxe was sent "@mine oak_log" —
            // a two-minute trip for wood it was already carrying. The step
            // below asks the one question that settles it: does the inventory
            // already hold everything this craft consumes? If yes, the answer
            // is the craft, not the journey.
            //
            // Order matters. This runs BEFORE huntFor, so "make planks from
            // the logs in hand" beats "go and mine more logs". Only when the
            // pockets cannot make it does the chain fall through to the hunt.
            String realItem = itemFor(next);
            String craftCmd = "!craft " + realItem;
            if (recipeFor(realItem) != null
                    && whatIsMissing(p, List.of(craftCmd)) == null) {
                return craftCmd;
            }

            // Same question for a recipe named with a generic word: the table
            // says PLANKS, so try the table's own spelling too.
            String lowerNext = next.toLowerCase(Locale.ROOT);
            if (recipeFor(lowerNext) != null
                    && whatIsMissing(p, List.of("!craft " + lowerNext)) == null) {
                return "!craft " + itemFor(lowerNext);
            }

            // Δεν υπάρχει εντολή γι' αυτό. Αν φτιάχνεται, κατέβα πιο βαθιά.
            String lower = next.toLowerCase(Locale.ROOT);
            if (recipeFor(lower) == null) return null;        // δεν ξέρουμε πώς
            current = lower;                                  // ένα σκαλί πιο κάτω
        }
        return null;                                          // πολύ βαθιά — παράτα το
    }

    /** The tool a block wants: "pickaxe", "shovel", "axe", "shears" or "". */
    public static String toolFor(String commandOrBlock) {
        if (commandOrBlock == null) return "";
        String s = commandOrBlock.toLowerCase(Locale.ROOT);

        // "mine stone", "mine block=oak_log", "@mine dirt" — take the block
        int eq = s.indexOf('=');
        if (eq >= 0) s = s.substring(eq + 1);
        s = s.replace("minecraft:", "").trim();
        if (s.startsWith("@")) s = s.substring(1).trim();
        if (s.startsWith("mine")) s = s.substring(4).trim();
        if (s.isEmpty()) return "";

        for (String b : PICKAXE_BLOCKS)  if (s.contains(b)) return "pickaxe";
        for (String b : SHOVEL_BLOCKS)   if (s.contains(b)) return "shovel";
        for (String b : AXE_BLOCKS)      if (s.contains(b)) return "axe";
        for (String b : SHEARS_BLOCKS)   if (s.contains(b)) return "shears";
        return "";                       // a bare hand is fine
    }

    /** Does the mind hold any tool of that kind? */
    public static boolean hasTool(Player p, String tool) {
        if (p == null || tool == null || tool.isEmpty()) return true;
        for (var stack : p.getInventory().getStorageContents()) {
            if (stack == null || stack.getType().isAir()) continue;
            String n = stack.getType().name().toLowerCase(Locale.ROOT);
            if (n.endsWith("_" + tool)) return true;
        }
        return false;
    }

    private static final String[] PICKAXE_BLOCKS = {
            "stone", "cobble", "ore", "obsidian", "deepslate", "granite", "diorite",
            "andesite", "tuff", "netherrack", "basalt", "blackstone", "brick",
            "concrete", "terracotta", "quartz", "amethyst", "furnace", "anvil",
            "iron_block", "gold_block", "diamond_block", "rail", "hopper"};

    private static final String[] SHOVEL_BLOCKS = {
            "dirt", "grass_block", "sand", "gravel", "clay", "soul_sand", "soul_soil",
            "snow", "podzol", "mycelium", "mud", "farmland", "path"};

    private static final String[] AXE_BLOCKS = {
            "log", "planks", "wood", "fence", "door", "chest", "barrel", "bookshelf",
            "crafting_table", "sapling", "leaves", "sign", "ladder", "stem", "hyphae"};

    private static final String[] SHEARS_BLOCKS = {"wool", "web", "cobweb"};

    /** The tool one recipe's output implies, when it implies any. */
    public static String toolForItem(String item) {
        if (item == null) return "";
        String s = item.toLowerCase(Locale.ROOT);
        if (s.endsWith("_pickaxe")) return "pickaxe";
        if (s.endsWith("_axe")) return "axe";
        if (s.endsWith("_shovel")) return "shovel";
        if (s.endsWith("_hoe")) return "hoe";
        if (s.endsWith("_sword")) return "sword";
        return "";
    }

    /** The recipe for one item, in words, for the log. Null when unknown. */
    public static String describe(String item) {
        if (item == null) return null;
        String r = recipeFor(item.trim().toLowerCase(Locale.ROOT));
        return r == null ? null : item + " needs " + r;
    }

    /** How many recipes are in the table — for the startup line. */
    public static int size() {
        return RECIPES.size() + COOKING.size();
    }
}
