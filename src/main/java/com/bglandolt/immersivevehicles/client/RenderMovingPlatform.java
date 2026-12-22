package com.bglandolt.immersivevehicles.client;

import com.bglandolt.immersivevehicles.entity.EntityMovingPlatform;
import com.bglandolt.immersivevehicles.structure.BlockStructure;
import com.bglandolt.immersivevehicles.structure.StructureBlockAccess;
import net.minecraft.block.BlockChest;
import net.minecraft.block.BlockEnderChest;
import net.minecraft.block.state.IBlockState;
import net.minecraft.client.renderer.RenderHelper;
import net.minecraft.client.renderer.tileentity.TileEntityRendererDispatcher;
import net.minecraft.client.renderer.tileentity.TileEntitySpecialRenderer;
import net.minecraft.init.Blocks;
import net.minecraft.tileentity.TileEntity;
import net.minecraft.tileentity.TileEntityChest;
import net.minecraft.tileentity.TileEntityEnderChest;
import net.minecraft.util.EnumFacing;
import java.util.ArrayList;
import java.util.List;
import net.minecraft.client.Minecraft;
import net.minecraft.client.renderer.BlockRendererDispatcher;
import net.minecraft.client.renderer.BufferBuilder;
import net.minecraft.client.renderer.GLAllocation;
import net.minecraft.client.renderer.GlStateManager;
import net.minecraft.client.renderer.Tessellator;
import net.minecraft.client.renderer.entity.Render;
import net.minecraft.client.renderer.entity.RenderManager;
import net.minecraft.client.renderer.texture.TextureMap;
import net.minecraft.client.renderer.vertex.DefaultVertexFormats;
import net.minecraft.util.BlockRenderLayer;
import net.minecraft.util.EnumBlockRenderType;
import net.minecraft.util.ResourceLocation;
import net.minecraft.util.math.BlockPos;
import net.minecraftforge.client.ForgeHooksClient;
import org.lwjgl.opengl.GL11;

import javax.annotation.Nullable;
import java.util.IdentityHashMap;
import java.util.Iterator;
import java.util.Map;

/**
 * Draws a moving structure (stage 2). The blocks are turned into vertices once per structure and
 * kept on the graphics card as two OpenGL display lists (solid + cut-out, then see-through), the
 * way vanilla 1.12 draws terrain when VBOs are off. Each frame is then two draw calls, whatever
 * the structure's size.
 *
 * Faces hidden between the structure's own blocks are skipped, connected blocks (fences, panes,
 * stairs) connect to each other, and light is full daylight scaled by the day/night lightmap.
 *
 * Chests and ender chests, which vanilla draws with a tile entity renderer, are drawn closed by
 * that renderer. Not drawn yet: other tile-entity-drawn blocks (signs, banners, skulls, beds) and
 * animated special models. Known gap; see HANDOFF.txt.
 */
public class RenderMovingPlatform extends Render<EntityMovingPlatform> {

    private static final class Lists {
        final BlockStructure structure;
        final int base; // base = solid+cutout, base + 1 = translucent
        /** Chests and ender chests: {x, y, z, turn in degrees, kind (0 chest, 1 trapped, 2 ender)}. Drawn by their own renderer. */
        final List<int[]> chests = new ArrayList<>();

        Lists(BlockStructure structure, int base) {
            this.structure = structure;
            this.base = base;
        }
    }

    /** Stand-ins with no world, one per kind: vanilla's chest renderer draws a single closed chest for them. */
    private static TileEntityChest chest, trapped;
    private static TileEntityEnderChest ender;

    private static final Map<EntityMovingPlatform, Lists> LISTS = new IdentityHashMap<>();

    public RenderMovingPlatform(RenderManager manager) {
        super(manager);
        this.shadowSize = 0.0F;
    }

