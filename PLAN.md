# Plan: from a walkable platform to a sailing .rcst ship

Written Dec 17, 2026. Dec 22: every stage below is built and the whole mod compiles against Forge (143 headless tests pass). Dec 26: first run in a real client and server. REVIEW.md has the state, risks and what is left; HANDOFF.txt section A is the in-game test.

## Main goal (from the user)

Load a Recurrent Complex structure file (`.rcst`) and turn it into a vehicle, such as an airship or a boat. A boat rocks against the waves, players can sail it, and people can still stand, walk and fight on its deck while it moves.

## What a .rcst file is

Researched from Recurrent Complex's 1.12 source (Ivorforce/RecurrentComplex, branch 1.12, last commit Nov 2022) and its block library IvToolkit (Ivorforce/IvToolkit, branch 1.12).

- A `.rcst` file is a **zip** with two entries:
  - `structure.json`: generation settings (where it spawns, rotatable or mirrorable, block "transformers" that randomly swap blocks, and so on). A vehicle mostly doesn't need these.
  - `worldData.nbt`: gzip-compressed NBT holding the blocks, plus `tileEntities` (chests, signs and the like, with their NBT) and `entities` (item frames, mobs and the like).
- The blocks are in `worldData.nbt` → `blockCollection`:
  - `width`, `height`, `length` give the size of the box.
  - `mapping` is a list of block registry names (for example `minecraft:planks`). Because it uses names rather than numeric IDs, it survives modpack changes, unlike MovingWorld's format.
  - `blocks` holds one index into `mapping` per position, bit-packed (`blocksCompressed` → `data_bytes`, `data_bitLength`, `data_length`). Older files use `blockBytes` or `blockInts`.
  - `metadata` is a byte array with one metadata value per position.
  - Position order is `index = (z * height + y) * width + x`.
- Recurrent Complex has special marker blocks (empty space, solid space, and others). When building a vehicle these become air, except "solid space", which can count as hull for buoyancy.

**Licences.** Recurrent Complex's repo is MIT (Copyright 2022 Lukas Tenbrink). Its 1.12 branch has no licence file of its own. IvToolkit's 1.12 files say Apache 2.0, and its repo is MIT. Either way they're permissive. The plan is still to **write our own small reader**: the file format is simple, and our own reader means Recurrent Complex doesn't have to be installed. If we copy IvToolkit's bit-unpacker, keep its Apache notice.

## How a .rcst feeds our engine

```
.rcst (zip) ──read──▶ block grid (state per position) + tile NBT + entity NBT
                         │ drop air and RC marker blocks
                         ▼
                  Vehicle structure  ──▶ collision boxes (per block, deck-local)
                                     ──▶ renderer (all blocks, cached)
                                     ──▶ mass, hull and buoyancy points
                                     ──▶ saved with the vehicle entity
```

The first deck was a "structure" of 25 plank blocks. Stage 2 generalised it to any block grid (`BlockStructure`). The .rcst reader is just one more way to fill that grid, next to "build it in the world and assemble it".

## Stages

Each stage ends with something you can test in-game. Later stages may change as earlier ones teach us things.

