package com.wraithhawit.rsmbac.test;

import java.util.List;
import java.util.Optional;

import com.refinedmods.refinedstorage.api.autocrafting.task.ExternalPatternSink;
import com.refinedmods.refinedstorage.api.core.Action;
import com.refinedmods.refinedstorage.api.resource.ResourceAmount;
import com.refinedmods.refinedstorage.common.api.RefinedStorageApi;
import com.refinedmods.refinedstorage.common.api.autocrafting.PlatformPatternProviderExternalPatternSink;
import com.refinedmods.refinedstorage.common.api.configurationcard.ConfigurationCardTarget;
import com.refinedmods.refinedstorage.common.autocrafting.ProcessingPatternState;
import com.refinedmods.refinedstorage.common.content.Blocks;
import com.refinedmods.refinedstorage.common.support.AbstractDirectionalBlock;
import com.refinedmods.refinedstorage.common.support.resource.ItemResource;
import com.wraithhawit.rsmbac.Config;
import com.wraithhawit.rsmbac.RSMBAC;
import com.wraithhawit.rsmbac.content.RsmcItems;
import com.wraithhawit.rsmbac.wireless.DistributionMode;
import com.wraithhawit.rsmbac.wireless.WirelessCardApi;
import com.wraithhawit.rsmbac.wireless.WirelessCardComponents;
import com.wraithhawit.rsmbac.wireless.WirelessCardData;
import com.wraithhawit.rsmbac.wireless.WirelessDeliveries;
import com.refinedmods.refinedstorage.common.support.resource.FluidResource;

import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.gametest.framework.GameTest;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.world.Container;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.block.Rotation;
import net.minecraft.world.level.block.state.BlockState;
import net.neoforged.neoforge.gametest.GameTestHolder;
import net.neoforged.neoforge.gametest.PrefixGameTestTemplate;

/**
 * The Wireless Autocrafting Card against Refined Storage's real autocrafter and RS's real composite
 * sink: each test asks RS's sink factory for the sink the autocrafter would get, exactly as the
 * autocrafter does, and pushes through it. Chests stand in for the linked machines.
 */
@GameTestHolder(RSMBAC.MODID)
@PrefixGameTestTemplate(false)
public final class WirelessCardGameTests {
    private static final BlockPos CRAFTER = new BlockPos(3, 1, 3);
    private static final BlockPos CHEST_A = new BlockPos(1, 1, 6);
    private static final BlockPos CHEST_B = new BlockPos(5, 1, 6);
    private static final BlockPos CHEST_C = new BlockPos(1, 1, 0);
    private static final BlockPos CHEST_D = new BlockPos(5, 1, 0);

    private WirelessCardGameTests() {
    }

    /** The autocrafter, its facing, and the sink RS would build for it. */
    private record Rig(BlockPos crafter, Direction facing, BlockPos facingPos, PlatformPatternProviderExternalPatternSink sink) {
    }

    private static Rig rig(final GameTestHelper helper, final boolean withCard, final DistributionMode mode,
                           final BlockPos... links) {
        final BlockState state = Blocks.INSTANCE.getAutocrafter().getDefault().defaultBlockState();
        helper.setBlock(CRAFTER, state);
        final Direction facing = AbstractDirectionalBlock.tryExtractDirection(state);
        final BlockPos crafterAbs = helper.absolutePos(CRAFTER);
        final BlockPos facingAbs = crafterAbs.relative(facing);
        for (final BlockPos link : links) {
            helper.setBlock(link, net.minecraft.world.level.block.Blocks.CHEST);
        }
        if (withCard) {
            WirelessCardData data = WirelessCardData.EMPTY.withMode(mode);
            for (final BlockPos link : links) {
                data = data.withLink(helper.getLevel().dimension(),
                    new WirelessCardData.Link(helper.absolutePos(link), Direction.UP));
            }
            final ItemStack card = new ItemStack(RsmcItems.WIRELESS_CARD.get());
            card.set(WirelessCardComponents.CARD.get(), data);
            final ConfigurationCardTarget target = (ConfigurationCardTarget) helper.getLevel().getBlockEntity(crafterAbs);
            if (target == null || !target.addUpgrade(card)) {
                throw new IllegalStateException("the autocrafter did not take the card");
            }
        }
        final PlatformPatternProviderExternalPatternSink sink = RefinedStorageApi.INSTANCE
            .getPatternProviderExternalPatternSinkFactory()
            .create(helper.getLevel(), facingAbs, facing.getOpposite());
        return new Rig(crafterAbs, facing, facingAbs, sink);
    }

