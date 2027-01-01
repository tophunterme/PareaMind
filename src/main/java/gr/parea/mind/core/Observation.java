package gr.parea.mind.core;

import org.bukkit.Bukkit;
import org.bukkit.Location;
import org.bukkit.entity.Player;

import java.util.ArrayList;
import java.util.List;

/**
 * Turns the mind's situation into the words the model reads.
 *
 * <p>This was {@code observeText}, a hundred and eighty-one lines inside
 * {@code Mind}. It decided nothing — it read the world and wrote sentences —
 * but it sat among the cycle, the ladder and the night rules, so a change to
 * what the model is told meant finding a line inside two thousand eight
 * hundred.
 *
 * <p>Now it is its own file. The facts arrive in a {@link Facts}; the player
 * arrives inside it, held as a reference because the world is read live — the
 * mobs nearby, the blocks around the mind, what is in its hand are all read at
 * the moment this runs, not copied earlier.
 *
 * <p>Two things deliberately do NOT happen here:
 * <ul>
 *   <li>Nothing is written to the server log. A class that writes prose for a
 *       model has no business writing to a log as well; the caller does that,
 *       where the line belongs.</li>
 *   <li>The chat list is read, never cleared. Emptying it is the mind's
 *       business, on its own list and under its own lock — see
 *       {@link Facts#chatLines}.</li>
 * </ul>
 */
public final class Observation {

    private Observation() { }

    /** How far away counts as "working away from home". */
    private static final int STRANDED_DISTANCE = 500;

