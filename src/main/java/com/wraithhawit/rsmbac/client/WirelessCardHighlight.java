package com.wraithhawit.rsmbac.client;

import java.util.List;

import com.mojang.blaze3d.systems.RenderSystem;
import com.mojang.blaze3d.vertex.BufferBuilder;
import com.mojang.blaze3d.vertex.BufferUploader;
import com.mojang.blaze3d.vertex.DefaultVertexFormat;
import com.mojang.blaze3d.vertex.PoseStack;
import com.mojang.blaze3d.vertex.Tesselator;
import com.mojang.blaze3d.vertex.VertexFormat;
import com.wraithhawit.rsmbac.content.RsmcItems;
import com.wraithhawit.rsmbac.wireless.WirelessCardComponents;
import com.wraithhawit.rsmbac.wireless.WirelessCardData;

import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.Font;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.client.renderer.LevelRenderer;
import net.minecraft.client.renderer.LightTexture;
import net.minecraft.client.renderer.MultiBufferSource;
import net.minecraft.client.renderer.RenderType;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.Vec3;
import net.neoforged.neoforge.client.event.RenderLevelStageEvent;

/**
 * While the player holds a Wireless Autocrafting Card, outlines every block it links: link 1 (the
 * fusion core / infusion altar slot) in gold, the rest in cyan, a small box on the face items go
 * into, and the link's number floating above the block. Seen through walls, like
 * {@link StructureHighlight}, because injectors and pedestals are often behind something.
 *
 * <p>Reads the card's data component, which is synced to the client with the item, so it needs no
 * packets and always shows what the card actually holds.
 */
public final class WirelessCardHighlight {
    private static final double INFLATE = 0.004;
    /** Half the thickness of the face marker, and how far in from the block edge it starts. */
    private static final double FACE_DEPTH = 0.03;
    private static final double FACE_INSET = 0.25;

    private WirelessCardHighlight() {
    }

    private static WirelessCardData heldCard(final LocalPlayer player) {
        for (final InteractionHand hand : InteractionHand.values()) {
            final ItemStack stack = player.getItemInHand(hand);
            if (stack.is(RsmcItems.WIRELESS_CARD.get())) {
                return stack.get(WirelessCardComponents.CARD.get());
            }
        }
        return null;
    }

    public static void render(final RenderLevelStageEvent event) {
        if (event.getStage() != RenderLevelStageEvent.Stage.AFTER_TRANSLUCENT_BLOCKS) {
            return;
        }
        final Minecraft minecraft = Minecraft.getInstance();
        if (minecraft.level == null || minecraft.player == null) {
            return;
        }
        final WirelessCardData card = heldCard(minecraft.player);
        if (card == null || card.links().isEmpty()
            || card.dimension().map(d -> d != minecraft.level.dimension()).orElse(true)) {
            return;
        }
        final List<WirelessCardData.Link> links = card.links();
        final Vec3 camera = event.getCamera().getPosition();
        final PoseStack poseStack = event.getPoseStack();

        poseStack.pushPose();
        poseStack.translate(-camera.x, -camera.y, -camera.z);

        final RenderType lines = RenderType.lines();
        lines.setupRenderState();
        RenderSystem.disableDepthTest();
        final BufferBuilder builder = Tesselator.getInstance()
            .begin(VertexFormat.Mode.LINES, DefaultVertexFormat.POSITION_COLOR_NORMAL);
        for (int i = 0; i < links.size(); i++) {
            final WirelessCardData.Link link = links.get(i);
            // Gold: link 1, the machine. Magenta: a name-only machine (no face box: it gets nothing).
            final float r = link.nameOnly() ? 0.9F : i == 0 ? 1.0F : 0.2F;
            final float g = link.nameOnly() ? 0.3F : i == 0 ? 0.8F : 0.85F;
            final float b = link.nameOnly() ? 1.0F : i == 0 ? 0.1F : 1.0F;
            LevelRenderer.renderLineBox(poseStack, builder, new AABB(link.pos()).inflate(INFLATE), r, g, b, 1.0F);
            if (!link.nameOnly()) {
                LevelRenderer.renderLineBox(poseStack, builder, faceBox(link.pos(), link.side()), r, g, b, 1.0F);
            }
        }
        BufferUploader.drawWithShader(builder.buildOrThrow());
        RenderSystem.enableDepthTest();
        lines.clearRenderState();

        final Font font = minecraft.font;
        final MultiBufferSource.BufferSource buffers = minecraft.renderBuffers().bufferSource();
        for (int i = 0; i < links.size(); i++) {
            final WirelessCardData.Link link = links.get(i);
            final BlockPos pos = link.pos();
            poseStack.pushPose();
            poseStack.translate(pos.getX() + 0.5, pos.getY() + 1.35, pos.getZ() + 0.5);
            poseStack.mulPose(event.getCamera().rotation());
            poseStack.scale(0.03F, -0.03F, 0.03F);
            final String label = link.nameOnly() ? "machine" : Integer.toString(i + 1);
            final float x = -font.width(label) / 2.0F;
            final int colour = link.nameOnly() ? 0xFFE64DFF : i == 0 ? 0xFFFFCC33 : 0xFF66DDFF;
            font.drawInBatch(label, x, 0, colour, false, poseStack.last().pose(),
                buffers, Font.DisplayMode.SEE_THROUGH, 0x60000000, LightTexture.FULL_BRIGHT);
            poseStack.popPose();
        }
        buffers.endBatch();
        poseStack.popPose();
    }

    /** A thin box on the linked face, inset from the edges: "items go in here". */
    private static AABB faceBox(final BlockPos pos, final Direction side) {
        final double x = pos.getX();
        final double y = pos.getY();
        final double z = pos.getZ();
        final double lo = FACE_INSET;
        final double hi = 1 - FACE_INSET;
        return switch (side) {
            case UP -> new AABB(x + lo, y + 1 - FACE_DEPTH, z + lo, x + hi, y + 1 + FACE_DEPTH, z + hi);
            case DOWN -> new AABB(x + lo, y - FACE_DEPTH, z + lo, x + hi, y + FACE_DEPTH, z + hi);
            case NORTH -> new AABB(x + lo, y + lo, z - FACE_DEPTH, x + hi, y + hi, z + FACE_DEPTH);
            case SOUTH -> new AABB(x + lo, y + lo, z + 1 - FACE_DEPTH, x + hi, y + hi, z + 1 + FACE_DEPTH);
            case WEST -> new AABB(x - FACE_DEPTH, y + lo, z + lo, x + FACE_DEPTH, y + hi, z + hi);
            case EAST -> new AABB(x + 1 - FACE_DEPTH, y + lo, z + lo, x + 1 + FACE_DEPTH, y + hi, z + hi);
        };
    }
}
