package com.wraithhawit.rsmbac.test;

import java.util.ArrayList;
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
import com.wraithhawit.rsmbac.RSMBAC;
import com.wraithhawit.rsmbac.content.RsmcItems;
import com.wraithhawit.rsmbac.wireless.DistributionMode;
import com.wraithhawit.rsmbac.wireless.WirelessCardComponents;
import com.wraithhawit.rsmbac.wireless.WirelessCardData;
import com.wraithhawit.rsmbac.wireless.WirelessDeliveries;

import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.core.component.DataComponents;
import net.minecraft.gametest.framework.GameTest;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.network.chat.Component;
import net.minecraft.world.Container;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.InteractionResult;
import net.minecraft.world.entity.item.ItemEntity;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.item.context.UseOnContext;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.BlockHitResult;
import net.minecraft.world.phys.Vec3;
import net.neoforged.neoforge.common.util.FakePlayer;
import net.neoforged.neoforge.common.util.FakePlayerFactory;
import net.neoforged.neoforge.gametest.GameTestHolder;
import net.neoforged.neoforge.gametest.PrefixGameTestTemplate;

/**
 * Pre-release tests for the Wireless Autocrafting Card (2026-12-05): the gaps the first suite left,
 * run in the bare runtime (NeoForge + Refined Storage + rsmbac only).
 */
@GameTestHolder(RSMBAC.MODID)
@PrefixGameTestTemplate(false)
public final class WirelessCardReleaseGameTests {
    private static final BlockPos CRAFTER = new BlockPos(3, 1, 3);
    private static final BlockPos CHEST_A = new BlockPos(1, 1, 6);
    private static final BlockPos CHEST_B = new BlockPos(5, 1, 6);

    private WirelessCardReleaseGameTests() {
    }

    private record Rig(BlockPos crafter, PlatformPatternProviderExternalPatternSink sink) {
    }

    private static Rig rig(final GameTestHelper helper, final WirelessCardData data, final BlockPos... chests) {
        final BlockState state = Blocks.INSTANCE.getAutocrafter().getDefault().defaultBlockState();
        helper.setBlock(CRAFTER, state);
        final Direction facing = AbstractDirectionalBlock.tryExtractDirection(state);
        final BlockPos crafterAbs = helper.absolutePos(CRAFTER);
        for (final BlockPos chest : chests) {
            helper.setBlock(chest, net.minecraft.world.level.block.Blocks.CHEST);
        }
        if (data != null) {
            final ItemStack card = new ItemStack(RsmcItems.WIRELESS_CARD.get());
            card.set(WirelessCardComponents.CARD.get(), data);
            if (!((ConfigurationCardTarget) helper.getLevel().getBlockEntity(crafterAbs)).addUpgrade(card)) {
                throw new IllegalStateException("the autocrafter did not take the card");
            }
        }
        return new Rig(crafterAbs, RefinedStorageApi.INSTANCE.getPatternProviderExternalPatternSinkFactory()
            .create(helper.getLevel(), crafterAbs.relative(facing), facing.getOpposite()));
    }

    private static WirelessCardData card(final GameTestHelper helper, final DistributionMode mode,
                                         final BlockPos... links) {
        WirelessCardData data = WirelessCardData.EMPTY.withMode(mode);
        for (final BlockPos link : links) {
            data = data.withLink(helper.getLevel().dimension(),
                new WirelessCardData.Link(helper.absolutePos(link), Direction.UP));
        }
        return data;
    }

    private static List<ResourceAmount> stacks(final ItemStack... stacks) {
        final List<ResourceAmount> list = new ArrayList<>();
        for (final ItemStack stack : stacks) {
            list.add(new ResourceAmount(ItemResource.ofItemStack(stack), stack.getCount()));
        }
        return list;
    }

    private static int count(final GameTestHelper helper, final BlockPos chest, final net.minecraft.world.item.Item item) {
        final Container container = (Container) helper.getBlockEntity(chest);
        int n = 0;
        for (int i = 0; i < container.getContainerSize(); i++) {
            if (container.getItem(i).is(item)) {
                n += container.getItem(i).getCount();
            }
        }
        return n;
    }

