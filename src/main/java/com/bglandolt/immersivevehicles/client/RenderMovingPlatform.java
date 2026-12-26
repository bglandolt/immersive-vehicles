package com.bglandolt.immersivevehicles.client;

import com.bglandolt.immersivevehicles.IVConfig;
import com.bglandolt.immersivevehicles.block.BlockCaptainsWheel;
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
        final int base; // base = solid+cutout, base + 1 = translucent, base + 2 + i = wheel i
        /**
         * Chests and ender chests: {x, y, z, turn in degrees, kind (0 chest, 1 trapped, 2 ender), facing index, pair}. Pair is
         * 0 for a single chest, 1 or 2 for the first half of a double chest whose other half is at +x or +z (drawn whole from
         * here, as vanilla draws it). The other half isn't listed.
         */
        final List<int[]> chests = new ArrayList<>();
        /** Captain's wheels: cell x, y, z; each in a list of its own so it can spin. */
        final java.util.List<int[]> wheels;

        Lists(BlockStructure structure, int base, java.util.List<int[]> wheels) {
            this.structure = structure;
            this.base = base;
            this.wheels = wheels;
        }

        int count() { return 2 + wheels.size(); }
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
        DeckDrawer.drawn(deck);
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
        if (deck.isSwaying()) {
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
            if (c[6] != 0) {
                drawDoubleChest(c);
                continue;
            }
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

    private static final ResourceLocation DOUBLE = new ResourceLocation("textures/entity/chest/normal_double.png");
    private static final ResourceLocation TRAPPED_DOUBLE = new ResourceLocation("textures/entity/chest/trapped_double.png");
    @Nullable private static net.minecraft.client.model.ModelLargeChest largeChest;

    /**
     * A double chest, closed, drawn from its first half with vanilla's own large chest model and the same steps as
     * vanilla's chest renderer (TileEntityChestRenderer), which a stand-in with no world can't take: it never finds its
     * other half, and each half would draw as a single chest.
     */
    private static void drawDoubleChest(int[] c) {
        if (largeChest == null) largeChest = new net.minecraft.client.model.ModelLargeChest();
        Minecraft.getMinecraft().getTextureManager().bindTexture(c[4] == 1 ? TRAPPED_DOUBLE : DOUBLE);
        GlStateManager.pushMatrix();
        GlStateManager.enableRescaleNormal();
        GlStateManager.color(1.0F, 1.0F, 1.0F, 1.0F);
        GlStateManager.translate(c[0], c[1] + 1.0F, c[2] + 1.0F);
        GlStateManager.scale(1.0F, -1.0F, -1.0F);
        GlStateManager.translate(0.5F, 0.5F, 0.5F);
        int facing = c[5];
        int turn = facing == 2 ? 180 : facing == 4 ? 90 : facing == 5 ? -90 : 0;
        if (facing == 2 && c[6] == 1) GlStateManager.translate(1.0F, 0.0F, 0.0F);
        if (facing == 5 && c[6] == 2) GlStateManager.translate(0.0F, 0.0F, -1.0F);
        GlStateManager.rotate(turn, 0.0F, 1.0F, 0.0F);
        GlStateManager.translate(-0.5F, -0.5F, -0.5F);
        largeChest.chestLid.rotateAngleX = 0.0F;
        largeChest.renderAll();
        GlStateManager.disableRescaleNormal();
        GlStateManager.popMatrix();
    }

    /**
     * Degrees to turn the stand-in (which faces south) so it faces this way, in the ship's own frame: GL turns +z (south)
     * towards +x (east) for +90. Vanilla's chest renderer uses the opposite signs for west and east, but it turns inside
     * its flipped frame (scale 1, -1, -1), where a turn about y runs the other way.
     */
    private static int chestTurn(EnumFacing f) {
        switch (f) {
            case NORTH: return 180;
            case WEST: return -90;
            case EAST: return 90;
            default: return 0;
        }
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
        Lists lists = new Lists(s, base, wheels);
        for (int by = 0; by < s.sizeY(); by++)
            for (int bz = 0; bz < s.sizeZ(); bz++)
                for (int bx = 0; bx < s.sizeX(); bx++) {
                    IBlockState state = s.getState(bx, by, bz);
                    try {
                        if (state.getBlock() instanceof BlockChest) {
                            // Vanilla's pairing: a chest joins a chest of the same kind beside it; the half with no
                            // partner at -x or -z draws the pair, the other draws nothing.
                            net.minecraft.block.Block b = state.getBlock();
                            if (sameAt(s, bx - 1, by, bz, b) || sameAt(s, bx, by, bz - 1, b)) continue;
                            int pair = sameAt(s, bx + 1, by, bz, b) ? 1 : sameAt(s, bx, by, bz + 1, b) ? 2 : 0;
                            EnumFacing f = state.getValue(BlockChest.FACING);
                            lists.chests.add(new int[]{bx, by, bz, chestTurn(f), b == Blocks.TRAPPED_CHEST ? 1 : 0, f.getIndex(), pair});
                        } else if (state.getBlock() instanceof BlockEnderChest) {
                            EnumFacing f = state.getValue(BlockEnderChest.FACING);
                            lists.chests.add(new int[]{bx, by, bz, chestTurn(f), 2, f.getIndex(), 0});
                        }
                    } catch (IllegalArgumentException ignored) {
                        // a modded chest without vanilla's facing: left undrawn, as before
                    }
                }
        return lists;
    }

    private static boolean sameAt(BlockStructure s, int x, int y, int z, net.minecraft.block.Block b) {
        if (x < 0 || y < 0 || z < 0 || x >= s.sizeX() || y >= s.sizeY() || z >= s.sizeZ()) return false;
        return s.getState(x, y, z).getBlock() == b;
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
