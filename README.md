PareaMind
Autonomous AI minds for real Minecraft clients — Java plugin + Fabric client mod.
Each mind is a real player on the server, not a simulated entity. It decides
what to do, issues chat commands, and a Baritone-driven client executes them.
How it works
```
PareaMind (server plugin) ──[chat: @command]──▶ Client (Fabric mod + Baritone) ──▶ Game
         ▲                                                    │
         └────────────── observation (chat, position) ─────────┘
```
The plugin runs the decision loop. The client is the body. Nothing is faked —
the mind really walks, mines, eats and fights.
Features
Decision cycle — every `cycle-seconds` the mind observes its situation and
picks one action. One LLM call per cycle, per mind.
Self-critique — a Critic pass judges the decision the mind just made, and
the result feeds back into the next cycle.
Persistent memory — each mind keeps its own `memory/<name>.yml`, with
automatic collapsing of exact duplicates.
Skill library — what the mind learns is stored and reused, not re-derived.
Real body — mining, crafting tools and gear, wearing what it makes, and
selecting the right tool for the job.
Survival — hunting, eating, and keeping its inventory.
Autonomy — `autonomous-when-alone: true`: no player needs to be online.
Safety limits — command blocklist and a wander leash, enforced by the
plugin regardless of what the model asks for.
Requirements
	
Server	Purpur 1.21.11 (Paper-compatible)
Client	Minecraft 1.21.11, Fabric, Prism Launcher, Baritone
Java	21+
LLM	Any OpenAI-compatible endpoint (Ollama, Groq, …)
Installation
Server — build with Maven and drop the plugin JAR into `plugins/`:
```
   mvn clean package
   ```
Client — install Fabric 1.21.11, the PareaMind mod and Baritone in Prism,
then join the server under the exact username configured for that mind.
Config — copy `config.example.yml` to `plugins/PareaMind/config.yml` and
set your LLM endpoint.
Configuration
Minimal setup (local, no API key needed):
```yaml
llm:
  base-url: "http://127.0.0.1:11434/v1"
  api-key: "ollama"
  model: "qwen2.5:7b"
```
Or a hosted endpoint:
```yaml
llm:
  base-url: "https://api.groq.com/openai/v1"
  api-key: "<your-key>"
  model: "qwen2.5:7b"
```
Never commit a real API key. Keep it in `config.yml` (git-ignored) and commit
only `config.example.yml`.
Each mind is declared under `minds:`, with its own personality. The name must
match the in-game username exactly.
Commands the mind may issue
Only these, and nothing else:
Command	Effect
`@goto <x> <y> <z>`	Walk to a position
`@mine <block>`	Mine a block type nearby
`@follow player <name>`	Follow a player
`@stop`	Stop moving
`@attack`	Attack a hostile mob nearby
`@eat`	Eat food from the inventory
Safety
A mind can never issue `op`, `ban`, `kick`, `whitelist`, `luckperms`,
`gamerule`, `reload`, `restart`, or similar — the list is enforced in code.
Movement is leashed to `max-wander-distance`.
Status
Live and in development. Working today: chat with players, autonomous
gathering, crafting tools and gear, tool selection per task, hunting, eating.
License
MIT
