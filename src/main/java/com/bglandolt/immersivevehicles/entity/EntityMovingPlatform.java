package com.bglandolt.immersivevehicles.entity;

import com.bglandolt.immersivevehicles.IVConfig;
import com.bglandolt.immersivevehicles.ImmersiveVehicles;
import com.bglandolt.immersivevehicles.core.DeckGeometry;
import com.bglandolt.immersivevehicles.core.Box;
import com.bglandolt.immersivevehicles.core.HelmMotion;
import com.bglandolt.immersivevehicles.core.PingPongPath;
import com.bglandolt.immersivevehicles.core.PoseCarry;
import com.bglandolt.immersivevehicles.core.PoseHistory;
import com.bglandolt.immersivevehicles.core.RebuildSpot;
import com.bglandolt.immersivevehicles.core.RiderCheck;
import com.bglandolt.immersivevehicles.core.Pose;
import com.bglandolt.immersivevehicles.core.TerrainCollision;
import com.bglandolt.immersivevehicles.core.Vec3;
import com.bglandolt.immersivevehicles.deck.DeckRegistry;
import com.bglandolt.immersivevehicles.deck.McBox;
import com.bglandolt.immersivevehicles.deck.McTerrain;
import com.bglandolt.immersivevehicles.deck.RiderSyncServer;
import com.bglandolt.immersivevehicles.structure.BlockStructure;
import com.bglandolt.immersivevehicles.structure.StructureLedger;
import io.netty.buffer.ByteBuf;
import net.minecraft.block.Block;
import net.minecraft.entity.Entity;
import net.minecraft.entity.EntityLivingBase;
import net.minecraft.entity.player.EntityPlayerMP;
import net.minecraft.init.Blocks;
import net.minecraft.nbt.NBTTagCompound;
import net.minecraft.network.datasync.DataParameter;
import net.minecraft.network.datasync.DataSerializers;
import net.minecraft.network.datasync.EntityDataManager;
import net.minecraft.util.DamageSource;
import net.minecraft.util.math.AxisAlignedBB;
import net.minecraft.util.math.MathHelper;
import net.minecraft.world.World;
import net.minecraft.util.ClassInheritanceMultiMap;
import net.minecraft.world.chunk.Chunk;
import net.minecraftforge.common.util.ITeleporter;
import net.minecraftforge.fml.common.network.ByteBufUtils;
import net.minecraftforge.fml.common.registry.IEntityAdditionalSpawnData;
import net.minecraftforge.fml.relauncher.Side;
import net.minecraftforge.fml.relauncher.SideOnly;

import javax.annotation.Nullable;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.HashSet;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

/**
 * A moving structure: any block layout ({@link BlockStructure}, stage 2), stage 1's 5x5 oak floor
 * by default, travelling back and forth on a {@link PingPongPath} (or standing still).
 *
 * Deliberately extends {@link Entity}, not EntityBoat (MovingWorld's choice), so it carries none of
 * the boat's single-rider, water and damage behaviour.
 *
 * Position is never sent as position packets: both sides compute it from {@link #pathTick}, which
 * the server re-syncs every second. Movement and carrying happen in {@link
 * com.bglandolt.immersivevehicles.deck.DeckTicker} at the END of the tick, after every entity has
 * moved, so riders always collide with where the deck was at the start of the tick and the carry is
 * applied once. onUpdate only marks the deck as alive.
 */
public class EntityMovingPlatform extends Entity implements IEntityAdditionalSpawnData {

    private static final DataParameter<Integer> SYNC_TICK =
            EntityDataManager.createKey(EntityMovingPlatform.class, DataSerializers.VARINT);
    /** Entity id of the player at the wheel, -1 if nobody (stage 5). */
    private static final DataParameter<Integer> HELMSMAN =
            EntityDataManager.createKey(EntityMovingPlatform.class, DataSerializers.VARINT);
    /** Wrecked by a hard crash (stage 7b): can't be steered any more. Saved. */
    private static final DataParameter<Boolean> WRECKED =
            EntityDataManager.createKey(EntityMovingPlatform.class, DataSerializers.BOOLEAN);
    /** The server's verdict on whether it flies: its liftBlocks and liftShare decide, not each client's config. */
    private static final DataParameter<Boolean> AIRSHIP =
            EntityDataManager.createKey(EntityMovingPlatform.class, DataSerializers.BOOLEAN);

    /** How often (ticks) the server re-sends its path tick. */
    private static final int SYNC_INTERVAL = 20;

    /** A structure on a path; null for a steered one (it has a {@link #helm} instead). */
    @Nullable private PingPongPath path;
    /**
     * The structure's own tick. On a path it gives the position; on a steered structure it only
     * counts up, and names the poses in the helm's history.
     */
    private long pathTick;
    /** Stage 5: a structure with a captain's wheel is steered from it instead of following a path. */
    @Nullable private Helm helm;
    /** Which way the structure faces now, degrees (stage 4); prevYaw is last tick's, for drawing. */
    private double yaw, prevYaw;
    private BlockStructure structure = BlockStructure.flat(5, 5, Blocks.PLANKS.getDefaultState());
    private DeckGeometry geometry = DeckGeometry.flatFloor(5, 5);

    /** Set by onUpdate, consumed by DeckTicker: the world updated this deck this tick. */
    public boolean updatedThisTick;
    /** Ticks since the world last updated this deck; DeckRegistry drops it when this grows. */
    public int ticksSinceWorldUpdate;
    /** Entity ids carried last tick (grounded or airborne over the deck). */
    public Set<Integer> attached = new HashSet<>();
    /** Server only: what the server knows about each player on or near this deck (RiderSyncServer). */
    public final Map<Integer, com.bglandolt.immersivevehicles.core.RiderCheck.State> riders = new HashMap<>();
    /** Server only: whether the last rider sync had anyone in it. */
    public boolean hadRidersLastSync;

    // Ledger (review item 3, StructureLedger). Saved: IVLedgerId, IVGen, IVAge.
    /** Server ticks this structure has run, all copies counted (a rebuild continues the count). Never goes down. */
    private long age;
    /** Raised each time the ledger rebuilds this structure from its backup. */
    private int ledgerGen;
    /** Id of the ledger file that knows this structure; null for structures from before the ledger. */
    @Nullable private String ledgerId;
    /** Passed the ledger's check on its first server tick. Clients: always. */
    private boolean verified;
    /** Set just before this mod removes the structure, so setDead can tell it from /kill and the like. */
    private boolean removedByUs;
    /** Blocks that couldn't be read (a removed mod): kept as they were, the structure stays inert. */
    @Nullable private NBTTagCompound unreadable;
    private boolean warnedUnreadable;

    public EntityMovingPlatform(World world) {
        super(world);
        this.noClip = true;
        this.ignoreFrustumCheck = true;
        this.setSize(5.0F, 1.0F);
    }

