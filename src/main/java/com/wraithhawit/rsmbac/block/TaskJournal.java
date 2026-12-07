package com.wraithhawit.rsmbac.block;

import com.refinedmods.refinedstorage.api.autocrafting.task.Task;
import com.wraithhawit.rsmbac.RSMBAC;

import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import javax.annotation.Nullable;

import net.minecraft.core.BlockPos;
import net.minecraft.core.HolderLookup;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.ListTag;
import net.minecraft.nbt.Tag;
import net.minecraft.resources.ResourceKey;
import net.minecraft.server.MinecraftServer;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.saveddata.SavedData;

/**
 * Where every Controller's crafting jobs are saved: one file next to Refined Storage's own storage
 * data, instead of in each Controller's chunk.
 *
 * <h2>Why not the chunk</h2>
 *
 * <p>RS keeps what its disks hold in {@code refinedstorage_storages}, a {@link SavedData} in the
 * overworld, written only by a full save (autosave, {@code save-all}, shutdown). Minecraft 1.21 also
 * saves <em>loaded chunks</em> while the game runs ({@code ChunkMap.processUnloads} ->
 * {@code saveChunkIfNeeded}, each chunk at most every 10 s), and an autosave skips a chunk that path
 * wrote less than 10 s earlier. A job in the Controller's chunk therefore reached the disk at a
 * different moment from the storage it draws on. A clean stop hides that, because nothing crafts
 * while it saves; a crash does not. Measured 2026-12-04 on a 16^3: kill -9 one tick after
 * {@code save-all flush} lost exactly that tick's 10,974 crafts, and a kill 40 s after the save lost
 * 6.0M glowstone (24M dust). The error goes both ways -- an autosave that skipped the chunk leaves the
 * job behind the storage instead, and the outputs come back twice.
 *
 * <h2>What this does instead</h2>
 *
 * <ul>
 *   <li>The file is written only when the overworld's data is saved, which is the same call that
 *       writes RS's storage, with no tick in between. Every live Controller's jobs are encoded at
 *       that instant, so a crash recovers jobs and storage from the same moment.</li>
 *   <li>A Controller leaving the level (unload, rebuild, break) freezes its jobs here in memory. A
 *       crash before the next save then recovers the previous saved pair, which still agree.</li>
 *   <li>Each entry carries the Controller's journal id, which lives in the Controller's own NBT and
 *       never changes. A Controller only adopts an entry with its own id, so one placed where an
 *       earlier one stood cannot inherit that one's jobs after a crash.</li>
 *   <li>An entry is authoritative even when empty: a job that finished must not come back from an
 *       older copy.</li>
 * </ul>
 *
 * <p>Still possible, and outside what one mod can fix: a kill <em>during</em> a save, between the
 * two files being replaced.
 */
public final class TaskJournal extends SavedData {
    private static final String NAME = RSMBAC.MODID + "_tasks";

    private static final class Entry {
        UUID id;
        @Nullable ControllerBlockEntity live;
        /** The jobs as last frozen or loaded; ignored while {@link #live} is set. */
        ListTag frozen = new ListTag();
        /**
         * Read from the journal file, so the file on disk holds this Controller. Only then may a migrating
         * Controller drop the jobs it still carries in its chunk: an entry made in memory this session
         * (register, freeze) is not on disk until the next save completes, and a crash before then would
         * leave nothing.
         */
        boolean fromDisk;

        Entry(final UUID id) {
            this.id = id;
        }
    }

    private final Map<String, Entry> entries = new HashMap<>();

    private static final SavedData.Factory<TaskJournal> FACTORY =
        new SavedData.Factory<>(TaskJournal::new, TaskJournal::load, null);

    public static TaskJournal get(final MinecraftServer server) {
        return server.overworld().getDataStorage().computeIfAbsent(FACTORY, NAME);
    }

    static String key(final ResourceKey<Level> dimension, final BlockPos pos) {
        return dimension.location() + "|" + pos.asLong();
    }

    private static String key(final ControllerBlockEntity controller) {
        return key(controller.getLevel().dimension(), controller.getBlockPos());
    }

    /** The Controller is in the level and running; from now on its live jobs are what gets saved. */
    void register(final ControllerBlockEntity controller) {
        final Entry entry = this.entries.computeIfAbsent(key(controller), k -> new Entry(controller.journalId()));
        entry.id = controller.journalId();
        entry.live = controller;
        entry.frozen = new ListTag();
        this.setDirty();
    }

