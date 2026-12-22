package com.bglandolt.immersivevehicles.command;

import com.bglandolt.immersivevehicles.IVConfig;
import com.bglandolt.immersivevehicles.ImmersiveVehicles;
import com.bglandolt.immersivevehicles.core.DeckGeometry;
import com.bglandolt.immersivevehicles.core.PingPongPath;
import com.bglandolt.immersivevehicles.core.Vec3;
import com.bglandolt.immersivevehicles.entity.EntityMovingPlatform;
import com.bglandolt.immersivevehicles.structure.BlockStructure;
import com.bglandolt.immersivevehicles.structure.RcstLoader;
import net.minecraft.command.CommandBase;
import net.minecraft.command.CommandException;
import net.minecraft.command.ICommandSender;
import net.minecraft.entity.player.EntityPlayerMP;
import net.minecraft.server.MinecraftServer;
import net.minecraft.util.EnumFacing;
import net.minecraft.util.math.BlockPos;
import net.minecraft.util.text.TextComponentString;

import javax.annotation.Nullable;
import java.io.File;
import java.io.IOException;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

/**
 * /ivdeck load &lt;name&gt; [distance] [speed] [forward|up|still] (stage 3): loads a Recurrent Complex
 * structure file as a moving structure, two blocks in front of you, its bottom level with your
 * feet. The file is looked up by name in the folders listed in config (structureFolders),
 * including their subfolders; ".rcst" may be left off. Recurrent Complex doesn't need to be
 * installed.
 */
final class CommandLoad {
    private static final int SEARCH_DEPTH = 4;

    private CommandLoad() {}

    static void execute(MinecraftServer server, ICommandSender sender, String[] args) throws CommandException {
        if (args.length < 2) throw new CommandException("/ivdeck load <name> [distance] [speed] [forward|up|still]");
        EntityPlayerMP player = CommandBase.getCommandSenderAsPlayer(sender);
        File file = find(server, args[1]);
        if (file == null) {
            throw new CommandException("No structure file called \"" + args[1] + "\" in "
                    + String.join(", ", IVConfig.structureFolders) + " (structureFolders in config/immersivevehicles.cfg).");
        }
        RcstLoader.Loaded loaded;
        try {
            loaded = RcstLoader.load(file);
        } catch (IOException | RuntimeException e) {
            ImmersiveVehicles.LOG.warn("Could not load structure file {}", file, e);
            throw new CommandException("Couldn't read " + file.getName() + ": " + e.getMessage());
        }
        BlockStructure s = loaded.structure;
        int limit = IVConfig.maxStructureSize;
        if (s.grid().largestSide() > limit) {
            throw new CommandException(String.format("%s is %dx%dx%d, bigger than %d blocks on a side "
                    + "(maxStructureSize in config/immersivevehicles.cfg).", file.getName(), s.sizeX(), s.sizeY(), s.sizeZ(), limit));
        }
        DeckGeometry geometry = s.buildGeometry(player.world);
        if (geometry == null) throw new CommandException(file.getName() + " has nothing solid to stand on.");
        CommandDeck.checkSaveSize(s, file.getName());

        BlockPos origin = inFrontOf(player, s);
        PingPongPath path = CommandDeck.readPath(player, args, 2,
                new Vec3(origin.getX(), origin.getY(), origin.getZ()));
        CommandDeck.checkTurn(path, geometry, s);
        if (!CommandDeck.recordAndSpawn(player.world, new EntityMovingPlatform(player.world, path, s, geometry))) {
            throw new CommandException("The world refused the moving structure.");
        }

        StringBuilder msg = new StringBuilder(String.format("Loaded %s: %d blocks (%dx%dx%d), %s.", file.getName(),
                s.blockCount(), s.sizeX(), s.sizeY(), s.sizeZ(), CommandDeck.describe(path)));
        if (loaded.markerBlocks > 0) msg.append(" Left out ").append(loaded.markerBlocks).append(" Recurrent Complex marker blocks.");
        if (loaded.unknownBlocks > 0) {
            msg.append(" Left out ").append(loaded.unknownBlocks).append(" blocks from mods not installed: ")
                    .append(String.join(", ", loaded.unknownNames.subList(0, Math.min(5, loaded.unknownNames.size()))))
                    .append(loaded.unknownNames.size() > 5 ? "..." : "").append('.');
        }
        sender.sendMessage(new TextComponentString(msg.toString()));
    }

    /** Two blocks in front of the player, centred sideways, bottom level with their feet. */
    private static BlockPos inFrontOf(EntityPlayerMP player, BlockStructure s) {
        BlockPos feet = new BlockPos(player);
        EnumFacing f = player.getHorizontalFacing();
        int x = feet.getX(), z = feet.getZ();
        switch (f) {
            case SOUTH: x -= s.sizeX() / 2; z += 2; break;
            case NORTH: x -= s.sizeX() / 2; z -= 1 + s.sizeZ(); break;
            case EAST: x += 2; z -= s.sizeZ() / 2; break;
            default: x -= 1 + s.sizeX(); z -= s.sizeZ() / 2; break; // WEST
        }
        return new BlockPos(x, feet.getY(), z);
    }

    // ------------------------------------------------------------------ finding files

    @Nullable
    static File find(MinecraftServer server, String name) {
        if (name.contains("..") || name.startsWith("/") || name.startsWith("\\") || name.contains(":")) return null;
        String fileName = name.endsWith(".rcst") ? name : name + ".rcst";
        for (String folderName : IVConfig.structureFolders) {
            File folder = server.getFile(folderName);
            if (!folder.isDirectory()) continue;
            File direct = new File(folder, fileName);
            if (direct.isFile() && inside(folder, direct)) return direct;
            File deep = search(folder, new File(fileName).getName(), SEARCH_DEPTH);
            if (deep != null) return deep;
        }
        return null;
    }

    private static boolean inside(File folder, File file) {
        try {
            return file.getCanonicalPath().startsWith(folder.getCanonicalPath() + File.separator);
        } catch (IOException e) {
            return false;
        }
    }

    @Nullable
    private static File search(File folder, String fileName, int depth) {
        File[] children = folder.listFiles();
        if (children == null) return null;
        for (File c : children) if (c.isFile() && c.getName().equalsIgnoreCase(fileName)) return c;
        if (depth <= 0) return null;
        for (File c : children) {
            if (c.isDirectory()) {
                File found = search(c, fileName, depth - 1);
                if (found != null) return found;
            }
        }
        return null;
    }

    static List<String> tabComplete(MinecraftServer server, String[] args) {
        if (args.length == 2) {
            List<String> names = new ArrayList<>();
            for (String folderName : IVConfig.structureFolders) collect(server.getFile(folderName), names, SEARCH_DEPTH);
            return CommandBase.getListOfStringsMatchingLastWord(args, names);
        }
        if (args.length == 5) return CommandBase.getListOfStringsMatchingLastWord(args, "forward", "up", "still");
        return Collections.emptyList();
    }

    private static void collect(File folder, List<String> out, int depth) {
        File[] children = folder.listFiles();
        if (children == null || out.size() > 500) return;
        for (File c : children) {
            String n = c.getName();
            if (c.isFile() && n.endsWith(".rcst")) {
                String bare = n.substring(0, n.length() - 5);
                if (!out.contains(bare)) out.add(bare);
            } else if (c.isDirectory() && depth > 0) {
                collect(c, out, depth - 1);
            }
        }
    }
}
