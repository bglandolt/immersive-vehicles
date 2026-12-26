package com.bglandolt.immersivevehicles.structure;

import com.bglandolt.immersivevehicles.ImmersiveVehicles;
import com.bglandolt.immersivevehicles.core.BlockGrid;
import com.bglandolt.immersivevehicles.core.Box;
import com.bglandolt.immersivevehicles.core.DeckGeometry;
import com.bglandolt.immersivevehicles.core.HiddenCells;
import com.bglandolt.immersivevehicles.core.LedgerRules;
import com.bglandolt.immersivevehicles.core.PlaceOrder;
import com.bglandolt.immersivevehicles.core.SaveBudget;
import net.minecraft.block.Block;
import net.minecraft.block.BlockBed;
import net.minecraft.block.BlockDirectional;
import net.minecraft.block.BlockDoor;
import net.minecraft.block.BlockDoublePlant;
import net.minecraft.block.BlockHorizontal;
import net.minecraft.block.BlockLiquid;
import net.minecraft.block.BlockPistonBase;
import net.minecraft.block.BlockPistonExtension;
import net.minecraft.block.BlockPistonMoving;
import net.minecraft.block.state.IBlockState;
import net.minecraft.init.Blocks;
import net.minecraft.inventory.IInventory;
import net.minecraft.nbt.CompressedStreamTools;
import net.minecraft.nbt.NBTTagCompound;
import net.minecraft.nbt.NBTTagList;
import net.minecraft.tileentity.TileEntity;
import net.minecraft.util.EnumFacing;
import net.minecraft.util.ResourceLocation;
import net.minecraft.util.math.AxisAlignedBB;
import net.minecraft.util.math.BlockPos;
import net.minecraft.world.World;
import net.minecraftforge.common.util.Constants;
import net.minecraftforge.fluids.IFluidBlock;

import javax.annotation.Nullable;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * The blocks of a moving structure (stage 2): a {@link BlockGrid} of palette numbers, the palette
 * of block states, and tile entity data (chest contents and the like) kept on the server so the
 * blocks can be put back exactly. Block (0,0,0) sits at the vehicle's origin.
 *
 * Saved by block registry name + meta, never numeric ids, so saves survive mod changes. Blocks
 * from a mod that is no longer installed load as air, but their name, meta and tile entity data
 * are kept and written back on every save ({@link HiddenCells}), so they return with the mod.
 */
public final class BlockStructure {
    /** setBlockState flags: send to clients (2) and don't trigger observers (16); no neighbour updates. */
    public static final int QUIET = 2 | 16;

    private final BlockGrid grid;
    private final List<IBlockState> palette; // palette number n is palette.get(n - 1)
    private final Map<Integer, NBTTagCompound> tiles; // grid index -> tile entity NBT (server only)
    /** Palette number -> its saved entry (Name, Meta), for blocks this game doesn't know. */
    private final Map<Integer, NBTTagCompound> unknownPalette;
    /** Grid index -> palette number, for cells of those blocks (empty in {@link #grid}). */
    private final Map<Integer, Integer> hidden;

    public BlockStructure(BlockGrid grid, List<IBlockState> palette, Map<Integer, NBTTagCompound> tiles) {
        this(grid, palette, tiles, Collections.emptyMap(), Collections.emptyMap());
    }

    private BlockStructure(BlockGrid grid, List<IBlockState> palette, Map<Integer, NBTTagCompound> tiles,
                           Map<Integer, NBTTagCompound> unknownPalette, Map<Integer, Integer> hidden) {
        this.grid = grid;
        this.palette = palette;
        this.tiles = tiles;
        this.unknownPalette = unknownPalette;
        this.hidden = hidden;
    }

    /**
     * This structure turned by whole quarter turns, the way {@link com.bglandolt.immersivevehicles.core.Pose}
     * turns (stage 4): the grid turned ({@link BlockGrid#turned}), every block state turned with it
     * (stairs, logs and doors keep facing the same way in the world), and each tile entity's data
     * moved to its block's new cell. Chest contents don't depend on facing and stay as they are.
     * Four quarter turns give back the same blocks.
     */
    public BlockStructure turned(int quarters) {
        int q = ((quarters % 4) + 4) % 4;
        if (q == 0) return this;
        net.minecraft.util.Rotation rot = q == 1 ? net.minecraft.util.Rotation.CLOCKWISE_90
                : q == 2 ? net.minecraft.util.Rotation.CLOCKWISE_180 : net.minecraft.util.Rotation.COUNTERCLOCKWISE_90;
        List<IBlockState> p = new ArrayList<>(palette.size());
        for (IBlockState st : palette) p.add(st.withRotation(rot));
        Map<Integer, NBTTagCompound> t = new HashMap<>();
        for (Map.Entry<Integer, NBTTagCompound> e : tiles.entrySet()) t.put(grid.turnedIndex(q, e.getKey()), e.getValue().copy());
        Map<Integer, Integer> h = new HashMap<>();
        for (Map.Entry<Integer, Integer> e : hidden.entrySet()) h.put(grid.turnedIndex(q, e.getKey()), e.getValue());
        return new BlockStructure(grid.turned(q), p, t, unknownPalette, h);
    }

