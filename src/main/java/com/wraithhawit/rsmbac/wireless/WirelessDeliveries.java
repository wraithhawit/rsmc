package com.wraithhawit.rsmbac.wireless;

import java.util.ArrayList;
import java.util.Iterator;
import java.util.List;

import com.refinedmods.refinedstorage.common.support.resource.ItemResource;
import com.wraithhawit.rsmbac.RSMBAC;

import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.core.HolderLookup;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.ListTag;
import net.minecraft.nbt.NbtUtils;
import net.minecraft.nbt.Tag;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.entity.item.ItemEntity;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.saveddata.SavedData;
import net.neoforged.neoforge.capabilities.Capabilities;
import net.neoforged.neoforge.event.tick.LevelTickEvent;
import net.neoforged.neoforge.items.IItemHandler;
import net.neoforged.neoforge.items.ItemHandlerHelper;

/**
 * Items a Wireless Autocrafting Card owes a linked block: what an execute could not insert after its
 * simulate said it would fit. Refined Storage has already taken those items out of the task, so
 * dropping them on the floor of the sink would destroy them; they wait here instead, saved with the
 * world, and are retried every second against the same block and side.
 *
 * <p>The route is pinned at the moment of the push: taking the card out, relinking it or breaking the
 * autocrafter does not change where owed items go. If the linked block has had no inventory for
 * {@link #GIVE_UP_TICKS}, the items are dropped at the linked block so they stay recoverable.
 *
 * <p>Expected to be empty almost always: it fills only when a block's real insert disagrees with its
 * simulated one inside a single tick.
 */
public final class WirelessDeliveries extends SavedData {
    private static final String NAME = RSMBAC.MODID + "_wireless_deliveries";
    private static final int RETRY_TICKS = 20;
    private static final long GIVE_UP_TICKS = 20L * 60;

    private final List<Pending> pending = new ArrayList<>();

    private static final class Pending {
        final BlockPos crafter;
        final WirelessCardData.Link link;
        ItemStack stack;
        /** Last game time the linked block had an inventory (or when queued). */
        long lastSeen;

        Pending(final BlockPos crafter, final WirelessCardData.Link link, final ItemStack stack, final long lastSeen) {
            this.crafter = crafter;
            this.link = link;
            this.stack = stack;
            this.lastSeen = lastSeen;
        }
    }

    public static WirelessDeliveries get(final ServerLevel level) {
        return level.getDataStorage().computeIfAbsent(
            new SavedData.Factory<>(WirelessDeliveries::new, WirelessDeliveries::load, null), NAME);
    }

    public void add(final BlockPos crafter, final WirelessCardData.Link link, final ItemStack stack, final long gameTime) {
        RSMBAC.LOGGER.warn("[rsmbac] wireless card at {}: {} did not take {} after its simulation said it would;"
            + " holding it for retry", crafter.toShortString(), link.pos().toShortString(), stack);
        pending.add(new Pending(crafter.immutable(), link, stack.copy(), gameTime));
        setDirty();
    }

    public boolean hasPending(final BlockPos crafter) {
        for (final Pending p : pending) {
            if (p.crafter.equals(crafter)) {
                return true;
            }
        }
        return false;
    }

    /** Called from {@link LevelTickEvent.Post}; does nothing unless something is owed. */
    public static void onLevelTick(final LevelTickEvent.Post event) {
        if (!(event.getLevel() instanceof ServerLevel level) || level.getGameTime() % RETRY_TICKS != 0) {
            return;
        }
        final WirelessDeliveries data = level.getDataStorage().get(
            new SavedData.Factory<>(WirelessDeliveries::new, WirelessDeliveries::load, null), NAME);
        if (data != null && !data.pending.isEmpty()) {
            data.retry(level);
        }
    }

    /** For gametests: the owed entries' total item count. */
    public int pendingCount() {
        int n = 0;
        for (final Pending p : pending) {
            n += p.stack.getCount();
        }
        return n;
    }

    /** For gametests: the owed item count for one crafter (tests share a level, so the total is not theirs). */
    public int pendingCount(final BlockPos crafter) {
        int n = 0;
        for (final Pending p : pending) {
            if (p.crafter.equals(crafter)) {
                n += p.stack.getCount();
            }
        }
        return n;
    }

    /** For gametests: a fresh instance read back from what {@link #save} wrote. */
    public static WirelessDeliveries reload(final CompoundTag tag, final HolderLookup.Provider registries) {
        return load(tag, registries);
    }

