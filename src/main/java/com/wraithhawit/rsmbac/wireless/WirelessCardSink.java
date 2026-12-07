package com.wraithhawit.rsmbac.wireless;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.HashSet;

import javax.annotation.Nullable;

import com.refinedmods.refinedstorage.api.autocrafting.task.ExternalPatternSink;
import com.refinedmods.refinedstorage.api.core.Action;
import com.refinedmods.refinedstorage.api.network.autocrafting.PatternProviderExternalPatternSink;
import com.refinedmods.refinedstorage.api.resource.ResourceAmount;
import com.refinedmods.refinedstorage.api.resource.ResourceKey;
import com.refinedmods.refinedstorage.common.api.autocrafting.PlatformPatternProviderExternalPatternSink;
import com.refinedmods.refinedstorage.common.api.configurationcard.ConfigurationCardTarget;
import com.refinedmods.refinedstorage.common.autocrafting.ProcessingPatternState;
import com.refinedmods.refinedstorage.common.content.DataComponents;
import com.refinedmods.refinedstorage.common.support.AbstractDirectionalBlock;
import com.refinedmods.refinedstorage.common.support.BlockEntityWithDrops;
import com.refinedmods.refinedstorage.common.support.resource.ItemResource;
import com.wraithhawit.rsmbac.Config;
import com.wraithhawit.rsmbac.RSMBAC;
import com.wraithhawit.rsmbac.content.RsmcItems;

import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.core.component.DataComponentType;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.neoforged.neoforge.capabilities.BlockCapabilityCache;
import net.neoforged.neoforge.capabilities.Capabilities;
import net.neoforged.neoforge.items.IItemHandler;
import net.neoforged.neoforge.items.ItemHandlerHelper;

/**
 * The sink a Wireless Autocrafting Card pushes through. One is made for every sink Refined Storage
 * (or an addon) builds, by {@link WirelessCardSinkFactory}; it stays inert ({@code SKIPPED}, empty)
 * unless the block that asked for it really is an autocrafter facing this exact block with a card
 * in its upgrade slots. The card is looked up on every call, because RS builds sinks once, when the
 * autocrafter initializes, and the card can be put in or taken out at any time after.
 *
 * <h2>Which autocrafter is asking</h2>
 *
 * <p>The factory is told only the block being faced and the side the push comes in from. Stock RS
 * asks with the side pointing back at the autocrafter. Cable Tiers' autocrafter mixin (on RS's own
 * autocrafter too) builds a sink for all six sides of the faced block, for its sided-input feature,
 * and checks all six for its empty-machine lock. So a sink can be built by one autocrafter while
 * pointing at another. Two rules make that harmless:
 * <ul>
 *   <li>the block found must be an autocrafter that faces {@code facingPos}; and
 *   <li>if more than one autocrafter faces {@code facingPos}, the card refuses to work at all
 *       (the calls cannot be told apart), and says so in the log.
 * </ul>
 * Cable Tiers sided-input patterns are refused: once ANY pattern in the autocrafter carries Cable
 * Tiers' sided-input component, Cable Tiers calls the sink once per resource (and for an ordinary
 * pattern whose totals match a sided one too), so "input N" or "item k" would restart at link 1 for
 * every resource. The wireless sink cannot tell such a fragment from a real one-input step, so the
 * card refuses to work in an autocrafter holding sided-input patterns (Astra code review, 2026-11-29).
 *
 * <h2>No duplication, no loss</h2>
 *
 * <p>Refined Storage simulates, then removes the step's inputs from the task and executes. If the
 * execute is refused, RS logs a warning and the inputs are gone (it cannot refund: a sink may have
 * inserted part). So everything that can refuse is checked during SIMULATE, and EXECUTE never refuses:
 * <ul>
 *   <li>The faced block has its own item sink in the same composite. If it is an inventory, both
 *       would receive the items, so the card refuses (during simulate) while it faces one.
 *   <li>Anything that is not an item (fluids, chemicals) is refused: the card cannot place it and
 *       the faced block, usually air, would let it vanish.
 *   <li>Every link must resolve: same dimension, within range, chunk loaded, an item handler on the
 *       linked side. A missing fusion core must not let its catalyst fall into an injector.
 *   <li>The simulate call records exactly which link gets what; the execute call that follows
 *       (same tick, same inputs) inserts that plan. Whatever a link does not take after all goes to
 *       {@link WirelessDeliveries}, saved with the world and retried, never voided.
 * </ul>
 */
