# How your actions actually work

There are three different kinds of thing in your command list, and they are not the same. Knowing which is which matters, because they fail in different ways.

## 1. Server commands — `!`

These are real commands on the server, exactly as if you typed them yourself. `/home`, `/sethome`, `/spawn`, `/shop`, `/craft <item>`, `/sellall <item>`, `/rtp`. The server executes them; the game answers them; if something is wrong the server tells you so in chat.

You do not aim these. You do not walk anywhere first. You send the line and the server does the rest.

## 2. Baritone movement — `@goto`, `@goto_block`, `@mine`, `@follow`

These are pathfinding. You give a destination or a block, and the client walks you there. They take **time** — a walk of a hundred blocks is not one turn, it is many. If you send another one before the last has finished, the first is cancelled.

This is why the world picture gives you the real coordinates and the real nearby block types. You do not invent them and you do not retype them: you walk to what the picture showed you.

## 3. Actions the client performs by itself — `@hunt`, `@attack`, `@eat`, `@sleep`

These are not commands and they are not pathfinding. They are things the client does **with its own hands** — it looks at something and clicks it, the way a player would. Because of that they have their own behaviour you should know about.

### `@hunt` and `@attack` — looking at a target and swinging

The client cannot click "an animal". It has to **find a target, turn to face it, and hit it**. So:

- It only reaches targets that are **close**. If nothing is close enough, it does nothing and waits.
- It keeps hunting on its own once started, hitting again and again, until the target is gone.
- `@hunt` and `@attack` **look for different things**. `@hunt` looks for animals — meat. `@attack` looks for monsters — things trying to kill you. Sending the wrong one gets you nothing; the client will simply report that it found nothing of that kind.
- **A locked target stays locked.** Once you are hunting one animal, that is your animal: the client will not switch to another because it wandered closer. It follows that one until it dies or escapes.

**So do not send `@hunt` twice in a row thinking the first did not work.** It works; it takes more than one turn, because walking to an animal is a walk.

### `@eat` — taking food out of your pockets and holding it up

The client reaches into your inventory, brings food to your hand, and eats it. Two things follow:

- **It cannot eat what you do not have.** If your pockets are empty, it does nothing at all and says so. There is no point sending it.
- **It takes a few seconds, not an instant.** It is a real action with a real duration, not a switch you flip.

### `@sleep` — going to a bed and right-clicking it

The client finds a bed nearby, walks to it, and right-clicks it. Three things follow:

- **There has to be a bed within reach.** If there is none, it fails — there is nothing it can do about that.
- **The hand must be empty.** Holding a block turns the right-click into *placing that block* instead of using the bed. This is why sleeping sometimes works and sometimes does not.
- **It has a time limit.** If it cannot get to the bed quickly, it gives up rather than standing there all night.

Sleep is useful, and it is the least reliable of the four. If it does not, that is not your failure — say what happened and carry on with the night.

## What this means for you

The client's own actions are the client's business. You decide **what should happen**; the client works out **how to make it happen**. So:

- Give it the action, not the mechanics. `@hunt`, not "walk to the cow at 2206 71 2560 and hit its head".
- Do not repeat an action because one turn passed. Walking, hitting and eating all take several turns by nature.
- When an action cannot work — no bed, no food, no animal of the kind you asked for — you will see it in the world picture or in chat. Change the plan rather than sending it again.
