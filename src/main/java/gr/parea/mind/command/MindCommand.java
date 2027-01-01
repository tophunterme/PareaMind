package gr.parea.mind.command;

import gr.parea.mind.MindConfig;
import gr.parea.mind.PareaMind;
import gr.parea.mind.core.Mind;
import gr.parea.mind.core.MindRegistry;
import gr.parea.mind.memory.PersistentMemory;

import org.bukkit.ChatColor;
import org.bukkit.command.Command;
import org.bukkit.command.CommandExecutor;
import org.bukkit.command.CommandSender;
import org.bukkit.command.TabCompleter;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/** /pm — the admin surface. */
public final class MindCommand implements CommandExecutor, TabCompleter {

    private final PareaMind plugin;
    private final MindConfig cfg;
    private final MindRegistry registry;
    private final PersistentMemory memory;

    public MindCommand(PareaMind plugin, MindConfig cfg, MindRegistry registry, PersistentMemory memory) {
        this.plugin = plugin;
        this.cfg = cfg;
        this.registry = registry;
        this.memory = memory;
    }

    @Override
    public boolean onCommand(CommandSender s, Command c, String label, String[] args) {
        if (args.length == 0) {
            help(s, label);
            return true;
        }

        switch (args[0].toLowerCase(Locale.ROOT)) {

            case "status" -> {
                s.sendMessage(head() + "PareaMind");
                s.sendMessage(ChatColor.GRAY + " Model: " + ChatColor.WHITE + cfg.model()
                        + ChatColor.GRAY + " @ " + cfg.baseUrl());
                s.sendMessage(ChatColor.GRAY + " API key: "
                        + (cfg.apiKeyIsPlaceholder() ? ChatColor.RED + "NOT SET" : ChatColor.GREEN + "set"));
                s.sendMessage(ChatColor.GRAY + " Cycle: " + ChatColor.WHITE + cfg.cycleSeconds()
                        + "s" + ChatColor.GRAY + " | prefix: " + ChatColor.WHITE + cfg.commandPrefix());
                for (Mind m : registry.minds()) {
                    s.sendMessage(ChatColor.GRAY + " • " + ChatColor.WHITE + m.name()
                            + (m.isOnline() ? ChatColor.GREEN + " online" : ChatColor.RED + " offline")
                            + ChatColor.GRAY + " | goal: " + ChatColor.WHITE + m.goal()
                            + ChatColor.GRAY + " | memories: " + ChatColor.WHITE + memory.size(m.name()));
                }
                return true;
            }

            case "reload" -> {
                if (!s.hasPermission("pm.admin")) { s.sendMessage(bad() + "No permission."); return true; }
                plugin.reloadEverything();
                s.sendMessage(good() + "Reloaded config.yml and minds.");
                return true;
            }

            case "goal" -> {
                if (args.length < 3) {
                    s.sendMessage(bad() + "Usage: /" + label + " goal <mind> <text>");
                    return true;
                }
                Mind m = registry.byName(args[1]);
                if (m == null) { s.sendMessage(bad() + "No such mind: " + args[1]); return true; }
                String goal = String.join(" ", java.util.Arrays.copyOfRange(args, 2, args.length));
                m.setGoal(goal);
                s.sendMessage(good() + m.name() + " now works on: " + ChatColor.WHITE + goal);
                return true;
            }

            case "tell" -> {
                if (args.length < 3) {
                    s.sendMessage(bad() + "Usage: /" + label + " tell <mind> <message>");
                    return true;
                }
                Mind m = registry.byName(args[1]);
                if (m == null) { s.sendMessage(bad() + "No such mind: " + args[1]); return true; }
                String msg = String.join(" ", java.util.Arrays.copyOfRange(args, 2, args.length));
                m.hear(s.getName(), msg);
                s.sendMessage(good() + "Passed to " + m.name() + ". It will act on its next cycle.");
                return true;
            }

            case "cmd" -> {
                if (!s.hasPermission("pm.admin")) { s.sendMessage(bad() + "No permission."); return true; }
                if (args.length < 3) {
                    s.sendMessage(bad() + "Usage: /" + label + " cmd <mind> <@command>");
                    return true;
                }
                Mind m = registry.byName(args[1]);
                if (m == null) { s.sendMessage(bad() + "No such mind: " + args[1]); return true; }
                String cmd = String.join(" ", java.util.Arrays.copyOfRange(args, 2, args.length));
                boolean ok = m.issueCommand(cmd);
                s.sendMessage(ok ? good() + "Sent: " + cmd
                                 : bad() + "Refused (blocked or repeated too soon).");
                return true;
            }

            case "memory" -> {
                if (args.length < 3) {
                    s.sendMessage(bad() + "Usage: /" + label + " memory <mind> <category>");
                    return true;
                }
                Mind m = registry.byName(args[1]);
                if (m == null) { s.sendMessage(bad() + "No such mind: " + args[1]); return true; }
                List<String> lines = memory.lines(m.name(), args[2]);
                s.sendMessage(head() + m.name() + " — " + args[2] + " (" + lines.size() + ")");
                if (lines.isEmpty()) {
                    s.sendMessage(ChatColor.GRAY + " (nothing yet)");
                } else {
                    for (String l : lines) s.sendMessage(ChatColor.GRAY + " • " + ChatColor.WHITE + l);
                }
                return true;
            }

            case "forget" -> {
                if (!s.hasPermission("pm.admin")) { s.sendMessage(bad() + "No permission."); return true; }
                if (args.length < 2) {
                    s.sendMessage(bad() + "Usage: /" + label + " forget <mind> — clears that mind's memory files.");
                    return true;
                }
                Mind m = registry.byName(args[1]);
                if (m == null) { s.sendMessage(bad() + "No such mind: " + args[1]); return true; }
                memory.clear(m.name());
                s.sendMessage(good() + "Cleared memory for " + m.name() + ".");
                return true;
            }

            default -> {
                help(s, label);
                return true;
            }
        }
    }

