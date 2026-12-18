package com.bglandolt.immersivevehicles.structure;

import com.bglandolt.immersivevehicles.ImmersiveVehicles;
import com.bglandolt.immersivevehicles.core.LedgerRules;
import com.bglandolt.immersivevehicles.entity.EntityMovingPlatform;
import net.minecraft.entity.Entity;
import net.minecraft.nbt.CompressedStreamTools;
import net.minecraft.nbt.NBTTagCompound;
import net.minecraft.nbt.NBTTagList;
import net.minecraft.util.math.BlockPos;
import net.minecraft.world.World;
import net.minecraft.world.WorldServer;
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
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.UUID;
import java.util.WeakHashMap;

/**
 * Minecraft side of the ledger that stops moving structures being lost or duplicated (review
 * item 3). The decisions are in {@link LedgerRules} (tested headless, crash simulation included);
 * this class keeps the entries on disk and carries the decisions out.
 *
 * Files, per dimension folder ({@code <world>/data} for the overworld, {@code <world>/DIM-1/data}
 * for the Nether, and so on):
 * <ul>
 * <li>{@code immersivevehicles_ledger.dat}: one small entry per structure. Rewritten in full,
 * atomically (temporary file, then a rename), before every assemble, spawn, load, place and clear
 * takes effect, and at every autosave.</li>
 * <li>{@code immersivevehicles/backups/<uuid>.dat}: the blocks, chest contents and path of each
 * structure, written once when it is made (they can't change while it moves). Used to rebuild a
 * structure whose entity a crash lost. Deleted with the entry.</li>
 * <li>{@code immersivevehicles/removed/<uuid>-<time>.dat}: every structure removed by the ledger,
 * by {@code /ivdeck clear} or by anything else (such as {@code /kill}). Never deleted by the mod;
 * a safety net while this code is unproven.</li>
 * </ul>
 * Cost: nothing per tick. One check pass every 100 ticks over the entries (a handful), which only
 * reads chunks for a structure that hasn't turned up after a crash. A file write per command and
 * per autosave.
 */
public final class StructureLedger {
    private static final String LEDGER_FILE = "immersivevehicles_ledger.dat";
    private static final Map<World, StructureLedger> LEDGERS = new WeakHashMap<>();

    /** One structure. */
    public static final class Entry {
        public final UUID id;
        public final LedgerRules.Entry rules;
        /** Where the blocks were assembled from (if rules.hasSource), and where they were put back (if PLACED). */
        @Nullable public BlockPos sourceOrigin, placedOrigin;
        /** Entity position and path tick at the last autosave while loaded: where a rebuild goes. */
        public double lastX, lastY, lastZ;
        public long lastPathTick;
        /** Not saved: the backup's blocks, read lazily for the share checks. */
        @Nullable BlockStructure cachedStructure;
        boolean cacheTried;

        Entry(UUID id, LedgerRules.Entry rules) {
            this.id = id;
            this.rules = rules;
        }
    }

    private final WorldServer world;
    private final File dataDir;
    private final Map<UUID, Entry> entries = new LinkedHashMap<>();
    /** The ledger file existed but couldn't be read: trust every structure rather than remove any. */
    private boolean unreadable;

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

    @Nullable
    public Entry entry(UUID id) { return entries.get(id); }

    // ------------------------------------------------------------------ commands

    /**
     * Before a new structure entity is spawned: records it, with its backup, on disk. The caller
     * then spawns the entity and, for an assemble, removes the blocks. If the spawn fails, call
     * {@link #forget}.
     */
    public Entry create(EntityMovingPlatform deck, @Nullable BlockPos sourceOrigin) {
        LedgerRules.Entry r = LedgerRules.Entry.create(sourceOrigin != null);
        Entry e = new Entry(deck.getUniqueID(), r);
        e.sourceOrigin = sourceOrigin;
        noteLoaded(e, deck);
        r.tickAtLastSave = deck.getAge();
        r.tickFloor = deck.getAge();
        LedgerRules.seen(r, deck.getAge());
        entries.put(e.id, e);
        writeBackup(e, deck);
        save();
        return e;
    }

