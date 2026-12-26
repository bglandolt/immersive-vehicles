package com.bglandolt.immersivevehicles.structure;

import com.bglandolt.immersivevehicles.ImmersiveVehicles;
import com.bglandolt.immersivevehicles.core.LedgerDriver;
import com.bglandolt.immersivevehicles.core.LedgerDriver.Area;
import com.bglandolt.immersivevehicles.core.LedgerRules;
import com.bglandolt.immersivevehicles.core.RebuildSpot;
import com.bglandolt.immersivevehicles.entity.EntityMovingPlatform;
import net.minecraft.entity.Entity;
import net.minecraft.entity.player.EntityPlayer;
import net.minecraft.entity.player.EntityPlayerMP;
import net.minecraft.nbt.CompressedStreamTools;
import net.minecraft.nbt.NBTTagCompound;
import net.minecraft.nbt.NBTTagList;
import net.minecraft.util.math.AxisAlignedBB;
import net.minecraft.util.math.BlockPos;
import net.minecraft.util.math.MathHelper;
import net.minecraft.world.World;
import net.minecraft.world.storage.ThreadedFileIOBase;
import net.minecraft.world.WorldServer;
import net.minecraft.world.chunk.Chunk;
import net.minecraft.world.gen.ChunkProviderServer;
import net.minecraftforge.common.util.Constants;

import javax.annotation.Nullable;
import java.io.File;
import java.io.IOException;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.Files;
import java.nio.file.StandardCopyOption;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Date;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.WeakHashMap;

/**
 * Minecraft side of the ledger that stops moving structures being lost or duplicated (review
 * item 3). It is the one source of truth for who owns a structure's blocks: the order of every
 * change and every repair is {@link LedgerDriver}, the decisions are {@link LedgerRules}, and both
 * are crash-tested headless (CrashRecoveryTest). This class keeps the file and does the world work.
 *
 * Files, per dimension folder ({@code <world>/data} for the overworld, {@code <world>/DIM-1/data}
 * for the Nether, and so on):
 * <ul>
 * <li>{@code immersivevehicles_ledger.dat}: one small entry per structure, rewritten atomically
 * (temporary file, then a rename) before every change to the world and at every autosave. It has
 * a random id; every structure entity carries the id of the ledger that knows it, so a structure
 * from another ledger (an older world, a lost or damaged file) is adopted, not removed.</li>
 * <li>{@code immersivevehicles/backups/<uuid>.dat}: the blocks, chest contents and path of each
 * structure, written before the ledger knows it. Rebuilds a structure a crash lost, and repairs a
 * put-back structure only half saved. Deleted with the entry.</li>
 * <li>{@code immersivevehicles/removed/<uuid>-<time>.dat}: every structure entity the mod
 * removes other than by putting it back as blocks. Never deleted by the mod; a safety net while
 * this code is unproven.</li>
 * </ul>
 * Chunks are never loaded for any of this: each repair waits until the chunks it needs are loaded.
 * Cost: one map lookup per structure per tick; a pass over the entries every 100 ticks; a file
 * write per command and per autosave; after each command, a save of the chunks it changed.
 */
public final class StructureLedger implements LedgerDriver.Host {
    private static final String LEDGER_FILE = "immersivevehicles_ledger.dat";
    private static final Map<World, StructureLedger> LEDGERS = new WeakHashMap<>();

    /** One structure. */
    public static final class Entry {
        public final UUID id;
        public final LedgerRules.Entry rules;
        /** Where the blocks were assembled from (null for a loaded file), and where they were last put back. */
        @Nullable public BlockPos sourceOrigin, placedOrigin;
        /**
         * Quarter turns the blocks were put back with at placedOrigin (stage 4), saved with it: every
         * repair of that place (finishing it, or taking a failed one back out after a restart)
         * must look at the turned blocks the world got, not the structure's own frame.
         */
        int placedTurn;
        /** Not saved. placedStructure's turned copy, for {@link #placedCacheOf} turned {@link #placedCacheTurn} times. */
        @Nullable BlockStructure placedCache, placedCacheOf;
        int placedCacheTurn;
        /**
         * Entity position and path tick when it was last saved with its chunk: where a rebuild goes,
         * so it matches the mobs and items aboard, saved with their chunks at the same moment
         * ({@link RebuildSpot}). Also the chunk to watch for its saved copy.
         */
        public final RebuildSpot spot = new RebuildSpot();
        /** Not saved. A new entity waiting to be spawned by a command. */
        @Nullable EntityMovingPlatform pending;
        /** Not saved. The structure's blocks in its own frame (the live entity's, or the backup's), read when first needed. */
        @Nullable BlockStructure cachedStructure;
        boolean cacheTried, rebuildFailedLogged;
        /** Not saved. False while a taken-in structure has no backup on disk yet (its write failed). */
        boolean backupOnDisk = true;
        @Nullable BlockStructure.PlaceResult lastPlace;
        /** Not saved. A turned structure's blocks, turned to the world, while it is being put back (stage 4). */
        @Nullable BlockStructure placing;

