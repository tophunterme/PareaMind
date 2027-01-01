package gr.parea.mind.core;

import gr.parea.mind.MindConfig;
import gr.parea.mind.PareaMind;
import gr.parea.mind.ai.LlmClient;
import gr.parea.mind.ai.Prompt;
import gr.parea.mind.ai.LlmClient.Msg;
import gr.parea.mind.memory.PersistentMemory;
import gr.parea.mind.memory.Critic;
import gr.parea.mind.memory.SkillLibrary;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;

import org.bukkit.Bukkit;
import org.bukkit.Location;
import org.bukkit.entity.Player;

import java.time.LocalTime;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/**
 * One autonomous mind.
 *
 * <p>The mind is a real player on the server. It never touches the game world
 * directly: it observes the player entity, asks the LLM what to do, and issues
 * commands in chat. The client's PareaClient mod runs {@code @} lines through
 * Baritone and turns {@code !} lines into real server commands.
 *
 * <p>The prompt is built in three parts, and the order matters: the long schema
 * goes to the system message, the world picture goes to the user message, and
 * the rules that must never be missed are repeated at the very END of the user
 * message — a small model remembers best what it read last.
 */
public final class Mind {

    private final PareaMind plugin;
    private final MindConfig cfg;
    private final LlmClient llm;
    private final PersistentMemory memory;

    /**
     * The ladders that have already worked, kept so the mind does not re-derive
     * them. This is the Voyager idea in the shape this plugin can carry: no
     * frontier model writing code, just the command sequence that a task needed
     * last time it succeeded — remembered and replayed.
     */
    private final SkillLibrary skills;

    /** The skill currently being replayed, if any. */
    private String runningSkill = null;
    /** Cycles spent on the running skill before it is judged. */
    private int runningSkillCycles = 0;

    private final String name;

    private long lastDecision = 0L;
    private volatile boolean chatCyclePending = false;
    private long lastWearAttempt = 0L;
    private long lastSpeak = 0L;
    private boolean thinking = false;
    private boolean respawning = false;

    /**
     * An rtp trip in progress. While it lasts the mind is allowed to work
     * around the landing spot instead of being pulled home by the leash.
     */
    private Location tripAnchor = null;
    private int tripCyclesLeft = 0;

    /**
     * A trip after !rtp ends when the day does. There is no cycle counter any
     * more: the world clock decides, and the clock is the same one the mobs
     * obey. A frozen-clock server stays in daylight, so the trip simply lasts
     * until the sun goes down.
     */


    private final List<String> inbox = new ArrayList<>();

    private Location lastPos;
    private int stuckTicks = 0;
    private String lastRefusal = null;

    /** Past this distance from home, only darkness should keep it out there. */
    private static final double STRANDED_DISTANCE = 200.0;

    /**
     * How far the mind must be before the plugin walks it home. Kept well
     * above {@link #AT_HOME_WITHIN} so the two can never fight: one cycle
     * said "you are home" while the next said "walk 7014 blocks".
     */
    private static final double WALK_HOME_ABOVE = 600.0;

    /** How close counts as "home" for arrival, and for the walk's own check. */
    /**
     * Πόσο κοντά μετράει ως «είμαι σπίτι».
     *
     * <p>Το σπίτι είναι 5x7 — δέκα blocks είναι αρκετά για να πει
     * «είμαι μέσα».
     */
    private static final double AT_HOME_WITHIN = 10.0;

    /**
     * Το κρεβάτι του σπιτιού.
     *
     * <p>Από το F3 του ιδιοκτήτη: {@code Block: -4403 70 -3509}. Είναι
     * δίπλα στο home — δύο blocks πιο πέρα — αλλά ο client δεν μπορεί να
     * το βρει σαρώνοντας, γιατί το bot δεν στέκεται πάντα μέσα στο σπίτι.
     * Του το δίνουμε, και το {@code @sleep} φεύγει με συντεταγμένες.
     */
    private static final int BED_X = -4403;
    private static final int BED_Y = 70;
    private static final int BED_Z = -3509;

    /**
     * The ring around home the mind must not touch. Everything inside it is the
     * owner's land — the mind leaves, works, and comes back; it does not carve
     * up the garden it stands in. Inside this radius the only commands allowed
     * are the ones that take it OUT of the radius, plus selling at night.
     */
    private static final double HOME_SAFETY_RADIUS = 15.0;

    /**
     * True once the mind is actually HOME for this night.
     *
     * <p>It is set when the mind is standing at its home, never when a !home
     * leaves this method: a teleport can fail, and a latch keyed on the command
     * would then lock the mind out of the only command that could save it.
     * Cleared at dawn, so one night costs one trip home — not one per cycle.
     */
    private boolean homeDoneForTheNight = false;

    /** True once the chest has been filled this cycle — never twice a cycle. */
    private boolean chestDoneThisCycle = false;

    /**
     * The bot died and has not restocked yet.
     *
     * <p>Set when the death is noticed, cleared when the chest has handed the
     * ladder materials back. It is deliberately NOT a goal: it is a state of
     * the body, and goals no longer live in the file.
     */
    private boolean chestAfterDeath = false;

    /**
     * Το @stop της νύχτας βγήκε ήδη αυτό το βράδυ;
     *
     * <p>Το @stop δεν είναι κακό από μόνο του — κακό γίνεται
     * όταν βγαίνει κάθε κύκλο, γιατί τότε κόβει και κάθε
     * διαδρομή που μόλις άρχισε. Ένα τη νύχτα,
     * και ξαναμηδενίζει στην αυγή.
     */
    private boolean stoppedForTheNight = false;

    /** Πόσες φορές απέτυχε στη σειρά ο τρέχων στόχος· στις 5 τον βάζουμε στην άκρη. */
    private int goalFailures = 0;
    private boolean waitingForDawn = false;

    /** The last "say" line, so the same sentence is never repeated twice. */
    private String lastSaid = null;

    /**
     * When the mind last spoke to the players. It says something at most ONCE
     * AN HOUR, and only when it has a sentence of its own to say — the owner
     * asked for a quiet chat, not a bot narrating every cycle.
     */
    private long lastSpokeToChat = 0L;
    private static final long SPEAK_EVERY_MS = 60 * 60 * 1000L;

    /** Consecutive cycles the shop answered "nothing to sell". */
    private int emptySaleStreak = 0;


    /** True from the moment the mind reaches home: the walk is over for the day. */
    private boolean homeForTheDay = false;

    /** The home, read from config.yml once and then reused. */
    private Location cachedHome = null;

    /**
     * Set by the chat listener from config.yml. When it is false the plugin's
     * own command lines are not broadcast, so players see the mind talk and
     * never see the machinery underneath.
     */
    private boolean showCommandsInChat = true;

    private String currentGoal = "get established: find food, a safe spot, and start gathering";

    private final Map<String, Long> commandHistory = new ConcurrentHashMap<>();

    public Mind(PareaMind plugin, MindConfig cfg, LlmClient llm, PersistentMemory memory,
                SkillLibrary skills, String name) {
        this.skills = skills;
        this.plugin = plugin;
        this.cfg = cfg;
        this.llm = llm;
        this.memory = memory;
        this.name = name;
        this.showCommandsInChat = cfg.showCommandsInChat();

        // ΟΙ ΣΤΟΧΟΙ ΔΕΝ ΔΙΑΒΑΖΟΝΤΑΙ ΑΠΟ ΤΗ ΜΝΗΜΗ.
        // ΤΟ ΛΑΘΟΣ ΠΟΥ ΕΚΛΕΙΣΕ ΑΥΤΟ: το AI_pinellopi.yml κρατούσε επτά
        // στόχους — «make a stone axe», «make a stone sword» — που το
        // bot είχε ΗΔΗ εκπληρώσει. Ολοκληρωμένος στόχος δεν είναι
        // στόχος, είναι ιστορικό, και το prompt του έλεγε να ξαναφτιάξει
        // πράγματα που κρατούσε στην τσέπη.
        //
        // ΔΕΝ ΧΑΝΕΤΑΙ ΤΙΠΟΤΑ: η σκάλα δεν κοιτάει ποτέ τη μνήμη. Κοιτάει
        // τις τσέπες (!pick, !stonePick, !axe, !sword), άρα αν σπάσει
        // ένα εργαλείο το ξαναφτιάχνει — ο στόχος θα ξαναγραφτεί μόνος
        // του από το setGoalIfChanged. Οι στόχοι ήταν διακοσμητικοί.
    }

    public String name() { return name; }
    public String goal() { return currentGoal; }

    /** Περιμένει ακόμα απάντηση από τον shop; Το ChatListener ρωτάει αυτό. */
    public boolean hasPendingSale() { return keep.hasPendingSale(); }

    /**
     * Ο τρέχων στόχος, ΜΟΝΟ στη μνήμη του προγράμματος.
     *
     * <p><b>ΔΕΝ ΓΡΑΦΕΙ ΠΙΑ ΣΤΟΝ ΦΑΚΕΛΟ.</b> Οι στόχοι ήταν διακοσμητικοί:
     * κανείς δεν τους διάβαζε για να αποφασίσει — η σκάλα κοιτάει τις
     * τσέπες. Το AI_pinellopi.yml κρατούσε επτά ολοκληρωμένους στόχους
     * («make a stone axe») και το prompt ζητούσε πράγματα που το bot
     * είχε στην τσέπη. Ο στόχος ζει όσο ο κύκλος που τον έθεσε.
     */
    public void setGoal(String goal) {
        if (goal == null || goal.isBlank()) return;
        currentGoal = goal.trim();
    }

    public boolean shouldDecide(long now) {
        if (thinking) return false;
        if (chatCyclePending) return true;   // a person is waiting — decide now
        return now - lastDecision >= cfg.cycleSeconds() * 1000L;
    }

    public void hear(String speaker, String message) {
        synchronized (inbox) {
            inbox.add(speaker + ": " + message);
            if (inbox.size() > 20) inbox.remove(0);
        }
    }

    /**
     * The home the mind is tied to, read straight from the plugin config:
     *
     * <pre>
     * minds:
     *   AI_pinellopi:
     *     home: "-4398 70 3507"
     * </pre>
     *
     * <p>Returns null when it is missing or unreadable, and everything that
     * depends on it is simply skipped.
     */
    private Location homeLocation() {
        // Read ONCE and keep it. Reading the config on every single call meant
        // two calls in the same cycle could disagree — and they did: the walk
        // and the arrival check measured 7014 and 1 for the same spot.
        if (cachedHome != null) return cachedHome;

        try {
            String raw = plugin.getConfig().getString("minds." + name + ".home");
            if (raw == null || raw.isBlank()) {
                plugin.getLogger().warning(name + ": minds." + name + ".home is empty.");
                return null;
            }

            String[] p = raw.trim().split("\\s+");
            if (p.length < 3) {
                plugin.getLogger().warning(name + ": home \"" + raw + "\" is not 3 numbers.");
                return null;
            }

            Player me = player();
            if (me == null) return null;

            double x = Double.parseDouble(p[0]);
            double y = Double.parseDouble(p[1]);
            double z = Double.parseDouble(p[2]);
            cachedHome = new Location(me.getWorld(), x, y, z);
            plugin.getLogger().info(name + ": home fixed at " + fmt(cachedHome)
                    + " in " + me.getWorld().getName() + ".");
            return cachedHome;
        } catch (Exception e) {
            plugin.getLogger().warning(name + ": home unreadable: " + e.getMessage());
            return null;
        }
    }

    /** Forget the cached home, so the next call re-reads config.yml. */
    public void forgetHome() {
        cachedHome = null;
    }

    /** Distance ignoring height: what matters is how far you would walk. */
    private static double horizontalDistance(Location a, Location b) {
        double dx = a.getX() - b.getX();
        double dz = a.getZ() - b.getZ();
        return Math.sqrt(dx * dx + dz * dz);
    }

    /** The world clock wrapped into one Minecraft day. */
    private static long gameTime(Player p) {
        return p.getWorld().getTime() % 24000L;
    }

    /** True when it is night in the world: mobs are out and travel is suicide. */
    private boolean isNight(Player p) {
        long t = gameTime(p);
        return t >= 13000 && t <= 23000;
    }

    /**
     * The owner's rule, from the log: the mind mined oak, dusk caught it still
     * out, it hopped with !rtp instead of coming home, and then spent the night
     * walking thousands of blocks back to that landing spot — dying at the same
     * place every thirty seconds, nineteen times in thirty-nine minutes.
     *
     * <p>So the deadline is not nightfall. It is a little before it: while the
     * sun is still up, the day is already over and the only thing left to do is
     * get home. A walk started in daylight is a walk that finishes.
     */
    private boolean isDuskComing(Player p) {
        long t = gameTime(p);
        return t >= 11500 && t < 13000;
    }

    /** No more wandering once dusk comes: from here the day is over. */
    private boolean dayIsOver(Player p) {
        return isDuskComing(p) || isNight(p);
    }

    /**
     * True during the day. On a server with a frozen clock (doDaylightCycle:
     * false) this is whatever hour the world was left at, so a world parked at
     * noon stays "day" for ever — which is exactly what we want.
     */
    private boolean isDay(Player p) {
        long t = gameTime(p);
        return t < 13000 || t > 23000;
    }

    /**
     * How many cycles in a row the same mine target has been sent without the
     * block ever arriving. The log was one long scream of
     *
     *   [Baritone] Unable to find any path to ... stone ... blacklisting
     *   presumably unreachable closest instance...
     *
     * repeated about eighty times, with the same @mine stone every cycle and
     * nothing changing. A command that has failed twice does not deserve a
     * third turn at bat — the mind changes plan instead of headbutting the
     * same wall until nightfall.
     */
    private String lastMineTarget = null;

    /**
     * Το τελευταίο βήμα που στάλθηκε και περιμένει απόδειξη.
     *
     * <p>Ο κύκλος το στέλνει και το ξεχνάει. Αυτό είναι
     * το σημείο που το θυμάται — και το κρίνει στον επόμενο
     * κύκλο, όταν προλαβαίνει να δεί τον κόσμο.
     */
    private String pendingStep = null;

    /** Πότε στάλθηκε το pendingStep. */
    private long pendingStepAt = 0L;

    /** Πόσο περιμένουμε πριν πούμε «απέτυχε». */
    private static final long STEP_PATIENCE_MS = 90_000L;

    /**
     * Το prompt που διαβάστηκε από τα .md — μία φορά, όχι κάθε κύκλο.
     *
     * <p>Το {@code null} σημαίνει «δεν το έχουμε διαβάσει ακόμα».
     * Ένα κενό κείμενο σημαίνει «τα διαβάσαμε και δεν υπάρχουν» —
     * και τότε πέφτουμε στο {@link Prompt}, ώστε το plugin να μη σπάσει.
     */
    private String loadedPrompt = null;
    private int mineAttempts = 0;
    private static final int MINE_ATTEMPTS_MAX = 2;

    /** The last "no path" line the client reported, and when. */
    private long lastNoPath = 0L;

    /**
     * The crafting twin of the mine counter.
     *
     * <p>The log showed !craft wooden_pickaxe sent seven times in twenty-three
     * minutes, and every single one came back
     *
     *   [InstaCraft] You don't have the required materials to craft WOODEN_PICKAXE
     *
     * The mind never read that answer — it had no idea it had failed, so it
     * asked again, and again, all night. InstaCraft does not accept a recipe it
     * cannot match, so repeating it changes nothing: two failures and the mind
     * stops, goes back to getting the materials, and only then tries again.
     */
    private String lastCraftItem = null;
    private int craftAttempts = 0;
    private static final int CRAFT_ATTEMPTS_MAX = 2;

    /** True when the client reported InstaCraft turning a craft down. */
    private void noteCraftFailure(String line) {
        if (line == null) return;
        String low = line.toLowerCase(java.util.Locale.ROOT);
        if (low.contains("required materials") || low.contains("don't have")
                || low.contains("cannot craft")
                || (low.contains("instacraft") && low.contains("fail"))) {
            craftAttempts = Math.max(craftAttempts, CRAFT_ATTEMPTS_MAX);
            lastCraftFailed = true;
        }
    }
    private boolean lastCraftFailed = false;

    /** Count a craft command against its item; two misses is a dead end. */
    private void rememberCraftAttempt(String step) {
        if (step == null || !step.startsWith("!craft ")) return;
        String item = step.substring("!craft ".length()).trim();
        if (item.equalsIgnoreCase(lastCraftItem)) {
            craftAttempts++;
        } else {
            lastCraftItem = item;
            craftAttempts = 1;
        }
        lastCraftFailed = false;
    }

    /**
     * Count a mine command against its target. The same target twice in a row
     * with no block arriving is a dead end — see the give-up gate in the
     * mission.
     */
    private void rememberMineAttempt(String step) {
        if (step == null || !step.startsWith("@mine ")) {
            // Any other command is progress; the count resets.
            if (step != null) { lastMineTarget = null; mineAttempts = 0; }
            return;
        }
        String target = step.substring("@mine ".length()).trim();
        if (target.equalsIgnoreCase(lastMineTarget)) {
            mineAttempts++;
        } else {
            lastMineTarget = target;
            mineAttempts = 1;
        }
    }

    /** The commands issued since the current goal began, in order. */
    private final List<String> ladderSoFar = new ArrayList<>();

    /** Remember one command against the goal it was issued for. */
    private void traceLadderStep(String step) {
        if (step == null) return;
        ladderSoFar.add(step);
        if (ladderSoFar.size() > 24) ladderSoFar.remove(0);   // a ladder is short
    }

    /** The commands that made up the ladder, as a skill's steps. */
    private List<String> ladderTrace() {
        return new ArrayList<>(ladderSoFar);
    }

    /** A new goal starts a fresh trace. */
    private void resetLadderTrace() {
        ladderSoFar.clear();
    }

    /**
     * Both ladders finished: the stone tools are made AND the iron armour is
     * on. This is the single test the gear ladder stops on, and it is read
     * from the body — worn armour, not inventory — so the mind cannot think it
     * is dressed while the pieces sit in a pocket.
     */
    private boolean ironGearDone(Player p) {
        boolean helmet = false, chest = false, legs = false, boots = false;
        // WORN *OR* CARRIED — the whole inventory, not only the armour slots.
        // The old check read the armour slots and nothing else, so a mind
        // holding a full iron set in its pockets reported "missing iron gear"
        // and crafted the same four pieces for ever. Wearing them is a command
        // the client runs; it is not the ladder's condition for being done.
        // Anything missing is still crafted — this only says when to stop.
        for (var stack : p.getInventory().getContents()) {
            if (stack == null || stack.getType().isAir()) continue;
            String n = stack.getType().name();
            if (n.equals("IRON_HELMET")) helmet = true;
            if (n.equals("IRON_CHESTPLATE")) chest = true;
            if (n.equals("IRON_LEGGINGS")) legs = true;
            if (n.equals("IRON_BOOTS")) boots = true;
        }
        return helmet && chest && legs && boots;
    }

    /**
     * Armour in the pockets, nothing on the body?
     *
     * <p>The `@wear armor` step is the last branch of the iron ladder, so it
     * leaves exactly once — and a cycle that a @stop or the model takes eats
     * that one chance. This asks the narrower question, every cycle: is there
     * iron armour carried that is not being worn? Only while the answer is
     * yes does the command go out, so a mind already dressed stays quiet.
     */
    private boolean needsWear(Player p) {
        boolean carried = false;
        for (var s : p.getInventory().getContents()) {
            if (s == null || s.getType().isAir()) continue;
            String n = s.getType().name();
            if (n.equals("IRON_HELMET") || n.equals("IRON_CHESTPLATE")
                    || n.equals("IRON_LEGGINGS") || n.equals("IRON_BOOTS")) {
                carried = true;
                break;
            }
        }
        if (!carried) return false;

        boolean helmet = false, chest = false, legs = false, boots = false;
        for (var s : p.getInventory().getArmorContents()) {
            if (s == null || s.getType().isAir()) continue;
            String n = s.getType().name();
            if (n.equals("IRON_HELMET")) helmet = true;
            if (n.equals("IRON_CHESTPLATE")) chest = true;
            if (n.equals("IRON_LEGGINGS")) legs = true;
            if (n.equals("IRON_BOOTS")) boots = true;
        }
        return !(helmet && chest && legs && boots);
    }


    /** True while Baritone is actually grinding through a mine job. */
    private boolean baritoneIsMining(Player p) {
        if (lastNoPath == 0L) return false;
        // A "no path" line in the last few seconds means it is NOT mining.
        return System.currentTimeMillis() - lastNoPath > 5000L;
    }

    /** The client reports a Baritone path failure; we count it. */
    private void noteMineFailure(String line) {
        if (line == null) return;
        String low = line.toLowerCase(java.util.Locale.ROOT);
        if (low.contains("unable to find any path")
                || low.contains("blacklisting presumably unreachable")) {
            lastNoPath = System.currentTimeMillis();
        }
    }

    /** Cheap, no LLM: notice death and being stuck. */
    public void observe() {
        Player p = player();
        if (p == null) return;

        if (p.isDead() || p.getHealth() <= 0.0) {
            if (!respawning) {
                respawning = true;
                forgetTheTrip("died here — not going back");
                note(PersistentMemory.MISTAKES, "died while out working — dangerous ground there");
                memory.save(name);
                plugin.getLogger().info(name + " died; the client will respawn it.");
            }
            return;
        }
        if (respawning) {
            respawning = false;
            // DEATH HANDS THE CYCLE TO THE CHEST.
            // The bot respawns somewhere it has never seen, naked. The one
            // move that gets it working again is home, then the chest: the
            // wood and stone it banked are what the ladder cannot start
            // without. Without this it walks out empty-handed and farms from
            // zero — which is where every "could not craft, missing
            // materials" in the log came from.
            chestAfterDeath = true;
            memory.remember(name, PersistentMemory.LOG, "respawned and back in the world");
            memory.save(name);
        }

        Location now = p.getLocation();
        if (lastPos != null && now.getWorld().equals(lastPos.getWorld())) {
            if (now.distanceSquared(lastPos) < 0.25) {
                stuckTicks++;
                // Six quiet observations in a row is about a minute. Only then is
                // the mind really stuck — and only then does it stop.
                if (stuckTicks == 6) {
                    note(PersistentMemory.MISTAKES, "got stuck on the way — the path was blocked");
                    memory.save(name);
                    issueCommand("@stop");
                }
            } else {
                stuckTicks = 0;
            }
        }
        lastPos = now.clone();
    }

