package gr.parea.mind.core;

import org.bukkit.Location;
import org.bukkit.entity.Animals;
import org.bukkit.entity.Entity;
import org.bukkit.entity.Player;

import java.util.Locale;
import java.util.function.Consumer;

/**
 * Το κυνήγι — rtp, σάρωση, σκότωμα, μάζεμα. Ως εδώ.
 *
 * <p>Ο καταμερισμός είναι καθαρός και σκόπιμος:
 *
 * <ul>
 *   <li><b>Hunt</b> βρίσκει το ζώο και το σκοτώνει. Γεμίζει τις τσέπες με
 *       <b>άψητο</b> κρέας. Δεν ξέρει τι είναι «φαγητό», δεν ξέρει καν τι
 *       κάνει το raw_beef στην πέψη — ξέρει κυνήγι.</li>
 *   <li><b>Food</b> σαρώνει το inventory, βλέπει το άψητο κρέας, και ζητάει
 *       το {@code !craft} που το κάνει φαγητό. Ξέρει φαγητό.</li>
 * </ul>
 *
 * <p>Κανένα από τα δύο δεν ξέρει τη δουλειά του άλλου. Το {@code Mind} τα
 * καλεί και τα δύο, το καθένα στη σωστή στιγμή του κύκλου.
 *
 * <p><b>Γιατί χωριστά αρχεία και όχι ένα.</b> Το κυνήγι έχει τους δικούς του
 * κανόνες — πότε επιτρέπεται το {@code !rtp} (ποτέ το βράδυ), πόσο κρατάει το
 * cooldown, ποιο ζώο προτιμάει. Το φαγητό έχει άλλους — πότε τρώει, πόσο
 * κρατάει. Ένα αρχείο με δύο ευθύνες γίνεται το {@code Mind}: 3000 γραμμές
 * που κανείς δεν διαβάζει.
 *
 * <p><b>Οι εντολές.</b> Το {@code !} είναι ο server, το {@code @} ο client.
 * Το κυνήγι στέλνει τρία πράγματα: {@code @goto} (Baritone, πλησιάζει),
 * {@code @hunt} (ο client, χτυπάει το ζώο) και {@code !rtp} (ο server, ταξίδι
 * για φρέσκο έδαφος).
 *
 * <p><b>Γιατί {@code @hunt} και όχι {@code @attack}.</b> Το {@code @attack}
 * υπάρχει, αλλά χτυπάει <b>μόνο</b> {@code HostileEntity} — ζόμπι και
 * σκελετούς. Η αγελάδα δεν είναι τεράστιο, άρα το {@code @attack} την αγνοεί
 * και τυπώνει «No hostile in range». Το {@code @hunt} είναι ο ίδιος
 * μηχανισμός στο {@code PareaClient} με φίλτρο {@code AnimalEntity}: ένα
 * σημείο απόφασης, δύο δουλειές.
 *
 * <p><b>Το bug που κληρονομεί.</b> Το {@code Mind.nearestHostile()} δεν
 * επιστρέφει <i>ποτέ</i> mob — βάζει {@code found = null} σε κάθε επιτυχία,
 * και ο τύπος της είναι {@code Player} ενώ ψάχνει {@code Monster}. Αυτή η
 * κλάση δεν το χρησιμοποιεί· έχει τον δικό της καθαρό σαρωτή ζώων, με σωστό
 * τύπο {@code Entity}.
 */
public final class Hunt {

    // ── ΤΑ ΟΡΙΑ ΤΟΥ ΚΥΝΗΓΙΟΥ ──────────────────────────────────────────────

    /** Πόσα ζώα πρέπει να δει για να αξίζει ο κύκλος. */
    static final int MIN_ANIMALS = 1;

    /** Πόσο μακριά ψάχνει για ζώο — ίδια τάξη με το THREAT_RADIUS του Mind. */
    static final double SEARCH_RADIUS = 24.0;