    /** The structure must have collision (see {@link BlockStructure#buildGeometry}); geometry is its result. */
    public EntityMovingPlatform(World world, PingPongPath path, BlockStructure structure, DeckGeometry geometry) {
        this(world);
        this.path = path;
        this.structure = structure;
        this.geometry = geometry;
        this.pathTick = 0;
        Vec3 p = path.positionAt(0);
        this.yaw = this.prevYaw = path.yawAt(0);
        if (!Helm.wheels(structure).isEmpty()) {
            // Stage 5: it has a captain's wheel, so it is steered from it, starting still where it was made.
            this.path = null;
            this.yaw = this.prevYaw = 0;
            this.helm = new Helm(structure);
        }
        setPosition(p.x, p.y, p.z);
        snapRenderPositions();
        if (helm != null) helm.history.put(pathTick, getPose());
    }

    // ------------------------------------------------------------------ accessors

    public DeckGeometry getGeometry() { return geometry; }

    public BlockStructure getStructure() { return structure; }

    public Vec3 getOrigin() { return McBox.pos(this); }

    /** The middle of the structure's block footprint, deck-local: what it turns about. */
    public Vec3 getPivot() { return Pose.pivotFor(structure.sizeX(), structure.sizeZ()); }

    /** Where the structure is now and which way it faces. */
    public Pose getPose() { return new Pose(getOrigin(), yaw, getPivot()); }

    public double getYaw() { return yaw; }

    /** Last tick's facing: drawing turns smoothly from it to {@link #getYaw}. */
    public double getPrevYaw() { return prevYaw; }

    /**
     * Where the structure is, and which way it faces, at a tick: from its path, or for a steered
     * structure from the poses it held recently (the latest one at or before the tick).
     */
    public Pose poseAt(long tick) {
        long t = Math.max(0, tick);
        if (helm != null) {
            Pose p = helm.history.at(t);
            return p != null ? p : getPose();
        }
        return new Pose(path.positionAt(t), path.yawAt(t), getPivot());
    }

    /** Steered from a captain's wheel (stage 5), not following a path. */
    public boolean isSteered() { return helm != null; }

    @Nullable
    public Helm getHelm() { return helm; }

    /** Entity id of the player at the wheel, or -1. */
    public int getHelmsmanId() { return dataManager.get(HELMSMAN); }

    // ------------------------------------------------------------------ floating (stage 6)

    /** Water under the hull, checked every {@link #AFLOAT_INTERVAL} ticks on both sides. */
    private boolean afloat;
    /** An airship resting on solid ground under its hull (checked with afloat): it doesn't sway there. */
    private boolean grounded;
    /** How much of its sway shows, 0-1, last tick and now: eased in and out, so a landing or lift-off doesn't jump. */
    private float swayWeight, prevSwayWeight;
    /** Ticks for the sway to ease fully in or out. */
    private static final int SWAY_EASE_TICKS = 20;
    private boolean swayWeighed;
    private long afloatCheckedAt = Long.MIN_VALUE / 2;
    /** How often (ticks) a steered structure looks for water under its hull. */
    private static final int AFLOAT_INTERVAL = 10;
    /** Deck-local points along the bottom of the hull where it looks for water (up to 16). */
    @Nullable private List<Vec3> keelPoints;

    /**
     * A steered structure with water at or just under the bottom of its hull (stage 6): a boat that
     * floats, sways on the waves and answers the wheel. A boat out of the water (assembled on land,
     * or run aground) stays where it is; the wheel moves it only afloat. Read from the world's own
     * blocks on each side, so no packets.
     */
    public boolean isAfloat() { return afloat; }

    /** Sways as it is drawn: a boat afloat, or an airship (stage 7) off the ground. Not a wreck. */
    public boolean isRocking() {
        return helm != null && !isWrecked() && (afloat || (isAirship() && !grounded));
    }

    /** Any sway showing now, while it eases in or out too: what drawing and the riders' view go by. */
    public boolean isSwaying() {
        return helm != null && (swayWeight > 0 || prevSwayWeight > 0);
    }

    private void updateSwayWeight() {
        float target = isRocking() ? 1.0F : 0.0F;
        if (!swayWeighed) {
            // Its first tick here (spawned, or come into view): as it is, with no easing in.
            swayWeighed = true;
            swayWeight = prevSwayWeight = target;
            return;
        }
        prevSwayWeight = swayWeight;
        float step = 1.0F / SWAY_EASE_TICKS;
        swayWeight = swayWeight < target ? Math.min(target, swayWeight + step) : Math.max(target, swayWeight - step);
    }

    /** Whether it has enough lift blocks to fly, worked out once per set of blocks. */
    @Nullable private Boolean airship;
    @Nullable private BlockStructure airshipOf;

    /**
     * An airship (stage 7): a steered structure whose lift blocks (a balloon: wool by default,
     * {@code liftBlocks} in the config) make up at least {@code liftShare} of its blocks. It floats
     * in the air where it is, holds its height, and is flown from the same captain's wheel as a
     * boat, with up and down too. Anything else steered is a boat.
     */
    public boolean isAirship() {
        if (helm == null) return false;
        if (world != null && world.isRemote) return dataManager.get(AIRSHIP); // drawn as the server flies it
        if (airship == null || airshipOf != structure) {
            airshipOf = structure;
            airship = countLift(structure) >= Math.max(1, IVConfig.liftShare * structure.blockCount());
            dataManager.set(AIRSHIP, airship);
        }
        return airship;
    }

    private static int countLift(BlockStructure s) {
        java.util.Set<String> names = new java.util.HashSet<>(java.util.Arrays.asList(IVConfig.liftBlocks));
        int n = 0;
        for (int y = 0; y < s.sizeY(); y++)
            for (int z = 0; z < s.sizeZ(); z++)
                for (int x = 0; x < s.sizeX(); x++) {
                    net.minecraft.block.state.IBlockState st = s.getState(x, y, z);
                    if (st.getBlock() == Blocks.AIR || st.getBlock().getRegistryName() == null) continue;
                    if (names.contains(st.getBlock().getRegistryName().toString())) n++;
                }
        return n;
    }

    private void updateAfloat() {
        long now = world.getTotalWorldTime();
        if (now - afloatCheckedAt < AFLOAT_INTERVAL) return;
        afloatCheckedAt = now;
        if (keelPoints == null) keelPoints = keelPoints(geometry);
        Pose pose = getPose();
        net.minecraft.util.math.BlockPos.MutableBlockPos p = new net.minecraft.util.math.BlockPos.MutableBlockPos();
        boolean found = false, ground = false;
        boolean air = isAirship();
        for (Vec3 l : keelPoints) {
            Vec3 w = pose.world(l);
            int bx = MathHelper.floor(w.x), by = MathHelper.floor(w.y), bz = MathHelper.floor(w.z);
            if (!world.isBlockLoaded(p.setPos(bx, by, bz))) continue;
            for (int dy = 0; dy >= -1 && !found; dy--) {
                p.setPos(bx, by + dy, bz);
                found = world.getBlockState(p).getMaterial() == net.minecraft.block.material.Material.WATER;
            }
            if (found) break;
            if (air && !ground) {
                // The block right under the hull's bottom row: an airship set down on it rests there.
                ground = world.getBlockState(p.setPos(bx, by - 1, bz)).getMaterial().blocksMovement();
            }
        }
        afloat = found;
        grounded = ground;
    }