        Entry(UUID id, LedgerRules.Entry rules) {
            this.id = id;
            this.rules = rules;
            rules.host = this;
        }
    }

    private final WorldServer world;
    private final File dataDir;
    private final Map<UUID, Entry> entries = new LinkedHashMap<>();
    private String ledgerId;

    private StructureLedger(WorldServer world) {
        this.world = world;
        File root = world.getSaveHandler().getWorldDirectory();
        String sub = world.provider.getSaveFolder();
        File dimDir = sub == null ? root : new File(root, sub);
        this.dataDir = new File(dimDir, "data");
        load();
    }

    /** The ledger for a server world, or null on the client. */
    @Nullable
    public static StructureLedger get(World world) {
        if (world == null || world.isRemote || !(world instanceof WorldServer)) return null;
        StructureLedger l = LEDGERS.get(world);
        if (l == null) {
            l = new StructureLedger((WorldServer) world);
            LEDGERS.put(world, l);
        }
        return l;
    }

    /** The ledger for a server world if one is open now; never opens one. */
    @Nullable
    public static StructureLedger existing(World world) {
        return world == null || world.isRemote ? null : LEDGERS.get(world);
    }

    private static Entry of(LedgerRules.Entry r) { return (Entry) r.host; }

    // ------------------------------------------------------------------ commands

    /** /ivdeck assemble: {@code deck} holds the captured blocks, which are still at {@code source}. */
    public boolean assemble(EntityMovingPlatform deck, BlockPos source) {
        // Blocks of a structure put back here recently now belong to the new one: that entry goes
        // in the same ledger write, so a crash can't repair (duplicate) the old put-back.
        BlockStructure captured = deck.getStructure();
        List<Entry> dropped = new ArrayList<>();
        for (Entry o : new ArrayList<>(entries.values())) {
            if (o.rules.state != LedgerRules.State.PLACED || o.placedOrigin == null) continue;
            BlockStructure os = placedStructure(o);
            if (os != null && captured.overlaps(source, os, o.placedOrigin)) {
                dropEntry(o.rules);
                dropped.add(o);
            }
        }
        Entry e = newEntry(deck, source);
        boolean ok;
        try {
            ok = LedgerDriver.assemble(this, e.rules);
        } catch (RuntimeException ex) {
            for (Entry o : dropped) entries.put(o.id, o); // the file still has them
            ImmersiveVehicles.LOG.error("Assembling failed before the world was changed", ex);
            return false;
        }
        if (!ok && !dropped.isEmpty()) {
            // Nothing was taken, so those put-back structures still own their blocks. The driver
            // already wrote the ledger without them: put them back in it, or a crash repair for
            // them (a half-saved put-back) would never run and their leftover-block guard is gone.
            for (Entry o : dropped) entries.put(o.id, o);
            try {
                saveLedger();
            } catch (RuntimeException ex) {
                ImmersiveVehicles.LOG.error("Could not write the ledger back after a refused assemble; the next autosave tries again", ex);
            }
        }
        if (ok) {
            try {
                captured.wakeLiquids(world, source);
            } catch (RuntimeException ex) {
                ImmersiveVehicles.LOG.error("Water where a ship was built threw while it was told", ex);
            }
        }
        return ok;
    }

    /** /ivdeck spawn and /ivdeck load: a new structure with no blocks in the world. */
    public boolean spawnNew(EntityMovingPlatform deck) {
        Entry e = newEntry(deck, null);
        try {
            return LedgerDriver.load(this, e.rules);
        } catch (RuntimeException ex) {
            ImmersiveVehicles.LOG.error("Could not record the new structure, so it wasn't made", ex);
            return false;
        }
    }

    private Entry newEntry(EntityMovingPlatform deck, @Nullable BlockPos source) {
        Entry e = new Entry(deck.getUniqueID(), LedgerRules.Entry.create(source != null));
        e.sourceOrigin = source;
        e.pending = deck;
        e.cachedStructure = deck.getStructure();
        e.cacheTried = true;
        deck.setLedgerId(ledgerId);
        noteAt(e, deck);
        return e;
    }

    /**
     * /ivdeck place: puts {@code deck} back as blocks at {@code at}. Check for obstructions first;
     * this returns false (and the structure keeps moving, untouched) if a block was refused anyway.
     */
    public boolean place(EntityMovingPlatform deck, BlockPos at) {
        return placeAt(entryFor(deck), at, 0);
    }

    private boolean placeAt(Entry e, BlockPos at, int quarters) {
        BlockPos was = e.placedOrigin;
        int wasTurn = e.placedTurn;
        e.placedOrigin = at;
        e.placedTurn = quarters;
        try {
            return LedgerDriver.place(this, e.rules);
        } catch (RuntimeException ex) {
            if (e.rules.state == LedgerRules.State.MOVING) {
                e.placedOrigin = was;
                e.placedTurn = wasTurn;
            }
            e.lastPlace = null;
            ImmersiveVehicles.LOG.error("Placing failed", ex);
            return false;
        }
    }