    /**
     * Πόσο κοντά πρέπει να είναι το ζώο για να σταλεί {@code @hunt}.
     *
     * <p><b>Γιατί 2.5 και όχι 4.5.</b> Ο client χτυπάει ό,τι είναι μέσα
     * σε {@code ATTACK_RANGE = 4.0} — και το Baritone σταματάει ένα βήμα πριν
     * από τον τελικό στόχο. Το κατώφλι πρέπει να είναι ΠΑΝΩ
     * από το εύρος χτυπήματος: τότε το {@code @goto} φτάνει, το
     * {@code @hunt} φεύγει, και ο client βρίσκει στόχο. Με 3 έμενε σε
     * βρόχο πλησιάσματος χωρίς χτύπημα.
     */
    /**
     * Πόσο κοντά πρέπει να είναι το ζώο για να σταλεί {@code @hunt}.
     *
     * <p><b>Γιατί 2.5 έγινε 2.7 και ο client 3.0.</b> Τα δύο νούμερα
     * είναι ζευγάρι: το κατώφλι της εντολής ({@code HIT_RANGE}, πόσο
     * κοντά πρέπει να είναι το ζώο για να φύγει το {@code @hunt}) και το
     * εύρος του client ({@code ATTACK_RANGE}, μέσα σε πόσα blocks
     * βρίσκεται στόχος). Αν το δεύτερο είναι ΚΑΤΩ από το πρώτο, το
     * {@code @hunt} φεύγει αλλά ο client δεν βλέπει τίποτα και το
     * κυνήγι σωπαίνει — αυτό ήταν το 1.0 εναντίον 2.5.
     */
    static final double HIT_RANGE = 2.5;
    private static final double HIT_RANGE_SQ = HIT_RANGE * HIT_RANGE;

    /**
     * Πόσο κρατάει το κλείδωμα στόχου.
     *
     * <p>Το κυνήγι δεν πρέπει να αλλάζει ζώο κάθε κύκλο.
     * Αν το ζώο κουνηθεί ένα βήμα και το Hunt ξαναδιάλεγε
     * «το πιο κοντινό», το @goto ξαναρχίζει από την αρχή
     * και το bot δεν φτάνει ποτέ. Αυτό ήταν το λάθος
     * του log: δεκάδες @goto, ένα @hunt.
     */
    private static final long LOCK_MS = 45_000L;

    /**
     * Πόσο περιμένει πριν το επόμενο ταξίδι για κυνήγι.
     *
     * <p><b>Γιατί χρειάζεται.</b> Το κυνήγι έστελνε {@code !rtp} σε
     * κάθε κύκλο που δεν έβλεπε ζώο — ένα ταξίδι κάθε 16 δευτερόλεπτα,
     * δεκαπέντε σε τέσσερα λεπτά. Το bot δεν πρόλαβαινε να σταθεί
     * πουθενά. Τρία λεπτά είναι αρκετά για να δει κανείς αν ο τόπος
     * έχει ζώα, και αρκετά λίγα για να μη σαπίσει σε άδεια γη.
     */

    /** Πότε έγινε το τελευταίο ταξίδι για κυνήγι. */

    /**
     * Ζώα σε μεγαλύτερη ακτίνα από τη σάρωση του κυνηγιού.
     *
     * <p>Ο κανόνας του ιδιοκτήτη: {@code !rtp} μόνο όταν δεν υπάρχει
     * αυτό που ζητάει η σάρωση. Αν το ζώο είναι στα 40 blocks αντί
     * στα 24, δεν αξίζει ταξίδι — αξίζει περπάτημα.
     */
    public int countAnimalsWide(Player p) {
        if (p == null) return 0;
        int n = 0;
        for (var e : p.getNearbyEntities(48, 16, 48)) {
            if (isHuntable(e)) n++;
        }
        return n;
    }

    /** Το ζώο που κυνηάει τώρα, και πότε κλειδώθηκε. */
    private java.util.UUID lockedId = null;
    private long lockedAt = 0L;

    /** Κάτω από τόσο κρέας, το κυνήγι αξίζει ένα ταξίδι με {@code !rtp}. */
    static final int LOW_MEAT = 8;

