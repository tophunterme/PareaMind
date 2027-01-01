package gr.parea.mind.core;

import org.bukkit.entity.Player;
import org.bukkit.inventory.ItemStack;

import java.util.Locale;
import java.util.function.Consumer;

/**
 * Το φαγητό του mind — μία αλήθεια, ένα αρχείο.
 *
 * <p>Βγήκε από το {@code Mind} για τον ίδιο λόγο που βγήκε και το
 * {@link KeepInventory}: ο κώδικας του φαγητού ήταν σκορπισμένος σε πέντε
 * σημεία, με τρεις διαφορετικές λίστες που δεν συμφωνούσαν μεταξύ τους. Το
 * {@code Mind} μετρούσε {@code BREAD / *_COOKED / APPLE / CARROT /
 * BAKED_POTATO / GOLDEN_CARROT} και ξεχνούσε {@code POTATO}, {@code WHEAT},
 * {@code MUSHROOM_STEW} και — το χειρότερο — το {@code COOKED_BEEF}, γιατί το
 * {@code endsWith("_COOKED")} δεν πιάνει {@code COOKED_BEEF}. Έτσι το bot
 * κουβαλούσε φαγητό που δεν προσμετράτο, νόμιζε ότι είναι στο μηδέν, δεν
 * έτρωγε, και πέθαινε από πείνα με γεμάτες τσέπες.
 *
 * <p>Ο κανόνας του ιδιοκτήτη είναι ένας και είναι κώδικας, όχι ελπίδα:
 * <b>όταν το HP πέσει στο {@value #HURT_AT} ή το energy στο
 * {@value #HUNGRY_AT}, το {@code @eat} βγαίνει από εδώ — μέρα ή νύχτα,
 * κάθε κύκλο, όπου και αν είναι το bot.</b> Δεν ρωτάμε το μοντέλο. Ό,τι
 * είναι γραμμένο στο prompt δουλεύει τις μισές φορές· αυτό δουλεύει πάντα.
 *
 * <p><b>Προσοχή στις μονάδες.</b> Το {@link Player#getFoodLevel()} γυρίζει
 * <b>0–20</b>, όχι 0–10: η μπάρα του HUD είναι 10 εικονίδια × 2 πόντους.
 * Αν στο παιχνίδι βλέπεις «energy 4» στη μισή μπάρα, ο αριθμός που ψάχνει
 * αυτή η κλάση είναι {@code 8}. Γι' αυτό τα όρια είναι ονομαστικές σταθερές
 * και όχι μαγικά νούμερα — αλλάζεις ένα νούμερο, αλλάζει όλο το σύστημα.
 *
 * <p>Η κλάση δεν θυμάται τίποτα και δεν αποφασίζει τίποτα άλλο: κοιτάει,
 * λέει ναι ή όχι, και στέλνει. Το «πότε» ανήκει στο {@code Mind}.
 */
public final class Food {

    // ── ΤΑ ΟΡΙΑ ΤΟΥ ΙΔΙΟΚΤΗΤΗ ──────────────────────────────────────────────

    /**
     * Κάτω από τόσα HP τρώει — αδιάφορα αν είναι μέρα ή νύχτα.
     * Ο κανόνας του ιδιοκτήτη: «όταν το hurt πέσει στο 6».
     */
    static final double HURT_AT = 6.0;

    /**
     * Κάτω ή ίσο με τόσο energy τρώει — αδιάφορα αν είναι μέρα ή νύχτα.
     * Ο κανόνας του ιδιοκτήτη: «ή το energy στο 4».
     *
     * <p>ΠΡΟΣΟΧΗ ΣΤΙΣ ΜΟΝΑΔΕΣ: το {@code getFoodLevel()} είναι 0–20. Αν στο
     * HUD το «4» είναι το 40% της μπάρας, το νούμερο εδώ είναι 8.
     */
    static final int HUNGRY_AT = 8;

    /** Κάτω από τόσα HP το bot είναι στα πρόθυρα — πρώτα φαγητό, μετά όλα. */
    static final double CRITICAL_AT = 3.0;

