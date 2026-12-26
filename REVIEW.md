# Review: Immersive Vehicles and the immersive suite (Dec 22, 2026)

Branch `claude/project-thread-e5nc2j`, on top of PR #10 (`claude/project-thread-ooraep`, 0138e67). Read alongside
PLAN.md (the stages), HANDOFF.txt (build and the one-sitting in-game test, section A) and AUDIT.md (upstream mods).

## 1. Where it stands

**It compiles.** For the first time the whole mod was built against real Forge here: ForgeGradle 3.0.197, Forge
14.23.5.2860, mappings snapshot_20171003-1.12, Gradle 4.9, Java 8, against an Immersive Library jar built from its
`main` (d9797b4). `./gradlew build` passes with no source changes needed to the code PRs #1 to #10 wrote blind.
**143 headless tests pass** (1 skipped: the real-.rcst-files test needs `RCST_SAMPLES`). A scan of the compiled
classes finds no client-only Minecraft call outside the `client` package, so a dedicated server should load it.
**First run in Minecraft: Dec 26, 2026.** An agent ran a real 1.12.2 server and client (no OptiFine) with all five mods.
Seen working: building a boat and an airship from the wheel, steering with a sword in hand, sailing, turning square and
putting back, chests aboard, guards and cows carried along, a crash and its wreck, a restart mid-voyage, and the server
killed right after a build and right after a put-back (one ship each time, chest intact). Six faults were found and fixed:
the ship vanishing under the helmsman, the wheel lost on a climb, torches blocking a put-back, a hole left in the water, a
torch taking the click meant for the wheel, and a wrong strip of texture on the wheel. Not run: a second player, added
lag, OptiFine, protection mods, and most of HANDOFF section A's steps 19 to 27. The owner's own test is still to come.

| Stage | State | Proven here | Only in game |
|---|---|---|---|
| 1 Walkable platform | built | carry maths, 14 sims | feel: no slide, clip, rubberband |
| 1b Rider sync | built | lag sims, several riders | what other clients see |
| 2 Any block shape | built | shapes, collision boxes | rendering, stairs and slabs underfoot |
| 3 .rcst loader | built | read all 187 RC 1.12 files | folders, blocks from other mods |
| 4 Turning | built | turned collision, carry, rider check | walking through doors at 45° |
| 5 Captain's wheel | built (+ survival build and dock, this pass) | helm motion, flood fill | the click with Immersive Combat loaded |
| 6 Boats float and sway | built | wave formula, keel check | how the sway looks and feels |
| 7 Airships | built | climb, height limits | flying feel |
| 7b Crash and wreck | built | hit speed, strength, wreck placing | the explosion, wreck walkability |
| 8 Saving and safety | built (ledger), chest backups this pass | 40+ crash-point tests | restarts, kills, autosaves on a real disk |

## 2. Built in this pass

1. **Building a ship in survival.** Before, only `/ivdeck` (operators) made a vehicle. Now: build a ship with a
   captain's wheel on it, sneak and right-click the wheel with an empty hand. Every block joined to the wheel face
   to face becomes the ship; the ground, plants, leaves, ice and liquids around it are left out (`assembleSkipBlocks`).
   Anything else touching it comes along: a small jetty or a tree trunk is taken with the ship, and a ship joined to a
   building is refused only once the whole passes `maxAssembleBlocks` (4096) or `maxStructureSize` (32 a side).
   Sneak and right-click the wheel of a stopped ship to put it back as blocks (off a quarter turn it turns square
   first). Both go through the same ledger steps as the commands, and protection mods are asked first by posting a
   Break or Place event for each block (`askProtectionMods`): refused anywhere, nothing changes.
