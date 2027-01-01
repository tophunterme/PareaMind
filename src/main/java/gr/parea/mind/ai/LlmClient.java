package gr.parea.mind.ai;

import com.google.gson.Gson;
import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;

import gr.parea.mind.MindConfig;

import org.bukkit.Bukkit;
import org.bukkit.plugin.Plugin;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.function.Consumer;
import java.util.logging.Level;
import java.util.logging.Logger;

/** Minimal OpenAI-compatible chat client. Never throws; returns null on failure. */
public final class LlmClient {

    private final Plugin plugin;
    private final MindConfig cfg;
    private final Logger log;
    private final Gson gson = new Gson();

    private final HttpClient http;
    private final ExecutorService pool;

    public LlmClient(Plugin plugin, MindConfig cfg) {
        this.plugin = plugin;
        this.cfg = cfg;
        this.log = plugin.getLogger();

        this.http = HttpClient.newBuilder()
                .connectTimeout(Duration.ofSeconds(10))
                .executor(Executors.newFixedThreadPool(2))
                .build();

        this.pool = Executors.newFixedThreadPool(2, r -> {
            Thread t = new Thread(r, "PareaMind-LLM");
            t.setDaemon(true);
            return t;
        });
    }

    public record Msg(String role, String content) {
        public static Msg system(String c) { return new Msg("system", c); }
        public static Msg user(String c) { return new Msg("user", c); }
        public static Msg assistant(String c) { return new Msg("assistant", c); }
    }

    public String complete(List<Msg> messages) {
        if (cfg.apiKeyIsPlaceholder()) return null;

        try {
            JsonObject body = new JsonObject();
            body.addProperty("model", cfg.model());
            body.addProperty("temperature", cfg.temperature());
            body.addProperty("max_tokens", cfg.maxTokens());
            body.addProperty("stream", false);

            JsonArray arr = new JsonArray();
            for (Msg m : messages) {
                JsonObject o = new JsonObject();
                o.addProperty("role", m.role());
                o.addProperty("content", m.content());
                arr.add(o);
            }
            body.add("messages", arr);

            String url = cfg.baseUrl().replaceAll("/+$", "") + "/chat/completions";

            HttpRequest req = HttpRequest.newBuilder()
                    .uri(URI.create(url))
                    .timeout(Duration.ofSeconds(cfg.timeoutSeconds()))
                    .header("Content-Type", "application/json")
                    .header("Authorization", "Bearer " + cfg.apiKey())
                    .POST(HttpRequest.BodyPublishers.ofString(gson.toJson(body), StandardCharsets.UTF_8))
                    .build();

            HttpResponse<String> res = http.send(req, HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));

            if (res.statusCode() / 100 != 2) {
                log.warning("LLM HTTP " + res.statusCode() + ": " + truncate(res.body(), 300));
                return null;
            }

            JsonObject json = JsonParser.parseString(res.body()).getAsJsonObject();
            JsonArray choices = json.getAsJsonArray("choices");
            if (choices == null || choices.isEmpty()) return null;

            JsonObject msg = choices.get(0).getAsJsonObject().getAsJsonObject("message");
            if (msg == null || !msg.has("content")) return null;

            String content = msg.get("content").getAsString();
            return content == null ? null : content.trim();

        } catch (Exception e) {
            log.log(Level.WARNING, "LLM call failed: " + e.getClass().getSimpleName() + " — " + e.getMessage());
            return null;
        }
    }

    /** Run the call off-thread, hand the answer back on the main thread. */
    public void completeAsync(List<Msg> messages, Consumer<String> onMainThread) {
        pool.submit(() -> {
            String out = complete(messages);
            Bukkit.getScheduler().runTask(plugin, () -> onMainThread.accept(out));
        });
    }

    public void shutdown() {
        pool.shutdownNow();
    }

    private static String truncate(String s, int n) {
        if (s == null) return "";
        return s.length() <= n ? s : s.substring(0, n) + "…";
    }
}