    /** Up to 16 points spread over the bottom layer of the hull, just inside it. */
    private static List<Vec3> keelPoints(DeckGeometry g) {
        List<Vec3> bottom = new ArrayList<>();
        double minY = g.localBounds().minY;
        for (Box b : g.localBoxes()) {
            if (b.minY == minY) bottom.add(new Vec3((b.minX + b.maxX) / 2, minY + 0.05, (b.minZ + b.maxZ) / 2));
        }
        if (bottom.size() <= 16) return bottom;
        List<Vec3> out = new ArrayList<>(16);
        for (int i = 0; i < 16; i++) out.add(bottom.get(i * bottom.size() / 16));
        return out;
    }

    /** The point the drawn sway turns about, deck-local: the middle of the footprint, at the hull's bottom. */
    public Vec3 swayCentre() {
        return new Vec3(getPivot().x, geometry.localBounds().minY, getPivot().z);
    }

    /** How the structure sways now, for drawing it and whoever stands on it. Client. */
    public com.bglandolt.immersivevehicles.core.Waves.Sway sway(float partialTicks) {
        if (!isSwaying()) return com.bglandolt.immersivevehicles.core.Waves.NONE;
        Vec3 c = getPose().world(getPivot());
        double weather = world.getRainStrength(partialTicks) + world.getThunderStrength(partialTicks);
        double weight = prevSwayWeight + (swayWeight - prevSwayWeight) * partialTicks;
        return com.bglandolt.immersivevehicles.core.Waves.scaled(
                com.bglandolt.immersivevehicles.core.Waves.at(world.getTotalWorldTime() + partialTicks, c.x, c.z, weather, isAirship()),
                IVConfig.swayScale * weight);
    }

    /** Bounds in the world now, around the turned hull. */
    public Box worldBounds() { return geometry.worldBounds(getPose()); }

    /** Has a way to move (a path, or a wheel): a structure that runs. False while its blocks can't be read. */
    public boolean hasPath() { return path != null || helm != null; }

    public long getPathTick() { return pathTick; }

    /** Where the structure is (or was, or will be) at a path tick. */
    public Vec3 originAt(long tick) { return poseAt(tick).origin; }

    /** Blocks per tick along its path, or its fastest point's speed when steered; 0 if none. */
    public double getSpeed() {
        if (helm != null) return helm.motion.pointSpeed(Pose.radius(geometry.localBounds(), getPivot()));
        return path == null ? 0 : path.speed;
    }

    public boolean isVerified() { return verified; }

    public long getAge() { return age; }

    public int getLedgerGen() { return ledgerGen; }

    @Nullable
    public String getLedgerId() { return ledgerId; }

    public void setLedgerId(String id) { ledgerId = id; }

    /** Removal decided by the ledger, a place or /ivdeck clear: not reported as an outside removal. */
    public void removeByLedger() {
        closeChests();
        removedByUs = true;
        setDead();
    }

    /**
     * Server: false while the chunk the structure would move into isn't loaded. Moving an entity
     * into an unloaded chunk leaves it in no chunk at all, and it is then never saved: a whole
     * structure lost. It waits at the edge instead.
     */
    public boolean canAdvance() {
        if (world.isRemote || path == null) return true;
        return chunkLoadedAt(path.positionAt(pathTick + 1));
    }

    private boolean chunkLoadedAt(Vec3 next) {
        int cx = MathHelper.floor(next.x) >> 4, cz = MathHelper.floor(next.z) >> 4;
        if (cx == MathHelper.floor(posX) >> 4 && cz == MathHelper.floor(posZ) >> 4) return true;
        return world.getChunkProvider().getLoadedChunk(cx, cz) != null;
    }

    /** Server: turns back when blocked, waits when blocked both ways (review item 4). */
    private final TerrainCollision.Gate gate = new TerrainCollision.Gate();

    /**
     * Whether the structure may take its next step this tick. Server: the next chunk must be
     * loaded, and the step must not run it (or a rider it carries) into terrain or another
     * structure; if it would, it turns back, or waits when blocked both ways. Client: only waits
     * while blocked, so a rider isn't pushed into a wall before the server's turn-back arrives;
     * the server decides and syncs.
     */
    public boolean mayMove() {
        if (path == null) return true; // steered: the server's step checks the way itself (Helm.step)
        if (world.isRemote) return checkMove(false) != TerrainCollision.Result.BLOCKED;
        if (!canAdvance()) return false;
        return gate.step(() -> checkMove(true), this::reverse);
    }

    /** The collision check for the step from where the structure is to its next path tick. */
    private TerrainCollision.Result checkMove(boolean server) {
        return checkPoses(getPose(), poseAt(pathTick + 1), server, null);
    }

    /** The collision check for a step between two poses; {@code hitOut} receives what was hit. */
    TerrainCollision.Result checkPoses(Pose fromPose, Pose toPose, boolean server, @Nullable Box[] hitOut) {
        Vec3 from = fromPose.origin;
        Vec3 to = toPose.origin;
        if (from.x == to.x && from.y == to.y && from.z == to.z && fromPose.yaw == toPose.yaw) return TerrainCollision.Result.CLEAR;
        List<Box> riders = new ArrayList<>();
        for (Integer id : attached) {
            Entity e = world.getEntityByID(id);
            if (e instanceof EntityLivingBase && !e.isDead && !e.noClip && !e.isRiding()) riders.add(McBox.of(e.getEntityBoundingBox()));
        }
        List<TerrainCollision.Other> others = new ArrayList<>();
        for (EntityMovingPlatform o : DeckRegistry.get(world)) {
            // A copy the ledger hasn't checked yet (it joined the world this tick) may be a stale
            // one about to be removed: it mustn't turn this one back.
            if (o == this || o.isDead || o.geometry == null || !o.isVerified()) continue;
            others.add(new TerrainCollision.Other(o.geometry, o.getPose()));
        }
        boolean turned = !fromPose.isUnturned() || !toPose.isUnturned();
        for (TerrainCollision.Other o : others) turned |= !o.pose.isUnturned();
        if (!turned && hitOut == null) return TerrainCollision.check(geometry, from, to, riders, others, new McTerrain(world), server);
        return TerrainCollision.checkPose(geometry, fromPose, toPose, riders, others, new McTerrain(world), server, hitOut);
    }

    /** Server: heads the other way from where it is (no jump), and tells clients now. */
    private void reverse() {
        long t = path.reverseTick(pathTick);
        if (t == pathTick) return;
        pathTick = t;
        syncNow();
    }

    /** Server, while held: keeps clients from running ahead. */
    public void syncNow() {
        if (!world.isRemote) dataManager.set(SYNC_TICK, (int) (pathTick & 0x7FFFFFFF));
    }

    // ------------------------------------------------------------------ movement

    /**
     * Advances the path by one tick and moves (and turns) the deck. Returns the pose before the
     * move. Called by DeckTicker on both sides.
     */
    public Pose advance() {
        Pose before = getPose();
        Vec3 old = before.origin;
        Vec3 next;
        if (helm != null) {
            Pose to = world.isRemote ? helm.playBack(this) : helm.step(this, before);
            next = to.origin;
            yaw = to.yaw;
        } else {
            pathTick++;
            next = path.positionAt(pathTick);
            yaw = path.yawAt(pathTick);
        }
        // Rendering interpolates lastTickPos -> pos; the world set lastTickPos at the start of this
        // tick, before we moved, so it already holds the old position. Keep prevPos in step too.
        this.prevPosX = old.x;
        this.prevPosY = old.y;
        this.prevPosZ = old.z;
        this.lastTickPosX = old.x;
        this.lastTickPosY = old.y;
        this.lastTickPosZ = old.z;
        setPosition(next.x, next.y, next.z);
        if (helm != null) {
            if (!world.isRemote) helm.afterStep(this, before);
            return before;
        }
        if (!world.isRemote && pathTick % SYNC_INTERVAL == 0) {
            dataManager.set(SYNC_TICK, (int) (pathTick & 0x7FFFFFFF));
        }
        return before;
    }

