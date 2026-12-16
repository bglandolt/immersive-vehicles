# Audit: MovingWorld and DavincisVessels (1.12 branches)

Written Dec 16, 2026. Sources audited (clones, read only):

| Repo | Branch | Commit | Size |
|---|---|---|---|
| TridentMC/MovingWorld | 1.12 | 400225200ea4 (2020-07-17) | 60 Java files, ~6,470 lines |
| TridentMC/DavincisVessels | 1.12 | af11d339caa5 | 82 Java files, ~7,800 lines |

No upstream code has been copied into this project yet. See "Recommendation" for why.

## 1. Short answer

- **Neither mod lets anyone stand on a moving ship.** That is the one thing stage 1 needs, and it is missing upstream, not just buggy.
  - MovingWorld's `ChunkCollisionHelper.onEntityMove` is never called.
  - DavincisVessels gives mobs and seated players an empty collision box and puts extra players in seats.
- The parts that are worth having are assembly, rendering and block rotation. They are self-contained and can be ported later with attribution.
- **Recommendation: a fresh core, porting MovingWorld pieces later as needed**, rather than forking the whole repo. The plan said "fork", so this is a decision for you (see section 7).

## 2. Licences

| Item | Finding |
|---|---|
| MovingWorld | Apache 2.0 (`LICENSE` file). Copyright line left as the template placeholder. No `NOTICE` file. |
| DavincisVessels | Apache 2.0 since commit c6bfc1f (2016-09-03). Before that it was MIT, then QPL, AGPLv3, and CC BY-NC-SA 4.0 (2015). |
| Origin | MovingWorld's mcmod.info says "Large portions of code based on Archimedes' Ships". Archimedes' Ships was **MIT, Copyright (c) 2014 Ckathode**. DV's first commit (d8f17c5) and Arjen Kremers' 8ae4bb4 carry that history. |
| MovingWorld authors | darkevilmac (also commits as Benjamin K), plus one line from simon816 (2016). |
| DV authors | darkevilmac relicensed it, but other people committed during the CC BY-NC-SA period (e.g. SetsunaLP 2016, 冷风 2017, Xandoria 2018). Their consent to the Apache relicence isn't recorded in the repo. |

What this means in practice:

- Porting from **MovingWorld** is fine. Keep the Apache 2.0 licence text, keep any file headers, note changes, and **also keep the MIT notice for Archimedes' Ships** on code that came from it (assembler, renderer, rotation helpers are the likely ones).
- Porting from **DavincisVessels** carries a small risk because of the CC BY-NC-SA contributors. I'd use DV for reading and ideas only, and port from MovingWorld instead where the two overlap.
- This project has no licence yet. That's your call (section 7).

## 3. What's broken or risky upstream

### Collision and standing on decks
- `ChunkCollisionHelper.onEntityMove` has no callers, so it's dead code. If wired up, it would throw `ClassCastException`: it casts entities to `IMixinEntity`, and no mixin implements that interface.
- `EntityMovingWorld.getCollisionBox` returns one rotated AABB around the whole structure. Walking on the actual blocks isn't possible.
- DV's `EntityShip.getCollisionBox` returns an empty box for `EntityLiving` and seated entities, so mobs fall through. Extra players are put in `EntitySeat`s.

### Entity model
- `EntityMovingWorld` extends `EntityBoat`, with a single `controllingPassenger` that must be an `EntityPlayer`. Wrong base for ferries, platforms, or NPC crews.
- `FakeWorld` extends `World`, shares the parent's provider and save handler, and has a null chunk provider. Fragile, and heavy on memory per ship.

### MobileChunk
- `getWorldPosForChunkPos` calls `returnPos.add(...)` and throws the result away. `BlockPos` is immutable, so it returns the wrong position.
- The local-to-world transforms ignore rotation.
- `updateBlockBounds` and `calculateBounds` are never called.
- `chunkBoundingBoxes` is a `HashBiMap` of block-relative boxes. Two blocks with the same shape give equal boxes, so `put` throws.

### Saving (ChunkIO)
- Positions are written as bytes (±127 blocks) and the block count as a short (32,767 max).
- Blocks are stored as numeric IDs plus meta, which break when a modpack's ID map changes.
- Blocks live only in the entity's NBT. If the entity is lost (crash, chunk corruption, `/kill`), the ship is gone. No recovery path.

### Networking
- Depends on Elytra Concrete 0.3.3-SNAPSHOT from repo.tridevmc.com, which looks dead.
- `FarInteractMessage` has no reach or distance check. A modified client can interact with any ship block from anywhere (exploit).
- `MovingWorldDataRequestMessage` sends any ship's tile-entity NBT to any client that asks (chest contents leak).

