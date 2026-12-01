package com.wraithhawit.rsmbac.wireless;

import java.util.List;

import com.refinedmods.refinedstorage.common.api.RefinedStorageApi;
import com.refinedmods.refinedstorage.common.api.upgrade.AbstractUpgradeItem;

import net.minecraft.ChatFormatting;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.network.chat.Component;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.InteractionResult;
import net.minecraft.world.InteractionResultHolder;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.TooltipFlag;
import net.minecraft.world.item.context.UseOnContext;
import net.minecraft.world.level.Level;
import net.neoforged.neoforge.capabilities.Capabilities;

/**
 * Wireless Autocrafting Card: an autocrafter upgrade that sends each processing step's item inputs
 * to up to 16 linked blocks instead of the block the autocrafter faces.
 *
 * <ul>
 *   <li>Sneak + use on a block: link that block (the clicked face is where items go in), or unlink it
 *       if it is already linked.
 *   <li>Sneak + use in the air: cycle the split mode.
 *   <li>Use in the air: list the links in chat.
 * </ul>
 */
public final class WirelessCardItem extends AbstractUpgradeItem {
    /** RS's speed upgrade costs 4 FE/t; a card reaching 16 blocks wirelessly costs a bit more. */
    private static final long ENERGY_USAGE = 8;

    public WirelessCardItem(final Properties properties) {
        super(properties.stacksTo(1), RefinedStorageApi.INSTANCE.getUpgradeRegistry(),
            Component.translatable("item.rsmbac.wireless_card.help"));
    }

    @Override
    public long getEnergyUsage() {
        return ENERGY_USAGE;
    }

    private static WirelessCardData data(final ItemStack stack) {
        return stack.getOrDefault(WirelessCardComponents.CARD.get(), WirelessCardData.EMPTY);
    }

    @Override
    public InteractionResult useOn(final UseOnContext context) {
        final Player player = context.getPlayer();
        if (player == null || !player.isSecondaryUseActive()) {
            return InteractionResult.PASS;
        }
        final Level level = context.getLevel();
        if (level.isClientSide()) {
            return InteractionResult.SUCCESS;
        }
        final ItemStack stack = context.getItemInHand();
        final WirelessCardData card = data(stack);
        final BlockPos pos = context.getClickedPos().immutable();
        final Direction side = context.getClickedFace();
        if (card.dimension().isPresent() && card.dimension().get() != level.dimension()) {
            // Checked first: the same coordinates in another dimension are a different block, and
            // must neither unlink nor be linked.
            player.displayClientMessage(Component.translatable("item.rsmbac.wireless_card.other_dimension")
                .withStyle(ChatFormatting.RED), true);
            return InteractionResult.FAIL;
        }
        final int existing = card.indexOf(pos);
        if (existing >= 0) {
            final WirelessCardData updated = card.withoutLink(existing);
            stack.set(WirelessCardComponents.CARD.get(), updated);
            player.displayClientMessage(Component.translatable("item.rsmbac.wireless_card.unlinked",
                existing + 1, pos.toShortString(), updated.links().size(), WirelessCardData.MAX_LINKS), true);
            return InteractionResult.CONSUME;
        }
        if (card.links().size() >= WirelessCardData.MAX_LINKS) {
            player.displayClientMessage(Component.translatable("item.rsmbac.wireless_card.full",
                WirelessCardData.MAX_LINKS).withStyle(ChatFormatting.RED), true);
            return InteractionResult.FAIL;
        }
        // A block with no item inventory on any side (a multiblock controller) can only be link 1, the
        // machine the autocrafter is named after; it never gets items. One with an inventory on some
        // other side was clicked on the wrong face: say so rather than make it name-only.
        boolean nameOnly = false;
        if (level.getCapability(Capabilities.ItemHandler.BLOCK, pos, side) == null) {
            if (hasAnyInventory(level, pos)) {
                player.displayClientMessage(Component.translatable("item.rsmbac.wireless_card.wrong_side",
                    pos.toShortString(), sideName(side)).withStyle(ChatFormatting.RED), true);
                return InteractionResult.FAIL;
            }
            if (!card.links().isEmpty()) {
                player.displayClientMessage(Component.translatable("item.rsmbac.wireless_card.no_inventory",
                    pos.toShortString()).withStyle(ChatFormatting.RED), true);
                return InteractionResult.FAIL;
            }
            nameOnly = true;
        }
        final WirelessCardData updated = card.withLink(level.dimension(), new WirelessCardData.Link(pos, side, nameOnly));
        stack.set(WirelessCardComponents.CARD.get(), updated);
        player.displayClientMessage(nameOnly
            ? Component.translatable("item.rsmbac.wireless_card.linked_machine", pos.toShortString())
                .withStyle(ChatFormatting.LIGHT_PURPLE)
            : Component.translatable("item.rsmbac.wireless_card.linked",
                updated.links().size(), pos.toShortString(), sideName(side), WirelessCardData.MAX_LINKS), true);
        return InteractionResult.CONSUME;
    }