    /**
     * Puts back a structure that faces a quarter turn (stage 4): its blocks turned to the world,
     * {@code turned}, go in at {@code at}. The turned copy becomes the backup, marked with how
     * many quarter turns it carries ("Turned"), BEFORE the ledger says PLACED, so every repair
     * after a crash (a half-saved place filled in, leftovers taken out) reads the same turned blocks
     * the world got, never the unturned ones. If the place doesn't happen, the structure goes on
     * moving and its normal backup is written back; a rebuild from a backup still marked turned
     * turns it back first (EntityMovingPlatform.fromBackup), so nothing ends up facing wrong.
     */
    public boolean placeTurned(EntityMovingPlatform deck, BlockPos at, BlockStructure turned, int quarters) {
        Entry e = entryFor(deck);
        NBTTagCompound tag = new NBTTagCompound();
        deck.writeStructureAndPath(tag);
        tag.setTag("Structure", turned.writeNBT(true));
        tag.setInteger("Turned", quarters);
        if (!writeAtomically(backupFile(e.id), tag)) {
            ImmersiveVehicles.LOG.error("Could not write the turned backup of moving structure {}; it was not put back", e.id);
            return false;
        }
        e.placing = turned;
        boolean ok;
        try {
            ok = placeAt(e, at, quarters);
        } finally {
            e.placing = null;
        }
        if (!ok && e.rules.state == LedgerRules.State.MOVING) {
            NBTTagCompound back = new NBTTagCompound();
            deck.writeStructureAndPath(back);
            if (!writeAtomically(backupFile(e.id), back)) {
                ImmersiveVehicles.LOG.warn("Could not write back the normal backup of moving structure {}; the turned one "
                        + "stays and is turned back if it is ever rebuilt", e.id);
            }
        }
        return ok;
    }

    /** The result of the last place, for the command's message. */
    @Nullable
    public BlockStructure.PlaceResult lastPlace(EntityMovingPlatform deck) {
        Entry e = entries.get(deck.getUniqueID());
        return e == null ? null : e.lastPlace;
    }

    /** /ivdeck clear, or something outside the mod (such as /kill) removing the structure. */
    public void clear(EntityMovingPlatform deck, String why) {
        archive(deck, why);
        Entry e = entryFor(deck);
        try {
            LedgerDriver.clear(this, e.rules);
        } catch (RuntimeException ex) {
            // The ledger still says it's moving, so if it's gone it will be rebuilt: nothing lost.
            ImmersiveVehicles.LOG.error("Could not record removing moving structure {}", e.id, ex);
        }
    }

    /** The entry for a running entity (made on the spot if, against the rules, it has none). */
    private Entry entryFor(EntityMovingPlatform deck) {
        Entry e = entries.get(deck.getUniqueID());
        return e != null ? e : adopt(deck);
    }

    /** Takes in a structure this ledger doesn't know (from before the ledger, or another ledger file). */
    private Entry adopt(EntityMovingPlatform deck) {
        Entry e = new Entry(deck.getUniqueID(), LedgerRules.adopted(deck.getLedgerGen(), deck.getAge()));
        e.cachedStructure = deck.getStructure();
        e.cacheTried = true;
        deck.setLedgerId(ledgerId);
        noteAt(e, deck);
        entries.put(e.id, e);
        writeAdoptedBackup(e, deck);
        try {
            saveLedger();
        } catch (RuntimeException ex) {
            ImmersiveVehicles.LOG.error("Could not record moving structure {}; the next autosave tries again", e.id, ex);
        }
        return e;
    }

    // ------------------------------------------------------------------ entities

    /**
     * Called on a structure's first server tick (after it loaded from disk or was spawned).
     * Returns true if it may run, false if it was a stale copy and has been removed.
     */
    public boolean verify(EntityMovingPlatform deck) {
        Entry e = entries.get(deck.getUniqueID());
        boolean ours = ledgerId.equals(deck.getLedgerId());
        if (e == null) {
            if (!ours) {
                ImmersiveVehicles.LOG.info("Moving structure {} is new to this world's ledger (made before it, or its ledger file "
                        + "was lost); taking it in.", deck.getUniqueID());
                adopt(deck);
                return true;
            }
            ImmersiveVehicles.LOG.info("Moving structure {}: removed a saved copy of a structure that was put back as blocks "
                    + "or removed earlier.", deck.getUniqueID());
            archive(deck, "copy of a structure that was put back or removed");
            deck.removeByLedger();
            return false;
        }
        if (!ours) deck.setLedgerId(ledgerId);
        if (LedgerRules.onEntityLoaded(e.rules, deck.getLedgerGen(), deck.getAge()) == LedgerRules.OnLoad.KEEP) {
            LedgerRules.seen(e.rules, deck.getAge());
            return true;
        }
        ImmersiveVehicles.LOG.info("Moving structure {}: removed an out-of-date saved copy (generation {}, age {}; the ledger "
                + "says {}).", deck.getUniqueID(), deck.getLedgerGen(), deck.getAge(), e.rules.encode());
        archive(deck, "out-of-date copy");
        deck.removeByLedger();
        return false;
    }