    private static List<ResourceAmount> items(final Object... itemAndCount) {
        final java.util.ArrayList<ResourceAmount> list = new java.util.ArrayList<>();
        for (int i = 0; i < itemAndCount.length; i += 2) {
            list.add(new ResourceAmount(ItemResource.ofItemStack(new ItemStack((Item) itemAndCount[i])),
                ((Number) itemAndCount[i + 1]).longValue()));
        }
        return list;
    }

    private static int count(final GameTestHelper helper, final BlockPos chest, final Item item) {
        final Container container = (Container) helper.getBlockEntity(chest);
        int n = 0;
        for (int i = 0; i < container.getContainerSize(); i++) {
            if (container.getItem(i).is(item)) {
                n += container.getItem(i).getCount();
            }
        }
        return n;
    }

    private static boolean push(final GameTestHelper helper, final Rig rig, final List<ResourceAmount> inputs,
                                final ExternalPatternSink.Result expected) {
        final ExternalPatternSink.Result simulated = rig.sink().accept(inputs, Action.SIMULATE);
        if (simulated != expected) {
            helper.fail("simulate gave " + simulated + ", expected " + expected);
            return false;
        }
        if (simulated == ExternalPatternSink.Result.ACCEPTED) {
            final ExternalPatternSink.Result executed = rig.sink().accept(inputs, Action.EXECUTE);
            if (executed != ExternalPatternSink.Result.ACCEPTED) {
                helper.fail("execute gave " + executed + " after an accepted simulate");
                return false;
            }
        }
        return true;
    }

    /** Every delivery the card reports through {@link WirelessCardApi#addDeliveryListener}; tests filter by position. */
    private static final java.util.List<BlockPos> HEARD = new java.util.concurrent.CopyOnWriteArrayList<>();
    private static volatile boolean listening;

    private static java.util.List<BlockPos> heard(final BlockPos... watched) {
        if (!listening) {
            listening = true;
            WirelessCardApi.addDeliveryListener((level, pos) -> HEARD.add(pos.immutable()));
        }
        final java.util.List<BlockPos> mine = new java.util.ArrayList<>();
        for (final BlockPos pos : HEARD) {
            if (java.util.Arrays.asList(watched).contains(pos)) {
                mine.add(pos);
            }
        }
        HEARD.removeAll(mine);
        return mine;
    }

    @GameTest(template = "empty8", timeoutTicks = 40)
    public static void deliveriesAreReportedForTheLinksThatGotItems(final GameTestHelper helper) {
        final Rig rig = rig(helper, true, DistributionMode.BATCH_PER_BLOCK, CHEST_A, CHEST_B);
        final BlockPos a = helper.absolutePos(CHEST_A);
        final BlockPos b = helper.absolutePos(CHEST_B);
        heard(a, b);
        if (!push(helper, rig, items(Items.IRON_INGOT, 2), ExternalPatternSink.Result.ACCEPTED)) {
            return;
        }
        final java.util.List<BlockPos> first = heard(a, b);
        if (!push(helper, rig, items(Items.IRON_INGOT, 2), ExternalPatternSink.Result.ACCEPTED)) {
            return;
        }
        final java.util.List<BlockPos> second = heard(a, b);
        // A simulate alone must report nothing: only a delivery that happened counts.
        rig.sink().accept(items(Items.IRON_INGOT, 2), Action.SIMULATE);
        final java.util.List<BlockPos> simulated = heard(a, b);
        if (!first.equals(java.util.List.of(a)) || !second.equals(java.util.List.of(b)) || !simulated.isEmpty()) {
            helper.fail("expected [A] then [B] and nothing for a simulate; got " + first + ", " + second + ", "
                + simulated);
            return;
        }
        helper.succeed();
    }

