package com.bglandolt.immersivevehicles.deck;

import com.bglandolt.immersivevehicles.ImmersiveVehicles;
import com.bglandolt.immersivevehicles.core.Box;
import com.bglandolt.immersivevehicles.core.CarrySolver;
import com.bglandolt.immersivevehicles.core.Vec3;
import com.bglandolt.immersivevehicles.entity.EntityMovingPlatform;
import net.minecraft.entity.Entity;
import net.minecraft.entity.EntityLiving;
import net.minecraft.entity.EntityLivingBase;
import net.minecraft.entity.player.EntityPlayerMP;
import net.minecraft.network.NetHandlerPlayServer;
import net.minecraft.util.math.AxisAlignedBB;
import net.minecraft.world.World;
import net.minecraftforge.event.entity.living.LivingEvent;
import net.minecraftforge.event.world.GetCollisionBoxesEvent;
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
     * deck (at the client's view of the deck) and the server only checks the result. Adding the boxes
     * here would make the server's check disagree whenever the two views differ slightly, which
     * vanilla answers by teleporting the player back (rubberbanding). Trade-off: the server trusts
     * the client about deck collision, as vanilla already does for most player movement.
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
            deck.getGeometry().collectWorldBoxes(deck.getOrigin(), query, found);
        }
        for (Box b : found) event.getCollisionBoxesList().add(McBox.toMc(b));
    }

    // ------------------------------------------------------------------ server tick

    @SubscribeEvent
    public void onWorldTick(TickEvent.WorldTickEvent event) {
        if (event.phase == TickEvent.Phase.END && !event.world.isRemote) {
            DeckTicker.tickWorld(event.world, null);
        }
    }

    // ------------------------------------------------------------------ "flying is not enabled" kick

    private static Field floatingTickCount;
    private static boolean floatingLookupDone;

    /**
     * Vanilla kicks a player who stays 80 ticks with no block under them unless allow-flight is on.
     * A deck is not a block, so players standing on one would be kicked after 4 seconds. Reset the
     * counter while the player is near a deck. Reflection on a private field: the names below are
     * NOT verified here (see HANDOFF.txt, test 6).
     */
    @SubscribeEvent
    public void onPlayerTick(TickEvent.PlayerTickEvent event) {
        if (event.phase != TickEvent.Phase.END || !(event.player instanceof EntityPlayerMP)) return;
        EntityPlayerMP player = (EntityPlayerMP) event.player;
        if (player.connection == null || !isNearDeck(player.world, player.getEntityBoundingBox())) return;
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

    /**
     * Generous on purpose: the server's view of a player lags the deck by the player's ping, so
     * this only asks "is a deck close by", not "is the player exactly on it".
     */
    static boolean isNearDeck(World world, AxisAlignedBB entityBox) {
        List<EntityMovingPlatform> decks = DeckRegistry.get(world);
        if (decks.isEmpty()) return false;
        Box e = McBox.of(entityBox);
        for (EntityMovingPlatform deck : decks) {
            if (deck.isDead || !deck.hasPath()) continue;
            Box b = deck.getGeometry().worldBounds(deck.getOrigin());
            Box near = new Box(b.minX - 3, b.minY - 2, b.minZ - 3, b.maxX + 3, b.maxY + 4, b.maxZ + 3);
            if (near.intersects(e)) return true;
        }
        return false;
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
        EntityLivingBase target = mob.getAttackTarget();
        if (target == null || !target.isEntityAlive() || !mob.getNavigator().noPath()) return;
        Box mobBox = McBox.of(mob.getEntityBoundingBox());
        Box targetBox = McBox.of(target.getEntityBoundingBox());
        for (EntityMovingPlatform deck : decks) {
            if (deck.isDead || !deck.hasPath()) continue;
            Vec3 o = deck.getOrigin();
            if (!CarrySolver.isGrounded(deck.getGeometry(), o, mobBox)) continue;
            Box b = deck.getGeometry().worldBounds(o);
            Box onDeck = new Box(b.minX - 1, b.minY, b.minZ - 1, b.maxX + 1, b.maxY + 3, b.maxZ + 1);
            if (!onDeck.intersects(targetBox)) continue;
            mob.getMoveHelper().setMoveTo(target.posX, target.posY, target.posZ, 1.0D);
            mob.getLookHelper().setLookPositionWithEntity(target, 30.0F, 30.0F);
            return;
        }
    }
}