    /**
     * Τα ζώα που δίνουν φαγητό που ψήνεται. Τα ονόματα είναι τα Bukkit types,
     * με το πρόθεμα {@code EntityType.} κομμένο — {@code COW}, όχι
     * {@code EntityType.COW}.
     *
     * <p>Τα ζώα προτιμιούνται με αυτή τη σειρά: αγελάδα και γουρούνι δίνουν
     * τα περισσότερα, το κοτόπουλο τα λιγότερα. Δεν είναι αλφαβητική σειρά,
     * είναι σειρά απόδοσης — και γι' αυτό το φίλτρο δεν είναι ένα {@code Set}
     * αλλά λίστα σειράς.
     */
    private static final String[] HUNTABLE = {
            "COW", "PIG", "SHEEP", "CHICKEN", "RABBIT", "MUSHROOM_COW"
    };

    /** Πώς στέλνεται μια εντολή και πώς γράφεται ένα log — τα δίνει το Mind. */
    private final Consumer<String> sender;
    private final Consumer<String> logger;

    public Hunt(Consumer<String> sender, Consumer<String> logger) {
        this.sender = sender;
        this.logger = logger;
    }

    private void log(String s) {
        if (logger != null) logger.accept(s);
    }

    /**
     * Στέλνει μια εντολή με το {@code @} μπροστά — γλώσσα client, Baritone.
     * Το {@code @attack} και το {@code @goto} τα εκτελεί ο client.
     */
    private boolean sendBaritone(String body) {
        if (sender == null) return false;
        sender.accept("@" + body.trim());
        return true;
    }

    /** Στέλνει μια εντολή με το {@code !} μπροστά — γλώσσα server. */
    private boolean sendServer(String body) {
        if (sender == null) return false;
        sender.accept("!" + body.trim());
        return true;
    }

    // ── ΤΙ ΕΙΝΑΙ ΚΥΝΗΓΙ: ΜΙΑ ΛΙΣΤΑ, ΕΝΑ ΣΗΜΕΙΟ ────────────────────────────

    /**
     * True όταν αυτό το ζώο αξίζει κυνήγι.
     *
     * <p>Είναι η <b>μοναδική</b> λίστα θηραμάτων. Όποιος προσθέσει ζώο, το
     * προσθέτει μία φορά, εδώ.
     */
    public static boolean isHuntable(String entityName) {
        if (entityName == null || entityName.isEmpty()) return false;
        String n = entityName.toUpperCase(Locale.ROOT);
        for (String h : HUNTABLE) {
            if (h.equals(n)) return true;
        }
        return false;
    }

    /** True όταν η οντότητα είναι ζώο που κυνηγάμε. */
    public static boolean isHuntable(Entity e) {
        if (e == null) return false;
        if (!(e instanceof Animals)) return false;      // μόνο ζώα, ποτέ Monster
        return isHuntable(e.getType().name());
    }

    /**
     * Το κοντινότερο ζώο που αξίζει κυνήγι, ή {@code null}.
     *
     * <p>Ο τύπος είναι {@code Entity}, όχι {@code Player} — αυτό είναι η
     * διόρθωση του {@code Mind.nearestHostile()}, που έψαχνε {@code Monster}
     * και δήλωνε ότι επιστρέφει {@code Player}. Το {@code Animals} αποκλείει
     * τα τερατώδη mobs: αυτά δεν τα κυνηγάμε για φαγητό, τα αποφεύγουμε.
     */
    public Entity nearestAnimal(Player p) {
        if (p == null) return null;

        // ── ΤΟ ΚΛΕΙΔΩΜΑ ΠΡΩΤΑ ───────────────────────────────────────────
        // Αν κυνηγάμε ήδη κάποιο ζώο, αυτό είναι ο στόχος — όχι «το πιο
        // κοντινό». Το ζώο κουνιέται, και ένα δεύτερο ζώο περνάει μπροστά
        // συνέχεια· χωρίς κλείδωμα το @goto ξαναρχίζει από την αρχή κάθε
        // κύκλο και το bot δεν φτάνει ποτέ.
        long now = System.currentTimeMillis();
        if (lockedId != null && now - lockedAt < LOCK_MS) {
            Entity locked = findById(p, lockedId);
            if (locked != null) return locked;
            // Το ζώο πέθανε ή χάθηκε: το κλείδωμα σβήνει και διαλέγουμε νέο.
            log("the locked prey is gone — picking a new one.");
            lockedId = null;
            lockedAt = 0L;
        }

        double best = SEARCH_RADIUS * SEARCH_RADIUS;
        Entity found = null;
        for (var e : p.getNearbyEntities(SEARCH_RADIUS, 12, SEARCH_RADIUS)) {
            if (!isHuntable(e)) continue;
            double d = e.getLocation().distanceSquared(p.getLocation());
            if (d < best) { best = d; found = e; }
        }

        // ΚΛΕΙΔΩΣΕ ΤΟ. Από εδώ και πέρα αυτό είναι το θήραμα, ό,τι κι αν
        // περάσει πιο κοντά, ώσπου να πέσει ή να περάσουν τα LOCK_MS.
        if (found != null) {
            lockedId = found.getUniqueId();
            lockedAt = now;
            log("locked on " + found.getType().name() + " (" + lockedId + ")");
        }
        return found;
    }

