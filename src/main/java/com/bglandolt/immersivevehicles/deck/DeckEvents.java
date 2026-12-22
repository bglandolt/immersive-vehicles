package com.bglandolt.immersivevehicles.deck;

import com.bglandolt.immersivevehicles.ImmersiveVehicles;
import com.bglandolt.immersivevehicles.core.Box;
import com.bglandolt.immersivevehicles.core.CarrySolver;
import com.bglandolt.immersivevehicles.core.Pose;
import com.bglandolt.immersivevehicles.core.PoseCarry;
import com.bglandolt.immersivevehicles.core.Vec3;
import com.bglandolt.immersivevehicles.entity.EntityMovingPlatform;
import com.bglandolt.immersivevehicles.structure.StructureLedger;
import net.minecraft.entity.Entity;
import net.minecraft.entity.EntityLiving;
import net.minecraft.entity.EntityLivingBase;
import net.minecraft.entity.player.EntityPlayerMP;
import net.minecraft.network.NetHandlerPlayServer;
import net.minecraftforge.event.entity.EntityJoinWorldEvent;
import net.minecraftforge.event.entity.living.LivingEvent;
import net.minecraftforge.event.entity.living.LivingSpawnEvent;
import net.minecraftforge.fml.common.eventhandler.Event;
import com.bglandolt.immersivevehicles.IVConfig;
import net.minecraftforge.event.world.GetCollisionBoxesEvent;
import net.minecraftforge.event.world.WorldEvent;
import net.minecraftforge.fml.common.eventhandler.EventPriority;
import net.minecraftforge.fml.common.eventhandler.SubscribeEvent;
import net.minecraftforge.fml.common.gameevent.TickEvent;
import net.minecraftforge.fml.relauncher.ReflectionHelper;

import java.lang.reflect.Field;
import java.util.ArrayList;
import java.util.List;

/** Server and common hooks. Client-only hooks are in client.ClientDeckEvents. */
public class DeckEvents {

    // ------------------------------------------------------------------ collision

    /**
     * Makes deck blocks solid for every entity move and collision query in the world, with no coremod:
     * Forge fires this from World.getCollisionBoxes, which Entity.move uses.
     *
     * Skipped for server-side players on purpose: the client already collided its player with the
     * deck (at the client's view of the deck, which runs about half a ping behind the server's).
     * Adding the boxes to vanilla's own check would compare against the wrong frame and teleport
     * honest players back (rubberbanding). Instead RiderSyncServer checks each player against the
     * deck in the frame the client was actually in, and corrects them if they went through it.
     */
    @SubscribeEvent
    public void onCollisionBoxes(GetCollisionBoxesEvent event) {
        List<EntityMovingPlatform> decks = DeckRegistry.get(event.getWorld());
        if (decks.isEmpty()) return;
        Entity entity = event.getEntity();
        if (entity instanceof EntityMovingPlatform || entity instanceof EntityPlayerMP) return;
        if (entity != null && entity.noClip) return;
        Box query = McBox.of(event.getAabb());
        List<Box> found = new ArrayList<>();
        for (EntityMovingPlatform deck : decks) {
            if (deck.isDead || !deck.hasPath()) continue;
            // A deck on a quarter turn (most of all, one that never turns) is square to the world:
            // vanilla collides with its exact boxes. At any other angle vanilla can't, so the deck
            // is left out here and met in its own frame after vanilla's move (TurnedDeckCollision).
            Pose pose = deck.getPose();
            if (pose.isSquare()) deck.getGeometry().collectWorldBoxes(pose, query, found);
        }
        for (Box b : found) event.getCollisionBoxesList().add(McBox.toMc(b));
    }

    /**
     * A structure is solid from the moment it joins the world (spawned, read back from a chunk, or
     * sent to a client), not from its first update. Mobs read from the same chunks can tick before
     * it, and near the edge of the loaded area the world may not update it at all while a mob on
     * its far end is updated: either way they'd fall through a floor that isn't there yet. The
     * ledger hasn't checked it yet at this point, so other structures ignore it until it has
     * (EntityMovingPlatform#checkMove); a stale copy the check removes is solid for a tick at most.
     */
    @SubscribeEvent(priority = EventPriority.LOWEST)
    public void onEntityJoinWorld(EntityJoinWorldEvent event) {
        Entity e = event.getEntity();
        if (event.isCanceled() || !(e instanceof EntityMovingPlatform) || e.isDead) return;
        EntityMovingPlatform deck = (EntityMovingPlatform) e;
        if (deck.hasPath()) DeckRegistry.ensure(deck);
    }

    // ------------------------------------------------------------------ spawning

    /**
     * No mob spawns inside a structure's blocks. Vanilla's room check only sees a structure that is
     * square to the world (collision boxes above), and another mod can allow a spawn without that
     * check: LOWEST, so this refusal has the last word, and only a body overlapping the hull's
     * real blocks is refused. Cheap: a bounds test per structure, and the box test only inside.
     */
    @SubscribeEvent(priority = EventPriority.LOWEST)
    public void onCheckSpawn(LivingSpawnEvent.CheckSpawn event) {
        if (!IVConfig.noSpawnsInsideStructures || event.getWorld().isRemote) return;
        List<EntityMovingPlatform> decks = DeckRegistry.get(event.getWorld());
        if (decks.isEmpty()) return;
        EntityLivingBase e = event.getEntityLiving();
        double w = e.width, h = e.height;
        Box body = new Box(event.getX() - w / 2, event.getY(), event.getZ() - w / 2, event.getX() + w / 2, event.getY() + h,
                event.getZ() + w / 2);
        for (EntityMovingPlatform deck : decks) {
            if (deck.isDead || deck.getGeometry() == null || !deck.worldBounds().intersects(body)) continue;
            Pose pose = deck.getPose();
            Vec3 feet = pose.local(new Vec3(event.getX(), event.getY(), event.getZ()));
            if (com.bglandolt.immersivevehicles.core.PlayerDeckCheck.isInside(deck.getGeometry(),
                    com.bglandolt.immersivevehicles.core.PlayerDeckCheck.body(feet, w, h))) {
                event.setResult(Event.Result.DENY);
                return;
            }
        }
    }

