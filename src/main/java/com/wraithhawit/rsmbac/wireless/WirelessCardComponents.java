package com.wraithhawit.rsmbac.wireless;

import java.util.function.Supplier;

import com.wraithhawit.rsmbac.RSMBAC;

import net.minecraft.core.component.DataComponentType;
import net.minecraft.core.registries.Registries;
import net.neoforged.neoforge.registries.DeferredRegister;

/** The card's one data component: links, dimension and mode, saved with the item and synced. */
public final class WirelessCardComponents {
    public static final DeferredRegister<DataComponentType<?>> COMPONENTS =
        DeferredRegister.create(Registries.DATA_COMPONENT_TYPE, RSMBAC.MODID);

    public static final Supplier<DataComponentType<WirelessCardData>> CARD = COMPONENTS.register(
        "wireless_card",
        () -> DataComponentType.<WirelessCardData>builder()
            .persistent(WirelessCardData.CODEC)
            .networkSynchronized(WirelessCardData.STREAM_CODEC)
            .build());

    private WirelessCardComponents() {
    }
}