final class WirelessCardSink implements PlatformPatternProviderExternalPatternSink {
    private final ServerLevel level;
    private final BlockPos facingPos;
    private final BlockPos crafterPos;
    private final Direction crafterFacing;

    /**
     * Capability caches per link, so RS's per-tick {@link #isEmpty()} (lock-until-empty mode) is not
     * 16 fresh capability lookups a tick. Pruned whenever the card's link list changes.
     */
    private final Map<WirelessCardData.Link, BlockCapabilityCache<IItemHandler, Direction>> linkCaches =
        new HashMap<>();
    private List<WirelessCardData.Link> cachedLinks = List.of();
    @Nullable
    private BlockCapabilityCache<IItemHandler, Direction> facingCache;

    /** The plan the last successful SIMULATE made, for the EXECUTE that follows it. */
    @Nullable
    private Plan lastPlan;

    /** {@link DistributionMode#BATCH_PER_BLOCK}: the link the next step tries first. In memory only. */
    private int nextLink;

    /** Log each refusal reason once per sink until it clears, not once per tick. */
    @Nullable
    private String lastWarning;

    /** RS's own MAX_CHAINED_AUTOCRAFTERS is 8 per line; a tree of lines can be wider, so allow some room. */
    private static final int MAX_CHAIN = 64;

    /** Returned by {@link #findCard()} when the autocrafter holds two or more cards. */
    private static final WirelessCardData TOO_MANY_CARDS = new WirelessCardData(
        java.util.Optional.empty(), List.of(), DistributionMode.FILL_IN_ORDER);

    /** Cable Tiers' marker for sided-input patterns; null when Cable Tiers is not installed. */
    @Nullable
    private static DataComponentType<?> sidedInputComponent;
    private static boolean sidedInputLooked;

    private record Allocation(int link, int slot, ItemResource resource, long amount) {
    }

    /** {@code nextLink} is where round robin continues after this plan is delivered; -1 = unchanged. */
    private record Plan(long gameTime, List<ResourceAmount> inputs, List<WirelessCardData.Link> links,
                        List<Allocation> allocations, int nextLink) {
    }

    WirelessCardSink(final ServerLevel level, final BlockPos facingPos, final Direction incomingDirection) {
        this.level = level;
        this.facingPos = facingPos.immutable();
        this.crafterPos = facingPos.relative(incomingDirection).immutable();
        this.crafterFacing = incomingDirection.getOpposite();
    }

    @Override
    public ExternalPatternSink.Result accept(final Collection<ResourceAmount> resources, final Action action) {
        if (action == Action.EXECUTE) {
            // The plan the simulate just accepted is binding: RS has already taken the inputs out of
            // the task. Deliver it even if the card or links changed in between (a callback could).
            final Plan plan = lastPlan;
            lastPlan = null;
            if (plan != null && plan.gameTime() == level.getGameTime() && plan.inputs().equals(List.copyOf(resources))) {
                deliver(plan);
                return ExternalPatternSink.Result.ACCEPTED;
            }
        }
        final WirelessCardData card = findCard();
        if (card == null) {
            return ExternalPatternSink.Result.SKIPPED;
        }
        if (card == TOO_MANY_CARDS) {
            // Only reachable at simulate in practice; an execute here would be RS executing without
            // simulating, and REJECTED is what RS's own sinks answer for "cannot".
            return ExternalPatternSink.Result.REJECTED;
        }
        if (action == Action.EXECUTE) {
            executeUnplanned(card, resources);
            return ExternalPatternSink.Result.ACCEPTED;
        }
        lastPlan = null;
        final Plan plan = plan(card, resources, true);
        if (plan == null) {
            return ExternalPatternSink.Result.REJECTED;
        }
        lastPlan = plan;
        lastWarning = null;
        return ExternalPatternSink.Result.ACCEPTED;
    }

