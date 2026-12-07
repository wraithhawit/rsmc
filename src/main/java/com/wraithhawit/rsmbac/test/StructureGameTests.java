package com.wraithhawit.rsmbac.test;

import java.lang.reflect.Field;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

import com.refinedmods.refinedstorage.common.api.support.network.NetworkNodeContainerProvider;
import com.refinedmods.refinedstorage.neoforge.api.RefinedStorageNeoForgeApi;

import javax.annotation.Nullable;

import com.refinedmods.refinedstorage.api.autocrafting.Ingredient;
import com.refinedmods.refinedstorage.api.autocrafting.status.TaskStatus;
import com.refinedmods.refinedstorage.api.autocrafting.Pattern;
import com.refinedmods.refinedstorage.api.autocrafting.PatternLayout;
import com.refinedmods.refinedstorage.api.autocrafting.task.Task;
import com.refinedmods.refinedstorage.api.autocrafting.task.TaskId;
import com.refinedmods.refinedstorage.api.autocrafting.task.TaskImpl;
import com.refinedmods.refinedstorage.api.autocrafting.task.TaskSnapshot;
import com.refinedmods.refinedstorage.api.autocrafting.task.TaskState;
import com.refinedmods.refinedstorage.api.network.Network;
import com.refinedmods.refinedstorage.api.network.autocrafting.AutocraftingNetworkComponent;
import com.refinedmods.refinedstorage.api.network.storage.StorageNetworkComponent;
import com.refinedmods.refinedstorage.api.core.Action;
import com.refinedmods.refinedstorage.api.network.impl.node.patternprovider.PatternProviderNetworkNode;
import com.refinedmods.refinedstorage.api.resource.ResourceAmount;
import com.refinedmods.refinedstorage.api.resource.list.MutableResourceList;
import com.refinedmods.refinedstorage.api.resource.list.MutableResourceListImpl;
import com.refinedmods.refinedstorage.api.storage.Actor;
import com.refinedmods.refinedstorage.common.api.support.network.InWorldNetworkNodeContainer;
import com.refinedmods.refinedstorage.common.autocrafting.CraftingPatternState;
import com.refinedmods.refinedstorage.common.autocrafting.PatternState;
import com.refinedmods.refinedstorage.common.autocrafting.ProcessingPatternState;
import com.refinedmods.refinedstorage.common.autocrafting.StonecutterPatternState;
import com.refinedmods.refinedstorage.common.autocrafting.patterngrid.PatternType;
import com.refinedmods.refinedstorage.common.content.DataComponents;
import com.refinedmods.refinedstorage.common.support.resource.ItemResource;
import com.wraithhawit.rsmbac.block.ControllerBlockEntity;
import com.wraithhawit.rsmbac.block.TaskJournal;
import com.wraithhawit.rsmbac.block.TaskPersistence;
import com.wraithhawit.rsmbac.structure.BudgetedStepBehavior;
import com.wraithhawit.rsmbac.structure.CraftingBudget;
import com.wraithhawit.rsmbac.structure.StructureStepBehavior;
import com.wraithhawit.rsmbac.Config;
import com.wraithhawit.rsmbac.PatternImport;
import com.wraithhawit.rsmbac.RSMBAC;
import com.wraithhawit.rsmbac.block.ControllerBlock;
import com.wraithhawit.rsmbac.block.ControllerState;
import com.wraithhawit.rsmbac.block.PatternStorageBlockEntity;
import com.wraithhawit.rsmbac.content.RsmcBlockEntities;
import com.wraithhawit.rsmbac.content.RsmcBlocks;
import com.wraithhawit.rsmbac.menu.StructurePatterns;
import com.wraithhawit.rsmbac.structure.CpuTier;
import com.wraithhawit.rsmbac.structure.StructurePower;
import com.wraithhawit.rsmbac.structure.LevelBlockSource;
import com.wraithhawit.rsmbac.structure.MultiblockShape;
import com.wraithhawit.rsmbac.structure.MultiblockShape.Failure;
import com.wraithhawit.rsmbac.structure.MultiblockShape.Result;

import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.core.HolderLookup;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.gametest.framework.GameTest;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.world.Container;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.crafting.CraftingInput;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.world.level.block.state.BlockState;
import net.neoforged.neoforge.capabilities.Capabilities;
import net.neoforged.neoforge.gametest.GameTestHolder;
import net.neoforged.neoforge.gametest.PrefixGameTestTemplate;
import net.neoforged.neoforge.items.IItemHandler;
import net.neoforged.neoforge.registries.DeferredBlock;

/**
 * The structure rules against a real level: {@code ./gradlew runGameTestServer}.
 *
 * <p>{@link HeadlessShapeCheck} already covers the geometry far more thoroughly and without
 * launching anything, so these deliberately do not re-test it. What only a real level can prove is
 * the half that the headless suite stubs out:
 *
 * <ul>
 *   <li>the blocks are registered and carry the role they claim
 *   <li>{@link LevelBlockSource} reads them back correctly, including that a non-rsmbac block reads
 *       as absent
 *   <li>the two halves agree -- a structure built out of the real blocks forms
 * </ul>
 *
 * <p>An 8x8x8 template, because the smallest legal structure is 3x3x4 and a 1x1x1 has nowhere to
 * build one.
 */
@GameTestHolder(RSMBAC.MODID)
@PrefixGameTestTemplate(false)
public final class StructureGameTests {
    /** The smallest legal structure, built from the real blocks, forms. */
    @GameTest(template = "empty8", timeoutTicks = 100)
    public static void smallestStructureForms(final GameTestHelper helper) {
        buildShell(helper);
        helper.setBlock(new BlockPos(1, 1, 1), RsmcBlocks.CPUS.get(CpuTier.FOUR_X).get());
        helper.setBlock(new BlockPos(1, 1, 2), RsmcBlocks.PATTERN_STORAGE.get());

        final Result result = find(helper);
        if (!result.formed()) {
            helper.fail("expected a structure, got " + result.failure());
            return;
        }
        if (result.stepsPerTick() != 4) {
            helper.fail("expected 4 steps/tick from one 4x CPU, got " + result.stepsPerTick());
            return;
        }
        if (result.cpus() != 1 || result.patternStorages() != 1) {
            helper.fail("expected 1 CPU and 1 pattern storage, got " + result.cpus()
                + " and " + result.patternStorages());
            return;
        }
        helper.succeed();
    }

    /** A missing wall block is found, and reported at the position that is missing. */
    @GameTest(template = "empty8", timeoutTicks = 100)
    public static void aHoleIsReportedWhereItIs(final GameTestHelper helper) {
        buildShell(helper);
        helper.setBlock(new BlockPos(1, 1, 1), RsmcBlocks.CPUS.get(CpuTier.ONE_X).get());
        helper.setBlock(new BlockPos(1, 1, 2), RsmcBlocks.PATTERN_STORAGE.get());
        // A wall panel: one coordinate at an extreme.
        helper.setBlock(new BlockPos(1, 0, 1), net.minecraft.world.level.block.Blocks.AIR);

        final Result result = find(helper);
        if (result.formed()) {
            helper.fail("a structure with a hole in it formed");
            return;
        }
        if (result.failure() != Failure.NOT_SOLID) {
            helper.fail("expected NOT_SOLID, got " + result.failure());
            return;
        }
        helper.succeed();
    }

    /**
     * A foreign block in a structure slot is not quietly treated as one of ours.
     *
     * <p>Worth its own test because {@link LevelBlockSource} decides this with an
     * {@code instanceof StructureBlock}, and that is the single line standing between "the shape
     * code sees the world correctly" and "any block completes your multiblock".
     */
    @GameTest(template = "empty8", timeoutTicks = 100)
    public static void aForeignBlockDoesNotCount(final GameTestHelper helper) {
        buildShell(helper);
        helper.setBlock(new BlockPos(1, 1, 1), RsmcBlocks.CPUS.get(CpuTier.ONE_X).get());
        helper.setBlock(new BlockPos(1, 1, 2), RsmcBlocks.PATTERN_STORAGE.get());
        helper.setBlock(new BlockPos(1, 0, 1), net.minecraft.world.level.block.Blocks.IRON_BLOCK);

        final Result result = find(helper);
        if (result.formed()) {
            helper.fail("an iron block completed the structure");
            return;
        }
        helper.succeed();
    }

    /**
     * Every block drops itself when mined with a pickaxe.
     *
     * <p>Guarding a failure that is completely silent. All seven blocks are
     * {@code requiresCorrectToolForDrops}, and the only thing that makes any tool the correct one
     * is membership of a {@code minecraft:mineable/*} tag. Miss the tag and the block drops nothing
     * with any tool, forever -- while the loot table stays perfectly valid, nothing errors, and no
     * check that merely looks for missing files notices. That is exactly what happened here.
     *
     * <p><strong>The tool check has to be {@code isCorrectToolForDrops}, not {@code getDrops}.</strong>
     * The first version of this test asked {@link Block#getDrops} for the drops while passing a
     * pickaxe, and it passed happily with the tag file emptied -- because {@code getDrops} only ever
     * runs the loot table, and the loot table has nothing to do with tool correctness. That gate
     * lives in {@code ServerPlayerGameMode}, which asks whether the tool is correct and only then
     * calls the drop path at all. A test that never fails when the bug is present is worse than no
     * test, so both halves are asserted separately here: the tool is correct for the block, and the
     * loot table names the block.
     */
    @GameTest(template = "empty8", timeoutTicks = 100)
    public static void everyBlockDropsItselfWithAPickaxe(final GameTestHelper helper) {
        final ItemStack pickaxe = new ItemStack(Items.IRON_PICKAXE);
        for (final DeferredBlock<? extends Block> deferred : RsmcBlocks.all()) {
            final Block block = deferred.get();
            final BlockPos pos = new BlockPos(0, 0, 0);
            helper.setBlock(pos, block);
            final BlockPos absolute = helper.absolutePos(pos);
            // The real gate. False here means no tool is correct, which means no drops, whatever
            // the loot table says.
            if (!pickaxe.isCorrectToolForDrops(helper.getLevel().getBlockState(absolute))) {
                helper.fail(deferred.getId() + " is not mineable with an iron pickaxe -- it is"
                    + " missing from minecraft:mineable/pickaxe, so it will drop nothing");
                return;
            }
            final List<ItemStack> drops = Block.getDrops(
                helper.getLevel().getBlockState(absolute),
                helper.getLevel(),
                absolute,
                helper.getLevel().getBlockEntity(absolute),
                null,
                pickaxe);
            if (drops.isEmpty()) {
                helper.fail(deferred.getId() + " dropped nothing when mined with an iron pickaxe"
                    + " -- it is probably missing from minecraft:mineable/pickaxe");
                return;
            }
            if (!drops.getFirst().is(block.asItem())) {
                helper.fail(deferred.getId() + " dropped " + drops.getFirst() + " instead of itself");
                return;
            }
        }
        helper.succeed();
    }

    /**
     * Refined Storage can see every block a cable might touch.
     *
     * <p>The payoff test for the connectivity work, and it asks the question the way RS asks it:
     * resolve the network node container provider capability at the position. That is literally
     * what {@code PlatformImpl.getContainerProviderSafely} does when a cable probes a neighbour, so
     * a null here means a cable touching the structure joins nothing -- while every block still
     * places, renders and breaks perfectly, and nothing logs a word.
     *
 *
     * <p>All three shell blocks, because a cable must be able to touch any face of the box. The
     * Controller hosts the real node; Frame and Casing are relays that exist only so the probe finds
     * something. If the shell registration were ever dropped as an optimisation, this is what would
     * catch it -- and the symptom in game would be "cabling only works at the Controller", which is
     * the thing it was dropped to avoid.
     */
    /**
     * An unformed Controller must still be on a network, or it cannot be broken.
     *
     * <h2>The bug this reproduces</h2>
     *
     * <p>Reported from in game after 0.1.11: <em>"You are not allowed to break the Crafter
     * Controller"</em>, Refined Storage's own security toast, on a lone Controller.
     *
     * <p>Nothing about rsmbac was denying it. RS runs a global {@code BlockEvent.BreakEvent} handler
     * over any position exposing a network-node capability, and {@code SecurityHelper.isAllowed}
     * reads {@code network == null ? false : ...} — <b>no network means denied</b>, with no owner
     * and nothing to protect. The Controller only joined a network from {@code ensureCapacity},
     * which {@code syncNode} reached only after its "not formed" early exit, so an unformed one
     * never joined and became permanently unbreakable. {@code canPlaceNetworkNode} checks all six
     * neighbours the same way, so nothing could be placed beside it either — the structure could
     * be neither finished nor removed.
     *
     * <p>Asserting on the network rather than on the toast because the network is the condition RS
     * actually tests; a test that drove a fake player through the break would be testing RS.
     *
     * <p>The Frame and Casing are checked too. They initialise unconditionally in
     * {@code clearRemoved} and always passed — which is exactly why the Controller being different
     * went unnoticed, and why they belong here as the control.
     */
    /**
     * The structure tells Refined Storage its speed, and the number is the sum of its CPU tiers.
     *
     * <h2>Why this is the test issue #2 needed</h2>
     *
     * <p>{@code StepBehavior} is Refined Storage's entire crafting throughput model — a stock
     * autocrafter is 0.1 to 2.5 steps/tick and 2.5 is the ceiling — and rsmbac exists to answer
     * {@code getSteps} with a bigger number. That single call is the mod.
     *
     * <p>Nothing proved it. {@code smallestStructureForms} asserts what {@code MultiblockShape}
     * computes, which is arithmetic over blocks; {@code aPoweredStructureGoesActive} asserts the
     * screen turns blue. Both pass whether or not {@code setStepBehavior} is ever called. If it
     * were dropped, the crafter would form, light up, accept patterns, craft — and run at Refined
     * Storage's default speed, which is the one symptom nobody would think to look for.
     *
     * <p>Three CPU tiers rather than one, because a sum is the claim: 1 + 4 + 16 is 21, and it is
     * distinct from every plausible mistake — not the count (3), not the maximum (16), not the
     * first (1).
     *
     * <h2>What this does NOT prove, stated because the first version of it pretended otherwise</h2>
     *
     * <p>It asserts on the behaviour the Controller <em>recorded</em>, not on what
     * {@code PatternProviderNetworkNode} received. Deleting the {@code node.setStepBehavior(...)}
     * call entirely leaves this test green — verified, not assumed.
     *
     * <p>That gap is not fixable from here. RS keeps {@code stepBehavior} private with no getter,
     * and {@code setAccessible} is refused across its module, so the value it holds cannot be read
     * by any test in this mod. What covers the handoff is the structure demonstrably crafting at
     * speed in game; what covers everything up to it is this.
     *
     * <p>The name says "is the sum of its CPU tiers" rather than "tells Refined Storage" for
     * exactly that reason.
     */
    @GameTest(template = "empty8", timeoutTicks = 200)
    public static void theStructureSpeedIsTheSumOfItsCpuTiers(final GameTestHelper helper) {
        // A 2x1x2 interior: exactly four slots for three CPUs and one Pattern Storage.
        //
        // The interior must be FILLED -- every interior position holds a CPU or a Pattern Storage,
        // and a gap is NOT_SOLID. Two runs of this test read "0 steps/tick" before that landed,
        // both times because the box had not formed at all, which is correctly IDLE. The failure
        // message below now says so rather than leaving it to be rediscovered.
        buildShellSized(helper, 1, 4, 2, 3);
        helper.setBlock(new BlockPos(2, 1, 1), RsmcBlocks.CPUS.get(CpuTier.ONE_X).get());
        helper.setBlock(new BlockPos(2, 1, 2), RsmcBlocks.CPUS.get(CpuTier.FOUR_X).get());
        helper.setBlock(new BlockPos(3, 1, 1), RsmcBlocks.CPUS.get(CpuTier.SIXTEEN_X).get());
        helper.setBlock(new BlockPos(3, 1, 2), RsmcBlocks.PATTERN_STORAGE.get());

        final BlockPos controller = controllerPos(helper);
        if (controller == null) {
            helper.fail("the test shell did not place a Controller");
            return;
        }
        final BlockPos cable = controller.relative(Direction.WEST);
        helper.setBlock(cable, rsBlock("cable"));
        helper.setBlock(cable.relative(Direction.WEST), rsBlock("creative_controller"));

        helper.runAfterDelay(60L, () -> {
            if (!(helper.getBlockEntity(controller) instanceof ControllerBlockEntity blockEntity)) {
                helper.fail("no ControllerBlockEntity at " + controller);
                return;
            }
            final StructureStepBehavior behavior = blockEntity.stepBehavior();
            if (behavior.stepsPerTick() != 21) {
                final Result shape = find(helper);
                helper.fail("told Refined Storage " + behavior.stepsPerTick()
                    + " steps/tick, expected 21 from a 1x + 4x + 16x interior"
                    + (shape.formed() ? "" : "  -- and the structure is not formed: "
                        + shape.failure() + ", so the test's geometry is wrong, not the mod"));
                return;
            }
            if (!behavior.active()) {
                helper.fail("powered and formed, but the step behaviour is inactive");
                return;
            }
            // The two methods RS actually calls. A behaviour that holds the right number and
            // answers canStep(false) still crafts nothing.
            if (!behavior.canStep(null) || behavior.getSteps(null) != 21) {
                helper.fail("canStep/getSteps disagree with the recorded behaviour: "
                    + behavior.canStep(null) + " / " + behavior.getSteps(null));
                return;
            }
            helper.succeed();
        });
    }