    /** One retry pass now, regardless of the tick (gametests). */
    public void retryNow(final ServerLevel level) {
        retry(level);
    }

    private void retry(final ServerLevel level) {
        final long now = level.getGameTime();
        final Iterator<Pending> it = pending.iterator();
        while (it.hasNext()) {
            final Pending p = it.next();
            if (p.lastSeen < 0) {
                p.lastSeen = now;
            }
            if (!level.isLoaded(p.link.pos())) {
                p.lastSeen = now;
                continue;
            }
            final IItemHandler handler =
                level.getCapability(Capabilities.ItemHandler.BLOCK, p.link.pos(), p.link.side());
            if (handler == null) {
                if (now - p.lastSeen >= GIVE_UP_TICKS) {
                    RSMBAC.LOGGER.warn("[rsmbac] wireless card at {}: {} has had no inventory for a minute;"
                        + " dropping {} there", p.crafter.toShortString(), p.link.pos().toShortString(), p.stack);
                    final ItemStack notDropped = drop(level, p.link.pos(), p.stack);
                    setDirty();
                    if (notDropped.isEmpty()) {
                        it.remove();
                    } else {
                        // The spawn was cancelled; keep owing it and try again next minute.
                        p.stack = notDropped;
                        p.lastSeen = now;
                    }
                }
                continue;
            }
            p.lastSeen = now;
            final ItemStack leftover = ItemHandlerHelper.insertItem(handler, p.stack, false);
            if (leftover.getCount() != p.stack.getCount()) {
                setDirty();
            }
            if (leftover.isEmpty()) {
                it.remove();
            } else {
                p.stack = leftover;
            }
        }
    }

    /** Splits {@code amount} of a resource into stacks no larger than its max stack size. */
    static List<ItemStack> split(final ItemResource resource, final long amount) {
        final List<ItemStack> stacks = new ArrayList<>();
        final int max = Math.max(1, resource.toItemStack(1).getMaxStackSize());
        long left = amount;
        while (left > 0) {
            final int count = (int) Math.min(left, max);
            stacks.add(resource.toItemStack(count));
            left -= count;
        }
        return stacks;
    }

    /**
     * Drops {@code stack} as one item entity above {@code pos}. Returns what could NOT be dropped:
     * empty on success, the whole stack when the spawn was refused (NeoForge lets an entity-join
     * listener cancel it), so the caller keeps owing it instead of losing it.
     */
    static ItemStack drop(final ServerLevel level, final BlockPos pos, final ItemStack stack) {
        if (stack.isEmpty()) {
            return ItemStack.EMPTY;
        }
        final ItemEntity entity = new ItemEntity(level, pos.getX() + 0.5, pos.getY() + 1.0, pos.getZ() + 0.5,
            stack.copy());
        entity.setDefaultPickUpDelay();
        return level.addFreshEntity(entity) ? ItemStack.EMPTY : stack;
    }

    @Override
    public CompoundTag save(final CompoundTag tag, final HolderLookup.Provider registries) {
        final ListTag list = new ListTag();
        for (final Pending p : pending) {
            final CompoundTag entry = new CompoundTag();
            entry.put("crafter", NbtUtils.writeBlockPos(p.crafter));
            entry.put("pos", NbtUtils.writeBlockPos(p.link.pos()));
            entry.putInt("side", p.link.side().get3DDataValue());
            entry.put("stack", p.stack.save(registries));
            list.add(entry);
        }
        tag.put("pending", list);
        return tag;
    }

    private static WirelessDeliveries load(final CompoundTag tag, final HolderLookup.Provider registries) {
        final WirelessDeliveries data = new WirelessDeliveries();
        final ListTag list = tag.getList("pending", Tag.TAG_COMPOUND);
        for (int i = 0; i < list.size(); i++) {
            final CompoundTag entry = list.getCompound(i);
            final BlockPos crafter = NbtUtils.readBlockPos(entry, "crafter").orElse(null);
            final BlockPos pos = NbtUtils.readBlockPos(entry, "pos").orElse(null);
            final ItemStack stack = ItemStack.parseOptional(registries, entry.getCompound("stack"));
            if (crafter == null || pos == null || stack.isEmpty()) {
                RSMBAC.LOGGER.error("[rsmbac] dropped an unreadable wireless delivery entry: {}", entry);
                continue;
            }
            final Direction side = Direction.from3DDataValue(entry.getInt("side"));
            // -1: the give-up clock restarts at the first retry after loading.
            data.pending.add(new Pending(crafter, new WirelessCardData.Link(pos, side), stack, -1));
        }
        return data;
    }
}