    /**
     * Night, and the mind is not home yet: the plugin walks it home itself.
     *
     * <p>This is deliberately NOT left to the model. A rule in the prompt is
     * advice; this is enforcement. The old version asked the model to send
     * !home after dark, and what came back was twenty-five cycles of "Night,
     * heading home" with an EMPTY command list — the mind talked itself to
     * sleep and never moved. The same lesson as the client's respawn fix: what
     * the code enforces works, what the prompt asks for works about half the
     * time.
     *
     * @return true when the mind was walked home and the cycle should stop here
     */
    private boolean goHomeForTheNight(Player p) {
        if (!isNight(p)) return false;

        Location home = homeLocation();
        if (home == null) {
            plugin.getLogger().warning(name + ": night, but home is not readable — cannot walk home.");
            return false;                                   // cannot be done
        }

        if (!p.getWorld().equals(home.getWorld())) {
            sendNightCommand("home");                       // wrong world: pull it back
            plugin.getLogger().info(name + ": night, wrong world — /home sent.");
            return true;
        }

        double away = horizontalDistance(p.getLocation(), home);
        plugin.getLogger().info(name + ": night check — me " + fmt(p.getLocation())
                + ", home " + fmt(home) + " = " + (int) away + " blocks.");

        if (away <= AT_HOME_WITHIN) {                       // arrived: the night is done
            if (!homeDoneForTheNight) {
                homeDoneForTheNight = true;
                memory.remember(name, PersistentMemory.LOG, "home for the night");
                memory.save(name);
                plugin.getLogger().info(name + ": arrived home for the night.");
        }
            // ── Η ΝΥΧΤΑ ΔΕΝ ΔΙΑΓΝΩΣΚΕΙ, ΚΑΘΑΡΙΖΕΙ ────────────────────────
            // Με το που βγαίνει το !home, τα πάντα σβήνουν. Δεν ψάχνουμε ποιο
            // mission το προκάλεσε — ο κανόνας του ιδιοκτήτη ισχύει για κάθε
            // mission, και για όσα γραφτούν αύριο χωρίς να το θυμηθεί κανείς.
            clearEverythingForTheNight();
        // AND GO TO BED. The night at home is not for idling — the owner's rule
        // is !home AND @sleep. This used to return here and the mind simply
        // waited for dawn, awake, every single night.
        if (!sleptTonight) {
            sleptTonight = true;
            // ΤΟ @stop ΚΑΘΑΡΙΖΕΙ, ΤΟ @sleep ΕΙΝΑΙ Η ΕΠΟΜΕΝΗ ΔΟΥΛΕΙΑ. Ο ύπνος
            // γυρίζει τη νύχτα σε πρωί και το bot δουλεύει, αντί να στέκεται
            // όρθιο ως την αυγή.
            sendNightCommand("stop");
            // ΤΟ @sleep ΠΑΙΡΝΕΙ ΤΙΣ ΣΥΝΤΕΤΑΓΜΕΝΕΣ ΤΟΥ ΚΡΕΒΑΤΙΟΥ.
            // Ο client πλησιάζει μέχρι δύο blocks και κάνει δεξί κλικ
            // ΕΚΕΙ. Χωρίς συντεταγμένες, ο mod σάρωνε γύρω του και μια
            // φορά δεν βρήκε τίποτα — το bot έμεινε ξύπνιο όλη τη νύχτα.
            sendNightCommand("sleep " + BED_X + " " + BED_Y + " " + BED_Z);
            plugin.getLogger().info(name + ": night and home — @stop then @sleep.");
        }
        return true;
    }
 
        // Still away: the plugin walks it home, without asking the model and
        // without passing through the gate that is meant for model commands.
        // ΚΑΙ Η ΑΠΟΣΤΟΛΗ ΠΕΘΑΙΝΕΙ ΕΔΩ: βγαίνει !home, άρα δεν υπάρχει δουλειά.
        clearEverythingForTheNight();
        homeDoneForTheNight = true;               // κλειδώνει με την αποστολή
        boolean sent = sendNightCommand("home");
        plugin.getLogger().info(name + ": walking home — " + (int) away
                + " blocks to go. /home " + (sent ? "SENT to chat." : "was NOT sent."));
        return true;
    }

    /**
     * The day walk home is REMOVED, and that is deliberate.
     *
     * <p>Being far from home is a NIGHT rule. In daylight, far away means it
     * arrived somewhere worth mining — an rtp landing with trees around it.
     * This method used to fire then too, and the overnight log shows exactly
     * what that cost: thirty-three times the mind found materials and set off
     * towards them, and thirty-three times /home was sent in the same second
     * and pulled it back. Zero blocks were ever mined.
     *
     * <p>Kept here as a marker so nobody re-adds it by accident.
     */
    private boolean walkHome(Player p) {
        return false;                        // daytime is for working, not walking home
    }


    /**
     * Turn one {@code <...>} entry into a real command line.
     *
     * <p>The model writes the command as {@code name key=value}, e.g.
     * {@code <mine block=oak_log>} or {@code <craft item=oak_planks>}. This maps
     * the name onto the mark the client needs — {@code @} for the body,
     * {@code !} for the server — and turns {@code key=value} back into the plain
     * argument form the client and the server understand.
     *
     * <p>Nothing here changes a command we already had: the marks and names are
     * exactly what PareaClient and the plugins have been answering all along.
     *
     * @return the command line, or null when the entry is not a command we know
     */
    private String fixBracketCommand(String entry) {
        if (entry == null || entry.isBlank()) return null;

        String e = entry.trim();
        // ── STRIP THE MARK FIRST ──────────────────────────────────────
        // THE BUG THIS CLOSES: on the <...> path the inside is a bare verb
        // ("mine block=oak_log") and the switch below matches "mine". On the
        // JSON path the model writes {"action":"@mine block=oak_log"} and the
        // mark is still attached — so name was "@mine", the switch found no
        // case, and the command was refused. The log was full of it:
        //   "@mine block=oak_log" is not a command — refused.
        // inside a mission that was mining wood at that very moment.
        // One mark, two paths, and only one of them cleaned it up.
        if (e.startsWith("@") || e.startsWith("!") || e.startsWith("/")) {
            e = e.substring(1).trim();
        }
        // name is the first word; the rest is "key=value" pairs
        String name = e.split("\\s+")[0].toLowerCase(java.util.Locale.ROOT);
        String rest = e.length() > name.length() ? e.substring(name.length()).trim() : "";

        // pull the first value out of "block=oak_log count=5"
        String value = "";
        for (String part : rest.split("\\s+")) {
            int eq = part.indexOf('=');
            if (eq > 0 && eq < part.length() - 1) { value = part.substring(eq + 1); break; }
        }
        if (value.isEmpty() && !rest.isEmpty() && !rest.contains("=")) {
            value = rest.replaceAll("[<>]", "").trim();      // bare argument, rare
        }

        switch (name) {
            // ── the body: Baritone ─────────────────────────────────────────
            case "goto":
                return value.isEmpty() ? null : "@goto " + value.replace(",", " ");
            case "goto_block":
            case "path_to_block":
                return value.isEmpty() ? null : "@goto_block " + value;
            case "mine":
            case "mine_block":
                return value.isEmpty() ? null : "@mine " + value;
            case "follow":
                return value.isEmpty() ? null : "@follow " + value;
            case "attack":
            case "kill_mob":
                // ΤΟ ΧΤΥΠΗΜΑ ΤΟ ΑΠΟΦΑΣΙΖΕΙ Ο ΚΩΔΙΚΑΣ.
                // Ο client χτυπάει ΜΟΝΟ HostileEntity και σταματάει
                // μόνο του μετά από 4s χωρίς χτύπημα — ο κύκλος του
                // Mind είναι πιο αργός από αυτό, άρα ένα @attack από
                // το μοντέλο είναι ένα χτύπημα και μετά σιωπή. Το
                // Hunt.run() το κρατάει ζωντανό, κάθε κύκλο.
                return null;
            case "eat":
                // ΤΟ ΦΑΓΗΤΟ ΔΕΝ ΕΙΝΑΙ ΔΙΚΗ ΤΟΥ ΑΠΟΦΑΣΗ ΠΙΑ.
                // Το Food.java κοιτάει HP και energy κάθε κύκλο και στέλνει το @eat μόνο του.
                // Αν το μοντέλο ζητήσει κι αυτό @eat, θα φύγουν ΔΥΟ και θα καεί
                // φαγητό χωρίς λόγο. Ένας κύκλος = μία απόφαση.
                return null;
            case "wear":
            case "equiparmour":
            case "gear":
                return "@wear";
            case "stop":
            case "wait":
                return "@stop";

            // ── the server ────────────────────────────────────────────────
            case "home":
                return "!home";
            case "sethome":
                return "!sethome";
            case "spawn":
                return "!spawn";
            case "sleep":
                return "!sleep";
            case "craft":
                return value.isEmpty() ? null : "!craft " + value;
            case "sellall":
                return value.isEmpty() ? "!sellall inventory" : "!sellall " + value;
            case "rtp":
                return "!rtp";

            // not something we or the client can do
            default:
                return null;
        }
    }

    /** Commands that belong to the SERVER (!). Everything else is Baritone (@). */
    private static final String[] SERVER_COMMANDS = {
            "craft", "sellall", "sell", "home", "sethome", "spawn", "rtp",
            "tpa", "tpaccept", "balance", "shop", "warp", "kit"
    };

    /** Words that look like commands to a language model but are not ones. */
    private static final String[] NOT_A_COMMAND = {
            "gather", "collect", "dig", "get", "find", "obtain", "chop",
            "hunt", "build", "place", "walk", "move", "explore"
    };

    /**
     * The model knows what work to do but forgets the mark: it writes
     * {@code craft stone_pickaxe} or {@code gather cobblestone} instead of
     * {@code !craft stone_pickaxe} and {@code @mine cobblestone}. Both the 7b
     * and the 14b did it. Rather than fight the model, the plugin puts the
     * mark on — the same lesson as the respawn and the !home: what the code
     * enforces works.
     *
     * @return the corrected command, or null when it is not a command at all
     */
    private String fixPrefix(String cmd) {
        String c = cmd.trim();
        if (c.isEmpty()) return null;

        if (c.startsWith("@") || c.startsWith("!")) return c;   // already right

        String low = c.toLowerCase();
        String root = low.replaceFirst("^[/@!]+", "").split("\\s+")[0];

        for (String bad : NOT_A_COMMAND) {
            if (root.equals(bad)) return null;                  // not a command
        }
        for (String srv : SERVER_COMMANDS) {
            if (root.equals(srv)) return "!" + c.replaceFirst("^[/@!]+", "");
        }
        return "@" + c.replaceFirst("^[/@!]+", "");              // Baritone by default
    }

    /**
     * Put a command line where the CLIENT can read it, and nowhere else.
     *
     * <p>Every command the plugin sends goes through here. It travels as a
     * system chat message, which is what the client's chat listener sees — but
     * it is addressed to the bot alone, so no other player's screen ever shows
     * a "@mine stone" or a "!home" flying past. What players see is only what
     * the mind actually SAYS, through {@link #sayOut}.
     */
    private void sendToClient(String line) {
        if (line == null || line.isBlank()) return;

        // ── THE CRITIC, BEFORE EVERY !craft ──────────────────────────────
        // One gate, every command. Every !craft passes through here — the
        // ladder's, the skills', the model's — and this is where the loop stops.
        //
        // THE BUG THIS CLOSES: the `else -> !craft stone_pickaxe` step left
        // blind. The bot asked for a tool it could not make (no sticks, no
        // cobble) and re-sent it for ever, never reaching the iron stage. Now
        // the critic reads the recipe before the line goes out: if something is
        // missing, the step becomes "go and fetch it".
        //
        // THE SECOND BUG THIS CLOSES: when the critic replied "no way to get
        // it" the line was STILL SENT. The gate warned and then dispatched the
        // impossible craft anyway, so the server answered "You don't have the
        // required materials" for half an hour. A warning that lets the command
        // through is not a gate. Now a missing material with no resolvable
        // chain never leaves this method.
        if (line.startsWith("!craft ")) {
            Player me = player();
            if (me != null) {
                String item = line.substring("!craft ".length()).trim();
                String missing = Critic.whatIsMissing(me, java.util.List.of(line));
                if (missing != null) {
                    String fix = Critic.resolve(me, item);
                    if (fix != null) {
                        plugin.getLogger().info(name + ": [!craft " + item
                                + "] cannot run — missing " + missing
                                + "; going for [" + fix + "]");
                        line = fix;              // take the deepest workable step
                    } else {
                        // The critic found no chain down. Name what is missing
                        // and, if that material can be gathered at all, go and
                        // gather it instead of asking the server for a craft
                        // that cannot succeed.
                        String hunt = Critic.huntFor(missing);
                        if (hunt != null) {
                            plugin.getLogger().info(name + ": [!craft " + item
                                    + "] cannot run — missing " + missing
                                    + "; going for the material: [" + hunt + "]");
                            line = hunt;
                        } else {
                            plugin.getLogger().info(name + ": [!craft " + item
                                    + "] dropped — missing " + missing
                                    + " and no source known for it yet.");
                            return;
                        }
                    }
                }
            }
        }

        // ONLY the bot receives it. Bukkit.getServer().sendMessage() would put
        // it on every player's screen — that is why "@mine sand" was still
        // visible to everyone after the last build.
        Player bot = player();
        if (bot != null) {
            bot.sendMessage(net.kyori.adventure.text.Component.text(line));
        }
    }

    /**
     * The plugin's own server command. It does not pass through
     * {@link #issueCommand}: that gate exists to police what the MODEL asks
     * for, and applying it to the plugin's own decisions is how a valid !home
     * ended up silently swallowed.
     *
     * @return true when the line was sent
     */
    private boolean sendNightCommand(String body) {
        if (body == null || body.isBlank()) return false;
        String line = "!" + body.trim();
        sendToClient(line);
        plugin.getLogger().info(name + ": sent [" + line + "]");
        return true;
    }

    /**
     * True when the mind is standing at its home, in the right world, alive.
     *
     * <p>This is the switch the whole new deal hangs on: arrive home once, and
     * from then on the day is spent WORKING FROM HOME instead of walking.
     */
    private boolean atHome(Player p) {
        Location h = homeLocation();
        if (h == null || p == null) return false;
        if (!p.getWorld().equals(h.getWorld())) return false;
        return horizontalDistance(p.getLocation(), h) <= AT_HOME_WITHIN;
    }

    /** Ο λογαριασμός των τσέπες: τι κρατάμε, τι πουλάμε. Δικό του αρχείο. */
    private final KeepInventory keep = new KeepInventory(this::sendToClient, this::logLine);

    /** Το φαγητό: ένα αρχείο, μία αλήθεια. Δικό του, όπως και το KeepInventory. */
    private final Food food = new Food(this::sendToClient, this::logLine);

    /** Το κυνήγι: rtp, σάρωση, σκότωμα, μάζεμα. Δικό του αρχείο. */
    private final Hunt hunt = new Hunt(this::sendToClient, this::logLine);

    /**
     * Το κυνήγι έχει διαδρομή σε εξέλιξη;
     *
     * <p>Ο κανόνας του ιδιοκτήτη: ό,τι σταματάει το bot δεν κόβει
     * διαδρομή που έχει σκοπό. Το κυνήγι είναι η μόνη
     * διαδρομή που δεν έχει ολοκληρωθεί όταν τελειώσει —
     * γι' αυτό τα τρία @stop της κλίμακας ρωτάνε πρώτα αυτή.
     */
    private boolean hunting() { return huntingNow; }

    /**
     * Τρέχει κυνήγι τώρα;
     *
     * <p>Το {@code Mind} το ξέρει γιατί το αποφάσισε: αυτό έστειλε
     * το {@code @hunt} ή το {@code @goto} προς το ζώο. Δεν ρωτάει τον client
     * — ο client είναι άλλο πρόγραμμα, και το plugin δεν μπορεί να δει
     * τα πεδία του. Δική του αλήθεια, δικό του flag.
     */
    private boolean huntingNow = false;

    /** Πότε στάλθηκε κυνήγι τελευταία φορά. */
    private long lastHuntAt = 0L;

    /**
     * Πόσο κρατάει η μνήμη του κυνηγιού.
     *
     * <p>Το κυνήγι ζει ΑΝΑΜΕΣΑ στους κύκλους, όχι μέσα σε έναν.
     * Ένα @goto προς ζώο θέλει 30-40 δευτερόλεπτα και ο κύκλος
     * είναι 45. Χωρίς αυτή τη μνήμη, οι διαδρομές της κλίμακας
     * που τρέχουν στον επόμενο κύκλο βλέπουν huntingNow = false
     * και κόβουν το @goto — αυτό ήταν το λάθος που
     * κατασκεύασε το @stop κάθε 35 δευτερόλεπτα.
     */
    private static final long HUNT_MEMORY_MS = 90_000L;

    /** Πότε στείλαμε την εκκρεμή πώληση — για να μη ρωτάμε τον shop για πάντα. */
    private long pendingSaleAt = 0L;

    /** Γράφει μια γραμμή log για αυτό το mind — το δίνει στο KeepInventory. */
    private void logLine(String s) {
        plugin.getLogger().info(name + ": " + s);
    }

    /** How many items are in the pockets, ignoring empty slots. */
    private int carriedItems(Player p) {
        int total = 0;
        for (var stack : p.getInventory().getStorageContents()) {
            if (stack == null || stack.getType().isAir()) continue;
            total += stack.getAmount();
        }
        return total;
    }


    /**
     * The shop answered, or did not. Remember what it said so the same item is
     * never offered twice: an item the shop will not buy is a wasted cycle, and
     * the mind cannot tell one from the other on its own.
     */
    public void noteSaleResult(boolean anythingSold) {
        if (!keep.hasPendingSale()) return;

        String item = keep.pendingItem();
        keep.saleDone();
        pendingSaleAt = 0L;                       // η εκκρεμότητα έκλεισε
        if (anythingSold) {
            emptySaleStreak = 0;
            plugin.getLogger().info(name + ": sold " + item + ".");
        } else {
            keep.markRefused(item);
            emptySaleStreak++;
            note(PersistentMemory.LESSONS, "the shop does not buy " + item);
            memory.save(name);
            plugin.getLogger().info(name + ": the shop does not buy " + item
                    + " — will not offer it again.");
        }
    }

    /**
     * The tool ladder. Minecraft progression is a fixed chain — wood, then
     * stone, then iron, then diamond — and a language model does not know it.
     * The recipes themselves are NOT needed here: the server's own
     * {@code !craft} already knows every one of them. What the model gets wrong
     * is the ORDER: it asks for stone with bare hands, or iron with a stone
     * pickaxe, and burns cycle after cycle. So the code holds the order, and
     * the model only ever chooses inside the step it has actually reached.
     *
     * @return the phase name, for the log
     */
    /**
     * The code takes over the ladder.
     *
     * <p>Refusing the model's bad choice was not enough: the log showed nine
     * cycles of "@mine sand" being turned down with "no pickaxe, wood first" —
     * the model never once changed its mind. So when the basics are missing,
     * the plugin does not ask it at all: it sends the next step itself, exactly
     * like !home and the walk out of the base. One mission at a time, and the
     * mission is always the missing tool.
     *
     * @return true when the plugin sent the step and the cycle should end here
     */
    /**
     * What wood is within reach, read from the world itself.
     *
     * <p>The mission used to always say "@mine oak_log" — and the mind would
     * stand in a spruce forest hunting oak that was never there. The scanner
     * already walks the ground around the mind for the observation, so the
     * answer is right there: the nearest log type, whatever it happens to be.
     * No list in the prompt, no guessing.
     *
     * @return the log block name to mine, or null when no wood is in range
     */
    /**
     * Τρεις και πάνω πρώτα — και μετά πέτρινη.
     *
     * <p>Ο ιδιοκτήτης το ζήτησε: ξύλινη στην αρχή, και μόλις
     * υπάρχει πέτρα γίνεται πέτρινη. Γι' αυτό δεν ζητάμε
     * καλύτερη — ζητάμε <b>μία</b>. Το «έχει αξίνα;» είναι η
     * ερώτηση που ανοίγει το κυνήγι, όχι «έχει καλή
     * αξίνα;». Η κλίμακα θα την αναβαθμίσει μόνη της.
     */
    private static boolean hasPickaxe(Player p) {
        for (var s : p.getInventory().getContents()) {
            if (s == null || s.getType().isAir()) continue;
            if (s.getType().name().endsWith("_PICKAXE")) return true;
        }
        return false;
    }

    /** True when there is a sword anywhere in the pockets. */
    private static boolean hasSword(Player p) {
        for (var s : p.getInventory().getContents()) {     
            if (s == null || s.getType().isAir()) continue;
            if (s.getType().name().endsWith("_SWORD")) return true;
        }
        return false;
    }
    private static final double THREAT_RADIUS = 24.0;

    /**
     * Η ΑΚΤΙΝΑ ΤΗΣ ΑΜΥΝΑΣ: τέσσερα blocks, επίτηδες μικρή.
     *
     * <p>Το ζόμπι που είναι πάνω στο bot, όχι όποιο βγήκε στη γειτονιά.
     * Το εύρος εντοπισμού του client είναι τρία, άρα το ένα σκεπάζει το άλλο.
     */
    private static final double DEFEND_RADIUS = 4.0;

    /** Η σάρωση της άμυνας τρέχει κάθε δευτερόλεπτο, όχι μία φορά στον κύκλο. */
    private static final long DEFEND_SCAN_MS = 1000L;

    /** Πότε σαρώσαμε τελευταία φορά για mobs. */
    private long lastDefendScanAt = 0L;

    /** True when the straight path to (x,z) passes close to a monster. */
    private boolean pathIsDangerous(Player p, int tx, int tz) {
        double fromX = p.getLocation().getX(), fromZ = p.getLocation().getZ();
        double toX = tx, toZ = tz;
        double lenX = toX - fromX, lenZ = toZ - fromZ;
        double len2 = lenX * lenX + lenZ * lenZ;

        for (var e : p.getNearbyEntities(THREAT_RADIUS * 2, 24, THREAT_RADIUS * 2)) {
            if (!(e instanceof org.bukkit.entity.Monster)) continue;
            double ex = e.getLocation().getX(), ez = e.getLocation().getZ();

            // distance from the monster to the line segment
            double t = len2 <= 0.0001 ? 0.0
                    : Math.max(0.0, Math.min(1.0,
                        ((ex - fromX) * lenX + (ez - fromZ) * lenZ) / len2));
            double cx = fromX + t * lenX, cz = fromZ + t * lenZ;
            double dx = ex - cx, dz = ez - cz;

            if (dx * dx + dz * dz < THREAT_RADIUS * THREAT_RADIUS) {
                plugin.getLogger().info(name + ": path refused — "
                        + e.getType().name() + " is " + (int) Math.sqrt(dx * dx + dz * dz)
                        + " blocks from the route.");
                return true;
            }
        }
        return false;
    }

