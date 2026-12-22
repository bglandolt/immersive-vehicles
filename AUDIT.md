# Audit: MovingWorld and DavincisVessels (1.12 branches)

Written Dec 16, 2026. Sources audited (clones, read only):

| Repo | Branch | Commit | Size |
|---|---|---|---|
| TridentMC/MovingWorld | 1.12 | 400225200ea4 (2020-07-17) | 60 Java files, ~6,470 lines |
| TridentMC/DavincisVessels | 1.12 | af11d339caa5 | 82 Java files, ~7,800 lines |

No upstream code has been copied into this project yet. See "Recommendation" for why.

**Since this audit (Dec 19).** Where sections 6 and 9 describe "ours", they describe the stage 1 prototype. The code has since added, all written fresh: riders synced relative to the deck for other clients (stage 1b, the idea section 9 calls worth building next); building a structure from placed blocks and putting it back (stage 2); loading .rcst files (stage 3); a server check on players aboard, which puts back a player who fails it and excuses the flying kick only for players it saw standing on a deck in the last second (review item 2, so section 6 point 4 no longer holds in full); a crash-safe ledger with a backup of each structure on disk, so a structure no longer lives only in its entity's NBT (item 3); and structures that stop at terrain and at each other (item 4). HANDOFF.txt describes the code as it is now.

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

Our own project's build now uses the same frozen toolchain as the other mods: Forge 14.23.5.2860, snapshot_20171003-1.12 mappings, ForgeGradle 3.0.197 and Gradle 4.9. It's unverified until your PC builds it.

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

## 8. Lessons from the existing Immersive Vehicles mod

Added Dec 16, 2026. Read from DonBruce64/MinecraftTransportSimulator, master @54076359 (2026-12-14): the shared `mccore` code and the `mcinterfaceforge1122` layer. This is the mod still sold as Immersive Vehicles (formerly Minecraft Transport Simulator), so its name and the id `mts` are taken.

### Licence: ideas only, no code

- Its `LICENCE.md` (the "Immersive Vehicles General Public License", Jan 2024) forbids public derivative works. Clause 6 lets you reuse parts of its code only in works that **don't** do the same thing, and says code can only be used "for functional purposes that it was not originally created for". A moving-vehicle mod is exactly the same thing, so **we can't copy any of its code**, even with credit.
- Before 2024 the repo had no licence file at all, which means all rights reserved. The licence also claims former versions.
- Reading it to learn how it solved a problem is fine. Nothing below was copied. The fall-distance change in our code is our own, different approach.

### How it lets players stand on moving vehicles

| Topic | What Immersive Vehicles does | What it means for us |
|---|---|---|
| Collision boxes | Returns a custom `AxisAlignedBB` subclass from `getCollisionBoundingBox()` that checks every box of the vehicle. Vanilla's entity-collision pass then sees all the boxes. It also raises `World.MAX_ENTITY_RADIUS` so big vehicles are found. | Confirms that vanilla collision can carry this with no coremod. Ours adds boxes through `GetCollisionBoxesEvent` instead, which needs no radius change and avoids the subclass tricks. Keep ours. |
| Coremod | None on 1.12.2. | Same as ours. Good sign for pack compatibility. |
| Carrying | After the vehicle moves, it looks for entities whose feet are within 0.5 of a box top and moves them by the vehicle's movement, **including rotating them around the vehicle and turning their yaw** when it turns. It picks the highest box when several are under the feet, and skips entities moving up (mid-jump). It sets `onGround` and `fallDistance = 0`. | Same core idea as our `CarrySolver`. The rotate-and-turn-yaw step is the model for our rotation stage. Their "skip if moving up" drops jumpers; ours keeps carrying jumpers sideways, which the headless tests show lands them in place. |
| Overlap recovery | If an entity ends up slightly inside a box from the side (up to 0.5), it is nudged out sideways. If it's under a box while moving up, it is put just below it. | We push sideways but don't handle ceilings or crushing yet. Their small-overlap nudge is a cheap model for that later. |
| Server rubberbanding | On the server, it removes vehicle boxes **only** from the two checks `NetHandlerPlayServer` uses to judge a player's position. It still collides players with vehicles in the server's `player.move`. | Ours removes deck boxes from all server-side player collision. That's simpler and avoids both "moved wrongly" checks, not just one, because the server can't disagree with the client about the deck. Keep ours, but if server-side player collision with decks is ever needed (for example, anti-cheat), their narrower filter is the pattern to use. |
| Moving players | Carries players on both client and server. | We carry players only on their own client. Both work in 1.12. Ours avoids the two sides fighting. |
| Vehicle sync | The server sends how far the vehicle has moved since it spawned, and the client blends towards it while running its own physics. Their own notes say this rubberbands when TPS drops or the network is bad. | Our deck uses a fixed route, so we only sync a tick counter. When decks get player-driven movement, their "send total movement, blend on the client" approach is the one to study, and its weakness is known. |
| Mobs | No pathfinding on vehicles. Mobs are just carried. | Nothing to learn for the guard mob. Our steering stopgap is already beyond what they have. |
| Saving | The vehicle lives in the entity's NBT, rebuilt from its pack definition on load. If loading fails, the entity is removed ("Did a pack change?"). | Same weakness as MovingWorld. Our later block-ship format should keep a recovery copy. |

