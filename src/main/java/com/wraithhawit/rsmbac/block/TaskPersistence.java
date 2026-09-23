package com.wraithhawit.rsmbac.block;

import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.util.ArrayList;
import java.util.List;

import javax.annotation.Nullable;

import com.refinedmods.refinedstorage.api.autocrafting.task.Task;
import com.refinedmods.refinedstorage.api.autocrafting.task.TaskImpl;
import com.refinedmods.refinedstorage.api.autocrafting.task.TaskSnapshot;

import com.wraithhawit.rsmbac.RSMBAC;

import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.ListTag;

/**
 * Turns running crafting tasks into NBT and back, so a Controller can save the jobs it is running.
 *
 * <h2>Why this class exists at all</h2>
 *
 * <p>Refined Storage persists running tasks in exactly one place: {@code AutocrafterBlockEntity}
 * walks {@code PatternProviderNetworkNode.getTasks()} in {@code saveAdditional} and encodes each
 * one. Nothing on the node, on the network, or in the task itself saves anything -- a task is a
 * plain object owned by whatever block entity happens to hold the node.
 *
 * <p>The Controller owns such a node but is a plain {@code BlockEntity} and, until this, saved
 * nothing at all. So a job planned in the multiblock died on chunk unload: no task in the
 * autocrafting monitor after a reload, and whatever was sitting in the task's internal storage
 * (part-consumed buckets, intermediate outputs) gone with it. Confirmed by Wraith on 2026-09-15,
 * where a 1000-cake job rooted in the multiblock was lost across a clean save-and-quit while the
 * same job rooted in a Cable Tiers autocrafter survived -- because Cable Tiers, facing the same
 * problem, ships its own copy of RS's encoder.
 *
 * <h2>Why reflection, and not a copy of RS's encoder</h2>
 *
 * <p>{@code TaskSnapshotPersistence} is <b>package-private</b>. Cable Tiers solved that by
 * vendoring all 438 lines of it. That is a real option and it is not the one taken here:
 *
 * <ul>
 *   <li>rsmbac's whole relationship with Refined Storage is "call the public API and own none of
 *       its internals" -- which is why it needs no mixins and no bytecode-exact version pin. A
 *       vendored NBT codec is 438 lines of RS internals to keep in step by hand.</li>
 *   <li>The format stays RS's, so a snapshot written here is readable by RS's own reader and the
 *       other way round. A copy diverges silently the moment RS changes a key.</li>
 *   <li>The failure mode of reflection -- RS moves or renames the class -- is <em>detectable at
 *       build time</em>. {@code ./gradlew taskPersistenceCheck} resolves both methods against the
 *       Refined Storage jar in {@code libs/} and fails the build if either is gone, the same trick
 *       {@code pushCheck} uses to keep a measurement honest. That gives reflection the one property
 *       a vendored copy has over it: it cannot break quietly.</li>
 * </ul>
 *
 * <p>That the lookup is permitted at all is <em>observed, not reasoned</em>. Under NeoForge every
 * mod is a named module, and whether {@code setAccessible} crosses one is the sort of thing that
 * compiles cleanly and throws at runtime; the changelog for 0.7.2 says as much. It is settled here
 * the way it was settled there -- by a test that does it. {@code PatternImport} has reached a
 * private field of RS's own {@code AutocrafterBlockEntity} since 0.7.2, and
 * {@code StructureGameTests.nodePatterns} reads a private array off
 * {@code PatternProviderNetworkNode}; both pass in a real run. A package-private static is a
 * weaker ask than either.
 *
 * <p>(There is a stale note in {@code StructureGameTests} saying the opposite, about RS's
 * {@code stepBehavior} field. It predates those two and was never retested.)
 *
 * <h2>What happens when it is not there</h2>
 *
 * <p>Nothing crashes and nothing is deleted. {@link #available()} goes false, one error is logged
 * naming what could not be reached, and the Controller behaves exactly as it did before this
 * existed: tasks run, and are lost on unload. Losing persistence is a bad day; taking the server
 * down over it, or discarding tags we merely failed to read, is a worse one.
 */
public final class TaskPersistence {
    /**
     * Refined Storage's own encoder, reached by name.
     *
     * <p>Spelled out rather than imported because it cannot be imported: the class is
     * package-private in {@code com.refinedmods.refinedstorage.common.autocrafting.autocrafter}.
     * Putting a class of ours in that package to borrow the access would not merely be untidy --
     * two modules cannot share a package in the module layer FML builds, so the mod would fail to
     * load.
     */
    private static final String PERSISTENCE_CLASS =
        "com.refinedmods.refinedstorage.common.autocrafting.autocrafter.TaskSnapshotPersistence";

