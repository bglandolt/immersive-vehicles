package com.bglandolt.immersivevehicles.command;

import com.bglandolt.immersivevehicles.IVConfig;
import com.bglandolt.immersivevehicles.core.CarrySolver;
import com.bglandolt.immersivevehicles.core.DeckGeometry;
import com.bglandolt.immersivevehicles.core.SaveBudget;
import com.bglandolt.immersivevehicles.core.PingPongPath;
import com.bglandolt.immersivevehicles.core.PlaceTurn;
import com.bglandolt.immersivevehicles.core.Pose;
import com.bglandolt.immersivevehicles.core.PoseCarry;
import com.bglandolt.immersivevehicles.core.Box;
import com.bglandolt.immersivevehicles.core.Vec3;
import com.bglandolt.immersivevehicles.deck.McBox;
import com.bglandolt.immersivevehicles.entity.EntityMovingPlatform;
import com.bglandolt.immersivevehicles.structure.BlockStructure;
import com.bglandolt.immersivevehicles.structure.StructureLedger;
import net.minecraft.command.CommandBase;
import net.minecraft.command.CommandException;
import net.minecraft.command.ICommandSender;
import net.minecraft.command.WrongUsageException;
import net.minecraft.entity.Entity;
import net.minecraft.entity.player.EntityPlayer;
import net.minecraft.entity.player.EntityPlayerMP;
import net.minecraft.init.Blocks;
import net.minecraft.server.MinecraftServer;
import net.minecraft.util.EnumFacing;
import net.minecraft.util.math.AxisAlignedBB;
import net.minecraft.util.math.BlockPos;
import net.minecraft.util.math.MathHelper;
import net.minecraft.util.text.TextComponentString;
import net.minecraft.world.World;

import javax.annotation.Nullable;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

/**
 * Test commands (operators only).
 * <pre>
 * /ivdeck spawn [distance=16] [speed=0.1] [forward|up|still] [turn=0]
 *     5x5 oak deck whose top is level with your feet, centred on you.
 * /ivdeck assemble &lt;x1 y1 z1&gt; &lt;x2 y2 z2&gt; [distance=16] [speed=0.1] [forward|up|still]
 *     turns the blocks between the two corners into a moving structure (stage 2). ~ works.
 * /ivdeck place
 *     puts the nearest structure back into the world as normal blocks, at the nearest whole block.
 * /ivdeck clear confirm
 *     removes every loaded moving structure in your world. Copies are kept in the world's
 *     data/immersivevehicles/removed folder.
 * /ivdeck ledger
 *     lists the structures the crash-safety ledger knows about in your world.
 * /ivdeck load &lt;name&gt; [distance] [speed] [forward|up|still]
 *     loads a Recurrent Complex .rcst file as a moving structure in front of you (stage 3).
 * </pre>
 * "forward" is the way you face; "up" is an elevator; "still" stays where it is. "turn" (stage 4)
 * swings it that many degrees over each leg and back, as it moves.
 *
 * Every command that makes or removes a structure records it in the world's ledger
 * (StructureLedger) before touching the world, so a crash at any point loses or duplicates nothing.
 */
public class CommandDeck extends CommandBase {
    private static final int SIZE = 5;
    /** A structure this close to a quarter turn (degrees) snaps onto it to be placed. */
    static final double SNAP_DEGREES = 0.5;

    @Override
    public String getName() {
        return "ivdeck";
    }

    @Override
    public String getUsage(ICommandSender sender) {
        return "/ivdeck spawn [distance] [speed] [forward|up|still] [turn]  |  /ivdeck assemble <x1 y1 z1> <x2 y2 z2> "
                + "[distance] [speed] [forward|up|still] [turn]  |  /ivdeck load <name> [distance] [speed] [forward|up|still] [turn]  |  "
                + "/ivdeck place  |  /ivdeck clear confirm  |  /ivdeck ledger";
    }

    @Override
    public int getRequiredPermissionLevel() {
        return 2;
    }

    @Override
    public void execute(MinecraftServer server, ICommandSender sender, String[] args) throws CommandException {
        if (args.length == 0) throw new WrongUsageException(getUsage(sender));
        switch (args[0]) {
            case "spawn": spawn(sender, args); break;
            case "assemble": assemble(sender, args); break;
            case "place": place(sender); break;
            case "clear": clear(sender, args); break;
            case "ledger": ledger(sender); break;
            case "load": CommandLoad.execute(server, sender, args); break;
            default: throw new WrongUsageException(getUsage(sender));
        }
    }

