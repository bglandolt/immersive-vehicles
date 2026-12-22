package com.bglandolt.immersivevehicles.structure;

import com.bglandolt.immersivevehicles.IVConfig;
import com.bglandolt.immersivevehicles.block.BlockCaptainsWheel;
import com.bglandolt.immersivevehicles.core.CarrySolver;
import com.bglandolt.immersivevehicles.core.DeckGeometry;
import com.bglandolt.immersivevehicles.core.PingPongPath;
import com.bglandolt.immersivevehicles.core.PlaceTurn;
import com.bglandolt.immersivevehicles.core.Pose;
import com.bglandolt.immersivevehicles.core.PoseCarry;
import com.bglandolt.immersivevehicles.core.SaveBudget;
import com.bglandolt.immersivevehicles.core.ShipFill;
import com.bglandolt.immersivevehicles.core.Box;
import com.bglandolt.immersivevehicles.core.Vec3;
import com.bglandolt.immersivevehicles.deck.McBox;
import com.bglandolt.immersivevehicles.entity.EntityMovingPlatform;
import net.minecraft.block.Block;
import net.minecraft.block.BlockLiquid;
import net.minecraft.block.state.IBlockState;
import net.minecraft.entity.Entity;
import net.minecraft.entity.player.EntityPlayerMP;
import net.minecraft.item.ItemStack;
import net.minecraft.util.EnumFacing;
import net.minecraft.util.ResourceLocation;
import net.minecraft.util.math.AxisAlignedBB;
import net.minecraft.util.math.BlockPos;
import net.minecraftforge.fluids.IFluidBlock;
import net.minecraft.world.World;

import javax.annotation.Nullable;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

/**
 * Turning blocks into a moving structure and back, shared by /ivdeck and the captain's wheel.
 * Server only. Every change goes through the ledger first (StructureLedger), exactly as the
 * commands always did, so a crash at any point loses or duplicates nothing.
 *
 * In survival (config {@code wheelAssembly}): sneak and right-click a captain's wheel placed in the
 * world, with an empty hand, and every block joined to it (stopping at air, water and the ground,
 * {@code assemblyStopBlocks}) becomes a ship, steered from that wheel. Sneak and right-click the
 * wheel again on a still ship and it goes back into the world as blocks.
 */
public final class ShipYard {
    private ShipYard() {}

    /** Within this many degrees of a quarter turn, a structure snaps onto it when placed. */
    public static final double SNAP_DEGREES = 0.5;

    /** A refusal, with the reason to show the player. Nothing was changed. */
    public static final class Refused extends Exception {
        public Refused(String why) {
            super(why);
        }
    }

    // ------------------------------------------------------------------ placing (blocks back into the world)