    @Nullable
    private static final Method ENCODE = find("encodeSnapshot", TaskSnapshot.class);

    @Nullable
    private static final Method DECODE = find("decodeSnapshot", CompoundTag.class);

    private TaskPersistence() {
    }

    /**
     * Whether task persistence is working at all.
     *
     * <p>For diagnostics and for the headless check. The Controller does not consult it before
     * saving: {@link #encodeAll} already returns an empty list when the bridge is down, and a
     * second place deciding the same thing is a second place to get it wrong.
     */
    public static boolean available() {
        return ENCODE != null && DECODE != null;
    }

    /** Why the bridge is unavailable, or null when it is fine. Printed by the headless check. */
    @Nullable
    public static String unavailableReason() {
        if (ENCODE == null && DECODE == null) {
            return PERSISTENCE_CLASS + " is missing, or neither encodeSnapshot nor decodeSnapshot"
                + " could be reached on it";
        }
        if (ENCODE == null) {
            return PERSISTENCE_CLASS + ".encodeSnapshot(TaskSnapshot) could not be reached";
        }
        if (DECODE == null) {
            return PERSISTENCE_CLASS + ".decodeSnapshot(CompoundTag) could not be reached";
        }
        return null;
    }

    /**
     * Encodes every task that can be encoded, skipping the ones that cannot.
     *
     * <p>Only {@link TaskImpl} carries a snapshot; {@code Task} is an interface, and another mod's
     * implementation would have nothing to ask for. RS's own autocrafter makes the same test.
     *
     * <p>Skipping rather than failing, and the try/catch rather than none, because the caller is
     * {@code saveAdditional}: a task that cannot be written costs one job, an exception thrown out
     * of a block entity save costs the chunk.
     */
    public static ListTag encodeAll(final List<Task> tasks) {
        final ListTag encoded = new ListTag();
        if (ENCODE == null) {
            return encoded;
        }
        for (final Task task : tasks) {
            if (!(task instanceof TaskImpl impl)) {
                continue;
            }
            try {
                encoded.add((CompoundTag) ENCODE.invoke(null, impl.createSnapshot()));
            } catch (final ReflectiveOperationException | RuntimeException e) {
                RSMBAC.LOGGER.error("[rsmbac] could not save crafting task {} x{}; it will be lost",
                    task.getResource(), task.getAmount(), e);
            }
        }
        return encoded;
    }

    /**
     * Decodes what {@link #encodeAll} wrote, skipping anything that will not read back.
     *
     * <p>Per task rather than all or nothing, for the reason RS does it that way: one task naming a
     * resource from a mod that has since been removed should cost that task, not every other job
     * the structure was running.
     */
    public static List<Task> decodeAll(final ListTag tag) {
        final List<Task> tasks = new ArrayList<>(tag.size());
        if (DECODE == null) {
            if (!tag.isEmpty()) {
                RSMBAC.LOGGER.error("[rsmbac] {} saved crafting task(s) cannot be restored: {}",
                    tag.size(), unavailableReason());
            }
            return tasks;
        }
        for (int i = 0; i < tag.size(); i++) {
            try {
                final TaskSnapshot snapshot = (TaskSnapshot) DECODE.invoke(null, tag.getCompound(i));
                tasks.add(new TaskImpl(snapshot));
            } catch (final ReflectiveOperationException | RuntimeException e) {
                RSMBAC.LOGGER.error("[rsmbac] could not restore a saved crafting task, skipping it",
                    e);
            }
        }
        return tasks;
    }

    @Nullable
    private static Method find(final String name, final Class<?> parameter) {
        try {
            final Method method =
                Class.forName(PERSISTENCE_CLASS).getDeclaredMethod(name, parameter);
            if (!Modifier.isStatic(method.getModifiers())) {
                // Not pedantry. invoke(null, ...) on an instance method throws a
                // NullPointerException from inside reflection, which is a far worse thing to find
                // in a crash report than a line saying the method changed shape.
                RSMBAC.LOGGER.error("[rsmbac] {}.{} is no longer static; crafting tasks running in"
                    + " a multiblock will not survive a reload", PERSISTENCE_CLASS, name);
                return null;
            }
            method.setAccessible(true);
            return method;
        } catch (final ReflectiveOperationException | RuntimeException e) {
            RSMBAC.LOGGER.error("[rsmbac] could not reach {}.{}; crafting tasks running in a"
                + " multiblock will not survive a reload", PERSISTENCE_CLASS, name, e);
            return null;
        }
    }
}