    /** Fills every slot but the first with stone and leaves room for exactly {@code room} dirt in slot 0. */
    private static void roomFor(final GameTestHelper helper, final BlockPos chest, final int room) {
        final Container container = (Container) helper.getBlockEntity(chest);
        container.setItem(0, new ItemStack(Items.DIRT, 64 - room));
        for (int i = 1; i < container.getContainerSize(); i++) {
            container.setItem(i, new ItemStack(Items.STONE, 64));
        }
    }

    /**
     * Speed upgrades: RS runs several simulate/execute pairs in one tick. After the first step fills a
     * one-item link (a fusion injector), the second step's simulate must see it full and refuse, so
     * nothing is sent twice and nothing is owed; once the "machine" consumes, the next step goes.
     */
    @GameTest(template = "empty8", timeoutTicks = 40)
    public static void aSecondStepInTheSameTickWaitsForAFullOneItemLink(final GameTestHelper helper) {
        final Rig rig = rig(helper, card(helper, DistributionMode.ONE_PER_BLOCK, CHEST_A, CHEST_B), CHEST_A, CHEST_B);
        roomFor(helper, CHEST_A, 1);
        roomFor(helper, CHEST_B, 1);
        final List<ResourceAmount> step = stacks(new ItemStack(Items.DIRT, 2));
        if (rig.sink().accept(step, Action.SIMULATE) != ExternalPatternSink.Result.ACCEPTED
            || rig.sink().accept(step, Action.EXECUTE) != ExternalPatternSink.Result.ACCEPTED) {
            helper.fail("the first step was not accepted");
            return;
        }
        for (int extra = 0; extra < 3; extra++) {
            if (rig.sink().accept(step, Action.SIMULATE) != ExternalPatternSink.Result.REJECTED) {
                helper.fail("step " + (extra + 2) + " in the same tick was accepted with both links full");
                return;
            }
        }
        if (count(helper, CHEST_A, Items.DIRT) != 64 || count(helper, CHEST_B, Items.DIRT) != 64
            || WirelessDeliveries.get(helper.getLevel()).pendingCount(rig.crafter()) != 0) {
            helper.fail("after one step: A " + count(helper, CHEST_A, Items.DIRT) + " B " + count(helper, CHEST_B, Items.DIRT)
                + " (want 64/64), owed " + WirelessDeliveries.get(helper.getLevel()).pendingCount(rig.crafter()));
            return;
        }
        roomFor(helper, CHEST_A, 1);
        roomFor(helper, CHEST_B, 1);
        if (rig.sink().accept(step, Action.SIMULATE) != ExternalPatternSink.Result.ACCEPTED
            || rig.sink().accept(step, Action.EXECUTE) != ExternalPatternSink.Result.ACCEPTED) {
            helper.fail("the step after the links emptied was not accepted");
            return;
        }
        helper.succeed();
    }

    /** The same for pattern slot N to block N and fill in link order: a full link holds the next step back. */
    @GameTest(template = "empty8", timeoutTicks = 40)
    public static void fillInOrderRefusesAStepThatNoLongerFitsInTheSameTick(final GameTestHelper helper) {
        final Rig rig = rig(helper, card(helper, DistributionMode.FILL_IN_ORDER, CHEST_A, CHEST_B), CHEST_A, CHEST_B);
        roomFor(helper, CHEST_A, 3);
        roomFor(helper, CHEST_B, 3);
        final List<ResourceAmount> step = stacks(new ItemStack(Items.DIRT, 4));
        int accepted = 0;
        for (int i = 0; i < 4; i++) {
            if (rig.sink().accept(step, Action.SIMULATE) == ExternalPatternSink.Result.ACCEPTED) {
                rig.sink().accept(step, Action.EXECUTE);
                accepted++;
            }
        }
        final int a = count(helper, CHEST_A, Items.DIRT);
        final int b = count(helper, CHEST_B, Items.DIRT);
        final int owed = WirelessDeliveries.get(helper.getLevel()).pendingCount(rig.crafter());
        // 6 spaces, 4 per step: one step fits, the second must wait.
        if (accepted != 1 || a + b - (61 + 61) != 4 || owed != 0) {
            helper.fail("accepted " + accepted + " steps (want 1), delivered " + (a + b - 122) + " (want 4), owed " + owed);
            return;
        }
        helper.succeed();
    }