    // ------------------------------------------------------------------ helpers

    /**
     * Reads [distance] [speed] [forward|up|still] [turn] starting at {@code from}. Turn (stage 4):
     * degrees the structure turns over each leg of its path and back, so it swings as it goes.
     */
    static PingPongPath readPath(EntityPlayerMP player, String[] args, int from, Vec3 start) throws CommandException {
        double distance = args.length > from ? parseDouble(args[from], 0, 256) : 16;
        double speed = args.length > from + 1 ? parseDouble(args[from + 1], 0.01, 0.5) : 0.1;
        String mode = args.length > from + 2 ? args[from + 2] : "forward";
        Vec3 dir;
        if ("up".equals(mode)) {
            dir = new Vec3(0, 1, 0);
        } else {
            EnumFacing f = player.getHorizontalFacing();
            dir = new Vec3(f.getFrontOffsetX(), 0, f.getFrontOffsetZ());
        }
        if ("still".equals(mode)) distance = 0;
        double turn = args.length > from + 3 ? parseDouble(args[from + 3], -720, 720) : 0;
        if (turn != 0 && distance == 0) throw new CommandException("A structure that stands still can't swing; give it a distance.");
        return new PingPongPath(start, dir, distance, speed, 20, turn);
    }

    /** Refuses a swing faster than the structure's size allows (its far corner must move under a block a tick). */
    static void checkTurn(PingPongPath path, DeckGeometry geometry, BlockStructure s) throws CommandException {
        double max = Pose.maxTurnRate(Pose.radius(geometry.localBounds(), Pose.pivotFor(s.sizeX(), s.sizeZ())));
        if (path.turnRate() > max) {
            throw new CommandException(String.format("That swing is %.2f degrees a tick; a structure this size turns at most "
                    + "%.2f. Use a slower speed, a longer distance or a smaller turn.", path.turnRate(), max));
        }
    }

    static String describe(PingPongPath path) {
        if (path.distance == 0) return "standing still";
        String turn = path.turn == 0 ? "" : String.format(", turning %.0f degrees and back", path.turn);
        return String.format("moving %.0f blocks and back at %.2f blocks/tick%s", path.distance, path.speed, turn);
    }

    /**
     * Records a new structure in the ledger, then spawns it. If the world refuses the entity, the
     * ledger entry is dropped again and nothing changed. Returns false in that case.
     */
    static boolean recordAndSpawn(World world, EntityMovingPlatform deck) {
        StructureLedger ledger = StructureLedger.get(world);
        return ledger != null ? ledger.spawnNew(deck) : world.spawnEntity(deck);
    }

    // ------------------------------------------------------------------ subcommands

    private void spawn(ICommandSender sender, String[] args) throws CommandException {
        EntityPlayerMP player = getCommandSenderAsPlayer(sender);
        BlockPos feet = new BlockPos(player);
        Vec3 start = new Vec3(feet.getX() - SIZE / 2, MathHelper.floor(player.posY) - 1, feet.getZ() - SIZE / 2);
        PingPongPath path = readPath(player, args, 1, start);
        BlockStructure flat = BlockStructure.flat(SIZE, SIZE, Blocks.PLANKS.getDefaultState());
        DeckGeometry floor = DeckGeometry.flatFloor(SIZE, SIZE);
        checkTurn(path, floor, flat);
        EntityMovingPlatform deck = new EntityMovingPlatform(player.world, path, flat, floor);
        if (!recordAndSpawn(player.world, deck)) throw new CommandException("The world refused the deck.");
        sender.sendMessage(new TextComponentString("Deck spawned, " + describe(path) + "."));
    }