    /**
     * Losing power stops the structure, rather than letting it craft on at the same rate.
     *
     * <p>The other half of the claim above: {@code getSteps} must go to zero, not merely have
     * {@code active} flipped somewhere the task engine never reads. Same caveat — this proves the
     * behaviour object is right, not that RS was handed it.
     */
    @GameTest(template = "empty8", timeoutTicks = 200)
    public static void anUnpoweredStructureReportsZeroSteps(final GameTestHelper helper) {
        buildShell(helper, 1);
        helper.setBlock(new BlockPos(2, 1, 1), RsmcBlocks.CPUS.get(CpuTier.SIXTY_FOUR_X).get());
        helper.setBlock(new BlockPos(2, 1, 2), RsmcBlocks.PATTERN_STORAGE.get());

        final BlockPos controller = controllerPos(helper);
        if (controller == null) {
            helper.fail("the test shell did not place a Controller");
            return;
        }
        // Deliberately no cable: formed, but attached to nothing that can power it.
        helper.runAfterDelay(60L, () -> {
            if (!(helper.getBlockEntity(controller) instanceof ControllerBlockEntity blockEntity)) {
                helper.fail("no ControllerBlockEntity at " + controller);
                return;
            }
            final StructureStepBehavior behavior = blockEntity.stepBehavior();
            if (behavior.getSteps(null) != 0 || behavior.canStep(null)) {
                helper.fail("unpowered, but told Refined Storage it can step "
                    + behavior.getSteps(null) + " times");
                return;
            }
            helper.succeed();
        });
    }

    @GameTest(template = "empty8", timeoutTicks = 100)
    public static void anUnformedControllerIsStillBreakable(final GameTestHelper helper) {
        final BlockPos controller = new BlockPos(0, 0, 0);
        helper.setBlock(controller, RsmcBlocks.CONTROLLER.get());
        helper.setBlock(new BlockPos(2, 0, 0), RsmcBlocks.FRAME.get());
        helper.setBlock(new BlockPos(4, 0, 0), RsmcBlocks.CASING.get());

        // Long enough for the refresh to run and for RS to drain its queued initialisation, which
        // happens on the server tick rather than immediately.
        helper.runAfterDelay(20, () -> {
            for (final BlockPos pos : List.of(controller, new BlockPos(2, 0, 0),
                new BlockPos(4, 0, 0))) {
                final NetworkNodeContainerProvider provider = helper.getLevel().getCapability(
                    RefinedStorageNeoForgeApi.INSTANCE.getNetworkNodeContainerProviderCapability(),
                    helper.absolutePos(pos),
                    null);
                if (provider == null) {
                    helper.fail("no container provider at " + pos);
                    return;
                }
                for (final InWorldNetworkNodeContainer container : provider.getContainers()) {
                    if (container.getNode().getNetwork() == null) {
                        helper.fail(helper.getBlockState(pos).getBlock()
                            + " has no network while unformed, so Refined Storage denies every"
                            + " break and every placement beside it");
                        return;
                    }
                }
            }
            helper.succeed();
        });
    }

    @GameTest(template = "empty8", timeoutTicks = 100)
    public static void refinedStorageSeesTheShell(final GameTestHelper helper) {
        for (final Block block : List.of(RsmcBlocks.CONTROLLER.get(), RsmcBlocks.FRAME.get(),
            RsmcBlocks.CASING.get())) {
            final BlockPos pos = new BlockPos(0, 0, 0);
            helper.setBlock(pos, block);
            final NetworkNodeContainerProvider provider = helper.getLevel().getCapability(
                RefinedStorageNeoForgeApi.INSTANCE.getNetworkNodeContainerProviderCapability(),
                helper.absolutePos(pos),
                null);
            if (provider == null) {
                helper.fail(block + " exposes no network node container -- a cable touching it"
                    + " would join nothing");
                return;
            }
            if (provider.getContainers().size() != 1) {
                helper.fail(block + " exposed " + provider.getContainers().size()
                    + " containers, expected exactly 1");
                return;
            }
        }
        helper.succeed();
    }

    /**
     * Breaking blocks out of a finished structure must turn the screen off.
     *
     * <p>Written to reproduce a report from in game: breaking the cable correctly darkened the
     * screen, but breaking blocks out of the crafter itself left it lit. The two go through the
     * same once-a-second refresh and differ only in which branch of {@code computeState} answers,
     * so this drives the whole path -- build, settle, break, wait -- rather than asserting on
     * {@code MultiblockShape.find} alone, which the headless suite already covers and which passes.
     *
     * <p>A long timeout because the refresh is a poll: up to a second to notice, and the test has
     * to outlast that or it would be testing its own patience.
     */
    @GameTest(template = "empty8", timeoutTicks = 200)
    public static void breakingBlocksTurnsTheScreenOff(final GameTestHelper helper) {
        buildShell(helper);
        helper.setBlock(new BlockPos(1, 1, 1), RsmcBlocks.CPUS.get(CpuTier.ONE_X).get());
        helper.setBlock(new BlockPos(1, 1, 2), RsmcBlocks.PATTERN_STORAGE.get());

        final BlockPos controller = controllerPos(helper);
        if (controller == null) {
            helper.fail("the test shell did not place a Controller");
            return;
        }
        // Let the poll run at least once so the screen has caught up with the finished structure.
        helper.runAfterDelay(45L, () -> {
            final ControllerState formed = stateAt(helper, controller);
            // INACTIVE exactly, not merely "not UNFORMED". There is no RS controller in this test
            // level, so the structure is formed and unpowered -- and an earlier version read
            // ACTIVE here, because it asked getNetwork() != null, which RS answers yes to for a
            // lone node it made a network for. The looser assertion passed that bug happily.
            if (formed != ControllerState.INACTIVE) {
                helper.fail("a complete but unpowered structure reads " + formed
                    + ", expected INACTIVE");
                return;
            }
            // Break a chunk of it, one of every type at once -- matching the report, which was
            // not a single tidy block but "a good chunk, all 4 types, even at the same time".
            helper.setBlock(new BlockPos(1, 1, 1), Blocks.AIR);   // CPU
            helper.setBlock(new BlockPos(1, 1, 2), Blocks.AIR);   // pattern storage
            helper.setBlock(new BlockPos(1, 0, 1), Blocks.AIR);   // casing (wall)
            helper.setBlock(new BlockPos(0, 0, 0), Blocks.AIR);   // frame (corner)
            helper.runAfterDelay(45L, () -> {
                final ControllerState after = stateAt(helper, controller);
                if (after != ControllerState.UNFORMED) {
                    helper.fail("broke a CPU, a pattern storage, a casing and a frame, and the"
                        + " screen still reads " + after);
                    return;
                }
                helper.succeed();
            });
        });
    }

    /**
     * Lowering {@code maxStructureEdge} unforms a structure that no longer fits, promptly.
     *
     * <p>A 3x3x5 forms under the default limit and must read UNFORMED once the limit is 4. The
     * deadline is what makes this a test of the config wiring rather than of patience: twenty ticks
     * is a tenth of the safety scan, so only the change bump in {@code Config} can explain the
     * screen turning off in time. Remove the bump and this fails; point the Controller's
     * {@code find} back at {@code MAX_EDGE} and it fails.
     *
     * <p>Its own batch because the limit is global: run beside the other tests, lowering it would
     * unform their structures too.
     */
    @GameTest(template = "empty8", timeoutTicks = 200, batch = "maxStructureEdge")
    public static void loweringTheEdgeLimitUnformsATooLongStructure(final GameTestHelper helper) {
        final int original = Config.maxStructureEdge;
        buildShellSized(helper, 2, 2, 4);
        helper.setBlock(new BlockPos(1, 1, 1), RsmcBlocks.CPUS.get(CpuTier.ONE_X).get());
        helper.setBlock(new BlockPos(1, 1, 2), RsmcBlocks.PATTERN_STORAGE.get());
        helper.setBlock(new BlockPos(1, 1, 3), RsmcBlocks.CPUS.get(CpuTier.ONE_X).get());

        final BlockPos controller = controllerPos(helper);
        if (controller == null) {
            helper.fail("the test shell did not place a Controller");
            return;
        }
        helper.runAfterDelay(45L, () -> {
            final ControllerState formed = stateAt(helper, controller);
            if (formed != ControllerState.INACTIVE) {
                helper.fail("a 3x3x5 under the default limit reads " + formed
                    + ", expected INACTIVE");
                return;
            }
            Config.setMaxStructureEdge(4);
            helper.runAfterDelay(20L, () -> {
                final ControllerState after = stateAt(helper, controller);
                Config.setMaxStructureEdge(original);
                if (after != ControllerState.UNFORMED) {
                    helper.fail("lowered maxStructureEdge to 4 and a 3x3x5 still reads " + after
                        + " twenty ticks later");
                    return;
                }
                helper.succeed();
            });
        });
    }

    @Nullable
    private static BlockPos controllerPos(final GameTestHelper helper) {
        for (int x = 0; x <= 2; x++) {
            for (int y = 0; y <= 2; y++) {
                for (int z = 0; z <= 3; z++) {
                    final BlockPos pos = new BlockPos(x, y, z);
                    if (helper.getBlockState(pos).is(RsmcBlocks.CONTROLLER.get())) {
                        return pos;
                    }
                }
            }
        }
        return null;
    }

    private static ControllerState stateAt(final GameTestHelper helper, final BlockPos pos) {
        return helper.getBlockState(pos).getValue(ControllerBlock.STATE);
    }

    /**
     * A structure cabled to a powered Refined Storage network goes light blue.
     *
     * <p>The one branch nothing else covers, and the one everything else will hang off: the pattern
     * provider only runs when the structure reads as powered, so if this is wrong the crafter is
     * silently dead and every test above still passes.
     *
     * <p>It is also the branch the previous bug hid in. When "powered" was `getNetwork() != null`,
     * every Controller ever placed satisfied it -- so ACTIVE was reachable for the wrong reason and
     * a test asserting only "goes blue eventually" would have agreed with the bug. This builds a
     * real network with an RS Creative Controller and a cable, which is the only way to tell a
     * structure that is genuinely powered from one that merely exists.
     */
    @GameTest(template = "empty8", timeoutTicks = 200)
    public static void aPoweredStructureGoesActive(final GameTestHelper helper) {
        // Offset by one so the Controller's outward face has a free column for the cable.
        buildShell(helper, 1);
        helper.setBlock(new BlockPos(2, 1, 1), RsmcBlocks.CPUS.get(CpuTier.ONE_X).get());
        helper.setBlock(new BlockPos(2, 1, 2), RsmcBlocks.PATTERN_STORAGE.get());

        final BlockPos controller = controllerPos(helper);
        if (controller == null) {
            helper.fail("the test shell did not place a Controller");
            return;
        }
        // Straight out of the Controller's exposed face, then RS's own infinite power source.
        final BlockPos cable = controller.relative(Direction.WEST);
        helper.setBlock(cable, rsBlock("cable"));
        helper.setBlock(cable.relative(Direction.WEST), rsBlock("creative_controller"));

        helper.runAfterDelay(60L, () -> {
            final ControllerState state = stateAt(helper, controller);
            if (state != ControllerState.ACTIVE) {
                helper.fail("cabled to a creative controller and the structure reads " + state
                    + ", expected ACTIVE");
                return;
            }
            helper.succeed();
        });
    }

    /** Looks up a Refined Storage block by name, so the test says what it means. */
    private static Block rsBlock(final String name) {
        return BuiltInRegistries.BLOCK.get(ResourceLocation.fromNamespaceAndPath("refinedstorage", name));
    }