    /**
     * Works out who gets what, against simulated inserts. Null when this step cannot be sent now;
     * {@code explain} logs why for problems the player has to fix (a full injector is not one).
     */
    @Nullable
    private Plan plan(final WirelessCardData card, final Collection<ResourceAmount> resources, final boolean explain) {
        final List<DistributionMode.Input<ItemResource>> inputs = new ArrayList<>(resources.size());
        for (final ResourceAmount amount : resources) {
            if (!(amount.resource() instanceof ItemResource item)) {
                refuse(explain, "the pattern has a non-item input (" + amount.resource()
                    + "); a Wireless Autocrafting Card only sends items");
                return null;
            }
            inputs.add(new DistributionMode.Input<>(item, amount.amount()));
        }
        if (cableTiersWouldSplit(resources)) {
            refuse(explain, "a Cable Tiers sided-input pattern in this autocrafter matches this step (or this one input"
                + " of it), so Cable Tiers would send its inputs one at a time; clear its sides or use an"
                + " autocrafter without a card");
            return null;
        }
        if (anotherAutocrafterFacesTheSameBlock()) {
            refuse(explain, "another autocrafter also faces " + facingPos.toShortString()
                + "; give each carded autocrafter a block of its own to face");
            return null;
        }
        if (facingInventory() != null) {
            refuse(explain, "the autocrafter faces an inventory at " + facingPos.toShortString()
                + "; with a Wireless Autocrafting Card it must face a block without one (air is fine)");
            return null;
        }
        final List<IItemHandler> handlers = resolve(card, explain);
        if (handlers == null) {
            return null;
        }
        if (card.mode() == DistributionMode.BATCH_PER_BLOCK) {
            final List<List<Allocation>> attempt = new ArrayList<>(1);
            final int chosen = DistributionMode.distributeBatch(inputs, handlers.size(), nextLink, k -> {
                attempt.clear();
                attempt.add(new ArrayList<>());
                final IItemHandler handler = handlers.get(k);
                return new PlanningTarget(k, handler, new boolean[handler.getSlots()], attempt.get(0));
            });
            if (chosen < 0) {
                explainModeRefusal(explain, card.mode(), inputs, -1, handlers);
                return null;
            }
            return new Plan(level.getGameTime(), List.copyOf(resources), card.deliveryLinks(), attempt.get(0),
                (chosen + 1) % handlers.size());
        }
        final List<Allocation> allocations = new ArrayList<>();
        final List<PlanningTarget> targets = new ArrayList<>(handlers.size());
        // Two links exposing the same handler object share one slot ledger, so they cannot both
        // claim the same room. (Different wrapper objects over one storage are caught at execute.)
        final Map<IItemHandler, boolean[]> ledgers = new IdentityHashMap<>();
        for (int i = 0; i < handlers.size(); i++) {
            final IItemHandler handler = handlers.get(i);
            targets.add(new PlanningTarget(i, handler,
                ledgers.computeIfAbsent(handler, h -> new boolean[h.getSlots()]), allocations));
        }
        if (card.mode() == DistributionMode.INPUT_PER_BLOCK) {
            final SlotSplit split = splitBySlot(inputs);
            if (split.groups() == null) {
                refuse(explain, split.why());
                return null;
            }
            if (!DistributionMode.distributeSlots(split.groups(), targets)) {
                explainModeRefusal(explain, card.mode(), inputs, split.groups().size(), handlers);
                return null;
            }
        } else if (!card.mode().distribute(inputs, targets)) {
            explainModeRefusal(explain, card.mode(), inputs, -1, handlers);
            return null;
        }
        return new Plan(level.getGameTime(), List.copyOf(resources), card.deliveryLinks(), allocations, -1);
    }