### Coremod and Mixin
- The coremod exists only to start Mixin 0.8, which is shaded into the jar with `MixinTweaker`.
- The mixins themselves are trivial: `BlockSkull` and rotation helpers on `PropertyEnum`/`PropertyInteger`.
- Shading an old Mixin conflicts with modern 1.12 packs that use MixinBooter/Cleanroom. Not worth the risk for what it does.

### Build
- ForgeGradle 2.3 on Gradle 2.14, Forge 14.23.3.2679, mappings snapshot_20180507.
- Repos: http files.minecraftforge.net (http, moved), jcenter (shut down), repo.spongepowered.org, repo.tridevmc.com (dead). DV also needs a git submodule.
- `src/test` contains zip files of old experimental code, not tests.

## 4. Build attempt

I could not build either upstream repo here. This environment's network blocks maven.minecraftforge.net, libraries.minecraft.net, launchermeta.mojang.com and other Minecraft hosts, and has only Java 21 installed. So **nothing Minecraft-side was compiled in this audit**, upstream or ours. From reading the build files, the failures to expect on a normal PC are:

1. jcenter and repo.tridevmc.com are unreachable → Elytra Concrete and some transitive deps won't resolve.
2. Gradle 2.14 won't run on Java 9+.
3. Old Forge and snapshot mappings may need the URLs updated to `https://maven.minecraftforge.net`.
4. DV needs `git submodule update --init` first.

Our own project's build uses Forge 14.23.5.2860, stable_39 mappings, FG 2.3 with https repos, and Gradle 4.9. That's the usual working 1.12.2 setup, but it's unverified until your PC builds it.

## 5. Worth porting later (with attribution)

| Upstream piece | Why it's useful | When |
|---|---|---|
| `ChunkAssembler`, `FloodFiller` (iterative), `ChunkDisassembler` | Turn placed blocks into a ship and back | Stage with assembly |
| `MobileChunkRenderer` | Display-list rendering of many blocks | When decks get bigger than a few blocks |
| `AABBRotator`, `RotationHelper`, `IRotationBlock`, the property mixins' logic | Rotating block states and boxes | Rotation stage |
| `AssemblePriorityConfig` | Which blocks assemble in which order | With assembly |

The property-rotation mixins can likely become plain code without Mixin.

## 6. Collision approach used in the prototype

The key ideas, all without a coremod or mixin:

1. **Deck boxes join vanilla collision.** A `GetCollisionBoxesEvent` handler adds the deck's block boxes to the list `World.getCollisionBoxes` returns. Entities then collide with the deck with vanilla code (step-up, sneaking at edges, landing, jumping).
2. **The deck moves at the end of the tick**, after every entity has moved. Entities collide with where the deck was at the start of the tick, and then the deck carries them by its own movement. Client and server do the same, using the same position formula.
3. **Carrying** (`core/CarrySolver`):
   - Standing on the deck: move by the full deck delta, with height snapped to the deck top.
   - In the air above the deck (jumping, knockback): move sideways with the deck so you land where you jumped. Up to 3 blocks above, or 32 if you were attached last tick (fast-sinking decks).
   - Hit by the deck's edge: pushed sideways out of the way, never swallowed.
4. **Players are carried by their own client.** In 1.12 the client decides the player's position, so the server never moves players and the server-side collision skips deck boxes for players. That avoids the "moved wrongly" rubberband check. The server resets its "flying too long" kick counter for players near a deck.
5. **No position packets for the deck.** Its position is a pure function of a tick counter, and the server sends the counter every 20 ticks. Clients slew to it, so the deck can't stutter from late packets.
6. **TPS cost**: one event handler per collision query, which returns at once when the world has no decks, and a bounds check before any box work.

What was proven here: the deck maths and carrying, in a headless simulation with vanilla-like player physics (section 4 of HANDOFF.txt). What was not: anything in-game.

## 7. Decisions for you

1. **Mod name and id.** "Immersive Vehicles" is already a well-known 1.12 mod by DonBruce64. I've used the working id `immersivevehicles` and name "Immersive Vehicles (working name)". Change both before release.
2. **Fork or fresh.** I built fresh and plan to port MovingWorld parts later, because the main feature has to be new anyway. Forking would bring the coremod, the Elytra dependency and the old save format along.
3. **Licence for this project.** Anything permissive (Apache 2.0, MIT) works with the upstream licences.
4. **Depend on immersive-library or not.** I haven't added that dependency.
5. **Package name.** Currently `com.bglandolt.immersivevehicles`.
