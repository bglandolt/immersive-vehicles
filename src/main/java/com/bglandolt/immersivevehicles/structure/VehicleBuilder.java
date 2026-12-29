package com.bglandolt.immersivevehicles.structure;

import com.bglandolt.immersivevehicles.IVConfig;
import com.bglandolt.immersivevehicles.core.Box;
import com.bglandolt.immersivevehicles.core.CarrySolver;
import com.bglandolt.immersivevehicles.core.DeckGeometry;
import com.bglandolt.immersivevehicles.core.FloodFill;
import com.bglandolt.immersivevehicles.core.PingPongPath;
import com.bglandolt.immersivevehicles.core.PlaceTurn;
import com.bglandolt.immersivevehicles.core.Pose;
import com.bglandolt.immersivevehicles.core.PoseCarry;
import com.bglandolt.immersivevehicles.core.SaveBudget;
import com.bglandolt.immersivevehicles.core.Vec3;
import com.bglandolt.immersivevehicles.deck.McBox;
import com.bglandolt.immersivevehicles.entity.EntityMovingPlatform;
import net.minecraft.block.Block;
import net.minecraft.block.BlockLiquid;
import net.minecraft.block.state.IBlockState;
import net.minecraft.entity.Entity;
import net.minecraft.entity.player.EntityPlayer;
import net.minecraft.entity.player.EntityPlayerMP;
import net.minecraft.item.ItemStack;
import net.minecraft.util.EnumFacing;
import net.minecraft.util.EnumHand;
import net.minecraft.util.math.AxisAlignedBB;
import net.minecraft.util.math.BlockPos;
import net.minecraft.world.World;
import net.minecraftforge.common.MinecraftForge;
import net.minecraftforge.common.util.BlockSnapshot;
import net.minecraftforge.event.world.BlockEvent;
import net.minecraftforge.fluids.IFluidBlock;

import javax.annotation.Nullable;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

/**
 * Making a moving structure out of a ship built in the world, and putting one back as blocks.
 * Shared by the captain's wheel (survival: sneak and right-click it) and the /ivdeck commands, so
 * both go through the same checks and the same ledger steps. Server only.
 */
public final class VehicleBuilder {
    private VehicleBuilder() {}

    /** Why nothing was done; the message is shown to the player. */
    public static final class Refused extends Exception {
        public Refused(String message) { super(message); }
    }

    /** A structure this close to a quarter turn (degrees) snaps onto it to be placed. */
    public static final double SNAP_DEGREES = 0.5;

    // ------------------------------------------------------------------ from the wheel