    @Override
    public void onUpdate() {
        // No super.onUpdate(): no fire, water, portal or fall handling for a structure.
        if (!hasPath()) {
            if (unreadable != null) {
                if (!warnedUnreadable && !world.isRemote) {
                    warnedUnreadable = true;
                    ImmersiveVehicles.LOG.warn("Moving structure {} at {} {} {} has no blocks this game can read (a removed mod?). "
                            + "It is kept, unchanged and still, until they can be read again.", getUniqueID(), (int) posX, (int) posY, (int) posZ);
                }
                return;
            }
            if (!world.isRemote) removeByLedger();
            return;
        }
        if (!world.isRemote) {
            StructureLedger ledger = StructureLedger.get(world);
            if (!verified) {
                if (ledger != null && !ledger.verify(this)) return;
                verified = true;
            }
            age++;
            if (ledger != null) ledger.seen(this);
        } else {
            verified = true;
        }
        ticksExisted++;
        if (helm != null) {
            updateAfloat();
            updateSwayWeight();
        }
        prevYaw = yaw; // drawing turns from here to wherever this tick's step leaves it
        updatedThisTick = true;
        ticksSinceWorldUpdate = 0;
        DeckRegistry.ensure(this);
    }

    @Override
    public void setPosition(double x, double y, double z) {
        this.posX = x;
        this.posY = y;
        this.posZ = z;
        if (geometry != null) {
            setEntityBoundingBox(McBox.toMc(geometry.worldBounds(new Pose(new Vec3(x, y, z), yaw, getPivot()))));
        } else {
            setEntityBoundingBox(new AxisAlignedBB(x, y, z, x + 5, y + 1, z + 5));
        }
    }

    private void snapRenderPositions() {
        prevPosX = lastTickPosX = posX;
        prevPosY = lastTickPosY = posY;
        prevPosZ = lastTickPosZ = posZ;
    }

    /** Server position packets are ignored: the client computes position from the synced tick. */
    @Override
    @SideOnly(Side.CLIENT)
    public void setPositionAndRotationDirect(double x, double y, double z, float yaw, float pitch,
                                             int posRotationIncrements, boolean teleport) {
    }

    @Override
    public void notifyDataManagerChange(DataParameter<?> key) {
        super.notifyDataManagerChange(key);
        if (world.isRemote && SYNC_TICK.equals(key) && path != null) {
            long server = dataManager.get(SYNC_TICK);
            long mine = pathTick & 0x7FFFFFFFL;
            long diff = server - mine;
            if (Math.abs(diff) > 3) {
                pathTick += diff; // large error: jump (the carry follows, so riders jump with it)
            } else if (diff != 0) {
                pathTick += Long.signum(diff); // small error: slew one tick per sync
            }
            // The facing follows the tick at once; the position does at the next advance, as before.
            if (diff != 0 && path != null) yaw = path.yawAt(pathTick);
        }
    }

    // ------------------------------------------------------------------ entity plumbing

    @Override
    protected void entityInit() {
        dataManager.register(SYNC_TICK, 0);
        dataManager.register(HELMSMAN, -1);
        dataManager.register(WRECKED, false);
        dataManager.register(AIRSHIP, false);
    }

    /** Structures don't change dimension (a lost copy in a dimension the ledger isn't watching). */
    @Override
    @Nullable
    public Entity changeDimension(int dimension, ITeleporter teleporter) {
        return null;
    }

    /**
     * Something other than this mod removing the structure (such as /kill): the ledger records it
     * as removed, so it isn't rebuilt later, and keeps a copy in its removed folder.
     */
    @Override
    public void setDead() {
        // Vanilla also calls setDead on a copy whose chunk is unloading when the same chunk is read
        // back in the same tick (WorldServer.canAddEntity). That copy is leaving with its chunk, not
        // being removed: the copy just read carries on, so the ledger is left alone.
        if (!world.isRemote && !isDead && !removedByUs && verified && hasPath() && heldByLoadedChunk(this)) {
            ImmersiveVehicles.LOG.warn("Moving structure {} at {} {} {} was removed by something other than this mod. "
                    + "A copy is kept in the world's data/immersivevehicles/removed folder.", getUniqueID(), (int) posX, (int) posY, (int) posZ);
            closeChests(); // before the ledger's copy is taken, so no item moves into a chest that is gone
            removedByUs = true;
            StructureLedger ledger = StructureLedger.get(world);
            if (ledger != null) ledger.clear(this, "removed by something other than this mod (such as /kill)");
        }
        super.setDead();
    }

    /** True if a loaded chunk holds this entity (not a copy on its way out with an unloading chunk). */
    public static boolean heldByLoadedChunk(Entity e) {
        if (!e.addedToChunk) return false;
        Chunk c = e.world.getChunkProvider().getLoadedChunk(e.chunkCoordX, e.chunkCoordZ);
        if (c == null) return false;
        ClassInheritanceMultiMap<Entity>[] lists = c.getEntityLists();
        return lists[MathHelper.clamp(e.chunkCoordY, 0, lists.length - 1)].contains(e);
    }

    @Override
    public boolean canBeCollidedWith() {
        return false; // deck blocks are hit through the collision hook, not as an entity
    }

    @Override
    public boolean canBePushed() {
        return false;
    }

    @Override
    public boolean attackEntityFrom(DamageSource source, float amount) {
        return false;
    }

    /**
     * Explosions (TNT, creepers, an airship's own crash) leave the structure entity alone. It takes
     * no damage anyway, and vanilla would otherwise trace rays through its whole bounding box to
     * work out its exposure: about 140,000 for a 32x16x32 ship, a long freeze for nothing.
     */
    @Override
    public boolean isImmuneToExplosions() {
        return true;
    }

    @Override
    public boolean doesEntityNotTriggerPressurePlate() {
        return true;
    }

    @Override
    public boolean isPushedByWater() {
        return false;
    }

    @Override
    @SideOnly(Side.CLIENT)
    public boolean isInRangeToRenderDist(double distanceSq) {
        return distanceSq < 128 * 128;
    }

    // ------------------------------------------------------------------ save / sync

    /**
     * Minecraft refuses an entity whose id is already loaded but leaves it in its chunk, to be
     * saved again. A second copy of a running structure (possible after a crash) marks itself dead
     * here so it is dropped instead; the running copy is the one the ledger already checked.
     */
    @Override
    public void readFromNBT(NBTTagCompound compound) {
        super.readFromNBT(compound);
        if (world != null && !world.isRemote && StructureLedger.otherCopyLoaded(world, this)) {
            ImmersiveVehicles.LOG.info("Moving structure {}: a second saved copy loaded while the first is running; dropped it.",
                    getUniqueID());
            removedByUs = true;
            isDead = true;
        }
    }

