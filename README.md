# PareaMind

Autonomous AI minds for real Minecraft clients — Java plugin + Fabric client mod.

Each mind is a **real player** on the server, not a simulated entity. It decides
what to do, issues chat commands, and a Baritone-driven client executes them.

> **Requires [PareaClient](https://github.com/tophunterme/Pareaclient)** — the
> Fabric client mod. Install both, or neither works.

## How it works

```
PareaMind (server plugin) ──[chat: <command>]──▶ PareaClient (Fabric mod) ──▶ Baritone ──▶ Game
         ▲                                                                                  │
         └────────────────── observation (chat, position, inventory) ───────────────────────┘
```

The plugin runs the decision loop. The client is the body. Nothing is faked —
the mind really walks, mines, eats and fights.

## Features

- **Decision cycle** — the mind observes its situation and picks one action.
  One LLM call per cycle, per mind.
- **Self-critique** — a Critic pass judges the decision the mind just made, and
  the result feeds back into the next cycle.
- **Persistent memory** — each mind keeps its own `memory/<name>.yml`, with
  automatic collapsing of exact duplicates.
- **Skill library** — what the mind learns is stored and reused, not re-derived.
- **Real body** — mining, crafting tools and gear, wearing what it makes, and
  **selecting the right tool for the job**.
- **Survival** — hunting, eating, sleeping, and keeping its inventory.
- **Autonomy** — `autonomous-when-alone: true`: no player needs to be online.
- **Safety limits** — command blocklist and a wander leash, enforced by the
  plugin regardless of what the model asks for.

## Requirements

| | |
|---|---|
| Server | Paper-based 1.21.11 (Paper API 1.21.8) |
| Client | Minecraft 1.21.8, Fabric, Prism Launcher, Baritone |
| Java | 21+ |
| LLM | Any OpenAI-compatible endpoint (Ollama, Groq, …) |

Server-side plugins for 1.21+ work as usual alongside PareaMind.

## Installation

1. **Server** — build with Maven and drop the plugin JAR into `plugins/`:
   ```
   mvn clean package
   ```
2. **Client** — install Fabric 1.21.8, PareaClient and Baritone in Prism, then
   join the server under the exact username configured for that mind.
3. **Config** — edit `plugins/PareaMind/config.yml` and set your LLM endpoint.

## Configuration

Minimal setup (local, no API key needed):

```yaml
llm:
  base-url: "http://127.0.0.1:11434/v1"
  model: "qwen2.5:7b"
```

Or a hosted endpoint:

```yaml
llm:
  base-url: "https://api.groq.com/openai/v1"
  api-key: "<your-key>"
  model: "qwen2.5:7b"
```

**Never commit a real API key.** Keep it in `config.yml` and commit only an
example without it.

Each mind is declared under `minds:`, with its own personality. The name must
match the in-game username **exactly**.

## Commands

The mind writes its commands inside angle brackets, at the end of the sentence:

```
Going for wood. <mine block=oak_log>
```

### Baritone commands — `@`

| Command | Effect | Status |
|---|---|---|
| `@goto X Y Z` | Walk to real coordinates | working |
| `@goto_block block=oak_log` | Walk to the nearest block of that type | working |
| `@mine block=oak_log` | Mine a block type | working |
| `@follow <player>` | Follow a player | working |
| `@stop` | Stop moving | working |
| `@attack` | Attack a hostile mob nearby | working |
| `@hunt` | Hunt the nearest animal for meat | in test |
| `@wear` | Put on the armour being carried | in test |
| `@sleep` | Go to bed | in test |
| `@eat` | Eat from the inventory | working |

### Server commands — `!`

| Command | Effect | Status |
|---|---|---|
| `!home` | Go to home | in test |
| `!sethome` | Set home where the mind stands | in test |
| `!craft <item>` | Craft an item | in test |
| `!sellall <item>` | Sell one kind of item | in test |
| `!rtp` | Teleport to a random faraway place | in test |

Words like `gather`, `dig`, `build` or `explore` are descriptions, not commands —
they do nothing. Survival (eating when hurt, going to bed at night, basic tool
progression) is handled by the plugin itself; the mind does not manage it.

## Safety

A mind **can never** issue `op`, `ban`, `kick`, `whitelist`, `luckperms`,
`gamerule`, `reload`, `restart`, or similar — the list is enforced in code.
Movement is leashed to `max-wander-distance`.

## Status

Live and in development. Working today: chat with players, autonomous gathering,
crafting tools and gear, tool selection per task, fighting mobs, eating.
Hunting, armour, sleeping and the `!` server commands are implemented in the
prompt and are still being tested.

## License

MIT
