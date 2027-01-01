package gr.parea.mind.chat;

import gr.parea.mind.MindConfig;
import gr.parea.mind.PareaMind;
import gr.parea.mind.ai.LlmClient;
import gr.parea.mind.ai.LlmClient.Msg;
import gr.parea.mind.core.Mind;
import gr.parea.mind.core.MindRegistry;
import gr.parea.mind.memory.PersistentMemory;

import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.player.AsyncPlayerChatEvent;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Reads server chat.
 *
 * <p>Three jobs now:
 * <ul>
 *   <li>feed every line into every online mind's inbox, so the next decision
 *       sees what happened — including the results of what it last tried;</li>
 *   <li>catch the shop's answer to a /sellall and tell the mind that asked,
 *       so an item the shop will not buy is never offered twice;</li>
 *   <li>answer a player who addresses a mind by name.</li>
 * </ul>
 */
public final class ChatListener implements Listener {

    private final PareaMind plugin;
    private final MindConfig cfg;
    private final MindRegistry registry;
    private final LlmClient llm;
    private final PersistentMemory memory;

    private final Map<String, Long> lastReply = new ConcurrentHashMap<>();

    public ChatListener(PareaMind plugin, MindConfig cfg, MindRegistry registry,
                        LlmClient llm, PersistentMemory memory) {
        this.plugin = plugin;
        this.cfg = cfg;
        this.registry = registry;
        this.llm = llm;
        this.memory = memory;
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onChat(AsyncPlayerChatEvent e) {
        Player speaker = e.getPlayer();
        String message = e.getMessage();
        if (message == null || message.isBlank()) return;

        String who = speaker.getName();
        boolean isCommandLine = message.trim().startsWith(cfg.commandPrefix());

        // ── THE SHOP ANSWERED ────────────────────────────────────────────
        // A /sellall line is not human talk: it is the reply to what a mind
        // just offered. The shop's line carries no name, so addressedIn never
        // catches it — it is matched through the pendingSale a mind holds.
        boolean shopSaidNo = message.contains("No items found which can be sold");
        boolean shopSold = message.contains("successfully sold");
        if (shopSaidNo || shopSold) {
            boolean sold = shopSold;
            for (Mind mind : registry.minds()) {
                if (mind.hasPendingSale()) {
                    mind.noteSaleResult(sold);
                }
            }
        }

        // Every line goes into every online mind's inbox: they learn from the
        // whole conversation, not only from what was said to them.
        for (Mind mind : registry.minds()) {
            if (!mind.isOnline()) continue;
            if (who.equals(mind.name())) {
                // The mind's own line — it is either its command or its speech.
                if (isCommandLine) {
                    memory.remember(mind.name(), PersistentMemory.LOG, "issued " + message.trim());
                } else {
                    memory.remember(mind.name(), PersistentMemory.LOG, "said: " + message.trim());
                }
            }
            mind.hear(who, message);
        }

        if (!cfg.respondToPlayers()) return;
        if (isCommandLine) return;   // never reply to a command line

        Mind target = registry.addressedIn(message);
        if (target == null || !target.isOnline()) return;
        if (who.equals(target.name())) return;

        long now = System.currentTimeMillis();
        Long last = lastReply.get(target.name());
        if (last != null && now - last < cfg.cooldownSeconds() * 1000L) return;
        lastReply.put(target.name(), now);

        memory.remember(target.name(), PersistentMemory.LOG, who + " said: " + message);

        List<Msg> prompt = new ArrayList<>();
        prompt.add(Msg.system(cfg.personalityFor(target.name())
                + "\nSomeone spoke to you in Minecraft chat. Answer them."
                + " Keep doing what you were doing — a chat turn is not a new goal."
                + " Reply with JSON only:\n"
                + "{\"say\":\"one short sentence\",\"commands\":[],\"remember\":[]}\n"
                + "Command prefix is \"" + cfg.commandPrefix() + "\". At most 1 command."));

        prompt.add(Msg.user("Memory:\n" + memory.digest(target.name())
                + "\n" + who + " says: " + message
                + "\nYou are currently working on: " + target.goal()));

        // The person who spoke owns the next cycle. Set after the prompt is
        // built, so the signal lands before the request goes out and the mind
        // finishes the sentence it was in the middle of.
        target.claimCycleForChat();
        llm.completeAsync(prompt, reply -> {
            if (reply == null) return;
            try {
                target.actFromChat(reply);
            } catch (Throwable t) {
                plugin.getLogger().warning("Chat reply failed for " + target.name() + ": " + t.getMessage());
            }
        });
    }
}