    @GameTest(template = "empty8", timeoutTicks = 40)
    public static void hasCardTellsCardedAutocraftersApart(final GameTestHelper helper) {
        final Rig carded = rig(helper, true, DistributionMode.FILL_IN_ORDER, CHEST_A);
        if (!WirelessCardApi.hasCard(helper.getLevel().getBlockEntity(carded.crafter()))) {
            helper.fail("hasCard missed the card");
            return;
        }
        helper.setBlock(CRAFTER, net.minecraft.world.level.block.Blocks.AIR);
        final Rig plain = rig(helper, false, DistributionMode.FILL_IN_ORDER, CHEST_A);
        if (WirelessCardApi.hasCard(helper.getLevel().getBlockEntity(plain.crafter()))) {
            helper.fail("hasCard saw a card in a plain autocrafter");
            return;
        }
        helper.succeed();
    }

    @GameTest(template = "empty8", timeoutTicks = 40)
    public static void onePerBlockPutsTheCatalystInTheFirstLink(final GameTestHelper helper) {
        final Rig rig = rig(helper, true, DistributionMode.ONE_PER_BLOCK, CHEST_A, CHEST_B);
        if (!push(helper, rig, items(Items.DIAMOND, 1, Items.IRON_INGOT, 1), ExternalPatternSink.Result.ACCEPTED)) {
            return;
        }
        if (count(helper, CHEST_A, Items.DIAMOND) != 1 || count(helper, CHEST_A, Items.IRON_INGOT) != 0
            || count(helper, CHEST_B, Items.IRON_INGOT) != 1) {
            helper.fail("expected diamond in A and iron in B");
            return;
        }
        if (rig.sink().isEmpty()) {
            helper.fail("isEmpty said empty with items in the linked chests");
            return;
        }
        helper.succeed();
    }

    @GameTest(template = "empty8", timeoutTicks = 40)
    public static void fillInOrderSpillsToTheNextLink(final GameTestHelper helper) {
        final Rig rig = rig(helper, true, DistributionMode.FILL_IN_ORDER, CHEST_A, CHEST_B);
        // Fill A to one free slot first: 26 slots of cobblestone.
        final Container a = (Container) helper.getBlockEntity(CHEST_A);
        for (int i = 0; i < 26; i++) {
            a.setItem(i, new ItemStack(Items.COBBLESTONE, 64));
        }
        if (!push(helper, rig, items(Items.IRON_INGOT, 100), ExternalPatternSink.Result.ACCEPTED)) {
            return;
        }
        if (count(helper, CHEST_A, Items.IRON_INGOT) != 64 || count(helper, CHEST_B, Items.IRON_INGOT) != 36) {
            helper.fail("expected 64 in A, 36 in B; got " + count(helper, CHEST_A, Items.IRON_INGOT) + " and "
                + count(helper, CHEST_B, Items.IRON_INGOT));
            return;
        }
        helper.succeed();
    }

    @GameTest(template = "empty8", timeoutTicks = 40)
    public static void withoutACardTheSinkIsInert(final GameTestHelper helper) {
        final Rig rig = rig(helper, false, DistributionMode.FILL_IN_ORDER, CHEST_A);
        // Facing air, no card: every child skips, so the composite skips and RS waits.
        if (!push(helper, rig, items(Items.IRON_INGOT, 1), ExternalPatternSink.Result.SKIPPED)) {
            return;
        }
        if (count(helper, CHEST_A, Items.IRON_INGOT) != 0 || !rig.sink().isEmpty()) {
            helper.fail("a card-less autocrafter delivered wirelessly or reported busy");
            return;
        }
        helper.succeed();
    }

    @GameTest(template = "empty8", timeoutTicks = 40)
    public static void facingAnInventoryIsRefused(final GameTestHelper helper) {
        final Rig rig = rig(helper, true, DistributionMode.FILL_IN_ORDER, CHEST_A);
        helper.getLevel().setBlockAndUpdate(rig.facingPos(), net.minecraft.world.level.block.Blocks.CHEST.defaultBlockState());
        if (!push(helper, rig, items(Items.IRON_INGOT, 1), ExternalPatternSink.Result.REJECTED)) {
            return;
        }
        final Container faced = (Container) helper.getLevel().getBlockEntity(rig.facingPos());
        if (count(helper, CHEST_A, Items.IRON_INGOT) != 0 || (faced != null && !faced.isEmpty())) {
            helper.fail("a refused simulate still moved items");
            return;
        }
        helper.succeed();
    }