    // ── ΤΙ ΕΙΝΑΙ ΦΑΓΗΤΟ: ΜΙΑ ΛΙΣΤΑ, ΕΝΑ ΣΗΜΕΙΟ ────────────────────────────

    /**
     * True όταν το item είναι φαγητό που το bot μπορεί να φάει.
     *
     * <p>Είναι η <b>μοναδική</b> λίστα φαγητού στο plugin. Το
     * {@link KeepInventory} προστατεύει κάποια από αυτά από την πώληση, αλλά
     * ο έλεγχος «τρώω ή όχι» γίνεται εδώ. Όποιος προσθέσει υλικό στο μέλλον
     * το προσθέτει μία φορά, εδώ.
     *
     * <p>Το {@code endsWith("_COOKED")} ΔΕΝ αρκεί: το {@code COOKED_BEEF}
     * ξεκινάει από {@code COOKED_}, δεν τελειώνει σε αυτό. Και τα δύο μοτίβα
     * χρειάζονται, γι' αυτό είναι και τα δύο.
     */
    public static boolean isFood(String name) {
        if (name == null || name.isEmpty()) return false;
        String n = name.toUpperCase(Locale.ROOT);

        if (n.equals("BREAD")) return true;
        if (n.equals("APPLE")) return true;
        if (n.equals("GOLDEN_APPLE") || n.equals("ENCHANTED_GOLDEN_APPLE")) return true;
        if (n.equals("CARROT") || n.equals("GOLDEN_CARROT")) return true;
        if (n.equals("POTATO") || n.equals("BAKED_POTATO") || n.equals("POISONOUS_POTATO")) return true;
        if (n.equals("BEETROOT") || n.equals("BEETROOT_SOUP")) return true;
        if (n.equals("MUSHROOM_STEW") || n.equals("SUSPICIOUS_STEW") || n.equals("RABBIT_STEW")) return true;
        if (n.equals("MELON_SLICE") || n.equals("SWEET_BERRIES") || n.equals("GLOW_BERRIES")) return true;
        if (n.equals("DRIED_KELP") || n.equals("HONEY_BOTTLE")) return true;
        if (n.equals("PUFFERFISH") || n.equals("TROPICAL_FISH")) return true;
        if (n.equals("COD") || n.equals("SALMON")) return true;

        // ΤΑ ΔΥΟ ΜΟΤΙΒΑ ΠΟΥ ΛΕΙΠΑΝ — η αιτία του θανάτου από πείνα.
        if (n.endsWith("_COOKED")) return true;      // COOKED_PORKCHOP, COOKED_CHICKEN...
        if (n.startsWith("COOKED_")) return true;    // COOKED_BEEF — αυτό ξέφευγε πάντα

        return false;
    }

    // ── ΟΙ ΣΥΝΤΑΓΕΣ: ΑΨΗΤΟ -> ΨΗΜΕΝΟ ─────────────────────────────────────
    /**
     * Τι ψήνεται σε τι. Είναι ο μόνος πίνακας «άψητο → φαγητό» στο plugin,
     * και περιέχει <b>μόνο</b> ό,τι δέχεται ο server:
     * {@code cooked_beef, cooked_chicken, cooked_cod, cooked_mutton,
     * cooked_porkchop, cooked_rabbit, cooked_salmon, cookie}.
     *
     * <p><b>Γιατί δεν υπάρχει {@code golden_carrot} ή {@code bread} εδώ.</b>
     * Το prompt έλεγε «{@code !craft bread (3 wheat)}» και ήταν λάθος: το
     * {@code /craft} του server δεν το δέχεται. Ο πίνακας γράφεται από τη
     * λίστα του server, όχι από ελπίδες.
     *
     * <p>Κάθε γραμμή είναι {@code {άψητο, ψημένο}}: το αριστερό είναι αυτό που
     * μετράμε στις τσέπες, το δεξί αυτό που ζητάμε με {@code !craft}.
     */
    private static final String[][] RECIPES = {
            {"BEEF",        "COOKED_BEEF"},
            {"CHICKEN",     "COOKED_CHICKEN"},
            {"COD",         "COOKED_COD"},
            {"MUTTON",      "COOKED_MUTTON"},
            {"PORKCHOP",    "COOKED_PORKCHOP"},
            {"RABBIT",      "COOKED_RABBIT"},
            {"SALMON",      "COOKED_SALMON"},
            {"POTATO",      "BAKED_POTATO"},
    };