    /**
     * Puts the structure back into the world as blocks, at the nearest whole block and quarter
     * turn. A steered structure more than a little off a quarter turn first turns there by itself:
     * then this returns that message and nothing is placed yet ({@code placed} false). With
     * {@code by} set (a player at the wheel, not a command), each place must be one that player could
     * build at (spawn protection, world border, adventure mode).
     */
    public static String place(World world, EntityMovingPlatform deck, @Nullable EntityPlayerMP by, boolean[] placed)
            throws Refused {
        placed[0] = false;
        if (!deck.isVerified()) throw new Refused("That structure has only just loaded; try again in a moment.");
        Pose pose = deck.getPose();
        // Blocks only go back square to the world (stage 4): within half a degree of a quarter turn
        // it snaps onto it; further off, it has to be turned there first.
        double off = Pose.yawDelta(Math.round(pose.yaw / 90.0) * 90.0, pose.yaw);
        if (deck.isSteered() && !deck.getHelm().isStill()) {
            throw new Refused("Can't place it while it moves; bring it to a stop first.");
        }
        PlaceTurn.Plan plan = PlaceTurn.plan(off, SNAP_DEGREES, deck.isSteered(), deck.canTurnItself(), deck.getHelmsmanId() < 0);
        if (plan == PlaceTurn.Plan.TURN_FIRST && deck.turnTo(Math.round(pose.yaw / 90.0) * 90.0)) {
            // A steered structure turns there by itself (the design's default), then waits.
            return String.format("Turning it %.1f degrees to the nearest quarter turn; place it again once it stops.",
                    Math.abs(off));
        }
        // A wreck or a boat aground can't turn itself: it snaps onto the nearest quarter turn (PlaceTurn).
        if (plan != PlaceTurn.Plan.PLACE) {
            throw new Refused(String.format("Can't place it: it faces %.1f degrees off a quarter turn. "
                    + "Turn it within %.1f degrees of one first.", Math.abs(off), SNAP_DEGREES));
        }
        int quarters = (int) ((((Math.round(pose.yaw / 90.0)) % 4) + 4) % 4);
        BlockStructure s = deck.getStructure();
        if (s.hiddenCount() > 0) {
            // They exist only in the structure's save: put back as blocks, they would be gone for good.
            throw new Refused(String.format("Can't place it: %d of its blocks come from a mod that isn't installed "
                    + "and would be lost. It keeps them while it moves; reinstall that mod to place it.", s.hiddenCount()));
        }
        Pose square = pose.withYaw(quarters * 90.0);
        BlockStructure turned = s.turned(quarters);
        Box foot = square.worldBounds(new Box(0, 0, 0, s.sizeX(), s.sizeY(), s.sizeZ()));
        BlockPos at = new BlockPos(Math.round(foot.minX), Math.round(foot.minY), Math.round(foot.minZ));
        // The pose the blocks end up in: snapped to the quarter turn and to whole blocks.
        Pose landed = square.withOrigin(square.origin.add(new Vec3(at.getX() - foot.minX, at.getY() - foot.minY, at.getZ() - foot.minZ)));
        BlockPos blocked = turned.findObstruction(world, at);
        if (blocked != null) {
            throw new Refused(String.format("Can't place it: something is in the way at %d %d %d.",
                    blocked.getX(), blocked.getY(), blocked.getZ()));
        }
        if (by != null) {
            BlockPos denied = firstDenied(world, by, turned, at);
            if (denied != null) {
                throw new Refused(String.format("Can't place it: you can't build at %d %d %d.",
                        denied.getX(), denied.getY(), denied.getZ()));
            }
        }
        // Whoever is aboard moves by the same small step (rounding, and the snap onto the quarter
        // turn), so they stay where they stood on it.
        AxisAlignedBB near = McBox.toMc(deck.worldBounds()).grow(1, 4, 1);
        List<Entity> aboard = new ArrayList<>();
        for (Entity e : world.getEntitiesWithinAABBExcludingEntity(deck, near)) {
            if (e.isRiding() || e instanceof EntityMovingPlatform) continue;
            if (PoseCarry.isOnOrAbove(deck.getGeometry(), pose, McBox.of(e.getEntityBoundingBox()), CarrySolver.AIR_CARRY_HEIGHT)) {
                aboard.add(e);
            }
        }
        // The ledger says PLACED before a block is set; if a block is refused anyway, everything is
        // taken back out and it keeps moving, untouched (LedgerDriver.place).
        StructureLedger ledger = StructureLedger.get(world);
        if (ledger == null) throw new Refused("No ledger for this world.");
        boolean ok = quarters == 0 ? ledger.place(deck, at) : ledger.placeTurned(deck, at, turned, quarters);
        if (!ok) {
            BlockStructure.PlaceResult result = ledger.lastPlace(deck);
            throw new Refused(String.format("Couldn't place it (%d blocks and %d chest-like blocks refused, "
                    + "perhaps a protected area). It's still moving, with everything in it.",
                    result == null ? 0 : result.failedBlocks, result == null ? 0 : result.failedTiles));
        }
        float turn = (float) Pose.yawDelta(pose.yaw, landed.yaw);
        for (Entity e : aboard) {
            Vec3 to = landed.world(pose.local(new Vec3(e.posX, e.posY, e.posZ)));
            if (e instanceof EntityPlayerMP) {
                ((EntityPlayerMP) e).connection.setPlayerLocation(to.x, to.y, to.z, e.rotationYaw + turn, e.rotationPitch);
            } else {
                e.rotationYaw += turn;
                e.setPositionAndUpdate(to.x, to.y, to.z);
            }
        }
        placed[0] = true;
        return String.format("Placed %d blocks at %d %d %d.", s.blockCount(), at.getX(), at.getY(), at.getZ());
    }

    /** First cell of the structure at {@code at} the player may not build at, or null. */
    @Nullable
    private static BlockPos firstDenied(World world, EntityPlayerMP by, BlockStructure s, BlockPos at) {
        for (int y = 0; y < s.sizeY(); y++)
            for (int z = 0; z < s.sizeZ(); z++)
                for (int x = 0; x < s.sizeX(); x++) {
                    if (s.grid().get(x, y, z) == 0) continue;
                    BlockPos p = at.add(x, y, z);
                    if (!world.isBlockModifiable(by, p) || !by.canPlayerEdit(p, EnumFacing.UP, ItemStack.EMPTY)) return p;
                }
        return null;
    }

    // ------------------------------------------------------------------ assembling from a wheel (survival)

