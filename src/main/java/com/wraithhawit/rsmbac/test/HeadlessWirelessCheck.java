package com.wraithhawit.rsmbac.test;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import com.wraithhawit.rsmbac.wireless.DistributionMode;
import com.wraithhawit.rsmbac.wireless.DistributionMode.Input;

/**
 * Drives the Wireless Autocrafting Card's split modes with stand-in blocks: each holds a fixed
 * number of slots of a fixed size, the way an injector (1 slot, limit 1 or 64), a pedestal (1 slot of
 * 1) or a chest (27 of 64) does. Strings stand in for items; the algorithms are generic, so these are
 * the real ones.
 *
 * <p>The cases come from the machines the card was made for and from Astra's design review
 * (2026-11-29): the fusion core must get the catalyst and nothing else, a 64-limit injector must not
 * swallow a whole repeated ingredient in one-per-block mode, merged repeated inputs, too few links.
 */
public final class HeadlessWirelessCheck {
    private static int checks;
    private static int failures;

    private HeadlessWirelessCheck() {
    }

    /** A block with {@code slots} slots of {@code slotSize} each, one item type per slot. */
    private static final class Block implements DistributionMode.Target<String> {
        final String name;
        final int slotSize;
        final String[] item;
        final long[] count;
        final boolean[] usedThisCall;

        Block(final String name, final int slots, final int slotSize) {
            this.name = name;
            this.slotSize = slotSize;
            this.item = new String[slots];
            this.count = new long[slots];
            this.usedThisCall = new boolean[slots];
        }

        /** Mirrors WirelessCardSink.PlanningTarget: a slot that took anything is not offered again. */
        @Override
        public long insert(final String resource, final long amount) {
            long placed = 0;
            for (int s = 0; s < item.length && placed < amount; s++) {
                if (usedThisCall[s] || (item[s] != null && !item[s].equals(resource))) {
                    continue;
                }
                final long taken = Math.min(amount - placed, slotSize - count[s]);
                if (taken > 0) {
                    item[s] = resource;
                    count[s] += taken;
                    usedThisCall[s] = true;
                    placed += taken;
                }
            }
            return placed;
        }

        Map<String, Long> contents() {
            final Map<String, Long> out = new HashMap<>();
            for (int s = 0; s < item.length; s++) {
                if (item[s] != null) {
                    out.merge(item[s], count[s], Long::sum);
                }
            }
            return out;
        }
    }

    public static void main(final String[] args) {
        fusionOnePerBlock();
        fusionFillWith64LimitInjectors();
        fusionFillWithLimit1Injectors();
        onePerBlockTooManyItems();
        inputPerBlock();
        inputPerBlockFollowsThePattern();
        inputPerBlockAlternatives();
        fillSpillsAcrossChests();
        fillFailsWhenFull();
        fewerItemsThanLinksIsFine();
        modeCycleAndIds();
        batchRoundRobin();
        batchSkipsAFullBlock();
        batchWaitsWhenNoBlockFits();
        nameOnlyOnlyAsLinkOne();

        System.out.println("wireless checks: " + checks);
        if (failures > 0) {
            System.out.println("FAIL (" + failures + ")");
            System.exit(1);
        }
        System.out.println("PASS");
    }

    private static List<Block> fusion(final int injectors, final int injectorLimit) {
        final List<Block> blocks = new ArrayList<>();
        blocks.add(new Block("core", 1, 1));
        for (int i = 0; i < injectors; i++) {
            blocks.add(new Block("injector" + (i + 1), 1, injectorLimit));
        }
        return blocks;
    }

    /** Catalyst first, then 4x the same ingredient merged into one input: A, then 4xB. */
    private static List<Input<String>> fusionInputs() {
        return List.of(new Input<>("catalyst", 1), new Input<>("ingot", 4));
    }

    private static void fusionOnePerBlock() {
        final List<Block> blocks = fusion(4, 64);
        expect("one per block: fusion succeeds", DistributionMode.ONE_PER_BLOCK.distribute(fusionInputs(), blocks));
        expect("one per block: core holds only the catalyst", blocks.get(0).contents().equals(Map.of("catalyst", 1L)));
        for (int i = 1; i <= 4; i++) {
            expect("one per block: injector " + i + " holds one ingot",
                blocks.get(i).contents().equals(Map.of("ingot", 1L)));
        }
    }

