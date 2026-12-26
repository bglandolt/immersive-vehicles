package com.bglandolt.immersivevehicles.client;

import com.bglandolt.immersivevehicles.deck.DeckRegistry;
import com.bglandolt.immersivevehicles.entity.EntityMovingPlatform;
import java.util.ArrayList;
import java.util.Collections;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Set;
import javax.annotation.Nullable;
import net.minecraft.client.Minecraft;
import net.minecraft.client.renderer.entity.RenderManager;
import net.minecraft.client.renderer.tileentity.TileEntitySpecialRenderer;
import net.minecraft.entity.Entity;
import net.minecraft.tileentity.TileEntity;
import net.minecraft.util.math.AxisAlignedBB;
import net.minecraft.util.math.BlockPos;
import net.minecraftforge.fml.client.registry.ClientRegistry;

/**
 * Draws the structures vanilla leaves out. Vanilla draws the entities of the 16-block chunk
 * sections in view, and an entity is in the one section its position is in: a structure's corner.
 * With that section behind the player the whole ship vanished under their feet, every 16 blocks it
 * sailed. This stands in as one tile entity that is always in view (vanilla's own list for beacons),
 * drawn right after the entities, and draws whichever structure wasn't drawn with them.
 */
final class DeckDrawer extends TileEntity {
    private static final DeckDrawer INSTANCE = new DeckDrawer();
    /** Structures drawn with vanilla's entities in the render that is running. */
    private static final Set<EntityMovingPlatform> DRAWN = Collections.newSetFromMap(new IdentityHashMap<>());

    private DeckDrawer() {
        setPos(BlockPos.ORIGIN);
    }

    static void register() {
        ClientRegistry.bindTileEntitySpecialRenderer(DeckDrawer.class, new Renderer());
    }

    /** Client tick: on vanilla's list while this world has structures (vanilla empties it when it reloads its chunks). */
    static void tick(Minecraft mc) {
        boolean wanted = !DeckRegistry.get(mc.world).isEmpty();
        INSTANCE.setWorld(mc.world);
        Entity view = mc.getRenderViewEntity();
        if (view != null) INSTANCE.setPos(new BlockPos(view)); // vanilla draws a tile entity only in a loaded chunk
        List<TileEntity> self = Collections.singletonList(INSTANCE), none = Collections.emptyList();
        mc.renderGlobal.updateTileEntities(wanted ? none : self, wanted ? self : none);
    }

    /** Left the world: holds neither it nor its structures. */
    static void clear() {
        INSTANCE.setWorld(null);
        DRAWN.clear();
    }

    /** Called as a structure is drawn. */
    static void drawn(EntityMovingPlatform deck) {
        DRAWN.add(deck);
    }

    @Override
    public AxisAlignedBB getRenderBoundingBox() { return INFINITE_EXTENT_AABB; }

    @Override
    public double getDistanceSq(double x, double y, double z) { return 0; }

    private static final class Renderer extends TileEntitySpecialRenderer<DeckDrawer> {
        @Override
        public void render(DeckDrawer te, double x, double y, double z, float partialTicks, int destroyStage, float alpha) {
            Minecraft mc = Minecraft.getMinecraft();
            Entity view = mc.getRenderViewEntity();
            if (mc.world == null || view == null) return;
            RenderManager manager = mc.getRenderManager();
            for (EntityMovingPlatform deck : new ArrayList<>(DeckRegistry.get(mc.world))) {
                if (DRAWN.contains(deck) || deck.isDead || deck.world != mc.world || !deck.hasPath()) continue;
                if (!deck.isInRangeToRender3d(manager.viewerPosX, manager.viewerPosY, manager.viewerPosZ)) continue;
                manager.renderEntityStatic(deck, partialTicks, false);
            }
            DRAWN.clear();
        }

        @Override
        public boolean isGlobalRenderer(@Nullable DeckDrawer te) { return true; }
    }
}