    /** Blocks from a mod that isn't installed: kept in saves, left out of the world. */
    public int hiddenCount() { return hidden.size(); }

    /** Stage 1's flat floor, as a structure. */
    public static BlockStructure flat(int sizeX, int sizeZ, IBlockState state) {
        BlockGrid g = new BlockGrid(sizeX, 1, sizeZ);
        for (int x = 0; x < sizeX; x++) for (int z = 0; z < sizeZ; z++) g.set(x, 0, z, 1);
        List<IBlockState> p = new ArrayList<>();
        p.add(state);
        return new BlockStructure(g, p, new HashMap<>());
    }

    public BlockGrid grid() { return grid; }

    public int sizeX() { return grid.sizeX; }

    public int sizeY() { return grid.sizeY; }

    public int sizeZ() { return grid.sizeZ; }

    public IBlockState getState(int x, int y, int z) {
        int n = grid.get(x, y, z);
        return n == 0 || n > palette.size() ? Blocks.AIR.getDefaultState() : palette.get(n - 1);
    }

    public int blockCount() { return grid.countFilled(); }

    /**
     * The saved tile entity data of one cell, made empty if it has none (a chest from a .rcst file
     * saved without contents), for a chest aboard (StructureChest) to read and write in place. Server.
     */
    public NBTTagCompound tileForEdit(int x, int y, int z) {
        return tiles.computeIfAbsent(grid.index(x, y, z), k -> new NBTTagCompound());
    }

    /** The saved tile entity data of one cell, or null. Server. */
    @Nullable
    public NBTTagCompound tileAt(int x, int y, int z) {
        return tiles.get(grid.index(x, y, z));
    }

    // ------------------------------------------------------------------ collision

    /** Far below the world, where every block reads as air: collision shapes are built there. */
    private static final int FAR_BELOW = -10000;

    /**
     * Collision boxes of every block, in structure-local coordinates, using each block's own shape
     * (slabs, stairs, fences, panes...). Shapes that depend on neighbours are worked out against
     * the structure itself, not the world. Returns null if nothing in it is solid.
     */
    @Nullable
    public DeckGeometry buildGeometry(World world) {
        StructureBlockAccess access = new StructureBlockAccess(this);
        List<Box> boxes = new ArrayList<>();
        List<AxisAlignedBB> tmp = new ArrayList<>();
        for (int y = 0; y < grid.sizeY; y++) {
            for (int z = 0; z < grid.sizeZ; z++) {
                for (int x = 0; x < grid.sizeX; x++) {
                    if (grid.get(x, y, z) == 0) continue;
                    BlockPos local = new BlockPos(x, y, z);
                    IBlockState state = getState(x, y, z);
                    try {
                        state = state.getActualState(access, local);
                    } catch (RuntimeException ignored) {
                        // some blocks expect a tile entity or a real world here; use the plain state
                    }
                    tmp.clear();
                    BlockPos far = new BlockPos(x, y + FAR_BELOW, z);
                    try {
                        state.addCollisionBoxToList(world, far, TileEntity.INFINITE_EXTENT_AABB, tmp, null, true);
                    } catch (RuntimeException e) {
                        tmp.clear();
                        AxisAlignedBB bb = state.getCollisionBoundingBox(access, local);
                        if (bb != null) tmp.add(bb.offset(far));
                    }
                    for (AxisAlignedBB bb : tmp) {
                        boxes.add(new Box(bb.minX, bb.minY - FAR_BELOW, bb.minZ, bb.maxX, bb.maxY - FAR_BELOW, bb.maxZ));
                    }
                }
            }
        }
        return boxes.isEmpty() ? null : new DeckGeometry(boxes);
    }

    // ------------------------------------------------------------------ world <-> structure