    /**
     * A Pattern Storage block keeps its patterns, and hands them back when broken.
     *
     * <p>These are the two ways an inventory loses things quietly. Neither shows up as an error:
     * a pattern that failed to save is simply gone next session, and one that failed to drop is
     * gone the moment somebody rearranges their build. Both are exactly the data loss that putting
     * patterns in the block rather than on a controller was meant to prevent, so both get a test.
     */
    @GameTest(template = "empty8", timeoutTicks = 100)
    public static void patternsSurviveAndDrop(final GameTestHelper helper) {
        final BlockPos pos = new BlockPos(1, 1, 1);
        helper.setBlock(pos, RsmcBlocks.PATTERN_STORAGE.get());
        if (!(helper.getBlockEntity(pos) instanceof PatternStorageBlockEntity storage)) {
            helper.fail("no Pattern Storage block entity");
            return;
        }
        final ItemStack pattern = new ItemStack(rsItem("pattern"));
        storage.patterns().setItem(0, pattern.copy());

        // Round-trip through NBT the way a chunk save and reload does.
        final CompoundTag tag = storage.saveWithoutMetadata(helper.getLevel().registryAccess());
        final PatternStorageBlockEntity reloaded = new PatternStorageBlockEntity(
            helper.absolutePos(pos), helper.getBlockState(pos));
        reloaded.loadWithComponents(tag, helper.getLevel().registryAccess());
        if (reloaded.patterns().getItem(0).isEmpty()) {
            helper.fail("the pattern did not survive a save and reload");
            return;
        }

        if (storage.getDrops().isEmpty()) {
            helper.fail("breaking a Pattern Storage would drop none of its patterns");
            return;
        }
        helper.succeed();
    }

    /** Looks up a Refined Storage item by name, so the test says what it means. */
    private static net.minecraft.world.item.Item rsItem(final String name) {
        return BuiltInRegistries.ITEM.get(ResourceLocation.fromNamespaceAndPath("refinedstorage", name));
    }

    /**
     * The structure's pattern view spans every Pattern Storage block, in a stable order.
     *
     * <p>The arithmetic that maps a screen slot onto "which block, which slot inside it" is the
     * part most likely to be quietly wrong: an off-by-one lands a pattern in the wrong block, which
     * looks completely normal until someone breaks that block and the wrong patterns fall out.
     *
     * <p>Order matters as much as the count. Slots are sorted by position rather than by the order
     * the scan found them, because a player's patterns must not move around in the screen because a
     * chunk reloaded -- and because "which slot is slot 79" has to mean the same thing on the server
     * and the client, which agree on nothing except the world.
     */
    @GameTest(template = "empty8", timeoutTicks = 100)
    public static void theViewSpansEveryPatternStorage(final GameTestHelper helper) {
        // 3x3x6 gives an interior of 1x1x4: room for two storages with CPUs between them.
        buildShellSized(helper, 2, 2, 5);
        helper.setBlock(new BlockPos(1, 1, 1), RsmcBlocks.PATTERN_STORAGE.get());
        helper.setBlock(new BlockPos(1, 1, 2), RsmcBlocks.CPUS.get(CpuTier.ONE_X).get());
        helper.setBlock(new BlockPos(1, 1, 3), RsmcBlocks.PATTERN_STORAGE.get());
        helper.setBlock(new BlockPos(1, 1, 4), RsmcBlocks.CPUS.get(CpuTier.ONE_X).get());

        final int perStorage = StructurePower.PATTERNS_PER_STORAGE;
        final StructurePatterns view =
            StructurePatterns.of(helper.getLevel(), helper.absolutePos(new BlockPos(1, 1, 1)));
        if (view.storageCount() != 2) {
            helper.fail("expected 2 Pattern Storage blocks in the view, got " + view.storageCount());
            return;
        }
        if (view.getContainerSize() != perStorage * 2) {
            helper.fail("expected " + (perStorage * 2) + " slots, got " + view.getContainerSize());
            return;
        }

        // The last slot of the first block and the first slot of the second: the two either side of
        // the boundary, which is where the arithmetic goes wrong if it is going to.
        final ItemStack pattern = new ItemStack(rsItem("pattern"));
        view.setItem(perStorage - 1, pattern.copy());
        view.setItem(perStorage, pattern.copy());

        final BlockPos first = helper.absolutePos(new BlockPos(1, 1, 1));
        final BlockPos second = helper.absolutePos(new BlockPos(1, 1, 3));
        if (!(helper.getLevel().getBlockEntity(first) instanceof PatternStorageBlockEntity a)
            || !(helper.getLevel().getBlockEntity(second) instanceof PatternStorageBlockEntity b)) {
            helper.fail("lost a Pattern Storage block entity");
            return;
        }
        if (a.patterns().getItem(perStorage - 1).isEmpty()) {
            helper.fail("slot " + (perStorage - 1) + " did not land in the first storage block");
            return;
        }
        if (b.patterns().getItem(0).isEmpty()) {
            helper.fail("slot " + perStorage + " did not land in the second storage block");
            return;
        }
        helper.succeed();
    }

    /**
     * A backlog far larger than the old budget drains in a single refresh, not over minutes.
     *
     * <p>The companion to {@code aRepushCostsOnePushPerPatternNotPerSlot}: that one proves empty
     * slots no longer cost anything, this one proves the <em>rate</em> is no longer eight a second.
     * 100 patterns is deliberately more than twelve times the old {@code PATTERN_PUSHES_PER_REFRESH}
     * of 8, so under the old code this could not pass however long it waited -- one refresh moved
     * eight, and the next refresh was a second away.
     *
     * <p>What is asserted is that nothing is left dirty. A dirty slot is one the network has not
     * been told about, so "no dirty slots" is exactly "every pattern is craftable".
     */
    @GameTest(template = "empty8", timeoutTicks = 200)
    public static void awholeBacklogDrainsInOneRefresh(final GameTestHelper helper) {
        buildShellSized(helper, 2, 2, 5);
        helper.setBlock(new BlockPos(1, 1, 1), RsmcBlocks.PATTERN_STORAGE.get());
        helper.setBlock(new BlockPos(1, 1, 2), RsmcBlocks.CPUS.get(CpuTier.ONE_X).get());
        helper.setBlock(new BlockPos(1, 1, 3), RsmcBlocks.PATTERN_STORAGE.get());
        helper.setBlock(new BlockPos(1, 1, 4), RsmcBlocks.CPUS.get(CpuTier.ONE_X).get());

        final BlockPos controller = controllerPos(helper);
        if (controller == null) {
            helper.fail("the test shell did not place a Controller");
            return;
        }
        final BlockPos cable = controller.relative(Direction.WEST);
        helper.setBlock(cable, rsBlock("cable"));
        helper.setBlock(cable.relative(Direction.WEST), rsBlock("creative_controller"));

        final StructurePatterns view =
            StructurePatterns.of(helper.getLevel(), helper.absolutePos(new BlockPos(1, 1, 1)));
        final ItemStack pattern = new ItemStack(rsItem("pattern"));
        final int count = 100;
        for (int i = 0; i < count; i++) {
            view.setItem(i, pattern.copy());
        }

        // Long enough for the structure to form, join and settle. Under the old rate 100 patterns
        // needed about thirteen seconds of refreshes; this deadline is under three.
        helper.runAfterDelay(50L, () -> {
            final StructurePatterns after =
                StructurePatterns.of(helper.getLevel(), helper.absolutePos(new BlockPos(1, 1, 1)));
            if (after.hasDirtySlots()) {
                helper.fail("patterns are still waiting to reach the network after 50 ticks;"
                    + " the drain is rate-limited again");
                return;
            }
            helper.succeed();
        });
    }

    /**
     * A re-push costs one push per <em>pattern</em>, never one per slot.
     *
     * <p>This is the seven-hour bug. {@code markAllDirty} used to mark every slot whether or not it
     * held anything, and the Controller spends its budget of eight per refresh on empty slots
     * exactly as it does on real ones -- pushing a null into a node slot that is already null. Time
     * to become craftable therefore scaled with the size of the box instead of the number of
     * recipes, and a player with a few thousand patterns in a large structure waited hours.
     *
     * <p>The differential is the point: under the old implementation this reports the full capacity
     * rather than the two patterns actually present, so the test fails loudly rather than agreeing
     * with whatever the code happens to do.
     */
    @GameTest(template = "empty8", timeoutTicks = 100)
    public static void aRepushCostsOnePushPerPatternNotPerSlot(final GameTestHelper helper) {
        buildShellSized(helper, 2, 2, 5);
        helper.setBlock(new BlockPos(1, 1, 1), RsmcBlocks.PATTERN_STORAGE.get());
        helper.setBlock(new BlockPos(1, 1, 2), RsmcBlocks.CPUS.get(CpuTier.ONE_X).get());
        helper.setBlock(new BlockPos(1, 1, 3), RsmcBlocks.PATTERN_STORAGE.get());
        helper.setBlock(new BlockPos(1, 1, 4), RsmcBlocks.CPUS.get(CpuTier.ONE_X).get());

        final StructurePatterns view =
            StructurePatterns.of(helper.getLevel(), helper.absolutePos(new BlockPos(1, 1, 1)));
        final int capacity = view.getContainerSize();
        final ItemStack pattern = new ItemStack(rsItem("pattern"));
        // One in each block, so the count cannot be right by only ever looking at the first.
        view.setItem(0, pattern.copy());
        view.setItem(StructurePower.PATTERNS_PER_STORAGE, pattern.copy());

        // Forget what the two inserts dirtied, so what follows measures the re-push alone.
        view.drainDirtySlots(slot -> { });

        // Exactly what a node rebuild and a world load ask for.
        view.markAllDirty();
        final int[] pushes = {0};
        view.drainDirtySlots(slot -> pushes[0]++);

        if (pushes[0] != 2) {
            helper.fail("re-pushing 2 patterns held in " + capacity + " slots cost " + pushes[0]
                + " pushes; empty slots are spending the budget again");
            return;
        }
        helper.succeed();
    }

    /**
     * Only patterns can go into a pattern slot.
     *
     * <p>Reported from in game: shift-clicking a non-pattern moved it into the crafter. The filter
     * is Refined Storage's own -- {@code PatternInventory} tests every stack with
     * {@code PatternProviderItem.isValid} -- so this asks the container the same question the
     * transfer path does, rather than trusting that delegation works.
     */
    @GameTest(template = "empty8", timeoutTicks = 100)
    public static void onlyPatternsFitInPatternSlots(final GameTestHelper helper) {
        buildShellSized(helper, 2, 2, 5);
        helper.setBlock(new BlockPos(1, 1, 1), RsmcBlocks.PATTERN_STORAGE.get());
        helper.setBlock(new BlockPos(1, 1, 2), RsmcBlocks.CPUS.get(CpuTier.ONE_X).get());
        helper.setBlock(new BlockPos(1, 1, 3), RsmcBlocks.PATTERN_STORAGE.get());
        helper.setBlock(new BlockPos(1, 1, 4), RsmcBlocks.CPUS.get(CpuTier.ONE_X).get());

        final StructurePatterns view =
            StructurePatterns.of(helper.getLevel(), helper.absolutePos(new BlockPos(1, 1, 1)));
        if (view.canPlaceItem(0, new ItemStack(Items.COBBLESTONE))) {
            helper.fail("a cobblestone was accepted into a pattern slot");
            return;
        }
        // And the slot in the second storage block, since that goes through the index arithmetic.
        if (view.canPlaceItem(StructurePower.PATTERNS_PER_STORAGE, new ItemStack(Items.COBBLESTONE))) {
            helper.fail("a cobblestone was accepted into the second storage block");
            return;
        }
        // A BLANK pattern is refused too, and that is correct: RS's filter is
        // PatternProviderItem.isValid, which wants an encoded pattern, not merely the right item.
        // Worth asserting rather than assuming -- it is the difference between "only patterns fit"
        // and "only patterns that actually make something fit".
        if (view.canPlaceItem(0, new ItemStack(rsItem("pattern")))) {
            helper.fail("an unencoded pattern was accepted");
            return;
        }
        helper.succeed();
    }

    /**
     * The import takes crafting patterns and leaves processing patterns exactly where they are.
     *
     * <p>Two things are under test and both would fail silently.
     *
     * <p><b>The reflection.</b> Neither RS's {@code AutocrafterBlockEntity} nor Cable Tiers' tiered
     * one exposes its {@code PatternInventory}, so the import finds the field by type -- and under
     * NeoForge every mod is a named <em>module</em>, where {@code setAccessible} on another module's
     * private field is exactly the kind of thing that compiles and then throws. RS's Autocrafter
     * stands in for Cable Tiers' here: both hold the same class, and only one is in a dev run.
     *
     * <p><b>The filter.</b> A processing pattern needs a sink to push its ingredients into. An
     * autocrafter is one; the multiblock is not. Moving one here would leave it advertised as
     * craftable and stalling forever -- so it stays put, still working, in the crafter it came from.
     * Crafting, stonecutter and smithing patterns are all {@code PatternLayout.internal} and all
     * move; only processing is {@code external}.
     * Asked before running the command for real: "I do not wanna run the command and have to figure
     * out where I stole all those processing patterns from."
     */
    @GameTest(template = "empty8", timeoutTicks = 200)
    public static void theImportTakesCraftingPatternsAndLeavesProcessingOnes(
            final GameTestHelper helper) {
        buildShellSized(helper, 2, 2, 5);
        helper.setBlock(new BlockPos(1, 1, 1), RsmcBlocks.PATTERN_STORAGE.get());
        helper.setBlock(new BlockPos(1, 1, 2), RsmcBlocks.CPUS.get(CpuTier.ONE_X).get());
        helper.setBlock(new BlockPos(1, 1, 3), RsmcBlocks.PATTERN_STORAGE.get());
        helper.setBlock(new BlockPos(1, 1, 4), RsmcBlocks.CPUS.get(CpuTier.ONE_X).get());

        final BlockPos controller = controllerPos(helper);
        if (controller == null) {
            helper.fail("the test shell did not place a Controller");
            return;
        }
        final BlockPos cable = controller.relative(Direction.WEST);
        helper.setBlock(cable, rsBlock("cable"));
        helper.setBlock(cable.relative(Direction.WEST), rsBlock("creative_controller"));
        final BlockPos autocrafter = cable.above();
        helper.setBlock(autocrafter, rsBlock("autocrafter"));

        helper.runAfterDelay(40L, () -> {
            final BlockEntity source =
                helper.getLevel().getBlockEntity(helper.absolutePos(autocrafter));
            if (source == null) {
                helper.fail("no Autocrafter block entity");
                return;
            }
            final Container inventory = reachPatterns(source);
            if (inventory == null) {
                helper.fail("could not reach the Autocrafter's PatternInventory by reflection --"
                    + " NeoForge's module system is blocking it, and the import cannot work");
                return;
            }
            // Interleaved, so the filter cannot pass by stopping at the first one it dislikes.
            inventory.setItem(0, craftingPattern());
            inventory.setItem(1, processingPattern());
            inventory.setItem(2, craftingPattern());
            inventory.setItem(3, processingPattern());
            // Not a crafting pattern, and still ours to run -- see stonecutterPattern().
            inventory.setItem(4, stonecutterPattern());

            final Result shape = find(helper);
            final PatternImport.Report report = PatternImport.run(
                helper.getLevel(), helper.absolutePos(new BlockPos(1, 1, 1)), shape, false);
            if (report.failed()) {
                helper.fail("import failed: " + report.failure());
                return;
            }
            if (report.sources() != 1) {
                helper.fail("expected to find 1 autocrafter, found " + report.sources()
                    + " -- the reflection is not reaching the pattern inventory");
                return;
            }
            if (report.moved() != 3) {
                helper.fail("expected 3 patterns to move -- 2 crafting and 1 stonecutter -- got "
                    + report.moved() + " (a pattern that will not resolve also reads as skipped)");
                return;
            }
            if (report.skippedExternal() != 2) {
                helper.fail("expected 2 processing patterns to be skipped, got "
                    + report.skippedExternal());
                return;
            }
            // And they are still THERE, not merely uncounted.
            if (inventory.getItem(1).isEmpty() || inventory.getItem(3).isEmpty()) {
                helper.fail("a processing pattern was taken out of the autocrafter anyway");
                return;
            }
            if (!inventory.getItem(0).isEmpty() || !inventory.getItem(2).isEmpty()) {
                helper.fail("a crafting pattern was left behind in the autocrafter");
                return;
            }
            if (!inventory.getItem(4).isEmpty()) {
                helper.fail("the stonecutter pattern was left behind -- the multiblock runs those,"
                    + " so the filter is matching on the wrong thing");
                return;
            }
            helper.succeed();
        });
    }

