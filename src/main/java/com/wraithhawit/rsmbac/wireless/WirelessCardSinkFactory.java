package com.wraithhawit.rsmbac.wireless;

import com.refinedmods.refinedstorage.common.api.autocrafting.PatternProviderExternalPatternSinkFactory;
import com.refinedmods.refinedstorage.common.api.autocrafting.PlatformPatternProviderExternalPatternSink;

import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.server.level.ServerLevel;

/**
 * Registered with Refined Storage's composite sink factory, so every autocrafter's sink gets a
 * {@link WirelessCardSink} alongside RS's own item and fluid sinks. No mixin: this is RS's public,
 * {@code STABLE} extension point for "where do pattern inputs go".
 *
 * <p>{@code pos} is the block the autocrafter faces and {@code direction} the side the push comes in
 * from, so the autocrafter is at {@code pos.relative(direction)} -- the sink re-checks that before it
 * does anything, since not every caller asks with that side.
 */
public final class WirelessCardSinkFactory implements PatternProviderExternalPatternSinkFactory {
    @Override
    public PlatformPatternProviderExternalPatternSink create(final ServerLevel level,
                                                             final BlockPos pos,
                                                             final Direction direction) {
        return new WirelessCardSink(level, pos, direction);
    }
}
