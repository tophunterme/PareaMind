package gr.parea.mind.core;

import org.bukkit.Location;
import org.bukkit.entity.Player;

import java.util.HashSet;
import java.util.Locale;
import java.util.Set;
import java.util.function.Consumer;

/**
 * Το «κράτα απόθεμα» — ο λογαριασμός των τσέπες.
 *
 * <p>Βγήκε από το {@code Mind} γιατί είναι το πιο απομονωμένο κομμάτι του: δεν
 * καλεί τη σκάλα, και η σκάλα δεν το καλεί. Ξέρει μόνο τι κουβαλάει το bot και
 * τι δέχεται ο shop.
 *
 * <p>Ο κανόνας είναι ένας: <b>κρατάμε απόθεμα, πουλάμε το πλεόνασμα.</b> Με 12
 * cobblestone και 12 sticks το bot φτιάχνει όλα τα πέτρινα εργαλεία μία φορά
 * (9 + 9) και δεν ξαναρχίζει από το μηδέν την επόμενη μέρα. Τα logs και τα
 * planks κρατούνται για τον ίδιο λόγο, στο ξύλο.
 *
 * <p>Η μνήμη ΔΕΝ είναι δουλειά αυτής της κλάσης: όταν ο shop αρνηθεί, το
 * {@link #markRefused(String)} σημειώνει το αντικείμενο εδώ, και το {@code Mind}
 * γράφει το μάθημα στη δική του μνήμη.
 */
public final class KeepInventory {

    /** Πόσα κρατάμε πάντα από κάθε υλικό της σκάλας. */
    private static final int RESERVE = 12;

    /** Κάτω από τόσα τεμάχια δεν αξίζει κύκλο. */
    private static final int MIN_SELL = 8;

    /** Κάτω από τόσα τεμάχια, το απόθεμα ξαναγεμίζει. */
    private static final int RESTOCK_FLOOR = 4;

    /** Πόσο μακριά βγαίνει το bot όταν δεν έχει δουλειά στο σπίτι. */
    /**
     * The house chest. Two blocks past the bed, same level, read off the F3
     * screen: Block -4399 70 -3505.
     *
     * <p>The client right-clicks these coordinates from where the bot stands,
     * exactly as it does for the bed — no walk, no pathfinding, no trip into
     * the dark.
     */
    public static final int CHEST_X = -4399;
    public static final int CHEST_Y = 70;
    public static final int CHEST_Z = -3505;

    /**
     * Delay between two chest clicks, in milliseconds.
     *
     * <p>The owner asked for two seconds between clicks, one stack at a time.
     * Twenty slot clicks in one burst make the server drop them and desync
     * the window: the items stay in the pockets and the bot believes it
     * emptied itself.
     */
    private static final long CHEST_CLICK_MS = 2000L;

    private static final int EXIT_MIN = 40;
    private static final int EXIT_MAX = 70;

    /**
     * THE STORE OF THINGS THE SHOP WILL NOT BUY.
     *
     * <p>The owner's rule: an item is offered ONCE. If the shop does not take
     * it, it is remembered here and never offered again — no second attempt,
     * no "offering again next cycle". Red terracotta was offered 1,145 times
     * in one run because nothing ever wrote it down.
     *
     * <p>Aimed at the sell loop only. The chest still stores these items: they
     * are junk to the shop, not to the ladder.
     */
    private final Set<String> refusedItems = new HashSet<>();

    /** How many kinds the shop has turned down so far — for the log. */
    public int refusedCount() { return refusedItems.size(); }

    /** Is this item in the store of things the shop will not buy? */
    public boolean isRefused(String name) {
        return name != null && (refusedItems.contains(name.toUpperCase(Locale.ROOT))
                || refusedItems.contains(name.toLowerCase(Locale.ROOT)));
    }

    /** Το αντικείμενο που ρωτήσαμε τον shop, περιμένοντας απάντηση. */
    private String pendingSale = null;

    /** Το πλήθος που στείλαμε μαζί με το pendingSale. */
    private int pendingSaleAmount = 0;

    /** Πώς στέλνεται μια εντολή και πώς γράφεται ένα log — τα δίνει το Mind. */
    private final Consumer<String> sender;
    private final Consumer<String> logger;

    public KeepInventory(Consumer<String> sender, Consumer<String> logger) {
        this.sender = sender;
        this.logger = logger;
    }