    @Override
    public void doRender(EntityMovingPlatform deck, double x, double y, double z, float entityYaw, float partialTicks) {
        Lists lists = LISTS.get(deck);
        if (lists == null || lists.structure != deck.getStructure()) {
            if (lists != null) GLAllocation.deleteDisplayLists(lists.base, 2);
            lists = compile(deck.getStructure());
            LISTS.put(deck, lists);
        }

        // x, y, z = render-space position of the deck origin, already interpolated by the caller.
        // Local block (bx, by, bz) was compiled at (bx, by, bz), so one translate places it all,
        // and a turned deck (stage 4) turns about its pivot. GL turns the other way round to
        // Minecraft's yaw, hence the minus.
        bindEntityTexture(deck);
        GlStateManager.pushMatrix();
        GlStateManager.translate(x, y, z);
        double yaw = deck.getPrevYaw() + (deck.getYaw() - deck.getPrevYaw()) * partialTicks;
        if (yaw != 0) {
            com.bglandolt.immersivevehicles.core.Vec3 pivot = deck.getPivot();
            GlStateManager.translate(pivot.x, 0, pivot.z);
            GlStateManager.rotate((float) -yaw, 0, 1, 0);
            GlStateManager.translate(-pivot.x, 0, -pivot.z);
        }
        // Stages 6 and 7: a boat afloat or an airship sways (drawn only; its floor stays level for
        // walking). Roll about the deck's z axis, then pitch about its x, then heave, about the
        // middle of the hull's bottom: the same turns DeckSway lifts riders by.
        if (deck.isRocking()) {
            com.bglandolt.immersivevehicles.core.Waves.Sway sway = deck.sway(partialTicks);
            com.bglandolt.immersivevehicles.core.Vec3 c = deck.swayCentre();
            GlStateManager.translate(c.x, c.y + sway.heave, c.z);
            GlStateManager.rotate((float) sway.pitch, 1, 0, 0);
            GlStateManager.rotate((float) sway.roll, 0, 0, 1);
            GlStateManager.translate(-c.x, -c.y, -c.z);
        }
        GlStateManager.disableLighting();
        GlStateManager.shadeModel(Minecraft.isAmbientOcclusionEnabled() ? GL11.GL_SMOOTH : GL11.GL_FLAT);
        GlStateManager.enableCull();
        GlStateManager.callList(lists.base);
        if (!lists.chests.isEmpty()) {
            drawChests(lists, partialTicks);
            bindEntityTexture(deck);
            GlStateManager.disableLighting();
        }
        GlStateManager.enableBlend();
        GlStateManager.blendFunc(GlStateManager.SourceFactor.SRC_ALPHA, GlStateManager.DestFactor.ONE_MINUS_SRC_ALPHA);
        GlStateManager.depthMask(false);
        GlStateManager.callList(lists.base + 1);
        GlStateManager.depthMask(true);
        GlStateManager.disableBlend();
        GlStateManager.shadeModel(GL11.GL_FLAT);
        GlStateManager.enableLighting();
        GlStateManager.popMatrix();
        super.doRender(deck, x, y, z, entityYaw, partialTicks);
    }

    /**
     * Chests and ender chests aboard, which vanilla draws with a tile entity renderer, not a model.
     * A stand-in with no world draws as a closed chest facing south; each is turned to its block's
     * own facing about its middle, the turn vanilla's renderer would make from the block's metadata.
     */
    private static void drawChests(Lists lists, float partialTicks) {
        if (chest == null) {
            chest = new TileEntityChest(BlockChest.Type.BASIC);
            trapped = new TileEntityChest(BlockChest.Type.TRAP);
            ender = new TileEntityEnderChest();
        }
        TileEntityRendererDispatcher d = TileEntityRendererDispatcher.instance;
        RenderHelper.enableStandardItemLighting();
        GlStateManager.enableLighting();
        for (int[] c : lists.chests) {
            TileEntity te = c[4] == 2 ? ender : c[4] == 1 ? trapped : chest;
            GlStateManager.pushMatrix();
            GlStateManager.translate(c[0] + 0.5, c[1], c[2] + 0.5);
            GlStateManager.rotate(c[3], 0, 1, 0);
            GlStateManager.translate(-0.5, 0, -0.5);
            try {
                TileEntitySpecialRenderer<TileEntity> r = d.getRenderer(te);
                if (r != null) r.render(te, 0, 0, 0, partialTicks, -1, 1.0F);
            } catch (RuntimeException ignored) {
                // drawing is best effort: a failure here must not stop the ship drawing
            }
            GlStateManager.popMatrix();
        }
        RenderHelper.disableStandardItemLighting();
    }

