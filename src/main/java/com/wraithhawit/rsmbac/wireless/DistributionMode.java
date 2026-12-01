package com.wraithhawit.rsmbac.wireless;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.IntFunction;

/**
 * How one pattern step's inputs are split across a Wireless Autocrafting Card's linked blocks.
 *
 * <p>Pure: no Minecraft types, so {@code HeadlessWirelessCheck} drives the real algorithms with
 * stand-in targets. Every mode is all-or-nothing as far as it can tell: it returns {@code false} the
 * moment something cannot be placed. Under SIMULATE that means "do not push"; under EXECUTE (only
 * ever reached after the same call simulated {@code true}) it means a target changed in between.
 *
 * <p>Inputs arrive the way Refined Storage hands them to a sink: merged per resource, in the order
 * the pattern first names each resource ({@code AbstractTaskPattern.calculateIterationInputs} builds
 * an order-preserving list). So four of the same item in four pattern slots is ONE input of 4.
 */
public enum DistributionMode {
    /**
     * Each input in pattern order goes to the linked blocks in link order, each taking what it
     * accepts before the next is tried. The general-purpose mode: link the fusion core or infusion
     * altar first and put its item first in the pattern, and it takes that one item; injectors and
     * pedestals hold one each, so the rest spill along the chain.
     */
    FILL_IN_ORDER("fill_in_order"),

    /**
     * Every linked block gets at most ONE item per craft: item k (counting single items in pattern
     * order) goes to linked block k. Refuses a craft with more items than linked blocks.
     */
    ONE_PER_BLOCK("one_per_block"),

    /**
     * Pattern slot N to linked block N: the Nth FILLED slot of the encoded pattern, whole amount, goes
     * to linked block N, so four diamonds in four slots go to four blocks. The sink recovers the slots
     * from the pattern itself ({@link #splitBySlot}), since RS hands over merged inputs. Refuses a craft
     * with more filled slots than linked blocks. (Until 0.12.4 this was the Nth merged input; the id
     * stayed, so existing cards switch to slot order.)
     */
    INPUT_PER_BLOCK("input_per_block"),

    /**
     * Round robin: each step goes WHOLE into one linked block, the next step into the next one, and so
     * on around the links. A block that cannot take the whole step is skipped for that step; the step
     * waits only if no linked block can. Several steps in one tick (speed upgrades) cycle the same way.
     * Planned with {@link #distributeBatch}, which tries each block from a clean slate.
     */
    BATCH_PER_BLOCK("batch_per_block");

    private final String id;

    DistributionMode(final String id) {
        this.id = id;
    }

    public String id() {
        return id;
    }

    public DistributionMode next() {
        final DistributionMode[] all = values();
        return all[(ordinal() + 1) % all.length];
    }

    public static DistributionMode byId(final String id) {
        for (final DistributionMode mode : values()) {
            if (mode.id.equals(id)) {
                return mode;
            }
        }
        return FILL_IN_ORDER;
    }

    /** One input: a resource and how many of it. */
    public record Input<R>(R resource, long amount) {
    }

    /**
     * One linked block for the length of one {@code accept} call. Implementations remember which of
     * the block's slots they have already filled during the call, so a simulated insert is never
     * counted into the same slot twice.
     */
    public interface Target<R> {
        /** Inserts up to {@code amount}; returns how many were taken (0..amount). */
        long insert(R resource, long amount);
    }

    /** Places every input; {@code false} as soon as something cannot be placed. */
    public <R> boolean distribute(final List<Input<R>> inputs, final List<? extends Target<R>> targets) {
        return switch (this) {
            case FILL_IN_ORDER -> fillInOrder(inputs, targets);
            case ONE_PER_BLOCK -> onePerBlock(inputs, targets);
            case INPUT_PER_BLOCK -> throw new UnsupportedOperationException("use splitBySlot + distributeSlots");
            case BATCH_PER_BLOCK -> throw new UnsupportedOperationException("use distributeBatch");
        };
    }