    /** Every server tick of a verified structure: one map lookup. */
    public void seen(EntityMovingPlatform deck) {
        Entry e = entries.get(deck.getUniqueID());
        if (e == null) return;
        LedgerRules.seen(e.rules, deck.getAge());
        // Without a backup a crash that lost the entity couldn't rebuild it: keep trying.
        if (!e.backupOnDisk && deck.getAge() % 100 == 0) writeAdoptedBackup(e, deck);
    }

    private void writeAdoptedBackup(Entry e, EntityMovingPlatform deck) {
        NBTTagCompound tag = new NBTTagCompound();
        deck.writeStructureAndPath(tag);
        boolean was = e.backupOnDisk;
        e.backupOnDisk = writeAtomically(backupFile(e.id), tag);
        if (!e.backupOnDisk && was) {
            ImmersiveVehicles.LOG.error("Could not write the backup of moving structure {}; trying again every 5 seconds", e.id);
        }
    }

    /**
     * A structure entity is being read from disk while another copy with its id is loaded and
     * running. Minecraft refuses the second one but keeps it in its chunk, so it would be saved
     * again and come back later; the entity marks itself dead instead (see its readFromNBT).
     */
    public static boolean otherCopyLoaded(World world, EntityMovingPlatform reading) {
        if (!(world instanceof WorldServer)) return false;
        Entity other = ((WorldServer) world).getEntityFromUuid(reading.getUniqueID());
        // A copy whose chunk is unloading in this same tick is still listed until the world's entity
        // update; vanilla swaps it for the copy being read. Only a copy held by a loaded chunk counts.
        return other instanceof EntityMovingPlatform && other != reading && !other.isDead
                && EntityMovingPlatform.heldByLoadedChunk(other);
    }

    // ------------------------------------------------------------------ repairs and saves

    /** Every 100 server ticks. */
    public void repairAll() {
        for (Entry e : new ArrayList<>(entries.values())) {
            try {
                LedgerDriver.repair(this, e.rules);
            } catch (RuntimeException ex) {
                ImmersiveVehicles.LOG.error("Repair of moving structure {} stopped; it's tried again later", e.id, ex);
            }
        }
    }

    /** WorldEvent.Save: an autosave (or /save-all) has just queued every chunk. */
    public void onWorldSave() {
        for (Entry e : new ArrayList<>(entries.values())) {
            // Every loaded chunk is saved in this same tick, with this structure and whoever is aboard.
            EntityMovingPlatform live = live(e);
            if (live != null && live.isVerified()) savedAt(e, live);
            LedgerDriver.autosave(this, e.rules);
        }
        try {
            saveLedger();
        } catch (RuntimeException ex) {
            ImmersiveVehicles.LOG.error("Autosave of the moving structure ledger failed", ex);
        }
    }

    /** WorldEvent.Unload: the world was saved and flushed (server stop, or a dimension unloading). */
    public static void onWorldUnload(World world) {
        StructureLedger l = LEDGERS.remove(world);
        if (l == null) return;
        // Forge posts this after the chunks are queued but before the chunk writer has finished
        // (the world's flush, which waits for it, comes after the event). Wait here, so the checks
        // below only end once the blocks are really on disk.
        if (!waitForChunkWriter()) return; // interrupted: leave the checks armed, nothing is lost
        for (Entry e : new ArrayList<>(l.entries.values())) {
            if (LedgerRules.onCleanUnload(e.rules, l.loadedTick(e.rules))) l.dropEntry(e.rules);
        }
        l.saveLedger();
    }

    // ------------------------------------------------------------------ LedgerDriver.Host

    @Override
    public void saveLedger() {
        NBTTagList list = new NBTTagList();
        for (Entry e : entries.values()) {
            NBTTagCompound t = new NBTTagCompound();
            t.setUniqueId("Id", e.id);
            t.setString("Rules", e.rules.encode());
            if (e.sourceOrigin != null) t.setLong("Source", e.sourceOrigin.toLong());
            if (e.placedOrigin != null) t.setLong("Placed", e.placedOrigin.toLong());
            if (e.placedTurn != 0) t.setInteger("PlacedTurn", e.placedTurn);
            t.setDouble("X", e.spot.x);
            t.setDouble("Y", e.spot.y);
            t.setDouble("Z", e.spot.z);
            t.setLong("PathTick", e.spot.pathTick);
            if (e.spot.yaw != 0) t.setDouble("Yaw", e.spot.yaw);
            t.setBoolean("Saved", e.spot.saved);
            list.appendTag(t);
        }
        NBTTagCompound root = new NBTTagCompound();
        root.setString("LedgerId", ledgerId);
        root.setTag("Entries", list);
        if (!writeAtomically(new File(dataDir, LEDGER_FILE), root))
            throw new IllegalStateException("Could not write the moving structure ledger; nothing was changed in the world");
    }