| # | Stage | What you can do at the end | Main risk |
|---|---|---|---|
| 1 | **Walkable moving platform** (built and compiled, not yet tested in game) | Two players and a guard walk, jump and fight on a 5x5 deck moving on a fixed route | First compile and in-game test on your PC |
| 1b | Riders synced relative to the deck (built Dec 18, compiled, not yet tested in game) | Other players and mobs look fixed to the deck on everyone's screen | Small network message; idea from Immersive Vehicles |
| 2 | **Any block shape** (built Dec 18, compiled, not yet tested in game; written fresh, no MovingWorld code) | Spawn a deck from blocks you select in the world (any shape, stairs and slabs included), walk on it, put it back into the world | Rendering many blocks without TPS or FPS cost. Port MovingWorld's renderer and assembler, with credit |
| 3 | **Load a .rcst file** (built Dec 18, compiled, not yet tested in game; reader tested on 187 real .rcst files) | `/ivdeck load <file>` turns a .rcst into that moving structure. Chests keep their contents | Mapping RC's marker blocks. Files from mods that aren't installed (skip unknown blocks with a warning) |
| 4 | **Turning (yaw)** (built Dec 20, compiled and headless-tested, not yet tested in game) | The structure turns while people stand on it. Riders turn with it, and the camera turns smoothly. `/ivdeck spawn 2 0.02 forward 90` swings a deck a quarter turn and back; `/ivdeck place` puts a structure back at a quarter turn | Vanilla collision only knows boxes that are square to the world: off a quarter turn, collision runs in the deck's own frame after vanilla's move (TurnedDeckCollision) |
| 5 | **Steering and sailing** (built Dec 20, compiled and headless-tested, not yet tested in game) | Use the captain's wheel block to steer with movement keys. It stops when it hits land. Speed is a config setting for now (`boatTopSpeed`); sails or engines aren't built | Movement is no longer a fixed route, so the server sends poses and clients play them back 2 ticks behind, so the rider check still pairs exactly |
| 6 | **Floating and rocking** (built Dec 20, compiled and headless-tested, not yet tested in game) | A steered structure with water under its hull is a boat: it answers the wheel only afloat, and sways (heave, pitch, roll, gentle, bigger in rain and thunder) while people stay standing. It floats at the height it was built at | Tilted floors don't exist in vanilla collision: the sway is drawn, the floor stays level, riders are drawn lifted with it |
| 7 | **Airships** (built Dec 20, compiled, not yet tested in game) | A steered structure that is at least a fifth wool (`liftBlocks`, `liftShare`) is an airship: it holds its height in the air, sways gently, and the wheel flies it, jump to rise and the sprint key to sink | Mostly stage 5 and 6 work reused |
| 7b | **Crashing** (built Dec 20, compiled and headless-tested, not yet tested in game) | Fly an airship into the ground or a hill at `crashSpeed` (0.12) or faster and vanilla's explosion goes off where it hit, from a small pop up to TNT at top speed; it is left a still wreck you can walk on, its wheel dead. Slower landings just stop it. It breaks no blocks unless `crashBreaksTerrain` is on | Decided: no terrain damage by default, a config option |
| 8 | **Saving and safety** (built: the crash-safe ledger, Dec 18-21; chest backups Dec 22) | Vehicles survive restarts and crashes and respect size limits. Decided Dec 22: no forced chunk loading; a ship waits at the edge of loaded chunks (a player aboard keeps them loaded) | Lost vehicles: the ledger keeps a recovery copy |
| 5b | **Build and dock in survival** (built Dec 22) | Sneak + right-click a captain's wheel in the world: the ship built around it becomes a vehicle; again on a stopped one puts it back. Chests aboard open while it moves | A ship touching the ground or a building: refused, by size |

Docking, damage and a vehicle editor screen aren't in the plan unless you ask for them.

### Stage 5: the captain's wheel

From the user (Dec 17): boats and blimps are both steered with a captain's wheel, which is a block.

- One **captain's wheel block** for every vehicle. It's placed as part of the structure (built in the world, or already in a .rcst file), so it moves with the vehicle.
- Right-click it to take the wheel, and sneak or right-click again to let go. While at the wheel, movement keys steer and set speed. On a blimp, jump and sneak (or two extra keys) rise and sink.
- The player at the wheel stays standing on the deck, not seated, so they move with the deck like everyone else.
- A vehicle with no captain's wheel can't be steered. One with several uses whichever wheel someone is holding.
- The wheel animates (spins) as it steers.

### Stage 4 design spike: turning

Vanilla collision only works with boxes that are square to the world. A turned ship's blocks aren't. Two options to try before committing:

1. **Collide in the ship's own frame.** Treat each player or mob as an upright cylinder, which looks the same from any angle. Do their collision against the ship in the ship's own coordinates, where every block is square again, and add the result to vanilla's. Clean and exact for turning, but more of our own collision code.
2. **Approximate.** Cover each turned block with the nearest world-square box. Simple, but walls feel a little thick at 45° and floors get small steps at the edges.