### One change made from this

Immersive Vehicles resets fall distance when it carries something, because a descending vehicle otherwise counts as falling. Ours had the same gap: on a fast-descending elevator, a player or mob who jumps would have taken fall damage on landing. I added a small fix in `deck/DeckTicker`: while an entity is on or above a deck, the deck's own drop that tick is subtracted from its fall distance. Real falls onto a deck still hurt. It covers mobs, and server-side players (whose fall distance the server counts from positions the client sends). Not compiled, not tested in-game.

## 9. Side-by-side: the reference mods against ours

Added Dec 17, 2026, from the jars the user sent: `iv.jar` (Immersive Vehicles 25.0.0, id `mts`), `mw.jar` (MovingWorld 1.12-6.353), `da.jar` (Davinci's Vessels 1.12-6.355), and `FVTM-4.12.116` with its library `FCL-12.120` and `mixinbooter-12.7`. The class files were decompiled with CFR into a temp folder for reading only. Nothing from them is in this repo.

The MovingWorld and Davinci's Vessels jars match the source audited above (for example, `ChunkCollisionHelper.onEntityMove` is still never called). The Immersive Vehicles jar is **newer than the public source** read in section 8: it has a separate `VehicleEntityCarrier` class, described below.

### Licences

| Mod | Licence | What we may do |
|---|---|---|
| Immersive Vehicles | Its own licence (section 8) | Ideas only. No code. |
| MovingWorld | Apache 2.0, partly from MIT Archimedes' Ships | Port code with both notices kept. |
| Davinci's Vessels | Apache 2.0, with CC BY-NC-SA history | Ideas, or port only parts that clearly come from MovingWorld. |
| FVTM and FCL | "Fexcraft Common License for Modifications v1.2" (fexcraft.net/license?id=mods). Says "Copying of the Source files is forbidden", including use in other mods without permission. | Ideas only. No code. |
| MixinBooter | A library mod already in the user's pack | Could be depended on later if we ever need mixins. Nothing needs them now. |

### Features

| | Ours (stage 1) | Immersive Vehicles | MovingWorld | Davinci's Vessels | FVTM |
|---|---|---|---|---|---|
| What moves | A 5x5 deck of blocks on a fixed back-and-forth route | Model-based cars, planes, boats, trains | Any assembled group of blocks (library) | Block ships built and sailed by players | Model-based cars, trucks, trains on its own rail system |
| Players stand and walk on it while it moves | **Yes**, the core feature (headless-tested) | **Yes** | No (code exists, never called) | No (players are put in seats) | No (seats only) |
| Mobs stand on it | **Yes**, carried on the server, with a simple chase stopgap | Yes, carried, no pathfinding | No | No (mobs fall through) | No |
| Jumping on it | Carried sideways in the air, lands in place | Carried while within 2 blocks above, if already attached | No | No | No |
| Step or get knocked off | Keeps the deck's speed (added in section 10) | Keeps the vehicle's speed | No | No | No |
| Collision with the vehicle's shape | Per-block boxes added to vanilla collision through an event | Many boxes in one custom collision box | One box around the whole ship | Same, empty for mobs | Rotated boxes (OBB): pushes living things out by half the overlap each tick, no standing |
| Rotation | Not yet | Yes: riders swing around with it and turn to match, smoothed per frame on the client | Rotation helpers for blocks and boxes | Yes, ships turn | Yes, vehicles turn; riders sit |
| Keeping clients in step | Deck: a shared tick counter, so no lag. Riders on screen: vanilla's normal smoothing (looks slightly behind) | Vehicle: total movement sent, client blends. **Riders: sent as positions relative to the vehicle and placed relative to it on each client** | Position packets | Position packets | Position packets, rail positions |
| Building a vehicle from placed blocks | Not yet | No (models) | **Yes**: flood fill, assembly, disassembly | Yes, via MovingWorld | No (models) |
| Controls, engines, seats | Not yet | Full | Helm hooks | Helm, engines, sails, anchors, crates, beds, parachute | Full |
| Saving | Deck size, block, route, tick in the entity's NBT | Entity NBT, rebuilt from pack data | Entity NBT, byte positions, numeric block IDs | Same as MovingWorld | Entity NBT |
| Coremod or mixins | None | None on 1.12 | Coremod that starts a shaded old Mixin | Uses MovingWorld's | FCL uses MixinBooter mixins, only to store helper objects on entities |

### Code, part by part

**Carrying riders.**
- **Ours** moves the deck at the end of each tick, after every entity has moved. `CarrySolver` then sorts each nearby entity into standing, in the air above, or pushed by the edge, and moves it by the deck's movement.
- **Immersive Vehicles** (newer jar) does the same thing in a similar order. It counts you as standing within 0.1 of a box top, and as airborne up to 2 blocks above only if you were already attached. It carries the client's own player on the client, and mobs on the server.
- The two match closely, and ours already covers fast and steep decks that its fixed limits don't (our tests run at 0.5 blocks per tick).

**Riders seen by other players.**
- This is the one place Immersive Vehicles is ahead of us.
- After carrying, its server sends each carried mob's position *relative to the vehicle* to every client. Each client sends its own player's relative position to the server, which passes it on.
- On each client, those entities are placed at that relative position on the vehicle, smoothed over 3 ticks, and then moved with the vehicle every tick. So other players and mobs stay fixed to the deck instead of trailing behind it.
- This is our known cosmetic gap (HANDOFF section 6). **Worth building next** if the in-game test shows the trailing is noticeable. It's a small network message plus a client-side placer. I haven't built it, because it isn't a small fix and nothing has been run in-game yet.

**Collision shape.**
- **Ours** adds deck block boxes through `GetCollisionBoxesEvent`, only near decks.
- **Immersive Vehicles** returns one big custom box from `getCollisionBoundingBox` that checks many sub-boxes, and raises vanilla's entity search radius to fit large vehicles.
- **FVTM** doesn't let anything collide in vanilla's sense. It only pushes living things out of its rotated boxes each tick, which is why nobody can stand on FVTM vehicles.
- Ours stays the best fit for walkable decks.

**Server rubberbanding.**
- **Ours** hides deck boxes from all server-side player collision.
- **Immersive Vehicles** hides them only from the server's position check.
- Ours avoids both kinds of reset (section 8).

**Rotation (later stage).**
- **Immersive Vehicles** rotates each rider's position around the vehicle by the rotation since last tick, turns their facing by the same yaw, and spreads the client player's turn across frames, so the camera turns smoothly.
- That's the model for our rotation stage.
- MovingWorld's `AABBRotator` and `RotationHelper` (portable) handle rotating the blocks themselves.

**Assembly (later stage).**
- MovingWorld's flood fill, assembler and disassembler are the only real option among these, and its licence allows porting.
- Davinci's Vessels adds ship parts on top.
- FVTM and Immersive Vehicles use models, not blocks, so there's nothing to take there.

**What's worth taking, in order:**
1. Done now: keep the deck's speed when leaving it (section 10).
2. Next, if the in-game test needs it: riders synced relative to the deck (idea from Immersive Vehicles, written fresh).
3. Rotation stage: Immersive Vehicles' approach to turning riders (idea), plus MovingWorld's rotation helpers (port, with notices).
4. Assembly stage: MovingWorld's assembler and flood fill (port, with notices).
5. Nothing from FVTM. Its push-out-only collision is the approach to avoid for walkable decks.

## 10. Change made from the jar study

Leaving the deck keeps its speed. When something that rode the deck last tick no longer does (it walked off the edge, was knocked off in a fight, or rose too high above it), the deck's movement for that tick is added to its motion once. Air drag then slows it as usual. Before this, it would stop dead in mid-air while the deck carried on, which looks like being yanked backwards.
- Players get this on their own client, and mobs and items on the server. Server-side players are never touched.
- Code: `DeckTicker.keepMomentumOnLeaving`. Written fresh from the idea in Immersive Vehicles.
- Not compiled, not tested in-game.