    /** The spawn after {@link #create} failed: nothing changed in the world, drop the entry. */
    public void forget(UUID id) {
        if (entries.remove(id) != null) {
            deleteBackup(id);
            save();
        }
    }

    /** Before putting a structure back as blocks at {@code at}. */
    public void placing(EntityMovingPlatform deck, BlockPos at) {
        Entry e = entryFor(deck);
        e.placedOrigin = at;
        LedgerRules.placing(e.rules);
        save();
    }

    /** A place failed and was undone: the structure is moving again. */
    public void placeUndone(EntityMovingPlatform deck) {
        Entry e = entryFor(deck);
        e.placedOrigin = null;
        LedgerRules.revived(e.rules);
        save();
    }

    /** Before removing a structure on purpose ({@code /ivdeck clear}, or something like /kill). */
    public void removing(EntityMovingPlatform deck, String why) {
        archive(deck, why);
        Entry e = entryFor(deck);
        LedgerRules.removing(e.rules);
        save();
    }

    /** The entry for a running entity; made on the spot for structures from before the ledger. */
    private Entry entryFor(EntityMovingPlatform deck) {
        Entry e = entries.get(deck.getUniqueID());
        if (e == null) {
            e = new Entry(deck.getUniqueID(), LedgerRules.Entry.create(false));
            e.rules.gen = deck.getLedgerGen();
            noteLoaded(e, deck);
            LedgerRules.seen(e.rules, deck.getAge());
            entries.put(e.id, e);
            writeBackup(e, deck);
        }
        return e;
    }

    // ------------------------------------------------------------------ entities loading

    /**
     * Called on a structure's first server tick (after it loaded from disk or was spawned).
     * Returns true if it may run, false if it was a stale or duplicate copy and has been removed.
     */
    public boolean verify(EntityMovingPlatform deck) {
        Entry e = entries.get(deck.getUniqueID());
        if (!deck.isLedgerTracked() || unreadable || (e == null && deck.isFresh())) {
            // From before the ledger, the ledger file is damaged, or spawned this session by code
            // that didn't record it: adopt it rather than risk removing it.
            if (e == null && deck.isFresh() && deck.isLedgerTracked() && !unreadable) {
                ImmersiveVehicles.LOG.warn("Moving structure {} was spawned without a ledger entry; adopting it.", deck.getUniqueID());
            }
            Entry adopted = entryFor(deck);
            LedgerRules.seen(adopted.rules, deck.getAge());
            deck.setLedgerTracked();
            save();
            return true;
        }
        LedgerRules.OnLoad d = LedgerRules.onEntityLoaded(e == null ? null : e.rules, deck.getLedgerGen(), deck.getAge(),
                () -> e.sourceOrigin == null ? 0 : deck.getStructure().shareInWorld(world, e.sourceOrigin),
                () -> e.placedOrigin == null ? 0 : deck.getStructure().shareInWorld(world, e.placedOrigin));
        switch (d) {
            case KEEP:
                LedgerRules.seen(e.rules, deck.getAge());
                return true;
            case KEEP_REVIVE:
                ImmersiveVehicles.LOG.warn("Moving structure {} was being put back as blocks at {} when the server stopped, "
                        + "and the blocks aren't there; it is moving again.", deck.getUniqueID(), e.placedOrigin);
                e.placedOrigin = null;
                LedgerRules.revived(e.rules);
                LedgerRules.seen(e.rules, deck.getAge());
                save();
                return true;
            case REMOVE_ENTITY_UNDO_PLACE:
                int n = deck.getStructure().removeMatching(world, e.placedOrigin);
                ImmersiveVehicles.LOG.warn("Moving structure {}: after a crash both its original blocks at {} and its put-back "
                        + "copy at {} were saved; took the copy ({} blocks) out again.", deck.getUniqueID(), e.sourceOrigin, e.placedOrigin, n);
                // fall through
            case REMOVE_ENTITY_AND_ENTRY:
                if (d == LedgerRules.OnLoad.REMOVE_ENTITY_AND_ENTRY) {
                    ImmersiveVehicles.LOG.info("Moving structure {}: its blocks are in the world, so this saved copy of it is extra; removed it.",
                            deck.getUniqueID());
                }
                archive(deck, "extra copy after a crash");
                deck.removeByLedger();
                entries.remove(deck.getUniqueID());
                deleteBackup(deck.getUniqueID());
                save();
                return false;
            default: // REMOVE_ENTITY
                ImmersiveVehicles.LOG.info("Moving structure {}: removed an out-of-date saved copy (generation {}, tick {}).",
                        deck.getUniqueID(), deck.getLedgerGen(), deck.getAge());
                archive(deck, "out-of-date copy");
                deck.removeByLedger();
                return false;
        }
    }