    private void assemble(ICommandSender sender, String[] args) throws CommandException {
        if (args.length < 7) throw new WrongUsageException(getUsage(sender));
        EntityPlayerMP player = getCommandSenderAsPlayer(sender);
        World world = player.world;
        BlockPos a = parseBlockPos(sender, args, 1, false);
        BlockPos b = parseBlockPos(sender, args, 4, false);
        int limit = IVConfig.maxStructureSize;
        if (Math.abs(a.getX() - b.getX()) >= limit || Math.abs(a.getY() - b.getY()) >= limit
                || Math.abs(a.getZ() - b.getZ()) >= limit) {
            throw new CommandException("That area is bigger than " + limit + " blocks on a side "
                    + "(maxStructureSize in config/immersivevehicles.cfg).");
        }
        if (!world.isAreaLoaded(a, b)) throw new CommandException("Part of that area isn't loaded.");

        BlockPos[] originOut = new BlockPos[1];
        BlockStructure.CaptureReport report = new BlockStructure.CaptureReport();
        BlockStructure structure = BlockStructure.capture(world, a, b, originOut, report);
        if (report.problem != null) {
            BlockPos p = report.problem;
            throw new CommandException(String.format("Can't assemble: the %s at %d %d %d has its other half outside the area "
                    + "(or is in mid-move). Include both halves or remove it first.", report.problemWhat, p.getX(), p.getY(), p.getZ()));
        }
        if (structure == null) throw new CommandException("No blocks found in that area.");
        DeckGeometry geometry = structure.buildGeometry(world);
        if (geometry == null) throw new CommandException("Nothing solid in that area to stand on.");
        checkSaveSize(structure, "That area");
        BlockPos origin = originOut[0];

        Vec3 start = new Vec3(origin.getX(), origin.getY(), origin.getZ());
        PingPongPath path = readPath(player, args, 7, start);
        checkTurn(path, geometry, structure);
        // Backup and ledger first, then the entity, then the blocks go and those chunks are saved
        // (StructureLedger / LedgerDriver.assemble): after a crash at any point the ledger says who
        // owns the blocks and the world is repaired to match.
        EntityMovingPlatform deck = new EntityMovingPlatform(world, path, structure, geometry);
        StructureLedger ledger = StructureLedger.get(world);
        if (ledger == null || !ledger.assemble(deck, origin)) {
            throw new CommandException("The world refused the moving structure; nothing was changed.");
        }

        String skipped = "";
        if (report.liquids > 0) skipped += ", left out " + report.liquids + " liquid";
        if (report.unbreakable > 0) skipped += ", left out " + report.unbreakable + " unbreakable";
        sender.sendMessage(new TextComponentString(String.format("Assembled %d blocks (%dx%dx%d)%s, %s.",
                structure.blockCount(), structure.sizeX(), structure.sizeY(), structure.sizeZ(), skipped, describe(path))));
    }

    /**
     * Refuses a structure whose save wouldn't fit in a chunk (see SaveBudget): Minecraft would
     * skip that chunk's saves without an error and its chests would go back to an old save.
     */
    static void checkSaveSize(BlockStructure s, String what) throws CommandException {
        int bytes = s.savedBytes();
        if (!SaveBudget.fits(bytes)) {
            throw new CommandException(String.format("%s holds too much to save as one moving structure (%d KB of blocks "
                    + "and chest contents, at most %d KB). Use a smaller area or fewer full chests; nothing was changed.",
                    what, bytes / 1024, SaveBudget.MAX_STRUCTURE_BYTES / 1024));
        }
    }