    /**
     * The foreign autocrafter's pattern inventory, by the same reflection the import uses.
     *
     * <p>Deliberately the same mechanism rather than a shortcut: if the module system ever blocks
     * it, this fails first and says so, instead of the import silently finding nothing and the test
     * reading as "moved 0".
     *
     * @return null if the field cannot be reached at all
     */
    @Nullable
    private static Container reachPatterns(final BlockEntity blockEntity) {
        for (Class<?> current = blockEntity.getClass(); current != null;
             current = current.getSuperclass()) {
            for (final java.lang.reflect.Field field : current.getDeclaredFields()) {
                if (!com.refinedmods.refinedstorage.common.autocrafting.PatternInventory.class
                    .isAssignableFrom(field.getType())) {
                    continue;
                }
                try {
                    field.setAccessible(true);
                    return (Container) field.get(blockEntity);
                } catch (final ReflectiveOperationException | RuntimeException e) {
                    return null;
                }
            }
        }
        return null;
    }

    // ---- helpers ----

    /**
     * Builds a correct 3x3x4 shell at the template origin, leaving the interior empty.
     *
     * <p>Fills by the same rule the validator uses -- count how many coordinates sit at an extreme
     * -- rather than by a hand-written list of positions. A hand-written list would be a second
     * statement of the shape, and the two could disagree.
     */
    private static void buildShell(final GameTestHelper helper) {
        buildShell(helper, 0);
    }

    /**
     * The same 3x3x4 shell, shifted along x so a test can leave room beside it.
     *
     * <p>Needed because the Controller lands on the first wall slot the fill finds, which is on the
     * -x face -- so a test wanting to plug a cable into it has to keep that column free, and the
     * template has no negative coordinates.
     */
    private static void buildShell(final GameTestHelper helper, final int originX) {
        buildShellSized(helper, originX, originX + 2, 2, 3);
    }

    /** A shell of any size anchored at the origin, for tests that need a bigger interior. */
    private static void buildShellSized(final GameTestHelper helper,
                                        final int maxX, final int maxY, final int maxZ) {
        buildShellSized(helper, 0, maxX, maxY, maxZ);
    }

    private static void buildShellSized(final GameTestHelper helper, final int originX,
                                        final int maxX, final int maxY, final int maxZ) {
        final boolean[] controllerPlaced = {false};
        for (int x = originX; x <= maxX; x++) {
            for (int y = 0; y <= maxY; y++) {
                for (int z = 0; z <= maxZ; z++) {
                    int extremes = 0;
                    if (x == originX || x == maxX) {
                        extremes++;
                    }
                    if (y == 0 || y == maxY) {
                        extremes++;
                    }
                    if (z == 0 || z == maxZ) {
                        extremes++;
                    }
                    final Block block;
                    if (extremes >= 2) {
                        block = RsmcBlocks.FRAME.get();
                    } else if (extremes == 1) {
                        // First wall slot found becomes the Controller, so the shell is legal.
                        block = controllerPlaced[0] ? RsmcBlocks.CASING.get()
                            : RsmcBlocks.CONTROLLER.get();
                        controllerPlaced[0] = true;
                    } else {
                        block = null;
                    }
                    if (block != null) {
                        helper.setBlock(new BlockPos(x, y, z), block);
                    }
                }
            }
        }
    }

    // ---- the Pattern Port ----
    //
    // These are the only tests the item handler has, and they have to be here rather than in a
    // headless suite: the handler is reached through a NeoForge block capability, which is a
    // registration in a live game and not something a plain JVM can stand up. A shape check
    // proving a Port fills a wall slot proves nothing about whether a hopper can find it.
    //
    // buildShell puts the Controller at (0,1,1) -- the first wall slot in its iteration order --
    // so (1,0,2) is a free wall slot in every one of these.

    /**
     * A pattern pushed into the Port ends up in a Pattern Storage block.
     *
     * <p>The whole feature in one test: capability registered, handler found, structure walked,
     * free slot located, pattern written where the screen and the Controller will both see it.
     */
    @GameTest(template = "empty8", timeoutTicks = 100)
    public static void aPatternPipedIntoThePortLandsInStorage(final GameTestHelper helper) {
        buildShell(helper);
        helper.setBlock(new BlockPos(1, 1, 1), RsmcBlocks.CPUS.get(CpuTier.ONE_X).get());
        helper.setBlock(new BlockPos(1, 1, 2), RsmcBlocks.PATTERN_STORAGE.get());
        helper.setBlock(new BlockPos(1, 0, 2), RsmcBlocks.PORT.get());

        final IItemHandler handler = portHandler(helper, new BlockPos(1, 0, 2));
        if (handler == null) {
            helper.fail("no item handler capability on the Pattern Port");
            return;
        }
        final ItemStack leftover = handler.insertItem(0, encodedPattern(), false);
        if (!leftover.isEmpty()) {
            helper.fail("the port refused a pattern into a formed structure");
            return;
        }
        if (!(helper.getBlockEntity(new BlockPos(1, 1, 2))
            instanceof PatternStorageBlockEntity storage)) {
            helper.fail("no pattern storage where one was placed");
            return;
        }
        if (storage.patterns().getItem(0).isEmpty()) {
            helper.fail("the port accepted a pattern and it is not in the storage block");
            return;
        }
        helper.succeed();
    }

    /**
     * A processing pattern offered to the Port is refused, and stays in the pipe.
     *
     * <p>The automation door. A hopper does not read documentation, so "the multiblock does not do
     * processing patterns" has to be something the Port says rather than something the README says.
     *
     * <p>The assertion that matters is the second one: the stack comes <em>back</em>. A refusal that
     * consumed the pattern and dropped it would satisfy "it did not go in" and be far worse than
     * accepting it.
     */
    @GameTest(template = "empty8", timeoutTicks = 100)
    public static void thePortRefusesAProcessingPattern(final GameTestHelper helper) {
        buildShell(helper);
        helper.setBlock(new BlockPos(1, 1, 1), RsmcBlocks.CPUS.get(CpuTier.ONE_X).get());
        helper.setBlock(new BlockPos(1, 1, 2), RsmcBlocks.PATTERN_STORAGE.get());
        helper.setBlock(new BlockPos(1, 0, 2), RsmcBlocks.PORT.get());

        final IItemHandler handler = portHandler(helper, new BlockPos(1, 0, 2));
        if (handler == null) {
            helper.fail("no item handler capability on the Pattern Port");
            return;
        }
        final ItemStack offered = processingPattern();
        final ItemStack leftover = handler.insertItem(0, offered, false);
        if (leftover.isEmpty()) {
            helper.fail("the port took a processing pattern; it has no sink to run one with");
            return;
        }
        if (leftover.getCount() != offered.getCount()) {
            helper.fail("the port refused a processing pattern but did not hand all of it back:"
                + " offered " + offered.getCount() + ", returned " + leftover.getCount());
            return;
        }
        if (!(helper.getBlockEntity(new BlockPos(1, 1, 2))
            instanceof PatternStorageBlockEntity storage)) {
            helper.fail("no pattern storage where one was placed");
            return;
        }
        if (!storage.patterns().getItem(0).isEmpty()) {
            helper.fail("the port said no and put it in anyway");
            return;
        }
        helper.succeed();
    }

    /**
     * The pattern screen refuses a processing pattern, and still takes a crafting one.
     *
     * <p>The by-hand door, asked through the same {@link StructurePatterns} the menu's slots use.
     * Both halves matter: a filter that refuses everything would pass the first assertion, and the
     * bug it hides -- nobody can put any pattern in -- is worse than the one it fixes.
     */
    @GameTest(template = "empty8", timeoutTicks = 100)
    public static void thePatternScreenRefusesAProcessingPattern(final GameTestHelper helper) {
        buildShell(helper);
        helper.setBlock(new BlockPos(1, 1, 1), RsmcBlocks.CPUS.get(CpuTier.ONE_X).get());
        helper.setBlock(new BlockPos(1, 1, 2), RsmcBlocks.PATTERN_STORAGE.get());

        final StructurePatterns patterns =
            StructurePatterns.of(helper.getLevel(), helper.absolutePos(new BlockPos(1, 1, 2)));
        if (patterns.getContainerSize() == 0) {
            helper.fail("no pattern slots in a formed structure");
            return;
        }
        if (patterns.canPlaceItem(0, processingPattern())) {
            helper.fail("a pattern slot accepted a processing pattern");
            return;
        }
        if (patterns.accepts(processingPattern())) {
            helper.fail("accepts() said yes to a processing pattern");
            return;
        }
        if (!patterns.canPlaceItem(0, craftingPattern())) {
            helper.fail("the filter refused a crafting pattern too -- it refuses everything");
            return;
        }
        helper.succeed();
    }

    /**
     * A processing pattern already sitting in storage is never handed to the network node.
     *
     * <p><strong>The backstop, and the only one of these three that helps an existing world.</strong>
     * The doors stop new ones arriving; they do nothing about a pattern a player put in before those
     * doors existed, which is still there on load and would still be advertised, planned and stalled.
     *
     * <p>It is written into the storage block directly, deliberately bypassing every filter, because
     * that is exactly the state a saved world can be in. What the test asserts is the two halves of
     * the chosen fix: <b>the node is not told about it</b>, and <b>the pattern is still in the slot
     * afterwards</b>. Deleting a player's pattern to tidy this up was never on the table.
     */
    @GameTest(template = "empty8", timeoutTicks = 100)
    public static void aProcessingPatternAlreadyInStorageIsNeverAdvertised(
        final GameTestHelper helper) {
        buildShell(helper);
        helper.setBlock(new BlockPos(1, 1, 1), RsmcBlocks.CPUS.get(CpuTier.ONE_X).get());
        helper.setBlock(new BlockPos(1, 1, 2), RsmcBlocks.PATTERN_STORAGE.get());

        if (!(helper.getBlockEntity(new BlockPos(1, 1, 2))
            instanceof PatternStorageBlockEntity storage)) {
            helper.fail("no pattern storage where one was placed");
            return;
        }
        // Straight past canPlaceItem, which is the point.
        storage.patterns().setItem(0, processingPattern());
        storage.patterns().setItem(1, craftingPattern());

        // Real ticks, not a loop of tickNode(). The node starts with zero pattern slots and only
        // grows them when refreshStateOccasionally rebuilds it from the structure -- which is on a
        // schedule, so driving the drain by hand pushes into an array that does not exist yet. The
        // first version of this test did exactly that and failed with "the node has 0 pattern
        // slots", which was the schedule being right and the test being in a hurry.
        helper.runAfterDelay(60L, () -> {
            final BlockPos controllerPos = new BlockPos(0, 1, 1);
            if (!(helper.getBlockEntity(controllerPos)
                instanceof ControllerBlockEntity controller)) {
                helper.fail("no Controller where buildShell puts one");
                return;
            }
            final Object[] pushed = nodePatterns(controller);
            if (pushed == null) {
                helper.fail("could not read the node's patterns by reflection -- NeoForge's module"
                    + " system is blocking it, and this test cannot see what it is asserting");
                return;
            }
            if (pushed.length < 2) {
                helper.fail("the node has " + pushed.length + " pattern slots; expected at"
                    + " least 2");
                return;
            }
            if (pushed[0] != null) {
                helper.fail("a processing pattern was pushed to the network node; a task planned"
                    + " against it would stall forever");
                return;
            }
            if (pushed[1] == null) {
                helper.fail("the crafting pattern beside it was not pushed either -- the filter is"
                    + " rejecting everything, not just processing patterns");
                return;
            }
            if (storage.patterns().getItem(0).isEmpty()) {
                helper.fail("the processing pattern was removed from the slot; it is supposed to"
                    + " stay where its owner left it, merely inert");
                return;
            }
            helper.succeed();
        });
    }

    /**
     * The node's pattern array, which RS keeps private and exposes no reader for.
     *
     * <p>Reflection rather than an accessor because there is no accessor:
     * {@code PatternProviderNetworkNode.patterns} is private with only {@code setPattern} to write
     * it. The alternative is asserting on something downstream -- what the network advertises as
     * craftable -- which needs a live network, energy and a cable, and would turn a test about one
     * filter into a test about half the mod.
     *
     * <p>The same approach {@code PatternImport} takes to reach an autocrafter's inventory, and it
     * works for the same reason. Returns null rather than throwing so the caller can say which of
     * the two things went wrong.
     */
    @Nullable
    private static Object[] nodePatterns(final ControllerBlockEntity controller) {
        try {
            final Field field = PatternProviderNetworkNode.class.getDeclaredField("patterns");
            field.setAccessible(true);
            return (Object[]) field.get(controller.node());
        } catch (final ReflectiveOperationException | RuntimeException e) {
            RSMBAC.LOGGER.error("[rsmbac] test could not read node patterns", e);
            return null;
        }
    }

