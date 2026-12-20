package com.bglandolt.immersivevehicles.entity;

import com.bglandolt.immersivevehicles.ImmersiveVehicles;
import com.bglandolt.immersivevehicles.core.DeckGeometry;
import com.bglandolt.immersivevehicles.core.Box;
import com.bglandolt.immersivevehicles.core.PingPongPath;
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

    /** How often (ticks) the server re-sends its path tick. */
    private static final int SYNC_INTERVAL = 20;

    private PingPongPath path;
    private long pathTick;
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
        setPosition(p.x, p.y, p.z);
        snapRenderPositions();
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

    /** Where the structure is, and which way it faces, at a path tick. */
    public Pose poseAt(long tick) {
        long t = Math.max(0, tick);
        return new Pose(path.positionAt(t), path.yawAt(t), getPivot());
    }

    /** Bounds in the world now, around the turned hull. */
    public Box worldBounds() { return geometry.worldBounds(getPose()); }

    public boolean hasPath() { return path != null; }

    public long getPathTick() { return pathTick; }

    /** Where the structure is (or was, or will be) at a path tick. */
    public Vec3 originAt(long tick) { return path.positionAt(Math.max(0, tick)); }

    /** Blocks per tick along its path, 0 if none. */
    public double getSpeed() { return path == null ? 0 : path.speed; }

    public boolean isVerified() { return verified; }

    public long getAge() { return age; }

    public int getLedgerGen() { return ledgerGen; }

    @Nullable
    public String getLedgerId() { return ledgerId; }

    public void setLedgerId(String id) { ledgerId = id; }

    /** Removal decided by the ledger, a place or /ivdeck clear: not reported as an outside removal. */
    public void removeByLedger() {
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
        Vec3 next = path.positionAt(pathTick + 1);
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
        if (path == null) return true;
        if (world.isRemote) return checkMove(false) != TerrainCollision.Result.BLOCKED;
        if (!canAdvance()) return false;
        return gate.step(() -> checkMove(true), this::reverse);
    }

    /** The collision check for the step from where the structure is to its next path tick. */
    private TerrainCollision.Result checkMove(boolean server) {
        Pose fromPose = getPose(), toPose = poseAt(pathTick + 1);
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
        if (!turned) return TerrainCollision.check(geometry, from, to, riders, others, new McTerrain(world), server);
        return TerrainCollision.checkPose(geometry, fromPose, toPose, riders, others, new McTerrain(world), server, null);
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
        pathTick++;
        Vec3 next = path.positionAt(pathTick);
        yaw = path.yawAt(pathTick);
        // Rendering interpolates lastTickPos -> pos; the world set lastTickPos at the start of this
        // tick, before we moved, so it already holds the old position. Keep prevPos in step too.
        this.prevPosX = old.x;
        this.prevPosY = old.y;
        this.prevPosZ = old.z;
        this.lastTickPosX = old.x;
        this.lastTickPosY = old.y;
        this.lastTickPosZ = old.z;
        setPosition(next.x, next.y, next.z);
        if (!world.isRemote && pathTick % SYNC_INTERVAL == 0) {
            dataManager.set(SYNC_TICK, (int) (pathTick & 0x7FFFFFFF));
        }
        return before;
    }

    @Override
    public void onUpdate() {
        // No super.onUpdate(): no fire, water, portal or fall handling for a structure.
        if (path == null) {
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
        if (world.isRemote && SYNC_TICK.equals(key)) {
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
        if (!world.isRemote && !isDead && !removedByUs && verified && path != null && heldByLoadedChunk(this)) {
            ImmersiveVehicles.LOG.warn("Moving structure {} at {} {} {} was removed by something other than this mod. "
                    + "A copy is kept in the world's data/immersivevehicles/removed folder.", getUniqueID(), (int) posX, (int) posY, (int) posZ);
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
            if (!world.isRemote) unreadable = tag.copy();
            return;
        }
        unreadable = null;
        structure = read;
        geometry = g;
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
            for (String key : new String[]{"Structure", "Path", "PathTick", "Block", "Meta", "SizeX", "SizeZ"}) {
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
    public static EntityMovingPlatform fromBackup(World world, NBTTagCompound backup, UUID id, int gen, long age, long pathTick,
                                                  String ledgerId) {
        EntityMovingPlatform e = new EntityMovingPlatform(world);
        e.readEntityFromNBT(backup);
        if (e.path == null) return null;
        int turned = backup.getInteger("Turned");
        if (turned != 0) {
            // A backup written for a turned place that didn't finish (StructureLedger.placeTurned):
            // its blocks face the world; turn them back to the structure's own frame.
            BlockStructure back = e.structure.turned(4 - turned);
            DeckGeometry g = back.buildGeometry(world);
            if (g == null) return null;
            e.structure = back;
            e.geometry = g;
        }
        e.setUniqueId(id);
        e.ledgerId = ledgerId;
        e.ledgerGen = gen;
        e.age = age;
        e.pathTick = pathTick;
        e.yaw = e.prevYaw = e.path.yawAt(pathTick);
        Vec3 p = e.path.positionAt(pathTick);
        e.setPosition(p.x, p.y, p.z);
        e.snapRenderPositions();
        return e;
    }

    private void write(NBTTagCompound tag, boolean withTiles) {
        if (path == null) return;
        tag.setTag("Structure", structure.writeNBT(withTiles));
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
        if (tag != null && tag.hasKey("Path")) readEntityFromNBT(tag);
    }
}
