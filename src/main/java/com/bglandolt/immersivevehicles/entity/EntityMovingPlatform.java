package com.bglandolt.immersivevehicles.entity;

import com.bglandolt.immersivevehicles.core.DeckGeometry;
import com.bglandolt.immersivevehicles.core.PingPongPath;
import com.bglandolt.immersivevehicles.core.Vec3;
import com.bglandolt.immersivevehicles.deck.DeckRegistry;
import com.bglandolt.immersivevehicles.deck.McBox;
import com.bglandolt.immersivevehicles.structure.BlockStructure;
import io.netty.buffer.ByteBuf;
import net.minecraft.block.Block;
import net.minecraft.entity.Entity;
import net.minecraft.init.Blocks;
import net.minecraft.nbt.NBTTagCompound;
import net.minecraft.network.datasync.DataParameter;
import net.minecraft.network.datasync.DataSerializers;
import net.minecraft.network.datasync.EntityDataManager;
import net.minecraft.util.DamageSource;
import net.minecraft.util.math.AxisAlignedBB;
import net.minecraft.world.World;
import net.minecraftforge.fml.common.network.ByteBufUtils;
import net.minecraftforge.fml.common.registry.IEntityAdditionalSpawnData;
import net.minecraftforge.fml.relauncher.Side;
import net.minecraftforge.fml.relauncher.SideOnly;

import java.util.HashMap;
import java.util.HashSet;
import java.util.Map;
import java.util.Set;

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
    private BlockStructure structure = BlockStructure.flat(5, 5, Blocks.PLANKS.getDefaultState());
    private DeckGeometry geometry = DeckGeometry.flatFloor(5, 5);

    /** Set by onUpdate, consumed by DeckTicker: the world updated this deck this tick. */
    public boolean updatedThisTick;
    /** Ticks since the world last updated this deck; DeckRegistry drops it when this grows. */
    public int ticksSinceWorldUpdate;
    /** Entity ids carried last tick (grounded or airborne over the deck). */
    public Set<Integer> attached = new HashSet<>();
    /** Server only: players' own reports of where they stand on this deck: id -> {x, y, z, worldTime}. */
    public final Map<Integer, double[]> playerLocals = new HashMap<>();
    /** Server only: whether the last rider sync had anyone in it. */
    public boolean hadRidersLastSync;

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
        setPosition(p.x, p.y, p.z);
        snapRenderPositions();
    }

    // ------------------------------------------------------------------ accessors

    public DeckGeometry getGeometry() { return geometry; }

    public BlockStructure getStructure() { return structure; }

    public Vec3 getOrigin() { return McBox.pos(this); }

    public boolean hasPath() { return path != null; }

    // ------------------------------------------------------------------ movement

    /**
     * Advances the path by one tick and moves the deck. Returns the origin before the move.
     * Called by DeckTicker on both sides.
     */
    public Vec3 advance() {
        Vec3 old = getOrigin();
        pathTick++;
        Vec3 next = path.positionAt(pathTick);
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
        return old;
    }

    @Override
    public void onUpdate() {
        // No super.onUpdate(): no fire, water, portal or fall handling for a structure.
        if (path == null) {
            if (!world.isRemote) setDead();
            return;
        }
        ticksExisted++;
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
            setEntityBoundingBox(McBox.toMc(geometry.worldBounds(new Vec3(x, y, z))));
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
        }
    }

    // ------------------------------------------------------------------ entity plumbing

    @Override
    protected void entityInit() {
        dataManager.register(SYNC_TICK, 0);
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
        DeckGeometry g = read == null ? null : read.buildGeometry(world);
        if (g == null) {
            path = null; // nothing solid left (blocks from a removed mod): onUpdate removes it
            return;
        }
        structure = read;
        geometry = g;
        NBTTagCompound p = tag.getCompoundTag("Path");
        path = new PingPongPath(
                new Vec3(p.getDouble("SX"), p.getDouble("SY"), p.getDouble("SZ")),
                new Vec3(p.getDouble("DX"), p.getDouble("DY"), p.getDouble("DZ")),
                p.getDouble("Dist"), p.getDouble("Speed"), p.getInteger("Pause"));
        pathTick = tag.getLong("PathTick");
        Vec3 pos = path.positionAt(pathTick);
        setPosition(pos.x, pos.y, pos.z);
        snapRenderPositions();
    }

    @Override
    protected void writeEntityToNBT(NBTTagCompound tag) {
        write(tag, true);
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