    /**
     * Why a split mode could not place a step, naming the step's inputs the way Refined Storage hands
     * them over (merged per item).
     */
    private void explainModeRefusal(final boolean explain, final DistributionMode mode,
                                    final List<DistributionMode.Input<ItemResource>> inputs, final int slots,
                                    final List<IItemHandler> handlers) {
        final String why = modeRefusal(mode, inputs, slots, handlers.size(), allEmpty(handlers));
        if (why != null) {
            refuse(explain, why);
        }
    }

    private static boolean allEmpty(final List<IItemHandler> handlers) {
        for (final IItemHandler handler : handlers) {
            for (int slot = 0; slot < handler.getSlots(); slot++) {
                if (!handler.getStackInSlot(slot).isEmpty()) {
                    return false;
                }
            }
        }
        return true;
    }

    /**
     * Null when the refusal is the normal "a linked block still holds the last craft" wait, which is
     * not worth a log line; a reason when the step can never fit as the card is set up.
     */
    @Nullable
    static String modeRefusal(final DistributionMode mode, final List<DistributionMode.Input<ItemResource>> inputs,
                              final int slots, final int links, final boolean linksEmpty) {
        long items = 0;
        final StringBuilder list = new StringBuilder();
        for (final DistributionMode.Input<ItemResource> input : inputs) {
            items += input.amount();
            if (!list.isEmpty()) {
                list.append(", ");
            }
            list.append(input.amount()).append("x ").append(BuiltInRegistries.ITEM.getKey(input.resource().item()));
        }
        final String step = " (this step: " + list + "; " + links + " links)";
        if (mode == DistributionMode.ONE_PER_BLOCK && items > links) {
            return "one item per block needs a link per item: this step has " + items + " items but the card has "
                + links + " links" + step;
        }
        if (mode == DistributionMode.INPUT_PER_BLOCK && slots > links) {
            return "pattern slot N to block N needs a link per filled pattern slot: the pattern has " + slots
                + " but the card has " + links + " links" + step;
        }
        if (!linksEmpty) {
            return null;
        }
        return switch (mode) {
            case ONE_PER_BLOCK -> "an empty linked block did not take its one item, so it does not accept"
                + " that item there" + step;
            case INPUT_PER_BLOCK -> "an empty linked block could not take its whole pattern slot (does it hold"
                + " that many, and accept that item?)" + step;
            case FILL_IN_ORDER -> "the linked blocks are empty and still cannot take all of this step" + step;
            case BATCH_PER_BLOCK -> "no linked block can take the whole step even when empty" + step;
        };
    }

    /** RS executed without the simulate this sink expects right before. Plan now, or drop. */
    private void executeUnplanned(final WirelessCardData card, final Collection<ResourceAmount> resources) {
        final Plan plan = plan(card, resources, true);
        if (plan != null) {
            deliver(plan);
            return;
        }
        final List<ItemStack> stacks = new ArrayList<>();
        for (final ResourceAmount amount : resources) {
            if (amount.resource() instanceof ItemResource item) {
                stacks.addAll(WirelessDeliveries.split(item, amount.amount()));
            }
        }
        RSMBAC.LOGGER.warn("[rsmbac] wireless card at {}: links could not take {} at execute; dropping the"
            + " items at the autocrafter", crafterPos.toShortString(), resources);
        final WirelessDeliveries deliveries = WirelessDeliveries.get(level);
        for (final ItemStack stack : stacks) {
            final ItemStack notDropped = WirelessDeliveries.drop(level, crafterPos, stack);
            if (!notDropped.isEmpty()) {
                // Even the drop was refused (an entity-join listener can cancel it): owe it to the
                // autocrafter's position, where the retry will drop it again later.
                deliveries.add(crafterPos, new WirelessCardData.Link(crafterPos, Direction.UP), notDropped,
                    level.getGameTime());
            }
        }
    }

