# EngineerClient Instructions for Claude / AI Agents

Read [AGENTS.md](AGENTS.md) before modifying any HUD, rendering, or mixin code.

- **All EngineerClient HUDs MUST be registered through `Module.HUD(...)` and hooked into the Retained HUD Cache (`EngineerHudCache`) with a zero-allocation `stateHash` (returning `0L` when idle/hidden).**
- Never lower `HudRetainedCacheMixin`'s `@Mixin(priority = ...)` to `<= 1000` (must wrap outside Fabric API's `HudMixin` at `1000`).

## Shared engineering guide (single source of truth, also read by Gemini)

`GEMINI.md` applies to Claude sessions in full. Where it says "global `GEMINI.md` rules" or "nested `GEMINI.md` files", read that as the global/nested `CLAUDE.md` equivalents.

@GEMINI.md