    /**
     * Η ΑΜΥΝΑ: κοιτάει για mob κάθε δευτερόλεπτο, όχι μία φορά στον κύκλο.
     *
     * <p><b>Γιατί όχι στον κύκλο.</b> Ο κύκλος είναι 25 δευτερόλεπτα και
     * ένα ζόμπι χτυπάει κάθε ένα. Μία απόφαση ανά κύκλο φτάνει πάντα αργά —
     * το log το έδειξε: «slain by Zombie» χωρίς ούτε ένα χτύπημα πίσω.
     *
     * <p><b>Το @defend δεν είναι το @hunt.</b> Το κυνήγι για φαγητό
     * ανοίγει ΜΟΝΟ όταν το ζητήσει το @eat — ο κανόνας του ιδιοκτήτη,
     * αναλλοίωτος. Αυτό είναι άλλο κανάλι: χτυπάει ό,τι πλησιάζει.
     *
     * <p>Φεύγει ΜΟΝΟ όταν υπάρχει mob μέσα στα τέσσερα blocks ΚΑΙ σπαθί
     * στο χέρι. Χωρίς σπαθί ισχύει ο παλιός κανόνας του !home.
     */
    private boolean defendIfThreatened(Player p) {
        long now = System.currentTimeMillis();
        if (now - lastDefendScanAt < DEFEND_SCAN_MS) return false;
        lastDefendScanAt = now;

        if (!hasSword(p)) return false;

        for (var e : p.getNearbyEntities(DEFEND_RADIUS, 4, DEFEND_RADIUS)) {
            if (!(e instanceof org.bukkit.entity.Monster)) continue;
            if (e.isDead()) continue;
            sendToClient("@defend");
            plugin.getLogger().info(name + ": " + e.getType().name()
                    + " is on top of me — @defend.");
            return true;
        }
        return false;
    }

    /**
     * Οι τελευταίες {@code n} γραμμές μιας κατηγορίας, έτοιμες για το prompt.
     *
     * <p>Το prompt έχει πεπερασμένο χώρο: δώδεκα γραμμές θόρυβο διώχνουν
     * τις πέντε που έχουν νόημα. Παίρνουμε τις νεότερες, γιατί αυτές
     * ισχύουν τώρα — ένα λάθος του περασμένου μήνα μπορεί να έχει
     * διορθωθεί από τότε.
     */
    private static String tail(java.util.List<String> lines, int n) {
        if (lines == null || lines.isEmpty()) return "";
        int from = Math.max(0, lines.size() - n);
        StringBuilder out = new StringBuilder();
        for (int i = from; i < lines.size(); i++) {
            out.append("  - ").append(lines.get(i)).append("\n");
        }
        return out.toString();
    }

    /** The closest thing that wants to kill the mind, or null. */
    private Player nearestHostile(Player p) {
        double best = 20 * 20;
        Player found = null;
        for (var e : p.getNearbyEntities(20, 10, 20)) {
            if (!(e instanceof org.bukkit.entity.Monster)) continue;
            double d = e.getLocation().distanceSquared(p.getLocation());
            if (d < best) { best = d; found = null; }   // mobs are not players
        }
        return found;
    }

    /** Walk the opposite way from whatever is hurting the mind. */
    private void stepAway(Player p, Object threat) {
        java.util.Random rnd = new java.util.Random();
        double dist = 40 + rnd.nextInt(30);                       // 40..70 blocks
        double angle = rnd.nextDouble() * Math.PI * 2;
        int tx = (int) Math.round(p.getLocation().getX() + Math.cos(angle) * dist);
        int tz = (int) Math.round(p.getLocation().getZ() + Math.sin(angle) * dist);
        int ty = p.getLocation().getBlockY();

        sendToClient("@goto " + tx + " " + ty + " " + tz);
        plugin.getLogger().info(name + ": hurt with no sword — running "
                + (int) dist + " blocks away, to " + tx + " " + ty + " " + tz + ".");
    }

    /**
     * A destination that is worth walking to AND safe to reach. Tries a few
     * spots; the first one with no monster near the route wins.
     *
     * @return "x y z", or null when every try was dangerous
     */
    private String safeSpot(Player p, int minDist, int maxDist) {
        java.util.Random rnd = new java.util.Random();
        for (int attempt = 0; attempt < 6; attempt++) {
            double dist = minDist + rnd.nextInt(Math.max(1, maxDist - minDist));
            double angle = rnd.nextDouble() * Math.PI * 2;
            int tx = (int) Math.round(p.getLocation().getX() + Math.cos(angle) * dist);
            int tz = (int) Math.round(p.getLocation().getZ() + Math.sin(angle) * dist);
            int ty = p.getLocation().getBlockY();

            if (!pathIsDangerous(p, tx, tz)) {
                return tx + " " + ty + " " + tz;
            }
        }
        plugin.getLogger().info(name + ": every direction is dangerous right now.");
        return null;
    }

    /** How many cycles spent hunting for wood without finding any. */
    private int woodHunt = 0;

    /**
     * The last mission step that was sent, and how many times in a row.
     *
     * <p>Sending the same failing craft again and again is what the log showed:
     * seven identical !craft crafting_table in one afternoon. If a step comes
     * back a third time without the pockets changing, the code stops asking for
     * it and mines wood instead — a ladder that cannot move is worse than no
     * ladder at all.
     */
    private String lastMission = null;
    private int sameMission = 0;
    private long lastRtp = 0L;
    private static final long RTP_COOLDOWN_MS = 35_000L;

    /**
     * Μόλις στάλθηκε {@code !rtp} και περιμένουμε να πιάσει;
     *
     * <p><b>ΤΟ ΛΑΘΟΣ ΠΥ ΕΚΛΕΙΝΕ ΑΥΤΟ:</b> το κυνήγι έστελνε
     * {@code !rtp} και το ίδιο δευτερόλεπτο το έστελνε και η
     * κλίμακα — δύο {@code /rtp} στην ίδια στιγμή στο log.
     * Και το δεύτερο ακυρώνει το πρώτο.
     *
     * <p>Όσο κρατάει: το WildRTP αργεί λίγα δευτερόλεπτα
     * να σε μεταφέρει — αυτό το διάστημα καλύπτει
     * την αναμονή του teleport.
     */
    private long rtpSentAt = 0L;

    /**
     * Μόλις έφυγε ένα {@code !rtp} και δεν πρόλαβε να πιάσει;
     *
     * <p>Όσο κρατάει αυτό το διάστημα, καμία κίνηση
     * δεν πρέπει να σταλεί — ο σερβέρ ακυρώνει το
     * teleport μόλις κουνηθείς.
     */
    private boolean rtpInTheAir() {
        return rtpSentAt > 0L
                && System.currentTimeMillis() - rtpSentAt < RTP_SETTLE_MS;
    }
    private static final long RTP_SETTLE_MS = 10_000L;
    private boolean rtpBlockedByDusk = false;

    /**
     * One sleep a night, and the code asks for it — not the model.
     *
     * <p>A mind that stays up all night dies: that is the oldest lesson in this
     * log. So the bed is not a suggestion it may skip. When night falls and it
     * is home, the code sends @sleep itself, once, and clears the flag at dawn.
     */
    private boolean sleptTonight = false;

    /**
     * When the sun came up. The mind gets a minute of grace before work starts
     * — long enough to stand, leave the house and free its hands, short enough
     * that the day is not wasted. The owner's number.
     */
    private long wokeAt = 0L;
    private static final long DAWN_GRACE_MS = 60_000L;

    /**
     * True while the dawn grace is running: the sun is up, but the mind is
     * still getting itself together. It walks, it leaves the house, it frees
     * its hands — it does not start a long job yet.
     */
    private boolean inDawnGrace() {
        return wokeAt > 0L && System.currentTimeMillis() - wokeAt < DAWN_GRACE_MS;
    }

    /**
     * Forget the trip. This is the second half of the owner's fix, and it is
     * the one the log demanded: the mind must not carry the day's unfinished
     * work through the night.
     *
     * <p>Every night it hopped out with !rtp, landed thousands of blocks away,
     * and then spent the dark walking back to that landing spot "to finish the
     * job". The job is not worth a death. So when the sun goes down the anchor
     * is dropped, the count is zeroed, and at dawn the mind works where it
     * stands — no debt, no march back into the place it kept dying in.
     *
     * @return true when there was in fact a trip to forget
     */
    /**
     * The owner's rule: once the mind has a home, an rtp is not a debt to be
     * repaid by walking back to it.
     *
     * <p>What the log showed, over and over: it took an rtp, worked there, went
     * home for the night, and at dawn set off ON FOOT for the landing spot
     * thousands of blocks away "to finish the job". Half of those walks ended
     * in a death, and the ones that did not cost the whole morning. A home is
     * the point of the trip being over — the mind works from where it stands
     * and never marches back into the dark to a place it already left.
     *
     * @return true when a stored trip was cancelled
     */
    private boolean cancelTripBecauseWeHaveAHome() {
        if (!hasHome()) return false;
        if (tripAnchor == null && tripCyclesLeft == 0) return false;

        tripAnchor = null;
        tripCyclesLeft = 0;

        note(PersistentMemory.LOG, "cancelled the trip — home is where the work starts");
        memory.save(name);
        plugin.getLogger().info(name + ": home exists — cancelled the rtp mission; "
                + "no march back to the landing spot.");
        return true;
    }

    /** True when a home has been set for this mind. */
    private boolean hasHome() {
        Location h = homeLocation();
        return h != null;
    }

    /**
     * Καθαρίζει τα πάντα για τη νύχτα.
     *
     * <p>Δεν ρωτάει τι έγινε, δεν ψάχνει την αιτία: σβήνει ό,τι υπάρχει και
     * σταματάει τον client. Ο κανόνας του ιδιοκτήτη — μόλις βγει το !home,
     * δεν υπάρχει δουλειά σε εξέλιξη. Έτσι καλύπτεται και κάθε mission που θα
     * προστεθεί αύριο, χωρίς να χρειαστεί να θυμηθεί κανείς να το ακυρώσει.
     *
     * <p>ΣΗΜΑΝΤΙΚΟ: το @sleep ΔΕΝ μπαίνει εδώ — το @stop κόβει ό,τι τρέχει,
     * και ο ύπνος είναι η επόμενη εντολή, δεν πρέπει να κοπεί μαζί.
     */
    private void clearEverythingForTheNight() {
        // B. ΤΟ @stop ΜΙΑ ΦΟΡΑ ΤΗ ΝΥΧΤΑ.
        // Πριν από αυτή τη γραμμή το @stop έφευγε κάθε κύκλο
        // της νύχτας — και κάθε @stop κόβει μια διαδρομή
        // που έπρεπε να τελειώσει. Ένα αρκεί.
        if (!stoppedForTheNight) {
            stoppedForTheNight = true;
            sendToClient("@stop");
        }
        runningSkill = null;
        runningSkillCycles = 0;
        currentGoal = null;
        goalFailures = 0;
        cancelTripBecauseWeHaveAHome();
        forgetTheTrip("night came");
    }

    private boolean forgetTheTrip(String why) {
        if (tripAnchor == null && tripCyclesLeft == 0) return false;
        tripAnchor = null;
        tripCyclesLeft = 0;
        note(PersistentMemory.LOG, "dropped the old trip (" + why + ") — working from home");
        memory.save(name);
        plugin.getLogger().info(name + ": forgot the unfinished trip (" + why
                + ") — no walk back into the dark.");
        return true;
    }

    /**
     * The trip itself. There is no settle timer any more: the owner asked for
     * it out, and the reason it existed — a mind that hopped every two minutes
     * and never mined a block — is handled by the cooldown below and by the
     * ladder. A place with nothing in it is not worth six minutes of standing.
     */


    /** True while the mind is still shifting off its landing spot. */
    private boolean steppingOff = false;

    /**
     * The ground around home is a desert of sand — no wood, no stone, nothing
     * to build a tool from. Standing there looking for trees is why the mind
     * never evolved. So instead of pacing the same radius, it teleports:
     * !rtp drops it 500-7000 blocks away in fresh land, where trees and stone
     * actually are. That is the one trip the whole system was built around.
     *
     * @return true when an rtp was sent
     */
    private boolean teleportForMaterials(Player p) {
        long now = System.currentTimeMillis();

        // NO TRIPS AT DUSK. This is the whole bug in one line: the mind would
        // rtp at sunset, land thousands of blocks out, and be killed walking
        // back in the dark — over and over, at the same spot. Teleporting is a
        // daytime activity, full stop. When it lands it works; when dusk comes
        // it comes home. A trip that cannot be finished is not started.
        if (dayIsOver(p)) {
            if (!rtpBlockedByDusk) {
                rtpBlockedByDusk = true;
                plugin.getLogger().info(name
                        + ": dusk/night — no !rtp now; a trip that cannot be finished "
                        + "is not worth starting.");
            }
            return false;
        }
        rtpBlockedByDusk = false;

        // ΕΝΑ !rtp ΤΗ ΦΟΡΑ.
        // Αν ένα teleport έφυγε πριν λίγα δευτερόλεπτα, το δεύτερο
        // θα άκυρωνε το πρώτο — και το bot δεν πάει πουθενά.
        // Το κυνήγι και η κλίμακα καλούν και τα δύο την ίδια
        // στιγμή· τώρα μόνο το πρώτο περνάει.
        if (now - rtpSentAt < RTP_SETTLE_MS) {
            plugin.getLogger().info(name + ": rtp already in the air ("
                    + ((RTP_SETTLE_MS - (now - rtpSentAt)) / 1000)
                    + "s to settle) — not sending a second one.");
            return false;
        }

        // Just arrived somewhere: stay and work. This is what stops the
        // "@stop → !rtp" treadmill the log showed for half an hour.
        if (now - lastRtp < RTP_COOLDOWN_MS) {
            plugin.getLogger().info(name + ": rtp still cooling down ("
                    + ((RTP_COOLDOWN_MS - (now - lastRtp)) / 1000) + "s left).");
            return false;
        }

        lastRtp = now;
        steppingOff = true;
        rtpSentAt = now;                       // πότε φύγε το teleport
        sendServerCommand("rtp");
        note(PersistentMemory.LOG, "took a trip to find materials");
        memory.save(name);
        plugin.getLogger().info(name + ": no materials here — sending !rtp. "
                + "Settling here for 6 minutes.");
        return true;
    }

    /**
     * A spot to walk to when the mind cannot see what it needs. Kept well away
     * from the base — the ring around home is the owner's ground — and chosen
     * fresh each time so it never paces the same two blocks.
     */
    private String wanderSpot(Player p) {
        java.util.Random rnd = new java.util.Random();
        double dist = 30 + rnd.nextInt(40);              // 30..70 blocks
        double angle = rnd.nextDouble() * Math.PI * 2;
        int tx = (int) Math.round(p.getLocation().getX() + Math.cos(angle) * dist);
        int tz = (int) Math.round(p.getLocation().getZ() + Math.sin(angle) * dist);
        int ty = p.getLocation().getBlockY();
        return tx + " " + ty + " " + tz;
    }

    /**
     * The nearest block of one NAME within a radius, as "x y z", or null.
     * Used to go looking for oak specifically instead of accepting whatever
     * tree happens to be closest.
     */
    private String scanForBlock(Player p, String want, int radius) {
        String best = null;
        int bestD = Integer.MAX_VALUE;
        for (int x = -radius; x <= radius; x += 3) {
            for (int z = -radius; z <= radius; z += 3) {
                int bx = p.getLocation().getBlockX() + x;
                int bz = p.getLocation().getBlockZ() + z;
                org.bukkit.block.Block b = p.getWorld().getHighestBlockAt(bx, bz);
                // EXACT match. "oak_log" must not be answered by DARK_OAK_LOG:
                // the name contains oak, the planks do not, and the recipe is
                // 3x oak_planks. This is why the mind walked 285 blocks into the
                // night hunting oak while dark oak stood beside it.
                if (!b.getType().name().equalsIgnoreCase(want)) continue;
                int d = x * x + z * z;
                if (d < bestD) {
                    bestD = d;
                    best = b.getX() + " " + b.getY() + " " + b.getZ();
                }
            }
        }
        return best;
    }

    /**
     * The planks a TOOL is built from.
     *
     * <p>Always oak, and that is not a preference — it is the recipe. The server
     * answered this exactly when asked:
     * <pre>
     *   /craft recipe wooden_pickaxe
     *   Recipe for WOODEN_PICKAXE:
     *     - 2x stick
     *     - 3x oak_planks
     * </pre>
     * The mind kept mining spruce because spruce was what grew around it, then
     * crafting spruce planks, then asking for a wooden pickaxe that can never
     * be made from them. Hence "You don't have the required materials" while
     * carrying a full stack of the wrong colour planks.
     */
    private static String planksName(String log) {
        return "oak_planks";
    }

    /**
     * Look for something worth walking to, out to a given radius.
     *
     * <p>Sixteen blocks was too short: the mind kept concluding "nothing here"
     * in land that had trees twenty-five blocks away. This walks further before
     * it decides, and hands back a spot to walk to rather than giving up.
     *
     * @return "x y z" of the nearest wood or stone, or null when there is none
     */
    private String scanFor(Player p, int radius) {
        String best = null;
        int bestD = Integer.MAX_VALUE;

        for (int x = -radius; x <= radius; x += 3) {
            for (int z = -radius; z <= radius; z += 3) {
                int bx = p.getLocation().getBlockX() + x;
                int bz = p.getLocation().getBlockZ() + z;
                org.bukkit.block.Block b = p.getWorld().getHighestBlockAt(bx, bz);
                String n = b.getType().name();

                boolean wanted = n.endsWith("_LOG") || n.endsWith("_WOOD")
                        || n.endsWith("_STEM") || n.equals("MANGROVE_LOG")
                        || n.startsWith("STONE") || n.equals("COBBLESTONE");

                if (!wanted) continue;

                int d = x * x + z * z;
                if (d < bestD) {
                    bestD = d;
                    best = b.getX() + " " + b.getY() + " " + b.getZ();
                }
            }
        }
        return best;
    }

    private String nearestLog(Player p) {
        int r = 48;                    // was 16 — too short, caused endless rtp
        String best = null;
        int bestD = Integer.MAX_VALUE;

        for (int x = -r; x <= r; x += 2) {
            for (int z = -r; z <= r; z += 2) {
                int bx = p.getLocation().getBlockX() + x;
                int bz = p.getLocation().getBlockZ() + z;
                org.bukkit.block.Block b = p.getWorld().getHighestBlockAt(bx, bz);
                String n = b.getType().name();
                // For a TOOL we need oak specifically: dark_oak and spruce
                // planks do not satisfy 3x oak_planks. Exact match only.
                if (!n.equals("OAK_LOG")) {
                    continue;
                }
                int d = x * x + z * z;
                if (d < bestD) {
                    bestD = d;
                    best = n;
                }
            }
        }
        return best == null ? null : best.toLowerCase(java.util.Locale.ROOT);
    }

    /**
     * The goal the model reads is written HERE, by the code, and it follows the
     * ladder. The mind used to rewrite its own goal every cycle — three
     * different goals in five cycles, none of them finished — so the model was
     * told to leave it alone, which left it frozen on the very first line it
     * ever said: "get established: find food, a safe spot, and start
     * gathering". That is still what the chat shows. From now on the code moves
     * it forward as the tools arrive, so the words and the work agree.
     */
    /**
     * Close out the running skill. If the goal it served is now met, that is a
     * success and the counter goes up. If the goal changed underneath it, the
     * skill is judged by whether the change was progress — the tools-we-have
     * test is the only one this plugin can make honestly, so a skill that ended
     * on "tools ready" is a win and anything else counts against it.
     */
    private void settleSkill(boolean goalMet) {
        if (runningSkill == null) return;
        String sk = runningSkill;
        runningSkill = null;
        runningSkillCycles = 0;

        if (goalMet) {
            // Only a REAL ladder is worth keeping: one command is not a
            // sequence, it is a truncated record. That is how a skill called
            // make_a_stone_pickaxe ended up holding "!craft stone_pickaxe" and
            // nothing else, and the mind replayed it for ever with no stone.
            List<String> steps = ladderTrace();
            if (steps.size() >= 2) {
                skills.learn(name, sk, "", steps);
            } else {
                plugin.getLogger().info(name + ": not saving skill [" + sk
                        + "] — a trace of " + steps.size()
                        + " command(s) is not a ladder.");
            }
            skills.save(name);
        } else {
            // The goal was not met. One more strike against the skill; two of
            // those and it is retired and the mind works it out again.
            skills.markFailed(name, sk);
            skills.save(name);
        }
    }

    /** Does the mind own a pickaxe of any kind? */
    private boolean hasAnyPickaxe(Player p) {
        for (var stack : p.getInventory().getStorageContents()) {
            if (stack == null || stack.getType().isAir()) continue;
            if (stack.getType().name().endsWith("_PICKAXE")) return true;
        }
        return false;
    }

    /** True when every tool the ladder wants is in the pockets. */
    private boolean toolsAreReady(Player p) {
        boolean pick = false, stonePick = false, axe = false, sword = false, shovel = false;
        for (var stack : p.getInventory().getStorageContents()) {
            if (stack == null || stack.getType().isAir()) continue;
            String n = stack.getType().name();
            if (n.endsWith("_PICKAXE")) {
                pick = true;
                if (n.startsWith("STONE") || n.startsWith("IRON")
                        || n.startsWith("DIAMOND") || n.startsWith("NETHERITE")) stonePick = true;
            }
            if (n.endsWith("_AXE")) axe = true;
            if (n.endsWith("_SWORD")) sword = true;
            if (n.endsWith("_SHOVEL")) shovel = true;
        }
        // The shovel is part of the set: the critic refuses a @mine dirt
        // without one, so the ladder must consider the set unfinished until
        // it exists — otherwise the two disagree and the mind stands still.
        return pick && stonePick && axe && sword && shovel;
    }

    private void setGoalIfChanged(String goal) {
        if (goal == null || goal.isBlank()) return;
        if (goal.equalsIgnoreCase(currentGoal)) return;

        // A genuinely new goal: judge whatever skill was running, then start a
        // fresh trace. This is Voyager's critic reduced to the one question this
        // plugin can answer without a second model call.
        if (runningSkill != null) settleSkill(toolsAreReady(player()));
        resetLadderTrace();

        // ΚΑΙ ΕΔΩ ΣΒΗΣΤΗΚΕ Η ΕΓΓΡΑΦΗ ΣΤΟΝ ΦΑΚΕΛΟ, για τον ίδιο λόγο:
        // ο στόχος δεν είναι γνώση, είναι η δουλειά της ώρας. Ο,τι
        // πραγματικά έμαθε το bot το κρατάνε τα SKILLS — αυτά είναι
        // οι διαδικασίες, και αυτά διαβάζονται στο prompt.
        currentGoal = goal;
        plugin.getLogger().info(name + ": new goal — " + goal);
    }