    /** Inserts each allocation into the slot the simulation chose; what does not fit is owed. */
    private void deliver(final Plan plan) {
        if (plan.nextLink() >= 0) {
            nextLink = plan.nextLink();
        }
        WirelessDeliveries deliveries = null;
        final Set<BlockPos> fed = new java.util.LinkedHashSet<>();
        for (final Allocation allocation : plan.allocations()) {
            final WirelessCardData.Link link = plan.links().get(allocation.link());
            if (allocation.amount() > 0) {
                fed.add(link.pos());
            }
            final IItemHandler handler = handlerOf(link);
            for (final ItemStack stack : WirelessDeliveries.split(allocation.resource(), allocation.amount())) {
                ItemStack leftover = stack;
                if (handler != null) {
                    if (allocation.slot() < handler.getSlots()) {
                        leftover = handler.insertItem(allocation.slot(), leftover, false);
                    }
                    if (!leftover.isEmpty()) {
                        leftover = ItemHandlerHelper.insertItem(handler, leftover, false);
                    }
                }
                if (!leftover.isEmpty()) {
                    if (deliveries == null) {
                        deliveries = WirelessDeliveries.get(level);
                    }
                    deliveries.add(crafterPos, link, leftover, level.getGameTime());
                }
            }
        }
        for (final BlockPos pos : fed) {
            WirelessCardApi.delivered(level, pos);
        }
    }

    @Override
    public boolean applies(final ResourceKey resource) {
        // Every type, so a fluid-only step reaches accept() and is refused while a card is in. Inert
        // without a card (SKIPPED), which leaves RS's own result unchanged.
        return true;
    }

    /**
     * Empty when every linked block is empty and nothing is waiting in {@link WirelessDeliveries}, for
     * RS's "lock until connected machine is empty". Without a card this sink takes no part (true is
     * neutral in RS's all-empty check). A link that cannot be checked counts as not empty, so the lock
     * holds rather than sending a second batch.
     */
    @Override
    public boolean isEmpty() {
        final WirelessCardData card = findCard();
        if (card == null || card == TOO_MANY_CARDS || card.deliveryLinks().isEmpty()
            || anotherAutocrafterFacesTheSameBlock()) {
            return true;
        }
        if (WirelessDeliveries.get(level).hasPending(crafterPos)) {
            return false;
        }
        final List<IItemHandler> handlers = resolve(card, false);
        if (handlers == null) {
            return false;
        }
        return allEmpty(handlers);
    }

    /** A step split into pattern slots, or why it could not be. */
    private record SlotSplit(@Nullable List<List<DistributionMode.Input<ItemResource>>> groups, String why) {
    }

    /**
     * Recovers which pattern sent this step and splits the step into that pattern's filled slots, in slot
     * order. RS does not say which pattern a step belongs to, so every processing pattern in the carded
     * autocrafter and the autocrafters chained into it is tried; the ones whose slots the step exactly
     * fills are candidates. Two candidates that split it differently (same inputs, other slot order) are
     * refused rather than guessed.
     */
    private SlotSplit splitBySlot(final List<DistributionMode.Input<ItemResource>> inputs) {
        List<List<DistributionMode.Input<ItemResource>>> found = null;
        for (final BlockEntity crafter : chain()) {
            if (!(crafter instanceof BlockEntityWithDrops withDrops)) {
                continue;
            }
            for (final ItemStack stack : withDrops.getDrops()) {
                final ProcessingPatternState state = stack.get(DataComponents.INSTANCE.getProcessingPatternState());
                if (state == null) {
                    continue;
                }
                final List<DistributionMode.Slot<ItemResource>> slots = slotsOf(state);
                final List<List<DistributionMode.Input<ItemResource>>> groups =
                    slots == null ? null : DistributionMode.splitBySlot(slots, inputs);
                if (groups == null) {
                    continue;
                }
                if (found != null && !found.equals(groups)) {
                    return new SlotSplit(null, "two patterns in this autocrafter (or its chain) have these inputs in"
                        + " different slot orders, so pattern slot N to block N cannot tell which one this step is");
                }
                found = groups;
            }
        }
        return found != null ? new SlotSplit(found, "")
            : new SlotSplit(null, "pattern slot N to block N could not find the pattern for this step in the carded"
                + " autocrafter or the autocrafters chained into it");
    }