    // ------------------------------------------------------------------ periodic check

    /** Every 100 server ticks: structures that should exist but haven't turned up. */
    public void checkUnseen() {
        boolean changed = false;
        for (Entry e : new ArrayList<>(entries.values())) {
            Entity loaded = world.getEntityFromUuid(e.id);
            if (loaded instanceof EntityMovingPlatform && !loaded.isDead) {
                EntityMovingPlatform deck = (EntityMovingPlatform) loaded;
                noteLoaded(e, deck); // not saved until the next autosave
                if (deck.isVerified()) LedgerRules.seen(e.rules, deck.getAge());
                continue;
            }
            BlockPos known = e.rules.state == LedgerRules.State.PLACED && e.placedOrigin != null
                    ? e.placedOrigin : new BlockPos(e.lastX, e.lastY, e.lastZ);
            boolean chunkLoaded = world.getChunkProvider().getLoadedChunk(known.getX() >> 4, known.getZ() >> 4) != null;
            LedgerRules.OnUnseen d = LedgerRules.onUnseen(e.rules, chunkLoaded,
                    () -> share(e, e.sourceOrigin), () -> share(e, e.placedOrigin));
            switch (d) {
                case WAIT:
                    break;
                case DROP_ENTRY:
                    entries.remove(e.id);
                    deleteBackup(e.id);
                    changed = true;
                    break;
                case UNDO_PLACE: {
                    BlockStructure s = structureOf(e);
                    int n = s == null ? 0 : s.removeMatching(world, e.placedOrigin);
                    ImmersiveVehicles.LOG.warn("Moving structure {}: after a crash both its original blocks at {} and its put-back "
                            + "copy at {} were saved; took the copy ({} blocks) out again.", e.id, e.sourceOrigin, e.placedOrigin, n);
                    entries.remove(e.id);
                    deleteBackup(e.id);
                    changed = true;
                    break;
                }
                case REBUILD:
                    changed |= rebuild(e);
                    break;
            }
        }
        if (changed) save();
    }

    private double share(Entry e, @Nullable BlockPos at) {
        if (at == null) return 0;
        BlockStructure s = structureOf(e);
        return s == null ? 0 : s.shareInWorld(world, at);
    }