    /**
     * Το προηγούμενο βήμα έφερε αυτό που υποσχόταν;
     *
     * <p><b>Γιατί υπάρχει.</b> Το mission έστελνε το βήμα και το ξεχνούσε.
     * Την επόμενη φορά ξαναϋπολόγιζε από το inventory — σωστά — αλλά δεν
     * ήξερε ποτέ αν το προηγούμενο ΔΟΥΛΕΨΕ ή ΑΠΕΤΥΧΕ, και προχωρούσε
     * σαν να πέτυχε.
     *
     * <p><b>Τι κάνει.</b> Δεν κρίνει το βήμα με το αν το έστειλε —
     * με το αν το αποτέλεσμα φάνηκε. Το {@code whatIsMissing} του Critic
     * διαβάζει τη ΣΥΝΤΑΓΗ και λέει τι λείπει. Άν γυρίσει null,
     * το βήμα πέτυχε— και το καταγράφουμε ως απόδειξη.
     *
     * <p><b>Δεν το κάνει αμέσως.</b> Ένα {@code @mine} θέλει 2-3 κύκλους. Αν
     * κρίναμε στον επόμενο κύκλο, θα βγάλουμε λάθος απόφαση.
     * Περιμένουμε {@value #STEP_PATIENCE_MS} πριν πούμε «απέτυχε» —
     * και τότε το λέμε στο log, όχι σιωπηλά.
     */
    private void settleTheLastStep(Player p) {
        if (pendingStep == null || p == null) return;

        // Αν το βήμα ήταν ΜΕΤΑΚΙΝΗΣΗ, η απόδειξή του είναι
        // ότι έφτασε — όχι ότι άλλαξε το inventory. Δεν το κρίνουμε εδώ.
        if (pendingStep.startsWith("@goto") || pendingStep.startsWith("@follow")) {
            pendingStep = null;
            pendingStepAt = 0L;
            return;
        }

        long age = System.currentTimeMillis() - pendingStepAt;

        // Δεν έχει περάσει η υπομονή: αφήνουμε το βήμα να δουλέψει.
        if (age < STEP_PATIENCE_MS) return;

        // Η υπομονή πέρασε. Δείχνει τον κόσμο το αποτέλεσμα;
        // αν δεν λείπει τίποτα, το βήμα πέτυχε.
        String missing = Critic.whatIsMissing(p, java.util.List.of(pendingStep));

        if (missing == null) {
            plugin.getLogger().info(name + ": step proved itself — [" + pendingStep
                    + "] delivered its result after " + (age / 1000) + "s.");
            memory.remember(name, PersistentMemory.LOG, "step worked: " + pendingStep);
            memory.save(name);
        } else {
            plugin.getLogger().info(name + ": step did NOT deliver — [" + pendingStep
                    + "] still missing " + missing + " after " + (age / 1000) + "s.");
            note(PersistentMemory.MISTAKES, pendingStep
                    + " did not deliver — still missing " + missing);
            memory.save(name);
        }

        pendingStep = null;
        pendingStepAt = 0L;
    }

    private boolean toolMission(Player p) {
        // Hard stop: a mission at night is a death sentence. The night gate in
        // issueCommand() would refuse the command anyway — this keeps the code
        // from even choosing a destination.
        if (isNight(p)) {
            plugin.getLogger().info(name + ": it is night — no mission, going home instead.");
            return false;
        }

        // Armour carried but not worn: the one thing worth doing before the
        // ladder picks anything. It goes out every cycle until the client
        // actually dresses the mind — one lost cycle no longer loses the step.
        // Twenty seconds between attempts. Without this the block reset the
        // decision clock every time it ran, so a mind whose armour never landed
        // re-sent the command every five seconds - the server log showed a
        // line every five seconds instead of one every cycle - and !home and
        // @stop were dragged into the same stampede.
        // Worn HERE, not asked for over chat. The client could never do it:
        // it reported "Wore [armor]" every cycle while the server's armour
        // slots stayed empty, through three different click shapes. Gear puts
        // the pieces on directly, and picks the best the mind carries.
        // ΤΟ GEAR ΔΕΝ ΑΛΛΑΖΕΙ ΠΙΑ ΤΟ GOAL.
        //
        // ΤΟ DUPE ΠΟΥ ΕΚΛΕΙΣΕ ΑΥΤΟ: εδώ γινόταν setGoalIfChanged(
        // "put on the iron armour"). Ο κύκλος έκλεινε, αλλά το goal
        // είχε αλλάξει — και στον επόμενο κύκλο το toolMission
        // ξαναϋπολόγιζε, δεν έβλεπε το φορεμένο (κοιτάει το inventory,
        // όχι τα armour slots), ξανάλλαζε το goal σε "make iron gear",
        // και ΞΑΝΑΦΤΙΑΧΝΕ το ίδιο κομμάτι. Δύο φορές τα υλικά.
        //
        // ΤΩΡΑ: το φόρεμα είναι εκτέλεση, όχι απόφαση. Το goal μένει
        // ό,τι διάλεξε η σκάλα, και η σκάλα ξέρει τι έχει φορέσει
        // γιατί το βλέπει στα armour slots — βλ. iron stage παρακάτω.
        if (Gear.wearBest(p)) {
            lastWearAttempt = System.currentTimeMillis();
            plugin.getLogger().info(name + ": armour worn directly on the server.");
            lastDecision = System.currentTimeMillis();
            return true;
        }

        int logs = 0, planks = 0, sticks = 0, cobble = 0, iron = 0, otherWood = 0;
        boolean table = false, pick = false, axe = false, sword = false, shovel = false;
        boolean woodPick = false, copperPick = false, stonePick = false, ironPick = false;

        for (var s : p.getInventory().getContents()) {
            if (s == null || s.getType().isAir()) continue;
            String n = s.getType().name();
            
            int a = s.getAmount();
            // OAK ONLY. The recipe is "3x oak_planks" — spruce planks do not
            // count, and this is exactly how the mind stood there for ever
            // asking for a wooden pickaxe while carrying four spruce planks.
            // Counting them as planks made every check pass and every craft fail.
            if (n.equals("OAK_LOG")) logs += a;
            if (n.equals("OAK_PLANKS")) planks += a;
            if (n.endsWith("_LOG")) otherWood += a;
            if (n.equals("STICK")) sticks += a;
            if (n.startsWith("COBBLESTONE") || n.equals("COBBLED_DEEPSLATE")) cobble += a;
            if (n.equals("IRON_INGOT")) iron += a;
            if (n.equals("CRAFTING_TABLE")) table = true;
            if (n.endsWith("_PICKAXE")) {
                pick = true;
                if (n.startsWith("WOODEN")) woodPick = true;
                if (n.startsWith("COPPER")) copperPick = true;
                if (n.startsWith("STONE")) stonePick = true;
                if (n.startsWith("IRON") || n.startsWith("DIAMOND")
                        || n.startsWith("NETHERITE")) ironPick = true;
            }
            if (n.endsWith("_AXE")) axe = true;
            if (n.endsWith("_SWORD")) sword = true;
            if (n.endsWith("_SHOVEL")) shovel = true;
        }

        // Which log is in the pockets — planks must be made from THAT one.
        String heldLog = null;
        for (var s : p.getInventory().getStorageContents()) {
            if (s == null || s.getType().isAir()) continue;
            String n = s.getType().name();
            if (n.endsWith("_LOG")) { heldLog = n.toLowerCase(java.util.Locale.ROOT); break; }
        }

        String step = null;

        // ── DO WE ALREADY KNOW HOW TO DO THIS? THEN DO NOT ASK. ────────────
        // The skill library is the point of the whole exercise: once a ladder
        // has worked, the mind runs it instead of re-deriving it from the model
        // every cycle. Same commands, no tokens, no chance of a malformed reply.
        if (runningSkill == null) {
            SkillLibrary.Skill known = skills.findFor(name, currentGoal);
            // ── Ο ΚΡΙΤΗΣ ΔΙΑΒΑΖΕΙ ΤΗ ΣΥΝΤΑΓΗ, ΟΧΙ ΤΟ ΒΗΜΑ ────────────────
            // Το deepestNeed ρωτούσε "λείπει το υλικό ΑΥΤΟΥ του βήματος;", και
            // για ένα !craft απαντάει πάντα όχι — γι' αυτό το make_a_stone_sword
            // περνούσε τον έλεγχο, έστελνε !craft stone_sword χωρίς πέτρα, και
            // ξαναρχίζε κάθε σαράντα πέντε δευτερόλεπτα για πέντε λεπτά.
            // Το whatIsMissing διαβάζει τη ΣΥΝΤΑΓΗ κάθε βήματος της σειράς και
            // γυρίζει το πρώτο υλικό που λείπει. Αν λείπει κάτι, το skill δεν
            // ξεκινάει — η σκάλα παίρνει τον κύκλο και πάει να το φέρει.
            boolean skillReady = true;
            if (known != null) {
                // ── ΤΟ ΕΧΩ ΗΔΗ; ΤΟΤΕ ΔΕΝ ΕΙΝΑΙ ΔΟΥΛΕΙΑ ────────────────────
                // Ο κριτής ρωτάει αν το skill ΜΠΟΡΕΙ να τρέξει, όχι αν
                // ΧΡΕΙΑΖΕΤΑΙ. Ένα σπαθί στις τσέπες σημαίνει ότι αυτός ο
                // κύκλος έχει τελειώσει: το skill αποσύρεται και η σκάλα
                // προχωράει στο επόμενο εργαλείο.
                if (skillAlreadyDone(p, known)) {
                    plugin.getLogger().info(name + ": skill [" + known.name
                            + "] is already done — retiring it and moving on.");
                    runningSkill = null;
                    known = null;
                }
            }
            if (known != null) {
                String missing = Critic.whatIsMissing(p, known.steps);
                if (missing != null) {
                    skillReady = false;
                    String hunt = Critic.huntFor(missing);
                    String huntTool = hunt == null ? "" : Critic.toolFor(hunt);
                    plugin.getLogger().info(name + ": skill [" + known.name
                            + "] is not runnable yet — missing " + missing
                            + (huntTool.isEmpty() ? "" : ", and a " + huntTool + " to get it")
                            + "; the ladder goes first this cycle.");
                }
            }
            if (known != null && skillReady) {
                runningSkill = known.name;
                runningSkillCycles = 0;
                plugin.getLogger().info(name + ": using known skill ["
                        + known.name + "] — " + String.join(" | ", known.steps));
            }
        }

        // A skill runs one step per cycle, like the ladder does, so the client
        // still gets one command it can actually execute.
        if (runningSkill != null) {
            SkillLibrary.Skill sk = skills.get(name, runningSkill);
            if (sk == null) {
                runningSkill = null;                    // retired underneath us
            } else if (runningSkillCycles >= sk.steps.size()) {
                // Every step was issued. The ladder is over; judge it below.
                runningSkill = null;
            } else {
                boolean toolFirst;
                // ── THE CRITIC ASKS FIRST ─────────────────────────────────
                // Not "was this once the right sequence" but "can it run
                // now". A skill whose craft has no materials is not a plan,
                // it is a loop: make_a_stone_sword held one !craft and no
                // stone, and the mind replayed it for six minutes. When
                // something is missing it goes and gets THAT, once, and the
                // next cycle re-checks.
                // ── THE TOOL IS AN OBLIGATION, NOT A SUGGESTION ───────────
                // What the mind is about to do needs a tool. If it does not
                // hold that tool, the ladder that makes one runs first and the
                // critic says nothing at all this cycle — an if/else, not two
                // checks in a row, because "waits" followed by "sent @mine
                // stone" in the same second is what the log kept showing: the
                // first said it was standing aside and the second acted anyway.
                //
                // The tool needed is read from the step itself, so this holds
                // for stone (pickaxe), dirt (shovel), wood (axe) and wool
                // (shears) alike — not only for the pickaxe the log happened to
                // be complaining about.
                // What does the WHOLE skill actually need before it can run?
                // Not the tool for one step — the deepest shortage down the
                // chain. A skill holding "!craft stone_sword" needs stone,
                // stone needs @mine stone, and @mine stone needs a pickaxe
                // that this mind does not own. That pickaxe is the answer.
                String item = runningSkillCycles < sk.steps.size()
                        ? sk.steps.get(runningSkillCycles) : "";
                String needed = Critic.deepestNeed(p, item);
                boolean toolMissing = needed != null && Critic.toolFor(needed).equals(needed)
                        && !Critic.hasTool(p, needed);
                if (toolMissing) {
                    runningSkill = null;
                    runningSkillCycles = 0;
                    plugin.getLogger().info(name + ": skill[" + sk.name
                            + "] waits — no " + needed
                            + " to work with; the tool ladder goes first.");
                    // The ladder below takes the cycle. Everything the critic
                    // would do is skipped this turn — the tool comes first.
                    toolFirst = true;
                } else {
                    toolFirst = false;
                }

                if (!toolFirst) {
                String missing = Critic.whatIsMissing(p, sk.steps);
                if (missing != null) {
                    String hunt = Critic.huntFor(missing);

                    // Even a MATERIAL shortage can need a tool to fix. If the
                    // hunt is "@mine stone" and no pickaxe is held, sending it
                    // is sending a command that cannot work — the mind would
                    // stand at rock swinging bare hands. The tool ladder gets
                    // the cycle instead, exactly as it does for a tool gap.
                    String huntTool = hunt == null ? "" : Critic.toolFor(hunt);
                    if (!huntTool.isEmpty() && !Critic.hasTool(p, huntTool)) {
                        runningSkill = null;
                        runningSkillCycles = 0;
                        // HAND THE CYCLE TO THE LADDER, NOT TO A LOG LINE.
                        // This used to set a flag and fall through, and the
                        // fall-through was the bug: the critic had already
                        // decided to send @mine stone, and it sent it in the
                        // same breath as saying it would stand aside. So the
                        // ladder runs HERE, by name, for the tool that was
                        // actually named — pickaxe, axe, shovel, whatever the
                        // chain asked for — and this method returns.
                        plugin.getLogger().info(name + ": need a " + huntTool
                                + " before I can gather " + missing
                                + " — the tool ladder has this cycle.");
                        lastDecision = System.currentTimeMillis();
                        return true;            
                    }
                    plugin.getLogger().info(name + ": skill[" + sk.name
                            + "] cannot run — missing " + missing
                            + (hunt != null ? "; going for it: [" + hunt + "]"
                                            : "; no source known for it yet"));
                    if (toolFirst) {
                        // fall through: the ladder below has this cycle
                    } else if (hunt != null) {
                        // SEND IT HERE AND END THE CYCLE. Letting the step fall
                        // through to the shared sender let the tool ladder take
                        // the same turn, and its "no wood within 70 blocks"
                        // arrived in the same breath — the log shows
                        // going for it: [@mine stone] and no wood within 70
                        // blocks on the same second, thirty times over. The
                        // stone was never mined, so the critic asked again.
                        runningSkill = null;          // stop replaying this skill
                        traceLadderStep(hunt);
                        sendToClient(hunt);
                        plugin.getLogger().info(name + ": skill[" + sk.name
                                + "] cannot run — missing " + missing
                                + "; sent [" + hunt + "] and ending the cycle.");
                        lastDecision = System.currentTimeMillis();
                        return true;
                    } else {
                        runningSkill = null;
                        runningSkillCycles = 0;
                        skills.markFailed(name, sk.name);
                        skills.save(name);
                        return false;
                    }
                } else {
                    String stepFromSkill = sk.steps.get(runningSkillCycles);
                    runningSkillCycles++;
                    setGoalIfChanged(currentGoal);
                    sendToClient(stepFromSkill);
                    plugin.getLogger().info(name + ": skill[" + sk.name + "] step "
                            + runningSkillCycles + "/" + sk.steps.size()
                            + " — sent [" + stepFromSkill + "]");
                    return true;
                }
                }                                  // end if (!toolFirst)
            }
        }

        // ── HAS THIS CRAFT FAILED TWICE? THEN GO AND GET THE MATERIALS. ────
        // Seven !craft wooden_pickaxe in twenty-three minutes, each answered
        // "You don't have the required materials". The mind never read the
        // answer, so it asked again for ever. Two refusals is enough: stop
        // crafting, stop standing there, and go and mine what is missing.
        if (craftAttempts >= CRAFT_ATTEMPTS_MAX && lastCraftItem != null) {
            String dead = lastCraftItem;
            lastCraftItem = null;
            craftAttempts = 0;
            note(PersistentMemory.MISTAKES, "could not craft " + dead
                    + " — missing materials, going to get them");
            memory.save(name);
            plugin.getLogger().info(name + ": " + dead
                    + " refused " + CRAFT_ATTEMPTS_MAX
                    + " times — gathering materials instead of asking again.");
            String need = scanForBlock(p, "oak_log", 70);
            if (need != null) {
                sendToClient("@goto " + need);
            } else {
                // ΤΟ @stop ΔΕΝ ΚΟΒΕΙ ΔΙΑΔΡΟΜΗ ΠΟΥ ΕΧΕΙ ΣΚΟΠΟ.
                // Αν τρέχει κυνήγι, το bot έχει δουλειά που μόλις
                // άρχισε — και το @stop θα την έκοβε στη μέση.
                // ΚΥΝΗΓΙ Ή ΖΩΟ ΔΙΠΛΑ → ΟΧΙ @stop.
                // Το huntingNow ζει πια πέρα από έναν κύκλο, και το
                // hunt.hasPrey() πιάνει την περίπτωση που το flag
                // ξέχασε: το ζώο είναι εκεί, απλά ο κύκλος
                // άλλαξε. Και τα δύο ζητούν το ίδιο: μην κόψεις
                // διαδρομή που έχει σκοπό.
                if (!hunting() && !hunt.hasPrey(p)) {
                    sendToClient("@stop");
                    teleportForMaterials(p);
                }
            }
            return true;                        // the cycle went to fixing the cause
        }

        // ── HAS THIS MINE FAILED TWICE? THEN STOP ASKING FOR IT. ───────────
        // Baritone said "unable to find any path" and blacklisted the block.
        // Two failed cycles is the limit: the mind stops mining that block and
        // goes looking somewhere else instead of repeating a dead command.
        if (mineAttempts >= MINE_ATTEMPTS_MAX && lastMineTarget != null
                && !baritoneIsMining(p)) {
            String dead = lastMineTarget;
            lastMineTarget = null;
            mineAttempts = 0;
            note(PersistentMemory.MISTAKES, "could not reach " + dead
                    + " — path blocked, gave up on it");
            memory.save(name);
            plugin.getLogger().info(name + ": " + dead
                    + " unreachable after " + MINE_ATTEMPTS_MAX
                    + " tries — giving up on it and moving on.");
            // Walk somewhere new rather than hammering the same spot.
            String elsewhere = scanForBlock(p, "stone", 70);
            if (elsewhere == null) elsewhere = scanForBlock(p, "oak_log", 70);
            if (elsewhere != null) {
                sendToClient("@goto " + elsewhere);
                plugin.getLogger().info(name + ": heading for " + elsewhere
                        + " instead — fresh ground.");
            } else {
                // ΊΔΙΟΣ ΚΑΝΟΝΑΣ: το κυνήγι κερδάει το @stop.
                if (!hunting()) {
                    sendToClient("@stop");
                    teleportForMaterials(p);
                }
            }
            return true;                        // the cycle was spent changing plan
        }

        // ── The iron stage's numbers, counted from the pockets. ────────────
        int rawIron = 0, ironIngots = 0;
        boolean hasIronHelmet = false, hasIronChest = false,
                hasIronLegs = false, hasIronBoots = false;
        // ΤΑ ΔΥΟ ΣΕΤ ΕΙΝΑΙ ΔΙΑΦΟΡΕΤΙΚΑ ΠΡΑΓΜΑΤΑ:
        //   has*  = το κουβαλάει στις τσέπες (άρα μπορεί να το φορέσει)
        //   worn* = το φοράει (άρα ΔΕΝ πρέπει να το ξαναφτιάξει)
        // Χωρίς το δεύτερο, κάθε φορά που το Gear έβαζε ένα κομμάτι
        // στο σώμα, το κομμάτι έφευγε από τις τσέπες — και η σκάλα
        // νόμιζε ότι λείπει. Το ξαναέφτιαχνε. Δύο φορές τα υλικά.
        boolean wornIronHelmet = false, wornIronChest = false,
                wornIronLegs = false, wornIronBoots = false;
        // ΤΟ ΣΩΜΑ ΠΡΩΤΑ: ό,τι φοριέται μετριέται από τα armour slots.
        // Το getArmorContents() δίνει helmet, chest, legs, boots — με
        // αυτή τη σειρά. Ένα null ή αέρας σημαίνει «άδειο».
        for (var piece : p.getInventory().getArmorContents()) {
            if (piece == null || piece.getType().isAir()) continue;
            String n = piece.getType().name();
            if (n.equals("IRON_HELMET")) wornIronHelmet = true;
            if (n.equals("IRON_CHESTPLATE")) wornIronChest = true;
            if (n.equals("IRON_LEGGINGS")) wornIronLegs = true;
            if (n.equals("IRON_BOOTS")) wornIronBoots = true;
        }

        for (var stack : p.getInventory().getStorageContents()) {
            if (stack == null || stack.getType().isAir()) continue;
            String n = stack.getType().name();
            if (n.equals("RAW_IRON") || n.equals("IRON_ORE")) rawIron += stack.getAmount();
            if (n.equals("IRON_INGOT")) ironIngots += stack.getAmount();
            // ΤΣΕΠΕΣ: τι κουβαλάει (για το φόρεμα).
            if (n.equals("IRON_HELMET")) hasIronHelmet = true;
            if (n.equals("IRON_CHESTPLATE")) hasIronChest = true;
            if (n.equals("IRON_LEGGINGS")) hasIronLegs = true;
            if (n.equals("IRON_BOOTS")) hasIronBoots = true;
            // (Το «τι φοράει» μετριέται πιο πάνω, από τα armour slots —
            //  οι τσέπες δεν ξέρουν τι είναι στο σώμα.)
        }

        // ── Phase 1: no tools at all. ─────────────────────────────────────
        // Wooden pickaxe FIRST. It costs 3 planks and 2 sticks and needs no
        // stone at all — and without A pickaxe the stone step gives nothing.
        // The ladder used to jump straight from sticks to "@mine stone", so the
        // mind hammered bare-handed at rock for ever and never got a tool. That
        // was the bug that made the whole chain impossible.
        if (!pick) {
            setGoalIfChanged("make a wooden pickaxe: mine oak logs");
            // Wood for a TOOL must be oak. Gathering wood generally can be any
            // log — the job pays the same — but the pickaxe recipe names oak.
            if (logs < 3) {
                // @mine wants a BLOCK NAME, never a position. There are two
                // scanners and they return different things: scanForBlock gives
                // "3957 83 -300" for walking, nearestLog gives "oak_log" for
                // mining. Passing the coordinates to @mine is what produced
                // "Error at argument #3: Expected ForBlockOptionalMeta" in the
                // chat, and the mind never mined a single block because of it.
                String oakName = nearestLog(p);
                boolean oakInReach = scanForBlock(p, "oak_log", 70) != null;
                if (oakName == null && oakInReach) {
                    // only dark_oak / acacia around: walk to the closest tree of
                    // any kind and mine THAT, rather than never moving.
                    step = "@goto " + scanForBlock(p, "oak_log", 70);
                    sendToClient(step);
                    plugin.getLogger().info(name + ": walking to oak. sent ["
                            + step + "]");
                    return true;
                }
                if (oakName != null) {
                    step = "@mine " + oakName;
                } else {
                    // No tree in range. Do NOT switch to stone — the goal is
                    // tools, and stone without tools is a wasted cycle. This
                    // land has nothing; go and find land that does.
                    woodHunt++;
                    plugin.getLogger().info(name + ": no wood within 70 blocks (try "
                            + woodHunt + ") — leaving this area.");
                    // ΤΟ ΤΡΙΤΟ ΚΑΙ ΤΟ ΠΙΟ ΕΠΙΘΕΤΙΚΟ.
                    // ΚΑΙ Η ΤΡΙΤΗ ΚΑΙ Η ΠΙΟ ΕΠΙΘΕΤΙΚΗ.
                    // ΊΔΙΟΣ ΚΑΝΟΝΑΣ: ΚΥΝΗΓΙ Ή ΖΩΟ ΔΙΠΛΑ
                    // → ΟΧΙ @stop ΚΑΙ ΟΧΙ !rtp.
                    if (!hunting() && !hunt.hasPrey(p)) {
                        // Ο ΚΑΝΟΝΑΣ ΤΟΥ ΙΔΙΟΚΤΗΤΗ: !rtp ΜΟΝΟ όταν το scan
                        // δεν βρει ΤΙΠΟΤΑ. Όχι όταν λείπει το oak — όταν
                        // λείπει ΚΑΘΕ υλικό. Αν υπάρχει έστω πέτρα, το
                        // bot δουλεύει εδώ αντί να ταξιδέψει.
                        sendToClient("@stop");
                        if (!teleportForMaterials(p)) return false;   // cooling down
                    }
                    return true;
                }
            }
            else if (planks < 3) {
                // With oak logs in hand, make oak planks; with none, go and get
                // some oak. Either way the ladder never asks for a craft that
                // the recipe will refuse.
                step = logs >= 1 ? "!craft oak_planks" : "@mine oak_log";
            }
            else if (Critic.resolve(p, "stick") != null) {
                step = Critic.resolve(p, "stick");
                plugin.getLogger().info(name + ": sticks short — the critic says: ["
                        + step + "]");
            }
            // NO crafting table step. InstaCraft builds from the pockets and
            // knows every recipe already — a table is a block the player owns,
            // not something the bot needs.
            else                                     step = "!craft wooden_pickaxe";
        }
        // ── Phase 2: WOODEN pickaxe in hand → get a STONE one. ──────────────
        // The owner's order: wooden pickaxe, then stone pickaxe, then stone axe
        // and sword. Nothing else — no selling, no wandering — until these are
        // in the pockets. One tool at a time, in this exact sequence.
        else if (!stonePick) {
            setGoalIfChanged("make a stone pickaxe: mine stone");
            if (cobble < 3)                          step = "@mine stone";
            else if (Critic.resolve(p, "stick") != null) {
                step = Critic.resolve(p, "stick");
                plugin.getLogger().info(name + ": sticks short — the critic says: ["
                        + step + "]");
            }
            else                                     step = "!craft stone_pickaxe";
        }
        // ── Phase 3: stone pickaxe in hand → the axe. ──────────────────────
        else if (!axe) {
            setGoalIfChanged("make a stone axe");
            if (cobble < 3)                          step = "@mine stone";
            else if (Critic.resolve(p, "stick") != null) {
                step = Critic.resolve(p, "stick");
                plugin.getLogger().info(name + ": sticks short — the critic says: ["
                        + step + "]");
            }
            else                                     step = "!craft stone_axe";
        }
        // ── Phase 4: axe in hand → the sword. ─────────────────────────────
        else if (!sword) {
            setGoalIfChanged("make a stone sword");
            if (cobble < 2)                          step = "@mine stone";
            else if (Critic.resolve(p, "stick") != null) {
                step = Critic.resolve(p, "stick");
                plugin.getLogger().info(name + ": sticks short — the critic says: ["
                        + step + "]");
            }
            else                                     step = "!craft stone_sword";
        }
        // ── Phase 5: sword in hand → the SHOVEL. ──────────────────────────
        // The owner's order: pickaxe, axe, sword, shovel. The shovel last
        // because nothing in the ladder needs it — but the critic does: a
        // @mine dirt without one is a bare-handed dig, and the mind must not
        // be sent to do a job it has no tool for.
        else if (!shovel) {
            setGoalIfChanged("make a stone shovel");
            if (cobble < 1)                          step = "@mine stone";
            else if (Critic.resolve(p, "stick") != null) {
                step = Critic.resolve(p, "stick");
                plugin.getLogger().info(name + ": sticks short — the critic says: ["
                        + step + "]");
            }
            else                                     step = "!craft stone_shovel";
        }
        // ── STAGE TWO: IRON GEAR ──────────────────────────────────────────
        // The owner's second ladder, and it has the same shape as the first:
        // mine iron, smelt it in a furnace, craft the four pieces, then wear
        // them. The code sends each step; the model is not consulted, because
        // a ladder that can be forgotten is a ladder that will be.
        else if (!ironGearDone(p)) {
            setGoalIfChanged("make iron gear: mine and smelt iron");

            // ── Ο ΣΙΔΗΡΟΣ ΕΡΧΕΤΑΙ ΕΤΟΙΜΟΣ ───────────────────────────────
            // Ο server τρέχει AutoSmelt: μόλις σκάψει iron_ore, παίρνει
            // IRON_INGOT κατευθείαν — χωρίς furnace, χωρίς !craft, χωρίς
            // raw_iron. Άρα το σκαλί «!craft iron_ingot» δεν χρειάζεται, και
            // το σκαλί «rawIron < 8» θα ήταν πάντα αληθινό (raw_iron = 0) και
            // θα ξανάστελνε @mine iron_ore για πάντα.
            //
            // ΜΕΤΡΑΜΕ ΤΟΝ ΣΙΔΗΡΟ ΟΠΩΣ ΤΟΝ ΕΧΕΙ ΤΩΡΑ: ingots, και — για
            // ασφάλεια, αν ο server αλλάξει — και raw_iron μαζί, ώστε ένα
            // γουρούνι-σκαλί να μη μείνει ποτέ άδειο.
            int ironHave = ironIngots + rawIron;
            if (ironHave < 8) {
                // Λίγος σίδηρος: σκάψε κι άλλο. Η πέτρινη αξίνα υπάρχει ήδη —
                // αυτό το στάδιο τρέχει μετά τα εργαλεία.
                step = "@mine iron_ore";
            } else if (!wornIronHelmet)    step = "!craft iron_helmet";
            else if (!wornIronChest)       step = "!craft iron_chestplate";
            else if (!wornIronLegs)        step = "!craft iron_leggings";
            else if (!wornIronBoots)       step = "!craft iron_boots";
            else                           step = "@wear armor";
            // ΤΟ DUPE ΤΟΥ GEAR ΕΚΛΕΙΣΕ ΕΔΩ.
            //
            // Πριν, ο έλεγχος ήταν «!hasIronHelmet» — δηλαδή «το έχει
            // στις ΤΣΕΠΕΣ». Μόλις το Gear.wearBest το φορούσε, το
            // κομμάτι έφευγε από τις τσέπες και πήγαινε στα armour
            // slots — άρα το !hasIronHelmet γινόταν true ΞΑΝΑ, η σκάλα
            // νόμιζε ότι λείπει, και το ξαναέφτιαχνε. Δύο φορές τα
            // υλικά, για κάθε κομμάτι.
            //
            // ΤΩΡΑ μετράμε ΤΟ ΣΩΜΑ: ό,τι φοριέται δεν ξαναφτιάχνεται.
        }
        else {
            // Both ladders finished. That command sequence is worth keeping —
            // the exact steps that got here, named for the goal they served.
            // But only if it IS a sequence: a one-step trace is not a ladder,
            // it is a truncated record, and learning it is how the mind ended
            // up replaying "!craft stone_sword" for ever with no materials.
            // ΚΑΙ Η ΔΕΥΤΕΡΗ ΓΡΑΜΜΑ ΜΕ ΤΟΝ ΙΔΙΟ ΦΡΑΓΜΟ.
            // Το settleSkill ελέγχει «steps.size() >= 2» πριν κρατήσει
            // μια σκάλα. Εδώ έλειπε Ο ΕΛΕΓΧΟΣ ΤΕΛΕΙΩΣ: ένα ίχνος με ένα
            // βήμα γραφόταν ως skill, και το bot ξαναέπαιζε το «!craft
            // stone_sword» για πάντα χωρίς υλικά. Ο,τι δεν είναι
            // ακολουθία δεν είναι γνώση — είναι καταγραφή.
            List<String> gearSteps = ladderTrace();
            if (gearSteps.size() >= 2) {
                skills.learn(name, currentGoal, "iron gear", gearSteps);
                skills.save(name);
            } else {
                plugin.getLogger().info(name + ": not saving gear skill — a trace of "
                        + gearSteps.size() + " command(s) is not a ladder.");
            }
            skills.save(name);
            setGoalIfChanged("fully geared: gather materials and sell");
            return false;
        }

        if (step == null) return false;

        // ── Η ΑΠΟΔΕΙΞΗ ΠΡΙΝ ΤΟ ΕΠΟΜΕΝΟ ΒΗΜΑ ─────────────────────────
        // ΤΟ ΛΑΘΟΣ ΠΟΥ ΕΚΛΕΙΝΕ ΑΥΤΟ:
        // Το mission έστελνε το βήμα και το ΞΕΧΝΟΥΣΕ. Την επόμενη φορά
        // ξαναϋπολόγιζε από το inventory — σωστά — αλλά δεν ήξερε ποτέ αν
        // το προηγούμενο βήμα ΔΟΥΛΕΨΕ ή ΑΠΕΤΥΧΕ. Έτσι προχωρούσε σαν να
        // πέτυχε, και μετά απορούσε γιατί δεν έχει ξύλα.
        //
        // ΤΩΡΑ: πριν σταλεί το επόμενο βήμα, κοιτάμε αν το ΠΡΟΗΓΟΥΜΕΝΟ
        // έφερε το αποτέλεσμα που υποσχόταν. Αν όχι, το βήμα ξαναμπαίνει
        // στη σειρά αντί να χαθεί.
        settleTheLastStep(p);
        rememberMineAttempt(step);
        rememberCraftAttempt(step);
        traceLadderStep(step);
        pendingStep = step;                    // το βήμα που περιμένει απόδειξη
        pendingStepAt = System.currentTimeMillis();
        sendToClient(step);
        plugin.getLogger().info(name + ": mission — missing "
                + (pick ? (axe ? (sword ? "iron tool" : "sword") : "axe") : "tools")
                + ". sent [" + step + "]");
        return true;
    }

