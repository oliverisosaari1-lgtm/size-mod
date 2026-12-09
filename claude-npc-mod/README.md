# Claude NPC – Fabric mod for Minecraft 26.3

Claude joins your world as a player-shaped NPC. To talk to him, start a chat message with **claude**:

```
claude hi! what's the best way to find diamonds?
claude come here
claude build us a small oak house in front of me
claude let's build a castle together, you do the towers
claude make it day and give everyone 16 torches
claude stay here
claude, mikä on paras tapa löytää timantteja?
```

He replies in chat in the language you wrote in. He walks to each spot and builds block by block, holding the blocks in his hand. He can also run any server command, such as give, time, weather, effect or summon.

Built-in commands that don't use the AI:
- `claude spawn`: respawn him next to you
- `claude despawn`: remove him
- `claude reset`: clear what he remembers from your chat

## 1. Build the mod (Windows)

1. Install **Java 25 (JDK)**, for example Eclipse Temurin 25 from adoptium.net.
2. Unzip this folder, open a terminal in it and run:
   ```
   gradlew.bat build
   ```
   The first build downloads Minecraft and Fabric, so it takes a few minutes.
3. The mod is created at `build/libs/claude-npc-1.0.0.jar`.

## 2. Install

1. Install the Fabric Loader for Minecraft 26.3 from fabricmc.net/use.
2. Put **claude-npc-1.0.0.jar** and **Fabric API** (for 26.3, from Modrinth) into your `.minecraft/mods` folder.
3. Start the game once, then close it. This creates `.minecraft/config/claude-npc.json`.

## 3. Add your API key

Get a key at console.anthropic.com. Usage is billed to that account. Open `config/claude-npc.json` and set:

```json
"apiKey": "sk-ant-..."
```

You don't need to restart, because the config is read again for every message. Other settings in that file:

| Setting | What it does |
|---|---|
| `model` | `claude-sonnet-5-5` (default), `claude-haiku-5-5` (cheaper and faster) or `claude-opus-5-5` (smartest) |
| `triggerWord` | the word that starts a message to Claude |
| `npcName` | his name tag |
| `skinPlayerName` | a Minecraft username whose skin he wears |
| `allowCommands` | set to `false` to stop him running commands (building still works) |
| `blockedCommands` | commands he can never run (stop, op, ban, …) |
| `ticksPerBuildStep` | build speed (lower is faster) |

## Multiplayer

The mod runs only on the server. Install it on the server, or on the host computer if you use LAN or single player. Friends who join don't need it, and everyone on the server can talk to Claude.

## How it works

- His body is a vanilla Minecraft **Mannequin** entity, so no custom models are needed.
- Your chat message, plus a snapshot of player positions, goes to the Claude API with these tools: look_around, follow_player, move_to, stay, get_terrain, get_blocks, build, cancel_build, run_command and say.
- Builds are queued as `fill`/`setblock` commands and placed one at a time while he walks to each spot.