    private boolean rebuild(Entry e) {
        NBTTagCompound backup = readBackup(e.id);
        if (backup == null) {
            ImmersiveVehicles.LOG.error("Moving structure {} is missing after a crash and its backup can't be read; "
                    + "it can't be rebuilt. Check {}.", e.id, new File(dataDir, "immersivevehicles"));
            e.rules.seenThisSession = true; // don't try again this session
            return false;
        }
        long tick = Math.max(e.rules.tickAtLastSave, e.rules.sessionMaxTick) + 1;
        EntityMovingPlatform deck = EntityMovingPlatform.fromBackup(world, backup, e.id, e.rules.gen + 1, tick, e.lastPathTick);
        if (deck == null) {
            ImmersiveVehicles.LOG.error("Moving structure {} is missing after a crash and its backup has no usable blocks.", e.id);
            e.rules.seenThisSession = true;
            return false;
        }
        if (!world.spawnEntity(deck)) return false; // usually: the real one is loaded after all (same id); look again later
        LedgerRules.rebuilt(e.rules, tick);
        e.placedOrigin = null;
        ImmersiveVehicles.LOG.warn("Moving structure {} went missing in a crash; rebuilt it from its backup at {} {} {}.",
                e.id, (int) deck.posX, (int) deck.posY, (int) deck.posZ);
        return true;
    }

    // ------------------------------------------------------------------ saves

    /** WorldEvent.Save: an autosave (or /save-all) is writing every chunk. */
    public void onWorldSave() {
        for (Iterator<Entry> it = entries.values().iterator(); it.hasNext(); ) {
            Entry e = it.next();
            Entity loaded = world.getEntityFromUuid(e.id);
            Long tick = null;
            if (loaded instanceof EntityMovingPlatform && !loaded.isDead && ((EntityMovingPlatform) loaded).isVerified()) {
                noteLoaded(e, (EntityMovingPlatform) loaded);
                tick = ((EntityMovingPlatform) loaded).getAge();
            }
            if (LedgerRules.onAutosave(e.rules, tick)) {
                it.remove();
                deleteBackup(e.id);
            }
        }
        save();
    }

    /** WorldEvent.Unload: the world was saved and flushed (server stop, or a dimension unloading). */
    public static void onWorldUnload(World world) {
        StructureLedger l = LEDGERS.remove(world);
        if (l == null) return;
        for (Iterator<Entry> it = l.entries.values().iterator(); it.hasNext(); ) {
            Entry e = it.next();
            Entity loaded = l.world.getEntityFromUuid(e.id);
            Long tick = null;
            if (loaded instanceof EntityMovingPlatform && !loaded.isDead && ((EntityMovingPlatform) loaded).isVerified()) {
                l.noteLoaded(e, (EntityMovingPlatform) loaded);
                tick = ((EntityMovingPlatform) loaded).getAge();
            }
            if (LedgerRules.onCleanUnload(e.rules, tick)) {
                it.remove();
                l.deleteBackup(e.id);
            }
        }
        l.save();
    }

    private void noteLoaded(Entry e, EntityMovingPlatform deck) {
        e.lastX = deck.posX;
        e.lastY = deck.posY;
        e.lastZ = deck.posZ;
        e.lastPathTick = deck.getPathTick();
    }

    // ------------------------------------------------------------------ files

    private void load() {
        File f = new File(dataDir, LEDGER_FILE);
        if (!f.isFile()) return;
        try {
            NBTTagCompound root = CompressedStreamTools.readCompressed(Files.newInputStream(f.toPath()));
            NBTTagList list = root.getTagList("Entries", Constants.NBT.TAG_COMPOUND);
            for (int i = 0; i < list.tagCount(); i++) {
                NBTTagCompound t = list.getCompoundTagAt(i);
                LedgerRules.Entry r = new LedgerRules.Entry();
                r.state = LedgerRules.State.values()[Math.max(0, Math.min(2, t.getInteger("State")))];
                r.gen = t.getInteger("Gen");
                r.pendingSaves = t.getInteger("Pending");
                r.hasSource = t.getBoolean("HasSource");
                r.sourcePendingSaves = t.getInteger("SourcePending");
                r.tickAtLastSave = t.getLong("TickAtLastSave");
                r.tickFloor = t.getLong("TickFloor");
                Entry e = new Entry(t.getUniqueId("Id"), r);
                if (t.hasKey("Source")) e.sourceOrigin = BlockPos.fromLong(t.getLong("Source"));
                if (t.hasKey("Placed")) e.placedOrigin = BlockPos.fromLong(t.getLong("Placed"));
                e.lastX = t.getDouble("X");
                e.lastY = t.getDouble("Y");
                e.lastZ = t.getDouble("Z");
                e.lastPathTick = t.getLong("PathTick");
                entries.put(e.id, e);
            }
        } catch (IOException | RuntimeException ex) {
            unreadable = true;
            entries.clear();
            ImmersiveVehicles.LOG.error("Could not read {}; moving structures in {} will be kept as they load, "
                    + "without duplicate checks, until it is rewritten.", f, world.provider.getDimensionType().getName(), ex);
        }
    }