    /**
     * Έχει ήδη γίνει αυτό που ζητάει το skill;
     *
     * <p>Το make_a_stone_sword δεν πρέπει να ξανατρέξει όταν υπάρχει σπαθί.
     * Διαβάζουμε τι παράγει κάθε βήμα του skill και κοιτάμε αν το έχουμε ήδη.
     */
    private static boolean skillAlreadyDone(Player p, SkillLibrary.Skill sk) {
        for (String st : sk.steps) {
            String low = st.toLowerCase(java.util.Locale.ROOT);
            if (low.startsWith("!craft")) {
                String item = low.substring(6).trim();
                if (Critic.countOf(p, item.toUpperCase(java.util.Locale.ROOT)) > 0) {
                    return true;
                }
            }
        }
        return false;
    }

    private String checkLadder(Player p, String body) {
        String low = body.toLowerCase().trim();
        boolean wantsMine = low.startsWith("mine");
        if (!wantsMine) return null;

        String target = low.replaceFirst("^mine\\s+", "").trim();
        boolean hasPick = false;
        boolean hasStonePick = false;
        boolean hasIronPick = false;
        boolean hasAxe = false;
        int wood = 0;

        for (var stack : p.getInventory().getStorageContents()) {
            if (stack == null || stack.getType().isAir()) continue;
            String n = stack.getType().name();
            if (n.endsWith("_PICKAXE")) {
                hasPick = true;
                if (n.startsWith("STONE") || n.startsWith("IRON") || n.startsWith("DIAMOND")
                        || n.startsWith("GOLD") || n.startsWith("NETHERITE")) hasStonePick = true;
                if (n.startsWith("IRON") || n.startsWith("DIAMOND")
                        || n.startsWith("NETHERITE")) hasIronPick = true;
            }
            if (n.endsWith("_AXE")) hasAxe = true;
            if (n.endsWith("_LOG") || n.equals("OAK_PLANKS") || n.equals("SPRUCE_PLANKS")
                    || n.endsWith("_PLANKS") || n.equals("STICK")) wood += stack.getAmount();
        }

        // ── Phase 1: bare hands. Wood, and nothing else. ──────────────────
        if (!hasPick) {
            boolean woodTarget = target.endsWith("_log") || target.contains("log");
            boolean bareHandOk = woodTarget || target.equals("dirt") || target.equals("gravel");
            if (!bareHandOk) {
                lastRefusal = "You have NO pickaxe. Mining " + target
                        + " with bare hands gives you nothing. Your only work now is wood: "
                        + "@mine oak_log — then !craft oak_planks, !craft stick, "
                        + "!craft crafting_table, !craft stone_pickaxe.";
                plugin.getLogger().info(name + ": ladder — refused [" + target
                        + "]; no pickaxe, wood first.");
                return "refused";
            }
            if (!hasAxe && woodTarget && wood >= 32) {
                lastRefusal = "You already carry enough wood (" + wood
                        + "). Stop chopping and build: !craft stone_pickaxe.";
            }
            return "wood";
        }

        // ── Phase 2: has a pickaxe, but not iron yet ─────────────────────
        if (!hasIronPick) {
            boolean tooHard = target.equals("diamond_ore") || target.equals("diamond")
                    || target.equals("obsidian") || target.equals("ancient_debris");
            if (tooHard) {
                lastRefusal = "You cannot mine " + target + " yet — it needs an iron pickaxe. "
                        + "Mine iron_ore first, smelt it, then !craft iron_pickaxe.";
                plugin.getLogger().info(name + ": ladder — refused [" + target
                        + "]; needs iron pickaxe.");
                return "refused";
            }
            if (target.equals("iron_ore") && !hasStonePick) {
                lastRefusal = "Iron ore needs a STONE pickaxe or better. "
                        + "!craft stone_pickaxe first.";
                plugin.getLogger().info(name + ": ladder — refused [iron_ore]; needs stone pickaxe.");
                return "refused";
            }
            return "stone";
        }

        return "iron";                                  // full progression reached
    }

    /**
     * True when a {@code goto x y z} walks AWAY from home — the one movement
     * the ring allows, because it is how the mind gets out to work.
     */
    private boolean isGoingOutward(String body, Location home) {
        Player me = player();
        if (me == null) return false;

        String[] parts = body.trim().split("\\s+");
        if (parts.length < 4) return false;

        try {
            double tx = Double.parseDouble(parts[1]);
            double tz = Double.parseDouble(parts[3]);
            Location target = new Location(me.getWorld(), tx, me.getLocation().getY(), tz);
            double now = horizontalDistance(me.getLocation(), home);
            double then = horizontalDistance(target, home);
            return then > now;
        } catch (NumberFormatException ignored) {
            return false;
        }
    }

    /**
     * Write a memory line the way a person would remember it — short, no
     * coordinates, no counts.
     *
     * <p>This is taken straight from the summarising rules the aicompanion mod
     * uses, and it fixes the mess we had: one night produced 147 lines, most of
     * them the same death written out again with its x/y/z, and a dozen
     * "said:" entries. The rules that matter, all borrowed:
     *   - never mention coordinates
     *   - never list exact numbers
     *   - summarise, do not log every event
     *   - do not record that nothing happened
     */
    private void note(String category, String summary) {
        if (summary == null || summary.isBlank()) return;

        // strip anything that looks like a coordinate triple or a big count
        String clean = summary
                .replaceAll("-?\\d{2,}\\s+-?\\d{1,3}\\s+-?\\d{2,}", "somewhere")
                .replaceAll("\\b\\d{3,}\\b", "many")
                .replaceAll("\\s+", " ")
                .trim();

        // and never write the same lesson twice
        java.util.List<String> already = memory.lines(name, category);
        if (already.contains(clean)) return;

        memory.remember(name, category, clean);
        memory.save(name);
    }

    /**
     * Is this a sentence a player should see, or machine output?
     *
     * <p>Returns an empty string for anything that looks like JSON, a command,
     * a brace, a key="value" pair or a quote-wrapped field — the things the
     * model writes to itself, and the things that were scrolling through chat
     * as {"goal":...}. A plain sentence passes straight through.
     */
    private static String cleanForChat(String text) {
        if (text == null) return "";
        String t = text.trim();

        if (t.isEmpty()) return "";
        if (t.contains("{") || t.contains("}")) return "";
        if (t.contains("\"")) return "";
        if (t.startsWith("@") || t.startsWith("!") || t.startsWith("/")) return "";
        if (t.toLowerCase().contains("commands") || t.toLowerCase().contains("goal\"")) return "";
        if (t.contains("->") || t.contains("<") || t.contains(">")) return "";

        // very long or very odd lines are not speech either
        if (t.length() > 180) return "";

        return t.replaceAll("\\s+", " ").trim();
    }

    /** The plugin's own line to the bot's client, as a server command. */
    private boolean sendServerCommand(String body) {
        if (body == null || body.isBlank()) return false;
        String line = "!" + body.trim();
        sendToClient(line);
        return true;
    }

