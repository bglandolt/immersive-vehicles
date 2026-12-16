package com.bglandolt.immersivevehicles.client;

import com.bglandolt.immersivevehicles.entity.EntityMovingPlatform;
import net.minecraft.block.state.IBlockState;
import net.minecraft.client.Minecraft;
import net.minecraft.client.renderer.BlockRendererDispatcher;
import net.minecraft.client.renderer.BufferBuilder;
import net.minecraft.client.renderer.GlStateManager;
import net.minecraft.client.renderer.Tessellator;
import net.minecraft.client.renderer.entity.Render;
import net.minecraft.client.renderer.entity.RenderManager;
import net.minecraft.client.renderer.texture.TextureMap;
import net.minecraft.client.renderer.vertex.DefaultVertexFormats;
import net.minecraft.util.EnumBlockRenderType;
import net.minecraft.util.ResourceLocation;
import net.minecraft.util.math.BlockPos;
import net.minecraft.util.math.MathHelper;
import org.lwjgl.opengl.GL11;

import javax.annotation.Nullable;

/**
 * Draws the deck's blocks every frame, the same way vanilla draws a falling block. Fine for 25
 * blocks. Large structures will want a cached display list or VBO (MovingWorld's
 * MobileChunkRenderer is the reference to port for that; see AUDIT.md).
 */
public class RenderMovingPlatform extends Render<EntityMovingPlatform> {

    public RenderMovingPlatform(RenderManager manager) {
        super(manager);
        this.shadowSize = 0.0F;
    }

    @Override
    public void doRender(EntityMovingPlatform deck, double x, double y, double z, float entityYaw, float partialTicks) {
        IBlockState state = deck.getDeckState();
        if (state.getRenderType() != EnumBlockRenderType.MODEL) return;

        // x, y, z = render-space position of the deck origin (already interpolated by the caller).
        // Blocks are built at real world block positions, for lighting, then shifted so the base
        // block lands on the interpolated origin.
        // A model drawn at world block position "at" covers at..at+1, so shifting by (x - base) puts
        // local block (bx, 0, bz) at x + bx, which is where the deck's real block is.
        BlockPos base = new BlockPos(MathHelper.floor(deck.posX), MathHelper.floor(deck.posY), MathHelper.floor(deck.posZ));

        bindEntityTexture(deck);
        GlStateManager.pushMatrix();
        GlStateManager.disableLighting();
        GlStateManager.translate(x - base.getX(), y - base.getY(), z - base.getZ());

        Tessellator tessellator = Tessellator.getInstance();
        BufferBuilder buffer = tessellator.getBuffer();
        buffer.begin(GL11.GL_QUADS, DefaultVertexFormats.BLOCK);
        BlockRendererDispatcher dispatcher = Minecraft.getMinecraft().getBlockRendererDispatcher();
        for (int bx = 0; bx < deck.getSizeX(); bx++) {
            for (int bz = 0; bz < deck.getSizeZ(); bz++) {
                BlockPos at = base.add(bx, 0, bz);
                dispatcher.getBlockModelRenderer().renderModel(deck.world, dispatcher.getModelForState(state),
                        state, at, buffer, false, MathHelper.getPositionRandom(at));
            }
        }
        tessellator.draw();

        GlStateManager.enableLighting();
        GlStateManager.popMatrix();
        super.doRender(deck, x, y, z, entityYaw, partialTicks);
    }

    @Nullable
    @Override
    protected ResourceLocation getEntityTexture(EntityMovingPlatform entity) {
        return TextureMap.LOCATION_BLOCKS_TEXTURE;
    }
}
