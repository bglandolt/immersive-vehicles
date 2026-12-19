# Design: stage 4 (turning) and stage 5 (the captain's wheel)

Written Dec 19, 2026, against branch `claude/project-thread-6qw0u8` at 86f3903 (PR #6: PRs #1, #2, #4 and #5 together).
Design only: nothing here is built. The owner's direction (Dec 19) is that no new features get built until basic moving
decks work in game, so this is preparation for after the PC tests in `HANDOFF.txt`. When building starts, each step below
is its own commit, as the earlier stages were.

What this covers, for each stage: what existing code it touches, the risks to data integrity and multiplayer sync, the
smallest first step, and the in-game tests that would prove it. TPS cost is kept low throughout.

---

## 0. What the code does today (the parts these stages change)

- **Where a structure is** is a pure function of one number. `EntityMovingPlatform.pathTick` goes into
  `PingPongPath.positionAt(tick)`, which gives the origin (the world position of the structure's local corner 0,0,0).
  Server and client compute the same position from the same tick. The server re-sends the tick every 20 ticks
  (`SYNC_TICK`), and position packets are ignored (`setPositionAndRotationDirect` is empty).
- **Collision** is exact because nothing turns. `DeckGeometry` keeps axis-aligned boxes in local space, and world boxes are
  those boxes offset by the origin. `DeckEvents.onCollisionBoxes` hands them to vanilla through `GetCollisionBoxesEvent`,
  so vanilla's own `Entity.move` collides every entity with the deck, except server-side players.
- **Carrying** happens once per tick, at the END of the tick, after every entity moved (`DeckTicker`). `CarrySolver` moves
  riders by the deck's translation `d` and snaps grounded feet to the box top. The client carries its own player; the
  server carries mobs and items.
- **Rider sync** (`MessageRiderSync`, `RemoteRiders`) sends positions in deck-local coordinates, so they land on each
  client's own copy of the deck.
- **The server's player check** (`RiderCheck`, `PlayerDeckCheck`) works in the deck's frame. A client reports which path
  tick its deck was at and where its player stood relative to it (`MessageOwnRider`). The server pairs that with vanilla's
  movement packet by `originAt(tick) + local == position vanilla accepted`, then checks the player against the deck's real
  boxes. Everything rests on the server knowing the deck's position at any recent tick: `originAt(tick)`.
- **The ledger** (`StructureLedger`, `LedgerDriver`, `LedgerRules`) never lets a structure be lost or duplicated. A crash
  rebuild goes to `RebuildSpot`, the position and path tick saved with the entity's chunk. Backups hold blocks, chest
  contents and path.
- **Putting back** (`/ivdeck place`) rounds the origin to a block and places the grid as it is, unrotated.

Stage 4 breaks the "nothing turns" assumption. Stage 5 breaks the "position is a function of the tick" assumption. The
design keeps everything else as it is.

---

## 1. Stage 4: turning (yaw only)

### 1.1 One new idea: a pose

A `Pose` (new, in `core`, pure maths) is an origin plus a yaw. The structure turns about a fixed **pivot**, the centre of
its local footprint (`localBounds` x and z), so turning in place doesn't swing it about a corner.

```
world(p) = origin + pivot + R(yaw) · (p − pivot)        local(w) is the inverse
R(yaw):  x' = x·cos − z·sin,   z' = x·sin + z·cos       (yaw in Minecraft's degrees, StrictMath)
```

That rotation matches Minecraft's own yaw (0 faces +Z, 90 faces −X), so adding the deck's turn `Δ` to a rider's
`rotationYaw` keeps them facing the same way relative to the deck. A unit test checks the two agree: a facing vector
`(−sin φ, cos φ)` rotated by `R(Δ)` equals the facing for `φ + Δ`.

At yaw 0 the formula is exactly today's `origin + p`, so a structure that never turns behaves bit for bit as now.

**Motion stays a function of the tick in stage 4.** `PingPongPath` gains a yaw track: `yawAt(tick)`, a ping-pong between
two angles with the same pauses, or a constant 0 for every path made before. `originAt(tick)` becomes `poseAt(tick)`.
That keeps the 20-tick sync, the client's slew, the rider check and the ledger's path-tick rebuild exactly as they work
now. Steering, where the pose stops being a function of the tick, is stage 5's problem (section 2.4).

**The entity's own position becomes the pivot's world position**, not the corner. Turning in place then never moves the
entity into another chunk, and `canAdvance()` keeps checking only the chunk the entity moves into.

### 1.2 Collision on a turned deck: in the deck's own frame

Vanilla's `Entity.move` only understands boxes square to the world, and `GetCollisionBoxesEvent` can only hand it such
boxes. PLAN.md's spike weighed two options. The choice is **option 1, collide in the deck's own frame**, applied after
vanilla's move. Option 2 (world-square boxes around each turned block) was worked through and rejected: at 45° a
one-block doorway shrinks to 0.59 blocks, narrower than a player (0.6), so doors become walls; and shrinking the boxes
to keep walls the right thickness opens 0.7-block holes in floors that a player falls through.

How option 1 works, with no coremod and no mixin:

1. **Axis-aligned poses keep today's path.** While the yaw is within 0.01° of a quarter turn, the turned boxes are still
   square to the world, so `onCollisionBoxes` hands vanilla the exact boxes as now. A straight-sailing ship lined up
   with the world, and every stage 1 to 3 structure, never touches the new code.
2. **Other poses: vanilla moves the entity without the deck**, against terrain only (`onCollisionBoxes` adds nothing for
   that deck).
3. **Then the deck resolves the move in its own frame.** The entity's own movement this tick is `pos − lastTickPos`
   (the world sets `lastTickPos` before the entity's update, and the carry only ever sets `pos`, so no bookkeeping is
   needed). That displacement and the start position go into the deck's local frame, where every block is square again,
   and a local copy of vanilla's sweep runs against the local boxes: Y, then X, then Z, with vanilla's 0.6 step-up. The
   entity is treated as an upright cylinder, so in the local frame its box is a square of its own width at any yaw.
   The result goes back to world space, with `onGround`, `collidedHorizontally`, `motionY` and `fallDistance` set as
   vanilla would have set them. A grounded mob is `onGround`, so it can jump next tick; a mob walking into a wall is
   `collidedHorizontally`, so its AI jumps or turns as usual.
4. **Terrain stays safe.** The local result is checked once against world blocks (`collidesWithAnyBlock`). If it hits
   (a rider brushing a cliff beside the deck), the entity keeps vanilla's terrain-only result, lifted onto the deck if
   that left it in the floor. Rare, and never worse than today.

The local sweep is the movement code `DeckSimulationTest.Body` already uses (`Box.calculateY/X/ZOffset`), moved into
`core` as `LocalMove` with step-up added, so the same code runs in the game and in the headless tests.

**When each side resolves:**

| Who | Where | When |
|---|---|---|
| Mobs, items, XP orbs | server, `DeckTicker` | END of the world tick, before the deck turns: resolve, then carry |
| The local player | client, `ClientDeckEvents.onPlayerTick` | PlayerTickEvent END, **before** the report and before vanilla sends the movement packet, so the server never sees a position that sank into the floor |
| Server-side players | server | never moved; only checked (1.5) |

### 1.3 Carrying riders through a turn

The carry becomes a rigid move in the deck's frame: `newWorld = poseNew.world(poseOld.local(rider))`. `CarrySolver`'s
rules (grounded, airborne, pushed, sunk, unstick) stay as they are but work on local coordinates, so a grounded rider's
local feet don't change at all and nobody drifts.

- **Facing:** riders' `rotationYaw` (and `rotationYawHead`, `renderYawOffset` for mobs) gain the deck's `Δ`. Only
  `rotationYaw`, not `prevRotationYaw`, so the camera turns smoothly between ticks instead of stepping 20 times a second.
  Mouse turning keeps working because it moves both fields together.
- **Smoothness:** rendering moves riders in straight lines between ticks while the deck turns on an arc. At a radius of 16
  blocks and 1° a tick, the gap is under a thousandth of a block.
- **Leaving the deck** keeps momentum as now, using the velocity of the deck at the rider's spot (turning included), so
  someone stepping off a spinning edge flies off sideways the way they'd expect.
- **Pushed entities** (standing beside the deck as a turning hull swings into them) are pushed out horizontally along the
  shallowest way out in the local frame. The turn-rate cap (1.4) keeps the hull's edge under a block a tick, so a push
  always gets them clear.

### 1.4 Hitting terrain while turning

`TerrainCollision.check` takes a pose pair instead of an origin pair.

- **Which boxes to test:** for a turn, every box with an open neighbour on any horizontal side (the hull's outline, cached
  like `leadingBoxes`). For a straight move, the leading boxes as now.
- **The test** is exact, not world-square: a turned block against a world block is two boxes in the xz plane, one turned,
  tested on four axes (separating axes), plus the y overlap. Deck against deck is the same test.
- **No tunnelling:** a turn may move the hull's far edge at most 0.8 blocks a tick, so a one-block box can't skip over a
  thin fence post. That caps the turn rate by size: 0.8 / (largest pivot-to-corner distance) radians a tick, about 2° a
  tick for a 32 by 32 ship and much faster for a small one.
- **Riders:** each carried rider's box at its new spot must not newly hit terrain or another structure, as now.
- **Blocked turns** reverse the yaw track with the existing `Gate` (turn back, wait when blocked both ways).

### 1.5 Rider sync and the server's player check

- `MessageRiderSync` and `MessageOwnRider` already carry deck-local positions. They now mean local in the turned frame:
  the client places others with `pose.world(local)`, and reports `pose.local(self)`. Message formats don't change.
- `RiderCheck.Deck.originAt(tick)` becomes `poseAt(tick)`. Pairing is `poseAt(tick).world(local) == vanilla's
  position`. The check itself (`PlayerDeckCheck`) already works in local coordinates; the player's box there is the
  square of the cylinder, as in 1.2. `isNear` and corrections use the pose.
- Facing of other riders arrives through vanilla's own packets, about half a ping late: at 1° a tick and 100 ms, 2° off.
  Not worth a field yet; if it shows, a local yaw byte goes into `MessageRiderSync`.

### 1.6 Ledger, backups and chunk saving

The ledger's rules (`LedgerRules`, `LedgerDriver`) don't change: they are about who owns the blocks, not where they
are. Only the Minecraft side changes.

- **Entity save:** the path gains its yaw track (two angles, or none). Yaw itself needs no field in stage 4, since it
  comes from the path tick.
- **`RebuildSpot`** gains `yaw` next to x, y, z and path tick, saved in the ledger entry. Stage 4 only uses it in the
  rebuild's log line; stage 5 needs it (2.6).
- **Chunks:** the entity's chunk is its pivot's chunk (1.1). The hull may cover other chunks, as today; the terrain check
  reports UNLOADED for any turned box over an unloaded column, so the server holds the turn at the edge of the loaded
  area rather than turning into it.

### 1.7 Putting a turned structure back

Blocks can only go back square to the world.

- **Default:** `/ivdeck place` first turns the structure to the nearest quarter turn (at most 45°, at its normal turn
  rate, riders carried), then places it. Until that turn exists, place refuses unless the yaw is within 0.5° of a quarter
  turn, and says how far off it is.
- **Placing at a quarter turn** places a rotated copy: the grid turned by 90°, 180° or 270°, each block state through
  `IBlockState.withRotation(Rotation)`, each tile entity's data through `TileEntity.rotate(Rotation)` after it's read
  (chest contents don't depend on facing and stay as they are).
- **Data integrity:** the rotated copy is made once, before anything changes, and **written as the backup before the
  ledger says PLACED** (the same order `LedgerDriver.place` uses now). Every repair after a crash (`checkPlaced`,
  `fillMissing`, `removeMatching`) then reads the same rotated blocks the world got, so a half-saved place is repaired to
  the right shape, never to an unrotated copy. The ledger entry gains `Rot` (0 to 3) for the log.
- Structures holding blocks from a mod that isn't installed already can't be placed (`hiddenCount`); a rotated place keeps
  that rule, since those blocks can't be rotated either.
- Riders aboard are moved by the same rotation and rounding, as `place` moves them by the rounding now.

### 1.8 Rendering

`RenderMovingPlatform.doRender` adds one turn about the pivot: translate to the pivot, `GlStateManager.rotate(−yaw,
0, 1, 0)` (GL turns the other way to Minecraft's yaw; to confirm on the first render with an arrow-shaped test structure),
translate back. The yaw is interpolated with `partialTicks` from the previous tick's yaw. The display lists don't change,
so the cost per frame stays two draw calls.

### 1.9 TPS cost

- A structure at a quarter turn (including every structure that never turns): one extra comparison a tick.
- A turned structure: the local sweep for each entity in its query box (a few boxes each, through the column index),
  plus the exact terrain test on the hull outline when it turns. No new entity queries: `carryAll` already makes the one
  query per deck per tick.
- No new packets.

### 1.10 Code it touches

| File | Change |
|---|---|
| `core/Pose` (new), `core/Vec3` | the transform, StrictMath, tests |
| `core/PingPongPath` | `yawAt(tick)`, `reverseTick` covers the yaw track |
| `core/DeckGeometry` | `worldBounds(Pose)` (bounds of the turned box), local queries, hull-outline cache, pivot |
| `core/CarrySolver` | works in local coordinates; returns a pose-to-pose move; yaw delta |
| `core/LocalMove` (new, from `DeckSimulationTest.Body`) | vanilla's sweep and step-up, in the deck's frame |
| `core/TerrainCollision` | pose pair; turned-box test; outline for turns; turn-rate cap |
| `core/RiderCheck`, `core/PlayerDeckCheck`, `core/RebuildSpot` | `poseAt(tick)`; yaw in the spot |
| `deck/DeckEvents` | `onCollisionBoxes` only for quarter-turn poses; the mob stopgap steering uses the local frame |
| `deck/DeckTicker` | resolve-then-carry; yaw on riders |
| `deck/RiderSyncServer`, `client/ClientRiderSync`, `client/ClientDeckEvents` | pose instead of origin; the local player's resolve |
| `entity/EntityMovingPlatform` | yaw, prev yaw, pivot position, `poseAt` |
| `client/RenderMovingPlatform` | one rotate |
| `structure/BlockStructure`, `structure/StructureLedger`, `command/CommandDeck` | rotated copy for place; `Rot`; place rules; a test spawn that swings |

### 1.11 Risks

| Risk | What could go wrong | How the design handles it |
|---|---|---|
| Fall-through at a turn | A rider sinks while the deck passes from a quarter turn (vanilla's boxes) to an angle (local resolve) | Both are exact at the boundary, so they agree; a headless test sweeps the yaw through every quarter turn with bodies walking and jumping, as `DeckSimulationTest` does for translation |
| Server and client disagree on a pose | Rubberbanding when the client reports a frame the server computes differently | Same `poseAt(tick)` code on both sides, StrictMath (bit-identical on every JVM) |
| Honest players corrected | The server checks a different player shape from the one the client collided with | Both use the same shape: a square of the player's width in the deck's frame (the cylinder of 1.2), so a position the client's resolve allowed passes the check; RiderSimTest gets a turning deck |
| Place after a crash | A half-saved rotated place repaired to the wrong shape | Rotated copy is the backup before PLACED; CrashRecoveryTest gets a rotated place at every crash point |
| Turning into unloaded chunks | A hull half in an unloaded chunk | Terrain check returns UNLOADED; the turn waits |
| A rider brushed into a cliff | The local result enters terrain | One terrain check after the resolve; falls back to vanilla's result |

### 1.12 Smallest first step

**4a, no visible change:** add `Pose` with yaw fixed at 0 and pass it everywhere an origin goes today (`poseAt`,
`world`, `local`). Every existing test must pass unchanged. This is pure plumbing and can be reviewed on its own.

**4b, the first turn:** a structure that stays where it is and swings its yaw 0 → 90 → 0 on the path machinery
(`/ivdeck spawn swing`), with the local resolve, the rigid carry, the turned render, and place allowed only at a quarter
turn. That one test structure exercises every part of stage 4 except moving while turning.

**4c:** paths that move and turn at once, turned-box terrain checks against other structures, and place turning to the
nearest quarter by itself.

### 1.13 In-game tests that would prove it

Run on the PC, two players (one on a second client) plus a guard, as stage 1's tests.

- **T4-1 Standing through a swing:** stand still, then walk and jump on a swinging 7 by 7 deck for a full minute. Nobody
  slides, sinks or falls; the view turns smoothly with the deck.
- **T4-2 At 45°:** walk through a one-block doorway in a wall on the deck while it's held at 45°. It's passable, and the
  walls feel as thick as at 0°.
- **T4-3 Stairs and slabs at an angle:** walk up deck stairs and slabs mid-swing; the step-up works as on the ground.
- **T4-4 Mobs aboard:** a zombie and a guard on the deck through ten swings, at the edges too: none falls through or gets
  stuck in a wall. Items dropped on the deck stay on it.
- **T4-5 Second player's view:** the other client sees each rider fixed to the deck through the swing.
- **T4-6 Against terrain:** swing a long deck so its end meets a wall; it turns back, and a rider at that end isn't pushed
  into the wall.
- **T4-7 Pushed off the edge:** stand on the ground where the swinging hull passes; you're pushed aside, not swallowed.
- **T4-8 Place at a quarter turn:** place at 90° with a chest (items in it), a door, a bed and stairs aboard. Every block
  faces the right way, the chest keeps its items, nothing is left behind or copied.
- **T4-9 Crash during place:** as the existing crash tests (`HANDOFF.txt`, section 5), with a 90° place: kill the server
  during the place, restart, and the structure is whole once, rotated correctly.
- **T4-10 Restart mid-swing:** save and quit mid-swing, reload: it carries on from the same angle with riders where they
  stood.
- **T4-11 Dedicated server with allow-flight off:** nobody is kicked for flying while standing on a turning deck.
- **T4-12 TPS:** `/forge tps` with a 32 by 32 structure swinging and five mobs aboard, against the same structure standing
  still.

---

## 2. Stage 5: the captain's wheel

From the owner (Dec 17): one captain's wheel block for every vehicle, placed as part of the structure; right-click to
take it, sneak or right-click again to let go; movement keys steer and set speed; the player stays standing, not seated;
several wheels: whichever is held; the wheel spins as it steers.

### 2.1 The block

- `BlockCaptainsWheel`, a horizontal-facing block with an item. It does nothing in the world; it matters only once it's
  part of a structure (assembled, or in a `.rcst` file). A structure is steerable if its grid holds at least one.
- Its facing says which way the vehicle's bow is: forward for the helm is the wheel's facing, turned with the deck. A ship
  built facing any way steers the right way round.
- **Look:** a block model made from vanilla textures (spruce planks, a log end), no new texture (decision 3 below).
- **Spinning** (later step): the renderer leaves wheel blocks out of the display lists and draws them each frame, turned
  by the helm's steering angle. A handful of blocks, so no measurable cost.

### 2.2 Taking the wheel: clicking a block on a moving structure

Nothing on a structure can be clicked today: its blocks aren't world blocks, and the entity isn't collidable. The wheel
needs that, and the same piece later gives chests and doors aboard.

1. **Client ray trace:** on a use-button press, trace the player's look (reach 4.5) in the deck's local frame against the
   deck's boxes. The nearest hit block, if closer than whatever vanilla's `objectMouseOver` hit, is the target.
2. **Claim the press** if the target is a wheel, through Immersive Library's `ClickClaims` (rank `ABILITY`). Immersive
   Combat cancels every right-click it handles and replays vanilla's use against `objectMouseOver`, which never sees the
   structure; it leaves claimed presses alone. Without the claim the click would become an off-hand swing. This is the
   reason stage 5 needs the library (decision 1).
3. **Message** `MessageHelm.take(deckId, localWheelPos)` to the server.
4. **Server checks** before anything changes: the deck exists and is verified; the local block there is a wheel; the
   player's eyes, in the deck's current local frame, are within reach of it (with the same lag slack as the rider check);
   the player is supported by this deck (`RiderCheck.recentlySupported`); nobody else holds a wheel on it. Then it records
   the helmsman: player id and wheel position. Nothing is sent back as text; the helmsman's client learns it from the
   entity's synced data (helmsman entity id), and the wheel spins.

### 2.3 Steering input

- While the client's player holds a wheel, `InputUpdateEvent` reads `moveForward`, `moveStrafe`, jump and sneak, and then
  zeroes them, so the keys steer instead of walking. The player stays standing and is carried like any rider; mouse look
  stays free.
- Sneak lets go (owner's rule). Right-clicking the wheel again lets go.
- The client sends one byte of input (forward, back, left, right, up, down bits) **on change and every 5 ticks**, with a
  sequence number. The server keeps the newest; input older than 10 ticks counts as neutral, so a lagging or vanished
  client never leaves a ship under full helm.
- **The server alone moves the ship** from that input. The helmsman's own client doesn't predict the ship: predicting it
  wrongly is exactly what made rubberbanding. A ship's helm answering about half a ping later is hidden by its weight.

### 2.4 Motion: from a path to a helm

Steered motion is not a function of the tick, so the pose has to be sent, and the server has to remember recent poses for
the rider check.

- **A motion source per structure:** `PathMotion` (today's `PingPongPath`, poses from the tick) or `HelmMotion`
  (steered). The entity keeps its monotonic tick for both; `poseAt(tick)` asks the motion source.
- **HelmMotion on the server**, each tick: speed and turn rate move toward what the input asks (forward accelerates to the
  structure's top speed; back brakes, then reverses at a third; no key lets drag slow it), the yaw turns by the turn rate
  (capped by size, 1.4), and the origin moves along the bow. Then the same terrain check as every other structure: if the
  step is blocked, speed and turn rate go to 0. It stops when it hits land, as PLAN.md says, with no bounce.
- **Top speed:** a fixed setting per structure in the first version (config default, say 0.15 blocks a tick, about a
  vanilla boat). Sails or engine blocks that set it come after the wheel works.
- **Pose history:** the server keeps its last 64 poses in a ring, indexed by tick (the rider check accepts reports up to
  40 ticks old, plus the clients' two-tick buffer). `RiderCheck` reads `poseAt(tick)` from
  it for the client's reported tick, exactly as it reads `originAt` from the path now. A tick outside the ring is a
  stale report, dropped as today.
- **Sync:** while the pose changes, the server sends `MessageDeckPose(deckId, tick, x, y, z, yaw, speed, turnRate)`
  (about 40 bytes) every tick to players within 128 blocks; a still ship sends nothing. Clients **play poses back two
  ticks behind the newest they hold** (a jitter buffer), so a client's pose at tick T is the server's pose at T,
  exactly, and the pairing in the rider check stays exact. If the buffer runs dry (a lag spike), the client goes on from
  the last pose with its speed and turn rate, and its reports say so (`extrapolatedFrom`), so the server recomputes the
  same guess with the same StrictMath code instead of correcting the player.
- Everything a client sees is therefore about half a ping plus two ticks behind the server, the same for the deck and
  for everyone on it. That is the rule that keeps riders steady: all of a client's frame comes from one server moment.

### 2.5 Letting go

The helm is released when any of these happens: sneak; right-click on the held wheel; the helmsman is more than 3 blocks
from the wheel in the local frame (knocked away), or no longer supported by the deck for 20 ticks; death; logging out;
changing dimension; the structure being placed, removed or rebuilt; the wheel's block no longer a wheel. On release the
input is neutral: the ship coasts and drag stops it.

### 2.6 Saving and the ledger

- A steered structure saves its pose (`x, y, z, yaw`) and its tick; speed, turn rate and helmsman are not saved. After a
  restart it is where it was, still, with nobody at the wheel.
- `RebuildSpot` already holds x, y, z and the tick, saved with the entity's chunk; it gains yaw (1.6). A crash rebuild of a
  steered structure goes to that pose, where its riders were saved, exactly as a path structure does now. The ledger's
  rules are unchanged.
- Backups gain the motion kind and pose. A path structure loaded from a backup stays a path structure.
- Chunk loading while crewed is stage 8. Until then the helmsman's own view keeps the chunks around the ship loaded, and a
  hull reaching an unloaded column stops (UNLOADED), as any structure does now.

### 2.7 TPS and network cost

- Server: a few multiplications a tick per steered structure, plus the terrain check every structure already makes.
- Network: one 40-byte pose packet a tick per moving steered structure, only to players within 128 blocks, plus one input
  byte at most every tick from the helmsman. Rider sync as now.

### 2.8 Code it touches

| File | Change |
|---|---|
| `block/BlockCaptainsWheel` (new), registration, model JSON | the block and item |
| `core/HelmMotion`, `core/PoseHistory` (new, pure) | steering maths, the ring; headless tests |
| `entity/EntityMovingPlatform` | motion source; helmsman id as synced data; pose save |
| `net/MessageHelm`, `net/MessageDeckPose` (new) | take, release, input; pose stream |
| `client/` | structure ray trace, the `ClickClaims` claimant, `InputUpdateEvent`, the pose buffer; later the wheel spin |
| `core/RiderCheck`, `deck/RiderSyncServer`, `net/MessageOwnRider` | `poseAt` from history; `extrapolatedFrom` |
| `deck/DeckTicker`, `core/TerrainCollision` | a blocked helm stops instead of reversing |
| `structure/StructureLedger`, `core/RebuildSpot` | pose in the backup and the spot |
| `build.gradle`, `mcmod.info` | the library dependency, if the owner agrees (decision 1) |

### 2.9 Risks

| Risk | What could go wrong | How the design handles it |
|---|---|---|
| Rubberbanding returns | The server can't pair a client's report with a pose it knows | Clients only use server poses or a recomputable guess, labelled by tick |
| Runaway ship | The helmsman disconnects or lags with a key down | Input older than 10 ticks is neutral; release rules in 2.5 |
| A helm taken from afar | A modified client sends `take` for any deck | Reach, support and wheel checks on the server, in its own frame |
| Two helmsmen | Two players take two wheels | One helmsman per structure, checked on the server |
| The click goes to Immersive Combat | IC's right-click handling swallows it | `ClickClaims` |
| Lost after a crash | A steered ship rebuilt at the wrong place | Pose in `RebuildSpot`, saved with the chunk, as the path tick is now |
| Sailing into the unloaded edge | The hull reaches an unloaded chunk | UNLOADED stops it, as every structure today |

### 2.10 Smallest first step

**5a, the wheel without steering:** the block, the structure ray trace, the claim, `take` and every release rule, on a
path structure (a still one is enough). The helmsman's keys stop walking, and nothing else happens. This proves
clicking a structure's block, the server's checks and the input capture before any motion changes. It doesn't depend
on stage 4.

**5b, steering on rails:** `HelmMotion`, the pose history and the pose stream on a structure that can only go forward and
back (no turning), so the new sync can be tested without stage 4.

**5c, steering:** turning with the stage 4 pose, the wheel's spin.

### 2.11 In-game tests that would prove it

- **T5-1 Take and let go:** right-click a wheel on a still structure with Immersive Combat installed and a sword in the
  off hand: you take the wheel, no swing happens. Sneak lets go; right-clicking again lets go.
- **T5-2 Keys steer, not walk:** at the wheel, W and S don't walk you off it; mouse look is free; you stay standing.
- **T5-3 Second player:** another player can't take the wheel while you hold it.
- **T5-4 Reach:** from four blocks away, or from the ground beside the ship, the wheel can't be taken.
- **T5-5 Sailing:** sail forward, brake, reverse and coast on a flat route; riders stay put on both clients.
- **T5-6 Turning:** steer a full circle; riders and the helmsman turn with the ship, nobody slides.
- **T5-7 Landfall:** sail into a shore; the ship stops at contact, nobody aboard is pushed into the terrain.
- **T5-8 Lag:** a second client with 300 ms of added latency rides along and walks the deck while you steer: no
  corrections, no rubberbanding (the server log warns after 5 corrections of one player in 10 seconds).
- **T5-9 Disconnect at the helm:** quit while holding W; the ship coasts to a stop.
- **T5-10 Restart:** save and quit mid-voyage; it reloads where it was, stopped, nobody at the helm.
- **T5-11 Crash mid-voyage:** kill the server while sailing with a chest and a guard aboard; after restart there is one
  ship, where it was last saved, with the guard and the chest's items.
- **T5-12 Several wheels:** a ship with two wheels steers from either, never both at once.
- **T5-13 TPS and traffic:** `/forge tps` and network use with two ships sailing and five players aboard.

---

## 3. Decisions for the owner

Each has a default this design uses until the owner says otherwise.

1. **Immersive Vehicles depends on Immersive Library** (PLAN.md decision 7, still open). Needed so a right-click on the
   wheel isn't taken by Immersive Combat; it goes through the library's `ClickClaims`. Default: yes, a required
   dependency, from stage 5a on. The alternative is a key of its own to take the wheel instead of a right-click. If yes,
   it gets a row on the library's board before the build.
2. **Putting back a turned ship.** Default: `place` turns it to the nearest quarter turn first, then places it. The
   alternative is refusing until the helmsman lines it up by hand.
3. **The wheel's look.** Default: a model made from vanilla textures, no new art.
4. **How the helm feels.** Default: like a vanilla boat: hold W to speed up, S to brake and reverse, let go and it
   drifts to a stop. The alternative is a throttle that stays where it's set, so the helmsman can let go of the keys.

## 4. Not in this design

Deck-local pathfinding and NPC combat aboard (the owner's caution of Dec 19: not before decks work in game; the
stopgap mob steering only gains the local frame), sails and engines, floating and rocking (stage 6), blimps and
crashing (stage 7), chunk loading while crewed (stage 8), and clicking chests and doors aboard (the ray trace in 2.2 makes
it possible later).