    @GameTest(template = "empty8", timeoutTicks = 40)
    public static void aLinkWithoutAnInventoryIsRefused(final GameTestHelper helper) {
        final Rig rig = rig(helper, true, DistributionMode.FILL_IN_ORDER, CHEST_A, CHEST_B);
        helper.setBlock(CHEST_B, net.minecraft.world.level.block.Blocks.STONE);
        if (!push(helper, rig, items(Items.IRON_INGOT, 1), ExternalPatternSink.Result.REJECTED)) {
            return;
        }
        if (count(helper, CHEST_A, Items.IRON_INGOT) != 0) {
            helper.fail("delivered to A although link B is broken");
            return;
        }
        helper.succeed();
    }

    @GameTest(template = "empty8", timeoutTicks = 40)
    public static void aLinkOutOfRangeIsRefused(final GameTestHelper helper) {
        final int before = Config.wirelessCardRange;
        try {
            Config.wirelessCardRange = 2;
            final Rig rig = rig(helper, true, DistributionMode.FILL_IN_ORDER, CHEST_A);
            if (!push(helper, rig, items(Items.IRON_INGOT, 1), ExternalPatternSink.Result.REJECTED)) {
                return;
            }
        } finally {
            Config.wirelessCardRange = before;
        }
        helper.succeed();
    }

    @GameTest(template = "empty8", timeoutTicks = 40)
    public static void tooManyItemsForOnePerBlockIsRefused(final GameTestHelper helper) {
        final Rig rig = rig(helper, true, DistributionMode.ONE_PER_BLOCK, CHEST_A, CHEST_B);
        if (!push(helper, rig, items(Items.IRON_INGOT, 3), ExternalPatternSink.Result.REJECTED)) {
            return;
        }
        helper.succeed();
    }

    @GameTest(template = "empty8", timeoutTicks = 40)
    public static void executeWithoutASimulateStillDelivers(final GameTestHelper helper) {
        final Rig rig = rig(helper, true, DistributionMode.FILL_IN_ORDER, CHEST_A);
        if (rig.sink().accept(items(Items.IRON_INGOT, 5), Action.EXECUTE) != ExternalPatternSink.Result.ACCEPTED
            || count(helper, CHEST_A, Items.IRON_INGOT) != 5) {
            helper.fail("an execute with no simulate before it did not deliver");
            return;
        }
        helper.succeed();
    }

    @GameTest(template = "empty8", timeoutTicks = 40)
    public static void twoAutocraftersFacingOneBlockAreRefused(final GameTestHelper helper) {
        final Rig rig = rig(helper, true, DistributionMode.FILL_IN_ORDER, CHEST_A);
        BlockState other = Blocks.INSTANCE.getAutocrafter().getDefault().defaultBlockState();
        for (int i = 0; i < 24 && AbstractDirectionalBlock.tryExtractDirection(other) != rig.facing().getOpposite(); i++) {
            other = other.rotate(Rotation.CLOCKWISE_90);
        }
        if (AbstractDirectionalBlock.tryExtractDirection(other) != rig.facing().getOpposite()) {
            helper.fail("could not turn an autocrafter to face " + rig.facing().getOpposite());
            return;
        }
        helper.getLevel().setBlockAndUpdate(rig.facingPos().relative(rig.facing()), other);
        if (!push(helper, rig, items(Items.IRON_INGOT, 1), ExternalPatternSink.Result.REJECTED)) {
            return;
        }
        helper.succeed();
    }

    @GameTest(template = "empty8", timeoutTicks = 40)
    public static void theCardSurvivesASaveRoundTrip(final GameTestHelper helper) {
        final WirelessCardData data = WirelessCardData.EMPTY.withMode(DistributionMode.INPUT_PER_BLOCK)
            .withLink(helper.getLevel().dimension(), new WirelessCardData.Link(new BlockPos(1, 2, 3), Direction.EAST));
        final ItemStack card = new ItemStack(RsmcItems.WIRELESS_CARD.get());
        card.set(WirelessCardComponents.CARD.get(), data);
        final net.minecraft.nbt.Tag saved = card.save(helper.getLevel().registryAccess());
        final ItemStack loaded = ItemStack.parse(helper.getLevel().registryAccess(), saved).orElse(ItemStack.EMPTY);
        final WirelessCardData back = loaded.get(WirelessCardComponents.CARD.get());
        if (!data.equals(back)) {
            helper.fail("card data changed across save/load: " + data + " -> " + back);
            return;
        }
        if (back.dimension().equals(Optional.empty())) {
            helper.fail("dimension was lost");
            return;
        }
        helper.succeed();
    }