    /** Τι ψήνεται από αυτό το άψητο· {@code null} αν δεν ψήνεται. */
    public static String cookedFormOf(String rawName) {
        if (rawName == null || rawName.isEmpty()) return null;
        String n = rawName.toUpperCase(Locale.ROOT);
        for (String[] r : RECIPES) {
            if (r[0].equals(n)) return r[1].toLowerCase(Locale.ROOT);
        }
        return null;
    }

    /**
     * Πόσα <b>άψητα</b> κουβαλάει που ψήνονται.
     *
     * <p>Το «άψητο» δεν είναι φαγητό: δεν το τρώει το bot, δεν το μετράει το
     * {@link #countFood(Player)}, αλλά είναι η πρώτη ύλη. Αυτή η μέθοδος
     * απαντάει στο «υπάρχει λόγος να ζητήσω {@code !craft};».
     */
    public static int countRawCookables(Player p) {
        if (p == null) return 0;
        int total = 0;
        for (var stack : p.getInventory().getContents()) {
            if (stack == null || stack.getType().isAir()) continue;
            if (cookedFormOf(stack.getType().name()) != null) {
                total += stack.getAmount();
            }
        }
        return total;
    }

    /**
     * Το πρώτο άψητο που αξίζει ψήσιμο, σε πεζά ({@code cooked_beef}), ή
     * {@code null}. Το {@code Mind} το στέλνει ως {@code !craft}.
     */
    public static String firstRawToCook(Player p) {
        if (p == null) return null;
        for (var stack : p.getInventory().getContents()) {
            if (stack == null || stack.getType().isAir()) continue;
            String cooked = cookedFormOf(stack.getType().name());
            if (cooked != null) return cooked;
        }
        return null;
    }

    /** True όταν το stack είναι φαγητό. comodity για το inventory loop. */
    public static boolean isFood(ItemStack stack) {
        if (stack == null || stack.getType().isAir()) return false;
        return isFood(stack.getType().name());
    }

    // ── Η ΚΑΤΑΣΤΑΣΗ ───────────────────────────────────────────────────────

    /** Πόσα φαγητά κουβαλάει — ΟΛΑ τα είδη, από όλο το inventory. */
    public static int countFood(Player p) {
        if (p == null) return 0;
        int total = 0;
        for (var stack : p.getInventory().getContents()) {
            if (isFood(stack)) total += stack.getAmount();
        }
        return total;
    }

    /** True όταν το bot έχει έστω ένα φαγητό πάνω του. */
    public static boolean hasFood(Player p) {
        return countFood(p) > 0;
    }

    /** True όταν τα HP έπεσαν στο όριο του ιδιοκτήτη. */
    public static boolean isHurt(Player p) {
        return p != null && p.getHealth() <= HURT_AT;
    }

    /** True όταν το energy έπεσε στο όριο του ιδιοκτήτη. */
    public static boolean isHungry(Player p) {
        return p != null && p.getFoodLevel() <= HUNGRY_AT;
    }

    /**
     * Η απόφαση, σε μία γραμμή: <b>HP στο {@value #HURT_AT} ή energy στο
     * {@value #HUNGRY_AT} → φάε.</b> Μέρα ή νύχτα, σπίτι ή έξω, δεν
     * κοιτάει τίποτα άλλο.
     *
     * <p>Δεν ελέγχει αν υπάρχει φαγητό — γι' αυτό είναι το
     * {@link #canEat(Player)}. Ο διαχωρισμός είναι σκόπιμος: το «πεινάω» και
     * το «μπορώ να φάω» είναι δύο διαφορετικές ερωτήσεις, και το log θέλει
     * να ξέρει ποια από τις δύο απαντήθηκε όχι.
     */
    public static boolean shouldEat(Player p) {
        return isHurt(p) || isHungry(p);
    }