    /**
     * Owed items whose linked block has gone are dropped at that block once, after a minute, and are
     * no longer owed; another minute later nothing more has appeared (no second drop).
     */
    @GameTest(template = "empty8", timeoutTicks = 2700)
    public static void owedItemsAreDroppedOnceAfterAMinuteWithoutAnInventory(final GameTestHelper helper) {
        final BlockPos gone = new BlockPos(4, 1, 6);
        final BlockPos goneAbs = helper.absolutePos(gone);
        final BlockPos crafter = helper.absolutePos(CRAFTER);
        final WirelessDeliveries queue = WirelessDeliveries.get(helper.getLevel());
        final ItemStack owed = new ItemStack(Items.EMERALD, 7);
        owed.set(DataComponents.CUSTOM_NAME, Component.literal("owed-drop"));
        queue.add(crafter, new WirelessCardData.Link(goneAbs, Direction.UP), owed, helper.getLevel().getGameTime());
        final AABB box = new AABB(goneAbs).inflate(3);
        final long start = helper.getLevel().getGameTime();
        helper.runAfterDelay(1100, () -> {
            if (queue.pendingCount(crafter) != 7) {
                helper.fail("gave up early: owed " + queue.pendingCount(crafter) + " after 1100 ticks");
            }
        });
        helper.runAfterDelay(1300, () -> {
            final int dropped = droppedCount(helper, box);
            if (queue.pendingCount(crafter) != 0 || dropped != 7) {
                helper.fail("after 1300 ticks: owed " + queue.pendingCount(crafter) + ", dropped " + dropped + " (want 0, 7)");
            }
        });
        helper.runAfterDelay(2600, () -> {
            final int dropped = droppedCount(helper, box);
            if (queue.pendingCount(crafter) != 0 || dropped != 7) {
                helper.fail("after 2600 ticks: owed " + queue.pendingCount(crafter) + ", dropped " + dropped
                    + " (want 0, 7: dropped twice?)");
                return;
            }
            RSMBAC.LOGGER.info("[rsmbac] gametest give-up drop took {} ticks", helper.getLevel().getGameTime() - start);
            helper.succeed();
        });
    }

    private static int droppedCount(final GameTestHelper helper, final AABB box) {
        int n = 0;
        for (final ItemEntity entity : helper.getLevel().getEntitiesOfClass(ItemEntity.class, box)) {
            if (entity.getItem().is(Items.EMERALD) && entity.getItem().has(DataComponents.CUSTOM_NAME)) {
                n += entity.getItem().getCount();
            }
        }
        return n;
    }

    /**
     * Pattern slot N with items that carry data: a named diamond and a plain diamond are different
     * pattern slots and must reach their own links; a damaged pickaxe keeps its damage.
     */
    @GameTest(template = "empty8", timeoutTicks = 40)
    public static void patternSlotModeKeepsItemsWithDataApart(final GameTestHelper helper) {
        final BlockPos chestC = new BlockPos(1, 1, 0);
        final Rig rig = rig(helper, card(helper, DistributionMode.INPUT_PER_BLOCK, CHEST_A, CHEST_B, chestC),
            CHEST_A, CHEST_B, chestC);
        final ItemStack named = new ItemStack(Items.DIAMOND);
        named.set(DataComponents.CUSTOM_NAME, Component.literal("special"));
        final ItemStack plain = new ItemStack(Items.DIAMOND);
        final ItemStack pick = new ItemStack(Items.IRON_PICKAXE);
        pick.setDamageValue(100);
        encode(helper, rig, plain, pick, named);
        if (rig.sink().accept(stacks(named, plain, pick), Action.SIMULATE) != ExternalPatternSink.Result.ACCEPTED
            || rig.sink().accept(stacks(named, plain, pick), Action.EXECUTE) != ExternalPatternSink.Result.ACCEPTED) {
            helper.fail("the step was refused");
            return;
        }
        final Container a = (Container) helper.getBlockEntity(CHEST_A);
        final Container b = (Container) helper.getBlockEntity(CHEST_B);
        final Container c = (Container) helper.getBlockEntity(chestC);
        if (!a.getItem(0).is(Items.DIAMOND) || a.getItem(0).has(DataComponents.CUSTOM_NAME)
            || !b.getItem(0).is(Items.IRON_PICKAXE) || b.getItem(0).getDamageValue() != 100
            || !c.getItem(0).is(Items.DIAMOND) || !c.getItem(0).has(DataComponents.CUSTOM_NAME)) {
            helper.fail("wrong split: A " + a.getItem(0) + " " + a.getItem(0).getComponentsPatch() + ", B " + b.getItem(0)
                + " dmg " + b.getItem(0).getDamageValue() + ", C " + c.getItem(0) + " " + c.getItem(0).getComponentsPatch());
            return;
        }
        helper.succeed();
    }

