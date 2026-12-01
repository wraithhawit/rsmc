package com.wraithhawit.rsmbac.wireless;

import java.util.ArrayList;
import java.util.List;
import java.util.Optional;

import com.mojang.serialization.Codec;
import com.mojang.serialization.codecs.RecordCodecBuilder;

import io.netty.buffer.ByteBuf;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.core.registries.Registries;
import net.minecraft.network.codec.ByteBufCodecs;
import net.minecraft.network.codec.StreamCodec;
import net.minecraft.resources.ResourceKey;
import net.minecraft.world.level.Level;

/**
 * What a Wireless Autocrafting Card remembers: the dimension its links are in, up to
 * {@link #MAX_LINKS} linked block faces in the order they were linked, and the split mode.
 *
 * <p>Link 1 is the machine: the autocrafter is named after it, and pattern placement (rsapg) treats
 * it as the machine the autocrafter feeds. A block without an item inventory can only be linked as
 * link 1, and is then {@linkplain Link#nameOnly() name-only}: a multiblock controller that names
 * the machine while its input buses, linked after it, get the items.
 *
 * <p>Immutable, as data components must be: every change returns a new instance.
 */
public record WirelessCardData(Optional<ResourceKey<Level>> dimension, List<Link> links, DistributionMode mode) {
    public static final int MAX_LINKS = 16;

    public static final WirelessCardData EMPTY =
        new WirelessCardData(Optional.empty(), List.of(), DistributionMode.FILL_IN_ORDER);

    /**
     * One linked block and the face that was clicked, which is the side items are inserted into.
     * {@code nameOnly}: the block had no item inventory when it was linked (a multiblock controller);
     * it names the machine and is never sent anything. Fixed at link time on purpose, so a linked
     * block that later breaks or loses its inventory still makes crafts wait instead of being skipped.
     */
    public record Link(BlockPos pos, Direction side, boolean nameOnly) {
        public static final Codec<Link> CODEC = RecordCodecBuilder.create(i -> i.group(
            BlockPos.CODEC.fieldOf("pos").forGetter(Link::pos),
            Direction.CODEC.fieldOf("side").forGetter(Link::side),
            Codec.BOOL.optionalFieldOf("name_only", false).forGetter(Link::nameOnly)
        ).apply(i, Link::new));

        public static final StreamCodec<ByteBuf, Link> STREAM_CODEC = StreamCodec.composite(
            BlockPos.STREAM_CODEC, Link::pos,
            Direction.STREAM_CODEC, Link::side,
            ByteBufCodecs.BOOL, Link::nameOnly,
            Link::new);

        public Link(final BlockPos pos, final Direction side) {
            this(pos, side, false);
        }
    }

    private static final Codec<DistributionMode> MODE_CODEC =
        Codec.STRING.xmap(DistributionMode::byId, DistributionMode::id);

    private static final StreamCodec<ByteBuf, DistributionMode> MODE_STREAM_CODEC =
        ByteBufCodecs.VAR_INT.map(i -> DistributionMode.values()[Math.floorMod(i, DistributionMode.values().length)],
            DistributionMode::ordinal);

    public static final Codec<WirelessCardData> CODEC = RecordCodecBuilder.create(i -> i.group(
        Level.RESOURCE_KEY_CODEC.optionalFieldOf("dimension").forGetter(WirelessCardData::dimension),
        Link.CODEC.sizeLimitedListOf(MAX_LINKS).optionalFieldOf("links", List.of()).forGetter(WirelessCardData::links),
        MODE_CODEC.optionalFieldOf("mode", DistributionMode.FILL_IN_ORDER).forGetter(WirelessCardData::mode)
    ).apply(i, WirelessCardData::new));

    public static final StreamCodec<ByteBuf, WirelessCardData> STREAM_CODEC = StreamCodec.composite(
        ByteBufCodecs.optional(ResourceKey.streamCodec(Registries.DIMENSION)), WirelessCardData::dimension,
        Link.STREAM_CODEC.apply(ByteBufCodecs.list(MAX_LINKS)), WirelessCardData::links,
        MODE_STREAM_CODEC, WirelessCardData::mode,
        WirelessCardData::new);

    public WirelessCardData {
        // One link per block position, first one wins, whatever the decoder or caller handed in: two
        // links to one block would let modes that promise distinct blocks hit the same one twice.
        // Only link 1 may be name-only: anywhere else it would be a block the card silently skips.
        final List<Link> unique = new ArrayList<>(links.size());
        final java.util.Set<BlockPos> seen = new java.util.HashSet<>();
        for (final Link link : links) {
            if (unique.size() < MAX_LINKS && seen.add(link.pos())) {
                unique.add(link.nameOnly() && !unique.isEmpty() ? new Link(link.pos(), link.side()) : link);
            }
        }
        links = List.copyOf(unique);
    }

    /** The links items are sent to, in order: every link but a name-only link 1. */
    public List<Link> deliveryLinks() {
        return !links.isEmpty() && links.get(0).nameOnly() ? links.subList(1, links.size()) : links;
    }

    /** Link 1, the machine the autocrafter is named after; null with no links. */
    @javax.annotation.Nullable
    public Link machine() {
        return links.isEmpty() ? null : links.get(0);
    }

    /** Index of the link at this position (any side), or -1. */
    public int indexOf(final BlockPos pos) {
        for (int i = 0; i < links.size(); i++) {
            if (links.get(i).pos().equals(pos)) {
                return i;
            }
        }
        return -1;
    }

    public WirelessCardData withMode(final DistributionMode newMode) {
        return new WirelessCardData(dimension, links, newMode);
    }

    /** Appends a link; the first link also fixes the card's dimension. */
    public WirelessCardData withLink(final ResourceKey<Level> dim, final Link link) {
        final List<Link> copy = new ArrayList<>(links);
        copy.add(link);
        return new WirelessCardData(Optional.of(dim), copy, mode);
    }

    /** Removes the link at {@code index}; removing the last one frees the dimension again. */
    public WirelessCardData withoutLink(final int index) {
        final List<Link> copy = new ArrayList<>(links);
        copy.remove(index);
        return new WirelessCardData(copy.isEmpty() ? Optional.empty() : dimension, copy, mode);
    }

    public WirelessCardData cleared() {
        return new WirelessCardData(Optional.empty(), List.of(), mode);
    }
}