    /** Turns a directional RS block's default state until it faces {@code want}, or null. */
    private static BlockState facing(final BlockState start, final Direction want) {
        BlockState state = start;
        for (int i = 0; i < 24; i++) {
            if (AbstractDirectionalBlock.tryExtractDirection(state) == want) {
                return state;
            }
            state = state.rotate(Rotation.CLOCKWISE_90);
        }
        return null;
    }

    /** RS has already taken the inputs once a simulate is accepted, so the execute must deliver. */
    @GameTest(template = "empty8", timeoutTicks = 40)
    public static void theSimulatedPlanIsDeliveredEvenIfTheCardIsGone(final GameTestHelper helper) {
        final Rig rig = rig(helper, true, DistributionMode.FILL_IN_ORDER, CHEST_A);
        final List<ResourceAmount> inputs = items(Items.IRON_INGOT, 3);
        if (rig.sink().accept(inputs, Action.SIMULATE) != ExternalPatternSink.Result.ACCEPTED) {
            helper.fail("simulate refused");
            return;
        }
        // A fresh autocrafter in the same place: no card any more.
        helper.setBlock(CRAFTER, net.minecraft.world.level.block.Blocks.AIR);
        helper.setBlock(CRAFTER, Blocks.INSTANCE.getAutocrafter().getDefault().defaultBlockState());
        if (rig.sink().accept(inputs, Action.EXECUTE) != ExternalPatternSink.Result.ACCEPTED
            || count(helper, CHEST_A, Items.IRON_INGOT) != 3) {
            helper.fail("the accepted plan was not delivered after the card disappeared");
            return;
        }
        helper.succeed();
    }

    /** An importer pointed at the same block is not a second autocrafter. */
    @GameTest(template = "empty8", timeoutTicks = 40)
    public static void anImporterFacingTheSameBlockDoesNotBlockTheCard(final GameTestHelper helper) {
        final Rig rig = rig(helper, true, DistributionMode.FILL_IN_ORDER, CHEST_A);
        final BlockState importer = facing(Blocks.INSTANCE.getImporter().getDefault().defaultBlockState(),
            rig.facing().getOpposite());
        if (importer == null) {
            helper.fail("could not turn an importer");
            return;
        }
        helper.getLevel().setBlockAndUpdate(rig.facingPos().relative(rig.facing()), importer);
        if (!push(helper, rig, items(Items.IRON_INGOT, 2), ExternalPatternSink.Result.ACCEPTED)) {
            return;
        }
        if (count(helper, CHEST_A, Items.IRON_INGOT) != 2) {
            helper.fail("not delivered");
            return;
        }
        helper.succeed();
    }

    /** A fluid-only step reaches the card and is refused; without a card it is untouched. */
    @GameTest(template = "empty8", timeoutTicks = 40)
    public static void aFluidStepIsRefusedWithACard(final GameTestHelper helper) {
        final Rig rig = rig(helper, true, DistributionMode.FILL_IN_ORDER, CHEST_A);
        final List<ResourceAmount> water = List.of(new ResourceAmount(
            new FluidResource(net.minecraft.world.level.material.Fluids.WATER), 1000));
        if (!push(helper, rig, water, ExternalPatternSink.Result.REJECTED)) {
            return;
        }
        helper.succeed();
    }