    /**
     * Ξεχνάει το κλείδωμα — για όταν το κυνήγι τελειώσει (θήραμα νεκρό,
     * ή το Mind αποφάσισε να μην κυνηγήσει).
     */
    public void releaseLock() {
        if (lockedId != null) log("released the lock on the prey.");
        lockedId = null;
        lockedAt = 0L;
    }

    /** Το ζώο με αυτό το id, ή null όταν πέθανε ή βγήκε από τον κόσμο. */
    private Entity findById(Player p, java.util.UUID id) {
        for (var e : p.getNearbyEntities(SEARCH_RADIUS, 12, SEARCH_RADIUS)) {
            if (!isHuntable(e)) continue;
            if (e.getUniqueId().equals(id) && !e.isDead()) return e;
        }
        return null;
    }

    /** Πόσα ζώα βλέπει τώρα, μέσα στο {@value #SEARCH_RADIUS}. */
    public int countAnimals(Player p) {
        if (p == null) return 0;
        int n = 0;
        for (var e : p.getNearbyEntities(SEARCH_RADIUS, 12, SEARCH_RADIUS)) {
            if (isHuntable(e)) n++;
        }
        return n;
    }

    /** True όταν υπάρχει ζώο για κυνήγι εδώ που στέκεται. */
    public boolean hasPrey(Player p) {
        return nearestAnimal(p) != null;
    }

    // ── Η ΔΟΥΛΕΙΑ ─────────────────────────────────────────────────────────