    private static void encode(final GameTestHelper helper, final Rig rig, final ItemStack... slots) {
        final ItemStack pattern = com.refinedmods.refinedstorage.common.autocrafting.patterngrid.PatternGridBlockEntity
            .createPatternStack(com.refinedmods.refinedstorage.common.autocrafting.patterngrid.PatternType.PROCESSING);
        final List<Optional<ProcessingPatternState.ProcessingIngredient>> ingredients = new ArrayList<>();
        for (final ItemStack stack : slots) {
            ingredients.add(Optional.of(new ProcessingPatternState.ProcessingIngredient(
                new ResourceAmount(ItemResource.ofItemStack(stack), stack.getCount()), List.of())));
        }
        pattern.set(com.refinedmods.refinedstorage.common.content.DataComponents.INSTANCE.getProcessingPatternState(),
            new ProcessingPatternState(ingredients, List.of(Optional.of(
                new ResourceAmount(ItemResource.ofItemStack(new ItemStack(Items.EMERALD)), 1)))));
        final net.minecraft.nbt.CompoundTag patterns = new net.minecraft.nbt.CompoundTag();
        patterns.put("i0", pattern.save(helper.getLevel().registryAccess()));
        final net.minecraft.nbt.CompoundTag tag = new net.minecraft.nbt.CompoundTag();
        tag.put("patterns", patterns);
        helper.getLevel().getBlockEntity(rig.crafter()).loadCustomOnly(tag, helper.getLevel().registryAccess());
    }

    /** A card linked in another dimension refuses at simulate and sends nothing. */
    @GameTest(template = "empty8", timeoutTicks = 40)
    public static void aCardLinkedInAnotherDimensionIsRefused(final GameTestHelper helper) {
        final WirelessCardData nether = WirelessCardData.EMPTY.withMode(DistributionMode.FILL_IN_ORDER)
            .withLink(Level.NETHER, new WirelessCardData.Link(helper.absolutePos(CHEST_A), Direction.UP));
        final Rig rig = rig(helper, nether, CHEST_A);
        if (rig.sink().accept(stacks(new ItemStack(Items.DIRT, 3)), Action.SIMULATE) != ExternalPatternSink.Result.REJECTED) {
            helper.fail("a nether-linked card was accepted in the overworld");
            return;
        }
        if (count(helper, CHEST_A, Items.DIRT) != 0) {
            helper.fail("items reached the same coordinates in the wrong dimension");
            return;
        }
        helper.succeed();
    }