    @Override
    protected void readEntityFromNBT(NBTTagCompound tag) {
        BlockStructure read;
        if (tag.hasKey("Structure")) {
            read = BlockStructure.readNBT(tag.getCompoundTag("Structure"));
        } else {
            // Stage 1 save: a flat floor of one block.
            Block block = Block.getBlockFromName(tag.getString("Block"));
            if (block == null || block == Blocks.AIR) block = Blocks.PLANKS;
            read = BlockStructure.flat(Math.max(1, tag.getInteger("SizeX")), Math.max(1, tag.getInteger("SizeZ")),
                    block.getStateFromMeta(tag.getInteger("Meta")));
        }
        ledgerId = tag.hasKey("IVLedgerId") ? tag.getString("IVLedgerId") : null;
        ledgerGen = tag.getInteger("IVGen");
        age = tag.getLong("IVAge");
        DeckGeometry g = read == null ? null : read.buildGeometry(world);
        if (g == null) {
            // Nothing solid left (blocks from a removed mod, or damaged data). Keep the data as it
            // is, so nothing is lost if the mod comes back; the structure stays still and inert.
            path = null;
            helm = null;
            if (!world.isRemote) unreadable = tag.copy();
            return;
        }
        unreadable = null;
        structure = read;
        geometry = g;
        if (tag.hasKey("Helm") || !Helm.wheels(read).isEmpty()) {
            // Steered (stage 5): saved where it was and which way it faced; it comes back still, with
            // nobody at the wheel.
            path = null;
            helm = new Helm(read);
            NBTTagCompound h = tag.getCompoundTag("Helm");
            pathTick = tag.getLong("PathTick");
            yaw = prevYaw = h.getDouble("Yaw");
            dataManager.set(WRECKED, h.getBoolean("Wrecked"));
            setPosition(h.getDouble("X"), h.getDouble("Y"), h.getDouble("Z"));
            snapRenderPositions();
            helm.history.clear();
            helm.history.put(pathTick, getPose());
            return;
        }
        helm = null;
        NBTTagCompound p = tag.getCompoundTag("Path");
        path = new PingPongPath(
                new Vec3(p.getDouble("SX"), p.getDouble("SY"), p.getDouble("SZ")),
                new Vec3(p.getDouble("DX"), p.getDouble("DY"), p.getDouble("DZ")),
                p.getDouble("Dist"), p.getDouble("Speed"), p.getInteger("Pause"), p.getDouble("Turn"));
        pathTick = tag.getLong("PathTick");
        yaw = prevYaw = path.yawAt(pathTick);
        Vec3 pos = path.positionAt(pathTick);
        setPosition(pos.x, pos.y, pos.z);
        snapRenderPositions();
    }

    @Override
    protected void writeEntityToNBT(NBTTagCompound tag) {
        if (unreadable != null) {
            for (String key : unreadable.getKeySet()) {
                if (!tag.hasKey(key)) tag.setTag(key, unreadable.getTag(key).copy());
            }
            return;
        }
        write(tag, true);
        if (ledgerId != null) tag.setString("IVLedgerId", ledgerId);
        tag.setInteger("IVGen", ledgerGen);
        tag.setLong("IVAge", age);
        if (!world.isRemote) {
            // Saved with its chunk: a crash rebuild goes here, where whoever is aboard was saved too.
            StructureLedger ledger = StructureLedger.existing(world); // never opens one (a save during shutdown)
            if (ledger != null) ledger.onEntitySaved(this);
        }
    }

    /** Blocks (with chest contents), path and path tick: what the ledger keeps as a backup. */
    public void writeStructureAndPath(NBTTagCompound tag) {
        if (unreadable != null) {
            for (String key : new String[]{"Structure", "Path", "Helm", "PathTick", "Block", "Meta", "SizeX", "SizeZ"}) {
                if (unreadable.hasKey(key)) tag.setTag(key, unreadable.getTag(key).copy());
            }
            return;
        }
        write(tag, true);
    }

    /**
     * The ledger's rebuild of a structure lost in a crash: same id, the next generation, the age
     * the ledger gives it, at the path tick it last saw. Null if the backup has no usable blocks.
     */
    @Nullable
    public static EntityMovingPlatform fromBackup(World world, NBTTagCompound backup, UUID id, int gen, long age, RebuildSpot spot,
                                                  String ledgerId) {
        long pathTick = spot.pathTick;
        EntityMovingPlatform e = new EntityMovingPlatform(world);
        e.readEntityFromNBT(backup);
        if (!e.hasPath()) return null;
        int turned = backup.getInteger("Turned");
        if (turned != 0) {
            // A backup written for a turned place that didn't finish (StructureLedger.placeTurned):
            // its blocks face the world; turn them back to the structure's own frame.
            BlockStructure back = e.structure.turned(4 - turned);
            DeckGeometry g = back.buildGeometry(world);
            if (g == null) return null;
            e.structure = back;
            e.geometry = g;
            if (e.helm != null) e.helm = new Helm(back);
        }
        e.setUniqueId(id);
        e.ledgerId = ledgerId;
        e.ledgerGen = gen;
        e.age = age;
        e.pathTick = pathTick;
        if (e.helm != null) {
            // Steered: where its chunk last saved it, facing the way it faced then, with whoever
            // was aboard (saved with their chunks at the same moment). Still, nobody at the wheel.
            e.helm = new Helm(e.structure);
            e.yaw = e.prevYaw = spot.yaw;
            e.setPosition(spot.x, spot.y, spot.z);
            e.snapRenderPositions();
            e.helm.history.put(pathTick, e.getPose());
            return e;
        }
        e.yaw = e.prevYaw = e.path.yawAt(pathTick);
        Vec3 p = e.path.positionAt(pathTick);
        e.setPosition(p.x, p.y, p.z);
        e.snapRenderPositions();
        return e;
    }

    private void write(NBTTagCompound tag, boolean withTiles) {
        if (!hasPath()) return;
        tag.setTag("Structure", structure.writeNBT(withTiles));
        if (helm != null) {
            NBTTagCompound h = new NBTTagCompound();
            h.setDouble("X", posX);
            h.setDouble("Y", posY);
            h.setDouble("Z", posZ);
            h.setDouble("Yaw", yaw);
            if (isWrecked()) h.setBoolean("Wrecked", true);
            tag.setTag("Helm", h);
            tag.setLong("PathTick", pathTick);
            return;
        }
        NBTTagCompound p = new NBTTagCompound();
        p.setDouble("SX", path.start.x);
        p.setDouble("SY", path.start.y);
        p.setDouble("SZ", path.start.z);
        p.setDouble("DX", path.direction.x);
        p.setDouble("DY", path.direction.y);
        p.setDouble("DZ", path.direction.z);
        p.setDouble("Dist", path.distance);
        p.setDouble("Speed", path.speed);
        p.setInteger("Pause", path.pauseTicks);
        if (path.turn != 0) p.setDouble("Turn", path.turn);
        tag.setTag("Path", p);
        tag.setLong("PathTick", pathTick);
    }