    private void place(ICommandSender sender) throws CommandException {
        EntityPlayerMP player = getCommandSenderAsPlayer(sender);
        World world = player.world;
        EntityMovingPlatform deck = nearest(world, player, 48);
        if (deck == null) throw new CommandException("No moving structure within 48 blocks.");
        if (!deck.isVerified()) throw new CommandException("That structure has only just loaded; try again in a moment.");
        Pose pose = deck.getPose();
        // Blocks only go back square to the world (stage 4): within half a degree of a quarter turn
        // it snaps onto it; further off, it has to be turned there first.
        double off = Pose.yawDelta(Math.round(pose.yaw / 90.0) * 90.0, pose.yaw);
        if (deck.isSteered() && !deck.getHelm().isStill()) {
            throw new CommandException("Can't place it while it moves; bring it to a stop first.");
        }
        PlaceTurn.Plan plan = PlaceTurn.plan(off, SNAP_DEGREES, deck.isSteered(), deck.canTurnItself(), deck.getHelmsmanId() < 0);
        if (plan == PlaceTurn.Plan.TURN_FIRST && deck.turnTo(Math.round(pose.yaw / 90.0) * 90.0)) {
            // A steered structure turns there by itself (the design's default), then waits.
            sender.sendMessage(new TextComponentString(String.format("Turning it %.1f degrees to the nearest quarter turn; "
                    + "place it again once it stops.", Math.abs(off))));
            return;
        }
        // A wreck or a boat aground can't turn itself: it snaps onto the nearest quarter turn (PlaceTurn).
        if (plan != PlaceTurn.Plan.PLACE) {
            throw new CommandException(String.format("Can't place it: it faces %.1f degrees off a quarter turn. "
                    + "Turn it within %.1f degrees of one first.", Math.abs(off), SNAP_DEGREES));
        }
        int quarters = (int) ((((Math.round(pose.yaw / 90.0)) % 4) + 4) % 4);
        BlockStructure s = deck.getStructure();
        if (s.hiddenCount() > 0) {
            // They exist only in the structure's save: put back as blocks, they would be gone for good.
            throw new CommandException(String.format("Can't place it: %d of its blocks come from a mod that isn't installed "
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
            throw new CommandException(String.format("Can't place it: something is in the way at %d %d %d.",
                    blocked.getX(), blocked.getY(), blocked.getZ()));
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
        if (ledger == null) throw new CommandException("No ledger for this world.");
        boolean ok = quarters == 0 ? ledger.place(deck, at) : ledger.placeTurned(deck, at, placed, quarters);
        if (!ok) {
            BlockStructure.PlaceResult result = ledger.lastPlace(deck);
            throw new CommandException(String.format("Couldn't place it (%d blocks and %d chest-like blocks refused, "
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
        sender.sendMessage(new TextComponentString(String.format("Placed %d blocks at %d %d %d.",
                s.blockCount(), at.getX(), at.getY(), at.getZ())));
    }

    private void clear(ICommandSender sender, String[] args) throws CommandException {
        World world = sender.getEntityWorld();
        List<EntityMovingPlatform> found = new ArrayList<>();
        for (Entity e : world.loadedEntityList) {
            if (e instanceof EntityMovingPlatform && !e.isDead) found.add((EntityMovingPlatform) e);
        }
        if (args.length < 2 || !"confirm".equals(args[1])) {
            throw new CommandException("This removes all " + found.size() + " moving structure(s) loaded in this world, "
                    + "with everything in them. Type /ivdeck clear confirm to do it.");
        }
        StructureLedger ledger = StructureLedger.get(world);
        for (EntityMovingPlatform deck : found) {
            if (ledger != null) ledger.clear(deck, "/ivdeck clear");
            else deck.removeByLedger();
        }
        sender.sendMessage(new TextComponentString("Removed " + found.size() + " moving structure(s). "
                + "Copies are in this world's data/immersivevehicles/removed folder."));
    }

    private void ledger(ICommandSender sender) {
        StructureLedger ledger = StructureLedger.get(sender.getEntityWorld());
        List<String> lines = ledger == null ? Collections.<String>emptyList() : ledger.describe();
        sender.sendMessage(new TextComponentString(lines.size() + " structure(s) in this world's ledger."));
        for (String l : lines.subList(0, Math.min(20, lines.size()))) sender.sendMessage(new TextComponentString(l));
    }

    @Nullable
    private static EntityMovingPlatform nearest(World world, Entity from, double range) {
        EntityMovingPlatform best = null;
        double bestDist = range * range;
        for (Entity e : world.loadedEntityList) {
            if (!(e instanceof EntityMovingPlatform) || e.isDead) continue;
            EntityMovingPlatform d = (EntityMovingPlatform) e;
            AxisAlignedBB bb = McBox.toMc(d.worldBounds());
            double cx = MathHelper.clamp(from.posX, bb.minX, bb.maxX);
            double cy = MathHelper.clamp(from.posY, bb.minY, bb.maxY);
            double cz = MathHelper.clamp(from.posZ, bb.minZ, bb.maxZ);
            double dist = from.getDistanceSq(cx, cy, cz);
            if (dist <= bestDist) {
                bestDist = dist;
                best = d;
            }
        }
        return best;
    }

    @Override
    public List<String> getTabCompletions(MinecraftServer server, ICommandSender sender, String[] args,
                                          @Nullable BlockPos targetPos) {
        if (args.length == 1) return getListOfStringsMatchingLastWord(args, "spawn", "assemble", "place", "clear", "load", "ledger");
        if ("clear".equals(args[0]) && args.length == 2) return getListOfStringsMatchingLastWord(args, "confirm");
        if ("assemble".equals(args[0]) && args.length >= 2 && args.length <= 7) {
            return getTabCompletionCoordinate(args, args.length <= 4 ? 1 : 4, targetPos);
        }
        if (("spawn".equals(args[0]) && args.length == 4) || ("assemble".equals(args[0]) && args.length == 10)) {
            return getListOfStringsMatchingLastWord(args, "forward", "up", "still");
        }
        if ("load".equals(args[0])) return CommandLoad.tabComplete(server, args);
        return Collections.emptyList();
    }
}