    /**
     * The ship built around a captain's wheel at {@code wheel} becomes a moving structure, still,
     * where it was built, steered from that wheel. Its blocks are every block joined to the wheel,
     * leaving out air, liquids, unbreakable blocks and the ground and plants it rests on
     * ({@code assembleSkipBlocks}). Refused, with nothing changed, if it is too big, runs into
     * unloaded chunks, or a protection mod says the player may not break one of its blocks.
     * Returns how many blocks it took.
     */
    public static int assembleFromWheel(EntityPlayerMP player, BlockPos wheel) throws Refused {
        World world = player.world;
        Set<String> skip = new HashSet<>(Arrays.asList(IVConfig.assembleSkipBlocks));
        BlockPos.MutableBlockPos m = new BlockPos.MutableBlockPos();
        FloodFill.Result found = FloodFill.fill(new FloodFill.Cells() {
            @Override
            public boolean loaded(int x, int y, int z) {
                return world.isBlockLoaded(m.setPos(x, y, z));
            }

            @Override
            public boolean part(int x, int y, int z) {
                m.setPos(x, y, z);
                IBlockState st = world.getBlockState(m);
                Block b = st.getBlock();
                if (b.isAir(st, world, m) || b instanceof BlockLiquid || b instanceof IFluidBlock) return false;
                if (st.getBlockHardness(world, m) < 0) return false;
                return b.getRegistryName() == null || !skip.contains(b.getRegistryName().toString());
            }
        }, wheel.getX(), wheel.getY(), wheel.getZ(), IVConfig.maxAssembleBlocks, IVConfig.maxStructureSize);
        switch (found.outcome) {
            case TOO_MANY:
                throw new Refused("This ship has more than " + IVConfig.maxAssembleBlocks + " blocks (maxAssembleBlocks): is it "
                        + "touching a building or a tree?");
            case TOO_WIDE:
                throw new Refused("This ship is wider than " + IVConfig.maxStructureSize + " blocks (maxStructureSize): is it "
                        + "touching a building or a tree?");
            case UNLOADED:
                throw new Refused("Part of this ship is too far away to be loaded.");
            default:
                break;
        }
        if (found.cells.size() < 2) throw new Refused("There is no ship built around this wheel.");
        BlockPos a = new BlockPos(found.minX, found.minY, found.minZ), b = new BlockPos(found.maxX, found.maxY, found.maxZ);
        BlockPos[] originOut = new BlockPos[1];
        BlockStructure.CaptureReport report = new BlockStructure.CaptureReport();
        BlockStructure structure = BlockStructure.capture(world, a, b, found.cells, originOut, report);
        if (report.problem != null) {
            BlockPos p = report.problem;
            throw new Refused(String.format("The %s at %d %d %d is only half part of the ship; include both halves or remove it.",
                    report.problemWhat, p.getX(), p.getY(), p.getZ()));
        }
        if (structure == null) throw new Refused("There is no ship built around this wheel.");
        DeckGeometry geometry = structure.buildGeometry(world);
        if (geometry == null) throw new Refused("Nothing solid in this ship to stand on.");
        checkSaveSize(structure, "This ship");
        for (long c : found.cells) {
            checkMayEdit(player, new BlockPos(FloodFill.unpackX(c), FloodFill.unpackY(c), FloodFill.unpackZ(c)));
        }
        // Asked last, once every other check has passed: other mods act on a break event as it is posted (ToroQuest
        // counts it as vandalism in a village), so a ship refused for another reason mustn't have posted any.
        if (IVConfig.askProtectionMods) {
            for (long c : found.cells) {
                BlockPos p = new BlockPos(FloodFill.unpackX(c), FloodFill.unpackY(c), FloodFill.unpackZ(c));
                BlockEvent.BreakEvent ev = new BlockEvent.BreakEvent(world, p, world.getBlockState(p), player);
                if (MinecraftForge.EVENT_BUS.post(ev)) {
                    throw new Refused(String.format("You may not take the block at %d %d %d (a protected area?).",
                            p.getX(), p.getY(), p.getZ()));
                }
            }
        }
        BlockPos origin = originOut[0];
        Vec3 start = new Vec3(origin.getX(), origin.getY(), origin.getZ());
        PingPongPath still = new PingPongPath(start, new Vec3(1, 0, 0), 0, 0.1, 20, 0);
        EntityMovingPlatform deck = new EntityMovingPlatform(world, still, structure, geometry);
        StructureLedger ledger = StructureLedger.get(world);
        if (ledger == null || !ledger.assemble(deck, origin)) {
            throw new Refused("The world refused the ship; nothing was changed.");
        }
        return structure.blockCount();
    }

    /**
     * Vanilla's own rules, which no break or place event covers: the server's spawn protection, the
     * world border, and adventure mode.
     */
    private static void checkMayEdit(EntityPlayerMP player, BlockPos p) throws Refused {
        if (!player.world.isBlockModifiable(player, p) || !player.canPlayerEdit(p, EnumFacing.UP, ItemStack.EMPTY)) {
            throw new Refused(String.format("You may not build at %d %d %d (spawn protection, the world border or adventure mode).",
                    p.getX(), p.getY(), p.getZ()));
        }
    }

