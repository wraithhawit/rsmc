package com.wraithhawit.rsmbac.test;

import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.List;

import com.refinedmods.refinedstorage.api.autocrafting.task.TaskSnapshot;

import com.wraithhawit.rsmbac.block.TaskPersistence;

import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.ListTag;

/**
 * Proves the Controller can still reach Refined Storage's task encoder.
 *
 * <h2>What this is for</h2>
 *
 * <p>{@link TaskPersistence} reaches {@code TaskSnapshotPersistence} by name, because the class is
 * package-private and cannot be called any other way. The one thing wrong with doing it that way is
 * that a rename in Refined Storage would not break the build -- it would break a save, quietly, in
 * somebody's world, and present as the exact bug persistence was added to fix. Cable Tiers avoids
 * that by vendoring RS's encoder outright.
 *
 * <p>So this check is the price of not vendoring it: the reflective lookup runs against the real
 * Refined Storage jar in {@code libs/} at build time, and a rename fails {@code ./gradlew build}
 * with the name it could not find. That is a better failure than a vendored copy gives -- a copy
 * keeps compiling happily while its idea of RS's NBT format goes stale.
 *
 * <h2>What it deliberately does not do</h2>
 *
 * <p>It does not round-trip a real task. Encoding one goes through {@code ResourceCodecs}, which
 * dispatches on the resource-type registry that the platform fills in during mod loading, so there
 * is no honest way to do it in a plain JVM -- and a check that fakes the registry would be pinning
 * the fake. The round trip is exercised in game instead, by
 * {@code StructureGameTests.aRunningTaskSurvivesSaveAndLoad}, where the registries are real.
 *
 * <p>What is checkable headlessly is the whole of the reflective surface: two static methods, their
 * parameter types, and their return types. Everything else {@link TaskPersistence} touches --
 * {@code TaskImpl(TaskSnapshot)}, {@code createSnapshot()} -- is called directly and is therefore
 * already pinned by the compiler.
 */
public final class HeadlessTaskPersistenceCheck {
    private static final List<String> FAILURES = new ArrayList<>();
    private static int checks;

    private HeadlessTaskPersistenceCheck() {
    }

    public static void main(final String[] args) {
        theBridgeResolves();
        theSignaturesAreWhatTheCastsAssume();
        anEmptyStructureWritesNothing();

        System.out.printf("scenarios: %d%n", checks);
        if (FAILURES.isEmpty()) {
            System.out.println("PASS");
            return;
        }
        FAILURES.forEach(f -> System.out.println("FAIL  " + f));
        System.out.printf("%d of %d scenarios failed%n", FAILURES.size(), checks);
        System.exit(1);
    }

    /**
     * The one that matters. If this fails, every job running in a multiblock is lost on reload and
     * nothing else in the mod notices.
     */
    private static void theBridgeResolves() {
        final String reason = TaskPersistence.unavailableReason();
        expect("Refined Storage's task encoder is reachable"
            + (reason == null ? "" : " -- " + reason), reason == null);
        expect("and TaskPersistence agrees it is available", TaskPersistence.available());
    }

    /**
     * {@link TaskPersistence} casts what reflection hands back. A method that kept its name and
     * changed its shape would pass the lookup and throw a {@code ClassCastException} inside
     * {@code saveAdditional}, which is a chunk-eating place to find out.
     */
    private static void theSignaturesAreWhatTheCastsAssume() {
        expectReturnType("encodeSnapshot", TaskSnapshot.class, CompoundTag.class);
        expectReturnType("decodeSnapshot", CompoundTag.class, TaskSnapshot.class);
    }

    /** An idle Controller writes no tag at all, rather than an empty list to read back later. */
    private static void anEmptyStructureWritesNothing() {
        final ListTag encoded = TaskPersistence.encodeAll(List.of());
        expect("a Controller running nothing encodes nothing", encoded.isEmpty());
        expect("and an empty list decodes to no tasks",
            TaskPersistence.decodeAll(new ListTag()).isEmpty());
    }

    private static void expectReturnType(final String name, final Class<?> parameter,
                                         final Class<?> returned) {
        try {
            final Method method = Class.forName(
                    "com.refinedmods.refinedstorage.common.autocrafting.autocrafter"
                        + ".TaskSnapshotPersistence")
                .getDeclaredMethod(name, parameter);
            expect(name + "(" + parameter.getSimpleName() + ") still returns "
                    + returned.getSimpleName() + ", not " + method.getReturnType().getSimpleName(),
                returned.equals(method.getReturnType()));
        } catch (final ReflectiveOperationException e) {
            expect(name + "(" + parameter.getSimpleName() + ") exists: " + e, false);
        }
    }

    private static void expect(final String what, final boolean ok) {
        checks++;
        if (!ok) {
            FAILURES.add(what);
        }
    }
}
