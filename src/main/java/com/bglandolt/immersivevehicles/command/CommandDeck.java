package com.bglandolt.immersivevehicles.command;

import com.bglandolt.immersivevehicles.core.PingPongPath;
import com.bglandolt.immersivevehicles.core.Vec3;
import com.bglandolt.immersivevehicles.entity.EntityMovingPlatform;
import net.minecraft.command.CommandBase;
import net.minecraft.command.CommandException;
import net.minecraft.command.ICommandSender;
import net.minecraft.command.WrongUsageException;
import net.minecraft.entity.Entity;
import net.minecraft.entity.player.EntityPlayerMP;
import net.minecraft.init.Blocks;
import net.minecraft.server.MinecraftServer;
import net.minecraft.util.EnumFacing;
import net.minecraft.util.math.BlockPos;
import net.minecraft.util.math.MathHelper;
import net.minecraft.util.text.TextComponentString;

import javax.annotation.Nullable;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

/**
 * Test command for stage 1 (operators only).
 * <pre>
 * /ivdeck spawn [distance=16] [speed=0.1] [forward|up]
 *     5x5 oak deck whose top is level with your feet, centred on you, travelling back and forth
 *     along the way you face (or straight up) and pausing 1 second at each end.
 * /ivdeck clear
 *     removes every deck in your world.
 * </pre>
 */
public class CommandDeck extends CommandBase {
    private static final int SIZE = 5;

    @Override
    public String getName() {
        return "ivdeck";
    }

    @Override
    public String getUsage(ICommandSender sender) {
        return "/ivdeck spawn [distance 1-64] [speed 0.01-0.5 blocks/tick] [forward|up]  |  /ivdeck clear";
    }

    @Override
    public int getRequiredPermissionLevel() {
        return 2;
    }

    @Override
    public void execute(MinecraftServer server, ICommandSender sender, String[] args) throws CommandException {
        if (args.length == 0) throw new WrongUsageException(getUsage(sender));
        if ("spawn".equals(args[0])) {
            EntityPlayerMP player = getCommandSenderAsPlayer(sender);
            double distance = args.length > 1 ? parseDouble(args[1], 1, 64) : 16;
            double speed = args.length > 2 ? parseDouble(args[2], 0.01, 0.5) : 0.1;
            boolean up = args.length > 3 && "up".equals(args[3]);
            Vec3 dir;
            if (up) {
                dir = new Vec3(0, 1, 0);
            } else {
                EnumFacing f = player.getHorizontalFacing();
                dir = new Vec3(f.getFrontOffsetX(), 0, f.getFrontOffsetZ());
            }
            BlockPos feet = new BlockPos(player);
            Vec3 start = new Vec3(feet.getX() - SIZE / 2, MathHelper.floor(player.posY) - 1, feet.getZ() - SIZE / 2);
            EntityMovingPlatform deck = new EntityMovingPlatform(player.world,
                    new PingPongPath(start, dir, distance, speed, 20), SIZE, SIZE, Blocks.PLANKS.getDefaultState());
            player.world.spawnEntity(deck);
            sender.sendMessage(new TextComponentString(String.format(
                    "Deck spawned: %dx%d, %.0f blocks %s at %.2f blocks/tick.", SIZE, SIZE, distance,
                    up ? "up" : "forward", speed)));
        } else if ("clear".equals(args[0])) {
            int removed = 0;
            for (Entity e : new ArrayList<>(sender.getEntityWorld().loadedEntityList)) {
                if (e instanceof EntityMovingPlatform) {
                    e.setDead();
                    removed++;
                }
            }
            sender.sendMessage(new TextComponentString("Removed " + removed + " deck(s)."));
        } else {
            throw new WrongUsageException(getUsage(sender));
        }
    }

    @Override
    public List<String> getTabCompletions(MinecraftServer server, ICommandSender sender, String[] args,
                                          @Nullable BlockPos targetPos) {
        if (args.length == 1) return getListOfStringsMatchingLastWord(args, "spawn", "clear");
        if (args.length == 4 && "spawn".equals(args[0])) return getListOfStringsMatchingLastWord(args, "forward", "up");
        return Collections.emptyList();
    }
}