    /** Why some blocks in an area were left out of a capture, or why it was refused. */
    public static final class CaptureReport {
        public int liquids, unbreakable;
        /**
         * First block that can't be moved safely: half of a door, bed, tall plant or extended
         * piston whose other half is outside the area (taking one half pops the other off as an
         * item, a duplicate), or a piston in mid-move. Null if none. A capture with a problem
         * returns null and changes nothing.
         */
        @Nullable public BlockPos problem;
        public String problemWhat = "";
    }

    /**
     * For a block that is one half of a two-block thing, the position of its other half; for a
     * piston in mid-move, the block itself (never safe). Null for ordinary blocks.
     */
    @Nullable
    static BlockPos otherHalf(World world, BlockPos p, IBlockState state, String[] what) {
        Block block = state.getBlock();
        try {
            if (block instanceof BlockDoor) {
                what[0] = "door";
                return state.getValue(BlockDoor.HALF) == BlockDoor.EnumDoorHalf.LOWER ? p.up() : p.down();
            }
            if (block instanceof BlockBed) {
                what[0] = "bed";
                EnumFacing f = state.getValue(BlockHorizontal.FACING);
                return state.getValue(BlockBed.PART) == BlockBed.EnumPartType.FOOT ? p.offset(f) : p.offset(f.getOpposite());
            }
            if (block instanceof BlockDoublePlant) {
                what[0] = "tall plant";
                return state.getValue(BlockDoublePlant.HALF) == BlockDoublePlant.EnumBlockHalf.LOWER ? p.up() : p.down();
            }
            if (block instanceof BlockPistonMoving) {
                what[0] = "moving piston";
                return p;
            }
            if (block instanceof BlockPistonBase && state.getValue(BlockPistonBase.EXTENDED)) {
                what[0] = "extended piston";
                return p.offset(state.getValue(BlockDirectional.FACING));
            }
            if (block instanceof BlockPistonExtension) {
                what[0] = "piston head";
                return p.offset(state.getValue(BlockDirectional.FACING).getOpposite());
            }
        } catch (IllegalArgumentException ignored) {
            // a modded subclass without the vanilla property: treat as an ordinary block
        }
        return null;
    }

    /**
     * Copies the blocks between two corners (inclusive) into a new structure, trimmed to what was
     * found. Leaves out air, liquids and unbreakable blocks (bedrock, barriers). Returns null if
     * nothing was found, or if {@link CaptureReport#problem} is set. {@code originOut} receives the world position of the trimmed (0,0,0).
     * Does not change the world.
     */
    @Nullable
    public static BlockStructure capture(World world, BlockPos a, BlockPos b, BlockPos[] originOut, CaptureReport report) {
        return capture(world, a, b, null, originOut, report);
    }