    /** Degrees vanilla's chest renderers turn a chest facing this way (south is 0). */
    private static int chestTurn(EnumFacing f) {
        switch (f) {
            case NORTH: return 180;
            case WEST: return 90;
            case EAST: return -90;
            default: return 0;
        }
    }

    private static Lists compile(BlockStructure s) {
        int base = GLAllocation.generateDisplayLists(2);
        StructureBlockAccess access = new StructureBlockAccess(s);
        BlockRendererDispatcher dispatcher = Minecraft.getMinecraft().getBlockRendererDispatcher();
        Tessellator tessellator = Tessellator.getInstance();
        BufferBuilder buffer = tessellator.getBuffer();
        BlockRenderLayer[][] passes = {
                {BlockRenderLayer.SOLID, BlockRenderLayer.CUTOUT_MIPPED, BlockRenderLayer.CUTOUT},
                {BlockRenderLayer.TRANSLUCENT}};
        try {
            for (int pass = 0; pass < 2; pass++) {
                GlStateManager.glNewList(base + pass, GL11.GL_COMPILE);
                buffer.begin(GL11.GL_QUADS, DefaultVertexFormats.BLOCK);
                for (BlockRenderLayer layer : passes[pass]) {
                    ForgeHooksClient.setRenderLayer(layer); // multi-layer models ask which layer is drawing
                    for (int by = 0; by < s.sizeY(); by++) {
                        for (int bz = 0; bz < s.sizeZ(); bz++) {
                            for (int bx = 0; bx < s.sizeX(); bx++) {
                                IBlockState state = s.getState(bx, by, bz);
                                if (state.getRenderType() == EnumBlockRenderType.INVISIBLE) continue;
                                if (!state.getBlock().canRenderInLayer(state, layer)) continue;
                                try {
                                    dispatcher.renderBlock(state, new BlockPos(bx, by, bz), access, buffer);
                                } catch (RuntimeException ignored) {
                                    // one odd modded block shouldn't stop the rest drawing
                                }
                            }
                        }
                    }
                }
                tessellator.draw();
                GlStateManager.glEndList();
            }
        } finally {
            ForgeHooksClient.setRenderLayer(null);
        }
        Lists lists = new Lists(s, base);
        for (int by = 0; by < s.sizeY(); by++)
            for (int bz = 0; bz < s.sizeZ(); bz++)
                for (int bx = 0; bx < s.sizeX(); bx++) {
                    IBlockState state = s.getState(bx, by, bz);
                    try {
                        if (state.getBlock() instanceof BlockChest) {
                            lists.chests.add(new int[]{bx, by, bz, chestTurn(state.getValue(BlockChest.FACING)),
                                    state.getBlock() == Blocks.TRAPPED_CHEST ? 1 : 0});
                        } else if (state.getBlock() instanceof BlockEnderChest) {
                            lists.chests.add(new int[]{bx, by, bz, chestTurn(state.getValue(BlockEnderChest.FACING)), 2});
                        }
                    } catch (IllegalArgumentException ignored) {
                        // a modded chest without vanilla's facing: left undrawn, as before
                    }
                }
        return lists;
    }

    /** Frees the display lists of decks that are gone. Called from the client tick now and then. */
    static void sweep(boolean all) {
        Iterator<Map.Entry<EntityMovingPlatform, Lists>> it = LISTS.entrySet().iterator();
        while (it.hasNext()) {
            Map.Entry<EntityMovingPlatform, Lists> e = it.next();
            if (all || e.getKey().isDead || e.getKey().world != Minecraft.getMinecraft().world) {
                GLAllocation.deleteDisplayLists(e.getValue().base, 2);
                it.remove();
            }
        }
    }

    @Nullable
    @Override
    protected ResourceLocation getEntityTexture(EntityMovingPlatform entity) {
        return TextureMap.LOCATION_BLOCKS_TEXTURE;
    }
}