    /** True όταν πεινάει ΚΑΙ έχει κάτι να φάει — τότε το @eat έχει νόημα. */
    public static boolean canEat(Player p) {
        return shouldEat(p) && hasFood(p);
    }

    /** True όταν είναι στα πρόθυρα — τότε το φαγητό πάει πάνω από όλα. */
    public static boolean isCritical(Player p) {
        return p != null && p.getHealth() <= CRITICAL_AT;
    }

    /** Μία γραμμή για το log: «HP 5/10, energy 7/20, food 3». */
    public static String describe(Player p) {
        if (p == null) return "no player";
        return "HP " + (int) p.getHealth() + ", energy " + p.getFoodLevel()
                + ", food items " + countFood(p);
    }

    /**
     * Η λεπτομέρεια του φαγητού για το prompt — ένα σχέδιο, όχι μια λίστα.
     *
     * <p>Το {@code Mind} δεν ξέρει ποια items είναι φαγητό και δεν πρέπει.
     * Ζητάει μια γραμμή και την βάζει στο prompt αυτούσια.
     */
    public static String promptLine(Player p) {
        if (p == null) return "food: unknown";
        return "food: " + p.getFoodLevel() + "/20, food items: " + countFood(p);
    }

    // ── Η ΕΝΕΡΓΕΙΑ ────────────────────────────────────────────────────────

    /** Πώς στέλνεται μια εντολή στον client — το δίνει το Mind. */
    private final Consumer<String> sender;
    private final Consumer<String> logger;

    public Food(Consumer<String> sender, Consumer<String> logger) {
        this.sender = sender;
        this.logger = logger;
    }

    private void log(String s) {
        if (logger != null) logger.accept(s);
    }

    /**
     * Το {@code @eat}, από εδώ — όχι από τον client, όχι από το μοντέλο.
     *
     * <p>Καλείται <b>κάθε κύκλο</b> από το {@code Mind}, σε ένα σημείο, πριν
     * από κάθε άλλη δουλειά. Επιστρέφει {@code true} όταν έστειλε εντολή, ώστε
     * ο κύκλος να σταματήσει εκεί: ένα {@code @eat} τη φορά, και το φαγητό να
     * προλαβαίνει να ανεβάσει το energy πριν ζητηθεί το επόμενο.
     *
     * <p><b>Γιατί ένα τη φορά:</b> το {@code @eat} τρώει <i>ένα</i> κομμάτι.
     * Σπαμάροντας πέντε {@code @eat} σε έναν κύκλο, το bot καίει πέντε φαγητά
     * για ένα επίπεδο energy. Ένα ανά κύκλο, και ο επόμενος κύκλος το ξαναδεί.
     *
     * @return true όταν στάλθηκε {@code @eat} και ο κύκλος πρέπει να σταματήσει
     */
    /**
     * Αν υπάρχει άψητο κρέας, ζήτα {@code !craft} για να γίνει φαγητό.
     *
     * <p><b>Γιατί αυτό δεν είναι δουλειά του μοντέλου.</b> Ο κανόνας του
     * ιδιοκτήτη είναι απλός: το bot σκοτώνει, παίρνει άψητο κρέας, και το
     * κρέας πρέπει να γίνει φαγητό. Αν περιμένουμε από το 7b να το θυμηθεί,
     * το άψητο σαπίζει στις τσέπες και το bot πεθαίνει από πείνα δίπλα σε
     * ένα βουνό από {@code beef}. Το {@code !craft} βγαίνει από εδώ.
     *
     * <p><b>Γιατί ένα {@code !craft} τη φορά.</b> Ο Critic του {@code Mind}
     * ελέγχει τα υλικά πριν φύγει η εντολή. Δύο {@code !craft} στον ίδιο
     * κύκλο σημαίνει ότι το δεύτερο αποφασίστηκε πριν φανεί το αποτέλεσμα
     * του πρώτου — δηλαδή πάνω σε υλικά που μπορεί να μην υπάρχουν πια.
     *
     * <p><b>Γιατί μόνο όταν δεν έχει ήδη φαγητό.</b> Αν οι τσέπες είναι
     * γεμάτες ψημένο κρέας, το ψήσιμο δεν είναι επείγον — και το bot δεν
     * πρέπει να καίει κύκλους σε κουζίνα όταν έχει να φάει.
     *
     * @return true όταν στάλθηκε {@code !craft} και ο κύκλος πρέπει να σταματήσει
     */
    public boolean cookIfNeeded(Player p) {
        if (p == null) return false;

        // Έχει τι να φάει; Τότε η κουζίνα περιμένει.
        if (hasFood(p)) return false;

        // Έχει πρώτη ύλη; Αν όχι, το κυνήγι είναι η δουλειά, όχι το ψήσιμο.
        String cooked = firstRawToCook(p);
        if (cooked == null) return false;

        boolean sent = sendServer("craft " + cooked);
        log("raw meat in the pockets — !craft " + cooked + " ("
                + countRawCookables(p) + " raw). " + (sent ? "sent." : "NOT sent."));
        return sent;
    }

