package gr.parea.mind.core;

import org.bukkit.Location;
import org.bukkit.entity.Player;

import java.util.List;

/**
 * Everything the observation needs, gathered from the mind before it is turned
 * into prose.
 *
 * <p>The alternative was a method with fourteen parameters, which is a way of
 * saying "these belong together" without saying it. So they belong together
 * here instead: one small carrier of facts, filled by {@code Mind} and read by
 * {@link Observation}.
 *
 * <p>Nothing in this class decides anything. It is a form, not a mind.
 */
public final class Facts {

    /** The mind's name — "AI_pinellopi". */
    public String name = "";

    /** The goal the code is working towards, never a phrase the model chose. */
    public String goal = "";

    /** The home, or null when none is set. */
    public Location home;

    /** Game time wrapped into one day: {@code world.getTime() % 24000}. */
    public long gameTime;

    /** True in the dark, when only !home works. */
    public boolean night;

    /** True while the sun is up. */
    public boolean day;

    /** Set once a night until dawn: the mind has been sent home already. */
    public boolean homeDoneForTheNight;

    /** How many cycles are left on an !rtp trip. */
    public int tripCyclesLeft;

    /** Where the last !rtp put the mind, or null. */
    public Location tripAnchor;

    /** The memory digest, already rendered by PersistentMemory. */
    public String memoryDigest = "";

    /** The skill library digest, already rendered by SkillLibrary. */
    public String skillsDigest = "";

    /** Why the last command was refused, shown once. Null when nothing was. */
    public String lastRefusal;

    /**
     * Chat lines waiting to be shown to the model.
     *
     * <p>The observation CONSUMES these: they are read and then cleared, so the
     * same remark is never repeated to the model twice. That is why the list
     * arrives here rather than a pre-joined string — the emptying has to happen
     * on the mind's own list, under its own lock, and a carrier of facts is the
     * only honest way to hand that over without pretending it is read-only.
     */
    public List<String> chatLines;

    /**
     * The player, held as a reference rather than copied.
     *
     * <p>It is tempting to flatten everything into this class, but the
     * observation reads the world LIVE — nearby entities, the blocks around
     * the mind, what is in its hand — and a copy taken a moment earlier would
     * report a world that has already moved on. So the player is here as
     * itself, and every value that has to be a snapshot (home, the goal, the
     * digests, the time) is a field beside it.
     */
    public Player player;

    /** True while the mind is standing in water. */
    public boolean inWater;

    /** Distance from home beyond which the mind counts as "working away". */
    public int strandedDistance = 500;

    /** Convenience: fill the parts that come straight off the player. */
    public Facts from(Player p, long gameTime) {
        this.player = p;
        this.gameTime = gameTime;
        this.night = gameTime >= 13000 && gameTime <= 23000;
        this.day = !night;
        this.inWater = p.isInWater();
        return this;
    }
}