    @Override
    public void writeSpawnData(ByteBuf buf) {
        // Blocks only, no chest contents. 32x32x32 is about 33 KB, far below the packet limit.
        NBTTagCompound tag = new NBTTagCompound();
        write(tag, false);
        ByteBufUtils.writeTag(buf, tag);
    }

    @Override
    public void readSpawnData(ByteBuf buf) {
        NBTTagCompound tag = ByteBufUtils.readTag(buf);
        if (tag != null && (tag.hasKey("Path") || tag.hasKey("Helm"))) readEntityFromNBT(tag);
    }

    // ------------------------------------------------------------------ the captain's wheel (stage 5)

    /** How this structure handles at the wheel. */
    HelmMotion.Params helmParams() {
        double radius = Pose.radius(geometry.localBounds(), getPivot());
        double turn = Math.min(IVConfig.helmTurnRate, Pose.maxTurnRate(radius));
        if (isAirship()) {
            double top = IVConfig.airshipTopSpeed;
            return new HelmMotion.Params(top, top / 30, 0.03, turn, IVConfig.airshipClimbSpeed);
        }
        double top = IVConfig.boatTopSpeed;
        return new HelmMotion.Params(top, top / 30, 0.03, turn, 0);
    }

    /**
     * A player asks to take the wheel at deck-local cell (x, y, z). Server. Taken only if this is a
     * steered structure the ledger has checked, that cell is a captain's wheel, the player is on
     * the structure and within reach of it in its current frame, and nobody else holds a wheel here.
     * Nothing is sent back as text: the player's client sees itself as the helmsman (synced data).
     */
    public void helmTake(EntityPlayerMP player, int x, int y, int z) {
        if (helm == null || !verified || isDead || isWrecked()) return;
        if (immersivelibrary.api.CrowdControl.isHeld(player)) return; // pinned, swallowed or turned: no hands for a wheel
        int held = helm.wheelAt(x, y, z);
        if (held < 0) return;
        int current = getHelmsmanId();
        if (current >= 0 && current != player.getEntityId()) {
            Entity other = world.getEntityByID(current);
            if (other != null && !other.isDead) return; // someone else is at the wheel
        }
        Pose pose = getPose();
        Vec3 eye = pose.local(new Vec3(player.posX, player.posY + player.getEyeHeight(), player.posZ));
        double dx = eye.x - (x + 0.5), dy = eye.y - (y + 0.5), dz = eye.z - (z + 0.5);
        if (dx * dx + dy * dy + dz * dz > Helm.TAKE_REACH * Helm.TAKE_REACH) return;
        RiderCheck.State st = riders.get(player.getEntityId());
        boolean onIt = PoseCarry.isOnOrAbove(geometry, pose, McBox.of(player.getEntityBoundingBox()), 2.0)
                || (st != null && RiderCheck.recentlySupported(st, world.getTotalWorldTime()));
        if (!onIt) return;
        helm.heldWheel = held;
        helm.keys = 0;
        helm.unsupportedSince = -1;
        helm.motion.autoYaw = Double.NaN;
        dataManager.set(HELMSMAN, player.getEntityId());
    }

    // ------------------------------------------------------------------ chests aboard

    /** Chests someone has open right now, by grid index: one shared inventory per chest. Server. */
    private final Map<Integer, com.bglandolt.immersivevehicles.structure.StructureChest> openChests = new HashMap<>();
    /** A chest's items changed since the ledger last wrote this structure's backup. Server. */
    private boolean contentsChanged;

    public void markContentsChanged() { contentsChanged = true; }

    /** True once, after a chest aboard changed: the ledger then writes a fresh backup (StructureLedger.onEntitySaved). */
    public boolean takeContentsChanged() {
        boolean was = contentsChanged;
        contentsChanged = false;
        return was;
    }

    /** Chests can be used while the structure runs, not once this mod is taking it away. */
    public boolean chestsOpen() { return !removedByUs && hasPath() && verified; }

    public void chestClosed(com.bglandolt.immersivevehicles.structure.StructureChest c) {
        openChests.remove(structure.grid().index(c.x, c.y, c.z));
    }

    /**
     * Closes everyone's screen on this structure's chests. Called before its blocks are put back
     * into the world or it is removed, so no item moves while its chests are being moved: what a
     * player held on the cursor goes back to them, as when any chest screen closes.
     */
    public void closeChests() {
        if (openChests.isEmpty()) return;
        java.util.Collection<com.bglandolt.immersivevehicles.structure.StructureChest> open = new ArrayList<>(openChests.values());
        for (net.minecraft.entity.player.EntityPlayer p : new ArrayList<>(world.playerEntities)) {
            if (p.openContainer instanceof net.minecraft.inventory.ContainerChest
                    && open.contains(((net.minecraft.inventory.ContainerChest) p.openContainer).getLowerChestInventory())
                    && p instanceof EntityPlayerMP) {
                ((EntityPlayerMP) p).closeScreen();
            }
        }
        openChests.clear();
    }

    /**
     * A player right-clicked a chest (or an ender chest) aboard, at deck-local cell (x, y, z).
     * Server: opened only if the structure runs, that cell holds one, and the player is within
     * reach of it in the structure's current frame.
     */
    public void chestOpen(EntityPlayerMP player, int x, int y, int z) {
        if (!IVConfig.chestsAboard || !chestsOpen() || isDead || player.isSpectator()) return;
        if (x < 0 || y < 0 || z < 0 || x >= structure.sizeX() || y >= structure.sizeY() || z >= structure.sizeZ()) return;
        if (immersivelibrary.api.CrowdControl.isHeld(player)) return;
        Block block = structure.getState(x, y, z).getBlock();
        boolean ender = block instanceof net.minecraft.block.BlockEnderChest;
        if (!(block instanceof net.minecraft.block.BlockChest) && !ender) return;
        Vec3 eye = getPose().local(new Vec3(player.posX, player.posY + player.getEyeHeight(), player.posZ));
        double dx = eye.x - (x + 0.5), dy = eye.y - (y + 0.5), dz = eye.z - (z + 0.5);
        if (dx * dx + dy * dy + dz * dz > com.bglandolt.immersivevehicles.structure.StructureChest.REACH
                * com.bglandolt.immersivevehicles.structure.StructureChest.REACH) return;
        if (ender) {
            player.getInventoryEnderChest().setChestTileEntity(null);
            player.displayGUIChest(player.getInventoryEnderChest());
            return;
        }
        int index = structure.grid().index(x, y, z);
        com.bglandolt.immersivevehicles.structure.StructureChest chest = openChests.get(index);
        if (chest == null) {
            chest = new com.bglandolt.immersivevehicles.structure.StructureChest(this, x, y, z, structure.tileForEdit(x, y, z));
            openChests.put(index, chest);
        }
        player.displayGUIChest(chest);
    }