    private void save() {
        NBTTagList list = new NBTTagList();
        for (Entry e : entries.values()) {
            NBTTagCompound t = new NBTTagCompound();
            t.setUniqueId("Id", e.id);
            t.setInteger("State", e.rules.state.ordinal());
            t.setInteger("Gen", e.rules.gen);
            t.setInteger("Pending", e.rules.pendingSaves);
            t.setBoolean("HasSource", e.rules.hasSource);
            t.setInteger("SourcePending", e.rules.sourcePendingSaves);
            t.setLong("TickAtLastSave", e.rules.tickAtLastSave);
            t.setLong("TickFloor", e.rules.tickFloor);
            if (e.sourceOrigin != null) t.setLong("Source", e.sourceOrigin.toLong());
            if (e.placedOrigin != null) t.setLong("Placed", e.placedOrigin.toLong());
            t.setDouble("X", e.lastX);
            t.setDouble("Y", e.lastY);
            t.setDouble("Z", e.lastZ);
            t.setLong("PathTick", e.lastPathTick);
            list.appendTag(t);
        }
        NBTTagCompound root = new NBTTagCompound();
        root.setTag("Entries", list);
        if (writeAtomically(new File(dataDir, LEDGER_FILE), root)) unreadable = false;
    }

    private File backupFile(UUID id) {
        return new File(new File(new File(dataDir, "immersivevehicles"), "backups"), id + ".dat");
    }

    private void writeBackup(Entry e, EntityMovingPlatform deck) {
        NBTTagCompound tag = new NBTTagCompound();
        deck.writeStructureAndPath(tag);
        writeAtomically(backupFile(e.id), tag);
        e.cachedStructure = deck.getStructure();
        e.cacheTried = true;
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
        if (!e.cacheTried) {
            e.cacheTried = true;
            NBTTagCompound tag = readBackup(e.id);
            if (tag != null && tag.hasKey("Structure")) e.cachedStructure = BlockStructure.readNBT(tag.getCompoundTag("Structure"));
        }
        return e.cachedStructure;
    }

    private void deleteBackup(UUID id) {
        File f = backupFile(id);
        if (f.isFile() && !f.delete()) ImmersiveVehicles.LOG.warn("Could not delete {}", f);
    }

    /** Keeps a copy of a structure the mod is about to remove, in case a rule here is wrong. */
    private void archive(EntityMovingPlatform deck, String why) {
        NBTTagCompound tag = new NBTTagCompound();
        deck.writeStructureAndPath(tag);
        tag.setString("RemovedBecause", why);
        tag.setLong("RemovedAt", System.currentTimeMillis());
        String stamp = new SimpleDateFormat("yyyyMMdd-HHmmss").format(new Date());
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
            try (java.io.OutputStream out = Files.newOutputStream(tmp.toPath())) {
                CompressedStreamTools.writeCompressed(tag, out);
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
    public java.util.List<String> describe() {
        java.util.List<String> out = new ArrayList<>();
        for (Entry e : entries.values()) {
            out.add(String.format("%s %s gen %d, near %d %d %d%s", e.id.toString().substring(0, 8), e.rules.state, e.rules.gen,
                    (int) e.lastX, (int) e.lastY, (int) e.lastZ,
                    e.rules.pending() || e.rules.sourcePending() ? ", waiting for saves" : ""));
        }
        return out;
    }
}