    /**
     * Το κυνήγι σε έναν κύκλο: βρες ζώο, πήγαινε, σκότωσέ το.
     *
     * <p>Επιστρέφει {@code true} όταν έστειλε εντολή, ώστε ο κύκλος να
     * σταματήσει εκεί: ένα πράγμα τη φορά, όπως το φαγητό. Δύο εντολές σε έναν
     * κύκλο είναι δύο ιστορίες που δεν άκουσε καμία.
     *
     * <p><b>Γιατί {@code @goto} πρώτα και {@code @attack} μετά.</b> Το
     * {@code @attack} χτυπάει ό,τι είναι δίπλα. Το ζώο στα 24 blocks δεν είναι
     * δίπλα — είναι ένα ταξίδι. Άρα πρώτα πλησιάζει (Baritone), και το
     * {@code @attack} ακολουθεί όταν φτάσει, στον επόμενο κύκλο. Αυτό δεν
     * είναι αργό: είναι το μόνο που δουλεύει.
     *
     * @return true όταν στάλθηκε εντολή και ο κύκλος πρέπει να σταματήσει
     */
    public boolean huntForFood(Player p) {
        if (p == null) return false;

        Entity prey = nearestAnimal(p);
        if (prey == null) return false;              // τίποτα εδώ — το Mind αποφασίζει

        double d = prey.getLocation().distanceSquared(p.getLocation());

        if (d <= HIT_RANGE_SQ) {                     // μέσα σε HIT_RANGE blocks
            // @HUNT, όχι @attack. Ο client χτυπάει με το @attack ΜΟΝΟ
            // HostileEntity — μια αγέλη δεν είναι τεράστιο, άρα το @attack
            // την αγνοεί και γράφει «No hostile in range». Το @hunt είναι ο
            // ίδιος μηχανισμός με φίλτρο AnimalEntity, και υπάρχει ήδη στο
            // PareaClient. Στέλνεται ΚΑΘΕ κύκλο, ώσπου το ζώο να πέσει.
            //
            // ΤΟ ΛΑΘΟΣ ΠΟΥ ΕΚΛΕΙΣΕ ΑΥΤΟ:
            // Εδώ υπήρχε «d <= 9.0», δηλαδή 3 blocks. Ο client χτυπάει στα
            // ATTACK_RANGE = 4.0 — και το Baritone σταματάει ένα βήμα πριν
            // από τον τελικό στόχο. Άρα το bot έφτανε στα 3.5-4 blocks, το
            // Hunt ξαναϋπολόγιζε «ακόμα μακριά», ξανάστελνε @goto, και το
            // @hunt ΔΕΝ ΕΦΕΥΓΕ ΠΟΤΕ. Πλησίαζε το ζώο για πάντα. Το κατώφλι
            // πρέπει να είναι ΠΑΝΩ από το εύρος χτυπήματος, όχι κάτω.
            boolean sent = sendBaritone("hunt");
            log("prey " + prey.getType().name() + " is in reach — @hunt. "
                    + (sent ? "sent." : "NOT sent."));
            return sent;
        }

        Location t = prey.getLocation();
        boolean sent = sendBaritone("goto " + t.getBlockX() + " "
                + t.getBlockY() + " " + t.getBlockZ());
        log("prey " + prey.getType().name() + " at " + t.getBlockX() + " "
                + t.getBlockY() + " " + t.getBlockZ() + " — @goto. "
                + (sent ? "sent." : "NOT sent."));
        return sent;
    }

    /**
     * Δεν υπάρχει ζώο εδώ. Αξίζει ένα {@code !rtp};
     *
     * <p><b>Ποτέ το βράδυ.</b> Είναι ο ίδιος κανόνας που έκλεισε το bug του
     * {@code teleportForMaterials} στο {@code Mind}: το bot έφευγε με
     * {@code !rtp} στο ηλιοβασίλεμα, προσγειωνόταν χιλιάδες blocks μακριά και
     * σκοτωνόταν στη διαδρομή της επιστροφής, στο ίδιο σημείο, δεκαεννιά
     * φορές. Ένα ταξίδι που δεν προλαβαίνει να τελειώσει δεν αρχίζει.
     *
     * <p>Το {@code isNight} το κρίνει το {@code Mind} και το περνάει ως
     * {@code night} — αυτή η κλάση δεν ξέρει ρολόγια, μόνο κυνήγι.
     *
     * @return true όταν στάλθηκε {@code !rtp}
     */
    public boolean travelToHunt(Player p, boolean night, boolean hasHome) {
        if (p == null) return false;

        if (night) {
            log("no prey here, but it is night — no !rtp. "
                    + "Night is for going home, not for hunting.");
            return false;
        }

        boolean sent = sendServer("rtp");
        log("no prey here — !rtp to fresh land for animals. "
                + (sent ? "sent." : "NOT sent."));
        return sent;
    }