    /**
     * The ship around the captain's wheel at {@code wheel} becomes a moving structure, steered from
     * that wheel and still where it was built. Returns the message for the player.
     */
    public static String assembleFromWheel(World world, BlockPos wheel, EntityPlayerMP by) throws Refused {
        if (!(world.getBlockState(wheel).getBlock() instanceof BlockCaptainsWheel)) throw new Refused("That isn't a captain's wheel.");
        final Set<Block> stops = stopBlocks();
        ShipFill.Result fill = ShipFill.fill((x, y, z) -> kind(world, new BlockPos(x, y, z), stops),
                wheel.getX(), wheel.getY(), wheel.getZ(), IVConfig.maxStructureSize, IVConfig.maxAssemblyBlocks);
        switch (fill.outcome) {
        case TOO_WIDE:
            throw new Refused(String.format("Too big to sail: the ship is more than %d blocks on a side (maxStructureSize). "
                    + "Is it touching a pier, a wall or a tree?", IVConfig.maxStructureSize));
        case TOO_MANY:
            throw new Refused(String.format("Too big to sail: more than %d blocks are joined to the wheel (maxAssemblyBlocks). "
                    + "Is it touching a pier, a wall or a tree?", IVConfig.maxAssemblyBlocks));
        case UNLOADED:
            throw new Refused("Part of the ship is in land that isn't loaded.");
        default:
            break;
        }
        BlockPos a = new BlockPos(fill.minX, fill.minY, fill.minZ), b = new BlockPos(fill.maxX, fill.maxY, fill.maxZ);
        for (BlockPos p : BlockPos.getAllInBox(a, b)) {
            // Every block that would move must be one this player could break.
            if (!fill.contains(p.getX(), p.getY(), p.getZ())) continue;
            if (!world.isBlockModifiable(by, p) || !by.canPlayerEdit(p, EnumFacing.UP, ItemStack.EMPTY)) {
                throw new Refused(String.format("You can't build at %d %d %d, so the ship can't be made.", p.getX(), p.getY(), p.getZ()));
            }
        }
        BlockPos[] originOut = new BlockPos[1];
        BlockStructure.CaptureReport report = new BlockStructure.CaptureReport();
        BlockStructure structure = BlockStructure.capture(world, a, b, originOut, report,
                p -> fill.contains(p.getX(), p.getY(), p.getZ()));
        if (report.problem != null) {
            BlockPos p = report.problem;
            throw new Refused(String.format("Can't make the ship: the %s at %d %d %d is only half on it.",
                    report.problemWhat, p.getX(), p.getY(), p.getZ()));
        }
        if (structure == null) throw new Refused("No blocks to sail.");
        DeckGeometry geometry = structure.buildGeometry(world);
        if (geometry == null) throw new Refused("Nothing solid on it to stand on.");
        int bytes = structure.savedBytes();
        if (!SaveBudget.fits(bytes)) {
            throw new Refused(String.format("It holds too much to save as one ship (%d KB of blocks and chest contents, "
                    + "at most %d KB). Empty some chests.", bytes / 1024, SaveBudget.MAX_STRUCTURE_BYTES / 1024));
        }
        BlockPos origin = originOut[0];
        Vec3 start = new Vec3(origin.getX(), origin.getY(), origin.getZ());
        PingPongPath still = new PingPongPath(start, new Vec3(1, 0, 0), 0, 0.1, 20, 0);
        EntityMovingPlatform deck = new EntityMovingPlatform(world, still, structure, geometry);
        if (!deck.isSteered()) throw new Refused("The wheel didn't come along, so nothing could steer it.");
        StructureLedger ledger = StructureLedger.get(world);
        if (ledger == null || !ledger.assemble(deck, origin)) {
            throw new Refused("The world refused the ship; nothing was changed.");
        }
        String kind = deck.isAirship() ? "an airship" : "a boat (it sails once afloat)";
        return String.format("%d blocks are now %s. Right-click the wheel to steer; sneak and right-click it when still "
                + "to put it back as blocks.", structure.blockCount(), kind);
    }

    private static ShipFill.Kind kind(World world, BlockPos p, Set<Block> stops) {
        if (world.isOutsideBuildHeight(p)) return ShipFill.Kind.EMPTY;
        if (!world.isBlockLoaded(p)) return ShipFill.Kind.UNKNOWN;
        IBlockState state = world.getBlockState(p);
        Block block = state.getBlock();
        if (block.isAir(state, world, p) || block instanceof BlockLiquid || block instanceof IFluidBlock) return ShipFill.Kind.EMPTY;
        if (state.getBlockHardness(world, p) < 0 || stops.contains(block)) return ShipFill.Kind.STOP;
        return ShipFill.Kind.SHIP;
    }

    private static Set<Block> stopBlocks() {
        Set<Block> out = new HashSet<>();
        for (String name : IVConfig.assemblyStopBlocks) {
            Block b = Block.REGISTRY.getObject(new ResourceLocation(name.trim()));
            if (b != null && b != net.minecraft.init.Blocks.AIR) out.add(b);
        }
        return out;
    }
}