    /** The Controller is leaving the level: keep what it holds right now, in memory, for the next save. */
    void freeze(final ControllerBlockEntity controller) {
        final Entry entry = this.entries.get(key(controller));
        if (entry == null || entry.live != controller) {
            return;
        }
        entry.frozen = TaskPersistence.encodeAll(controller.runningTasks());
        entry.live = null;
        this.setDirty();
    }

    /** The Controller block itself is gone: so are its jobs. */
    void remove(final ResourceKey<Level> dimension, final BlockPos pos) {
        if (this.entries.remove(key(dimension, pos)) != null) {
            this.setDirty();
        }
    }

    /** What {@link #restore} found: the jobs, and whether the journal file on disk holds them. */
    record Restored(List<Task> tasks, boolean onDisk) {
    }

    /**
     * The jobs saved for this Controller, or {@code null} if there is no entry with its id (a new
     * Controller, or a world saved before 0.12.13). An empty list is an answer, not a miss.
     *
     * <p>A previous owner still registered at this position hands its jobs over as they are now. That
     * is a block entity replaced in place, with or without being removed first: a direct
     * {@code setBlockEntity} can bring the newcomer in before the old one's {@code setRemoved}, and
     * the old one's freeze then fails its identity check, so this is the only place its jobs can move.
     * The newcomer holds them as pending until it joins, which happens after the old one has left.
     */
    @Nullable
    Restored restore(final ControllerBlockEntity controller) {
        final Entry entry = this.entries.get(key(controller));
        if (entry == null || !entry.id.equals(controller.journalId())) {
            return null;
        }
        final ControllerBlockEntity previous = entry.live;
        if (previous != null && previous != controller) {
            entry.frozen = TaskPersistence.encodeAll(previous.runningTasks());
            entry.live = null;
        }
        return new Restored(TaskPersistence.decodeAll(entry.frozen), entry.fromDisk);
    }

    /** While any Controller is live its jobs change every tick, so every save writes them. */
    @Override
    public boolean isDirty() {
        if (super.isDirty()) {
            return true;
        }
        for (final Entry entry : this.entries.values()) {
            if (entry.live != null) {
                return true;
            }
        }
        return false;
    }

    @Override
    public CompoundTag save(final CompoundTag tag, final HolderLookup.Provider registries) {
        return this.write(tag, true);
    }

    private CompoundTag write(final CompoundTag tag, final boolean realSave) {
        final ListTag list = new ListTag();
        this.entries.forEach((key, entry) -> {
            final CompoundTag out = new CompoundTag();
            out.putString("key", key);
            out.putUUID("id", entry.id);
            final ControllerBlockEntity live = entry.live;
            out.put("tasks", live != null ? TaskPersistence.encodeAll(live.runningTasks()) : entry.frozen.copy());
            list.add(out);
        });
        tag.put("controllers", list);
        return tag;
    }

    private static TaskJournal load(final CompoundTag tag, final HolderLookup.Provider registries) {
        final TaskJournal journal = new TaskJournal();
        final ListTag list = tag.getList("controllers", Tag.TAG_COMPOUND);
        for (int i = 0; i < list.size(); i++) {
            final CompoundTag in = list.getCompound(i);
            if (!in.hasUUID("id")) {
                continue;
            }
            final Entry entry = new Entry(in.getUUID("id"));
            entry.frozen = in.getList("tasks", Tag.TAG_COMPOUND);
            entry.fromDisk = true;
            journal.entries.put(in.getString("key"), entry);
        }
        return journal;
    }

    /** For gametests: a fresh journal read back from what {@link #save} writes now. */
    public TaskJournal roundTrip(final HolderLookup.Provider registries) {
        return load(this.write(new CompoundTag(), false), registries);
    }

    /** For gametests: the jobs this journal holds for a Controller, or null if it holds no entry with that id. */
    @Nullable
    public List<Task> tasksFor(final ResourceKey<Level> dimension, final BlockPos pos, final UUID id) {
        final Entry entry = this.entries.get(key(dimension, pos));
        if (entry == null || !entry.id.equals(id)) {
            return null;
        }
        return TaskPersistence.decodeAll(entry.live != null
            ? TaskPersistence.encodeAll(entry.live.runningTasks()) : entry.frozen);
    }
}