    /** The pattern's filled slots in order; null if one is not an item (the card only sends items). */
    @Nullable
    private static List<DistributionMode.Slot<ItemResource>> slotsOf(final ProcessingPatternState state) {
        final List<DistributionMode.Slot<ItemResource>> slots = new ArrayList<>();
        for (final Optional<ProcessingPatternState.ProcessingIngredient> entry : state.ingredients()) {
            if (entry.isEmpty()) {
                continue;
            }
            final List<ItemResource> allowed = new ArrayList<>();
            for (final ResourceKey key : entry.get().calculateInputsIncludingAlternatives()) {
                if (!(key instanceof ItemResource item)) {
                    return null;
                }
                allowed.add(item);
            }
            slots.add(new DistributionMode.Slot<>(entry.get().input().amount(), allowed));
        }
        return slots;
    }

    /**
     * The carded autocrafter, then every autocrafter chained into it. RS chains by facing: an autocrafter
     * facing another one sends through it, and the one facing the machine (this sink's) is the root.
     */
    private List<BlockEntity> chain() {
        final List<BlockEntity> chain = new ArrayList<>();
        final BlockEntity root = autocrafterAt(crafterPos, crafterFacing);
        if (root == null) {
            return chain;
        }
        chain.add(root);
        final ArrayDeque<BlockPos> queue = new ArrayDeque<>(List.of(crafterPos));
        final Set<BlockPos> seen = new HashSet<>(List.of(crafterPos));
        while (!queue.isEmpty() && chain.size() < MAX_CHAIN) {
            final BlockPos pos = queue.poll();
            for (final Direction direction : Direction.values()) {
                final BlockPos neighbour = pos.relative(direction);
                if (!seen.add(neighbour)) {
                    continue;
                }
                final BlockEntity crafter = autocrafterAt(neighbour, direction.getOpposite());
                if (crafter != null) {
                    chain.add(crafter);
                    queue.add(neighbour);
                }
            }
        }
        return chain;
    }

    /** The card's data when this sink belongs to an autocrafter holding exactly one card, else null. */
    @Nullable
    private WirelessCardData findCard() {
        final BlockEntity be = autocrafterAt(crafterPos, crafterFacing);
        if (!(be instanceof ConfigurationCardTarget target)) {
            return null;
        }
        WirelessCardData found = null;
        for (final ItemStack upgrade : target.getUpgrades()) {
            if (upgrade.is(RsmcItems.WIRELESS_CARD.get())) {
                if (found != null) {
                    // RS's configuration card can insert upgrades past the GUI's one-per-crafter limit.
                    refuse(true, "the autocrafter holds more than one Wireless Autocrafting Card");
                    return TOO_MANY_CARDS;
                }
                found = upgrade.getOrDefault(WirelessCardComponents.CARD.get(), WirelessCardData.EMPTY);
            }
        }
        return found;
    }

    /** The block entity at {@code pos} if it is loaded, takes upgrades and faces {@code facing}. */
    @Nullable
    private BlockEntity autocrafterAt(final BlockPos pos, final Direction facing) {
        if (!level.isLoaded(pos)) {
            return null;
        }
        final BlockEntity be = level.getBlockEntity(pos);
        // Autocrafters only (RS's and Cable Tiers'): both are their own pattern sink. Importers and
        // exporters are ConfigurationCardTargets and directional too, and must not count.
        if (!(be instanceof ConfigurationCardTarget) || !(be instanceof PatternProviderExternalPatternSink)) {
            return null;
        }
        return AbstractDirectionalBlock.tryExtractDirection(be.getBlockState()) == facing ? be : null;
    }