    /**
     * Refuses a structure whose save wouldn't fit in a chunk (see SaveBudget): Minecraft would
     * skip that chunk's saves without an error and its chests would go back to an old save.
     */
    public static void checkSaveSize(BlockStructure s, String what) throws Refused {
        int bytes = s.savedBytes();
        if (!SaveBudget.fits(bytes)) {
            throw new Refused(String.format("%s holds too much to save as one moving structure (%d KB of blocks "
                    + "and chest contents, at most %d KB). Use a smaller area or fewer full chests; nothing was changed.",
                    what, bytes / 1024, SaveBudget.MAX_STRUCTURE_BYTES / 1024));
        }
        int sent = s.spawnBytes();
        if (!SaveBudget.spawnFits(sent)) {
            // Its save may fit compressed while its blocks, sent whole, would get every player who sees it kicked.
            throw new Refused(String.format("%s is too big to send to players (%d KB of blocks, at most %d KB). Use a "
                    + "smaller area; nothing was changed.", what, sent / 1024, SaveBudget.MAX_SPAWN_BYTES / 1024));
        }
    }

    // ------------------------------------------------------------------ back to blocks

    /** What {@link #place} did. */
    public static final class Placed {
        /** Null if it only started turning to the nearest quarter turn (place again once it stops). */
        @Nullable public final BlockPos at;
        public final double turning;
        public final int blocks;

        Placed(@Nullable BlockPos at, double turning, int blocks) {
            this.at = at;
            this.turning = turning;
            this.blocks = blocks;
        }
    }