    /**
     * A port filling a structure loses nothing and overwrites nothing.
     *
     * <p>The question this answers is the one asked before trusting a Port with a base's worth of
     * patterns: <em>can piping them in delete any?</em> A full storage block is filled one insert at
     * a time, every pattern distinguishable from every other, and then all of them are accounted
     * for -- so an insert that silently landed on top of an earlier one, or reported success while
     * writing nothing, shows up as a missing pattern rather than as a passing test.
     *
     * <p>The last insert is refused because the structure is full, which is the other direction that
     * must not lose anything: a refusal has to leave the stack with the pipe.
     */
    @GameTest(template = "empty8", timeoutTicks = 200)
    public static void aPortFillsAStorageWithoutLosingAPattern(final GameTestHelper helper) {
        buildShell(helper);
        helper.setBlock(new BlockPos(1, 1, 1), RsmcBlocks.CPUS.get(CpuTier.ONE_X).get());
        helper.setBlock(new BlockPos(1, 1, 2), RsmcBlocks.PATTERN_STORAGE.get());
        helper.setBlock(new BlockPos(1, 0, 2), RsmcBlocks.PORT.get());

        final IItemHandler handler = portHandler(helper, new BlockPos(1, 0, 2));
        if (handler == null) {
            helper.fail("no item handler capability on the Pattern Port");
            return;
        }
        final int capacity = StructurePower.PATTERNS_PER_STORAGE;
        for (int i = 0; i < capacity; i++) {
            final ItemStack leftover = handler.insertItem(0, encodedPattern(), false);
            if (!leftover.isEmpty()) {
                helper.fail("the port refused pattern " + i + " of " + capacity
                    + " into a structure that still had room");
                return;
            }
        }
        // Full now: the next one must come back rather than be swallowed.
        final ItemStack overflow = handler.insertItem(0, encodedPattern(), false);
        if (overflow.isEmpty()) {
            helper.fail("the port accepted a pattern into a full structure -- it was destroyed");
            return;
        }

        if (!(helper.getBlockEntity(new BlockPos(1, 1, 2))
            instanceof PatternStorageBlockEntity storage)) {
            helper.fail("no pattern storage where one was placed");
            return;
        }
        int found = 0;
        for (int i = 0; i < capacity; i++) {
            if (!storage.patterns().getItem(i).isEmpty()) {
                found++;
            }
        }
        if (found != capacity) {
            helper.fail("piped " + capacity + " patterns in and only " + found
                + " are there; " + (capacity - found) + " were lost or overwritten");
            return;
        }
        helper.succeed();
    }

    /**
     * The insert slot always reads empty, and that is a property worth pinning.
     *
     * <p>It is what stops a Refined Storage External Storage pointed at the Port from listing the
     * crafter's patterns as network items and handing them out. A handler that started reporting
     * its contents here would pass every other test in this file.
     */
    @GameTest(template = "empty8", timeoutTicks = 100)
    public static void thePortNeverShowsWhatItHolds(final GameTestHelper helper) {
        buildShell(helper);
        helper.setBlock(new BlockPos(1, 1, 1), RsmcBlocks.CPUS.get(CpuTier.ONE_X).get());
        helper.setBlock(new BlockPos(1, 1, 2), RsmcBlocks.PATTERN_STORAGE.get());
        helper.setBlock(new BlockPos(1, 0, 2), RsmcBlocks.PORT.get());

        final IItemHandler handler = portHandler(helper, new BlockPos(1, 0, 2));
        if (handler == null) {
            helper.fail("no item handler capability on the Pattern Port");
            return;
        }
        handler.insertItem(0, encodedPattern(), false);
        handler.insertItem(0, encodedPattern(), false);
        if (handler.getSlots() != 2) {
            helper.fail("expected two virtual slots, got " + handler.getSlots());
            return;
        }
        if (!handler.getStackInSlot(0).isEmpty()) {
            helper.fail("the insert slot is advertising its contents");
            return;
        }
        if (handler.getStackInSlot(1).isEmpty()) {
            helper.fail("the extract slot shows nothing after two patterns went in");
            return;
        }
        // One at a time, never the whole inventory: the extract slot is a window, not a listing.
        if (handler.getStackInSlot(1).getCount() != 1) {
            helper.fail("the extract slot is showing more than one pattern");
            return;
        }
        helper.succeed();
    }

    /** What goes in comes back out, last one first, and the rest stay put. */
    @GameTest(template = "empty8", timeoutTicks = 100)
    public static void thePortHandsBackTheLastPattern(final GameTestHelper helper) {
        buildShell(helper);
        helper.setBlock(new BlockPos(1, 1, 1), RsmcBlocks.CPUS.get(CpuTier.ONE_X).get());
        helper.setBlock(new BlockPos(1, 1, 2), RsmcBlocks.PATTERN_STORAGE.get());
        helper.setBlock(new BlockPos(1, 0, 2), RsmcBlocks.PORT.get());

        final IItemHandler handler = portHandler(helper, new BlockPos(1, 0, 2));
        if (handler == null) {
            helper.fail("no item handler capability on the Pattern Port");
            return;
        }
        handler.insertItem(0, encodedPattern(), false);
        handler.insertItem(0, encodedPattern(), false);
        if (handler.extractItem(1, 1, false).isEmpty()) {
            helper.fail("extracting from a port holding two patterns gave nothing");
            return;
        }
        if (!(helper.getBlockEntity(new BlockPos(1, 1, 2))
            instanceof PatternStorageBlockEntity storage)) {
            helper.fail("no pattern storage where one was placed");
            return;
        }
        if (!storage.patterns().getItem(1).isEmpty()) {
            helper.fail("extract took a pattern but slot 1 is still occupied");
            return;
        }
        if (storage.patterns().getItem(0).isEmpty()) {
            helper.fail("extract took the wrong one -- slot 0 should be untouched");
            return;
        }
        helper.succeed();
    }

    /**
     * An unformed structure refuses, rather than swallowing.
     *
     * <p>The direction that matters. A Port that accepted patterns into a half-built box would be
     * quietly destroying them, and nothing else in this file would notice.
     */
    @GameTest(template = "empty8", timeoutTicks = 100)
    public static void anUnformedStructureRefusesPatterns(final GameTestHelper helper) {
        buildShell(helper);
        helper.setBlock(new BlockPos(1, 1, 1), RsmcBlocks.CPUS.get(CpuTier.ONE_X).get());
        helper.setBlock(new BlockPos(1, 0, 2), RsmcBlocks.PORT.get());
        // No Pattern Storage anywhere, so the box is not a structure.

        final IItemHandler handler = portHandler(helper, new BlockPos(1, 0, 2));
        if (handler == null) {
            helper.fail("no item handler capability on the Pattern Port");
            return;
        }
        // A properly encoded one, so the refusal can only be about the structure. A blank pattern
        // is refused by RS's own filter, and this test would then pass without proving anything.
        final ItemStack offered = encodedPattern();
        final ItemStack leftover = handler.insertItem(0, offered, false);
        if (leftover.isEmpty() || leftover.getCount() != offered.getCount()) {
            helper.fail("an unformed structure swallowed a pattern");
            return;
        }
        helper.succeed();
    }

    /** Patterns and nothing else, whatever a pipe thinks it is doing. */
    @GameTest(template = "empty8", timeoutTicks = 100)
    public static void thePortTakesPatternsAndNothingElse(final GameTestHelper helper) {
        buildShell(helper);
        helper.setBlock(new BlockPos(1, 1, 1), RsmcBlocks.CPUS.get(CpuTier.ONE_X).get());
        helper.setBlock(new BlockPos(1, 1, 2), RsmcBlocks.PATTERN_STORAGE.get());
        helper.setBlock(new BlockPos(1, 0, 2), RsmcBlocks.PORT.get());

        final IItemHandler handler = portHandler(helper, new BlockPos(1, 0, 2));
        if (handler == null) {
            helper.fail("no item handler capability on the Pattern Port");
            return;
        }
        final ItemStack cobble = new ItemStack(Items.COBBLESTONE, 8);
        if (handler.isItemValid(0, cobble)) {
            helper.fail("the port says it would take cobblestone");
            return;
        }
        if (handler.insertItem(0, cobble, false).getCount() != 8) {
            helper.fail("the port took cobblestone");
            return;
        }
        // And the extract slot is not an insert slot wearing a hat.
        if (handler.insertItem(1, encodedPattern(), false).isEmpty()) {
            helper.fail("the extract slot accepted an insert");
            return;
        }
        helper.succeed();
    }

    @Nullable
    private static IItemHandler portHandler(final GameTestHelper helper, final BlockPos relative) {
        return helper.getLevel().getCapability(
            Capabilities.ItemHandler.BLOCK, helper.absolutePos(relative), null);
    }

    /**
     * A pattern that a pattern slot will actually take.
     *
     * <p><strong>{@code new ItemStack(rsItem("pattern"))} is not one.</strong> RS's filter is
     * {@code PatternProviderItem.isValid}, which resolves the stack and asks whether a pattern came
     * back -- a blank pattern item resolves to nothing and is refused, which
     * {@link #onlyPatternsFitInPatternSlots} asserts on purpose. The first version of the Port
     * tests used a blank one and failed with "the port refused a pattern into a formed structure",
     * which was the Port being right and the test being wrong.
     *
     * <p><strong>This used to be a processing pattern, and no longer can be.</strong> It was one
     * because a processing pattern carries its own inputs and outputs and so resolves without any
     * particular recipe existing in whatever pack the tests run against -- a good reason, right up
     * until {@link com.wraithhawit.rsmbac.PatternPolicy} began refusing them at every door. A helper
     * named "a pattern a slot will take" that returns the one kind no slot takes is a suite that
     * fails for the right reason and reads like a bug.
     *
     * <p>So it is the crafting pattern now, and the recipe dependency it was avoiding is accepted --
     * as {@link #craftingPattern()} already accepted it. {@link #processingPattern()} is what to
     * reach for when a test wants the refused kind on purpose.
     */
    private static ItemStack encodedPattern() {
        return craftingPattern();
    }

    /**
     * A PROCESSING pattern: valid, resolvable, and refused by this mod everywhere.
     *
     * <p>Not a broken pattern and not a trick -- it is exactly what a player gets from a Pattern
     * Grid set to Processing, and it works perfectly in an autocrafter. The multiblock declines it
     * because it has no sink to push ingredients into, so a task planned against one would stall
     * forever. See {@link com.wraithhawit.rsmbac.PatternPolicy}.
     */
    private static ItemStack processingPattern() {
        final ItemStack stack = new ItemStack(rsItem("pattern"));
        stack.set(DataComponents.INSTANCE.getPatternState(),
            new PatternState(UUID.randomUUID(), PatternType.PROCESSING));
        stack.set(DataComponents.INSTANCE.getProcessingPatternState(), new ProcessingPatternState(
            List.of(Optional.of(new ProcessingPatternState.ProcessingIngredient(
                new ResourceAmount(new ItemResource(Items.COBBLESTONE), 1L), List.of()))),
            List.of(Optional.of(new ResourceAmount(new ItemResource(Items.STONE), 1L)))));
        return stack;
    }

    /**
     * A CRAFTING pattern, which the multiblock can actually run.
     *
     * <p>{@link #encodedPattern()} is deliberately a processing pattern, so that it resolves without
     * any recipe existing. This one has to be the other kind, because the point of the test using it
     * is the difference between the two -- and that means depending on a recipe. One oak log to four
     * oak planks is vanilla, shapeless, and present in every pack that has not deleted it.
     */
    private static ItemStack craftingPattern() {
        final ItemStack stack = new ItemStack(rsItem("pattern"));
        stack.set(DataComponents.INSTANCE.getPatternState(),
            new PatternState(UUID.randomUUID(), PatternType.CRAFTING));
        stack.set(DataComponents.INSTANCE.getCraftingPatternState(), new CraftingPatternState(
            false,
            CraftingInput.ofPositioned(1, 1, List.of(new ItemStack(Items.OAK_LOG)))));
        return stack;
    }

    /**
     * A STONECUTTER pattern, which the multiblock also runs.
     *
     * <p>Here because "processing patterns stay behind" is easy to over-apply into "only crafting
     * patterns move". Refined Storage builds crafting, stonecutter and smithing layouts with
     * {@code PatternLayout.internal} and only processing with {@code external}, so all three of the
     * first kind are ours to run. Asserting one of the less obvious two keeps that true if the
     * filter is ever rewritten.
     */
    private static ItemStack stonecutterPattern() {
        final ItemStack stack = new ItemStack(rsItem("pattern"));
        stack.set(DataComponents.INSTANCE.getPatternState(),
            new PatternState(UUID.randomUUID(), PatternType.STONECUTTER));
        stack.set(DataComponents.INSTANCE.getStonecutterPatternState(), new StonecutterPatternState(
            new ItemResource(Items.STONE), new ItemResource(Items.STONE_BRICKS)));
        return stack;
    }