    /**
     * Whether Cable Tiers would take its sided-input path for this step: it does when some pattern in
     * the autocrafter carries a sided-input state whose assigned resources add up to exactly this
     * step's inputs (TieredAutocrafterBlockEntity.findSidedInputPatternState, Cable Tiers 0.6.15).
     * Cable Tiers' pattern grid puts an EMPTY state on every processing pattern; an empty one never
     * matches, so only patterns with real side assignments count. On that path Cable Tiers then calls
     * the sink once per entry with a one-element set, so a step that equals one entry is refused too. (0.12.0 refused any pattern that
     * merely carried the component, which with Cable Tiers installed was every pattern.)
     *
     * <p>Read reflectively so rsmbac has no compile dependency on Cable Tiers: the state is a record
     * with {@code sidedResources(): List<Optional<SidedResourceAmount>>} and each entry a record with
     * {@code resource(): ResourceAmount}. If that shape ever changes, refuse (safe) and say so.
     */
    private boolean cableTiersWouldSplit(final Collection<ResourceAmount> resources) {
        if (!sidedInputLooked) {
            sidedInputComponent = BuiltInRegistries.DATA_COMPONENT_TYPE.get(
                ResourceLocation.fromNamespaceAndPath("cabletiers", "sided_input_pattern_state"));
            sidedInputLooked = true;
        }
        if (sidedInputComponent == null) {
            return false;
        }
        if (!(level.getBlockEntity(crafterPos) instanceof BlockEntityWithDrops withDrops)) {
            return false;
        }
        final Map<ResourceKey, Long> step = new HashMap<>();
        for (final ResourceAmount amount : resources) {
            step.merge(amount.resource(), amount.amount(), Long::sum);
        }
        for (final ItemStack stack : withDrops.getDrops()) {
            final Object state = stack.get(sidedInputComponent);
            if (state == null) {
                continue;
            }
            try {
                final Map<ResourceKey, Long> sided = new HashMap<>();
                for (final Object entry : (List<?>) state.getClass().getMethod("sidedResources").invoke(state)) {
                    if (!(entry instanceof java.util.Optional<?> optional) || optional.isEmpty()) {
                        continue;
                    }
                    final Object sidedAmount = optional.get();
                    final ResourceAmount amount =
                        (ResourceAmount) sidedAmount.getClass().getMethod("resource").invoke(sidedAmount);
                    // Cable Tiers' sided path sends each entry on its own, as Set.of(entry): a step that
                    // is exactly one entry is a fragment of a split step (round robin sent clay and sand
                    // of one step to two machines, atm10-gt 2026-12-05). May also refuse an ordinary
                    // one-input step of the same amount; that is the safe side.
                    if (resources.size() == 1 && resources.contains(amount)) {
                        return true;
                    }
                    sided.merge(amount.resource(), amount.amount(), Long::sum);
                }
                if (sided.equals(step)) {
                    return true;
                }
            } catch (final ReflectiveOperationException | ClassCastException e) {
                RSMBAC.LOGGER.warn("[rsmbac] could not read a Cable Tiers sided-input pattern ({}); treating it as"
                    + " sided", e.toString());
                return true;
            }
        }
        return false;
    }

    private boolean anotherAutocrafterFacesTheSameBlock() {
        for (final Direction side : Direction.values()) {
            final BlockPos neighbour = facingPos.relative(side);
            if (!neighbour.equals(crafterPos) && autocrafterAt(neighbour, side.getOpposite()) != null) {
                return true;
            }
        }
        return false;
    }