    /**
     * Στέλνει μια εντολή με το {@code !} μπροστά — γλώσσα server.
     *
     * <p>Το {@code !craft} είναι εντολή του server, όχι του client: το
     * {@code /craft} που δείχνει το autocomplete είναι ο InstaCraft, και
     * δουλεύει με {@code !}. Το λάθος «{@code @craft}» δεν το ξανακάνουμε.
     */
    private boolean sendServer(String body) {
        if (sender == null) return false;
        String b = body.trim();
        sender.accept(b.startsWith("!") ? b : "!" + b);
        return true;
    }

    public boolean eatIfNeeded(Player p) {
        if (p == null) return false;

        if (!shouldEat(p)) return false;

        if (!hasFood(p)) {
            // Πεινάει αλλά οι τσέπες είναι άδειες. Δεν στέλνουμε @eat στο κενό —
            // είναι κύκλος χαμένος. Το log το λέει, το Mind αποφασίζει τι κάνει.
            log("hungry (" + describe(p) + ") but there is NO food in the inventory.");
            return false;
        }

        boolean sent = send("eat");
        log("ate — " + describe(p) + ". " + (sent ? "@eat sent." : "@eat was NOT sent."));
        return sent;
    }

    /**
     * Στέλνει μια εντολή με το {@code @} μπροστά, όπως ακριβώς το {@code @stop}
     * και το {@code @mine}: το {@code @} είναι η γλώσσα του client, το
     * {@code !} του server. Το {@code @eat} είναι Baritone/client δουλειά —
     * το φαγητό δεν είναι server command.
     */
    private boolean send(String cmd) {
        if (sender == null) return false;
        // ΤΟ ΛΑΘΟΣ ΠΟΥ ΕΚΛΕΙΣΕ ΑΥΤΟ:
        // Εδώ υπήρχε «sender.accept("@" + cmd)» και ο caller περνούσε "@eat".
        // Αποτέλεσμα: «@@eat» στο chat. Ο client κόβει το πρώτο @, βλέπει
        // «@eat» ως όνομα εντολής, δεν το βρίσκει, και το πετάει στον
        // Baritone — «Baritone command '@eat' -> refused». Το eat δεν έφτανε
        // ποτέ στο switch, το energy έμενε στο 8, και το @eat έφευγε κάθε
        // κύκλο για πάντα.
        //
        // ΤΩΡΑ: το @ 진 μπαίνει ΕΔΩ, μία φορά, και ο caller δίνει σκέτο
        // «eat». Ένα σημείο που προσθέτει το πρόθεμα, κανένα άλλο.
        String body = cmd.trim();
        sender.accept(body.startsWith("@") ? body : "@" + body);
        return true;
    }
}