    /** Περιμένει απάντηση από τον shop; Το ChatListener ρωτάει αυτό. */
    public boolean hasPendingSale() { return pendingSale != null; }

    /** Ποιο αντικείμενο ρωτήσαμε — το Mind το γράφει στη μνήμη του. */
    public String pendingItem() { return pendingSale; }

    /**
     * The shop will not buy this — put it in the store for good.
     *
     * <p>Logged with a count, so the log says how much the mind has learned
     * instead of repeating the same offer for ever.
     */
    public void markRefused(String item) {
        if (item == null) return;
        boolean fresh = !isRefused(item);
        refusedItems.add(item.toUpperCase(Locale.ROOT));
        refusedItems.add(item.toLowerCase(Locale.ROOT));
        if (fresh) {
            log("the shop does not buy " + item + " — stored (" 
                    + refusedItems.size() + " kind(s) refused so far).");
        }
    }

    /** Η υπόθεση έκλεισε — καθάρισε την εκκρεμότητα. */
    public void saleDone() {
        pendingSale = null;
        pendingSaleAmount = 0;
    }

    private void log(String s) {
        if (logger != null) logger.accept(s);
    }

    /**
     * Στέλνει μια εντολή στον client με το {@code !} μπροστά.
     *
     * <p>ΤΟ ΛΑΘΟΣ ΠΟΥ ΕΚΛΕΙΣΕ: το {@code Mind.sendToClient} στέλνει ΣΚΕΤΟ
     * κείμενο — το «sellall raw_iron 11» έφτανε στο chat χωρίς {@code /} ή
     * {@code !}, έμενε εκεί σαν απλή κουβέντα, και ο shop δεν απαντούσε ποτέ.
     * Δεκαεπτά φορές. Ο client μεταφράζει το {@code !} σε πραγματική εντολή:
     * αυτό είναι το ίδιο prefix που χρησιμοποιεί το !home.
     */
    /**
     * Send a command the CLIENT must run itself, with {@code @}.
     *
     * <p><b>THE BUG THIS CLOSES.</b> The chest commands went out through
     * {@link #sendCommand}, which prefixes {@code !} — and {@code !} means
     * "send this to the server as a real command". The server answered
     * "Unknown or incomplete command" to /chest -4399 70 -3505 and to
     * /chestfill 9:11 10:52, while the client never opened the lid. Only
     * {@code @} is handled by the mod: the chest, the bed and the sword
     * live there. {@code !} stays for what the server owns — sellall above
     * all.
     */
    private boolean sendToClient(String cmd) {
        if (sender == null) return false;
        sender.accept("@" + cmd);
        return true;
    }

    private boolean sendCommand(String cmd) {
        if (sender == null) return false;
        sender.accept("!" + cmd);
        return true;
    }

    /**
     * Things the mind must NEVER sell and NEVER store in the chest.
     *
     * <p><b>WHAT CAME OUT AND WHY.</b> Ores, ingots, coal, diamond and the
     * chest itself used to be on this list. That was right when the only
     * choice was sell-or-keep: iron is the bot's future and a chest is a
     * block it owns. But the chest is now the store cupboard, and an item on
     * this list is never stored — so the house would have refused to hold
     * its own iron. The ores go in the chest without limit, and the ladder
     * takes them back out when it needs them.
     *
     * <p>Food is first on the list:
     * !sellall inventory sold the bot's food once, and a mind with no food
     * dies of hunger instead of working. Tools, armour and anything metal or
     * gem are how it evolves — selling them is selling its own future.
     */
    static boolean keepForever(String name) {
        return name.endsWith("_PICKAXE") || name.endsWith("_SWORD") || name.endsWith("_AXE")
                || name.endsWith("_SHOVEL") || name.endsWith("_HOE")
                || name.endsWith("_HELMET") || name.endsWith("_CHESTPLATE")
                || name.endsWith("_LEGGINGS") || name.endsWith("_BOOTS")
                || name.equals("BREAD") || name.contains("COOKED") || name.endsWith("_COOKED")
                || name.equals("APPLE") || name.equals("CARROT") || name.equals("POTATO")
                || name.equals("BAKED_POTATO") || name.equals("GOLDEN_CARROT")
                || name.equals("WHEAT") || name.equals("WHEAT_SEEDS")
                || name.equals("STICK") || name.equals("CRAFTING_TABLE")
                || name.endsWith("_PLANKS") || name.equals("CRAFTING_TABLE")
                || name.equals("FURNACE")
                || name.equals("TORCH") || name.equals("BUCKET");
    }

