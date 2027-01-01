package gr.parea.mind.core;

import org.bukkit.entity.Player;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.PlayerInventory;

import java.util.Locale;

/**
 * Dressing the mind — server side, with no client involved.
 *
 * <p>This used to be the client's job. The mind sent {@code @wear armor} and
 * PareaClient shift-clicked the pieces onto the body. It never worked: the
 * client reported "Wore [armor]: Iron Helmet, ..." every cycle while the
 * server's armour slots stayed empty, and the ladder re-sent the command for
 * ever. Three shapes of that click were tried — a faked sneak plus PICKUP, a
 * QUICK_MOVE with the left button, a QUICK_MOVE with the right — and none of
 * them moved a single piece on the server.
 *
 * <p>So the work moved here, where it is one method and no packets. The server
 * owns the player's inventory; it can place a helmet on a head directly.
 *
 * <p>It always dresses the mind in the BEST it carries, and never strips a
 * better piece for a worse one.
 */
public final class Gear {

    private Gear() { }

    /** Armour slots, in PlayerInventory's own order. */
    private static final int BOOTS_SLOT = 36;
    private static final int LEGGINGS_SLOT = 37;
    private static final int CHESTPLATE_SLOT = 38;
    private static final int HELMET_SLOT = 39;

    /** Materials, best first. */
    private static final String[] TIERS = {
            "NETHERITE", "DIAMOND", "IRON", "CHAINMAIL", "GOLDEN", "LEATHER"
    };

    /**
     * Wear the best armour the mind is carrying.
     *
     * <p>For each of the four body slots it finds the best piece in the whole
     * inventory (hotbar included), and swaps it in whenever that piece beats
     * what is already on the body. The replaced piece goes back to the pocket,
     * so nothing is ever destroyed — and a mind already dressed in diamond is
     * never asked to put on iron.
     *
     * @return true when anything changed, so the caller can say so in the log
     */
    public static boolean wearBest(Player p) {
        if (p == null) return false;
        PlayerInventory inv = p.getInventory();
        boolean changed = false;

        changed |= wearOne(inv, HELMET_SLOT, "HELMET");
        changed |= wearOne(inv, CHESTPLATE_SLOT, "CHESTPLATE");
        changed |= wearOne(inv, LEGGINGS_SLOT, "LEGGINGS");
        changed |= wearOne(inv, BOOTS_SLOT, "BOOTS");

        return changed;
    }

    /**
     * One body slot: pick the best matching piece, and put it on if it beats
     * what is worn. The old piece returns to the inventory.
     */
    private static boolean wearOne(PlayerInventory inv, int bodySlot, String kind) {
        ItemStack worn = inv.getItem(bodySlot);
        int wornRank = worn == null || worn.getType().isAir() ? -1 : rankOf(worn, kind);

        int bestRank = wornRank;
        int bestSlot = -1;

        // 0-35: the nine hotbar slots and the 27-slot storage. 36-40 are the
        // armour slots themselves and the offhand, which are not pockets.
        for (int i = 0; i <= 35; i++) {
            ItemStack stack = inv.getItem(i);
            if (stack == null || stack.getType().isAir()) continue;
            String name = stack.getType().name();
            if (!name.endsWith("_" + kind)) continue;

            int rank = rankOf(stack, kind);
            if (rank > bestRank) {
                bestRank = rank;
                bestSlot = i;
            }
        }

        if (bestSlot < 0) return false;                 // nothing better to wear

        ItemStack better = inv.getItem(bestSlot);
        // Take it out of the pocket and hand the old piece back to the same
        // slot, so a swap never grows or shrinks what the mind owns.
        inv.setItem(bestSlot, worn == null || worn.getType().isAir() ? null : worn);
        inv.setItem(bodySlot, better);
        return true;
    }

    /** Where a piece sits in the material ladder. -1 when it is not armour. */
    private static int rankOf(ItemStack stack, String kind) {
        String name = stack.getType().name().toUpperCase(Locale.ROOT);
        if (!name.endsWith("_" + kind)) return -1;
        for (int i = 0; i < TIERS.length; i++) {
            if (name.startsWith(TIERS[i])) return TIERS.length - i;
        }
        return 0;                                       // armour of an unknown tier
    }
}