    /**
     * A job running in the multiblock is written to disk and read back.
     *
     * <h2>The bug this pins</h2>
     *
     * <p>Until 0.11.4 the Controller had no {@code saveAdditional} at all, and Refined Storage
     * saves running tasks in exactly one place: the block entity that owns the pattern provider,
     * by hand. So a job planned in the multiblock died on unload -- confirmed in game on
     * 2026-09-15, where a 1000-cake job rooted here vanished across a clean save-and-quit (no task
     * in the monitor, and the two buckets sitting in its internal storage gone with it) while the
     * same job rooted in a Cable Tiers autocrafter came back.
     *
     * <p>The whole path is exercised: the reflective reach into RS's package-private encoder, the
     * tag the Controller writes, and a <em>separate</em> block entity reading it back. Round-
     * tripping through NBT rather than asserting on the object, because the object was never the
     * part that was broken.
     *
     * <p>In a gametest and not headless because encoding a resource goes through
     * {@code ResourceCodecs}, which dispatches on a registry the platform fills in during mod
     * loading. {@code taskPersistenceCheck} pins the reflective lookup at build time; this pins
     * that it produces something a reload can actually use.
     *
     * <p>The internal storage is asserted <b>by name</b>, because that is the half of the report
     * that costs a player materials: a task that comes back without what it had already extracted
     * is a job that will never finish and a stack that no longer exists anywhere.
     */
    @GameTest(template = "empty8", timeoutTicks = 200)
    public static void aRunningTaskIsJournalledAndReadBack(final GameTestHelper helper) {
        buildShellSized(helper, 2, 2, 4);
        helper.setBlock(new BlockPos(1, 1, 1), RsmcBlocks.CPUS.get(CpuTier.ONE_X).get());
        helper.setBlock(new BlockPos(1, 1, 2), RsmcBlocks.PATTERN_STORAGE.get());
        helper.setBlock(new BlockPos(1, 1, 3), RsmcBlocks.CPUS.get(CpuTier.ONE_X).get());

        final BlockPos controllerPos = controllerPos(helper);
        if (controllerPos == null) {
            helper.fail("the test shell did not place a Controller");
            return;
        }
        // Long enough for the refresh to have built the node at the structure's real capacity, so
        // the task is planted on the node a running crafter would actually have.
        helper.runAfterDelay(60L, () -> {
            if (!(helper.getBlockEntity(controllerPos)
                instanceof ControllerBlockEntity controller)) {
                helper.fail("no ControllerBlockEntity at " + controllerPos);
                return;
            }
            final TaskSnapshot planted = plantedTask();
            controller.node().addTask(new TaskImpl(planted));

            final HolderLookup.Provider registries = helper.getLevel().registryAccess();
            // 0.12.13: jobs live in the TaskJournal, not the chunk (see TaskJournal for the crash
            // that made the chunk the wrong place). The Controller's own NBT keeps only its id.
            final CompoundTag saved = controller.saveWithFullMetadata(registries);
            if (saved.contains("tasks")) {
                helper.fail("the Controller still writes its jobs into its chunk, where a rolling chunk"
                    + " save can put them ahead of the storage they came from");
                return;
            }
            final List<Task> journalled = TaskJournal.get(helper.getLevel().getServer())
                .roundTrip(registries)
                .tasksFor(helper.getLevel().dimension(), helper.absolutePos(controllerPos),
                    controller.journalId());
            if (journalled == null) {
                helper.fail("the journal, written and read back, has no entry for this Controller --"
                    + " either it never registered or TaskPersistence could not reach Refined"
                    + " Storage's encoder (see the log for which)");
                return;
            }
            final List<Task> tasks = journalled;
            if (tasks.size() != 1) {
                helper.fail("saved 1 task and read back " + tasks.size());
                return;
            }
            final Task task = tasks.getFirst();
            if (!task.getId().equals(planted.id())) {
                helper.fail("the task came back as " + task.getId() + ", not " + planted.id());
                return;
            }
            if (!task.getResource().equals(planted.resource()) || task.getAmount() != 4L) {
                helper.fail("the task came back making " + task.getAmount() + "x"
                    + task.getResource() + ", not 4x " + planted.resource());
                return;
            }
            if (!(task instanceof TaskImpl restoredImpl)) {
                helper.fail("the restored task is a " + task.getClass() + ", which cannot be"
                    + " saved again");
                return;
            }
            final TaskSnapshot snapshot = restoredImpl.createSnapshot();
            if (snapshot.internalStorage().get(new ItemResource(Items.WHEAT)) != 3L) {
                helper.fail("the task's internal storage came back holding "
                    + snapshot.internalStorage().get(new ItemResource(Items.WHEAT))
                    + " wheat, not the 3 it had already extracted -- those are the player's items");
                return;
            }
            if (snapshot.patterns().size() != 1 || snapshot.state() != TaskState.RUNNING) {
                helper.fail("the task came back with " + snapshot.patterns().size()
                    + " pattern(s) in state " + snapshot.state() + ", expected 1 and RUNNING");
                return;
            }
            helper.succeed();
        });
    }

    /** Reloads the Controller at {@code controllerPos} from {@code saved}, by hand, as a chunk load would. */
    @Nullable
    private static ControllerBlockEntity reloadController(final GameTestHelper helper, final BlockPos controllerPos,
                                                          @Nullable final CompoundTag saved) {
        final BlockPos absolute = helper.absolutePos(controllerPos);
        final BlockState state = helper.getBlockState(controllerPos);
        helper.getLevel().removeBlockEntity(absolute);
        final BlockEntity fresh = RsmcBlockEntities.CONTROLLER.get().create(absolute, state);
        if (!(fresh instanceof ControllerBlockEntity controller)) {
            return null;
        }
        if (saved != null) {
            controller.loadWithComponents(saved, helper.getLevel().registryAccess());
        }
        helper.getLevel().setBlockEntity(controller);
        return controller;
    }

    /** Builds the 2x2x4 shell the persistence tests use and runs {@code then} once its Controller is up. */
    private static void persistenceRig(final GameTestHelper helper,
                                       final java.util.function.BiConsumer<BlockPos, ControllerBlockEntity> then) {
        buildShellSized(helper, 2, 2, 4);
        helper.setBlock(new BlockPos(1, 1, 1), RsmcBlocks.CPUS.get(CpuTier.ONE_X).get());
        helper.setBlock(new BlockPos(1, 1, 2), RsmcBlocks.PATTERN_STORAGE.get());
        helper.setBlock(new BlockPos(1, 1, 3), RsmcBlocks.CPUS.get(CpuTier.ONE_X).get());
        final BlockPos controllerPos = controllerPos(helper);
        if (controllerPos == null) {
            helper.fail("the test shell did not place a Controller");
            return;
        }
        helper.runAfterDelay(60L, () -> {
            if (!(helper.getBlockEntity(controllerPos) instanceof ControllerBlockEntity controller)) {
                helper.fail("no ControllerBlockEntity at " + controllerPos);
                return;
            }
            then.accept(controllerPos, controller);
        });
    }

    /**
     * A world saved before 0.12.13 has its jobs in the Controller's NBT and no journal entry for it.
     * They are restored from there, and written back to the chunk until the journal has saved them,
     * so a rolling chunk save in between cannot erase the only copy.
     */
    @GameTest(template = "empty8", timeoutTicks = 200)
    public static void aWorldFromBeforeTheJournalKeepsItsJobs(final GameTestHelper helper) {
        persistenceRig(helper, (controllerPos, controller) -> {
            final HolderLookup.Provider registries = helper.getLevel().registryAccess();
            final TaskSnapshot planted = jobWaitingForGlass();
            final CompoundTag legacy = controller.saveWithFullMetadata(registries);
            legacy.remove("journal_id");
            legacy.put("tasks", TaskPersistence.encodeAll(List.of(new TaskImpl(planted))));
            final ControllerBlockEntity restored = reloadController(helper, controllerPos, legacy);
            if (restored == null) {
                helper.fail("could not reload the Controller");
                return;
            }
            final List<Task> tasks = restored.runningTasks();
            if (tasks.size() != 1 || !tasks.getFirst().getId().equals(planted.id())) {
                helper.fail("a pre-journal world's job did not come back: " + tasks.size() + " task(s)");
                return;
            }
            final net.minecraft.nbt.Tag originalCopy = legacy.get("tasks");
            if (!originalCopy.equals(restored.saveWithFullMetadata(registries).get("tasks"))) {
                helper.fail("the migrated jobs left the chunk (or changed) before the journal file held them");
                return;
            }
            // Serialising the journal is not the file being written: the copy must survive it...
            TaskJournal.get(helper.getLevel().getServer()).save(new CompoundTag(), registries);
            final CompoundTag afterSave = restored.saveWithFullMetadata(registries);
            if (!originalCopy.equals(afterSave.get("tasks"))) {
                helper.fail("a journal save that only serialised (no disk acknowledgement) dropped the chunk's"
                    + " only crash-recoverable copy");
                return;
            }
            // ...and an unload/reload in the same session, which hits the in-memory entry.
            final ControllerBlockEntity again = reloadController(helper, controllerPos, afterSave);
            if (again == null) {
                helper.fail("could not reload the Controller a second time");
                return;
            }
            final long copies = again.runningTasks().stream().filter(t -> t.getId().equals(planted.id())).count();
            if (copies != 1 || again.runningTasks().size() != 1) {
                helper.fail("after a same-session reload the job is there " + copies + " time(s) among "
                    + again.runningTasks().size());
                return;
            }
            if (!originalCopy.equals(again.saveWithFullMetadata(registries).get("tasks"))) {
                helper.fail("a same-session reload dropped the chunk's copy before the journal file held it");
                return;
            }
            helper.succeed();
        });
    }

    /** The migrating copy also survives a rebuild (the structure resized) before the first journal save. */
    @GameTest(template = "empty8", timeoutTicks = 300)
    public static void aMigratingControllerKeepsItsChunkCopyThroughAResize(final GameTestHelper helper) {
        persistenceRig(helper, (controllerPos, controller) -> {
            final HolderLookup.Provider registries = helper.getLevel().registryAccess();
            final TaskSnapshot planted = jobWaitingForGlass();
            final CompoundTag legacy = controller.saveWithFullMetadata(registries);
            legacy.remove("journal_id");
            legacy.put("tasks", TaskPersistence.encodeAll(List.of(new TaskImpl(planted))));
            final ControllerBlockEntity migrating = reloadController(helper, controllerPos, legacy);
            if (migrating == null) {
                helper.fail("could not reload the Controller");
                return;
            }
            helper.setBlock(new BlockPos(1, 1, 1), RsmcBlocks.PATTERN_STORAGE.get());
            helper.runAfterDelay(80L, () -> {
                if (!(helper.getBlockEntity(controllerPos) instanceof ControllerBlockEntity after) || after == migrating) {
                    helper.fail("the Controller was not rebuilt, so this proves nothing about the hand-over");
                    return;
                }
                final long copies = after.runningTasks().stream().filter(t -> t.getId().equals(planted.id())).count();
                if (copies != 1 || !legacy.get("tasks").equals(after.saveWithFullMetadata(registries).get("tasks"))) {
                    helper.fail("after the resize: job present " + copies + " time(s); chunk copy kept: "
                        + after.saveWithFullMetadata(registries).contains("tasks"));
                    return;
                }
                helper.succeed();
            });
        });
    }

    /**
     * A block entity replaced in place without the old one being removed first: the newcomer can join
     * the level before the old one's setRemoved, so the jobs have to move at registration.
     */
    @GameTest(template = "empty8", timeoutTicks = 200)
    public static void aControllerReplacedInPlaceHandsOverItsJobs(final GameTestHelper helper) {
        persistenceRig(helper, (controllerPos, controller) -> {
            final HolderLookup.Provider registries = helper.getLevel().registryAccess();
            final TaskSnapshot planted = jobWaitingForGlass();
            controller.node().addTask(new TaskImpl(planted));
            final CompoundTag saved = controller.saveWithFullMetadata(registries);
            // Without its saved size, so the newcomer does not join the network inside clearRemoved while
            // the old container is still on it (RS refuses two containers at one position; that ordering
            // is RS's, not the journal's). What this test is about is the jobs, which move at registration.
            saved.remove("capacity");
            final BlockPos absolute = helper.absolutePos(controllerPos);
            final BlockEntity fresh = RsmcBlockEntities.CONTROLLER.get().create(absolute, helper.getBlockState(controllerPos));
            if (!(fresh instanceof ControllerBlockEntity replacement)) {
                helper.fail("could not build a replacement Controller");
                return;
            }
            replacement.loadWithComponents(saved, registries);
            // What LevelChunk.setBlockEntity does to the newcomer before it removes the old one: setLevel,
            // clearRemoved. Done by hand and without the swap itself, because RS cannot remove a container
            // once another block entity answers its capability at that position (a direct swap fails inside
            // RS whatever this mod does; vanilla setBlock, /clone and structures remove the old one first).
            replacement.setLevel(helper.getLevel());
            replacement.clearRemoved();
            final long copies = replacement.runningTasks().stream().filter(t -> t.getId().equals(planted.id())).count();
            if (copies != 1) {
                helper.fail("the replacement holds the job " + copies + " time(s)");
                return;
            }
            helper.succeed();
        });
    }

    /** /clone and /data merge apply NBT after placement: the registered journal id must not change. */
    @GameTest(template = "empty8", timeoutTicks = 200)
    public static void nbtAppliedAfterPlacementKeepsTheJournalId(final GameTestHelper helper) {
        persistenceRig(helper, (controllerPos, controller) -> {
            final HolderLookup.Provider registries = helper.getLevel().registryAccess();
            final java.util.UUID registered = controller.journalId();
            final CompoundTag other = controller.saveWithFullMetadata(registries);
            other.putUUID("journal_id", java.util.UUID.randomUUID());
            other.put("tasks", TaskPersistence.encodeAll(List.of(new TaskImpl(jobWaitingForGlass()))));
            controller.loadWithComponents(other, registries);
            if (!controller.journalId().equals(registered) || !controller.runningTasks().isEmpty()) {
                helper.fail("NBT applied to a registered Controller changed its journal id or brought jobs in");
                return;
            }
            helper.succeed();
        });
    }

    /** An empty journal entry is an answer: older jobs left in the chunk must not come back. */
    @GameTest(template = "empty8", timeoutTicks = 200)
    public static void anEmptyJournalEntryBeatsStaleChunkJobs(final GameTestHelper helper) {
        persistenceRig(helper, (controllerPos, controller) -> {
            final HolderLookup.Provider registries = helper.getLevel().registryAccess();
            final CompoundTag saved = controller.saveWithFullMetadata(registries);
            saved.put("tasks", TaskPersistence.encodeAll(List.of(new TaskImpl(jobWaitingForGlass()))));
            final ControllerBlockEntity restored = reloadController(helper, controllerPos, saved);
            if (restored == null) {
                helper.fail("could not reload the Controller");
                return;
            }
            if (!restored.runningTasks().isEmpty()) {
                helper.fail("a finished-and-gone job came back from the chunk although the journal says"
                    + " this Controller has none");
                return;
            }
            helper.succeed();
        });
    }

    /**
     * A Controller placed where another stood does not inherit its jobs, even when the journal still
     * holds them (a crash before the next save leaves exactly that).
     */
    @GameTest(template = "empty8", timeoutTicks = 200)
    public static void aControllerPlacedWhereOneStoodDoesNotInheritItsJobs(final GameTestHelper helper) {
        persistenceRig(helper, (controllerPos, controller) -> {
            controller.node().addTask(new TaskImpl(jobWaitingForGlass()));
            final java.util.UUID oldId = controller.journalId();
            // No NBT: a brand-new block entity, as placing a Controller makes.
            final ControllerBlockEntity placed = reloadController(helper, controllerPos, null);
            if (placed == null) {
                helper.fail("could not place a new Controller block entity");
                return;
            }
            if (!placed.runningTasks().isEmpty() || placed.journalId().equals(oldId)) {
                helper.fail("a new Controller took over " + placed.runningTasks().size()
                    + " job(s) from the one that stood here before");
                return;
            }
            helper.succeed();
        });
    }

