package com.bglandolt.immersivevehicles.structure;

import com.bglandolt.immersivevehicles.core.Vec3;
import com.bglandolt.immersivevehicles.entity.EntityMovingPlatform;
import net.minecraft.entity.player.EntityPlayer;
import net.minecraft.inventory.IInventory;
import net.minecraft.inventory.ItemStackHelper;
import net.minecraft.item.ItemStack;
import net.minecraft.nbt.NBTTagCompound;
import net.minecraft.util.NonNullList;
import net.minecraft.util.text.ITextComponent;
import net.minecraft.util.text.TextComponentTranslation;

/**
 * A chest aboard a moving structure, opened while it moves or stands. Its items ARE the chest's
 * saved data in the structure (the cell's tile entity NBT): every change is written there at once,
 * so the structure's next save, its ledger backup and putting it back as blocks all see exactly
 * what the players see. There is never a second copy to drift apart: one instance per chest, shared
 * by everyone who has it open (EntityMovingPlatform#chestAt), dropped when the last one closes.
 *
 * Before the structure is put back as blocks, cleared, or turned into a wreck's place, everyone's
 * screen on its chests is closed first (EntityMovingPlatform#closeChests), so nothing is changed
 * mid-move. Server only.
 */
public final class StructureChest implements IInventory {
    /** Reach to open and keep using a chest aboard, from the eyes, in the structure's frame. */
    public static final double REACH = 6.0;
    private static final int SIZE = 27;

    private final EntityMovingPlatform deck;
    public final int x, y, z;
    private final NBTTagCompound data;
    private final NonNullList<ItemStack> items = NonNullList.withSize(SIZE, ItemStack.EMPTY);
    private final String name;
    private int viewers;

    public StructureChest(EntityMovingPlatform deck, int x, int y, int z, NBTTagCompound data) {
        this.deck = deck;
        this.x = x;
        this.y = y;
        this.z = z;
        this.data = data;
        this.name = data.hasKey("CustomName", 8) ? data.getString("CustomName") : "container.chest";
        rollLoot();
        ItemStackHelper.loadAllItems(data, items);
    }

    /**
     * A chest taken aboard before anyone opened it (a village's or a dungeon's) still holds only its loot table: rolled
     * now, on its first opening, as vanilla rolls it. Otherwise it would show empty aboard, and once put back as a block
     * vanilla would roll the table over whatever players had stored in it.
     */
    private void rollLoot() {
        if (!data.hasKey("LootTable", 8) || !(deck.world instanceof net.minecraft.world.WorldServer)) return;
        try {
            // Straight from the table, as vanilla's fillWithLoot does, but into a plain inventory: a chest at the
            // captured position would reach back to where the chest stood before it sailed away.
            net.minecraft.world.WorldServer world = (net.minecraft.world.WorldServer) deck.world;
            net.minecraft.world.storage.loot.LootTable table = world.getLootTableManager()
                    .getLootTableFromLocation(new net.minecraft.util.ResourceLocation(data.getString("LootTable")));
            long seed = data.getLong("LootTableSeed");
            java.util.Random rand = seed == 0L ? new java.util.Random() : new java.util.Random(seed);
            net.minecraft.inventory.InventoryBasic rolled = new net.minecraft.inventory.InventoryBasic("", false, SIZE);
            table.fillInventory(rolled, rand, new net.minecraft.world.storage.loot.LootContext.Builder(world).build());
            NonNullList<ItemStack> out = NonNullList.withSize(SIZE, ItemStack.EMPTY);
            for (int i = 0; i < SIZE; i++) out.set(i, rolled.getStackInSlot(i));
            data.removeTag("LootTable");
            data.removeTag("LootTableSeed");
            ItemStackHelper.saveAllItems(data, out, true);
            deck.markContentsChanged();
        } catch (RuntimeException ex) {
            // A table that won't roll leaves the chest as it was: empty aboard, its table kept for when it is put back.
            com.bglandolt.immersivevehicles.ImmersiveVehicles.LOG.error("A chest aboard couldn't roll its loot table", ex);
        }
    }

    /** Writes the items into the structure's saved data, and marks it for its next backup. */
    private void writeBack() {
        ItemStackHelper.saveAllItems(data, items, true);
        deck.markContentsChanged();
    }

    public boolean hasViewers() { return viewers > 0; }

    @Override public int getSizeInventory() { return SIZE; }

    @Override
    public boolean isEmpty() {
        for (ItemStack s : items) if (!s.isEmpty()) return false;
        return true;
    }

    @Override public ItemStack getStackInSlot(int index) { return items.get(index); }

    @Override
    public ItemStack decrStackSize(int index, int count) {
        ItemStack out = ItemStackHelper.getAndSplit(items, index, count);
        if (!out.isEmpty()) writeBack();
        return out;
    }

    @Override
    public ItemStack removeStackFromSlot(int index) {
        ItemStack out = ItemStackHelper.getAndRemove(items, index);
        writeBack();
        return out;
    }

    @Override
    public void setInventorySlotContents(int index, ItemStack stack) {
        items.set(index, stack);
        if (stack.getCount() > getInventoryStackLimit()) stack.setCount(getInventoryStackLimit());
        writeBack();
    }

    @Override public int getInventoryStackLimit() { return 64; }

    /** Changes inside a stack (its count changed in place by a container) land here. */
    @Override public void markDirty() { writeBack(); }

    /**
     * Still reachable: the structure is running, and the player is within reach of this chest in
     * the structure's current frame (it moves with them while they ride it). When this turns
     * false, vanilla closes the screen on its own.
     */
    @Override
    public boolean isUsableByPlayer(EntityPlayer player) {
        if (deck.isDead || !deck.chestsOpen()) return false;
        Vec3 eye = deck.getPose().local(new Vec3(player.posX, player.posY + player.getEyeHeight(), player.posZ));
        double dx = eye.x - (x + 0.5), dy = eye.y - (y + 0.5), dz = eye.z - (z + 0.5);
        return dx * dx + dy * dy + dz * dz <= REACH * REACH;
    }

    @Override public void openInventory(EntityPlayer player) { viewers++; }

    @Override
    public void closeInventory(EntityPlayer player) {
        viewers = Math.max(0, viewers - 1);
        if (viewers == 0) deck.chestClosed(this);
    }

    @Override public boolean isItemValidForSlot(int index, ItemStack stack) { return true; }
    @Override public int getField(int id) { return 0; }
    @Override public void setField(int id, int value) {}
    @Override public int getFieldCount() { return 0; }

    @Override
    public void clear() {
        items.clear();
        writeBack();
    }

    @Override public String getName() { return name; }
    @Override public boolean hasCustomName() { return data.hasKey("CustomName", 8); }

    @Override
    public ITextComponent getDisplayName() {
        return hasCustomName() ? new net.minecraft.util.text.TextComponentString(name) : new TextComponentTranslation(name);
    }
}
