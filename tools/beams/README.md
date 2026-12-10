# Creeper Beams data scripts

These scripts derive `src/resources/assets/engineerclient/puzzles/creeper-beams-pairs.json` and the numbers in
`BeamsRules.kt` / `BeamsSolver.kt` from `C:\Users\jonah\Documents\SkyblockData`.

The data is read-only and script-only (`GEMINI.md` §5). Run every script with `py -I` and write all output outside
`SkyblockData`.

## Rebuild the solution list

1. `adr_beams_mine3.py <runs> <seed> adr_beams_all.jsonl`: mines the multi-player runs into room-coordinate pairs.
   - Each pair gets its revert age, or none if it stayed.
   - Rooms are rotated by fitting the room-start decoy pair `(5,73,24)-(8,80,8)`.
   - 171,821 runs gave 1,936 Beams rooms.
2. `beams_full.py beams_full.jsonl`: extracts every lossless capture's Beams-room events (blocks, sounds, entities, chat).
3. `beams_ll_rooms.py beams_full.jsonl strong.txt > beams_ll_rooms.txt`: lists each lossless room's pairs with their revert ages.
4. `beams_derive.py adr_beams_all.jsonl beams_ll_rooms.txt creeper-beams-pairs.json`: writes the list.
   - It merges party members' copies of one run: starts within 120 s and the same pair sequence. 93 were merged, leaving 1,477 rooms.
   - It measures the recorder's revert-miss rate on links that can't be solutions: 17.8%, n=107.
   - A pair is valid when it stayed at least `validMinKept` times with confidence 0.99 against that miss rate.
   - A pair is wrong when it was seen turning back.

## Evidence for the rules (each prints a summary)

| Script | Question it answers |
|---|---|
| `beams_miss.py` | How often the multi-player data misses a revert |
| `beams_sidedelay2.py` | Side arrows' spawn delay and distance from their main arrow (`SIDE_TICKS` 11, `SIDE_DIST` 0.55) |
| `beams_guardpos.py` | Where a beam's guardian stands: lantern block + (0.5, 0, 0.5), 267 of 267 |
| `beams_formedhit.py` | What a hit on a standing beam does: no sound at prismarine; a decoy hit breaks it silently |
| `beams_gaps.py` | Gaps between one player's lantern sounds (no two closer than 7 ticks) |
| `beams_inrange.py` | Whether the recorder still saw the room's blocks after a link, so a missing revert means the pair stayed |
| `beams_status.py` | Tab "Completed" timing (30–48 ticks after the fourth beam) |
| `beams_after4.py` | What the server sends around the fourth and fifth beam |
| `beams_presence.py` | Which lanterns each room has (Odin's scan at room entry) |