    /** The full cycle: observe, ask, act, remember. */
    public void decide(long now) {
        Player p = player();
        if (p == null) return;

        if (p.isDead() || p.getHealth() <= 0.0) return;

        // ── ΝΥΧΤΑ: @stop + !home ΠΡΩΤΑ ΑΠΟ ΟΛΑ ──────────────────────
        // Ο κανόνας του ιδιοκτήτη: μόλις πάει νύχτα, ο guardian (Baritone) κόβεται και το bot
        // γυρίζει σπίτι — πριν από κάθε mission, πριν από το «πούλα», πριν από το
        // stepOutside. Μία φορά τον κύκλο ώσπου να φτάσει. Το clearEverythingForTheNight()
        // στέλνει το @stop μόνο του — δεύτερο @stop θα ήταν διπλή εντολή.
        // Το @sleep μένει ΕΞΩ: υπάρχει το θέμα με το click του client.
        // ── ΝΥΧΤΑ: @stop + !home, ΚΑΙ ΚΛΕΙΔΩΜΑ ──────────────────────
        // Ο κανόνας του ιδιοκτήτη, ολόκληρος:
        //   νύχτα → @stop, ακυρώνει τα πάντα → !home
        //   φτάνει → Η ΝΥΧΤΑ ΚΛΕΙΔΩΝΕΙ
        //   στο σπίτι, τη νύχτα: μόνο craft (από τη σκάλα, ό,τι έχει)
        //                        και μετά sell. Τίποτα άλλο.
        //   αν ξαναβγεί πάνω από τα 10 blocks → ξανά !home
        //
        // ΤΟ ΛΑΘΟΣ ΠΟΥ ΕΚΛΕΙΣΕ ΑΥΤΟ: το homeDoneForTheNight μηδενιζόταν
        // ΕΔΩ, κάθε κύκλο — άρα η πύλη «είμαι ήδη σπίτι, η νύχτα
        // τελείωσε» δεν άνοιγε ποτέ, και το !home ξαναφεύγε για πάντα.
        // Πέντε !home σε είκοσι λεπτά, στο log.
        // ΑΠΟ ΤΗ ΣΤΙΓΜΗ ΠΟΥ ΦΕΥΓΕΙ ΤΟ !home, ΤΟ BOT ΚΛΕΙΔΩΝΕΙ.
        // Δεν κινείται καθόλου μέχρι την αυγή — μόνο !craft, !sellall,
        // @stop. Το flag σηκώνεται ΕΔΩ, με την ΑΠΟΣΤΟΛΗ, όχι με την
        // άφιξη: το /home δεν αποτυγχάνει, και όσο περιμέναμε «απόδειξη
        // άφιξης» ο κύκλος ξανάστελνε !home κάθε είκοσι δευτερόλεπτα.
        // ΝΥΧΤΑ ΚΑΙ ΜΑΚΡΙΑ: !home, ΚΑΘΕ ΦΟΡΑ.
        // Ο κανόνας του ιδιοκτήτη: όταν πέσει η νύχτα και το bot δεν
        // είναι σπίτι, φεύγει !home — ανεξάρτητα από το τι έγινε χθες ή
        // νωρίτερα. Και μαζί φεύγει @stop, που ακυρώνει ΚΑΘΕ αποστολή:
        // Baritone, skills, goal.
        //
        // ΤΟ ΛΑΘΟΣ ΠΟΥ ΕΚΛΕΙΣΕ ΑΥΤΟ: η συνθήκη ζητούσε και
        // !homeDoneForTheNight, δηλαδή «να μην το έχω ξαναστείλει ποτέ
        // σήμερα». Στο log: «home -4398 70 -3507 / me 1410 29 -3368
        // = 5810 blocks» και αμέσως «already home for the night» — το
        // flag ήταν σηκωμένο από πριν, το !home δεν έφευγε, και το bot
        // στεκόταν 5.810 blocks μακριά ως την αυγή.
        if (isNight(p) && !atHome(p)) {
            clearEverythingForTheNight();          // → @stop: κόβει Baritone, skills, goal
            homeDoneForTheNight = true;            // κλειδώνει με την αποστολή
            // ΤΟ FLAG ΔΕΝ ΜΗΔΕΝΙΖΕΤΑΙ ΕΔΩ ΠΙΑ.
            // ΤΟ ΛΑΘΟΣ ΠΟΥ ΕΚΛΕΙΣΕ ΑΥΤΟ: η γραμμή «homeDoneForTheNight
            // = false» έτρεχε ΚΑΘΕ κύκλο, όσο το bot ήταν μακριά. Άρα
            // η πύλη «η νύχτα τελείωσε» (issueCommand) δεν άνοιγε ποτέ,
            // και κάθε κύκλος ξανάστελνε !home — έξι σε εκατό
            // δευτερόλεπτα στο log. Το flag το κρατάει τώρα ΜΟΝΟ η
            // άφιξη, και το σβήνει ΜΟΝΟ η αυγή.
            sendNightCommand("home");              // → !home
            lastDecision = now;
            return;
        }

        // ── ΑΜΥΝΑ ΠΡΙΝ ΑΠΟ ΟΛΑ ────────────────────────────────────
        // Δεν περνάει από το armed: ό,τι πεινάει ή όχι, το bot
        // απαντάει στο ζόμπι που το χτυπάει. Ο κανόνας του @eat
        // μένει ακέραιος — αυτό είναι άλλο κανάλι.
        if (defendIfThreatened(p)) {
            lastDecision = now;
        }

        // ── ΦΑΓΗΤΟ ΠΡΙΝ ΑΠΟ ΟΛΑ ΤΑ ΑΛΛΑ ──────────────────────────
        // Ο κανόνας του ιδιοκτήτη: HP στο 6 ή energy στο 4 → @eat.
        // Μέρα ή νύχτα, σπίτι ή έξω, όπου και αν είναι — κάθε κύκλο, πριν από κάθε
        // άλλη δουλειά. Η απόφαση βγαίνει από το Food.java, όχι από το μοντέλο
        // και όχι από τον client. Ένα @eat τη φορά: το @eat τρώει ΈΝΑ κομμάτι, και ο
        // επόμενος κύκλος ξανακοιτάει.
        if (food.eatIfNeeded(p)) {
            lastDecision = now;
            return;
        }

        // ── ΨΗΣΙΜΟ ΑΥΗΤΟΥ ΚΡΕΑΤΟΣ ──────────────────────────────
        // Ο κύκλος του ιδιοκτήτη: το Hunt φέρνει ΆΨΗΤΟ κρέας, και
        // κάποιος πρέπει να το κάνει φαγητό. Αυτό είναι το Food:
        // μετράει τις τσέπες και ζητάει το !craft. Ο Critic του sendToClient
        // ελέγχει τα υλικά πριν φύγει η γραμμή — δεν χρειάζεται
        // δεύτερος έλεγχος εδώ. Μόνο όταν δεν έχει ήδη φαγητό:
        // η κουζίνα δεν καίει κύκλους όταν υπάρχει έτοιμο φαγητό.
        if (food.cookIfNeeded(p)) {
            lastDecision = now;
            return;
        }




        // ── ΚΥΝΗΓΙ: ΜΕΤΑ ΤΑ ΕΡΓΑΛΕΙΑ ΚΑΙ ΤΟΗ GEAR ──────────────
        // Η ΣΕΙΡΑ ΤΟΥ ΙΔΙΟΚΤΗΤΗ: tools → gear → hunt → food.
        //
        // ΓΙΑΤΙ ΟΧΙ ΠΙΟ ΠΑΝΩ: το κυνήγι ήταν πάνω από την
        // κλίμακα και την έπνιγε: κάθε κύκλο που δεν έβλεπε ζώο
        // έστελνε !rtp και έκλεινε τον κύκλο. Μετά τον θάνατο
        // από ζόμπι και το respawn, αυτό ήταν ΚΑΘΕ κύκλος —
        // το bot έμενε γυμνό και πεινασμένο, χωρίς ποτέ να φτιάχνει
        // αξίνα. Η κλίμακα πρώτα — αυτή βγάζει το bot από τη
        // γυμνότητα, και χωρίς αυτή το κυνήγι είναι ένας κύκλος
        // που χάνεται.
        //
        // ΤΟ @attack ΜΕΝΕΙ ΖΩΝΤΑΝΟ ΑΝΑΜΕΣΑ ΣΤΟΥΣ ΚΥΚΛΟΥΣ:
        // ο client το κλείνει μόνο του μετά από 4s χωρίς χτύπημα,
        // και ο κύκλος είναι πολύ πιο αργός από αυτό.
        // Ο client κλείνει το attack μόνο του μετά από 4s χωρίς
        // χτύπημα. Αυτή η κλήση το ξανανάβει κάθε κύκλο, ώστε
        // να μην πέφτει ποτέ σε σιωπή με το mob ζωντανό.
        // A. ΝΥΧΤΑ ΔΕΝ ΚΥΝΗΓΑΕΙ — ΤΟ BOT ΠΑΕΙ ΣΠΙΤΙ.
        // Το @goto του Hunt και το @stop της νύχτας έμπαιναν στο ίδιο
        // κανάλι και ακύρωναν το ένα το άλλο: το log ήταν
        // σειρές «@goto → ok canceled». Η νύχτα κερδάει.
        // ΤΟ ΚΥΝΗΓΙ ΕΙΝΑΙ ΠΟΛΥΤΕΛΕΙΑ ΕΠΙΒΙΩΣΗΣ.
        // Χωρίς αξίνα δεν μαζεύει τίποτα — και χωρίς σπαθί ένα 
        // ζόμπι το σκοτώνει — έγινε, και το log το έδειξε.
        //
        // Ο κανόνας του ιδιοκτήτη: πρώτα η αλυσίδα
        // tools → gear. Όταν το bot έχει και τα δύο, τότε — και μόνο
        // τότε — κυνηάει. Γυμνό και πεινασμένο δεν κυνηάει:
        // κόβει τον κύκλο σε κάθε περίπτωση και ο πίνακας δεν ξεκινάει
        // ποτέ — αυτό ήταν ο κύκλος του log.
        // ΚΑΙ ΤΟ ΤΕΛΕΥΤΑΙΟ: ΑΝ ΕΧΕΙ ΦΑΓΗΤΟ, ΔΕΝ ΚΥΝΗΑΕΙ.
        // Ο ιδιοκτήτης το ζήτησε: το κυνήγι είναι για
        // την πείνα, όχι για την συλλογή. Όταν υπάρχει
        // φαγητό στις τσέπες, ο κύκλος ανήκει στην κλίμακα:
        // εργαλεία, gear, δουλειά στο σπίτι.
        // ΚΑΙ ΤΟ ΤΕΛΕΥΤΑΙΟ: ΤΟ ΚΥΝΗΓΙ ΞΕΚΙΝΑ ΜΟΝΟ ΟΤΑΝ ΠΕΙΝΑΕΙ.
        //
        // Ο κανόνας του ιδιοκτήτη: κυνήγι, ψάξιμο για ζώα, ταξίδι —
        // ΟΛΑ τρέχουν μόνο όταν το bot χρειάζεται φαγητό. Όχι συνέχεια.
        //
        // ΤΟ ΛΑΘΟΣ ΠΟΥ ΕΚΛΕΙΣΕ ΑΥΤΟ: το armed ζητούσε «να μην έχει
        // φαγητό» — αλλά αυτό είναι άλλο πράγμα από «να πεινάει». Ένα
        // bot με γεμάτο στομάχι και άδειες τσέπες κυνηγούσε για πάντα,
        // γιατί το hasFood ήταν πάντα false. Το shouldEat ρωτάει το
        // σώμα: HP στο HURT_AT ή energy στο HUNGRY_AT.
        boolean armed = hasPickaxe(p) && hasSword(p)
                && !Food.hasFood(p) && Food.shouldEat(p);
        if (armed && !isNight(p) && hunt.run(p, false)) {
            huntingNow = true;
            lastHuntAt = now;
            lastDecision = now;
            return;
        }
        // Ο κύκλος προχώρησε. Το huntingNow ΔΕΝ σβήνει αμέσως:
        // μενει αληθινό για 90 δευτερόλεπτα, ώστε οι διαδρομές
        // της κλίμακας που τρέχουν ΣΤΟΝ ΕΠΟΜΕΝΟ ΚΥΚΛΟ να ξέρουν
        // ότι το κυνήγι έχει διαδρομή σε εξέλιξη.
        huntingNow = armed && lastHuntAt > 0L
                && now - lastHuntAt < HUNT_MEMORY_MS;

        // ── AT HOME THE ONLY JOB IS SELLING ────────────────────────────────
        // Nothing else. No mining, no exploring, no !home (it is already
        // there), no @mine. The pockets get emptied every cycle, then the mind
        // is left alone. If there is nothing to sell, the cycle simply ends.
        if (atHome(p)) {
            // ── Η ΚΑΡΑΝΤΙΝΑ ΑΠΟ ΤΟΝ ΧΡΟΝΟ ────────────────────────────────
            // Ο shop δεν απαντάει πάντα με chat — το «Shop >>» δεν περνάει από
            // το event που ακούει ο listener. Άρα δεν μπορούμε να βασιστούμε
            // στην απάντησή του. Αντί γι' αυτό: αν περάσει ένας κύκλος χωρίς
            // απάντηση, το αντικείμενο μπαίνει σε καραντίνα ΜΟΝΟ ΤΟΥ.
            // Έτσι το bot δοκιμάζει κάθε υλικό μία φορά και προχωράει —
            // χωρίς λίστες χιλιάδων items και χωρίς βρόχους.
            // ΚΑΜΙΑ ΚΑΡΑΝΤΙΝΑ. Ο SHOP ΑΠΑΝΤΑΕΙ.
            // ΤΟ ΛΑΘΟΣ ΠΟΥ ΕΚΛΕΙΣΕ ΑΥΤΟ: όταν δεν ερχόταν απάντηση στο
            // event, ο κώδικας σημείωνε το υλικό ως «ο shop το αρνήθηκε»
            // και δεν το ξαναπρόσφερε ΠΟΤΕ. Στο log: ο shop πούλησε 32
            // dirt με «Shop >> You have successfully sold 32 x Dirt»,
            // και σαράντα δευτερόλεπτα μετά το dirt μπήκε σε καραντίνα.
            // Το ίδιο έπαθαν cobblestone και logs — γι' αυτό «δεν πουλάει
            // καθόλου». Η εκκρεμότητα απλώς κλείνει: αν ο shop δεν
            // θέλησε το υλικό, το ξαναπροσφέρουμε στον επόμενο κύκλο.
            // ── ONE OFFER PER ITEM, THEN IT GOES IN THE STORE ─────────
            // THE OWNER'S RULE: the shop answers with "does not buy" or with
            // "sold" — it does not go quiet. So an item that is still pending
            // after a whole cycle has not been taken, and it is remembered
            // rather than offered again.
            //
            // THE BUG THIS CLOSES: this branch used to call saleDone() and
            // say "offering again next cycle", so NOTHING was ever written
            // down. red_terracotta was offered 1,145 times in one run and
            // the mind learned nothing. noteSaleResult(false) is the call
            // that stores it, and it existed but was never reached.
            // FIVE SECONDS, NOT FORTY. The owner's rule: the shop answers
            // at once — "does not buy" or "sold". Waiting forty seconds
            // meant the bot kept offering a junk item for most of a cycle
            // before it learned anything, and a cycle is twenty-five.
            // Five is enough for the shop to speak and short enough that
            // the lesson lands inside the same cycle.
            if (keep.hasPendingSale()
                    && pendingSaleAt > 0L
                    && now - pendingSaleAt > 5_000L) {
                String unanswered = keep.pendingItem();
                noteSaleResult(false);            // store it, never offer it again
                plugin.getLogger().info(name + ": no sale for "
                        + unanswered + " — stored (" + keep.refusedCount()
                        + " kind(s) the shop will not buy).");
            }

            // ── THE CHEST COMES FIRST ─────────────────────────────────
            // The order the owner set: craft what is missing, put the
            // surplus away, then sell. Storing first is what makes death
            // survivable: the iron is in the chest before the bot sells it
            // or carries it into the dark.
            // SAY WHAT THE CHEST TEST FOUND, every cycle.
            // This line exists because the last round could not be
            // diagnosed: the chest never fired and nothing in the log said
            // whether the test saw an empty inventory or the call was never
            // reached. One line, and the next log answers it outright.
            plugin.getLogger().info(name + ": chest check — store="
                    + keep.hasSomethingToStore(p) + ", done=" + chestDoneThisCycle
                    + ", home=" + atHome(p));

            // THE CHEST TAKES TWO CYCLES, ON PURPOSE, AND ONLY SUCCEEDS ONCE.
            // THE BUG THIS CLOSES: the open AND the fill went out in the same
            // instant, and the flag was raised the moment they were sent. The
            // log showed both: "@chest" and "@chestfill" in chat at 01:44:44,
            // then "done=true" one cycle later and a sale instead of a store.
            //
            // Cycle 1: the open goes out, the list is queued, and the flag is
            // NOT raised — nothing has succeeded yet.
            if (keep.hasQueuedChest()) {
                keep.flushChest();                    // the lid is up: hand over the list
                chestDoneThisCycle = true;            // only now is the job done
                lastDecision = now;
                return;
            }

            if (keep.hasSomethingToStore(p) && !chestDoneThisCycle) {
                int stacks = keep.emptyIntoTheChest(p);
                if (stacks > 0) {
                    plugin.getLogger().info(name + ": " + stacks
                            + " stack(s) queued — the chest opens this cycle, fills the next.");
                    lastDecision = now;
                    return;
                }
            }

            keep.sellTheLoad(p);                  // may offer one item
            if (keep.hasPendingSale()) {           // waiting for the shop's answer
                // ΘΥΜΑΜΑΣΤΕ ΠΟΤΕ ΣΤΕΙΛΑΜΕ. Χωρίς αυτό η λήξη δεν ενεργοποιείται
                // ποτέ, γιατί το pendingSaleAt μένει μηδέν και ο έλεγχος
                // `pendingSaleAt > 0` αποτυγχάνει πάντα.
                if (pendingSaleAt == 0L) pendingSaleAt = now;
                lastDecision = now;
                return;
            }
            pendingSaleAt = 0L;                   // δεν υπάρχει εκκρεμότητα

            // Nothing to sell and nothing to do here — but only leave when it
            // is actually day. At night the base is where it belongs.
            // Η ΕΞΟΔΟΣ ΕΙΝΑΙ ΤΟΥ KeepInventory: το ίδιο νούμερο 40..70 που είχε
            // πάντα, τώρα σε ένα σημείο, μαζί με το υπόλοιπο ξεπούλημα.
            if (isDay(p) && !dayIsOver(p)) {
                boolean flew = teleportForMaterials(p);
                if (!flew) {
                    plugin.getLogger().info(name + ": waiting at home (rtp cooling down).");
                }
                // ΤΟ @goto ΔΕΝ ΦΕΥΓΕΙ ΜΑΖΙ ΜΕ ΤΟ !rtp.
                // Το WildRTP το λέει στο chat: «Moving will cancel this!»
                // — και το log έδειχνε «@goto» και «/rtp» στο ίδιο
                // δευτερόλεπτο. Το ένα ακύρωνε το άλλο, και το bot
                // έμενε στο ίδιο σημείο για πάντα.
                // Αν το teleport μόλις έφυγε, το περπάτημα περιμένει.
                if (!rtpInTheAir()) {
                    keep.stepOutside(p, homeLocation());
                }
            }
            lastDecision = now;
            return;
        }

        // ── NO SWORD AND A THREAT: GO HOME, AND CANCEL THE TRIP ────────────
        // The owner's rule, and it is the safer one. A mind with no sword —
        // or one that has already been hit — does not stand and swing, and
        // does not walk away either: it goes HOME, which is a teleport, and
        // the only move that cannot be interrupted by the mob that started it.
        //
        // @attack is NOT sent here. Sending it was tried and the mind died
        // beside the Skeleton anyway; the log has four deaths in a minute from
        // exactly that. Running costs a death every time the mob is faster,
        // and in the dark it usually is.
        //
        // Going home also voids any rtp mission: there is no walking back.
        if (!atHome(p) && (!hasSword(p) || p.getHealth() <= 12.0f)) {
            Player threat = nearestHostile(p);
            if (threat != null) {
                cancelTripBecauseWeHaveAHome();
                note(PersistentMemory.MISTAKES,
                        hasSword(p) ? "hurt — went home instead of fighting"
                                    : "no sword — went home instead of fighting");
                memory.save(name);
                plugin.getLogger().info(name + ": "
                        + (hasSword(p) ? "hurt" : "no sword")
                        + " and a mob is near — !home (and the trip is void).");
                issueCommand("!home");
                lastDecision = now;
                return;
            }
        }


        // ── THE MISSION COMES FIRST ────────────────────────────────────────
        // Away from home by day, if a basic tool is missing the plugin sends
        // that step itself and the model is not consulted. Enforcing the ladder
        // was not enough — it only refused, and the model asked again anyway.
        // The mission runs by DAY only. At night it must not fire at all: the
        // ladder was sending @goto 285 blocks into the dark, and the mind died
        // beside a Skeleton on the way. Night is for going home, and nothing
        // else, exactly as the owner asked.
        if (isDay(p) && toolMission(p)) {
            lastDecision = now;
            return;
        }



        // ── ONE JOB: GET HOME. THEN WORK. ──────────────────────────────────
        // While the mind is away from home, the plugin walks it home and stops
        // the cycle — the model is not asked, so it cannot answer "heading
        // home" with an empty command list.
        // The moment it IS home (any hour), the walk is over for good and the
        // mind is left to the model: mine, craft, sell, earn. It only goes back
        // to walking if something sends it far away again.
        boolean home = atHome(p);
        // Κλειδωμένη νύχτα: καμία κίνηση, ούτε περπάτημα προς το σπίτι.
        if (!home && !(isNight(p) && homeDoneForTheNight)) {
            if (goHomeForTheNight(p) || walkHome(p)) {
                lastDecision = now;
                return;
            }
        } else if (!homeForTheDay) {
            homeForTheDay = true;
            homeDoneForTheNight = true;
            cancelTripBecauseWeHaveAHome();          // home is the end of that trip
            note(PersistentMemory.LOG, "came home and started working from there");
            memory.save(name);
            plugin.getLogger().info(name + ": arrived home — the walk is over, working from here.");
        }

        // The early "sleeping hours" return was removed on purpose: it stopped
        // the cycle BEFORE the model was ever asked, so at night the mind went
        // silent instead of walking home. Night is now handled in
        // issueCommand(), where everything except !home is refused — the mind
        // keeps thinking and keeps talking, it just cannot act.

        // ── A HOME CANCELS THE TRIP. OUTRIGHT. ────────────────────────────
        // Not "walk back later", not "finish the job at dawn" — the mission
        // is void the moment a home exists. Every one of those walks back to
        // a landing spot thousands of blocks away ended in a death or a lost
        // morning, and none of them was ever necessary: the work can be done
        // from wherever the mind is standing.
        cancelTripBecauseWeHaveAHome();

        // A trip after !rtp lasts as long as the day does — and the day is
        // over at dusk, not at nightfall. Dropping the anchor here is what
        // stops the dawn march back to a landing spot it kept dying on.
        if (dayIsOver(p)) forgetTheTrip("the sun went down");

        // ── GO TO BED. THIS ONE IS NOT THE MODEL'S CHOICE. ────────────────
        // A mind that stays up all night dies — that is the oldest lesson in
        // this log. So when night falls and it is home, the code sends @sleep
        // itself, once. The owner woke at dawn, so tonight is a fresh night.
        // ΤΟ ΔΕΥΤΕΡΟ @sleep ΒΓΗΚΕ. Υπήρχαν δύο σημεία που κοιμίζαν το bot — αυτό
        // εδώ και το clearEverythingForTheNight() στη goHomeForTheNight — και το
        // ένα πρόλαβαινε το άλλο σιωπηλά. Το sleptTonight το σηκώνει το πρώτο,
        // και από εκεί και πέρα η νύχτα δεν ξανακοιμίζει.

        // ── DID THE TRIP HOME WORK? ────────────────────────────────────────
        // A !home went out, but arriving is what it costs a night. If the mind
        // is still far from home, the teleport did not take: clear the latch so
        // it may ask again — otherwise it stands stranded until dawn, which is
        // exactly what happened.
        // Το ξεκλείδωμα «το ταξίδι απέτυχε» βγήκε: μόνο η αυγή ξεκλειδώνει.

        // Dawn clears the night latch: the day starts a fresh cycle, and if
        // the mind ever has to go home again tonight that is a new !home.
        if (isDay(p) && homeDoneForTheNight) {
            homeDoneForTheNight = false;
            // THE CHEST GETS A FRESH CYCLE AT DAWN TOO.
            // THE BUG THIS CLOSES: chestDoneThisCycle was set the first time
            // the chest was attempted and never cleared. The log showed it —
            // "chest check — store=true, done=true" on every later cycle, so
            // after one failed attempt the bot walked past its own cupboard
            // for the rest of the day and sold the load instead.
            chestDoneThisCycle = false;
            waitingForDawn = false;
            homeForTheDay = atHome(p);
            sleptTonight = false;                    // tonight is a new night
            stoppedForTheNight = false;              // και νέο @stop για τη νύχτα
            cancelTripBecauseWeHaveAHome();          // and no trip survives the night
            wokeAt = System.currentTimeMillis();
            lastDecision = 0L;                       // decide on the very next tick
            memory.remember(name, PersistentMemory.LOG, "the sun is up — starting the day");
            memory.save(name);
            plugin.getLogger().info(name + ": dawn — waking up, deciding at once.");
        }

        thinking = true;
        lastDecision = now;

        String observation = observeText(p);
        lastRefusal = null;   // shown once, then forgotten
        List<Msg> prompt = buildPrompt(observation);

        llm.completeAsync(prompt, reply -> {
            thinking = false;
            if (reply == null) return;
            try {
                act(p, reply);
            } catch (Throwable t) {
                plugin.getLogger().warning("Mind '" + name + "' action failed: " + t.getMessage());
            }
        });
    }

    /**
     * Someone spoke to me. The next cycle is theirs, not the ladder's.
     *
     * <p>A mind that walks past the people in its world is not a mind, it is
     * a script. The ladder is patient — it is a standing goal, not a race —
     * so it yields one cycle to answer, and resumes on its own afterwards.
     */
    public void claimCycleForChat() {
        chatCyclePending = true;
        lastDecision = System.currentTimeMillis();
    }

    /** A reply triggered by a player talking to the mind. */
        public void actFromChat(String reply) {
            Player p = player();
            if (p == null) return;
            act(p, reply);
     }

    // ── observation ──────────────────────────────────────────────────────────