    /**
     * As {@link #capture(World, BlockPos, BlockPos, BlockPos[], CaptureReport)}, taking only the
     * positions in {@code only} (packed with {@link com.bglandolt.immersivevehicles.core.FloodFill#pack}),
     * when it isn't null: a ship found from its wheel, without the ground around it. A door or bed
     * whose other half isn't among them is refused, as one whose other half is outside the area.
     */
    @Nullable
    public static BlockStructure capture(World world, BlockPos a, BlockPos b, @Nullable java.util.Set<Long> only,
                                         BlockPos[] originOut, CaptureReport report) {
        BlockPos min = new BlockPos(Math.min(a.getX(), b.getX()), Math.min(a.getY(), b.getY()), Math.min(a.getZ(), b.getZ()));
        BlockPos max = new BlockPos(Math.max(a.getX(), b.getX()), Math.max(a.getY(), b.getY()), Math.max(a.getZ(), b.getZ()));
        BlockGrid g = new BlockGrid(max.getX() - min.getX() + 1, max.getY() - min.getY() + 1, max.getZ() - min.getZ() + 1);
        List<IBlockState> palette = new ArrayList<>();
        Map<IBlockState, Integer> numbers = new HashMap<>();
        Map<BlockPos, NBTTagCompound> rawTiles = new HashMap<>();
        for (BlockPos.MutableBlockPos p : BlockPos.getAllInBoxMutable(min, max)) {
            if (only != null && !only.contains(com.bglandolt.immersivevehicles.core.FloodFill.pack(p.getX(), p.getY(), p.getZ()))) continue;
            IBlockState state = world.getBlockState(p);
            Block block = state.getBlock();
            if (block.isAir(state, world, p)) continue;
            if (block instanceof BlockLiquid || block instanceof IFluidBlock) {
                report.liquids++;
                continue;
            }
            if (state.getBlockHardness(world, p) < 0) {
                report.unbreakable++;
                continue;
            }
            String[] what = {""};
            BlockPos other = otherHalf(world, p, state, what);
            if (other != null && only != null && !other.equals(p)
                    && !only.contains(com.bglandolt.immersivevehicles.core.FloodFill.pack(other.getX(), other.getY(), other.getZ()))) {
                report.problem = p.toImmutable();
                report.problemWhat = what[0];
                return null;
            }
            if (other != null && (other.equals(p) || other.getX() < min.getX() || other.getY() < min.getY() || other.getZ() < min.getZ()
                    || other.getX() > max.getX() || other.getY() > max.getY() || other.getZ() > max.getZ())) {
                report.problem = p.toImmutable();
                report.problemWhat = what[0];
                return null;
            }
            Integer n = numbers.get(state);
            if (n == null) {
                palette.add(state);
                n = palette.size();
                numbers.put(state, n);
            }
            g.set(p.getX() - min.getX(), p.getY() - min.getY(), p.getZ() - min.getZ(), n);
            TileEntity te = world.getTileEntity(p);
            if (te != null) rawTiles.put(p.toImmutable(), te.writeToNBT(new NBTTagCompound()));
        }
        int[] off = new int[3];
        BlockGrid t = g.trimmed(off);
        if (t == null) return null;
        BlockPos origin = min.add(off[0], off[1], off[2]);
        Map<Integer, NBTTagCompound> tiles = new HashMap<>();
        for (Map.Entry<BlockPos, NBTTagCompound> e : rawTiles.entrySet()) {
            BlockPos l = e.getKey().subtract(origin);
            tiles.put(t.index(l.getX(), l.getY(), l.getZ()), e.getValue());
        }
        originOut[0] = origin;
        return new BlockStructure(t, palette, tiles);
    }

    /** First world position, if any, that would block putting the structure back at {@code origin}. */
    @Nullable
    public BlockPos findObstruction(World world, BlockPos origin) {
        for (int y = 0; y < grid.sizeY; y++) {
            for (int z = 0; z < grid.sizeZ; z++) {
                for (int x = 0; x < grid.sizeX; x++) {
                    if (grid.get(x, y, z) == 0) continue;
                    BlockPos p = origin.add(x, y, z);
                    if (world.isOutsideBuildHeight(p) || !world.isBlockLoaded(p)) return p;
                    if (!world.getBlockState(p).getBlock().isReplaceable(world, p)) return p;
                }
            }
        }
        return null;
    }

    /** Whether the blocks of this palette number hang on others (torches, ladders, rails, carpets): set last. */
    private boolean hangs(int n) {
        return n <= palette.size() && !palette.get(n - 1).getMaterial().blocksMovement();
    }

    /**
     * The shape a block here can be clicked by, structure-local (vanilla's outline), or null for its
     * whole cell.
     */
    @Nullable
    public Box selectionBox(int x, int y, int z) {
        StructureBlockAccess access = new StructureBlockAccess(this);
        BlockPos local = new BlockPos(x, y, z);
        try {
            AxisAlignedBB bb = getState(x, y, z).getActualState(access, local).getBoundingBox(access, local).offset(local);
            return new Box(bb.minX, bb.minY, bb.minZ, bb.maxX, bb.maxY, bb.maxZ);
        } catch (RuntimeException ex) {
            return null; // some blocks expect a tile entity or a real world here
        }
    }

    /**
     * Tells the water (or lava) around the blocks that just left {@code origin}, so it flows into
     * their place. They are taken out quietly, and water nobody tells stays as it is: a boat left a
     * hole in the sea in its own shape, for good.
     */
    public void wakeLiquids(World world, BlockPos origin) {
        for (int y = 0; y < grid.sizeY; y++) {
            for (int z = 0; z < grid.sizeZ; z++) {
                for (int x = 0; x < grid.sizeX; x++) {
                    if (grid.get(x, y, z) == 0) continue;
                    BlockPos p = origin.add(x, y, z);
                    for (EnumFacing f : EnumFacing.VALUES) {
                        BlockPos n = p.offset(f);
                        if (world.isOutsideBuildHeight(n) || !world.isBlockLoaded(n)) continue;
                        Block b = world.getBlockState(n).getBlock();
                        if (b instanceof BlockLiquid || b instanceof IFluidBlock) world.neighborChanged(n, Blocks.AIR, p);
                    }
                }
            }
        }
    }