    /**
     * ── ΤΟ ΑΠΟΘΕΜΑ ΞΑΝΑΓΕΜΙΖΕΙ ─────────────────────────────────────────
     *
     * Το {@link #reserveFor} λέει πόσα ΚΡΑΤΑΜΕ. Αυτό εδώ λέει πόσα
     * ΞΑΝΑΦΤΙΑΧΝΟΥΜΕ — γιατί κρατώντας 12 δεν αρκεί αν ποτέ δεν τα φτάσεις.
     * Ο κανόνας: κάτω από {@code RESTOCK_FLOOR} (4) τεμάχια, φτιάξε ως το
     * απόθεμα (12). Πάνω από 4 δεν αγγίζει τίποτα, ώστε να μη στέλνει μια
     * εντολή κάθε κύκλο για ένα τεμάχιο διαφορά.
     *
     * Τα τρία πρώτα φτιάχνονται επί τόπου· το cobblestone σκάβεται, οπότε
     * εκείνο βγαίνει έξω για πέτρα.
     *
     * @return {@code @mine ...} ή {@code !craft ...} ή null όταν το απόθεμα
     *         είναι εντάξει
     */
    String restockCommand(Player p) {
        if (p == null) return null;

        // ΤΟ ΞΥΛΟ ΠΡΩΤΑ: planks και sticks βγαίνουν από αυτό, άρα αν λείπει
        // το log, τίποτα άλλο δεν προχωράει.
        int logs = countOf(p, "OAK_LOG");
        if (logs < RESTOCK_FLOOR) return "@mine oak_log";

        int planks = countOf(p, "OAK_PLANKS");
        if (planks < RESTOCK_FLOOR) return "!craft oak_planks";

        int sticks = countOf(p, "STICK");
        if (sticks < RESTOCK_FLOOR) return "!craft stick";

        int cobble = countOf(p, "COBBLESTONE");
        if (cobble < RESTOCK_FLOOR) return "@mine stone";

        return null;                                   // το απόθεμα είναι εντάξει
    }

    /** Πόσα τεμάχια από ένα υλικό κουβαλάει, όπου κι αν βρίσκονται. */
    private int countOf(Player p, String name) {
        int total = 0;
        for (var stack : p.getInventory().getContents()) {
            if (stack == null || stack.getType().isAir()) continue;
            String n = stack.getType().name();
            if (name.equals("COBBLESTONE")
                    && (n.startsWith("COBBLESTONE") || n.equals("COBBLED_DEEPSLATE"))) {
                total += stack.getAmount();
            } else if (n.equals(name) || n.endsWith("_" + name)) {
                total += stack.getAmount();
            }
        }
        return total;
    }

    /** The one item worth offering to the shop right now, or null. */
    /** Πόσα τεμάχια από κάθε υλικό κρατάμε ΠΑΝΤΑ, για να μη ξαναψάχνουμε. */
    static int reserveFor(String name) {
        if (name.startsWith("COBBLESTONE") || name.equals("COBBLED_DEEPSLATE")) return 12;
        if (name.equals("STICK")) return 12;
        if (name.endsWith("_LOG")) return 12;
        if (name.endsWith("_PLANKS")) return 12;
        return 0;
    }

    /**
     * Sell everything except what the ladder needs and what the chest keeps.
     *
     * <p>The owner's rule, one line: sell everything but the ladder materials
     * (wood, planks, sticks, cobblestone) and the ores, which now live in the
     * chest. Tools, armour and food stay on the body — a bot that sells its
     * pickaxe cannot work tomorrow.
     *
     * <p>Ores came into this test the day the chest arrived: they used to be
     * unsellable, which was right when there was nowhere to put them. Now the
     * chest is the store and selling iron is selling the gear it has not built
     * yet.
     */
    private static boolean notForSale(String name) {
        if (keepForever(name)) return true;
        return name.equals("IRON_INGOT") || name.equals("GOLD_INGOT")
                || name.equals("RAW_IRON") || name.equals("IRON_ORE")
                || name.equals("DEEPSLATE_IRON_ORE") || name.equals("DEEPSLATE_GOLD_ORE")
                || name.equals("RAW_COPPER") || name.equals("RAW_GOLD")
                || name.equals("COPPER_INGOT") || name.equals("DIAMOND")
                || name.equals("COAL") || name.equals("CHARCOAL")
                || name.equals("REDSTONE") || name.equals("LAPIS_LAZULI")
                || name.equals("EMERALD") || name.equals("CHEST");
    }