    /**
     * A job survives the structure growing under it.
     *
     * <h2>The second half of the same hole</h2>
     *
     * <p>{@code PatternProviderNetworkNode} fixes its pattern capacity at construction, so adding a
     * Pattern Storage block means a new node -- and, because a container cannot be removed while
     * its block entity still answers, a whole new block entity. That path was written when nothing
     * on the Controller was worth keeping, and its comment said so.
     *
     * <p>Tasks made that false, and in a nastier way than the reload did: no reboot is involved, so
     * a player extending a busy crafter would simply watch every job disappear. Fixing only the
     * save would have left this, and it would have read as the same bug coming back.
     *
     * <p>The test asserts that the block entity really was replaced before asserting the task
     * survived. Without that it would pass just as happily against a build where the resize never
     * happened, which is the failure mode this whole file is careful about.
     */
    @GameTest(template = "empty8", timeoutTicks = 300)
    public static void aRunningTaskSurvivesTheStructureGrowing(final GameTestHelper helper) {
        buildShellSized(helper, 2, 2, 4);
        helper.setBlock(new BlockPos(1, 1, 1), RsmcBlocks.CPUS.get(CpuTier.ONE_X).get());
        helper.setBlock(new BlockPos(1, 1, 2), RsmcBlocks.PATTERN_STORAGE.get());
        helper.setBlock(new BlockPos(1, 1, 3), RsmcBlocks.CPUS.get(CpuTier.ONE_X).get());

        final BlockPos controllerPos = controllerPos(helper);
        if (controllerPos == null) {
            helper.fail("the test shell did not place a Controller");
            return;
        }
        helper.runAfterDelay(60L, () -> {
            if (!(helper.getBlockEntity(controllerPos)
                instanceof ControllerBlockEntity before)) {
                helper.fail("no ControllerBlockEntity at " + controllerPos);
                return;
            }
            final TaskSnapshot planted = plantedTask();
            before.node().addTask(new TaskImpl(planted));

            // One more Pattern Storage block: 54 slots to 108, which is a capacity change and
            // therefore a rebuilt node on a rebuilt block entity.
            helper.setBlock(new BlockPos(1, 1, 1), RsmcBlocks.PATTERN_STORAGE.get());

            helper.runAfterDelay(60L, () -> {
                if (!(helper.getBlockEntity(controllerPos)
                    instanceof ControllerBlockEntity after)) {
                    helper.fail("no ControllerBlockEntity at " + controllerPos + " after the"
                        + " structure grew");
                    return;
                }
                if (after == before) {
                    helper.fail("the block entity was never rebuilt, so this test proved nothing"
                        + " about carrying tasks across a rebuild");
                    return;
                }
                final List<Task> tasks = after.runningTasks();
                if (tasks.size() != 1) {
                    helper.fail("the structure grew by one Pattern Storage block and the running"
                        + " job count went from 1 to " + tasks.size());
                    return;
                }
                if (!tasks.getFirst().getId().equals(planted.id())) {
                    helper.fail("a task survived, but not the one that was running: "
                        + tasks.getFirst().getId() + " instead of " + planted.id());
                    return;
                }
                helper.succeed();
            });
        });
    }

    /**
     * A restored job is reported to the network <em>once</em>.
     *
     * <h2>The crash this pins</h2>
     *
     * <p>Wraith, 2026-09-16, ATM10(3): a 1000x lava lamp job was saved and restored correctly --
     * back at 57.2% with its whole tree intact, which is 0.11.4 working -- and then opening the
     * autocrafting monitor threw the player out of the world with
     * {@code IllegalStateException: Duplicate key <task id>}.
     * {@code AbstractAutocraftingMonitorContainerMenu} collects statuses into a map keyed by
     * {@code TaskId}, and {@code AutocraftingNetworkComponentImpl} builds that list by flat-mapping
     * {@code getTaskStatuses()} across <b>every provider</b>. Two providers holding the same task is
     * two identical statuses, and the menu refuses to open.
     *
     * <h2>Why two providers</h2>
     *
     * <p>Refined Storage reaches the Controller through a capability that hands out a container
     * wrapping <em>whatever {@code node} is at that moment</em>. On a chunk load a neighbouring
     * cable's network rebuild can take that container while the node is still the empty starting one
     * -- and {@code loadAdditional} has just put the restored task on exactly that node. The first
     * refresh then builds the correctly-sized node and initialises a <b>second</b> container, so the
     * task is on the network twice.
     *
     * <p>None of this was visible before 0.11.4. The starting node held no patterns and no tasks, so
     * a stale provider contributed nothing to anything. Carrying a task onto the new node without
     * the old one letting go is what turned an invisible spare into a crash.
     *
     * <p>The test simulates the load by hand -- save, drop the block entity, load into a fresh one,
     * and let Refined Storage take the container <em>before</em> the first refresh, which is the
     * ordering that matters. Calling {@code containerProvider().initialize(...)} directly is exactly
     * what RS does through the capability, and it deliberately leaves {@code joinedNetwork} false,
     * because RS taking a container is not something this block entity is told about. That desync is
     * the bug.
     */
    @GameTest(template = "empty8", timeoutTicks = 400)
    public static void aRestoredTaskIsReportedToTheNetworkOnce(final GameTestHelper helper) {
        buildShell(helper, 1);
        helper.setBlock(new BlockPos(2, 1, 1), RsmcBlocks.CPUS.get(CpuTier.ONE_X).get());
        helper.setBlock(new BlockPos(2, 1, 2), RsmcBlocks.PATTERN_STORAGE.get());

        final BlockPos controllerPos = controllerPos(helper);
        if (controllerPos == null) {
            helper.fail("the test shell did not place a Controller");
            return;
        }
        // A real network, because the whole question is what the network thinks it has.
        final BlockPos cable = controllerPos.relative(Direction.WEST);
        helper.setBlock(cable, rsBlock("cable"));
        helper.setBlock(cable.relative(Direction.WEST), rsBlock("creative_controller"));

        helper.runAfterDelay(60L, () -> {
            if (!(helper.getBlockEntity(controllerPos)
                instanceof ControllerBlockEntity controller)) {
                helper.fail("no ControllerBlockEntity at " + controllerPos);
                return;
            }
            // A job waiting on an external machine, so it stays on the network for the whole test.
            // plantedTask() (4 cakes from 3 wheat) cannot step: RS 2.0.9 throws in
            // calculateIterationInputs and REMOVES it, so the old version of this test saw 0
            // statuses and failed for a reason that had nothing to do with restoring tasks.
            final TaskSnapshot planted = jobWaitingForGlass();
            controller.node().addTask(new TaskImpl(planted));

            final HolderLookup.Provider registries = helper.getLevel().registryAccess();
            final CompoundTag saved = controller.saveWithFullMetadata(registries);
            // As a world saved before 0.11.6 would be. With a saved size the Controller joins in
            // clearRemoved and RS never gets to take a container around the starting node first --
            // which is the scenario this test exists for, and which still happens to every
            // Controller that loads without one.
            saved.remove("capacity");

            // The reload, by hand. Dropping the block entity under a block that still stands is
            // deliberate and legal: it is exactly what requestRecreate does. It is NOT the source of
            // RS's "The removed container should be present in the removed entries" error -- an
            // earlier version of this comment claimed it was, and the test was rewritten to break
            // and re-place the block instead, which sent it down an unform/reform path and hid the
            // assertion behind a server crash. The real source was the orphaned container that
            // ensureCapacity's flag check now closes.
            //
            // And not break-and-replace for a second reason: a structure that unforms and reforms
            // joins through joinNetworkIfNeeded and resizes through requestRecreate, which is a
            // different load path from the one the crash report took.
            final BlockPos absolute = helper.absolutePos(controllerPos);
            final BlockState state = helper.getBlockState(controllerPos);
            helper.getLevel().removeBlockEntity(absolute);
            final BlockEntity reloaded = RsmcBlockEntities.CONTROLLER.get().create(absolute, state);
            if (!(reloaded instanceof ControllerBlockEntity restored)) {
                helper.fail("could not build a second Controller block entity to load into");
                return;
            }
            restored.loadWithComponents(saved, registries);
            helper.getLevel().setBlockEntity(restored);
            // Refined Storage, taking the container off the capability before we have refreshed --
            // which is what NetworkBuilderImpl.mergeNetworksOfNodes does to every container a
            // neighbouring cable's initialise discovers.
            restored.containerProvider().initialize(helper.getLevel(), null);

            helper.runAfterDelay(80L, () -> {
                if (!(helper.getBlockEntity(controllerPos)
                    instanceof ControllerBlockEntity after)) {
                    helper.fail("no ControllerBlockEntity at " + controllerPos + " after the"
                        + " simulated reload");
                    return;
                }
                final Network network = after.node().getNetwork();
                if (network == null) {
                    helper.fail("the restored Controller never joined a network, so this test"
                        + " cannot see what it is asserting");
                    return;
                }
                final List<TaskStatus> statuses = network
                    .getComponent(AutocraftingNetworkComponent.class)
                    .getStatuses();
                final long held = after.runningTasks().stream()
                    .filter(task -> task.getId().equals(planted.id()))
                    .count();
                if (held != 1L || after.runningTasks().size() != 1) {
                    helper.fail("the restored Controller holds " + after.runningTasks().size()
                        + " task(s), " + held + " of them the saved job " + planted.id()
                        + " -- the save lost or duplicated it");
                    return;
                }
                if (statuses.size() != 1) {
                    helper.fail("the network reports " + statuses.size() + " statuses for 1"
                        + " restored job. More than one is the Duplicate key crash: the"
                        + " autocrafting monitor maps them by task id and refuses to open.");
                    return;
                }
                if (!statuses.getFirst().info().id().equals(planted.id())) {
                    helper.fail("the network reports a different job: "
                        + statuses.getFirst().info().id() + " instead of " + planted.id());
                    return;
                }
                helper.succeed();
            });
        });
    }

    /**
     * A restored job catches its machine's output from the first tick after load.
     *
     * <h2>What this pins</h2>
     *
     * <p>Wraith, 2026-09-16, ATM10(3), rsmbac 0.11.5: a 1000x lava lamp job saved and restored
     * across a quit, made all 1000 lamps, and then never finished. The plan asked for 63 furnace
     * batches of 64 glass, 4,032 in all; 4,000 were used and the job held 30, so it had received
     * 4,030. The last batch sat at 62 of 64 forever, and the missing 2 glass were loose in storage.
     *
     * <p>A job only catches an output that is inserted <em>while it is listening</em>
     * ({@code TaskImpl.beforeInsert}, via the storage listener that {@code setNetwork} attaches).
     * The rest is timing, all of it in Refined Storage's source:
     *
     * <ul>
     *   <li>RS never joins a container straight away. {@code initializeNetworkNodeContainer} queues
     *       the join with {@code ServerListener.queue}, and the queue drains on
     *       {@code ServerTickEvent.Pre} -- the start of the next tick, before any block entity
     *       ticks.</li>
     *   <li>RS's and Cable Tiers' crafters queue their join in {@code clearRemoved}, as they load. So
     *       they are on the network before the first block entity tick after load.</li>
     *   <li>0.11.5's Controller queued nothing on load. Its first scan runs on its first block entity
     *       tick, and only <em>then</em> queues a join, which drains a tick later.</li>
     * </ul>
     *
     * <p>That leaves exactly one tick in which a neighbouring crafter is importing into storage and
     * our job is not listening -- the tick in which a Cable Tiers crafter makes its first imports.
     *
     * <h2>How the test is timed</h2>
     *
     * <p>The reload happens inside a test callback. The output is inserted <b>one tick later</b>. By
     * then a Controller that queued its join as it loaded has been drained onto the network at
     * that tick's {@code Pre}; one that waits for its first scan cannot have been, whichever order
     * the block entity and test phases run in within the tick. No power, so the node stays inactive
     * and the planted job is never stepped -- this is about listening, not crafting.
     */
    @GameTest(template = "empty8", timeoutTicks = 400)
    public static void aRestoredJobCatchesOutputOnTheFirstTickAfterLoad(
        final GameTestHelper helper) {
        buildShell(helper, 1);
        helper.setBlock(new BlockPos(2, 1, 1), RsmcBlocks.CPUS.get(CpuTier.ONE_X).get());
        helper.setBlock(new BlockPos(2, 1, 2), RsmcBlocks.PATTERN_STORAGE.get());

        final BlockPos controllerPos = controllerPos(helper);
        if (controllerPos == null) {
            helper.fail("the test shell did not place a Controller");
            return;
        }
        // A cable, so there is a network that outlives the Controller being reloaded -- the thing a
        // neighbouring crafter would be importing into.
        final BlockPos cable = controllerPos.relative(Direction.WEST);
        helper.setBlock(cable, rsBlock("cable"));

        helper.runAfterDelay(60L, () -> {
            if (!(helper.getBlockEntity(controllerPos)
                instanceof ControllerBlockEntity controller)) {
                helper.fail("no ControllerBlockEntity at " + controllerPos);
                return;
            }
            final TaskSnapshot planted = jobWaitingForGlass();
            controller.node().addTask(new TaskImpl(planted));

            final HolderLookup.Provider registries = helper.getLevel().registryAccess();
            final CompoundTag saved = controller.saveWithFullMetadata(registries);

            final BlockPos absolute = helper.absolutePos(controllerPos);
            final BlockState state = helper.getBlockState(controllerPos);
            helper.getLevel().removeBlockEntity(absolute);
            final BlockEntity reloaded = RsmcBlockEntities.CONTROLLER.get().create(absolute, state);
            if (!(reloaded instanceof ControllerBlockEntity restored)) {
                helper.fail("could not build a second Controller block entity to load into");
                return;
            }
            restored.loadWithComponents(saved, registries);
            // Calls clearRemoved, exactly as a chunk load does.
            helper.getLevel().setBlockEntity(restored);

            helper.runAfterDelay(1L, () -> {
                final Network network = cableNetwork(helper, cable);
                if (network == null) {
                    helper.fail("the cable beside the Controller has no network, so there is"
                        + " nothing to insert into");
                    return;
                }
                final ItemResource glass = new ItemResource(Items.GLASS);
                network.getComponent(StorageNetworkComponent.class)
                    .insert(glass, 2L, Action.EXECUTE, Actor.EMPTY);

                final long caught = restored.runningTasks().stream()
                    .filter(TaskImpl.class::isInstance)
                    .map(TaskImpl.class::cast)
                    .mapToLong(task -> task.createSnapshot().internalStorage().get(glass))
                    .sum();
                if (caught != 2L) {
                    helper.fail("one tick after load, 2 glass went into storage and the restored"
                        + " job caught " + caught + ". Its node "
                        + (restored.node().getNetwork() == null
                            ? "had not joined a network yet" : "was on a network")
                        + ". That is the lava lamp job that made all 1000 lamps and never"
                        + " finished: the output landed before the job was listening.");
                    return;
                }
                helper.succeed();
            });
        });
    }