    /** Owed items survive a save and load, then arrive on retry, and nothing stays owed. */
    @GameTest(template = "empty8", timeoutTicks = 40)
    public static void owedItemsSurviveASaveAndArrive(final GameTestHelper helper) {
        helper.setBlock(CHEST_A, net.minecraft.world.level.block.Blocks.CHEST);
        final BlockPos crafter = helper.absolutePos(CRAFTER);
        final WirelessDeliveries before = new WirelessDeliveries();
        final ItemStack named = new ItemStack(Items.IRON_INGOT, 5);
        named.set(net.minecraft.core.component.DataComponents.CUSTOM_NAME,
            net.minecraft.network.chat.Component.literal("owed"));
        before.add(crafter, new WirelessCardData.Link(helper.absolutePos(CHEST_A), Direction.UP), named,
            helper.getLevel().getGameTime());
        final net.minecraft.nbt.CompoundTag tag =
            before.save(new net.minecraft.nbt.CompoundTag(), helper.getLevel().registryAccess());
        final WirelessDeliveries after = WirelessDeliveries.reload(tag, helper.getLevel().registryAccess());
        if (after.pendingCount() != 5 || !after.hasPending(crafter)) {
            helper.fail("expected 5 owed after reload, got " + after.pendingCount());
            return;
        }
        after.retryNow(helper.getLevel());
        final Container chest = (Container) helper.getBlockEntity(CHEST_A);
        if (after.pendingCount() != 0 || count(helper, CHEST_A, Items.IRON_INGOT) != 5
            || !chest.getItem(0).has(net.minecraft.core.component.DataComponents.CUSTOM_NAME)) {
            helper.fail("retry did not deliver exactly the owed, named stack");
            return;
        }
        helper.succeed();
    }

    /**
     * The handoff the save test skips: a link that fills up between SIMULATE and EXECUTE. RS has
     * already taken the inputs, so what the link cannot take must be owed (not voided, not doubled),
     * then arrive once there is room -- even with the card gone -- and a later retry changes nothing.
     */
    @GameTest(template = "empty8", timeoutTicks = 40)
    public static void aLinkThatFillsBeforeExecuteIsOwedTheRest(final GameTestHelper helper) {
        final Rig rig = rig(helper, true, DistributionMode.FILL_IN_ORDER, CHEST_A);
        final Container chest = (Container) helper.getBlockEntity(CHEST_A);
        final ItemStack named = new ItemStack(Items.IRON_INGOT, 1);
        named.set(net.minecraft.core.component.DataComponents.CUSTOM_NAME,
            net.minecraft.network.chat.Component.literal("owed"));
        // Room for exactly 5 named ingots: slot 0 holds 59 of them, every other slot is full of dirt.
        chest.setItem(0, named.copyWithCount(59));
        for (int i = 1; i < chest.getContainerSize(); i++) {
            chest.setItem(i, new ItemStack(Items.DIRT, 64));
        }
        final List<ResourceAmount> inputs = List.of(new ResourceAmount(ItemResource.ofItemStack(named), 5));
        if (rig.sink().accept(inputs, Action.SIMULATE) != ExternalPatternSink.Result.ACCEPTED) {
            helper.fail("simulate refused 5 named ingots with room for 5");
            return;
        }
        // Something else fills three of those five spaces before the EXECUTE.
        chest.setItem(0, named.copyWithCount(62));
        if (rig.sink().accept(inputs, Action.EXECUTE) != ExternalPatternSink.Result.ACCEPTED) {
            helper.fail("execute refused after an accepted simulate (RS would void the inputs)");
            return;
        }
        final WirelessDeliveries queue = WirelessDeliveries.get(helper.getLevel());
        final int owed = queue.pendingCount(rig.crafter());
        if (chest.getItem(0).getCount() != 64 || owed != 3) {
            helper.fail("after execute: slot 0 has " + chest.getItem(0).getCount() + " (want 64), owed " + owed
                + " (want 3)");
            return;
        }
        // The card goes away; three spaces free up; two retries.
        helper.setBlock(CRAFTER, net.minecraft.world.level.block.Blocks.AIR);
        chest.setItem(0, named.copyWithCount(61));
        queue.retryNow(helper.getLevel());
        final int afterFirst = chest.getItem(0).getCount();
        final int owedAfterFirst = queue.pendingCount(rig.crafter());
        queue.retryNow(helper.getLevel());
        final int afterSecond = chest.getItem(0).getCount();
        if (afterFirst != 64 || owedAfterFirst != 0 || afterSecond != 64 || queue.pendingCount(rig.crafter()) != 0
            || !chest.getItem(0).has(net.minecraft.core.component.DataComponents.CUSTOM_NAME)
            || count(helper, CHEST_A, Items.IRON_INGOT) != 64) {
            helper.fail("retries: slot 0 " + afterFirst + " then " + afterSecond + " (want 64, 64), owed "
                + owedAfterFirst + " then " + queue.pendingCount(rig.crafter()) + " (want 0, 0)");
            return;
        }
        helper.succeed();
    }