    /**
     * Puts a structure back into the world as normal blocks, at the nearest whole block and quarter
     * turn, with whoever is aboard moved by the same small step. A steered structure off a quarter
     * turn first turns there by itself ({@link Placed#at} is then null). {@code asker} is the
     * player doing it from the wheel (protection mods are asked), or null for the command.
     */
    public static Placed place(EntityMovingPlatform deck, @Nullable EntityPlayerMP asker) throws Refused {
        World world = deck.world;
        if (!deck.isVerified()) throw new Refused("That structure has only just loaded; try again in a moment.");
        Pose pose = deck.getPose();
        // Blocks only go back square to the world (stage 4): within half a degree of a quarter turn
        // it snaps onto it; further off, it has to be turned there first.
        double off = Pose.yawDelta(Math.round(pose.yaw / 90.0) * 90.0, pose.yaw);
        if (deck.isSteered() && !deck.getHelm().isStill()) {
            throw new Refused("Can't put it back while it moves; bring it to a stop first.");
        }
        PlaceTurn.Plan plan = PlaceTurn.plan(off, SNAP_DEGREES, deck.isSteered(), deck.canTurnItself(), deck.getHelmsmanId() < 0);
        if (plan == PlaceTurn.Plan.TURN_FIRST && deck.turnTo(Math.round(pose.yaw / 90.0) * 90.0)) {
            return new Placed(null, Math.abs(off), 0);
        }
        // A wreck or a boat aground can't turn itself: it snaps onto the nearest quarter turn (PlaceTurn).
        if (plan != PlaceTurn.Plan.PLACE) {
            throw new Refused(String.format("Can't put it back: it faces %.1f degrees off a quarter turn. "
                    + "Turn it within %.1f degrees of one first.", Math.abs(off), SNAP_DEGREES));
        }
        int quarters = (int) ((((Math.round(pose.yaw / 90.0)) % 4) + 4) % 4);
        BlockStructure s = deck.getStructure();
        if (s.hiddenCount() > 0) {
            // They exist only in the structure's save: put back as blocks, they would be gone for good.
            throw new Refused(String.format("Can't put it back: %d of its blocks come from a mod that isn't installed "
                    + "and would be lost. It keeps them while it moves; reinstall that mod to place it.", s.hiddenCount()));
        }
        Pose square = pose.withYaw(quarters * 90.0);
        BlockStructure placed = s.turned(quarters);
        Box foot = square.worldBounds(new Box(0, 0, 0, s.sizeX(), s.sizeY(), s.sizeZ()));
        BlockPos at = new BlockPos(Math.round(foot.minX), Math.round(foot.minY), Math.round(foot.minZ));
        // The pose the blocks end up in: snapped to the quarter turn and to whole blocks.
        Pose landed = square.withOrigin(square.origin.add(new Vec3(at.getX() - foot.minX, at.getY() - foot.minY, at.getZ() - foot.minZ)));
        BlockPos blocked = placed.findObstruction(world, at);
        if (blocked != null) {
            throw new Refused(String.format("Can't put it back: something is in the way at %d %d %d.",
                    blocked.getX(), blocked.getY(), blocked.getZ()));
        }
        if (asker != null) {
            for (int y = 0; y < placed.sizeY(); y++)
                for (int z = 0; z < placed.sizeZ(); z++)
                    for (int x = 0; x < placed.sizeX(); x++) {
                        if (placed.grid().get(x, y, z) != 0) checkMayEdit(asker, at.add(x, y, z));
                    }
        }
        if (asker != null && IVConfig.askProtectionMods) {
            for (int y = 0; y < placed.sizeY(); y++)
                for (int z = 0; z < placed.sizeZ(); z++)
                    for (int x = 0; x < placed.sizeX(); x++) {
                        if (placed.grid().get(x, y, z) == 0) continue;
                        BlockPos p = at.add(x, y, z);
                        BlockEvent.PlaceEvent ev = new BlockEvent.PlaceEvent(BlockSnapshot.getBlockSnapshot(world, p),
                                world.getBlockState(p.down()), asker, EnumHand.MAIN_HAND);
                        if (MinecraftForge.EVENT_BUS.post(ev)) {
                            throw new Refused(String.format("You may not build at %d %d %d (a protected area?).",
                                    p.getX(), p.getY(), p.getZ()));
                        }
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
        // No chest aboard may change while its items are moved into the world's chests.
        deck.closeChests();
        // The ledger says PLACED before a block is set; if a block is refused anyway, everything is
        // taken back out and it keeps moving, untouched (LedgerDriver.place).
        StructureLedger ledger = StructureLedger.get(world);
        if (ledger == null) throw new Refused("No ledger for this world.");
        boolean ok = quarters == 0 ? ledger.place(deck, at) : ledger.placeTurned(deck, at, placed, quarters);
        if (!ok) {
            BlockStructure.PlaceResult result = ledger.lastPlace(deck);
            throw new Refused(String.format("Couldn't put it back (%d blocks and %d chest-like blocks refused, "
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
        return new Placed(at, 0, s.blockCount());
    }

    /**
     * Answers a wheel use with a sound only that player hears, never with text (the owner's rule: no status lines for
     * what the game can show). A click when it worked, a low note when it was refused; the reason goes to the game log (latest.log).
     */
    public static void tell(EntityPlayer player, boolean worked, String reason) {
        if (!worked) com.bglandolt.immersivevehicles.ImmersiveVehicles.LOG.info("Wheel use refused for {}: {}", player.getName(), reason);
        if (!(player instanceof net.minecraft.entity.player.EntityPlayerMP)) return;
        net.minecraft.util.SoundEvent sound = worked ? net.minecraft.init.SoundEvents.BLOCK_WOOD_BUTTON_CLICK_ON
                : net.minecraft.init.SoundEvents.BLOCK_NOTE_BASS;
        ((net.minecraft.entity.player.EntityPlayerMP) player).connection.sendPacket(new net.minecraft.network.play.server.SPacketSoundEffect(
                sound, net.minecraft.util.SoundCategory.PLAYERS, player.posX, player.posY, player.posZ, 0.6F, worked ? 1.0F : 0.7F));
    }
}