    /** What {@link #placeInWorld} did. */
    public static final class PlaceResult {
        /** Positions this place changed, which an undo takes back out. */
        public final List<BlockPos> placed = new ArrayList<>();
        /** Blocks the world refused, and chest-like blocks whose saved contents found no tile entity. */
        public int failedBlocks, failedTiles;
        /** Blocks that changed their own state when added and were set back to the saved state. */
        public int adjusted;

        public boolean ok() { return failedBlocks == 0 && failedTiles == 0; }
    }

    /**
     * Puts the blocks (and their tile entity data) into the world at {@code origin}. Check
     * {@link #findObstruction} first. If the result isn't {@link PlaceResult#ok()} the caller should
     * take the blocks out again with {@link #undoPlace} and keep the structure moving, so nothing
     * (chest contents above all) is lost.
     */
    public PlaceResult placeInWorld(World world, BlockPos origin) {
        PlaceResult r = new PlaceResult();
        placeInWorld(world, origin, r);
        return r;
    }

    /**
     * As {@link #placeInWorld(World, BlockPos)}, filling {@code r} as it goes. A block or tile
     * entity whose own code throws counts as failed (so the caller takes everything back out),
     * and the place carries on recording, so {@code r} always lists every position it changed.
     */
    public void placeInWorld(World world, BlockPos origin, PlaceResult r) {
        for (int cell : PlaceOrder.of(grid, this::hangs)) { // supports before what hangs on them
            int x = cell % grid.sizeX, z = cell / grid.sizeX % grid.sizeZ, y = cell / (grid.sizeX * grid.sizeZ);
            boolean hanging = hangs(grid.get(x, y, z));
            if (hanging && !r.ok()) break; // it will all be taken back out: no torch may drop off for nothing
            BlockPos p = origin.add(x, y, z);
            IBlockState want = getState(x, y, z);
            IBlockState before = world.getBlockState(p);
            boolean set = false;
            try {
                set = world.setBlockState(p, want, QUIET);
            } catch (RuntimeException ex) {
                ImmersiveVehicles.LOG.error("Block {} at {} threw while being put back", want, p, ex);
                r.failedBlocks++;
            } finally {
                // Anything we changed is ours to take back out, even a block that turned
                // itself into another one as it was added (concrete powder next to water).
                // Leaving that behind after a failed place would copy the block.
                if (world.getBlockState(p) != before) r.placed.add(p);
            }
            IBlockState after = world.getBlockState(p);
            if (after.getBlock() != want.getBlock()) {
                // A torch whose wall isn't aboard drops off as an item, as it does in the world: not a refusal.
                if (!hanging || !set || after.getBlock() != Blocks.AIR) r.failedBlocks++;
                continue;
            }
            NBTTagCompound tag = tiles.get(grid.index(x, y, z));
            if (tag != null) {
                TileEntity te = world.getTileEntity(p);
                if (te == null) {
                    r.failedTiles++;
                    continue;
                }
                try {
                    NBTTagCompound copy = tag.copy();
                    copy.setInteger("x", p.getX());
                    copy.setInteger("y", p.getY());
                    copy.setInteger("z", p.getZ());
                    te.readFromNBT(copy);
                    te.markDirty();
                } catch (RuntimeException ex) {
                    // Half-read contents: not a copy we can keep. Everything goes back out.
                    ImmersiveVehicles.LOG.error("Tile entity at {} threw while its data was put back", p, ex);
                    r.failedTiles++;
                }
            }
        }
        if (r.ok()) {
            // Every block is in with its data: from here an error in a block's own code is only
            // logged, since taking the whole structure back out for it would be worse.
            for (BlockPos p : r.placed) {
                try {
                    if (exactState(world, p, origin)) r.adjusted++;
                } catch (RuntimeException ex) {
                    ImmersiveVehicles.LOG.error("Block at {} threw while its exact state was set", p, ex);
                }
            }
            for (BlockPos p : r.placed) {
                try {
                    world.notifyNeighborsOfStateChange(p, world.getBlockState(p).getBlock(), false);
                } catch (RuntimeException ex) {
                    ImmersiveVehicles.LOG.error("Block at {} threw while telling its neighbours", p, ex);
                }
            }
        }
    }

