# EngineerClient Instructions for Claude / AI Agents

Read [AGENTS.md](AGENTS.md) before modifying any HUD, rendering, or mixin code.

- **Server invisibility (mandatory, overrides everything below):** no performance, FPS, latency, culling or visual-cleanup feature may give Hypixel ANY way to tell it is enabled, under any combination of settings. That means no added, dropped, reordered, merged, delayed or advanced serverbound packet, AND no change (even for one frame) to state vanilla sends automatically: anything a vanilla packet is later built from (crosshair/hit target, rotation, position, held slot, client information options, swing timing, packet-handling and loading-screen timing, tick count). The server must receive byte-for-byte and tick-for-tick what vanilla would send for the same input. The only exception is a red-named toggle (`.red()`, default off, under its parent feature). Full contract: `AGENTS.md` → "Server Invisibility".

- **All EngineerClient HUDs MUST be registered through `Module.HUD(...)` and hooked into the Retained HUD Cache (`EngineerHudCache`) with a zero-allocation `stateHash` (returning `0L` when idle/hidden).**
- Never lower `HudRetainedCacheMixin`'s `@Mixin(priority = ...)` to `<= 1000` (must wrap outside Fabric API's `HudMixin` at `1000`).

## Shared engineering guide (single source of truth, also read by Gemini)

`GEMINI.md` applies to Claude sessions in full. Where it says "global `GEMINI.md` rules" or "nested `GEMINI.md` files", read that as the global/nested `CLAUDE.md` equivalents.

@GEMINI.md