    /**
     * "Lock until connected machine is empty" with a card: empty only when every link is empty and
     * nothing is owed.
     */
    @GameTest(template = "empty8", timeoutTicks = 40)
    public static void lockUntilEmptyCountsEveryLinkAndOwedItems(final GameTestHelper helper) {
        final Rig rig = rig(helper, card(helper, DistributionMode.FILL_IN_ORDER, CHEST_A, CHEST_B), CHEST_A, CHEST_B);
        if (!rig.sink().isEmpty()) {
            helper.fail("two empty linked chests read as not empty");
            return;
        }
        ((Container) helper.getBlockEntity(CHEST_B)).setItem(5, new ItemStack(Items.DIRT));
        if (rig.sink().isEmpty()) {
            helper.fail("a dirt in link 2 read as empty");
            return;
        }
        ((Container) helper.getBlockEntity(CHEST_B)).setItem(5, ItemStack.EMPTY);
        final WirelessDeliveries queue = WirelessDeliveries.get(helper.getLevel());
        queue.add(rig.crafter(), new WirelessCardData.Link(helper.absolutePos(CHEST_A), Direction.UP),
            new ItemStack(Items.DIRT), helper.getLevel().getGameTime());
        if (rig.sink().isEmpty()) {
            helper.fail("an owed delivery read as empty");
            return;
        }
        queue.retryNow(helper.getLevel());
        if (!rig.sink().isEmpty() == (count(helper, CHEST_A, Items.DIRT) == 0)) {
            helper.fail("after the retry: empty=" + rig.sink().isEmpty() + ", chest A dirt " + count(helper, CHEST_A, Items.DIRT));
            return;
        }
        helper.succeed();
    }

    /** One card per autocrafter, and only autocrafters take it. */
    @GameTest(template = "empty8", timeoutTicks = 40)
    public static void onlyOneCardAndOnlyInAutocrafters(final GameTestHelper helper) {
        final Rig rig = rig(helper, card(helper, DistributionMode.FILL_IN_ORDER, CHEST_A), CHEST_A);
        final ConfigurationCardTarget crafter = (ConfigurationCardTarget) helper.getLevel().getBlockEntity(rig.crafter());
        final boolean second = crafter.addUpgrade(new ItemStack(RsmcItems.WIRELESS_CARD.get()));
        int cards = 0;
        for (final ItemStack upgrade : crafter.getUpgrades()) {
            if (upgrade.is(RsmcItems.WIRELESS_CARD.get())) {
                cards++;
            }
        }
        // RS's addUpgrade (the configuration card's path) skips the slot check, so what a player can do
        // is the GUI slot's canPlaceItem: autocrafter yes, once; importer/exporter never.
        final ItemStack fresh = new ItemStack(RsmcItems.WIRELESS_CARD.get());
        final var autocrafterSlots = new com.refinedmods.refinedstorage.common.upgrade.UpgradeContainer(
            com.refinedmods.refinedstorage.common.upgrade.UpgradeDestinations.AUTOCRAFTER);
        final boolean firstFits = autocrafterSlots.canPlaceItem(0, fresh);
        autocrafterSlots.setItem(0, fresh.copy());
        final boolean secondFits = autocrafterSlots.canPlaceItem(1, fresh);
        final boolean importerFits = new com.refinedmods.refinedstorage.common.upgrade.UpgradeContainer(
            com.refinedmods.refinedstorage.common.upgrade.UpgradeDestinations.IMPORTER).canPlaceItem(0, fresh);
        final boolean exporterFits = new com.refinedmods.refinedstorage.common.upgrade.UpgradeContainer(
            com.refinedmods.refinedstorage.common.upgrade.UpgradeDestinations.EXPORTER).canPlaceItem(0, fresh);
        RSMBAC.LOGGER.info("[rsmbac] gametest: addUpgrade 2nd={} cards={}; GUI slot: first={} second={} importer={}"
            + " exporter={}", second, cards, firstFits, secondFits, importerFits, exporterFits);
        if (!firstFits || secondFits || importerFits || exporterFits) {
            helper.fail("GUI slot rules: first " + firstFits + " second " + secondFits + " importer " + importerFits
                + " exporter " + exporterFits + " (want true/false/false/false)");
            return;
        }
        if (cards > 1 && rig.sink().accept(stacks(new ItemStack(Items.DIRT)), Action.SIMULATE)
            != ExternalPatternSink.Result.REJECTED) {
            helper.fail("two cards went in and the sink still accepted");
            return;
        }
        helper.succeed();
    }

