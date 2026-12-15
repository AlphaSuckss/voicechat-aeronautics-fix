# Simple Voice Chat x Aeronautics Fix

Lets [Simple Voice Chat](https://modrinth.com/mod/simple-voice-chat) run on the same port as your Minecraft server when [Create Aeronautics](https://modrinth.com/mod/create-aeronautics) is installed, or anything else built on [Sable](https://modrinth.com/mod/sable). That fixes two bugs:

- Servers that give you one port crash at startup.
- Friends who join a world opened to LAN, or hosted with Essential, get no voice chat.

## Dedicated servers

Many server hosts give you only one port. The usual fix is to set voice chat to use the Minecraft port (`port=-1` in `config/voicechat/voicechat-server.properties`).

Sable already uses UDP on the Minecraft port to sync ships. So with Sable installed, voice chat can't open that port, and the whole server shuts down at startup:

```
Failed to run voice chat at UDP port 25565, make sure no other application is running at that port
java.net.BindException: Address already in use
Shutting down server
```

## Worlds opened to LAN, and Essential world hosting

When you open a world to LAN, voice chat moves to the LAN port. Essential's world hosting sends your friends' voice chat to that same port. Sable is already on that port, so the move fails:

```
Failed to change voice chat port
java.net.BindException: Address already in use
```

Voice chat stays on a random port, and everyone who joins has no voice chat. This is reported in [Sable #1357](https://github.com/ryanhcode/sable/issues/1357) and [Create Aeronautics #1171](https://github.com/Creators-of-Aeronautics/Simulated-Project/issues/1171).

## What this mod does

When voice chat asks for the port Sable already has open, voice chat shares Sable's connection instead of opening its own. Each incoming packet goes to the right mod: voice chat packets always start with the same byte, and Sable's never do. Sable's own traffic is not changed.

On any other port, or without Sable, voice chat gets its own socket as usual, so the mod is harmless in a setup that doesn't need it.

## Requirements

- Minecraft 1.21.1, NeoForge
- Simple Voice Chat 2.5.0 or newer
- Sable (comes with Create Aeronautics)

Install it where the world runs: on a dedicated server, or in the game of the player who opens the world to LAN or hosts it with Essential. Players who join don't need it.

## Not covered

- **e4mc** doesn't carry voice chat at all, with or without Sable. That needs a bridge mod for e4mc.
- **Plasmo Voice** and other voice mods are not covered.

## Building

```
./gradlew build
```

The jar ends up in `build/libs`.

## License

MIT