    @Override
    public void writeBackup(LedgerRules.Entry r) {
        Entry e = of(r);
        EntityMovingPlatform deck = e.pending != null ? e.pending : live(e);
        if (deck == null) throw new IllegalStateException("No structure to back up for " + e.id);
        NBTTagCompound tag = new NBTTagCompound();
        deck.writeStructureAndPath(tag);
        if (!writeAtomically(backupFile(e.id), tag))
            throw new IllegalStateException("Could not write the backup of moving structure " + e.id + "; nothing was changed in the world");
    }

    @Override
    public void addEntry(LedgerRules.Entry r) {
        entries.put(of(r).id, of(r));
    }

    @Override
    public void dropEntry(LedgerRules.Entry r) {
        Entry e = of(r);
        entries.remove(e.id);
        File f = backupFile(e.id);
        if (f.isFile() && !f.delete()) ImmersiveVehicles.LOG.warn("Could not delete {}", f);
    }

    @Override
    public boolean spawn(LedgerRules.Entry r, long tick) {
        Entry e = of(r);
        if (e.pending != null) {
            EntityMovingPlatform d = e.pending;
            e.pending = null;
            return world.spawnEntity(d);
        }
        NBTTagCompound backup = readBackup(e.id);
        EntityMovingPlatform d = backup == null ? null
                : EntityMovingPlatform.fromBackup(world, backup, e.id, r.gen, tick, e.spot, ledgerId);
        if (d == null) {
            if (!e.rebuildFailedLogged) {
                e.rebuildFailedLogged = true;
                ImmersiveVehicles.LOG.error("Moving structure {} has to be rebuilt after a crash, but its backup in {} can't be read. "
                        + "Its ledger entry is kept so nothing else removes it; see the removed folder for older copies.",
                        e.id, new File(dataDir, "immersivevehicles"));
            }
            return false;
        }
        if (!world.spawnEntity(d)) return false; // its chunk isn't loaded (spawnEntity never loads one)
        ImmersiveVehicles.LOG.warn("Moving structure {} went missing in a crash; rebuilt it from its backup at {} {} {} "
                + "(generation {}).", e.id, (int) d.posX, (int) d.posY, (int) d.posZ, r.gen);
        return true;
    }

    @Override
    public void removeEntity(LedgerRules.Entry r) {
        EntityMovingPlatform d = live(of(r));
        if (d != null) d.removeByLedger();
    }

    @Override
    public void removeBlocks(LedgerRules.Entry r, Area a) {
        Entry e = of(r);
        BlockPos origin = a == Area.SOURCE ? e.sourceOrigin : e.placedOrigin;
        BlockStructure s = a == Area.SOURCE ? structureOf(e) : placedStructure(e);
        if (origin == null || s == null) return;
        int n = s.removeMatching(world, origin, this::ownedByPlaced);
        if (n > 0 && e.pending == null && live(e) == null) {
            ImmersiveVehicles.LOG.info("Moving structure {}: took {} leftover blocks out at {} {} {} after a restart.",
                    e.id, n, origin.getX(), origin.getY(), origin.getZ());
        }
        closeStaleContainers(world);
    }

    /** True if a structure the ledger says was put back as blocks has a block at {@code p}. */
    private boolean ownedByPlaced(BlockPos p) {
        for (Entry o : entries.values()) {
            if (o.rules.state != LedgerRules.State.PLACED || o.placedOrigin == null) continue;
            BlockStructure s = placedStructure(o);
            if (s != null && s.covers(o.placedOrigin, p)) return true;
        }
        return false;
    }

    @Override
    public boolean placeBlocks(LedgerRules.Entry r) {
        Entry e = of(r);
        BlockStructure s = placedStructure(e);
        if (s == null || e.placedOrigin == null) return false;
        // Made before the first block, so an undo still knows what was set if a block throws.
        e.lastPlace = new BlockStructure.PlaceResult();
        s.placeInWorld(world, e.placedOrigin, e.lastPlace);
        return e.lastPlace.ok();
    }

    @Override
    public void undoPlace(LedgerRules.Entry r) {
        Entry e = of(r);
        BlockStructure s = placedStructure(e);
        try {
            if (s != null && e.lastPlace != null) s.undoPlace(world, e.lastPlace);
        } finally {
            closeStaleContainers(world);
        }
    }

    @Override
    public LedgerRules.PlaceCheck checkPlace(LedgerRules.Entry r) {
        Entry e = of(r);
        BlockStructure s = placedStructure(e);
        if (s == null || e.placedOrigin == null) return LedgerRules.PlaceCheck.COMPLETE; // nothing to compare with: leave it be
        LedgerRules.PlaceCheck c = s.checkPlaced(world, e.placedOrigin);
        if (c == LedgerRules.PlaceCheck.BLOCKED) {
            ImmersiveVehicles.LOG.warn("Moving structure {} was being put back at {} when the server stopped, only part of it was "
                    + "saved, and something now stands where the rest goes; it is moving again instead.", e.id, e.placedOrigin);
        }
        return c;
    }