    /**
     * Takes back out what a failed {@link #placeInWorld} put in, quietly, chest contents included.
     * Tries every position even if one throws, then throws if any did.
     */
    public void undoPlace(World world, PlaceResult r) {
        RuntimeException first = null;
        for (int i = r.placed.size() - 1; i >= 0; i--) {
            try {
                removeQuietly(world, r.placed.get(i));
            } catch (RuntimeException ex) {
                if (first == null) first = ex;
                else first.addSuppressed(ex);
            }
        }
        if (first != null) throw first;
    }

    /**
     * Takes this structure out of the world at {@code origin}, but only where the world holds the
     * same block, so nothing else built there since is touched, and never where {@code keep} says
     * the block belongs to a structure that was put back. Chest contents are emptied first so
     * nothing drops and a screen still open on the chest finds it empty. Top down, quietly.
     * Returns the number of blocks removed. The caller closes stale screens afterwards.
     */
    public int removeMatching(World world, BlockPos origin, @Nullable java.util.function.Predicate<BlockPos> keep) {
        int removed = 0;
        for (int y = grid.sizeY - 1; y >= 0; y--) {
            for (int z = 0; z < grid.sizeZ; z++) {
                for (int x = 0; x < grid.sizeX; x++) {
                    if (grid.get(x, y, z) == 0) continue;
                    BlockPos p = origin.add(x, y, z);
                    if (world.isOutsideBuildHeight(p) || world.getBlockState(p).getBlock() != getState(x, y, z).getBlock()) continue;
                    if (keep != null && keep.test(p)) continue;
                    removeQuietly(world, p);
                    removed++;
                }
            }
        }
        return removed;
    }

    /** True if this structure, put at {@code origin}, has a block at {@code p}. */
    public boolean covers(BlockPos origin, BlockPos p) {
        int x = p.getX() - origin.getX(), y = p.getY() - origin.getY(), z = p.getZ() - origin.getZ();
        return x >= 0 && y >= 0 && z >= 0 && x < grid.sizeX && y < grid.sizeY && z < grid.sizeZ && grid.get(x, y, z) != 0;
    }

    /** True if this structure at {@code origin} and {@code other} at {@code otherOrigin} share a block position. */
    public boolean overlaps(BlockPos origin, BlockStructure other, BlockPos otherOrigin) {
        for (int y = 0; y < grid.sizeY; y++)
            for (int z = 0; z < grid.sizeZ; z++)
                for (int x = 0; x < grid.sizeX; x++)
                    if (grid.get(x, y, z) != 0 && other.covers(otherOrigin, origin.add(x, y, z))) return true;
        return false;
    }

    private static void removeQuietly(World world, BlockPos p) {
        TileEntity te = world.getTileEntity(p);
        if (te != null) {
            if (te instanceof IInventory) ((IInventory) te).clear(); // already copied into the structure
            world.removeTileEntity(p);
        }
        world.setBlockState(p, Blocks.AIR.getDefaultState(), QUIET);
    }

    /**
     * After a crash, a put-back structure at {@code origin} may be only partly on disk. COMPLETE
     * if every block is there, FILLABLE if the missing ones can go back (their places are free),
     * BLOCKED if something now stands in one. Reads loaded chunks only (the caller checks).
     */
    public LedgerRules.PlaceCheck checkPlaced(World world, BlockPos origin) {
        boolean missing = false;
        for (int y = 0; y < grid.sizeY; y++) {
            for (int z = 0; z < grid.sizeZ; z++) {
                for (int x = 0; x < grid.sizeX; x++) {
                    if (grid.get(x, y, z) == 0) continue;
                    BlockPos p = origin.add(x, y, z);
                    if (world.isOutsideBuildHeight(p)) return LedgerRules.PlaceCheck.BLOCKED;
                    IBlockState there = world.getBlockState(p);
                    if (there.getBlock() == getState(x, y, z).getBlock()) continue;
                    if (!there.getBlock().isReplaceable(world, p)) return LedgerRules.PlaceCheck.BLOCKED;
                    missing = true;
                }
            }
        }
        return missing ? LedgerRules.PlaceCheck.FILLABLE : LedgerRules.PlaceCheck.COMPLETE;
    }

    /** Puts back the blocks (with their tile entity data) missing at {@code origin}. Returns how many. */
    public int fillMissing(World world, BlockPos origin) {
        List<BlockPos> filled = new ArrayList<>();
        for (int cell : PlaceOrder.of(grid, this::hangs)) {
            int x = cell % grid.sizeX, z = cell / grid.sizeX % grid.sizeZ, y = cell / (grid.sizeX * grid.sizeZ);
            BlockPos p = origin.add(x, y, z);
            if (world.getBlockState(p).getBlock() == getState(x, y, z).getBlock()) continue;
            if (setWithTile(world, p, x, y, z)) filled.add(p);
        }
        for (BlockPos p : filled) exactState(world, p, origin);
        for (BlockPos p : filled) world.notifyNeighborsOfStateChange(p, world.getBlockState(p).getBlock(), false);
        return filled.size();
    }