    private void help(CommandSender s, String label) {
        s.sendMessage(head() + "PareaMind");
        s.sendMessage(ChatColor.GRAY + "/" + label + " status " + ChatColor.DARK_GRAY + "— minds, goals, memory size");
        s.sendMessage(ChatColor.GRAY + "/" + label + " goal <mind> <text> " + ChatColor.DARK_GRAY + "— set what a mind works on");
        s.sendMessage(ChatColor.GRAY + "/" + label + " tell <mind> <text> " + ChatColor.DARK_GRAY + "— whisper to a mind");
        s.sendMessage(ChatColor.GRAY + "/" + label + " cmd <mind> <@cmd> " + ChatColor.DARK_GRAY + "— force one command");
        s.sendMessage(ChatColor.GRAY + "/" + label + " memory <mind> <cat> " + ChatColor.DARK_GRAY + "— read its memory");
        s.sendMessage(ChatColor.GRAY + "/" + label + " forget <mind> " + ChatColor.DARK_GRAY + "— wipe its memory");
        s.sendMessage(ChatColor.GRAY + "/" + label + " reload");
    }

    private static String head() { return ChatColor.AQUA + "" + ChatColor.BOLD + "[PareaMind] " + ChatColor.RESET; }
    private static String good() { return ChatColor.GREEN + "✔ " + ChatColor.RESET; }
    private static String bad() { return ChatColor.RED + "✘ " + ChatColor.RESET; }

    @Override
    public List<String> onTabComplete(CommandSender s, Command c, String alias, String[] args) {
        List<String> out = new ArrayList<>();
        if (args.length == 1) {
            for (String o : List.of("status", "goal", "tell", "cmd", "memory", "forget", "reload")) {
                if (o.startsWith(args[0].toLowerCase(Locale.ROOT))) out.add(o);
            }
            return out;
        }
        if (args.length == 2) {
            for (Mind m : registry.minds()) {
                if (m.name().toLowerCase(Locale.ROOT).startsWith(args[1].toLowerCase(Locale.ROOT))) out.add(m.name());
            }
            return out;
        }
        if (args.length == 3 && args[0].equalsIgnoreCase("memory")) {
            for (String cat : List.of("facts", "goals", "places", "mistakes", "lessons", "trades", "log")) {
                if (cat.startsWith(args[2].toLowerCase(Locale.ROOT))) out.add(cat);
            }
        }
        return out;
    }
}
