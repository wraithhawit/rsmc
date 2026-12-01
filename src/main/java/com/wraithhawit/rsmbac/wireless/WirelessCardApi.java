package com.wraithhawit.rsmbac.wireless;

import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.function.BiConsumer;
import javax.annotation.Nullable;

import com.refinedmods.refinedstorage.common.api.configurationcard.ConfigurationCardTarget;
import com.wraithhawit.rsmbac.RSMBAC;
import com.wraithhawit.rsmbac.content.RsmcItems;

import net.minecraft.core.BlockPos;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.entity.BlockEntity;

/**
 * For other mods: which machine a carded autocrafter feeds. rstweaks reports it as the autocrafter's
 * connected machine (so Refined Storage names the autocrafter after it), and rsapg's pattern placement
 * reads that same method, so a carded autocrafter is matched to its machine like one facing it.
 *
 * <p>Stable on purpose: callers reach it by reflection ({@code machine(BlockEntity)}), so rsmbac stays
 * an optional dependency for them.
 */
public final class WirelessCardApi {
    private static final List<BiConsumer<ServerLevel, BlockPos>> DELIVERY_LISTENERS = new CopyOnWriteArrayList<>();
    private static volatile boolean listenerFailureLogged;

    private WirelessCardApi() {
    }

    /**
     * For other mods: {@code listener} hears of every linked block a carded autocrafter's push sends
     * items to. It is called on the server thread, inside Refined Storage's push (the pattern provider's
     * {@code accept} at EXECUTE), once per linked block the push's plan gives items to, after they were
     * inserted; a block whose share partly waits in the retry queue is still reported, since the push
     * is what it belongs to. Blocks the plan gives nothing (other round-robin links, a name-only link 1)
     * are not reported. gttweaks uses this to set a pattern's GT circuit on the buses and machines a
     * card feeds, as it does for the block an ordinary autocrafter faces.
     *
     * <p>Takes a {@link BiConsumer} so callers can register by reflection.
     */
    public static void addDeliveryListener(final BiConsumer<ServerLevel, BlockPos> listener) {
        DELIVERY_LISTENERS.add(listener);
    }

    static void delivered(final ServerLevel level, final BlockPos pos) {
        for (final BiConsumer<ServerLevel, BlockPos> listener : DELIVERY_LISTENERS) {
            try {
                listener.accept(level, pos);
            } catch (final RuntimeException e) {
                // A listener's bug must never undo or block a delivery that already happened.
                if (!listenerFailureLogged) {
                    listenerFailureLogged = true;
                    RSMBAC.LOGGER.warn("[rsmbac] a wireless card delivery listener failed", e);
                }
            }
        }
    }

    /**
     * True when {@code autocrafter} holds a Wireless Autocrafting Card (one or more). A carded
     * autocrafter only sends items, so a pattern with a fluid input would wait forever in it; rsapg
     * reads this to keep such patterns out.
     */
    public static boolean hasCard(final BlockEntity autocrafter) {
        if (!(autocrafter instanceof ConfigurationCardTarget target)) {
            return false;
        }
        for (final ItemStack upgrade : target.getUpgrades()) {
            if (upgrade.is(RsmcItems.WIRELESS_CARD.get())) {
                return true;
            }
        }
        return false;
    }

    /**
     * The block entity at the card's link 1 (the machine), when {@code autocrafter} holds exactly one
     * Wireless Autocrafting Card with links in this dimension and link 1 is loaded. Null otherwise,
     * which callers must treat as "no card: keep the stock behaviour".
     */
    @Nullable
    public static BlockEntity machine(final BlockEntity autocrafter) {
        final Level level = autocrafter.getLevel();
        if (level == null || !(autocrafter instanceof ConfigurationCardTarget target)) {
            return null;
        }
        WirelessCardData card = null;
        for (final ItemStack upgrade : target.getUpgrades()) {
            if (upgrade.is(RsmcItems.WIRELESS_CARD.get())) {
                if (card != null) {
                    return null;
                }
                card = upgrade.get(WirelessCardComponents.CARD.get());
            }
        }
        if (card == null || card.machine() == null || card.dimension().isEmpty()
            || card.dimension().get() != level.dimension()) {
            return null;
        }
        final BlockPos pos = card.machine().pos();
        final BlockEntity machine = level.isLoaded(pos) ? level.getBlockEntity(pos) : null;
        // Never another autocrafter: Refined Storage follows an autocrafter's connected machine to find
        // a chain's root, and reporting one would invent a chain.
        if (machine instanceof ConfigurationCardTarget
            && machine instanceof com.refinedmods.refinedstorage.api.network.autocrafting.PatternProviderExternalPatternSink) {
            return null;
        }
        return machine;
    }
}
