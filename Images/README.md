Screenshots
Proof that PareaMind and PareaClient actually run — not mockups, not renders.
Captured live on a real server, 23 November 2026.
`2026-11-23_09.58.59.png` — working underground
The mind is inside its own mine, mid-shift. In the hotbar: a full stone set it
crafted and equipped itself — sword, pickaxe, shovel, axe — plus apples,
charcoal, cobblestone and dirt. This is the loop doing its job: gather, craft,
wear, eat, keep digging.
The server panel on the right shows the account it is driving, the online count
and the world it is playing in.
`2026-11-23_09.24.49.png` — Baritone executing
On the surface, at night. Bottom-left, the two lines that matter:
```
[Baritone] ok canceled
[Baritone] ok canceled
```
This is the full chain working live: the plugin decides, the mind writes a
command into chat, PareaClient catches it, Baritone executes it. The cancellations
are not errors — they show the mind changing its plan instead of repeating a
command that no longer fits the situation.
A note on the account name
The in-game name visible in these shots is not the one in the example config.
PareaMind is not tied to a single account: any client running under the username
declared in `config.yml` becomes that mind's body.
Adding more
From the repository root, reference an image like this:
```markdown
![Caption](Images/your-file.png)
```
The folder is `Images` with a capital I — GitHub paths are case-sensitive.