2. **Chests aboard.** Chests, trapped chests and ender chests on a moving structure open with a right-click while it
   moves. No second copy exists to dupe from: the chest's items are the structure's own saved data, one shared
   inventory per chest, written through on every change. Everyone's chest screen is closed before the structure is
   put back, cleared or removed. After a change, the ledger rewrites the structure's crash backup at the moment the
   entity is saved with its chunk, so a crash rebuild holds what that save holds (vanilla's own rule for chests).
   Chests are drawn (closed) by vanilla's chest renderer; before, they were invisible while moving.
3. **Teleports aren't snapped back.** While the server moves a player (ender pearl, `/tp`, Immersive Combat's Shadow
   Step, TQR's town scroll and boss teleporter), the rider check forgets the path so far, so a teleport across a hull
   isn't judged a walk through it. The landing spot is still checked. Before, all of these could be undone.
4. **No mobs spawn inside a hull.** Vanilla's room check only sees a structure square to the world, and Immersive
   Spawning can allow a spawn without it: a `CheckSpawn` refusal at LOWEST now covers turned ships, wrecks and ships
   aground (`noSpawnsInsideStructures`).
5. **The stopgap mob steering leaves other mods' mobs alone.** It drove any mob with a target straight at it, which
   overrode TQR archers' spacing and Immersive Spawning's ambushers. Now vanilla mobs only by default
   (`deckMobSteering`, `steerModdedMobs`).
6. **A crash belongs to the pilot.** The blast's exploder was nobody, so TQR's quest sabotage could credit a stranger
   and villages couldn't blame anyone. It is now the pilot's, through an unspawned primed TNT, so the pilot is still
   hurt like anyone near (vanilla spares the exploder itself).
7. **First-person view tilts with a swaying deck** (`cameraSway` 0.5; 0 keeps it level). PR #9 listed it as not done.
8. **Clicks aboard trace the ship's blocks in order**, so a wheel or chest can't be used through the ship's own wall.

## 3. Known bugs and risks in Vehicles (open)

Most important first.

1. **Run once, by an agent** (section 1). Still unproven with two real players or real lag: the reflection on `floatingTickCount` and
   `targetPos` (names checked against the 1.12 mappings here), the client's rider reports, rendering. The in-game
   list in HANDOFF section A is ordered to find the worst first.
2. **Keyboard use key.** Library ClickClaims sees mouse presses only. A player whose use is bound to a key can build
   a ship (the wheel block takes the normal right-click) but can't take a wheel or open a chest aboard. Needs a
   library change (section 4).
3. **Breaking or placing blocks on a moving ship** isn't possible; you can't change a ship without docking it
   (put it back, change it, build it again). Planned behaviour, not a bug, but players will try.
4. **Other tile-entity blocks** (signs, banners, skulls, beds, furnaces' contents) are kept and put back correctly but
   signs, banners and skulls are invisible while moving, and furnaces, hoppers and the like don't open aboard. Only
   chests and ender chests open.
5. **Lighting aboard is full daylight**, scaled by day and night; torches don't light it and caves don't darken it.
6. **The wheel spins as the ship turns** (since #12, `wheelSpin`): its rim is drawn apart from its post.
7. **No forced chunk loading.** A ship stops at the edge of loaded chunks and waits. With a player aboard the
   player's own chunks keep it moving; an empty drifting boat just stops at the edge. Chosen to keep TPS flat.
8. **Anyone can dock anyone's ship.** No ownership. Fine for a test; a server would want a claim.
9. **NPCs aboard can't path.** Real deck pathfinding isn't built (out of scope by your direction); followers left on
   shore stay there, and TQR's catch-up teleport can't find a spot on a deck.
10. **Mobs riding horses and boats on a deck** are carried through their mount; a mount itself isn't handled.

## 4. How Vehicles fits the suite

All five mods share one toolchain (ForgeGradle 3.0.197, Forge 2860, snapshot_20171003, Gradle 4.9, Java 8) and the
same local library jar pattern. Version strings differ: Library and Vehicles use bare `0.0.0-dev`; Combat and TQR use
`1.12.2-0.0.0-dev`; Immersive Spawning's default branch still says `1.12.2-0.1.0`, against the fixed-dev rule.

### Immersive Library (requests; nothing changed there)

Vehicles **requires** the library (`required-after:immersivelibrary`) for `ClickClaims` (taking the wheel, opening
chests, building from a wheel, so Combat doesn't swing) and `CrowdControl` (a held player can't steer, build, dock
or open chests). Requests:
1. Docs are out of date: ARCHITECTURE.md lists Vehicles as "Forge only", INTEGRATION_TESTS.md says it doesn't use the
   library, DELEGATION.md's input row says Vehicles has no input code. Update all three.
2. Give `ClickClaims` a `VERSION` (or move it under `api`), so Vehicles can report an incompatible library at startup
   as the other APIs do.
3. Key-bound use: a claim path for a use key that isn't a mouse button (risk 2 above).
4. Vehicles' claim and TQR's vampire bite share rank `ABILITY`; load order picks the winner when both apply to the
   same click. Rare (you'd have to aim at a wheel while biting), but a fixed order would be cleaner.
5. Add vehicle checks to INTEGRATION_TESTS.md: the wheel with Combat loaded, a held helmsman, a bite aimed at a wheel.

### Immersive Spawning (requests)

It places mobs on world blocks only and never counts a structure, so it doesn't spawn onto decks. Covered here: the
new spawn refusal keeps its mobs out of hulls, and its ambushers are no longer driven by the stopgap steering.
Remaining requests:
1. Parked groups are brought back at a ground column, not on a deck. Harmless (they come back ashore).
2. Optionally register an `INoGoRegion` filled from structure bounds, if hordes should avoid docked ships too.
3. Move the default branch to `0.0.0-dev`.

### Immersive Combat (read only)

Its click handler honours ClickClaims, so taking the wheel works. Its dashes, lunges and knockback add to motion and
don't fight the deck's carry. Shadow Step's teleport is now safe aboard (risk fixed in section 2.3). One optional
request: Shadow Step picks its spot with `collidesWithAnyBlock`, which can't see a turned ship's blocks, so it can
step into a hull (the rider check then moves you out) or can't land on an airship deck. Using
`world.getCollisionBoxes(player, box)` would let it see square ships.

### ToroQuest Revamped (read only; never changed)

1. Guards following you onto a ship are left behind: their catch-up teleport needs you on the ground and a world
   block to stand on. A request for later, when NPCs aboard are in scope.
2. TQR's province protection strips blocks from a crash with `crashBreaksTerrain=true` (off by default). Good.
3. Building a ship inside a village now posts Break events, which TQR's vandalism and village tracking hear: taking a
   village's blocks counts as taking them. That's intended; say if you'd rather it didn't.
4. TQR's `.rcst` files are inside its jar, so `/ivdeck load` can't find them; copy one into
   `config/immersivevehicles/structures` to load it.

## 5. What's left for completion, in priority order

1. **Your in-game test** (HANDOFF section A). Everything below waits on what it finds.
2. Fix whatever the test finds, in the order of section A.
3. Library: key-bound use (request 3) and ClickClaims VERSION (request 2).
4. Editing a ship while it moves (place and break blocks aboard). Big: needs its own ledger rules.
5. Other tile entities aboard: signs, banners and skulls drawn; furnaces and the like usable.
6. Lighting aboard (block light from torches on the ship).
7. Wheel spin (needs the model split).
8. Sails or engines setting speed (today it's `boatTopSpeed` and `airshipTopSpeed`).
9. Deck pathfinding for NPCs, then TQR followers boarding (out of scope until you say).

## 6. Defaults picked in this pass (each one setting)

| Choice | Default | Setting |
|---|---|---|
| Survival build and dock from the wheel | on, sneak + right-click, empty hand | `assembleFromWheel` |
| Biggest ship from a wheel | 4096 blocks, 32 a side | `maxAssembleBlocks`, `maxStructureSize` |
| What's never taken into a ship | ground, plants, ice | `assembleSkipBlocks` |
| Ask protection mods | yes, Break and Place per block | `askProtectionMods` |
| Chests aboard | open while moving | `chestsAboard` |
| Camera tilt | half the deck's tilt | `cameraSway` |
| Stopgap mob steering | vanilla mobs only | `deckMobSteering`, `steerModdedMobs` |
| Spawns inside hulls | refused | `noSpawnsInsideStructures` |
| Crash blame | the pilot | (code) |
| Wheel answers | a sound; the reason for a refusal goes to the log (#18) | (code) |
| Sway | the gentle default; an airship resting on the ground doesn't sway (23 Dec) | `swayScale` |
| Wheel spin | 6 degrees of wheel for each degree the ship turns | `wheelSpin` |
| Airship crashes | on, at `crashSpeed` | `crashes` |