    /**
     * Refined Storage really steps the structure's tasks through the budget, and the budget really
     * sees their outputs land.
     *
     * <p>The headless check proves the arithmetic against a model of RS's loop. This proves the
     * model is wired to the real thing: the node holds a {@link BudgetedStepBehavior} (read back
     * reflectively, because RS keeps the field private), the grants RS asked for were counted, and
     * the cakes that reached network storage were seen as landed -- the evidence the budget grows
     * grants from. If the storage reading were broken, crafting would still work and grants would
     * just never grow past a cold one, which no other test would notice.
     */
    @GameTest(template = "empty8", timeoutTicks = 300)
    public static void refinedStorageStepsThroughTheBudgetAndOutputsLand(final GameTestHelper helper) {
        buildShell(helper, 1);
        helper.setBlock(new BlockPos(2, 1, 1), RsmcBlocks.CPUS.get(CpuTier.SIXTY_FOUR_X).get());
        helper.setBlock(new BlockPos(2, 1, 2), RsmcBlocks.PATTERN_STORAGE.get());

        final BlockPos controllerPos = controllerPos(helper);
        if (controllerPos == null) {
            helper.fail("the test shell did not place a Controller");
            return;
        }
        final BlockPos cable = controllerPos.relative(Direction.WEST);
        helper.setBlock(cable, rsBlock("cable"));
        helper.setBlock(cable.relative(Direction.WEST), rsBlock("creative_controller"));
        helper.setBlock(cable.above(), rsBlock("creative_storage_block"));

        helper.runAfterDelay(60L, () -> {
            if (!(helper.getBlockEntity(controllerPos)
                instanceof ControllerBlockEntity controller)) {
                helper.fail("no ControllerBlockEntity at " + controllerPos);
                return;
            }
            final long grantedBefore = controller.budgetTelemetry().totalGranted();
            final long landedBefore = controller.budgetTelemetry().totalLanded();
            controller.node().addTask(new TaskImpl(cakeJob(5)));

            helper.runAfterDelay(40L, () -> {
                final Network network = cableNetwork(helper, cable);
                if (network == null) {
                    helper.fail("the cable beside the Controller has no network");
                    return;
                }
                final long cakes = network.getComponent(StorageNetworkComponent.class)
                    .get(new ItemResource(Items.CAKE));
                final CraftingBudget.Telemetry t = controller.budgetTelemetry();
                final Object installed;
                try {
                    final Field field = PatternProviderNetworkNode.class.getDeclaredField("stepBehavior");
                    field.setAccessible(true);
                    installed = field.get(controller.node());
                } catch (final ReflectiveOperationException e) {
                    helper.fail("could not read the node's step behaviour: " + e);
                    return;
                }
                if (!(installed instanceof BudgetedStepBehavior budgeted)) {
                    helper.fail("Refined Storage holds a " + installed + ", not the budgeted"
                        + " behaviour, so the budget is not what it is stepping through");
                    return;
                }
                if (cakes != 5L) {
                    helper.fail("the job made " + cakes + " of 5 cakes in 40 ticks");
                    return;
                }
                if (t.totalGranted() - grantedBefore < 5L) {
                    helper.fail("5 cakes were made but only " + (t.totalGranted() - grantedBefore)
                        + " steps were granted: RS is not asking the budget");
                    return;
                }
                if (t.totalLanded() - landedBefore != 5L) {
                    helper.fail("5 cakes reached storage but the budget saw "
                        + (t.totalLanded() - landedBefore) + " land, so it can never confirm work"
                        + " and grants would stay cold forever");
                    return;
                }
                // Outside a tick: bounded, and it records nothing.
                final long ticks = t.totalTicks();
                final int outside = budgeted.getSteps(null);
                final long budgetNanos = Config.budgetNanos();
                if (budgetNanos > 0L && outside > CraftingBudget.coldGrant(budgetNanos)) {
                    helper.fail("a grant asked for outside a tick was " + outside
                        + ", more than a cold one");
                    return;
                }
                if (controller.budgetTelemetry().totalTicks() != ticks) {
                    helper.fail("a grant outside a tick changed the budget's books");
                    return;
                }
                helper.succeed();
            });
        });
    }

    /**
     * A structure that loads at its saved size still hands its patterns to the network.
     *
     * <p>The risk this guards is specific to 0.11.6. When the saved size matches the scan,
     * {@code ensureCapacity} returns early -- and that early return skips the Controller's own
     * {@code markAllDirty}, which is what queued every pattern for pushing on a normal load. They
     * are still pushed because loading a Pattern Storage block queues every stored pattern itself,
     * by two independent routes: RS's {@code ContainerUtil.read} restores each slot through
     * {@code PatternInventory.setItem}, which fires the inventory listener; and the block's own
     * {@code loadAdditional} calls {@code markAllDirty} regardless. That is code in another class,
     * and in another mod, standing between a reload and "a crafter that silently has no patterns",
     * so it is asserted rather than assumed.
     *
     * <p>Verified by switching the routes off. With only {@code markAllDirty} gone, this test still
     * passed -- which is how the listener route was found, after a comment here had claimed the
     * explicit call was the only one. With both gone it fails with "holds no patterns", and it was
     * the only test in the suite that did: nothing else covers a runtime pattern insert being pushed
     * through the listener either.
     *
     * <p>Both blocks are reloaded, because both are on a real chunk load: reloading only the
     * Controller would leave the storage's slots already drained, and the test would fail for a
     * reason no world can produce.
     *
     * <p>The test also checks the Controller was <em>not</em> rebuilt. A rebuild re-queues every
     * pattern itself, so without that check this would pass just as happily on a cache miss and
     * prove nothing about the path it is named for.
     */
    @GameTest(template = "empty8", timeoutTicks = 400)
    public static void aStructureLoadedAtItsSavedSizeStillPushesItsPatterns(
        final GameTestHelper helper) {
        buildShell(helper);
        helper.setBlock(new BlockPos(1, 1, 1), RsmcBlocks.CPUS.get(CpuTier.ONE_X).get());
        final BlockPos storagePos = new BlockPos(1, 1, 2);
        helper.setBlock(storagePos, RsmcBlocks.PATTERN_STORAGE.get());
        if (!(helper.getBlockEntity(storagePos) instanceof PatternStorageBlockEntity storage)) {
            helper.fail("no pattern storage where one was placed");
            return;
        }
        storage.patterns().setItem(0, craftingPattern());

        helper.runAfterDelay(60L, () -> {
            final BlockPos controllerPos = new BlockPos(0, 1, 1);
            if (!(helper.getBlockEntity(controllerPos)
                instanceof ControllerBlockEntity controller)) {
                helper.fail("no Controller where buildShell puts one");
                return;
            }
            if (!anyPattern(nodePatterns(controller))) {
                helper.fail("the pattern was never pushed even before the reload, so this test"
                    + " cannot say anything about the reload");
                return;
            }

            final HolderLookup.Provider registries = helper.getLevel().registryAccess();
            final CompoundTag savedStorage = storage.saveWithFullMetadata(registries);
            final CompoundTag savedController = controller.saveWithFullMetadata(registries);
            if (savedController.getInt("capacity") <= 0) {
                helper.fail("a formed structure saved no capacity, so the reload below cannot take"
                    + " the saved-size path this test is about");
                return;
            }

            // Both blocks, storage first, as a chunk load would bring them back.
            final BlockPos storageAbsolute = helper.absolutePos(storagePos);
            final BlockState storageState = helper.getBlockState(storagePos);
            helper.getLevel().removeBlockEntity(storageAbsolute);
            final BlockEntity storageReloaded =
                RsmcBlockEntities.PATTERN_STORAGE.get().create(storageAbsolute, storageState);
            if (storageReloaded == null) {
                helper.fail("could not build a second Pattern Storage block entity");
                return;
            }
            storageReloaded.loadWithComponents(savedStorage, registries);
            helper.getLevel().setBlockEntity(storageReloaded);

            final BlockPos controllerAbsolute = helper.absolutePos(controllerPos);
            final BlockState controllerState = helper.getBlockState(controllerPos);
            helper.getLevel().removeBlockEntity(controllerAbsolute);
            final BlockEntity controllerReloaded =
                RsmcBlockEntities.CONTROLLER.get().create(controllerAbsolute, controllerState);
            if (!(controllerReloaded instanceof ControllerBlockEntity restored)) {
                helper.fail("could not build a second Controller block entity");
                return;
            }
            restored.loadWithComponents(savedController, registries);
            helper.getLevel().setBlockEntity(restored);

            helper.runAfterDelay(60L, () -> {
                if (helper.getBlockEntity(controllerPos) != restored) {
                    helper.fail("the Controller was rebuilt after loading at its saved size, so"
                        + " the saved size missed and this test proved nothing about a hit");
                    return;
                }
                if (!anyPattern(nodePatterns(restored))) {
                    helper.fail("the structure loaded at its saved size and its node holds no"
                        + " patterns: the crafter would look fine and never craft anything");
                    return;
                }
                helper.succeed();
            });
        });
    }

    private static boolean anyPattern(@Nullable final Object[] patterns) {
        if (patterns == null) {
            return false;
        }
        for (final Object pattern : patterns) {
            if (pattern != null) {
                return true;
            }
        }
        return false;
    }

    /** The network the cable at {@code pos} belongs to, or null if it has none. */
    @Nullable
    private static Network cableNetwork(final GameTestHelper helper, final BlockPos pos) {
        final NetworkNodeContainerProvider provider = helper.getLevel().getCapability(
            RefinedStorageNeoForgeApi.INSTANCE.getNetworkNodeContainerProviderCapability(),
            helper.absolutePos(pos),
            null);
        if (provider == null) {
            return null;
        }
        for (final InWorldNetworkNodeContainer container : provider.getContainers()) {
            final Network network = container.getNode().getNetwork();
            if (network != null) {
                return network;
            }
        }
        return null;
    }

    /**
     * A job that has sent 4 sand to a machine and is waiting for 4 glass back.
     *
     * <p>External, and <em>not</em> the root, because that is the only kind of pattern that catches
     * an insert: {@code ExternalTaskPattern.beforeInsert} returns 0 for a root pattern, and
     * {@code AbstractTaskPattern} returns 0 for an internal one. All four iterations are already
     * sent ({@code iterationsToSendToSink} 0), so all four glass are claimable -- exactly the state
     * of a furnace batch in flight across a save.
     */
    private static TaskSnapshot jobWaitingForGlass() {
        final ItemResource sand = new ItemResource(Items.SAND);
        final ItemResource glass = new ItemResource(Items.GLASS);
        final Pattern smelting = new Pattern(UUID.randomUUID(), new PatternLayout(
            List.of(new Ingredient(1, List.of(sand))),
            List.of(new ResourceAmount(glass, 1)),
            List.of(),
            com.refinedmods.refinedstorage.api.autocrafting.PatternType.EXTERNAL));
        final MutableResourceList expected = MutableResourceListImpl.create();
        expected.add(glass, 4L);
        return new TaskSnapshot(
            TaskId.create(),
            glass,
            4L,
            Actor.EMPTY,
            false,
            1234L,
            Map.of(smelting, new TaskSnapshot.PatternSnapshot(false, smelting,
                Map.of(0, Map.of(sand, 4L)),
                null,
                new TaskSnapshot.ExternalPatternSnapshot(
                    expected, MutableResourceListImpl.create(), 4L, 0L, 0L, false, null, null))),
            List.of(),
            MutableResourceListImpl.create(),
            MutableResourceListImpl.create(),
            TaskState.RUNNING,
            false);
    }

    /**
     * A task shaped like a real one, without planning a real one.
     *
     * <p>Building a genuine task means a live network, a storage with ingredients in it, and RS's
     * crafting calculator -- which would make these tests about RS's planner rather than about
     * whether this mod saves what it is holding. What the encoder actually needs is exercised: a
     * resource, a pattern with an ingredient and an output (so the pattern codec runs and not just
     * the header), a non-empty internal storage, and a state that is not the default.
     */
    /** A running job: {@code n} cakes from {@code n} wheat already extracted into the task. */
    private static TaskSnapshot cakeJob(final long n) {
        final ItemResource cake = new ItemResource(Items.CAKE);
        final ItemResource wheat = new ItemResource(Items.WHEAT);
        final Pattern pattern = new Pattern(UUID.randomUUID(), new PatternLayout(
            List.of(new Ingredient(1, List.of(wheat))),
            List.of(new ResourceAmount(cake, 1)),
            List.of(),
            com.refinedmods.refinedstorage.api.autocrafting.PatternType.INTERNAL));
        final MutableResourceList internalStorage = MutableResourceListImpl.create();
        internalStorage.add(wheat, n);
        return new TaskSnapshot(
            TaskId.create(),
            cake,
            n,
            Actor.EMPTY,
            false,
            1234L,
            Map.of(pattern, new TaskSnapshot.PatternSnapshot(true, pattern,
                Map.of(0, Map.of(wheat, n)),
                new TaskSnapshot.InternalPatternSnapshot(n, n),
                null)),
            List.of(),
            MutableResourceListImpl.create(),
            internalStorage,
            TaskState.RUNNING,
            false);
    }

    private static TaskSnapshot plantedTask() {
        final ItemResource cake = new ItemResource(Items.CAKE);
        final ItemResource wheat = new ItemResource(Items.WHEAT);
        final Pattern pattern = new Pattern(UUID.randomUUID(), new PatternLayout(
            List.of(new Ingredient(1, List.of(wheat))),
            List.of(new ResourceAmount(cake, 1)),
            List.of(),
            com.refinedmods.refinedstorage.api.autocrafting.PatternType.INTERNAL));
        final MutableResourceList internalStorage = MutableResourceListImpl.create();
        internalStorage.add(wheat, 3L);
        return new TaskSnapshot(
            TaskId.create(),
            cake,
            4L,
            Actor.EMPTY,
            false,
            1234L,
            Map.of(pattern, new TaskSnapshot.PatternSnapshot(true, pattern,
                Map.of(0, Map.of(wheat, 3L)),
                new TaskSnapshot.InternalPatternSnapshot(4L, 4L),
                null)),
            List.of(),
            MutableResourceListImpl.create(),
            internalStorage,
            TaskState.RUNNING,
            false);
    }

    /** Runs the real detection against the real level, seeded at the structure's own corner. */
    private static Result find(final GameTestHelper helper) {
        final BlockPos corner = helper.absolutePos(new BlockPos(0, 0, 0));
        return MultiblockShape.find(new LevelBlockSource(helper.getLevel()),
            corner.getX(), corner.getY(), corner.getZ(), Config.maxStructureEdge);
    }

    private StructureGameTests() {
    }
}