    /** One batch per block: the first step goes whole into A, the second whole into B, then A again. */
    @GameTest(template = "empty8", timeoutTicks = 40)
    public static void batchPerBlockCyclesThroughTheLinks(final GameTestHelper helper) {
        final Rig rig = rig(helper, true, DistributionMode.BATCH_PER_BLOCK, CHEST_A, CHEST_B);
        for (int step = 0; step < 3; step++) {
            if (!push(helper, rig, items(Items.DIAMOND, 1, Items.IRON_INGOT, 1), ExternalPatternSink.Result.ACCEPTED)) {
                return;
            }
        }
        if (count(helper, CHEST_A, Items.DIAMOND) != 2 || count(helper, CHEST_A, Items.IRON_INGOT) != 2
            || count(helper, CHEST_B, Items.DIAMOND) != 1 || count(helper, CHEST_B, Items.IRON_INGOT) != 1) {
            helper.fail("expected A = 2 whole steps, B = 1; got A " + count(helper, CHEST_A, Items.DIAMOND) + "d/"
                + count(helper, CHEST_A, Items.IRON_INGOT) + "i, B " + count(helper, CHEST_B, Items.DIAMOND) + "d/"
                + count(helper, CHEST_B, Items.IRON_INGOT) + "i");
            return;
        }
        helper.succeed();
    }

    /** Puts a processing pattern with these one-item slots (in this order) into the rig's autocrafter. */
    private static void encode(final GameTestHelper helper, final Rig rig, final Item... slots) {
        final ItemStack pattern = com.refinedmods.refinedstorage.common.autocrafting.patterngrid.PatternGridBlockEntity
            .createPatternStack(com.refinedmods.refinedstorage.common.autocrafting.patterngrid.PatternType.PROCESSING);
        final java.util.List<Optional<ProcessingPatternState.ProcessingIngredient>> ingredients = new java.util.ArrayList<>();
        for (final Item item : slots) {
            ingredients.add(Optional.of(new ProcessingPatternState.ProcessingIngredient(
                new ResourceAmount(ItemResource.ofItemStack(new ItemStack(item)), 1), List.of())));
        }
        ingredients.add(Optional.empty());
        pattern.set(com.refinedmods.refinedstorage.common.content.DataComponents.INSTANCE.getProcessingPatternState(),
            new ProcessingPatternState(ingredients, List.of(Optional.of(
                new ResourceAmount(ItemResource.ofItemStack(new ItemStack(Items.EMERALD)), 1)))));
        final net.minecraft.nbt.CompoundTag patterns = new net.minecraft.nbt.CompoundTag();
        patterns.put("i0", pattern.save(helper.getLevel().registryAccess()));
        final net.minecraft.nbt.CompoundTag tag = new net.minecraft.nbt.CompoundTag();
        tag.put("patterns", patterns);
        helper.getLevel().getBlockEntity(rig.crafter()).loadCustomOnly(tag, helper.getLevel().registryAccess());
    }

    /**
     * Pattern slot N to block N: RS hands over diamond x2, iron, gold merged; the card reads the encoded
     * slots (diamond, iron, diamond, gold) and sends one per chest in that order.
     */
    @GameTest(template = "empty8", timeoutTicks = 40)
    public static void patternSlotNGoesToBlockN(final GameTestHelper helper) {
        final Rig rig = rig(helper, true, DistributionMode.INPUT_PER_BLOCK, CHEST_A, CHEST_B, CHEST_C, CHEST_D);
        encode(helper, rig, Items.DIAMOND, Items.IRON_INGOT, Items.DIAMOND, Items.GOLD_INGOT);
        if (!push(helper, rig, items(Items.DIAMOND, 2, Items.IRON_INGOT, 1, Items.GOLD_INGOT, 1),
            ExternalPatternSink.Result.ACCEPTED)) {
            return;
        }
        if (count(helper, CHEST_A, Items.DIAMOND) != 1 || count(helper, CHEST_B, Items.IRON_INGOT) != 1
            || count(helper, CHEST_C, Items.DIAMOND) != 1 || count(helper, CHEST_D, Items.GOLD_INGOT) != 1
            || count(helper, CHEST_B, Items.DIAMOND) != 0) {
            helper.fail("expected A diamond, B iron, C diamond, D gold; got A " + count(helper, CHEST_A, Items.DIAMOND)
                + "d, B " + count(helper, CHEST_B, Items.IRON_INGOT) + "i/" + count(helper, CHEST_B, Items.DIAMOND)
                + "d, C " + count(helper, CHEST_C, Items.DIAMOND) + "d, D " + count(helper, CHEST_D, Items.GOLD_INGOT) + "g");
            return;
        }
        helper.succeed();
    }