    String nextItemToSell(Player p) {
        for (var stack : p.getInventory().getStorageContents()) {
            if (stack == null || stack.getType().isAir()) continue;
            String n = stack.getType().name();
            if (notForSale(n)) continue;
            if (refusedItems.contains(n)
                    || refusedItems.contains(n.toLowerCase(Locale.ROOT))) {
                log("skipping " + n + " — the shop has refused it before.");
                continue;                                      // shop said no before
            }
            // ── ΤΟ ΑΠΟΘΕΜΑ ΜΕΝΕΙ ΣΤΙΣ ΤΣΕΠΕΣ ────────────────────────────
            // Πουλάμε ΜΟΝΟ το πάνω από το όριο. Με 12 cobble και 12 sticks το
            // bot φτιάχνει όλα τα πέτρινα εργαλεία (9 cobble + 9 sticks) μία
            // φορά και δεν ξαναρχίζει από το μηδέν την επόμενη μέρα. Τα 12
            // logs και 12 planks είναι το ίδιο, στο ξύλο.
            int keep = reserveFor(n);
            if (keep > 0 && stack.getAmount() <= keep) continue;
            // ΠΟΣΑ ΣΤΕΛΝΟΥΜΕ: όλα όσα έχουμε, μείον το απόθεμα. Το /sellall
            // δέχεται πλήθος (`/sellall oak_log 24`), άρα δεν είμαστε
            // αναγκασμένοι να δώσουμε ολόκληρο το stack.
            int amount = stack.getAmount() - keep;
            if (amount < 8) continue;                          // not worth a cycle
            pendingSaleAmount = amount;
            return n.toLowerCase(java.util.Locale.ROOT);
        }
        return null;
    }

    /**
     * Sell the load.
     *
     * <p>{@code /sellall inventory} is the real command — plain {@code /sellall}
     * is only the family name and answers with its usage line, and
     * {@code /sellall <item>} needs the exact item name. The inventory form
     * sells everything the shop recognises in one go, from wherever it sits, so
     * nothing has to be moved into the hand first.
     *
     * <p>Run from the code, every cycle, because money in a pocket is money a
     * mob can take. The model was asked to do this and did it zero times in six
     * loads of sand — same lesson as the respawn, the !home and the prefix.
     *
     * @return true when a sale was sent this cycle
     */
    boolean sellTheLoad(Player p) {
        String item = nextItemToSell(p);
        if (item == null) {
            // Nothing we are allowed to sell. Not a failure — just no work for
            // the shop right now.
            return false;
        }

        pendingSale = item;
        boolean sent = sendCommand("sellall " + item + " " + pendingSaleAmount);
        log("offering " + pendingSaleAmount + " x " + item
                + " to the shop (keeping " + reserveFor(item.toUpperCase(java.util.Locale.ROOT))
                + "). " + (sent ? "sent." : "NOT sent."));
        return sent;
    }

    /**
     * Open the house chest — one right-click on its coordinates.
     *
     * <p>The client does the click from where the bot stands, the same way it
     * uses the bed. Nothing has to be walked to and no path has to be found,
     * which is why this works at night when nothing else may move.
     */
    /**
     * The stack list waiting for the chest to be open.
     *
     * <p>Set by {@link #emptyIntoTheChest} and sent by {@link #flushChest}, which
     * the Mind calls on the cycle AFTER the open. Two separate steps, because the
     * client cannot click a window that does not exist yet.
     */
    private String pendingChestSlots = null;

    /** Is a fill waiting for the lid to come up? */
    public boolean hasQueuedChest() { return pendingChestSlots != null; }

    /**
     * Send the queued stack list. Called one cycle after the open.
     *
     * @return true when a list went out
     */
    public boolean flushChest() {
        if (pendingChestSlots == null) return false;
        String list = pendingChestSlots;
        pendingChestSlots = null;
        sendToClient("chestfill " + list);
        log("chest is open — sending the queued stacks: [" + list + "]");
        return true;
    }

    public boolean openChest() {
        boolean sent = sendToClient("chest " + CHEST_X + " " + CHEST_Y + " " + CHEST_Z);
        log("opening the chest at " + CHEST_X + " " + CHEST_Y + " " + CHEST_Z
                + ". " + (sent ? "sent." : "NOT sent."));
        return sent;
    }