    @Override
    public void fillPlace(LedgerRules.Entry r) {
        Entry e = of(r);
        BlockStructure s = placedStructure(e);
        if (s == null || e.placedOrigin == null) return;
        int n = s.fillMissing(world, e.placedOrigin);
        ImmersiveVehicles.LOG.warn("Moving structure {} was being put back at {} when the server stopped and only part of it was "
                + "saved; put the {} missing blocks back from its backup.", e.id, e.placedOrigin, n);
    }

    @Override
    public boolean loaded(LedgerRules.Entry r, Area a) {
        Entry e = of(r);
        if (a == Area.ENTITY) return chunkLoaded(MathHelper.floor(e.spot.x) >> 4, MathHelper.floor(e.spot.z) >> 4);
        // Only needed for a repair; skip reading the backup otherwise.
        if (a == Area.SOURCE && !r.needSourceCleanup) return false;
        if (a == Area.PLACED && !(r.needPlacedCleanup || r.needPlaceCheck)) return false;
        BlockPos origin = a == Area.SOURCE ? e.sourceOrigin : e.placedOrigin;
        BlockStructure s = a == Area.SOURCE ? structureOf(e) : placedStructure(e);
        if (origin == null || s == null) return false;
        for (long key : chunksOf(origin, s)) if (!chunkLoaded((int) (key >> 32), (int) key)) return false;
        return true;
    }

    @Override
    public boolean flush(LedgerRules.Entry r, Area a) {
        Entry e = of(r);
        Set<Long> keys = new LinkedHashSet<>();
        if (a == Area.ENTITY) {
            EntityMovingPlatform d = live(e);
            AxisAlignedBB bb = d != null ? d.getEntityBoundingBox() : new AxisAlignedBB(e.spot.x, e.spot.y, e.spot.z, e.spot.x, e.spot.y, e.spot.z);
            for (int cx = MathHelper.floor(bb.minX) >> 4; cx <= MathHelper.floor(bb.maxX) >> 4; cx++)
                for (int cz = MathHelper.floor(bb.minZ) >> 4; cz <= MathHelper.floor(bb.maxZ) >> 4; cz++) keys.add(key(cx, cz));
            keys.add(key(MathHelper.floor(e.spot.x) >> 4, MathHelper.floor(e.spot.z) >> 4));
        } else {
            BlockPos origin = a == Area.SOURCE ? e.sourceOrigin : e.placedOrigin;
            BlockStructure s = a == Area.SOURCE ? structureOf(e) : placedStructure(e);
            if (origin == null || s == null) return false;
            keys.addAll(chunksOf(origin, s));
        }
        return saveChunksNow(keys);
    }

    @Override
    @Nullable
    public Long loadedTick(LedgerRules.Entry r) {
        EntityMovingPlatform d = live(of(r));
        return d == null || !d.isVerified() ? null : d.getAge();
    }

    @Override
    public boolean copyLoaded(LedgerRules.Entry r) {
        Entity x = world.getEntityFromUuid(of(r).id);
        return x instanceof EntityMovingPlatform && !x.isDead && EntityMovingPlatform.heldByLoadedChunk(x);
    }

    // ------------------------------------------------------------------ world helpers

    @Nullable
    private EntityMovingPlatform live(Entry e) {
        Entity x = world.getEntityFromUuid(e.id);
        return x instanceof EntityMovingPlatform && !x.isDead ? (EntityMovingPlatform) x : null;
    }

    private void noteAt(Entry e, EntityMovingPlatform d) {
        e.spot.made(d.posX, d.posY, d.posZ, d.getYaw(), d.getPathTick());
    }

    private static void savedAt(Entry e, EntityMovingPlatform d) {
        e.spot.entitySaved(d.posX, d.posY, d.posZ, d.getYaw(), d.getPathTick());
    }

    /**
     * The structure entity is being written with its chunk (EntityMovingPlatform.writeEntityToNBT):
     * remember where, for a rebuild. Only the running copy the ledger knows counts.
     */
    public void onEntitySaved(EntityMovingPlatform d) {
        Entry e = entries.get(d.getUniqueID());
        if (e == null || d.isDead || !d.isVerified() || d.getLedgerGen() != e.rules.gen) return;
        savedAt(e, d);
        // A chest aboard changed since the backup was written: write it again now, as the entity is
        // saved with its chunk, so a rebuild after a crash holds what this save holds (no items
        // come back that a player took out, none put in are lost). Not while it is being put back.
        if (d.takeContentsChanged()) {
            if (e.rules.state == LedgerRules.State.MOVING && e.placing == null) writeAdoptedBackup(e, d);
            else d.markContentsChanged();
        }
    }

    private boolean chunkLoaded(int cx, int cz) {
        return world.getChunkProvider().getLoadedChunk(cx, cz) != null;
    }

    private static long key(int cx, int cz) { return ((long) cx << 32) | (cz & 0xFFFFFFFFL); }