    /** Sets one cell's block and tile entity data. False if the world refused the block. */
    private boolean setWithTile(World world, BlockPos p, int x, int y, int z) {
        IBlockState want = getState(x, y, z);
        world.setBlockState(p, want, QUIET);
        if (world.getBlockState(p).getBlock() != want.getBlock()) return false;
        NBTTagCompound tag = tiles.get(grid.index(x, y, z));
        if (tag != null) {
            TileEntity te = world.getTileEntity(p);
            try {
                if (te == null) throw new IllegalStateException("no tile entity");
                NBTTagCompound copy = tag.copy();
                copy.setInteger("x", p.getX());
                copy.setInteger("y", p.getY());
                copy.setInteger("z", p.getZ());
                te.readFromNBT(copy);
                te.markDirty();
            } catch (RuntimeException ex) {
                // A chest without its contents would pass every later check: take it back out.
                ImmersiveVehicles.LOG.error("Tile entity at {} could not take its data back", p, ex);
                removeQuietly(world, p);
                return false;
            }
        }
        return true;
    }

    /**
     * Some blocks change their own state when added (a chest turns to face a neighbouring chest).
     * Setting the same block again doesn't call onBlockAdded, so this restores the saved state
     * exactly. Returns true if it had to.
     */
    private boolean exactState(World world, BlockPos p, BlockPos origin) {
        IBlockState want = getState(p.getX() - origin.getX(), p.getY() - origin.getY(), p.getZ() - origin.getZ());
        IBlockState now = world.getBlockState(p);
        if (now == want || now.getBlock() != want.getBlock()) return false;
        world.setBlockState(p, want, QUIET);
        return true;
    }

    // ------------------------------------------------------------------ save / sync

    /**
     * @param withTiles false for the spawn packet: clients don't need chest contents, and leaving
     *                  them out keeps the packet small
     */
    public NBTTagCompound writeNBT(boolean withTiles) {
        NBTTagCompound tag = new NBTTagCompound();
        tag.setInteger("SizeX", grid.sizeX);
        tag.setInteger("SizeY", grid.sizeY);
        tag.setInteger("SizeZ", grid.sizeZ);
        NBTTagList pal = new NBTTagList();
        for (int n = 1; n <= palette.size(); n++) {
            NBTTagCompound raw = unknownPalette.get(n);
            if (raw != null) { // a block this game doesn't know: written back as it was read
                pal.appendTag(raw.copy());
                continue;
            }
            IBlockState s = palette.get(n - 1);
            NBTTagCompound e = new NBTTagCompound();
            ResourceLocation id = s.getBlock().getRegistryName();
            e.setString("Name", id == null ? "minecraft:air" : id.toString());
            e.setInteger("Meta", s.getBlock().getMetaFromState(s));
            pal.appendTag(e);
        }
        tag.setTag("Palette", pal);
        int[] cells = HiddenCells.merge(grid.cells(), hidden);
        if (palette.size() < 256) {
            byte[] b = new byte[cells.length];
            for (int i = 0; i < cells.length; i++) b[i] = (byte) cells[i];
            tag.setByteArray("CellsB", b);
        } else {
            tag.setIntArray("CellsI", cells);
        }
        if (withTiles && !tiles.isEmpty()) {
            NBTTagList list = new NBTTagList();
            for (Map.Entry<Integer, NBTTagCompound> e : tiles.entrySet()) {
                NBTTagCompound t = new NBTTagCompound();
                t.setInteger("Index", e.getKey());
                // A copy: the chunk's save is written to disk later, off the main thread, while a chest aboard
                // (StructureChest) keeps writing into the live data.
                t.setTag("Data", e.getValue().copy());
                list.appendTag(t);
            }
            tag.setTag("Tiles", list);
        }
        return tag;
    }

    /**
     * Compressed size of this structure's save (blocks and chest contents), as the region file
     * stores it; see {@link SaveBudget}. Serializes the whole structure, so only for commands.
     */
    public int savedBytes() {
        try {
            java.io.ByteArrayOutputStream bytes = new java.io.ByteArrayOutputStream();
            CompressedStreamTools.write(writeNBT(true), new java.io.DataOutputStream(bytes));
            return SaveBudget.deflatedSize(bytes.toByteArray());
        } catch (java.io.IOException e) {
            throw new IllegalStateException(e); // a byte array can't fail
        }
    }