    /** The reason fill-in-order is NOT the fusion mode: a 64-limit injector takes the whole stack. */
    private static void fusionFillWith64LimitInjectors() {
        final List<Block> blocks = fusion(4, 64);
        expect("fill: succeeds", DistributionMode.FILL_IN_ORDER.distribute(fusionInputs(), blocks));
        expect("fill: first injector swallows all 4 ingots (documented pitfall)",
            blocks.get(1).contents().equals(Map.of("ingot", 4L)) && blocks.get(2).contents().isEmpty());
    }

    private static void fusionFillWithLimit1Injectors() {
        final List<Block> blocks = fusion(4, 1);
        expect("fill, limit-1 injectors: succeeds", DistributionMode.FILL_IN_ORDER.distribute(fusionInputs(), blocks));
        expect("fill, limit-1 injectors: core holds only the catalyst",
            blocks.get(0).contents().equals(Map.of("catalyst", 1L)));
        for (int i = 1; i <= 4; i++) {
            expect("fill, limit-1 injectors: injector " + i + " holds one ingot",
                blocks.get(i).contents().equals(Map.of("ingot", 1L)));
        }
    }

    private static void onePerBlockTooManyItems() {
        final List<Block> blocks = fusion(3, 64);
        expect("one per block: 5 items for 4 blocks is refused",
            !DistributionMode.ONE_PER_BLOCK.distribute(fusionInputs(), blocks));
        boolean untouched = true;
        for (final Block b : blocks) {
            untouched &= b.contents().isEmpty();
        }
        expect("one per block: a refused count touches nothing", untouched);
    }

    private static DistributionMode.Slot<String> slot(final long amount, final String... allowed) {
        return new DistributionMode.Slot<>(amount, List.of(allowed));
    }

    private static List<DistributionMode.Slot<String>> slots(final String... items) {
        final List<DistributionMode.Slot<String>> out = new ArrayList<>();
        for (final String item : items) {
            out.add(slot(1, item));
        }
        return out;
    }

    /** Slot k's whole amount into block k, a 100-stack spread over a chest's slots. */
    private static void inputPerBlock() {
        final List<Block> blocks = List.of(new Block("a", 27, 64), new Block("b", 27, 64), new Block("c", 27, 64));
        final List<List<Input<String>>> groups = DistributionMode.splitBySlot(
            List.of(slot(100, "x"), slot(3, "y")), List.of(new Input<>("x", 100), new Input<>("y", 3)));
        expect("slot per block: splits", groups != null && groups.size() == 2);
        expect("slot per block: succeeds", groups != null && DistributionMode.distributeSlots(groups, blocks));
        expect("slot per block: all of x in block 1 across slots", blocks.get(0).contents().equals(Map.of("x", 100L)));
        expect("slot per block: y in block 2", blocks.get(1).contents().equals(Map.of("y", 3L)));
        expect("slot per block: block 3 unused", blocks.get(2).contents().isEmpty());
    }