    private static Set<Long> chunksOf(BlockPos origin, BlockStructure s) {
        Set<Long> keys = new LinkedHashSet<>();
        for (int cx = origin.getX() >> 4; cx <= (origin.getX() + s.sizeX() - 1) >> 4; cx++)
            for (int cz = origin.getZ() >> 4; cz <= (origin.getZ() + s.sizeZ() - 1) >> 4; cz++) keys.add(key(cx, cz));
        return keys;
    }

    /**
     * Saves these chunks (the loaded ones) and waits until the chunk writer has written them, so
     * the change can't be lost with the next crash. Runs only after a command, not every tick.
     * True only if every one of them was loaded and written.
     */
    private boolean saveChunksNow(Set<Long> keys) {
        ChunkProviderServer p = world.getChunkProvider();
        // Nothing may be mid-write when these chunks are queued, or their new data is dropped.
        if (!waitForChunkWriter()) return false;
        boolean any = false, all = true;
        for (long k : keys) {
            Chunk c = p.getLoadedChunk((int) (k >> 32), (int) k);
            if (c == null) {
                all = false;
                continue;
            }
            try {
                c.setLastSaveTime(world.getTotalWorldTime());
                p.chunkLoader.saveChunk(world, c);
                any = true;
            } catch (Exception ex) {
                ImmersiveVehicles.LOG.error("Could not save chunk {} {} right away; the next autosave will.", c.x, c.z, ex);
                all = false;
            }
        }
        if (any && !waitForChunkWriter()) return false;
        return all;
    }

    /**
     * Waits until Minecraft's chunk writer thread has written everything queued. False if the wait
     * was interrupted. Called before and after a command's chunk saves: in 1.12 a chunk queued
     * while the writer is busy writing that same chunk (say, right after an autosave) is silently
     * dropped, and the loader's own flush() can return while the writer thread is still mid-write.
     * Costs a short pause on the server thread, only after a command or at shutdown.
     */
    private static boolean waitForChunkWriter() {
        try {
            ThreadedFileIOBase.getThreadedIOInstance().waitForFinish();
            return true;
        } catch (InterruptedException ex) {
            Thread.currentThread().interrupt();
            ImmersiveVehicles.LOG.error("Interrupted while waiting for chunks to be written; the next autosave will.", ex);
            return false;
        }
    }

    /**
     * Players with a chest (or any block screen) open in blocks that just left the world: close it
     * now, before their next click is handled. Minecraft handles a click without checking the
     * block is still there, so an open screen could otherwise take items the structure now holds.
     */
    public static void closeStaleContainers(World world) {
        for (EntityPlayer p : world.playerEntities) {
            if (!(p instanceof EntityPlayerMP) || p.openContainer == p.inventoryContainer) continue;
            if (!p.openContainer.canInteractWith(p)) ((EntityPlayerMP) p).closeScreen();
        }
    }

    // ------------------------------------------------------------------ files

    private void load() {
        File f = new File(dataDir, LEDGER_FILE);
        if (!f.isFile()) {
            ledgerId = UUID.randomUUID().toString();
            return;
        }
        try {
            NBTTagCompound root = CompressedStreamTools.readCompressed(Files.newInputStream(f.toPath()));
            String id = root.getString("LedgerId");
            if (id.isEmpty()) throw new IOException("no ledger id");
            NBTTagList list = root.getTagList("Entries", Constants.NBT.TAG_COMPOUND);
            Map<UUID, Entry> read = new LinkedHashMap<>();
            for (int i = 0; i < list.tagCount(); i++) {
                NBTTagCompound t = list.getCompoundTagAt(i);
                Entry e = new Entry(t.getUniqueId("Id"), LedgerRules.Entry.decode(t.getString("Rules")));
                if (t.hasKey("Source")) e.sourceOrigin = BlockPos.fromLong(t.getLong("Source"));
                if (t.hasKey("Placed")) e.placedOrigin = BlockPos.fromLong(t.getLong("Placed"));
                e.placedTurn = t.getInteger("PlacedTurn");
                e.spot.x = t.getDouble("X");
                e.spot.y = t.getDouble("Y");
                e.spot.z = t.getDouble("Z");
                e.spot.pathTick = t.getLong("PathTick");
                e.spot.yaw = t.getDouble("Yaw");
                e.spot.saved = t.getBoolean("Saved");
                LedgerRules.afterRestart(e.rules);
                read.put(e.id, e);
            }
            ledgerId = id;
            entries.putAll(read);
        } catch (IOException | RuntimeException ex) {
            // Start a new ledger: every structure entity carries the old id, so each is taken in
            // as it loads rather than removed. Leftover blocks after a crash can't be cleaned up.
            ledgerId = UUID.randomUUID().toString();
            entries.clear();
            File aside = new File(dataDir, LEDGER_FILE + ".damaged-" + new SimpleDateFormat("yyyyMMdd-HHmmss").format(new Date()));
            boolean moved = f.renameTo(aside);
            ImmersiveVehicles.LOG.error("Could not read {} ({}). Started a new ledger; moving structures in {} are taken in as they "
                    + "load. If the server crashed just before, check for leftover or missing blocks near them.",
                    moved ? aside : f, moved ? "kept as " + aside.getName() : "left in place",
                    world.provider.getDimensionType().getName(), ex);
        }
    }

