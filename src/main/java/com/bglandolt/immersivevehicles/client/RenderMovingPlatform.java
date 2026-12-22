package com.bglandolt.immersivevehicles.client;

import com.bglandolt.immersivevehicles.IVConfig;
import com.bglandolt.immersivevehicles.block.BlockCaptainsWheel;
import com.bglandolt.immersivevehicles.entity.EntityMovingPlatform;
import com.bglandolt.immersivevehicles.structure.BlockStructure;
import com.bglandolt.immersivevehicles.structure.StructureBlockAccess;
import net.minecraft.block.state.IBlockState;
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
 * Not drawn yet: blocks drawn by a tile entity renderer (chests, signs, banners, skulls) and
 * animated special models. Known gap; see HANDOFF.txt.
 */
public class RenderMovingPlatform extends Render<EntityMovingPlatform> {

    private static final class Lists {
        final BlockStructure structure;
        final int base; // base = solid+cutout, base + 1 = translucent, base + 2 + i = wheel i
        /** Captain's wheels: cell x, y, z; each in a list of its own so it can spin. */
        final java.util.List<int[]> wheels;

        Lists(BlockStructure structure, int base, java.util.List<int[]> wheels) {
            this.structure = structure;
            this.base = base;
            this.wheels = wheels;
        }

        int count() { return 2 + wheels.size(); }
    }

    private static final Map<EntityMovingPlatform, Lists> LISTS = new IdentityHashMap<>();

    public RenderMovingPlatform(RenderManager manager) {
        super(manager);
        this.shadowSize = 0.0F;
    }

    @Override
    public void doRender(EntityMovingPlatform deck, double x, double y, double z, float entityYaw, float partialTicks) {
        Lists lists = LISTS.get(deck);
        if (lists == null || lists.structure != deck.getStructure()) {
            if (lists != null) GLAllocation.deleteDisplayLists(lists.base, lists.count());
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
        if (!lists.wheels.isEmpty()) drawWheels(deck, lists, yaw);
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

    /** Where the wheel turns about, in its block: the hub (models/block/captains_wheel_rim.json). */
    private static final double HUB_Y = 11.0 / 16.0;

    /**
     * Stage 5: each captain's wheel turns with the structure's heading, {@code wheelSpin} degrees
     * of wheel for each degree the structure turns, so it spins while the helmsman steers and
     * stops when the turn stops. Drawn from its own model, apart from the stand in the lists.
     */
    private void drawWheels(EntityMovingPlatform deck, Lists lists, double yaw) {
        float spin = (float) (yaw * IVConfig.wheelSpin);
        for (int i = 0; i < lists.wheels.size(); i++) {
            int[] w = lists.wheels.get(i);
            EnumFacingAxis axis = EnumFacingAxis.of(lists.structure.getState(w[0], w[1], w[2]));
            GlStateManager.pushMatrix();
            GlStateManager.translate(w[0] + 0.5, w[1] + HUB_Y, w[2] + 0.5);
            if (axis == EnumFacingAxis.Z) GlStateManager.rotate(spin, 0, 0, 1);
            else GlStateManager.rotate(spin, 1, 0, 0);
            GlStateManager.translate(-(w[0] + 0.5), -(w[1] + HUB_Y), -(w[2] + 0.5));
            GlStateManager.callList(lists.base + 2 + i);
            GlStateManager.popMatrix();
        }
    }

    /** Which world axis a wheel turns about: the way it faces. */
    private enum EnumFacingAxis {
        X, Z;

        static EnumFacingAxis of(IBlockState state) {
            return state.getValue(BlockCaptainsWheel.FACING).getAxis() == net.minecraft.util.EnumFacing.Axis.X ? X : Z;
        }
    }

    private static Lists compile(BlockStructure s) {
        java.util.List<int[]> wheels = new java.util.ArrayList<>();
        for (int by = 0; by < s.sizeY(); by++)
            for (int bz = 0; bz < s.sizeZ(); bz++)
                for (int bx = 0; bx < s.sizeX(); bx++)
                    if (s.getState(bx, by, bz).getBlock() instanceof BlockCaptainsWheel) wheels.add(new int[]{bx, by, bz});
        int base = GLAllocation.generateDisplayLists(2 + wheels.size());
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
                                if (state.getBlock() instanceof BlockCaptainsWheel) {
                                    // the stand only: the wheel is drawn apart, so it can spin
                                    state = state.withProperty(BlockCaptainsWheel.PART, BlockCaptainsWheel.Part.STAND);
                                }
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
            // Each wheel, drawn where it stands with the structure's light, in a list of its own.
            for (int i = 0; i < wheels.size(); i++) {
                int[] w = wheels.get(i);
                IBlockState state = s.getState(w[0], w[1], w[2])
                        .withProperty(BlockCaptainsWheel.PART, BlockCaptainsWheel.Part.WHEEL);
                GlStateManager.glNewList(base + 2 + i, GL11.GL_COMPILE);
                buffer.begin(GL11.GL_QUADS, DefaultVertexFormats.BLOCK);
                ForgeHooksClient.setRenderLayer(BlockRenderLayer.SOLID);
                try {
                    dispatcher.renderBlock(state, new BlockPos(w[0], w[1], w[2]), access, buffer);
                } catch (RuntimeException ignored) {
                    // a missing model draws nothing rather than stopping the structure drawing
                }
                tessellator.draw();
                GlStateManager.glEndList();
            }
        } finally {
            ForgeHooksClient.setRenderLayer(null);
        }
        return new Lists(s, base, wheels);
    }

    /** Frees the display lists of decks that are gone. Called from the client tick now and then. */
    static void sweep(boolean all) {
        Iterator<Map.Entry<EntityMovingPlatform, Lists>> it = LISTS.entrySet().iterator();
        while (it.hasNext()) {
            Map.Entry<EntityMovingPlatform, Lists> e = it.next();
            if (all || e.getKey().isDead || e.getKey().world != Minecraft.getMinecraft().world) {
                GLAllocation.deleteDisplayLists(e.getValue().base, e.getValue().count());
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