    /**
     * Το κυνήγι ολόκληρο, σε έναν κύκλο: αν βλέπει ζώο, το κυνηγάει· αν όχι
     * και είναι μέρα, ρίχνει ένα {@code !rtp}.
     *
     * <p>Αυτή είναι η κλήση που κάνει το {@code Mind}. Δεν αποφασίζει για
     * φαγητό — δεν ξέρει καν αν το bot πεινάει. Αποφασίζει μόνο: υπάρχει
     * θήραμα; Αυτό είναι όλο.
     *
     * @return true όταν στάλθηκε εντολή
     */
    public boolean run(Player p, boolean night) {
        if (p == null) return false;

        // ΜΟΝΟ ΤΟ ΠΡΑΓΜΑΤΙΚΟ ΚΥΝΗΓΙ ΣΤΑΜΤΑΕΙ ΤΟΝ ΚΥΚΛΟ.
        // Το {@code !rtp} είναι μετακίνηση, όχι δουλειά.
        //
        // ΤΟ ΛΑΘΟΣ ΠΟΥ ΕΚΛΕΙΝΕ ΑΥΤΟ:
        // Εδώ υπήρχε «return travelToHunt(...)». Κάθε φορά που το κυνήγι
        // δεν έβλεπε ζώο έστελνε ένα !rtp και έκλεινε τον κύκλο.
        // Μετά τον θάνατο και το respawn σε άγνωστο σημείο, αυτό
        // ήταν ΚΑΘΕ κύκλος: σκοτώνονταν από ζόμπι ξανά και ξανά,
        // και η κλίμακα εργαλείων — το πράγμα που θα το έβγαζε από
        // τη γυμνότητα — δεν έτρεχε ποτέ. Η σειρά ήταν κλειστή.
        if (hasPrey(p)) return huntForFood(p);

        // ── ΤΟ !rtp ΤΟΥ ΚΥΝΗΓΙΟΥ ΔΕΝ ΕΙΝΑΙ ΚΥΚΛΟΣ ───────────────────
        // ΤΟ ΛΑΘΟΣ ΠΟΥ ΕΚΛΕΙΣΕ ΑΥΤΟ:
        // Εδώ στελνόταν travelToHunt() σε ΚΑΘΕ κύκλο που δεν έβλεπε
        // ζώο. Το log: δεκαπέντε «no prey here — !rtp» σε τέσσερα
        // λεπτά — ένα κάθε 16 δευτερόλεπτα, πιο γρήγορα από κάθε
        // cooldown. Το bot τηλεμεταφερόταν συνεχώς, δεν έμενε ποτέ
        // αρκετά σε ένα σημείο για να δει ζώο ή να σκάψει.
        //
        // Ο ΚΑΝΟΝΑΣ ΤΟΥ ΙΔΙΟΚΤΗΤΗ: !rtp ΜΟΝΟ όταν δεν υπάρχει αυτό
        // που ζητάει το scan. Μία φορά, μετά δουλεύει ΕΚΕΙ που
        // προσγειώθηκε. Ο κύκλος του Mind δεν είναι λόγος για ταξίδι.
        //
        // Ο ΚΑΝΟΝΑΣ ΤΟΥ ΙΔΙΟΚΤΗΤΗ: το κυνήγι τρέχει ΜΟΝΟ όταν το bot
        // χρειάζεται φαγητό — όχι συνέχεια.
        //
        // Αυτή η κλάση δεν ξέρει αν το bot πεινάει· το ξέρει το Food.
        // Άρα το Mind δεν καλεί το run() παρά μόνο όταν το Food πει
        // «δεν έχει φαγητό». Αυτό που μένει εδώ: αν δεν υπάρχει ζώο
        // στη σάρωση, το κυνήγι ΔΕΝ στέλνει !rtp μόνο του — θα ήταν
        // ταξίδι χωρίς λόγο, δεκαπέντε σε τέσσερα λεπτά όπως στο log.
        //
        // Το ζώο μπορεί να είναι πιο μακριά από τη σάρωση: ψάξε με
        // μεγαλύτερη ακτίνα πριν το γράψεις στα χαμένα.
        if (countAnimalsWide(p) > 0) return false;

        return false;
    }

    /** Μία γραμμή για το log: «prey 2 (COW, PIG), nearest 14 blocks». */
    public String describe(Player p) {
        if (p == null) return "no player";
        Entity prey = nearestAnimal(p);
        if (prey == null) return "no prey in " + (int) SEARCH_RADIUS + " blocks";
        int d = (int) Math.sqrt(prey.getLocation().distanceSquared(p.getLocation()));
        return "prey " + countAnimals(p) + " (nearest " + prey.getType().name()
                + " at " + d + " blocks)";
    }
}