    private File backupFile(UUID id) {
        return new File(new File(new File(dataDir, "immersivevehicles"), "backups"), id + ".dat");
    }

    @Nullable
    private NBTTagCompound readBackup(UUID id) {
        File f = backupFile(id);
        if (!f.isFile()) return null;
        try {
            return CompressedStreamTools.readCompressed(Files.newInputStream(f.toPath()));
        } catch (IOException | RuntimeException ex) {
            ImmersiveVehicles.LOG.error("Could not read {}", f, ex);
            return null;
        }
    }

    @Nullable
    private BlockStructure structureOf(Entry e) {
        if (e.cachedStructure == null && !e.cacheTried) {
            e.cacheTried = true;
            EntityMovingPlatform d = live(e);
            if (d != null) {
                e.cachedStructure = d.getStructure();
            } else {
                NBTTagCompound tag = readBackup(e.id);
                if (tag != null && tag.hasKey("Structure")) {
                    BlockStructure s = BlockStructure.readNBT(tag.getCompoundTag("Structure"));
                    // A backup written for a turned place (placeTurned) faces the world: turn it back.
                    int turned = tag.getInteger("Turned");
                    e.cachedStructure = s == null || turned == 0 ? s : s.turned(4 - turned);
                }
            }
        }
        return e.cachedStructure;
    }

    /**
     * The blocks as they go (or went) into the world at placedOrigin: the structure turned by the
     * place's quarter turns. While a turned place runs, the very blocks the command checked.
     */
    @Nullable
    private BlockStructure placedStructure(Entry e) {
        if (e.placing != null) return e.placing;
        BlockStructure s = structureOf(e);
        if (s == null || e.placedTurn == 0) return s;
        // Kept: a repair asks once per block (ownedByPlaced), and turning copies the whole grid.
        if (e.placedCacheOf != s || e.placedCacheTurn != e.placedTurn) {
            e.placedCache = s.turned(e.placedTurn);
            e.placedCacheOf = s;
            e.placedCacheTurn = e.placedTurn;
        }
        return e.placedCache;
    }

    /** Keeps a copy of a structure the mod is about to remove, in case a rule here is wrong. */
    private void archive(EntityMovingPlatform deck, String why) {
        NBTTagCompound tag = new NBTTagCompound();
        deck.writeStructureAndPath(tag);
        tag.setString("RemovedBecause", why);
        tag.setLong("RemovedAt", System.currentTimeMillis());
        String stamp = new SimpleDateFormat("yyyyMMdd-HHmmss-SSS").format(new Date());
        File f = new File(new File(new File(dataDir, "immersivevehicles"), "removed"), deck.getUniqueID() + "-" + stamp + ".dat");
        writeAtomically(f, tag);
    }

    private static boolean writeAtomically(File target, NBTTagCompound tag) {
        File dir = target.getParentFile();
        if (!dir.isDirectory() && !dir.mkdirs()) {
            ImmersiveVehicles.LOG.error("Could not create {}", dir);
            return false;
        }
        File tmp = new File(dir, target.getName() + ".tmp");
        try {
            java.io.ByteArrayOutputStream bytes = new java.io.ByteArrayOutputStream();
            CompressedStreamTools.writeCompressed(tag, bytes); // closes the stream it's given
            try (java.io.FileOutputStream out = new java.io.FileOutputStream(tmp)) {
                bytes.writeTo(out);
                out.getFD().sync(); // on the disk before the rename, so a power cut can't leave an empty file
            }
            try {
                Files.move(tmp.toPath(), target.toPath(), StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
            } catch (AtomicMoveNotSupportedException ex) {
                Files.move(tmp.toPath(), target.toPath(), StandardCopyOption.REPLACE_EXISTING);
            }
            return true;
        } catch (IOException ex) {
            ImmersiveVehicles.LOG.error("Could not write {}", target, ex);
            return false;
        }
    }

    /** For /ivdeck ledger: one line per entry. */
    public List<String> describe() {
        List<String> out = new ArrayList<>();
        for (Entry e : entries.values()) {
            LedgerRules.Entry r = e.rules;
            boolean waiting = r.sourceCleanup > 0 || r.placedCleanup > 0 || r.placeSaves > 0 || r.removedSaves > 0;
            boolean repair = r.needSourceCleanup || r.needPlacedCleanup || r.needPlaceCheck || (r.state == LedgerRules.State.MOVING && !r.seenThisSession);
            out.add(String.format("%s %s gen %d, near %d %d %d%s%s", e.id.toString().substring(0, 8), r.state, r.gen,
                    (int) e.spot.x, (int) e.spot.y, (int) e.spot.z, waiting ? ", waiting for saves" : "",
                    repair ? ", repair waiting for its chunks" : ""));
        }
        return out;
    }
}