    /**
     * Render the whole observation.
     *
     * @param f everything the mind knows about itself right now
     * @return the text that goes into the prompt
     */
    public static String render(Facts f) {
        Player p = f.player;
        StringBuilder sb = new StringBuilder();

        sb.append("You are ").append(f.name).append(", a real player on the server.\n");
        sb.append("Goal you are working on: ").append(f.goal).append("\n");
        sb.append("Position: ").append(fmt(p.getLocation()))
          .append(" in ").append(p.getWorld().getName()).append("\n");

        // ── home and the time of day: the two things it could never see ──────
        Location home = f.home;
        if (home != null) {
            int d = (int) horizontalDistance(p.getLocation(), home);

            // The distance is only worth saying when it MATTERS: away from home.
            // Standing at home it was printed every single cycle, and all the
            // model did with it was answer "going home" — it filled the prompt
            // with the word HOME and the rules that talk about it.
            if (d > 8) {
                sb.append("YOUR HOME: ").append(fmt(home)).append(" — ").append(d).append("m away\n");
            } else {
                sb.append("YOUR HOME: you are standing in your own base.\n")
                  .append("   There is no journey to make. The work is around you.\n");
            }

            // State, not a number: a small model does no arithmetic on "5625m".
            // During the day a far-away mind is NOT stranded: an rtp trip is
            // allowed to work wherever it landed. Only the dark sends it home.
            if (f.night && f.homeDoneForTheNight && d <= 8) {
                sb.append("NIGHT, AND YOU ARE HOME. You are done for today.\n")
                  .append("   Do not send !home again — you are already here.\n")
                  .append("   Send \"@stop\" if you are still walking, or no command at all.\n")
                  .append("   Say ONE short line if you like, then wait for the sun.\n");
            } else if (f.night) {
                sb.append("!! IT IS NIGHT AND YOU ARE ").append(d)
                  .append(" BLOCKS FROM HOME.\n")
                  .append("   Your home is ").append(fmt(home))
                  .append(" — that is the ONLY home you have. Not 0 64 0, not the spawn.\n")
                  .append("   Nothing works after dark except going home.\n")
                  .append("   Send \"!home\" — alone, nothing else — until you are there.\n");
            } else if (d > STRANDED_DISTANCE) {
                sb.append("You are working ").append(d)
                  .append(" blocks from home. That is fine while the sun is up — gather here,\n")
                  .append("   and send \"!home\" the moment the light starts to go.\n");
            } else if (d <= 8) {
                sb.append("You are AT HOME. You do not need !home — you are already here.\n");
            }
        } else {
            sb.append("YOUR HOME: not set. Use !sethome where you are to set one.\n");
        }

        long t = f.gameTime;
        boolean night = f.night;
        sb.append("Game time: ").append(t)
          .append(night ? " — it is NIGHT, hostile mobs are out."
                        : " — it is DAY, safe to travel.").append("\n");

        if (t >= 11000 && t < 13000) {
            sb.append("THE SUN IS GOING DOWN. Make for home now — while you can\n")
              .append("   still choose to. After dark only !home works.\n");
        }

        if (f.tripCyclesLeft > 0 && f.tripAnchor != null && f.day) {
            sb.append("TRIP IN PROGRESS: you teleported away to explore. ")
              .append("You may work here for as long as it is day. ")
              .append("Landing spot: ").append(fmt(f.tripAnchor)).append("\n");
        }

        sb.append("Health: ").append((int) p.getHealth())
          .append("/20, food: ").append(p.getFoodLevel()).append("\n");
        sb.append("Game mode: ").append(p.getGameMode()).append("\n");
        sb.append("Holding: ").append(p.getInventory().getItemInMainHand().getType().name()).append("\n");

        // ── the pockets ─────────────────────────────────────────────────────
        List<String> items = new ArrayList<>();
        boolean hasPick = false;
        boolean hasSword = false;
        int food = 0;
        for (var stack : p.getInventory().getStorageContents()) {
            if (stack == null || stack.getType().isAir()) continue;
            items.add(stack.getAmount() + "x " + stack.getType().name());

            String n = stack.getType().name();
            if (n.endsWith("_PICKAXE")) hasPick = true;
            if (n.endsWith("_SWORD")) hasSword = true;
            if (n.equals("BREAD") || n.endsWith("_COOKED") || n.contains("COOKED_")
                    || n.equals("APPLE") || n.equals("CARROT")
                    || n.equals("BAKED_POTATO") || n.equals("GOLDEN_CARROT")) {
                food += stack.getAmount();
            }
        }
        sb.append("Inventory: ").append(items.isEmpty() ? "empty" : String.join(", ", items)).append("\n");
        sb.append("Tools check: pickaxe=").append(hasPick ? "yes" : "NO")
          .append(", sword=").append(hasSword ? "yes" : "NO")
          .append(", food items=").append(food).append("\n");

        // ── what is around it, so it stops inventing coordinates ────────────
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
        sb.append("Players nearby: ")
          .append(others.isEmpty() ? "none" : String.join(", ", others)).append("\n");

        // ── what is actually dangerous, with names ──────────────────────────
        List<String> mobs = new ArrayList<>();
        for (var e : p.getNearbyEntities(16, 8, 16)) {
            if (e instanceof org.bukkit.entity.Monster) {
                mobs.add(e.getType().name() + " (" + (int) e.getLocation().distance(p.getLocation()) + "m)");
            }
        }
        if (!mobs.isEmpty()) {
            sb.append("DANGER — hostile mobs near you: ").append(String.join(", ", mobs)).append("\n");
        }
        if (f.inWater) {
            sb.append("You are IN WATER. Mobs in water (drowned, guardians) can slow you down.\n");
        }

        // ── chat, read but never emptied here ───────────────────────────────
        if (f.chatLines != null && !f.chatLines.isEmpty()) {
            sb.append("Recent chat:\n");
            for (String line : f.chatLines) sb.append("  ").append(line).append("\n");
        }

        sb.append("\nYour memory (build on it, never start over):\n");
        sb.append(f.memoryDigest);

        // The ladders that already worked. Kept out of the memory digest on
        // purpose: this is not a fact to recall, it is a procedure to run, and
        // it must not be pushed out of the prompt by a long night of log lines.
        if (f.skillsDigest != null && !f.skillsDigest.isEmpty()) {
            sb.append("\nSKILLS YOU ALREADY KNOW — run these instead of working them out:\n");
            sb.append(f.skillsDigest);
        }

        if (f.lastRefusal != null) {
            sb.append("\n!! YOUR LAST COMMAND WAS REFUSED !!\n");
            sb.append("  ").append(f.lastRefusal).append("\n");
        }

        return sb.toString();
    }

    /** "x y z" — the form every command and every line of the prompt uses. */
    public static String fmt(Location l) {
        return l.getBlockX() + " " + l.getBlockY() + " " + l.getBlockZ();
    }

    /** Flat distance, ignoring height: stairs must not read as a journey. */
    public static double horizontalDistance(Location a, Location b) {
        double dx = a.getX() - b.getX();
        double dz = a.getZ() - b.getZ();
        return Math.sqrt(dx * dx + dz * dz);
    }
}