    /**
     * Size of the blocks as sent to players when it comes into view (no chest contents), as the client tallies it: the
     * client reads the spawn data through an NBTSizeTracker, which charges each tag more than it takes on the wire (a
     * palette entry, a small compound with a name, costs about five times its bytes). Read back here through the same
     * tally, so a big palette can't slip past {@link SaveBudget#MAX_SPAWN_BYTES}.
     */
    public int spawnBytes() {
        try {
            java.io.ByteArrayOutputStream bytes = new java.io.ByteArrayOutputStream();
            CompressedStreamTools.write(writeNBT(false), new java.io.DataOutputStream(bytes));
            long[] tally = new long[1];
            net.minecraft.nbt.NBTSizeTracker counter = new net.minecraft.nbt.NBTSizeTracker(Long.MAX_VALUE) {
                @Override
                public void read(long bits) {
                    tally[0] += bits / 8L; // as the tracker counts: bits to bytes, per tag
                }
            };
            CompressedStreamTools.read(new java.io.DataInputStream(new java.io.ByteArrayInputStream(bytes.toByteArray())), counter);
            return (int) Math.min(Integer.MAX_VALUE, tally[0]);
        } catch (java.io.IOException e) {
            throw new IllegalStateException(e); // a byte array can't fail
        }
    }

    @Nullable
    public static BlockStructure readNBT(NBTTagCompound tag) {
        try {
            BlockGrid g = new BlockGrid(tag.getInteger("SizeX"), tag.getInteger("SizeY"), tag.getInteger("SizeZ"));
            int[] cells = new int[g.volume()];
            if (tag.hasKey("CellsB")) {
                byte[] b = tag.getByteArray("CellsB");
                for (int i = 0; i < Math.min(b.length, cells.length); i++) cells[i] = b[i] & 0xFF;
            } else {
                int[] c = tag.getIntArray("CellsI");
                System.arraycopy(c, 0, cells, 0, Math.min(c.length, cells.length));
            }
            NBTTagList pal = tag.getTagList("Palette", Constants.NBT.TAG_COMPOUND);
            List<IBlockState> palette = new ArrayList<>();
            Map<Integer, NBTTagCompound> unknownPalette = new HashMap<>();
            boolean[] known = new boolean[pal.tagCount()];
            for (int i = 0; i < pal.tagCount(); i++) {
                NBTTagCompound e = pal.getCompoundTagAt(i);
                Block block = Block.getBlockFromName(e.getString("Name"));
                if (block == null) unknownPalette.put(i + 1, e.copy()); // its mod isn't installed: keep the entry
                palette.add(block == null ? Blocks.AIR.getDefaultState() : block.getStateFromMeta(e.getInteger("Meta")));
                known[i] = block != null;
            }
            Map<Integer, Integer> hidden = HiddenCells.split(cells, known);
            for (int i = 0; i < cells.length; i++) {
                if (cells[i] > 0 && palette.get(cells[i] - 1).getBlock() == Blocks.AIR) cells[i] = 0; // saved air
            }
            if (!hidden.isEmpty()) {
                StringBuilder names = new StringBuilder();
                for (NBTTagCompound e : unknownPalette.values()) names.append(names.length() == 0 ? "" : ", ").append(e.getString("Name"));
                ImmersiveVehicles.LOG.warn("A moving structure holds {} blocks this game doesn't know ({}). They are kept in its "
                        + "save and come back if their mod does, but it moves without them.", hidden.size(), names);
            }
            Map<Integer, NBTTagCompound> tiles = new HashMap<>();
            NBTTagList list = tag.getTagList("Tiles", Constants.NBT.TAG_COMPOUND);
            for (int i = 0; i < list.tagCount(); i++) {
                NBTTagCompound t = list.getCompoundTagAt(i);
                tiles.put(t.getInteger("Index"), t.getCompoundTag("Data"));
            }
            return new BlockStructure(new BlockGrid(g.sizeX, g.sizeY, g.sizeZ, cells), palette, tiles,
                    unknownPalette.isEmpty() ? Collections.emptyMap() : unknownPalette, hidden);
        } catch (RuntimeException e) {
            ImmersiveVehicles.LOG.error("Could not read a moving structure's blocks", e);
            return null;
        }
    }
}