    // ------------------------------------------------------------------ server tick

    @SubscribeEvent
    public void onWorldTick(TickEvent.WorldTickEvent event) {
        if (event.phase == TickEvent.Phase.END && !event.world.isRemote) {
            DeckTicker.tickWorld(event.world, null);
            if (event.world.getTotalWorldTime() % 100 == 0) {
                StructureLedger ledger = StructureLedger.get(event.world);
                if (ledger != null) ledger.repairAll();
            }
        }
    }

    // ------------------------------------------------------------------ ledger saves (review item 3)

    /** Autosave or /save-all: the ledger notes which copy of each structure is being written. */
    @SubscribeEvent
    public void onWorldSave(WorldEvent.Save event) {
        if (event.getWorld().isRemote) return;
        StructureLedger ledger = StructureLedger.get(event.getWorld());
        if (ledger != null) ledger.onWorldSave();
    }

    /** Server stop or a dimension unloading: everything is on disk, so pending checks can end. */
    @SubscribeEvent
    public void onWorldUnload(WorldEvent.Unload event) {
        if (!event.getWorld().isRemote) StructureLedger.onWorldUnload(event.getWorld());
        DeckRegistry.forget(event.getWorld()); // both sides: a client world left behind stays in memory otherwise
    }

    // ------------------------------------------------------------------ "flying is not enabled" kick

    private static Field floatingTickCount;
    private static boolean floatingLookupDone;

    /**
     * Vanilla kicks a player who stays 80 ticks with no block under them unless allow-flight is on.
     * A deck is not a block, so players standing on one would be kicked after 4 seconds. Reset the
     * counter while the server has recently seen the player standing on (or within 2 blocks above)
     * a deck, by its own check (review item 2); being merely near a deck no longer excuses flying.
     * Reflection on a private field: the names below are NOT verified here (see HANDOFF.txt, test 6).
     */
    @SubscribeEvent
    public void onPlayerTick(TickEvent.PlayerTickEvent event) {
        if (event.phase != TickEvent.Phase.END || !(event.player instanceof EntityPlayerMP)) return;
        EntityPlayerMP player = (EntityPlayerMP) event.player;
        if (player.connection == null || !RiderSyncServer.recentlySupported(player.world, player)) return;
        Field f = floatingField();
        if (f == null) return;
        try {
            f.setInt(player.connection, 0);
        } catch (IllegalAccessException e) {
            ImmersiveVehicles.LOG.warn("Could not reset floatingTickCount", e);
            floatingTickCount = null;
        }
    }

    private static Field floatingField() {
        if (!floatingLookupDone) {
            floatingLookupDone = true;
            try {
                floatingTickCount = ReflectionHelper.findField(NetHandlerPlayServer.class,
                        "floatingTickCount", "field_147365_f");
            } catch (Exception e) {
                ImmersiveVehicles.LOG.warn("floatingTickCount field not found; players on decks may be "
                        + "kicked for flying on servers with allow-flight=false", e);
            }
        }
        return floatingTickCount;
    }

    // ------------------------------------------------------------------ stopgap mob steering

    /**
     * STOPGAP, not real deck navigation. Vanilla pathfinding reads world blocks, so on a deck in
     * mid-air it finds no floor and gives up, and a melee mob only swings at targets already in
     * reach. When a mob is standing on a deck, has a target on the same deck and has no path, steer
     * it straight at the target. Fine on a flat convex deck like the 5x5; a deck-local pathfinder
     * replaces this in a later stage.
     */
    @SubscribeEvent
    public void onLivingUpdate(LivingEvent.LivingUpdateEvent event) {
        EntityLivingBase living = event.getEntityLiving();
        if (living.world.isRemote || !(living instanceof EntityLiving)) return;
        List<EntityMovingPlatform> decks = DeckRegistry.get(living.world);
        if (decks.isEmpty()) return;
        EntityLiving mob = (EntityLiving) living;
        if (!IVConfig.deckMobSteering) return;
        // Other mods' mobs run their own fighting and waiting AI (spacing archers, ambushers that hold
        // still): steering them straight at a target would override it.
        if (!IVConfig.steerModdedMobs && !mob.getClass().getName().startsWith("net.minecraft.")) return;
        EntityLivingBase target = mob.getAttackTarget();
        if (target == null || !target.isEntityAlive() || !mob.getNavigator().noPath()) return;
        Box mobBox = McBox.of(mob.getEntityBoundingBox());
        Box targetBox = McBox.of(target.getEntityBoundingBox());
        for (EntityMovingPlatform deck : decks) {
            if (deck.isDead || !deck.hasPath()) continue;
            Pose o = deck.getPose();
            if (!PoseCarry.isGrounded(deck.getGeometry(), o, mobBox)) continue;
            Box b = deck.worldBounds();
            Box onDeck = new Box(b.minX - 1, b.minY, b.minZ - 1, b.maxX + 1, b.maxY + 3, b.maxZ + 1);
            if (!onDeck.intersects(targetBox)) continue;
            mob.getMoveHelper().setMoveTo(target.posX, target.posY, target.posZ, 1.0D);
            mob.getLookHelper().setLookPositionWithEntity(target, 30.0F, 30.0F);
            return;
        }
    }
}