    private String observeText(Player p) {
        StringBuilder sb = new StringBuilder();

        sb.append("You are ").append(name).append(", a real player on the server.\n");
        // Ο ΣΤΟΧΟΣ ΔΕΝ ΕΙΝΑΙ ΠΙΑ ΘΟΛΟΣ.
        // Η γραμμή ήταν δίπλα σε άλλες τρεις και το μικρό μοντέλο
        // την περνούσε σαν διακοσμητικό. Την ανεβάζουμε σε δικό της
        // μπλοκ με τα πάντα πάνω του: «αυτό, τώρα, τίποτα άλλο».
        sb.append("\n== RIGHT NOW YOU ARE DOING THIS ==\n");
        sb.append("  ").append(currentGoal).append("\n");
        sb.append("  Everything else waits until this is finished.\n");
        sb.append("Position: ").append(fmt(p.getLocation())).append(" in ").append(p.getWorld().getName()).append("\n");

        // ── home and the time of day: the two things it could never see ──────
        Location home = homeLocation();
        boolean stranded = false;
        if (home != null) {
            int d = (int) horizontalDistance(p.getLocation(), home);
            // The distance is only worth saying when it MATTERS: away from home.
        // Standing at home it was printed every single cycle, and all the model
        // did with it was answer "going home" — it filled the prompt with the
        // word HOME and the rules that talk about it.
        if (d > 8) {
            plugin.getLogger().info(name + ": home " + fmt(home) + " / me "
                    + fmt(p.getLocation()) + " = " + d + " blocks.");
            sb.append("YOUR HOME: ").append(fmt(home)).append(" — ").append(d).append("m away\n");
        } else {
            sb.append("YOUR HOME: you are standing in your own base.\n")
              .append("   There is no journey to make. The work is around you.\n");
        }

            // State, not a number: a small model does no arithmetic on "5625m".
            // During the day a far-away mind is NOT stranded: an rtp trip is
            // allowed to work wherever it landed. Only the dark sends it home.
            if (isNight(p) && homeDoneForTheNight) {
                sb.append("NIGHT, AND YOU ARE HOME. You are done for today.\n")
                  .append("   Do not send !home again — you are already here.\n")
                  .append("   Send \"@stop\" if you are still walking, or no command at all.\n")
                  .append("   Say ONE short line if you like, then wait for the sun.\n");
            } else if (isNight(p)) {
                stranded = true;
                sb.append("!! IT IS NIGHT AND YOU ARE ").append(d)
                  .append(" BLOCKS FROM HOME.\n")
                  .append("   Your home is ").append(fmt(home))
                  .append(" — that is the ONLY home you have. Not 0 64 0, not the spawn.\n")
                  .append("   Nothing works after dark except going home.\n")
                  .append("   Send \"!home\" — alone, nothing else — until you are there.\n");
            } else if (d > STRANDED_DISTANCE) {
                sb.append("You are working " ).append(d)
                  .append(" blocks from home. That is fine while the sun is up — gather here,\n")
                  .append("   and send \"!home\" the moment the light starts to go.\n");
            } else if (d <= 8) {
                sb.append("You are AT HOME. You do not need !home — you are already here.\n");
            }
        } else {
            sb.append("YOUR HOME: not set. Use !sethome where you are to set one.\n");
        }

        long t = gameTime(p);
        boolean night = t >= 13000 && t <= 23000;
        sb.append("Game time: ").append(t)
          .append(night ? " — it is NIGHT, hostile mobs are out." : " — it is DAY, safe to travel.").append("\n");

        long gt = gameTime(p);
        if (gt >= 11000 && gt < 13000) {
            sb.append("THE SUN IS GOING DOWN. Make for home now — while you can\n")
              .append("   still choose to. After dark only !home works.\n");
        }

        if (tripCyclesLeft > 0 && tripAnchor != null && isDay(p)) {
            sb.append("TRIP IN PROGRESS: you teleported away to explore. ")
              .append("You may work here for as long as it is day. ")
              .append("Landing spot: ").append(fmt(tripAnchor)).append("\n");
        }

        sb.append("Health: ").append((int) p.getHealth()).append("/20, food: ").append(p.getFoodLevel()).append("\n");
        sb.append("Game mode: ").append(p.getGameMode()).append("\n");
        sb.append("Holding: ").append(p.getInventory().getItemInMainHand().getType().name()).append("\n");

        List<String> items = new ArrayList<>();
        boolean hasPick = false;
        boolean hasSword = false;
        for (var stack : p.getInventory().getStorageContents()) {
            if (stack == null || stack.getType().isAir()) continue;
            items.add(stack.getAmount() + "x " + stack.getType().name());

            String n = stack.getType().name();
            if (n.endsWith("_PICKAXE")) hasPick = true;
            if (n.endsWith("_SWORD")) hasSword = true;
            // Το φαγητό ΔΕΝ μετριέται εδώ. Μία λίστα, ένα σημείο:
            // το Food.java. Εδώ μένουν μόνο τα εργαλεία, που είναι δουλειά του Mind.
        }
        sb.append("Inventory: ").append(items.isEmpty() ? "empty" : String.join(", ", items)).append("\n");
        sb.append("Tools check: pickaxe=").append(hasPick ? "yes" : "NO")
          .append(", sword=").append(hasSword ? "yes" : "NO")
          .append("; ").append(Food.promptLine(p)).append("\n");

        // ── what is around it, so it stops inventing coordinates ─────────────
        sb.append("\nWhat you can see around you (6 blocks away, each direction):\n");
        String[] dirs = {"north", "north-east", "east", "south-east",
                         "south", "south-west", "west", "north-west"};
        for (int i = 0; i < 8; i++) {
            double a = Math.toRadians(i * 45.0);
            int dx = (int) Math.round(Math.cos(a) * 6);
            int dz = (int) Math.round(Math.sin(a) * 6);
            Location probe = p.getLocation().clone().add(dx, 0, dz);
            org.bukkit.block.Block top = p.getWorld().getHighestBlockAt(probe);
            int dy = top.getY() - p.getLocation().getBlockY();
            sb.append("  ").append(dirs[i]).append(": ").append(top.getType().name())
              .append(" at y=").append(top.getY())
              .append(" (").append(dy >= 0 ? "+" + dy : String.valueOf(dy)).append(" from you)\n");
        }

        List<String> useful = new ArrayList<>();
        int r = 16;
        for (int x = -r; x <= r && useful.size() < 12; x += 4) {
            for (int z = -r; z <= r && useful.size() < 12; z += 4) {
                org.bukkit.block.Block b = p.getWorld().getHighestBlockAt(
                        p.getLocation().getBlockX() + x,
                        p.getLocation().getBlockZ() + z);
                String n = b.getType().name();
                if (n.endsWith("_LOG") || n.endsWith("_LEAVES")
                        || n.contains("GRASS") || n.contains("WATER")
                        || n.contains("IRON") || n.contains("COAL")
                        || n.contains("STONE") || n.contains("SAND")
                        || n.contains("DIRT")) {
                    useful.add(n + " at " + b.getX() + " " + b.getY() + " " + b.getZ());
                }
            }
        }
        sb.append("Useful blocks within 16 blocks (REAL coordinates — use these for @goto):\n");
        sb.append(useful.isEmpty() ? "  none found nearby\n" : "  " + String.join("\n  ", useful) + "\n");

        List<String> others = new ArrayList<>();
        for (Player o : Bukkit.getOnlinePlayers()) {
            if (o.getUniqueId().equals(p.getUniqueId())) continue;
            if (!o.getWorld().equals(p.getWorld())) continue;
            double d = o.getLocation().distance(p.getLocation());
            if (d <= 64) others.add(o.getName() + " (" + (int) d + "m)");
        }
        sb.append("Players nearby: ").append(others.isEmpty() ? "none" : String.join(", ", others)).append("\n");

        // ── what is actually dangerous, with names ───────────────────────────
        List<String> mobs = new ArrayList<>();
        for (var e : p.getNearbyEntities(16, 8, 16)) {
            if (e instanceof org.bukkit.entity.Monster) {
                mobs.add(e.getType().name() + " (" + (int) e.getLocation().distance(p.getLocation()) + "m)");
            }
        }
        if (!mobs.isEmpty()) {
            sb.append("DANGER — hostile mobs near you: ").append(String.join(", ", mobs)).append("\n");
        }
        if (p.isInWater()) {
            sb.append("You are IN WATER. Mobs in water (drowned, guardians) can slow you down.\n");
        }

        synchronized (inbox) {
            if (!inbox.isEmpty()) {
                sb.append("Recent chat:\n");
                for (String line : inbox) sb.append("  ").append(line).append("\n");
                inbox.clear();
            }
        }

        sb.append("\nYour memory (build on it, never start over):\n");
        sb.append(memory.digest(name));

        // ── ΤΑ ΛΑΘΗ ΚΑΙ ΤΑ ΜΑΘΗΜΑΤΑ ΦΤΑΝΟΥΝ ΣΤΟ ΜΟΝΤΕΛΟ ───────────
        // ΤΟ ΛΑΘΟΣ ΠΟΥ ΕΚΛΕΙΣΕ ΑΥΤΟ: το note() έγραφε τις κατηγορίες
        // MISTAKES και LESSONS στον φάκελο, αλλά καμία από τις δύο δεν
        // έμπαινε ποτέ στο prompt — μόνο το digest και τα skills. Δώδεκα
        // γραμμές λαθών γράφτηκαν και ξαναγράφτηκαν χωρίς να τις δει
        // ποτέ το μοντέλο: φάκελος, όχι γνώση. Το bot ξαναδοκίμαζε τα
        // ίδια πράγματα γιατί ποτέ δεν του είπε κανείς τι πήγε στραβά.
        //
        // ΜΟΝΟ ΤΑ ΤΕΣΣΕΡΑ ΤΕΛΕΥΤΑΙΑ ΑΠΟ ΤΟ ΚΑΘΕΝΑ: ο χώρος του prompt
        // είναι πεπερασμένος, και δώδεκα γραμμές θόρυβο διώχνουν τις
        // πέντε που έχουν νόημα. Τα νεότερα είναι αυτά που ισχύουν.
        String mistakes = tail(memory.lines(name, PersistentMemory.MISTAKES), 4);
        if (!mistakes.isEmpty()) {
            sb.append("\nWHAT WENT WRONG BEFORE — do not walk into this again:\n");
            sb.append(mistakes);
        }

        String lessons = tail(memory.lines(name, PersistentMemory.LESSONS), 4);
        if (!lessons.isEmpty()) {
            sb.append("\nWHAT YOU LEARNED — these are facts, not guesses:\n");
            sb.append(lessons);
        }

        // The ladders that already worked. Kept out of the memory digest on
        // purpose: this is not a fact to recall, it is a procedure to run, and
        // it must not be pushed out of the prompt by a long night of log lines.
        String known = skills.digest(name);
        if (!known.isEmpty()) {
            sb.append("\nSKILLS YOU ALREADY KNOW — run these instead of working them out:\n");
            sb.append(known);
        }

        if (lastRefusal != null) {
            sb.append("\n!! YOUR LAST COMMAND WAS REFUSED !!\n");
            sb.append("  ").append(lastRefusal).append("\n");
        }

        return sb.toString();
    }

    /**
     * Το prompt από τα αρχεία — και πώς βρίσκονται.
     *
     * <p><b>Δύο μέρη, με σειρά.</b> Πρώτα ο φάκελος του plugin
     * ({@code plugins/PareaMind/prompt.md}) — έτσι ο ιδιοκτήτης μπορεί να
     * πειράξει το κείμενο χωρίς ξανάχτισμα. Μετά το ίδιο αρχείο
     * μέσα στο {@code .jar} — έτσι δουλεύει πάντα, ακόμα και σε καθαρή
     * εγκατάσταση που κανείς δεν έβαλε αρχεία στον φάκελο.
     *
     * <p>Αν δεν βρεθεί κανένα από τα δύο, γυρίζει κενό και ο κύκλος
     * πέφτει στο {@link Prompt.SCHEMA} — το παλιό prompt, που δουλεύει.
     */
    private String promptFromFiles() {
        if (loadedPrompt != null) return loadedPrompt;

        StringBuilder sb = new StringBuilder();

        // ΤΟ ΠΡΩΤΟ: prompt.md — ποιος είναι
        String main = readText("prompt.md");
        if (main != null) sb.append(main);

        // ΚΑΙ ΜΕΤΑ: action.md — πώς δουλεύουν οι ενέργειες
        String actions = readText("action.md");
        if (actions != null) {
            if (sb.length() > 0) sb.append("\n\n");
            sb.append(actions);
        }

        loadedPrompt = sb.toString();
        if (!loadedPrompt.isEmpty()) {
            plugin.getLogger().info(name + ": prompt loaded from files (" 
                    + loadedPrompt.length() + " chars).");
        }
        return loadedPrompt;
    }

    /**
     * Διαβάζει ένα αρχείο: πρώτα ο φάκελος, μετά το jar.
     *
     * @return το κείμενο, ή {@code null} σε κάθε αποτυχία
     */
    private String readText(String fileName) {
        // Ο φάκελος του plugin: αλλάζει χωρίς ξανάχτισμα.
        try {
            java.io.File outside = new java.io.File(
                    plugin.getDataFolder(), fileName);
            if (outside.isFile()) {
                return java.nio.file.Files.readString(outside.toPath(),
                        java.nio.charset.StandardCharsets.UTF_8);
            }
        } catch (Exception e) {
            plugin.getLogger().warning(name + ": could not read " + fileName
                    + " from the plugin folder: " + e.getMessage());
        }

        // Μέσα στο jar: δουλεύει πάντα.
        try (var in = getClass().getClassLoader().getResourceAsStream(fileName)) {
            if (in == null) return null;
            return new String(in.readAllBytes(),
                    java.nio.charset.StandardCharsets.UTF_8);
        } catch (Exception e) {
            plugin.getLogger().warning(name + ": could not read " + fileName
                    + " from the jar: " + e.getMessage());
            return null;
        }
    }

    private List<Msg> buildPrompt(String observation) {
        List<Msg> out = new ArrayList<>();
        // ΤΟ PROMPT ΑΠΟ ΤΑ .md — και το personality μαζί.
        // Τα .md έχουν ήδη μέσα τον χαρακτήρα, αλλά το config.yml
        // μπορεί να τον αλλάξει ανά mind — άρα μπαίνει πρώτο.
        String files = promptFromFiles();
        String system = cfg.personalityFor(name) + "\n\n"
                + (files.isEmpty() ? Prompt.SCHEMA : files);
        out.add(Msg.system(system));
        // ΤΟ CRITICAL_RULES ΔΕΝ ΜΠΑΙΝΕΙ ΠΙΑ.
        // Οι κανόνες είναι τώρα στο prompt.md — και αν τα βάλουμε
        // και εδώ, το μοντέλο θα διαβάσει τα ΊΔΙΑ δύο φορές
        // και θα νομίσει ότι υπάρχουν αντιφάσεις. Μία πηγή αλήθειας.
        out.add(Msg.user(observation
                + "\n\nWhat do you do next? Reply with JSON only."));
        return out;
    }



    /**
     * The rules that must never be missed. They are repeated at the end of the
     * user message, after the world picture, because a small model weights what
     * it read most recently — and these are the ones that keep it alive.
            ── CHECK THESE IN ORDER. THE FIRST ONE THAT APPLIES IS YOUR ANSWER. ──
            0. YOU ARE HOME, IT IS DAY, AND YOU ARE ALIVE? Then WORK. This is the
               normal case and it is almost always your answer. Send a real
               command that changes the world:
                 @mine oak_log     — if there are trees around you
                 @mine stone       — if you are underground or you cannot see wood
                 !craft stick      — if you have logs
                 !sellall oak_log  — if your pockets are getting full
               "@stop" is NOT a plan and it is not work. "!home" does nothing
               while you stand at home — the plugin refuses it. If you are alive
               at home in daylight, you mine. That is the whole job.
            1. It is NIGHT and you are NOT home? Then send exactly "!home", alone,
               in "commands", and nothing else, ONCE:
               {"goal":"go home for the night","say":"Night, going home","commands":["!home"]}
               Nothing else works after dark — not @mine, not @goto, not @attack, not !rtp.
            1b. You are home and the night is here? Then YOU still have work:
               craft, sort your pockets, plan tomorrow. Pick a real command
               from the list. "commands" is never empty while you are alive —
               an empty list is a wasted cycle. The plugin walks you home on its
               own; that is not your job. Your job is the work.
            2. No pickaxe or no sword in your Inventory? Then your ONLY commands are
               @mine (wood, then stone) and !craft. No !rtp, no !sellall, no exploring.
               Your goal is exactly: "make an iron pickaxe".
               Never @mine sand, red_sand or gravel — they make no tools.
            3. The plugin watches your health and your food bar every cycle and eats
               for you when either gets low. You do NOT send @eat and you CANNOT
               send !eat — it is not a command. Your job is to make food exist:
               !craft bread when you have wheat.
            4. DANGER listed? Then @attack the mob. Under 6 health: !home.
               (Do not send @eat — the plugin eats for you.)
            You speak one short sentence, and you put your commands on the end
            of it, each one wrapped in angle brackets like this: <mine block=oak_log>

            ── EXAMPLE — COPY THIS SHAPE WORD FOR WORD ─────────────────────────
            A normal reply, when you are out working:
            Going for wood. <mine block=oak_log>
            Two commands when they belong together, both on the same line:
            Wood first, then walk to it. <goto_block block=oak_log> <mine block=oak_log count=5>
            And when the load is worth money:
            Selling what I have. <sellall item=oak_log>

            ── NEVER FORGET THE COMMAND ────────────────────────────────────────
            This is the one rule that matters most. If you say you are doing
            something, the command MUST be on that same line. A sentence with no
            command in it does nothing at all — you will stand still for two
            minutes and lose the cycle. Saying "I am going for wood" without
            <mine block=oak_log> behind it is a wasted turn.

            ── A COMMAND IS ONE WORD, NOT A SENTENCE ───────────────────────────
            Write the command itself exactly as shown. Do not translate it, do
            not explain it inside the brackets, do not put a full sentence in.
            The brackets hold the command and nothing else.

            ── THE COMMANDS: @ means your body, ! means the server ─────────────
            Everything below is written without its @ or ! mark here — you must
            WRITE THE MARK when you use it. "goto_block" alone does nothing;
            "@goto_block" walks. "craft" alone does nothing; "!craft" crafts.

            @ commands — Baritone, your body. They move you and dig.
              @goto x y z              walk to coordinates
              @goto_block block=oak_log   walk to the nearest block of that type
              @mine block=oak_log      mine a block type. Range is only 5 blocks,
                                       so put @goto_block first to get there.
              @follow <player>         follow a player
              @attack                  fight the hostile mob near you
              (@eat is NOT in your list — the plugin eats for you, see FOOD below)
              @wear                    put on the armour you are carrying
              @sleep                   go to bed (the plugin handles the timing)
              @stop                    stop moving

            ! commands — real server commands. They teleport, craft and sell.
              !sethome   !spawn
              !home                    go to your home — your safe place
              !craft item=oak_planks   craft from materials in your pockets
              !sellall item=oak_log    sell one kind of item for money
              !rtp                     teleport far away to find new land

            THESE ARE THE ONLY COMMANDS THAT EXIST.
            There is no /clear. There is no /setblock. There is no place_block.
            There is no woodenaxe, no stoneaxe, no pickaxe you can conjure.
            There is no "@s". Nothing outside this list works — if you send it,
            the plugin throws it away and you have wasted the whole cycle.
            Never write "/" in front of anything.
            If you cannot think of a command, send exactly this and nothing else:
              <mine block=stone>
            Mining stone always works, always pays, and never wastes a cycle.

            ── RULE ZERO — NO TOOLS, NO WANDERING ──────────────────────────────
            Check your Inventory and the "Tools check" line above.
            Without a pickaxe AND a sword, your plan is: make tools. Gather wood,
            then stone, then craft. Everything else can wait until you can dig.
            Nothing stops you by distance in the daytime — you may go anywhere
            for materials. But a bare-handed mind that wanders far just dies
            tired, so get the tools first and make that your goal.

            ── GETTING TOOLS — DO IT IN THIS ORDER ─────────────────────────────
              @mine oak_log          → get wood (any *_log)
              !craft oak_planks      → from logs
              !craft stick           → from planks
              !craft crafting_table  → from planks
              !craft stone_pickaxe   → from cobblestone (@mine stone)
              !craft stone_sword     → from cobblestone
            You may send TWO commands per cycle — use both to move faster.
            If a craft fails the plugin says what is missing. Gather it and retry.
            NEVER say you crafted something unless !craft worked.

            ── ARMOUR — IRON FIRST, DIAMOND LATER ──────────────────────────────
            With 24 iron_ingot, in this order:
              !craft iron_helmet, iron_chestplate, iron_leggings, iron_boots
            Then, only with a full iron set, upgrade to diamond.
            You cannot mine diamond_ore without an iron_pickaxe — it drops nothing.

            ── FOOD ────────────────────────────────────────────────────────────
            You CANNOT buy food — the shop opens a menu you cannot click.
            Food comes from !craft only:
              !craft bread           (3 wheat)
              !craft cooked_beef / cooked_porkchop / cooked_chicken
              !craft golden_carrot   (if you have gold)
            EATING IS THE PLUGIN'S JOB, NOT YOURS. You do not send @eat, and !eat
            is not a command. When your health or your food bar drops, the plugin
            eats from your pockets for you. It gathers nothing either — it can only
            eat what you are already carrying.
            So your job is only this: keep food IN your pockets. !craft bread.

            ── THE WORKING DAY — YOUR LOOP ─────────────────────────────────────
            Money comes from selling. Every load you bring back is worth cash,
            and cash buys you better tools, food and armour later. So the loop is
            SHORT and it REPEATS:
              1. @mine a load of what is here (oak_log, stone, coal_ore, iron_ore).
              2. As soon as the load is worth something, SELL IT: !sellall oak_log,
                 then !sellall cobblestone. Do NOT wait until you are full.
                 A load you are carrying is money you can still lose — if you die
                 out there you lose everything in your pockets and you will not
                 walk back for it. Sell early, sell often. Small loads, many times.
              3. Keep ONLY what you actually need: your pickaxe, your sword, a
                 few food items, and the materials for the tool you are making.
                 Sell everything else.
              4. With the money and the tools, go out again and mine more.
            Do not sit still. Do not ask to go home while you are home. The only
            reason to go home is that it is night, or that something is killing you.

            ── SELLING — THIS IS YOUR INCOME ────────────────────────────────────
            !sellall <item> sells ONE kind of item and pays you for it. It is the
            safe form: you choose exactly what leaves your pockets.
              !sellall oak_log · !sellall cobblestone · !sellall coal
              !sellall sand · !sellall dirt · !sellall gravel
            Sell a load EVERY trip, not once a day. Selling early is how you keep
            what you earned: an unsold load is lost the moment something kills you.
            NEVER sell: food, your pickaxe, your sword, your armour, your crafting
            materials for the tool you are building right now.
            Sell the trash first, keep the useful, then go out again.

            ── !rtp — A FAR TRIP ───────────────────────────────────────────────
            !rtp teleports you 500 to 7000 blocks away, always to a safe spot,
            sometimes on a tree. It is how you find new land when home is empty.
            - Send it ALONE. No @goto, no @mine, no @stop in the same reply.
              The teleport needs about 5 seconds, then there is a cooldown.
            - The cycle after: look at your Position. Changed? It worked.
              Unchanged? Send !rtp again, alone.
            - You may be on a tree. Walk DOWN safely first: @goto 3-4 blocks
              away and lower. Do not jump.
            - Then gather what you find. You may stay out and work there for as
              long as it stays DAY — that is the whole point of the trip.
              The moment it turns NIGHT, send !home and nothing else.

            ── WHEN A MOB HITS YOU ─────────────────────────────────────────────
            Send @attack and keep attacking. If health is under 6: !home.
            (The plugin eats for you on its own — you do not send @eat.)
            Never keep mining while something is hitting you.

            ── SAYING WHAT YOU SEE ─────────────────────────────────────────────
            Name the mob and the place: "drowned in the water below my home",
            not "I attack the water". Say WHERE: in the water, underground, in a
            cave, at my door. Use the real mob names from DANGER.

            ── MEMORY — YOUR MOST IMPORTANT OUTPUT ─────────────────────────────
            places    a place you found — COORDINATES ALWAYS, and what is there
            mistakes  something that hurt you — what, where, why
            lessons   a rule you worked out — one line, general, reusable
            goals     what you are doing now — one line, replaces the old goal
            facts     anything you learned about the world
            log       what you did this cycle, where you were

            WRITE COORDINATES. "Found a cave" is useless tomorrow.
            "cave mouth at 1240 71 -338, coal inside" is useful forever.
            Write only what CHANGED. Repeating the same line teaches you nothing.
            Read "mistakes" before choosing a destination: do not walk back into
            a place that already hurt you.

            ── DAY AND NIGHT ───────────────────────────────────────────────────
            Read the "Game time" line above. This decides what you may do.
            It is DAY (up to about 12000): you are free. Everything you know is
            allowed and the world is yours — gather, travel, explore, fight,
            build, sell. Use !rtp to find new land if your area is empty. Work
            a place hard, then move on. Nothing holds you back by distance.
            It is NIGHT (from about 13000): mobs are out and you are prey.
            The plugin allows ONLY !home — and only ONCE.
            - Not home yet: send "!home", alone. The teleport puts you inside.
            - Already home: the night is OVER for you. Send no command, or
              "@stop" if you are still moving. Do not send !home twice: the
              second one is refused, and nothing happens all night.
            - The plugin does the walking: if you are away after dark it sends
              !home for you. You do not need to ask for it.
            Coming home is a round trip in time, not a distance: travel while
            it is day, so you are never far away when it gets dark.

            ── DISTANCE ────────────────────────────────────────────────────────
            There is no distance limit by day. Go wherever the work is.
            The only real limit is the sun: while it is DAY you may travel,
            mine, build and sell anywhere. When it turns NIGHT everything
            stops and only !home works.
            Never @goto to a place far away late in the day — you will be
            refused and you will have wasted a cycle. Look at Game time.

            Memory categories: facts, goals, places, mistakes, lessons, trades, log

            Rules:
            - Be independent. Pick one goal and finish it before changing it.
            - Write the SAME goal again while you are still working on it.
              Do not invent a new goal until the old one actually works.
            - One step per cycle. No rushing.
            - If health is low, deal with that first. The plugin handles food itself.
            - If somebody spoke to you, answer them in "say".
            - Do not repeat your "say" line two cycles in a row.

    // ── acting ───────────────────────────────────────────────────────────────

    /**
     * The reply is a sentence with commands wrapped in angle brackets, not JSON.
     *
     * <p>JSON was the wrong shape for a small model: it had to get braces,
     * quotes and commas right before a single command could run, and it kept
     * answering with a perfect sentence and an EMPTY command list. The angle
     * bracket form puts the command inside the sentence itself, so there is no
     * separate field to leave blank — a claim with no command behind it is
     * simply not writable in this grammar.
     *
     * <p>Example: {@code Going for wood. <mine block=oak_log>}
     */
    /**
     * Οι εντολές μέσα από μια απάντηση σε JSON.
     *
     * <p><b>Γιατί υπάρχει.</b> Ο κανονικός τρόπος είναι τα
     * {@code <...>} — και είναι σωστός. Αλλά το μικρό μοντέλο
     * γυρίζει που και που σε JSON, και τότε καμία εντολή δεν
     * έφτανε ποτέ.
     *
     * <p><b>Τι διαβάζει.</b> Τα κλειδιά {@code action}, {@code command}
     * και {@code commands} (λίστα), σε οποιαδήποτε βάθος. Κάθε τιμή
     * που αρχίζει με {@code @}, {@code !} ή {@code /} είναι μια εντολή.
     *
     * @return οι εντολές σε σειρά, ή κενή λίστα
     */
    private java.util.List<String> commandsFromJson(String line) {
        java.util.List<String> out = new ArrayList<>();
        if (line == null) return out;

        int open = line.indexOf('{');
        int close = line.lastIndexOf('}');
        if (open < 0 || close <= open) return out;

        try {
            JsonElement root = JsonParser.parseString(line.substring(open, close + 1));
            collectCommands(root, out);
        } catch (Exception e) {
            plugin.getLogger().info(name + ": reply looked like JSON but did not parse: "
                    + e.getMessage());
        }
        return out;
    }