    @Nullable
    private List<IItemHandler> resolve(final WirelessCardData card, final boolean explain) {
        // A name-only link 1 (a multiblock controller) names the machine and is never sent anything,
        // so it is neither range-checked nor required to have an inventory.
        final List<WirelessCardData.Link> links = card.deliveryLinks();
        pruneCaches(links);
        if (links.isEmpty()) {
            refuse(explain, card.links().isEmpty() ? "the card has no linked blocks"
                : "the card only has its name-only machine link; link the blocks that take the items after it");
            return null;
        }
        if (card.dimension().isEmpty()) {
            refuse(explain, "the card's links have no dimension recorded; relink them");
            return null;
        }
        if (card.dimension().get() != level.dimension()) {
            refuse(explain, "the card is linked to blocks in " + card.dimension().get().location()
                + ", not this dimension");
            return null;
        }
        final long range = Config.wirelessCardRange;
        final List<IItemHandler> handlers = new ArrayList<>(links.size());
        for (final WirelessCardData.Link link : links) {
            final BlockPos pos = link.pos();
            if (pos.distSqr(crafterPos) > range * range) {
                refuse(explain, "linked block " + pos.toShortString() + " is more than " + range + " blocks away");
                return null;
            }
            if (!level.isLoaded(pos)) {
                refuse(explain, "linked block " + pos.toShortString() + " is in an unloaded chunk");
                return null;
            }
            final IItemHandler handler = handlerOf(link);
            if (handler == null) {
                refuse(explain, "linked block " + pos.toShortString() + " (" + link.side().getName()
                    + " side) has no inventory");
                return null;
            }
            handlers.add(handler);
        }
        return handlers;
    }

    @Nullable
    private IItemHandler facingInventory() {
        if (facingCache == null) {
            facingCache = BlockCapabilityCache.create(Capabilities.ItemHandler.BLOCK, level, facingPos,
                crafterFacing.getOpposite());
        }
        return facingCache.getCapability();
    }

    /** Callers check {@code level.isLoaded(link.pos())} first; a cache never loads a chunk itself. */
    @Nullable
    private IItemHandler handlerOf(final WirelessCardData.Link link) {
        return linkCaches.computeIfAbsent(link, l ->
            BlockCapabilityCache.create(Capabilities.ItemHandler.BLOCK, level, l.pos(), l.side())).getCapability();
    }

    private void pruneCaches(final List<WirelessCardData.Link> links) {
        if (!links.equals(cachedLinks)) {
            linkCaches.keySet().retainAll(links);
            cachedLinks = links;
        }
    }

    private void refuse(final boolean explain, final String why) {
        if (explain && !why.equals(lastWarning)) {
            lastWarning = why;
            RSMBAC.LOGGER.warn("[rsmbac] wireless card at {} is waiting: {}", crafterPos.toShortString(), why);
        }
    }

    /**
     * One linked block during planning. Inserts are simulated and slot use is tracked the way Refined
     * Storage's own item sink does it: a slot that took anything is not offered again in this call, so
     * a second simulated stack cannot be counted into room a first one already claimed. Every
     * successful insert is recorded as an allocation for the execute call.
     */
    private static final class PlanningTarget implements DistributionMode.Target<ItemResource> {
        private final int index;
        private final IItemHandler handler;
        private final boolean[] used;
        private final List<Allocation> allocations;

        PlanningTarget(final int index, final IItemHandler handler, final boolean[] used,
                       final List<Allocation> allocations) {
            this.index = index;
            this.handler = handler;
            this.used = used;
            this.allocations = allocations;
        }

        @Override
        public long insert(final ItemResource resource, final long amount) {
            long placed = 0;
            for (int slot = 0; slot < used.length && placed < amount; slot++) {
                if (used[slot]) {
                    continue;
                }
                final int count = (int) Math.min(amount - placed, Integer.MAX_VALUE);
                final ItemStack remainder = handler.insertItem(slot, resource.toItemStack(count), true);
                final int taken = count - remainder.getCount();
                if (taken > 0) {
                    used[slot] = true;
                    placed += taken;
                    allocations.add(new Allocation(index, slot, resource, taken));
                }
            }
            return placed;
        }
    }
}