    @Override
    public InteractionResultHolder<ItemStack> use(final Level level, final Player player, final InteractionHand hand) {
        final ItemStack stack = player.getItemInHand(hand);
        if (level.isClientSide()) {
            return InteractionResultHolder.success(stack);
        }
        final WirelessCardData card = data(stack);
        if (player.isSecondaryUseActive()) {
            final WirelessCardData updated = card.withMode(card.mode().next());
            stack.set(WirelessCardComponents.CARD.get(), updated);
            player.displayClientMessage(Component.translatable("item.rsmbac.wireless_card.mode",
                modeName(updated.mode()).withStyle(ChatFormatting.AQUA)), true);
            return InteractionResultHolder.consume(stack);
        }
        if (card.links().isEmpty()) {
            player.displayClientMessage(Component.translatable("item.rsmbac.wireless_card.no_links"), false);
        } else {
            player.displayClientMessage(Component.translatable("item.rsmbac.wireless_card.list_header",
                card.links().size(), modeName(card.mode())), false);
            for (int i = 0; i < card.links().size(); i++) {
                player.displayClientMessage(Component.literal("  ").append(describe(card.links().get(i), i))
                    .withStyle(ChatFormatting.GRAY), false);
            }
        }
        return InteractionResultHolder.consume(stack);
    }

    @Override
    public void appendHoverText(final ItemStack stack, final TooltipContext context,
                                final List<Component> tooltip, final TooltipFlag flag) {
        final WirelessCardData card = data(stack);
        tooltip.add(Component.translatable("item.rsmbac.wireless_card.tooltip.mode",
            modeName(card.mode()).withStyle(ChatFormatting.AQUA)).withStyle(ChatFormatting.GRAY));
        tooltip.add(Component.translatable("item.rsmbac.wireless_card.tooltip.links",
            card.links().size(), WirelessCardData.MAX_LINKS)
            .withStyle(ChatFormatting.GRAY));
        for (int i = 0; i < card.links().size(); i++) {
            tooltip.add(Component.literal(" ").append(describe(card.links().get(i), i))
                .withStyle(ChatFormatting.DARK_GRAY));
        }
        tooltip.add(Component.translatable("item.rsmbac.wireless_card.tooltip.usage")
            .withStyle(ChatFormatting.DARK_GRAY));
    }

    /** "1. x, y, z (top side)", link 1 marked as the machine, a name-only one as such. */
    private static net.minecraft.network.chat.MutableComponent describe(final WirelessCardData.Link link, final int i) {
        final net.minecraft.network.chat.MutableComponent line = Component.literal((i + 1) + ". "
            + link.pos().toShortString() + " ");
        if (link.nameOnly()) {
            return line.append(Component.translatable("item.rsmbac.wireless_card.name_only"));
        }
        line.append("(").append(sideName(link.side())).append(")");
        return i == 0 ? line.append(" ").append(Component.translatable("item.rsmbac.wireless_card.machine")) : line;
    }

    private static boolean hasAnyInventory(final Level level, final BlockPos pos) {
        if (level.getCapability(Capabilities.ItemHandler.BLOCK, pos, null) != null) {
            return true;
        }
        for (final Direction direction : Direction.values()) {
            if (level.getCapability(Capabilities.ItemHandler.BLOCK, pos, direction) != null) {
                return true;
            }
        }
        return false;
    }

    static net.minecraft.network.chat.MutableComponent modeName(final DistributionMode mode) {
        return Component.translatable("item.rsmbac.wireless_card.mode." + mode.id());
    }

    private static Component sideName(final Direction side) {
        return Component.translatable("item.rsmbac.wireless_card.side." + side.getName());
    }
}