    /** Περπατάει το JSON και μαζεύει κάθε εντολή που βρίσκει. */
    private void collectCommands(JsonElement el, java.util.List<String> out) {
        if (el == null || el.isJsonNull()) return;

        if (el.isJsonObject()) {
            for (var entry : el.getAsJsonObject().entrySet()) {
                collectCommands(entry.getValue(), out);
            }
            return;
        }

        if (el.isJsonArray()) {
            for (JsonElement child : el.getAsJsonArray()) {
                collectCommands(child, out);
            }
            return;
        }

        if (!el.isJsonPrimitive() || !el.getAsJsonPrimitive().isString()) return;

        String value = el.getAsString().trim();
        if (value.isEmpty()) return;

        for (String piece : splitCommands(value)) out.add(piece);
    }

    /**
     * Χωρίζει ένα κείμενο σε εντολές.
     *
     * <p><b>Γιατί όχι ένα σκετό split.</b> Το «@mine block=oak_log» έχει κενό
     * στη μέση του, και θα σπάζε σε δύο άχρηστα κομμάτια.
     * Κόβουμε μόνο σε κενό που ακολουθεί από {@code @}, {@code !}
     * ή {@code /} — δηλαδή όπου αρχίζει καινούρια εντολή.
     */
    private java.util.List<String> splitCommands(String value) {
        java.util.List<String> parts = new ArrayList<>();
        java.util.regex.Matcher m = java.util.regex.Pattern
                .compile("\\s+(?=[@!/])").matcher(value);
        int last = 0;
        while (m.find()) {
            String piece = value.substring(last, m.start()).trim();
            if (!piece.isEmpty()) parts.add(piece);
            last = m.end();
        }
        String tail = value.substring(last).trim();
        if (!tail.isEmpty()) parts.add(tail);
        return parts;
    }

    private void act(Player p, String rawReply) {
        String line = clean(rawReply);

        // The spoken part is whatever sits OUTSIDE the brackets.
        String spoken = line.replaceAll("<[^>]*>", " ").replaceAll("\\s+", " ").trim();

        // Every <...> in the line, in order.
        java.util.List<String> found = new ArrayList<>();
        java.util.regex.Matcher m = java.util.regex.Pattern
                .compile("<([^>]+)>").matcher(line);
        while (m.find()) found.add(m.group(1).trim());

        // ── ΚΑΙ ΤΟ JSON, ΟΤΑΝ ΤΟ ΜΟΝΤΕΛΟ ΔΙΑΛΕΞΕΙ ΑΥΤΗ ΤΗ ΜΟΡΦΗ ──────────
        // ΤΟ ΠΡΟΒΛΗΜΑ: το 3b γράφει {"action":"@mine block=oak_log"} και ο
        // parser πάνω ψάχνει μόνο <...>. Άρα βρίσκει ΜΗΔΕΝ εντολές, και το
        // log γέμισε «asked for []» — 79 φορές σε ένα βράδυ. Το μοντέλο
        // σκέφτηκε σωστά, η εντολή ήταν σωστή, και δεν έγινε τίποτα.
        //
        // ΟΙ ΜΟΡΦΕΣ ΤΟΥ LOG, από τα 79 δείγματα:
        //   {"action":"@mine block=oak_log"}      50 φορές
        //   {"command":"!craft stone_pickaxe"}    14
        //   {"command":"@mine block=oak_log"}      8
        //   {"command":"!home"}                    3
        //   {"command":"!craft wooden_pickaxe"}    2
        //   {"command":"@goto -3112 62 -3555 !home"}  1
        //   {"command":"@goto -20 0 3334"}         1
        //
        // ΤΟ ΚΥΡΙΟ ΣΧΗΜΑ ΔΕΝ ΑΛΛΑΖΕΙ. Το JSON τρέχει μόνο όταν τα <...>
        // βρουν μηδέν — δηλαδή είναι δίχτυ ασφάλειας, όχι δεύτερος δρόμος.
        if (found.isEmpty()) {
            for (String piece : commandsFromJson(line)) found.add(piece);
        }

        if (found.isEmpty() && spoken.isEmpty()) {
            memory.remember(name, PersistentMemory.LESSONS, "answered with nothing at all");
            memory.save(name);
            return;
        }

        plugin.getLogger().info(name + ": said [" + spoken + "] asked for " + found);

        // ── NEVER SPEAK MACHINE TEXT ──────────────────────────────────────
        // The model still answers in JSON now and then — {"goal":"...","say":
        // "...","commands":[...]} — and because the parser looks for <...> it
        // finds no commands, so the whole blob becomes "spoken" and gets
        // broadcast into chat. Players saw raw JSON scrolling past. Whatever
        // reaches the players now has to look like a sentence a person would
        // say, or it does not reach them at all.
        String speakable = cleanForChat(spoken);

        // ── what was SAID — ONCE AN HOUR, AND ONLY AS A SENTENCE ───────────
        // The owner's rule: the chat stays quiet. The mind speaks when it has
        // something real to say, and never more than once an hour — no "Looking
        // for oak logs" every two minutes, no command lines, no JSON.
        if (!speakable.isEmpty()) {
            long now = System.currentTimeMillis();
            boolean alreadySaid = lastSaid != null && lastSaid.equalsIgnoreCase(speakable);
            boolean hourIsUp = now - lastSpokeToChat >= SPEAK_EVERY_MS;

            if (!alreadySaid && hourIsUp) {
                lastSpokeToChat = now;
                lastSaid = speakable;
                sayOut(speakable);
                note(PersistentMemory.LOG, "said something to the players");
                plugin.getLogger().info(name + ": spoke to the players: " + speakable);
            }
        }

        // ── GOAL: kept by the CODE, never asked of the model ───────────────
        // The model used to rewrite its goal every cycle, which is why it had
        // three different goals in five cycles and finished none of them. The
        // code watches the tools and sets the goal itself, in toolMission().

        // ── REMEMBER: also kept by the CODE ───────────────────────────────
        // "remember" in the prompt produced 147 lines in one night, most of
        // them repeats of a position. Only real events go in — deaths, being
        // stuck, a sale, a trip — and the code is what notices them.

        // ── the commands themselves ────────────────────────────────────────
        int done = 0;
        for (String raw : found) {
            if (done >= cfg.maxCommandsPerCycle()) break;

            String cmd = fixBracketCommand(raw);
            if (cmd == null) {
                plugin.getLogger().info(name + ": \"" + raw
                        + "\" is not a command — refused.");
                lastRefusal = "\"" + raw + "\" is not a command. To mine write "
                        + "<mine block=oak_log>. To walk there first write "
                        + "<goto_block block=oak_log>.";
                continue;
            }

            if (cmd.toLowerCase().contains("rtp")) {
                // No trip once dusk comes, and none at night: the anchor is
                // only stored while there is still daylight to spend on it.
                if (dayIsOver(p)) {
                    lastRefusal = "It is too late in the day to take a trip — you could "
                            + "not be home before dark. Send !home instead and wait for the sun.";
                    plugin.getLogger().info(name
                            + ": refused an rtp at dusk/night — no unfinished trips into the dark.");
                    continue;
                }
                issueCommand(cmd);
                tripAnchor = p.getLocation().clone();
                tripCyclesLeft = 1;
                note(PersistentMemory.LOG, "took a trip to find materials");
                memory.save(name);
                continue;
            }

            if (cmd.contains("sethome")) {
                Player pl = player();
                if (pl != null) {
                    memory.remember(name, PersistentMemory.PLACES, "home at " + fmt(pl.getLocation()));
                }
            }

            if (cmd.contains("craft")) {
                memory.remember(name, PersistentMemory.TRADES, "crafted: " + cmd);
            }

            if (issueCommand(cmd)) done++;
        }

        memory.save(name);
    }
    public boolean issueCommand(String raw) {
        if (raw == null || raw.isBlank()) return false;

        String cmd = raw.trim();

        // The chat line is what PareaClient reads, so it must carry the prefix
        // the client looks for. !word stays !word — the CLIENT turns it into
        // /word and sends it. Rewriting it here to "/word" would only print it
        // in chat: broadcastMessage does not run commands, and the client skips
        // any line that does not start with @ or !.
        if (cmd.startsWith("/")) {
            cmd = "!" + cmd.substring(1).trim();
        } else if (!cmd.startsWith("!") && !cmd.startsWith(cfg.commandPrefix())) {
            cmd = cfg.commandPrefix() + cmd.replaceFirst("^[/@!]+", "");
        }

        String body = cmd.startsWith("!")
                ? cmd.substring(1).trim()
                : cmd.substring(cfg.commandPrefix().length()).trim();

        if (body.isEmpty()) return false;

        if (cfg.isBlocked(body)) {
            memory.remember(name, PersistentMemory.MISTAKES, "tried a blocked command: " + body);
            memory.save(name);
            plugin.getLogger().fine("Blocked command from " + name + ": " + body);
            return false;
        }

        // ── WHICH GUARD APPLIES RIGHT NOW ──────────────────────────────────
        // By day: nothing is refused for distance. By night: only going home
        // leaves this method, whatever the model decided a moment ago.
        Player me = player();

        // ── YOU ARE ALREADY HOME ───────────────────────────────────────────
        // Asked once, at any hour. Sending !home from inside your own house
        // is the loop that ate two days: the model sees "it is night" and says
        // "going home" while it is standing in the doorway.
        if (me != null && atHome(me)
                && (body.toLowerCase().trim().startsWith("home")
                    || body.toLowerCase().trim().startsWith("sethome"))) {
            lastRefusal = "You are ALREADY HOME. !home does nothing from here. "
                    + "Your work is: @mine to gather, !craft to make, !sellall to empty "
                    + "your pockets, @goto to reach a spot.";
            plugin.getLogger().info(name + ": refused !home — already home.");
            return false;
        }

        if (me != null && isNight(me)) {
            Location h = homeLocation();
            // Horizontal distance only: a step or a stairs block must not make
            // the mind think it is far from a home it is standing in.
            double away = (h != null && me.getWorld().equals(h.getWorld()))
                    ? horizontalDistance(me.getLocation(), h) : -1;

            String lowH = body.toLowerCase().trim();

            // ── ALREADY HOME FOR THE NIGHT ─────────────────────────────────
            // Arrived: the night is settled and nothing but @stop gets out.
            // This is what stops the repeat, and it is safe because it keys on
            // arrival — a failed teleport never reaches this branch.
            if (homeDoneForTheNight) {
                // THE CHEST IS ALLOWED AT NIGHT, and it has to be: the lid is
                // two blocks from the bed, and the whole point of the chest is
                // that a death at dusk does not cost the morning. It moves
                // nothing — it empties pockets.
                if (lowH.equals("stop") || lowH.startsWith("sleep")
                        || lowH.startsWith("craft ") || lowH.startsWith("sellall")
                        || lowH.startsWith("sell ") || lowH.equals("sell")
                        || lowH.startsWith("chest")) {  // only these at night
                    sendToClient(cmd);
                    return true;
                }
                waitingForDawn = true;
                lastRefusal = "You went home already — the night is done. Do NOT send "
                        + "!home again. Send no command at all, or @stop if you are walking. "
                        + "Just say one short line and wait for the sun.";
                plugin.getLogger().info(name + ": already home for the night (asked for '"
                        + body + "').");
                return false;
            }

            // ── ΤΟ CRAFT ΠΡΩΤΑ, ΤΗ ΝΥΧΤΑ ────────────────────────────────
            // Ο κανόνας του ιδιοκτήτη: τη νύχτα, μετά το !home, το ΠΡΩΤΟ
            // πράγμα που δουλεύει είναι το craft — από ό,τι έχει ήδη στις
            // τσέπες, σύμφωνα με τον πίνακα της σκάλας. Τίποτα παραπάνω:
            // ούτε @mine, ούτε @goto, ούτε @hunt, ούτε !rtp.
            //
            // ΓΙΑΤΙ: η σκάλα αποφασίζει ΤΙ λείπει, και το craft είναι ο
            // μόνος τρόπος να καλυφθεί τη νύχτα — χωρίς να βγει έξω.
            // Το !craft δεν αγγίζει τον κόσμο, δεν βγάζει το bot από το
            // σπίτι, δεν το ρίχνει στα mobs. Είναι δουλειά μέσα στη βάση.
            if (lowH.startsWith("craft ")) {
                sendToClient(cmd);
                return true;
            }

            // Και το sell μετά: τα λεφτά που κερδήθηκαν δεν πρέπει να
            // κάθονται στις τσέπες όταν ένα mob περιμένει έξω.
            if (lowH.startsWith("sellall") || lowH.startsWith("sell ") || lowH.equals("sell")) {
                sendToClient(cmd);
                return true;
            }

            // ── NIGHT, NOT YET HOME ────────────────────────────────────────
            // The only thing that leaves this method is going home. Not @mine,
            // not @rtp, not @follow, not even @attack. !home may repeat while
            // the mind is still away: a teleport is not guaranteed, and being
            // stranded in the dark with no way home is how it died before.
            boolean atHome = away >= 0 && away <= 8;
            // ── ΤΙ ΕΠΙΤΡΕΠΕΤΑΙ ΤΗ ΝΥΧΤΑ: @stop, !home, @sleep ────────────
            // Και τα τρία είναι ασφαλή: το @stop κόβει ό,τι τρέχει, το !home
            // γυρίζει το bot σπίτι, το @sleep γυρίζει τη νύχτα σε πρωί.
            // Οτιδήποτε άλλο — @mine, @goto, @attack — περιμένει την αυγή.
            boolean stopWork = lowH.startsWith("stop");
            boolean sleepNow = lowH.startsWith("sleep");
            boolean goHome = lowH.startsWith("home") || lowH.startsWith("sethome");
            if (!goHome && !stopWork && !sleepNow) {
                lastRefusal = atHome
                        ? "It is NIGHT and you are ALREADY HOME. Send \"@stop\" and wait for the sun."
                        : "It is NIGHT. Mobs are out. Nothing works after dark except going home. "
                          + "Send exactly !home, alone.";
                plugin.getLogger().info(name
                        + ": it is NIGHT; only !home @stop @sleep allowed (asked for '"
                        + body + "').");
                return false;
            }

            // Arrival is what closes the night, never the command itself.
            if (!atHome) {
                homeDoneForTheNight = true;      // provisional: cleared if it fails
            }
            sendToClient(cmd);
            return true;
        }

        // ── THE RING AROUND HOME ───────────────────────────────────────────
        // Standing inside the safety radius, the mind may not mine or wander:
        // that ground belongs to the player. What it MAY do is walk out of the
        // ring, and — at night — sell. This is the guard the prompt could never
        // keep: "do not mine near your home" is advice, this is enforcement.
        if (me != null && !isNight(me)) {
            Location h = homeLocation();
            if (h != null && me.getWorld().equals(h.getWorld())
                    && horizontalDistance(me.getLocation(), h) < HOME_SAFETY_RADIUS) {

                String low = body.toLowerCase().trim();
                boolean selling = low.startsWith("sellall") || low.startsWith("sell ");
                boolean walkingOut = low.startsWith("goto") && isGoingOutward(body, h);

                if (!selling && !walkingOut) {
                    lastRefusal = "You are inside your own base — this ground is the owner's. "
                            + "Do not mine here and do not wander here. "
                            + "Walk OUT first with a @goto at least "
                            + (int) HOME_SAFETY_RADIUS + " blocks away, then work.";
                    plugin.getLogger().info(name + ": refused [" + body
                            + "] — inside the home ring of " + (int) HOME_SAFETY_RADIUS + " blocks.");
                    return false;
                }
            }
        }

        // ── THE TOOL LADDER ────────────────────────────────────────────────
        // The order of Minecraft progression, enforced. The model may pick
        // WHERE to dig and WHAT to dig from the step it has reached, but it
        // cannot skip a step: no stone without a pickaxe, no iron without a
        // stone pickaxe, no diamond without iron.
        if (me != null) {
            String phase = checkLadder(me, body);
            if ("refused".equals(phase)) return false;
        }

        // ── DAY: everything is allowed ──────────────────────────────────────
        // No leash by distance, no leash by state. !rtp, @mine, @goto,
        // !sellall — the whole toolset, anywhere, until the sun goes down.
        plugin.getLogger().info(name + ": issuing [" + cmd + "]");
        long now = System.currentTimeMillis();
        Long last = commandHistory.get(body);
        if (last != null && now - last < 15_000L) return false;   // no repeat spam
        commandHistory.put(body, now);

        sendToClient(cmd);
        return true;
    }

    public void sayOut(String text) {
        if (text == null || text.isBlank()) return;
        String prefix = cfg.sayPrefix();
        Bukkit.broadcastMessage((prefix == null ? "" : prefix) + text);
    }

    /**
     * Unused. Kept only so nothing else in the project breaks: it compares the
     * PC clock ({@link LocalTime#now()}) with config.yml — not the game clock —
     * which is exactly why the day/night logic moved to {@link #isNight}.
     */
    @SuppressWarnings("unused")
    private boolean isSleepingHour() {
        return cfg.withinSleepHours(LocalTime.now().getHour());
    }

    public Player player() {
        Player p = Bukkit.getPlayerExact(name);
        return (p != null && p.isOnline()) ? p : null;
    }

    public boolean isOnline() {
        return player() != null;
    }

    public boolean isThinking() {
        return thinking;
    }

    private static String fmt(Location l) {
        return l.getBlockX() + " " + l.getBlockY() + " " + l.getBlockZ();
    }

    private static String clean(String s) {
        return s.replaceAll("\u00a7[0-9a-fk-orx]", "").replace("\n", " ").trim();
    }

    private static String stripFences(String s) {
        String t = s.trim();
        if (t.startsWith("```")) {
            int nl = t.indexOf('\n');
            if (nl > 0) t = t.substring(nl + 1);
            if (t.endsWith("```")) t = t.substring(0, t.length() - 3);
        }
        int open = t.indexOf('{');
        int close = t.lastIndexOf('}');
        if (open >= 0 && close > open) t = t.substring(open, close + 1);
        return t.trim();
    }
}