Option 1 is the likely winner. Carrying riders while turning follows Immersive Vehicles' idea: swing each rider around the ship's centre and turn their facing by the same amount.

**Dec 19:** the full design for stages 4 and 5 (option 1 chosen, the captain's wheel, first steps and in-game tests) is in `DESIGN_STAGE4_5.md`.

### Stage 6 design: rocking on waves with people standing

Minecraft water is flat and its collision can't tilt. The proposal:

- **The deck's walkable floor stays level for collision.** The rocking is real for rendering and for where riders are placed. Each tick, a rider's height is set to where the tilted deck surface is under their feet, using the same carry step as today.
- **Keep angles gentle**, about 3 to 8 degrees, scaled by weather. At those angles, standing on a level floor while the deck you see tilts is hard to notice, and nobody slides.
- **Waves come from a formula of world time and position**, so every client and the server agree with no extra packets, the same trick the stage 1 deck uses. Rain and thunder make them bigger.
- **Buoyancy** samples the formula at points along the hull to get heave (up and down), pitch and roll.
- **Decided (Dec 17, user):** the boat just sways in the water. We add no wave shader; players who want visible waves can install their own shader.

### Stage 7 and 7b: the blimp

From the user (Dec 17): a blimp floats around in the sky, you can fly it, and crashing it into the ground blows up like TNT where it hits.

- **Floating:** lift blocks (a balloon) hold it at a height it drifts around, with gentle sway like the boat. People can walk on its gondola as on any deck.
- **Flying:** the same captain's wheel as the boat, plus up and down. Steering, speed and turning reuse stages 4 and 5.
- **Crash detection:** each tick, the server checks whether the blimp's hull would move into terrain. If it hits faster than a set speed, that's a crash. Below that speed it just stops, so gentle landings are safe.
- **Explosion:** at the point of contact, using vanilla's explosion (`World.newExplosion`), so it behaves exactly like TNT. Its strength grows with crash speed, from a small pop up to about TNT strength.
- **Riders** take explosion damage like anyone near TNT.

- **After a hard crash (decided Dec 17, user):** the blimp is wrecked and can't be flown any more. Plan default: the wreck stays where it came down as a still structure, its captain's wheel no longer steers it, and people can still walk on it. Repairing a wreck isn't planned unless asked for.

Still open for this stage (in the list below): whether the explosion breaks terrain blocks, or only hurts and knocks things back. Servers often want the second, and vanilla's `mobGriefing` rule could decide it.

## Decisions for you

Defaults picked on Dec 18 so building could start. Each is one setting, easy to change:

1. **Where .rcst files come from.** Default: both. `config/immersivevehicles/structures` first, then `structures/active` and `structures/inactive` (where Recurrent Complex keeps its files; folder names not checked in-game yet). Setting: `structureFolders` in `config/immersivevehicles.cfg`.
2. **Does Recurrent Complex need to be installed?** No: built that way, we read the file ourselves.
3. **Random block swaps.** Not applied: the vehicle matches the saved blocks.
4. **Size limit:** 32 blocks on each side. Setting: `maxStructureSize` (1 to 128).
5. ~~Wave look~~: decided Dec 17. The boat sways on normal water, and visible waves are left to players' own shaders.
6. **Crash explosions:** default (Dec 20): they only hurt and knock back; `crashBreaksTerrain` in the config makes them break blocks as TNT does. (What's left afterwards is decided: a wreck that can't be flown.)
7. Still open from before: mod name, project licence, and the immersive-library dependency. Defaults until then: working name "Immersive Vehicles (working name)" and mod id `immersivevehicles` (`ImmersiveVehicles.java`, `mcmod.info`, `build.gradle`), no licence file. Immersive Library: a required dependency from stage 5 on, for taking the captain's wheel with a right-click (decided Dec 20).