    /**
     * Put everything into the chest except the reserve.
     *
     * <p>The rule, exactly as the owner set it: whatever is left in the pockets
     * goes in — ores without limit, and anything the shop will not buy — while
     * the twelve of each ladder material stay where they are. Tools, armour and
     * food are never stored either: a bot that banks its pickaxe cannot work
     * tomorrow.
     *
     * <p>The client clicks one stack every two seconds. It is told WHICH slots
     * and how many of them, so it never has to guess what to keep.
     *
     * @return the number of stacks sent to the chest this call
     */
    public int emptyIntoTheChest(Player p) {
        if (p == null) return 0;
        StringBuilder slots = new StringBuilder();
        int count = 0;
        var inv = p.getInventory();
        var contents = inv.getStorageContents();
        for (int i = 0; i < contents.length; i++) {
            var stack = contents[i];
            if (stack == null || stack.getType().isAir()) continue;
            String n = stack.getType().name();
            if (keepForever(n)) continue;
            // The reserve stays in the pockets: twelve of each ladder material,
            // else the bot banks the very wood and stone it builds with.
            if (stack.getAmount() <= reserveFor(n)) continue;
            int amount = stack.getAmount() - reserveFor(n);
            slots.append(i).append(":").append(amount).append(" ");
            count++;
        }
        if (count == 0) return 0;

        // ── ONLY THE OPEN GOES OUT FROM HERE ──────────────────────────
        // THE BUG THIS CLOSES: chest and chestfill were sent in the same
        // instant — both visible in chat at 01:44:44 — so the fill list
        // reached the client twenty seconds before any window existed, and
        // by the time the lid did open the list had been thrown away. The
        // whole job sold the load instead of storing it.
        //
        // So this sends the OPEN and nothing else. The list is kept here and
        // handed to the client on the next cycle, when the lid is already up.
        pendingChestSlots = slots.toString().trim();
        sendToClient("chest " + CHEST_X + " " + CHEST_Y + " " + CHEST_Z);
        log("opening the chest; " + count + " stack(s) queued for the next step: ["
                + pendingChestSlots + "]");
        return count;
    }

    /**
     * Take the ladder materials back out of the chest — used after a death.
     *
     * <p>What it asks for is what the ladder cannot start without: wood for the
     * planks, sticks and the first pickaxe, stone for the rest. The client takes
     * full stacks with shift-clicks, one every two seconds.
     */
    public boolean restockFromChest() {
        boolean sent = sendToClient("chesttake oak_log cobblestone stick oak_planks");
        log("restocking from the chest. " + (sent ? "sent." : "NOT sent."));
        return sent;
    }

    /**
     * Has the bot anything left worth storing?
     *
     * <p>Asked before opening the chest, so an empty-handed bot does not stand
     * at the lid clicking at nothing every cycle.
     */
    public boolean hasSomethingToStore(Player p) {
        if (p == null) return false;
        for (var stack : p.getInventory().getStorageContents()) {
            if (stack == null || stack.getType().isAir()) continue;
            String n = stack.getType().name();
            if (keepForever(n)) continue;
            if (stack.getAmount() > reserveFor(n)) return true;
        }
        return false;
    }

    /**
     * The mind is home, the pockets are empty, and there is nothing to sell.
     * It must NOT stand in the doorway for ever — the ladder can only work
     * outside. So the plugin walks it out itself: a random spot between
     * EXIT_MIN and EXIT_MAX blocks away, fresh ground every time, so it never
     * digs the same hole twice.
     *
     * @return true when a walk-out was sent
     */
    boolean stepOutside(Player p, Location home) {
        java.util.Random rnd = new java.util.Random();
        double dist = EXIT_MIN + rnd.nextInt(EXIT_MAX - EXIT_MIN + 1);
        double angle = rnd.nextDouble() * Math.PI * 2;

        int tx = (int) Math.round(home.getX() + Math.cos(angle) * dist);
        int tz = (int) Math.round(home.getZ() + Math.sin(angle) * dist);
        int ty = p.getLocation().getBlockY();

        String cmd = "@goto " + tx + " " + ty + " " + tz;
        sendCommand(cmd);
        log("stepping out — " + (int) dist + " blocks from home. sent [" + cmd + "]");
        return true;
    }
}