    /**
     * {@link #BATCH_PER_BLOCK}: tries link {@code start}, then the ones after it (wrapping), each with
     * a FRESH target from {@code freshTarget} so a block that only took part of the step leaves no trace
     * in the attempt that follows. Returns the index of the block that took the whole step, or -1.
     */
    public static <R> int distributeBatch(final List<Input<R>> inputs, final int linkCount, final int start,
                                          final IntFunction<? extends Target<R>> freshTarget) {
        for (int i = 0; i < linkCount; i++) {
            final int k = Math.floorMod(start + i, linkCount);
            if (fillInOrder(inputs, List.of(freshTarget.apply(k)))) {
                return k;
            }
        }
        return -1;
    }

    private static <R> boolean fillInOrder(final List<Input<R>> inputs, final List<? extends Target<R>> targets) {
        for (final Input<R> input : inputs) {
            long remaining = input.amount();
            for (int t = 0; t < targets.size() && remaining > 0; t++) {
                remaining -= targets.get(t).insert(input.resource(), remaining);
            }
            if (remaining > 0) {
                return false;
            }
        }
        return true;
    }

    private static <R> boolean onePerBlock(final List<Input<R>> inputs, final List<? extends Target<R>> targets) {
        long total = 0;
        for (final Input<R> input : inputs) {
            total += input.amount();
            if (total > targets.size()) {
                return false;
            }
        }
        int t = 0;
        for (final Input<R> input : inputs) {
            for (long i = 0; i < input.amount(); i++) {
                if (targets.get(t++).insert(input.resource(), 1) != 1) {
                    return false;
                }
            }
        }
        return true;
    }

    /**
     * One filled pattern slot: how many it takes and which resources may fill it, the encoded one first
     * and then its allowed alternatives (RS's {@code calculateInputsIncludingAlternatives} order).
     */
    public record Slot<R>(long amount, List<R> allowed) {
    }

    /**
     * Splits a step's merged inputs back into the pattern's filled slots, in slot order. RS builds a step
     * slot by slot, each slot taking its amount from the resources it allows (a slot can be filled by a
     * mix of alternatives), then merges equal resources; this undoes the merge. Each slot draws its
     * encoded resource first, then its alternatives. Null when the step is not exactly this pattern's
     * inputs: some slot cannot be filled, or something is left over.
     */
    public static <R> List<List<Input<R>>> splitBySlot(final List<Slot<R>> slots, final List<Input<R>> step) {
        final Map<R, Long> pool = new LinkedHashMap<>();
        for (final Input<R> input : step) {
            pool.merge(input.resource(), input.amount(), Long::sum);
        }
        final List<List<Input<R>>> groups = new ArrayList<>(slots.size());
        for (final Slot<R> slot : slots) {
            long needed = slot.amount();
            final List<Input<R>> group = new ArrayList<>(1);
            for (final R resource : slot.allowed()) {
                final long available = pool.getOrDefault(resource, 0L);
                final long taken = Math.min(needed, available);
                if (taken > 0) {
                    group.add(new Input<>(resource, taken));
                    pool.put(resource, available - taken);
                    needed -= taken;
                    if (needed == 0) {
                        break;
                    }
                }
            }
            if (needed > 0) {
                return null;
            }
            groups.add(group);
        }
        for (final long left : pool.values()) {
            if (left != 0) {
                return null;
            }
        }
        return groups;
    }

    /** {@link #INPUT_PER_BLOCK}: slot group N, all of it, into target N; false if it does not all fit. */
    public static <R> boolean distributeSlots(final List<List<Input<R>>> groups,
                                              final List<? extends Target<R>> targets) {
        if (groups.size() > targets.size()) {
            return false;
        }
        for (int i = 0; i < groups.size(); i++) {
            for (final Input<R> input : groups.get(i)) {
                if (targets.get(i).insert(input.resource(), input.amount()) != input.amount()) {
                    return false;
                }
            }
        }
        return true;
    }
}