    /**
     * Sneak and right-click on this structure's wheel at (x, y, z), nobody else holding it: put the
     * structure back into the world as blocks (VehicleBuilder.place), or start it turning square
     * first. The answer goes to the player's action bar. Server.
     */
    public void helmPlace(EntityPlayerMP player, int x, int y, int z) {
        if (!IVConfig.assembleFromWheel || helm == null || !verified || isDead || player.isSpectator()) return;
        if (immersivelibrary.api.CrowdControl.isHeld(player) || helm.wheelAt(x, y, z) < 0) return;
        Vec3 eye = getPose().local(new Vec3(player.posX, player.posY + player.getEyeHeight(), player.posZ));
        double dx = eye.x - (x + 0.5), dy = eye.y - (y + 0.5), dz = eye.z - (z + 0.5);
        if (dx * dx + dy * dy + dz * dz > Helm.TAKE_REACH * Helm.TAKE_REACH) return;
        int current = getHelmsmanId();
        if (current >= 0 && current != player.getEntityId()) {
            Entity other = world.getEntityByID(current);
            if (other != null && !other.isDead) {
                com.bglandolt.immersivevehicles.structure.VehicleBuilder.tell(player, "Someone is at the wheel.");
                return;
            }
        }
        if (current == player.getEntityId()) releaseHelm();
        try {
            com.bglandolt.immersivevehicles.structure.VehicleBuilder.Placed done =
                    com.bglandolt.immersivevehicles.structure.VehicleBuilder.place(this, player);
            com.bglandolt.immersivevehicles.structure.VehicleBuilder.tell(player, done.at == null
                    ? String.format("Turning square (%.0f degrees); do it again once it stops.", done.turning)
                    : "Put back as blocks.");
        } catch (com.bglandolt.immersivevehicles.structure.VehicleBuilder.Refused r) {
            com.bglandolt.immersivevehicles.structure.VehicleBuilder.tell(player, r.getMessage());
        }
    }

    /** The player lets go of the wheel (sneak, or a second right-click on it). Server. */
    public void helmRelease(EntityPlayerMP player) {
        if (helm != null && getHelmsmanId() == player.getEntityId()) releaseHelm();
    }

    private void releaseHelm() {
        dataManager.set(HELMSMAN, -1);
        if (helm != null) helm.keys = 0; // it coasts, and drag stops it
    }

    /** The helmsman's keys (HelmMotion bits). Server; only the player at the wheel counts. */
    public void helmInput(EntityPlayerMP player, int keys) {
        if (helm == null || getHelmsmanId() != player.getEntityId()) return;
        helm.keys = keys & 63;
        helm.keysTime = world.getTotalWorldTime();
    }

    /**
     * Server, while placing: a steered structure turns by itself to {@code yaw} (the nearest
     * quarter turn) and stops, so it can be put back as blocks. Taking the wheel calls it off.
     */
    public boolean turnTo(double targetYaw) {
        if (!canTurnItself() || getHelmsmanId() >= 0) return false;
        helm.motion.autoYaw = targetYaw;
        return true;
    }

    /** Wrecked by a hard crash (stage 7b): it stays where it came down, still, and its wheel steers nothing. */
    public boolean isWrecked() { return dataManager.get(WRECKED); }

    /**
     * Steered and able to move from its wheel now: an airship, or a boat afloat, and not a wreck.
     * Only then can it turn itself square to be placed; a wreck or a boat aground never could, so
     * /ivdeck place snaps it onto the nearest quarter turn instead (CommandDeck.place).
     */
    public boolean canTurnItself() {
        return helm != null && !isWrecked() && !helm.wheels.isEmpty() && (isAirship() || isAfloat());
    }

    /**
     * The steered step was blocked (server). An airship whose hull meets terrain at or above
     * {@code crashSpeed} crashes (stage 7b): vanilla's own explosion goes off where it hit, as TNT
     * would, its strength growing with the hull's speed where it hit, and the airship is
     * wrecked. Gentle landings, another structure, or a rider brushing something just stop it.
     * Whether the explosion breaks blocks is the config's crashBreaksTerrain (off by default: it
     * hurts and knocks back only). The structure's own blocks aren't world blocks, so nothing of it
     * is lost: the wreck stays as a still structure people can walk on.
     */
    void onBlocked(Pose from, Pose to, @Nullable Box[] hit) {
        if (!isAirship() || hit == null || hit[0] == null || hit[1] != null) return;
        // The hull's speed where it met the ground, not at its fastest corner: a big airship turning
        // at full rate whose belly grazes a treetop near its middle is a slow touch, not a crash.
        double speed = com.bglandolt.immersivevehicles.core.Crash.hitSpeed(from, to, hit[0]);
        if (!IVConfig.crashes || !com.bglandolt.immersivevehicles.core.Crash.isCrash(speed, IVConfig.crashSpeed)) return;
        float strength = com.bglandolt.immersivevehicles.core.Crash.strength(speed, IVConfig.crashSpeed, IVConfig.airshipTopSpeed);
        Box b = hit[0];
        double x = (b.minX + b.maxX) / 2, y = (b.minY + b.maxY) / 2, z = (b.minZ + b.maxZ) / 2;
        // The helmsman flew it in: the explosion is theirs, as TNT is its lighter's (other mods'
        // village damage and quest rules see who did it), or nobody's if the wheel was let go.
        Entity pilot = getHelmsmanId() >= 0 ? world.getEntityByID(getHelmsmanId()) : null;
        dataManager.set(WRECKED, true);
        releaseHelm();
        helm.motion.stop();
        helm.motion.autoYaw = Double.NaN;
        ImmersiveVehicles.LOG.info("Airship {} crashed at {} {} {} at {} blocks a tick; it is a wreck now.",
                getUniqueID(), (int) x, (int) y, (int) z, String.format("%.2f", speed));
        // An unspawned primed TNT stands in as the exploder: vanilla spares the exploder itself from
        // the blast, and the pilot must not be spared; through it the blast is still the pilot's.
        Entity exploder = pilot instanceof EntityLivingBase
                ? new net.minecraft.entity.item.EntityTNTPrimed(world, x, y, z, (EntityLivingBase) pilot) : null;
        world.newExplosion(exploder, x, y, z, strength, false, IVConfig.crashBreaksTerrain);
    }

    /**
     * The state of a steered structure (stage 5). On the server: the helm's motion, who holds which
     * wheel, their keys, and the last 64 poses (the rider check reads them by tick). On a client:
     * the poses the server sent, played back {@link #CLIENT_DELAY} ticks behind the newest, so that
     * a client's pose at a tick is the server's pose at that tick exactly, and the server can pair
     * its reports. A client never predicts the ship.
     */
    public static final class Helm {
        /** Reach to take a wheel, from the eyes, in the structure's frame (vanilla's 4.5 plus lag slack). */
        static final double TAKE_REACH = 6.0;
        /** Let go when the helmsman's feet are further than this from the held wheel (knocked away). */
        static final double KEEP_REACH = 3.0;
        /** Let go after this many ticks with the helmsman not on the structure. */
        static final int UNSUPPORTED_TICKS = 20;
        /** A still structure's pose is re-sent this often (ticks); a moving one every tick. */
        static final int STILL_SEND_INTERVAL = 5;
        /** Clients play poses back this many ticks behind the newest they hold (a jitter buffer). */
        static final int CLIENT_DELAY = 2;
        /** A client further behind than this jumps to the newest instead of catching up. */
        static final int CLIENT_CATCH_UP = 8;

        final HelmMotion motion = new HelmMotion();
        final PoseHistory history = new PoseHistory();
        /** Each wheel: deck-local x, y, z and its facing (EnumFacing horizontal index). */
        public final List<int[]> wheels;
        int heldWheel = -1;
        int keys;
        long keysTime = Long.MIN_VALUE / 2;
        long unsupportedSince = -1;
        long lastSentTick = Long.MIN_VALUE / 2;