    /**
     * The user's two cases (2026-11-29): the dirt seed (base, dirt, inferium, dirt, inferium, ...) and the
     * chaotic injector, whose 4 diamonds sit in 4 slots. RS hands both over merged; slot order undoes it.
     */
    private static void inputPerBlockFollowsThePattern() {
        final List<DistributionMode.Slot<String>> seed = slots("base", "dirt", "inferium", "dirt", "inferium",
            "dirt", "inferium", "dirt", "inferium");
        final List<List<Input<String>>> groups = DistributionMode.splitBySlot(seed,
            List.of(new Input<>("base", 1), new Input<>("dirt", 4), new Input<>("inferium", 4)));
        final List<Block> pedestals = new ArrayList<>();
        for (int i = 0; i < 9; i++) {
            pedestals.add(new Block("p" + (i + 1), 1, 1));
        }
        expect("slot per block: dirt seed splits into 9 slots", groups != null && groups.size() == 9);
        expect("slot per block: dirt seed placed", groups != null && DistributionMode.distributeSlots(groups, pedestals));
        boolean order = true;
        for (int i = 0; i < 9; i++) {
            order &= pedestals.get(i).contents().equals(Map.of(seed.get(i).allowed().get(0), 1L));
        }
        expect("slot per block: pedestal N holds slot N's item", order);

        final List<DistributionMode.Slot<String>> chaotic = slots("awakened", "diamond", "diamond", "frag", "frag",
            "frag", "frag", "egg", "diamond", "diamond");
        final List<List<Input<String>>> fusion = DistributionMode.splitBySlot(chaotic, List.of(new Input<>("awakened", 1),
            new Input<>("diamond", 4), new Input<>("frag", 4), new Input<>("egg", 1)));
        final List<Block> blocks = fusion(9, 1);
        expect("slot per block: chaotic injector, 10 slots over 10 links",
            fusion != null && DistributionMode.distributeSlots(fusion, blocks));
        expect("slot per block: core holds the catalyst", blocks.get(0).contents().equals(Map.of("awakened", 1L)));
        expect("slot per block: injector 1 holds slot 2's diamond", blocks.get(1).contents().equals(Map.of("diamond", 1L)));
        expect("slot per block: injector 7 holds the egg", blocks.get(7).contents().equals(Map.of("egg", 1L)));
        expect("slot per block: 10 slots over 9 links is refused",
            fusion != null && !DistributionMode.distributeSlots(fusion, fusion(8, 1)));
    }

    /** Tag alternatives: a slot takes its encoded item first, else an allowed one, or a mix. */
    private static void inputPerBlockAlternatives() {
        final List<List<Input<String>>> alt = DistributionMode.splitBySlot(
            List.of(slot(1, "oak", "birch"), slot(1, "stick")), List.of(new Input<>("birch", 1), new Input<>("stick", 1)));
        expect("slot per block: an alternative fills its slot",
            alt != null && alt.get(0).equals(List.of(new Input<>("birch", 1L))));
        final List<List<Input<String>>> mixed = DistributionMode.splitBySlot(
            List.of(slot(4, "oak", "birch")), List.of(new Input<>("oak", 2), new Input<>("birch", 2)));
        expect("slot per block: a slot filled by a mix keeps both",
            mixed != null && mixed.get(0).equals(List.of(new Input<>("oak", 2L), new Input<>("birch", 2L))));
        expect("slot per block: a step that is not this pattern does not split", DistributionMode.splitBySlot(
            slots("a", "b"), List.of(new Input<>("a", 1), new Input<>("c", 1))) == null);
        expect("slot per block: leftovers do not split", DistributionMode.splitBySlot(
            slots("a"), List.of(new Input<>("a", 2))) == null);
    }

    private static void fillSpillsAcrossChests() {
        final List<Block> chests = List.of(new Block("c1", 1, 64), new Block("c2", 1, 64));
        expect("fill: 100 over two one-slot chests succeeds",
            DistributionMode.FILL_IN_ORDER.distribute(List.of(new Input<>("x", 100)), chests));
        expect("fill: 64 then 36", chests.get(0).contents().equals(Map.of("x", 64L))
            && chests.get(1).contents().equals(Map.of("x", 36L)));
    }

    private static void fillFailsWhenFull() {
        final Block full = new Block("full", 1, 1);
        full.insert("other", 1);
        full.usedThisCall[0] = false;
        expect("fill: a full only link refuses", !DistributionMode.FILL_IN_ORDER.distribute(
            List.of(new Input<>("x", 1)), List.of(full)));
    }

    private static void fewerItemsThanLinksIsFine() {
        final List<Block> blocks = fusion(8, 1);
        expect("one per block: 5 items over 9 links succeeds",
            DistributionMode.ONE_PER_BLOCK.distribute(fusionInputs(), blocks));
        expect("one per block: links 6-9 stay empty", blocks.get(5).contents().isEmpty() && blocks.get(8).contents().isEmpty());
    }

    private static void modeCycleAndIds() {
        expect("cycle wraps", DistributionMode.BATCH_PER_BLOCK.next() == DistributionMode.FILL_IN_ORDER);
        for (final DistributionMode mode : DistributionMode.values()) {
            expect("id round trip " + mode, DistributionMode.byId(mode.id()) == mode);
        }
        expect("unknown id falls back to fill", DistributionMode.byId("nonsense") == DistributionMode.FILL_IN_ORDER);
    }