    /** No pattern in the autocrafter matches the step: slot order is unknown, so nothing is sent. */
    @GameTest(template = "empty8", timeoutTicks = 40)
    public static void patternSlotModeWithoutItsPatternIsRefused(final GameTestHelper helper) {
        final Rig rig = rig(helper, true, DistributionMode.INPUT_PER_BLOCK, CHEST_A, CHEST_B);
        if (!push(helper, rig, items(Items.DIAMOND, 1, Items.IRON_INGOT, 1), ExternalPatternSink.Result.REJECTED)) {
            return;
        }
        helper.succeed();
    }

    /**
     * A multiblock controller as link 1 (a bell stands in: a block entity without an inventory): it is
     * name-only, gets nothing, and is what {@code WirelessCardApi.machine} reports; the chest after it
     * takes the whole step.
     */
    @GameTest(template = "empty8", timeoutTicks = 40)
    public static void aNameOnlyMachineLinkNamesButGetsNothing(final GameTestHelper helper) {
        final Rig rig = rig(helper, false, DistributionMode.FILL_IN_ORDER, CHEST_A);
        final BlockPos bell = new BlockPos(5, 1, 0);
        helper.setBlock(bell, net.minecraft.world.level.block.Blocks.BELL);
        final WirelessCardData data = WirelessCardData.EMPTY
            .withLink(helper.getLevel().dimension(), new WirelessCardData.Link(helper.absolutePos(bell), Direction.UP, true))
            .withLink(helper.getLevel().dimension(), new WirelessCardData.Link(helper.absolutePos(CHEST_A), Direction.UP));
        final ItemStack card = new ItemStack(RsmcItems.WIRELESS_CARD.get());
        card.set(WirelessCardComponents.CARD.get(), data);
        final net.minecraft.world.level.block.entity.BlockEntity crafter = helper.getLevel().getBlockEntity(rig.crafter());
        if (!((ConfigurationCardTarget) crafter).addUpgrade(card)) {
            helper.fail("the autocrafter did not take the card");
            return;
        }
        final net.minecraft.world.level.block.entity.BlockEntity machine =
            com.wraithhawit.rsmbac.wireless.WirelessCardApi.machine(crafter);
        if (machine == null || !machine.getBlockPos().equals(helper.absolutePos(bell))) {
            helper.fail("WirelessCardApi.machine gave " + machine + ", expected the bell at link 1");
            return;
        }
        if (!push(helper, rig, items(Items.IRON_INGOT, 3), ExternalPatternSink.Result.ACCEPTED)) {
            return;
        }
        if (count(helper, CHEST_A, Items.IRON_INGOT) != 3) {
            helper.fail("the chest after the name-only link got " + count(helper, CHEST_A, Items.IRON_INGOT) + ", not 3");
            return;
        }
        final ItemStack saved = ItemStack.parse(helper.getLevel().registryAccess(),
            card.save(helper.getLevel().registryAccess())).orElse(ItemStack.EMPTY);
        final WirelessCardData back = saved.get(WirelessCardComponents.CARD.get());
        if (back == null || !back.links().get(0).nameOnly() || back.links().get(1).nameOnly()) {
            helper.fail("name-only did not survive a save: " + back);
            return;
        }
        helper.succeed();
    }

    /** Without a card the API reports nothing, so callers keep the stock connected machine. */
    @GameTest(template = "empty8", timeoutTicks = 40)
    public static void withoutACardTheApiReportsNoMachine(final GameTestHelper helper) {
        final Rig rig = rig(helper, false, DistributionMode.FILL_IN_ORDER);
        if (com.wraithhawit.rsmbac.wireless.WirelessCardApi.machine(helper.getLevel().getBlockEntity(rig.crafter())) != null) {
            helper.fail("an autocrafter without a card reported a machine");
            return;
        }
        helper.succeed();
    }
}