        Helm(BlockStructure s) {
            this.wheels = wheels(s);
        }


        /** Not moving, turning or climbing (server). */
        public boolean isStill() { return motion.isStill() && Double.isNaN(motion.autoYaw); }

        /** The cells of a structure that are captain's wheels. */
        public static List<int[]> wheels(BlockStructure s) {
            List<int[]> out = new ArrayList<>();
            if (s == null || com.bglandolt.immersivevehicles.block.ModBlocks.CAPTAINS_WHEEL == null) return out;
            for (int y = 0; y < s.sizeY(); y++)
                for (int z = 0; z < s.sizeZ(); z++)
                    for (int x = 0; x < s.sizeX(); x++) {
                        net.minecraft.block.state.IBlockState st = s.getState(x, y, z);
                        if (st.getBlock() != com.bglandolt.immersivevehicles.block.ModBlocks.CAPTAINS_WHEEL) continue;
                        out.add(new int[]{x, y, z, st.getValue(net.minecraft.block.BlockHorizontal.FACING).getHorizontalIndex()});
                    }
            return out;
        }

        int wheelAt(int x, int y, int z) {
            for (int i = 0; i < wheels.size(); i++) {
                int[] w = wheels.get(i);
                if (w[0] == x && w[1] == y && w[2] == z) return i;
            }
            return -1;
        }

        /** The way forward, deck-local: the held wheel's facing (or the first wheel's). */
        Vec3 bow() {
            int[] w = wheels.get(heldWheel >= 0 && heldWheel < wheels.size() ? heldWheel : 0);
            net.minecraft.util.EnumFacing f = net.minecraft.util.EnumFacing.getHorizontal(w[3]);
            return new Vec3(f.getFrontOffsetX(), 0, f.getFrontOffsetZ());
        }

        /** Server: one tick of steering. Returns where the structure goes (where it is, if blocked). */
        Pose step(EntityMovingPlatform d, Pose before) {
            d.pathTick++;
            long now = d.world.getTotalWorldTime();
            checkHelmsman(d, before, now);
            if (d.isWrecked() || wheels.isEmpty() || (!d.isAirship() && !d.isAfloat())) {
                // A wreck, or a boat out of the water (stage 6): the wheel moves nothing. A turn to
                // a quarter turn for placing is called off too, or the structure would never count
                // as still again and could never be placed.
                motion.stop();
                motion.autoYaw = Double.NaN;
                return before;
            }
            int k = d.getHelmsmanId() >= 0 && now - keysTime <= HelmMotion.INPUT_TIMEOUT ? keys : 0;
            if (k != 0) {
                // A helmsman held by Immersive Library's crowd control (pinned by a werewolf, turned into a
                // sheep) steers nothing while held; the client stops the movement keys but not the sprint
                // key an airship sinks with, and the keys sent just before the hold would run on.
                Entity h = d.world.getEntityByID(d.getHelmsmanId());
                if (h instanceof EntityPlayerMP && immersivelibrary.api.CrowdControl.isHeld((EntityPlayerMP) h)) k = 0;
            }
            Pose next = motion.step(before, k, d.helmParams(), bow());
            if (next.origin.equals3(before.origin) && next.yaw == before.yaw) return before;
            Box hull = d.geometry.localBounds();
            if (next.origin.y + hull.minY < 1 || next.origin.y + hull.maxY > d.world.getHeight() - 1) {
                // An airship at the top or bottom of the world: it stops climbing or sinking there.
                motion.climbRate = 0;
                next = next.withOrigin(new Vec3(next.origin.x, before.origin.y, next.origin.z));
            }
            if (!d.chunkLoadedAt(next.origin)) {
                // Moving the entity into an unloaded chunk would lose it: wait at the edge.
                motion.stop();
                return before;
            }
            Box[] hit = new Box[2];
            TerrainCollision.Result r = d.checkPoses(before, next, true, hit);
            if (r == TerrainCollision.Result.CLEAR) return next;
            if (r == TerrainCollision.Result.BLOCKED) d.onBlocked(before, next, hit);
            motion.stop(); // stops at land, no bounce
            motion.autoYaw = Double.NaN; // a turn for placing that hits something gives up (placing again retries)
            return before;
        }

        /** Server, after the step: remember the pose and send it to clients near. */
        void afterStep(EntityMovingPlatform d, Pose before) {
            Pose now = d.getPose();
            history.put(d.pathTick, now);
            boolean moved = !now.origin.equals3(before.origin) || now.yaw != before.yaw;
            if (moved || d.pathTick - lastSentTick >= STILL_SEND_INTERVAL) {
                lastSentTick = d.pathTick;
                com.bglandolt.immersivevehicles.net.IVNetwork.CHANNEL.sendToAllAround(
                        new com.bglandolt.immersivevehicles.net.MessageDeckPose(d.getEntityId(), d.pathTick, now.origin.x,
                                now.origin.y, now.origin.z, now.yaw),
                        new net.minecraftforge.fml.common.network.NetworkRegistry.TargetPoint(d.world.provider.getDimension(),
                                d.posX, d.posY, d.posZ, 128));
            }
        }

        /** Client: the next pose to show, from what the server sent. */
        Pose playBack(EntityMovingPlatform d) {
            if (history.isEmpty()) return d.getPose();
            long next = history.playBackTick(d.pathTick, CLIENT_DELAY, CLIENT_CATCH_UP);
            d.pathTick = next;
            Pose p = history.at(next);
            return p != null ? p : d.getPose();
        }

        /** Client: a pose from the server. */
        public void receive(EntityMovingPlatform d, long tick, double x, double y, double z, double yaw) {
            history.put(tick, new Pose(new Vec3(x, y, z), yaw, d.getPivot()));
        }

        /** Server: lets go of the wheel for anything in the design's list (2.5). */
        private void checkHelmsman(EntityMovingPlatform d, Pose pose, long now) {
            int id = d.getHelmsmanId();
            if (id < 0) return;
            Entity p = d.world.getEntityByID(id);
            boolean keep = p instanceof EntityPlayerMP && !p.isDead && p.world == d.world && !d.isWrecked()
                    && heldWheel >= 0 && heldWheel < wheels.size() && !((EntityPlayerMP) p).isSpectator();
            if (keep) {
                int[] w = wheels.get(heldWheel);
                Vec3 feet = pose.local(new Vec3(p.posX, p.posY, p.posZ));
                double dx = feet.x - (w[0] + 0.5), dz = feet.z - (w[2] + 0.5);
                if (dx * dx + dz * dz > KEEP_REACH * KEEP_REACH || Math.abs(feet.y - w[1]) > KEEP_REACH) keep = false;
            }
            if (keep) {
                if (PoseCarry.isOnOrAbove(d.geometry, pose, McBox.of(p.getEntityBoundingBox()), 2.0)) unsupportedSince = -1;
                else if (unsupportedSince < 0) unsupportedSince = now;
                else if (now - unsupportedSince > UNSUPPORTED_TICKS) keep = false;
            }
            if (!keep) d.releaseHelm();
        }
    }
}