    private static InteractionResult sneakUse(final FakePlayer player, final ItemStack card, final BlockPos pos,
                                              final Direction side) {
        player.setItemInHand(InteractionHand.MAIN_HAND, card);
        player.setShiftKeyDown(true);
        return card.useOn(new UseOnContext(player, InteractionHand.MAIN_HAND,
            new BlockHitResult(Vec3.atCenterOf(pos), side, pos, false)));
    }

    private static WirelessCardData data(final ItemStack card) {
        return card.getOrDefault(WirelessCardComponents.CARD.get(), WirelessCardData.EMPTY);
    }

    /**
     * Linking as a player does it: sneak-use links and unlinks; a block without an inventory is name-only
     * as link 1 and refused later; the 17th link is refused; sneak-use in the air cycles the mode; a card
     * from another dimension neither links nor unlinks here.
     */
    @GameTest(template = "empty8", timeoutTicks = 40)
    public static void linkingAsAPlayer(final GameTestHelper helper) {
        final FakePlayer player = FakePlayerFactory.getMinecraft(helper.getLevel());
        final ItemStack card = new ItemStack(RsmcItems.WIRELESS_CARD.get());
        final BlockPos bell = helper.absolutePos(new BlockPos(0, 1, 0));
        helper.setBlock(new BlockPos(0, 1, 0), net.minecraft.world.level.block.Blocks.BELL);
        sneakUse(player, card, bell, Direction.UP);
        if (data(card).links().size() != 1 || !data(card).links().get(0).nameOnly()) {
            helper.fail("a bell as link 1 should be name-only: " + data(card));
            return;
        }
        final List<BlockPos> chests = new ArrayList<>();
        for (int i = 0; i < 16; i++) {
            final BlockPos rel = new BlockPos(1 + (i % 6), 1 + i / 6, 7);
            helper.setBlock(rel, net.minecraft.world.level.block.Blocks.BARREL);
            chests.add(helper.absolutePos(rel));
        }
        for (int i = 0; i < 15; i++) {
            sneakUse(player, card, chests.get(i), Direction.NORTH);
        }
        if (data(card).links().size() != 16 || data(card).links().get(3).side() != Direction.NORTH) {
            helper.fail("expected 16 links with the clicked face kept, got " + data(card).links().size());
            return;
        }
        if (sneakUse(player, card, chests.get(15), Direction.NORTH) != InteractionResult.FAIL
            || data(card).links().size() != 16) {
            helper.fail("a 17th link was not refused");
            return;
        }
        final BlockPos bell2 = helper.absolutePos(new BlockPos(7, 1, 0));
        helper.setBlock(new BlockPos(7, 1, 0), net.minecraft.world.level.block.Blocks.BELL);
        sneakUse(player, card, chests.get(2), Direction.NORTH);
        if (data(card).links().size() != 15 || data(card).indexOf(chests.get(2)) >= 0) {
            helper.fail("sneak-use on a linked barrel did not unlink it");
            return;
        }
        if (sneakUse(player, card, bell2, Direction.UP) != InteractionResult.FAIL || data(card).indexOf(bell2) >= 0) {
            helper.fail("a second block without an inventory was linked");
            return;
        }
        final DistributionMode before = data(card).mode();
        player.setItemInHand(InteractionHand.MAIN_HAND, card);
        player.setShiftKeyDown(true);
        card.use(helper.getLevel(), player, InteractionHand.MAIN_HAND);
        if (data(card).mode() == before) {
            helper.fail("sneak-use in the air did not change the mode");
            return;
        }
        final ItemStack netherCard = new ItemStack(RsmcItems.WIRELESS_CARD.get());
        netherCard.set(WirelessCardComponents.CARD.get(), WirelessCardData.EMPTY
            .withLink(Level.NETHER, new WirelessCardData.Link(chests.get(0), Direction.UP)));
        if (sneakUse(player, netherCard, chests.get(0), Direction.UP) != InteractionResult.FAIL
            || data(netherCard).links().size() != 1) {
            helper.fail("a nether card unlinked (or linked) an overworld block with the same coordinates");
            return;
        }
        player.setShiftKeyDown(false);
        helper.succeed();
    }
}