    /** Fresh target per attempt, as the sink does: clears the block's per-call slot marks. */
    private static java.util.function.IntFunction<Block> fresh(final List<Block> blocks) {
        return k -> {
            final Block b = blocks.get(k);
            java.util.Arrays.fill(b.usedThisCall, false);
            return b;
        };
    }

    private static List<Input<String>> diamondAndIron() {
        return List.of(new Input<>("diamond", 1), new Input<>("iron", 1));
    }

    /** Step 1 whole into block 1, step 2 into block 2, step 3 back to block 1. */
    private static void batchRoundRobin() {
        final List<Block> chests = List.of(new Block("c1", 27, 64), new Block("c2", 27, 64));
        int next = 0;
        final int[] expected = {0, 1, 0};
        for (int step = 0; step < 3; step++) {
            final int chosen = DistributionMode.distributeBatch(diamondAndIron(), chests.size(), next, fresh(chests));
            expect("batch: step " + (step + 1) + " goes to block " + (expected[step] + 1), chosen == expected[step]);
            next = (chosen + 1) % chests.size();
        }
        expect("batch: block 1 got two whole steps", chests.get(0).contents().equals(Map.of("diamond", 2L, "iron", 2L)));
        expect("batch: block 2 got one whole step", chests.get(1).contents().equals(Map.of("diamond", 1L, "iron", 1L)));
    }

    /** A block that cannot take the WHOLE step is skipped, and keeps nothing from the attempt. */
    private static void batchSkipsAFullBlock() {
        final Block tight = new Block("one-slot", 1, 64);
        final Block roomy = new Block("roomy", 27, 64);
        final int chosen = DistributionMode.distributeBatch(diamondAndIron(), 2, 0, fresh(List.of(tight, roomy)));
        expect("batch: a one-slot block cannot take two item types, so block 2 gets the step", chosen == 1);
        expect("batch: block 2 holds the whole step", roomy.contents().equals(Map.of("diamond", 1L, "iron", 1L)));
    }

    private static void batchWaitsWhenNoBlockFits() {
        final List<Block> tiny = List.of(new Block("a", 1, 1), new Block("b", 1, 1));
        expect("batch: no block can take 2 items in 1 slot -> -1",
            DistributionMode.distributeBatch(diamondAndIron(), tiny.size(), 1, fresh(tiny)) == -1);
    }

    /** A name-only link is only ever link 1, and is left out of the blocks items go to. */
    private static void nameOnlyOnlyAsLinkOne() {
        final net.minecraft.core.BlockPos a = new net.minecraft.core.BlockPos(0, 0, 0);
        final net.minecraft.core.BlockPos b = new net.minecraft.core.BlockPos(1, 0, 0);
        final net.minecraft.core.Direction up = net.minecraft.core.Direction.UP;
        final com.wraithhawit.rsmbac.wireless.WirelessCardData first = new com.wraithhawit.rsmbac.wireless.WirelessCardData(
            java.util.Optional.empty(), List.of(new com.wraithhawit.rsmbac.wireless.WirelessCardData.Link(a, up, true),
                new com.wraithhawit.rsmbac.wireless.WirelessCardData.Link(b, up)), DistributionMode.FILL_IN_ORDER);
        expect("name-only link 1 is left out of delivery", first.deliveryLinks().size() == 1
            && first.deliveryLinks().get(0).pos().equals(b));
        expect("name-only link 1 is still the machine", first.machine() != null && first.machine().pos().equals(a));
        final com.wraithhawit.rsmbac.wireless.WirelessCardData later = new com.wraithhawit.rsmbac.wireless.WirelessCardData(
            java.util.Optional.empty(), List.of(new com.wraithhawit.rsmbac.wireless.WirelessCardData.Link(b, up),
                new com.wraithhawit.rsmbac.wireless.WirelessCardData.Link(a, up, true)), DistributionMode.FILL_IN_ORDER);
        expect("a name-only flag past link 1 is dropped", later.deliveryLinks().size() == 2
            && !later.links().get(1).nameOnly());
    }

    private static boolean expect(final String what, final boolean ok) {
        checks++;
        if (!ok) {
            failures++;
            System.out.println("FAILED " + what);
        }
        return ok;
    }
}
