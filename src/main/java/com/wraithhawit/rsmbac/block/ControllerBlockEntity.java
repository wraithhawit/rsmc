package com.wraithhawit.rsmbac.block;

import java.util.ArrayList;
import java.util.List;

import javax.annotation.Nullable;

import com.refinedmods.refinedstorage.api.autocrafting.Pattern;
import com.refinedmods.refinedstorage.api.autocrafting.task.Task;
import com.refinedmods.refinedstorage.api.network.Network;
import com.refinedmods.refinedstorage.api.network.energy.EnergyNetworkComponent;
import com.refinedmods.refinedstorage.api.network.impl.node.patternprovider.PatternProviderNetworkNode;
import com.refinedmods.refinedstorage.api.network.storage.StorageNetworkComponent;
import com.refinedmods.refinedstorage.api.resource.ResourceAmount;
import com.refinedmods.refinedstorage.api.storage.root.RootStorage;
import com.refinedmods.refinedstorage.common.api.RefinedStorageApi;
import com.refinedmods.refinedstorage.common.api.support.network.InWorldNetworkNodeContainer;
import com.refinedmods.refinedstorage.common.api.support.network.NetworkNodeContainerProvider;

import com.wraithhawit.rsmbac.Config;
import com.wraithhawit.rsmbac.PatternPolicy;
import com.wraithhawit.rsmbac.RSMBAC;
import com.wraithhawit.rsmbac.content.RsmcBlockEntities;
import com.wraithhawit.rsmbac.integration.FluidSubstitution;
import com.wraithhawit.rsmbac.menu.StructurePatterns;
import com.wraithhawit.rsmbac.structure.BudgetedStepBehavior;
import com.wraithhawit.rsmbac.structure.CraftingBudget;
import com.wraithhawit.rsmbac.structure.JoinGrace;
import com.wraithhawit.rsmbac.structure.PatternChanges;
import com.wraithhawit.rsmbac.structure.LevelBlockSource;
import com.wraithhawit.rsmbac.structure.RefreshSchedule;
import com.wraithhawit.rsmbac.structure.StructureChanges;
import com.wraithhawit.rsmbac.structure.MultiblockShape;
import com.wraithhawit.rsmbac.structure.MultiblockShape.Result;
import com.wraithhawit.rsmbac.structure.StructurePower;
import com.wraithhawit.rsmbac.structure.StructureStepBehavior;

import net.minecraft.core.BlockPos;
import net.minecraft.core.HolderLookup.Provider;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.ListTag;
import net.minecraft.nbt.Tag;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.world.level.block.state.BlockState;

/**
 * The structure's brain: its one network node, and the pattern provider Refined Storage crafts
 * through.
 *
 * <h2>Still stateless about the structure</h2>
 *
 * <p>Nothing here caches whether the multiblock is formed, how big it is, or what is inside it. The
 * structure is recomputed by {@link MultiblockShape#find} whenever it is needed, and the answer is
 * thrown away every time. What <em>is</em> kept is what the node was last built for -- its pattern
 * capacity, and the version of the patterns already pushed into it -- which is not a belief about
 * the world but a record of what has already been done to the node.
 *
 * <p>This is the exact spot where Reborn Storage's design goes wrong, so it is worth naming: their
 * controller is a persistent object with an assembly state machine and the pattern inventories on
 * it, and its belief about the structure can drift from the blocks that are actually there. A
 * controller <em>block</em> is not the same mistake as a controller <em>object that remembers</em>
 * -- but it is the thing that invites it.
 *
 * <h2>The one thing it does save</h2>
 *
 * <p>Running crafting tasks, and only because there is nowhere else for them to live: a task is a
 * plain object held by the pattern provider node, and Refined Storage saves one only where a block
 * entity does it by hand. That is not a belief about the structure -- it is a job in progress, it
 * cannot be recomputed from the world, and losing it eats the player's materials. See
 * {@link TaskPersistence}, and {@link #adoptTasks} for why the node swapping underneath them is not
 * the same as the job ending.
 */
public class ControllerBlockEntity extends BlockEntity {
    /**
     * When to re-derive the structure.
     *
     * <p>Was a flat "every 20 ticks" until 0.1.9, which walked up to 4096 positions once a second
     * for a machine that was not doing anything -- measured at 0.19 ms/tick for one block. Now
     * change-driven and debounced, with a slow safety scan; see {@link RefreshSchedule} for why
     * the safety scan is not optional.
     */
    private final RefreshSchedule refresh = new RefreshSchedule();

    /**
     * The last speed handed to Refined Storage.
     *
     * <p>Kept because {@code PatternProviderNetworkNode.stepBehavior} is private with only a
     * setter, so there is otherwise no way to see what RS was actually told -- and that number is
     * the entire mod. If {@code setStepBehavior} were never called, or called with the wrong
     * value, every other test would still pass and the crafter would silently run at Refined
     * Storage's default speed. This is what {@code theStructureTellsRefinedStorageItsSpeed}
     * asserts on.
     */
    private StructureStepBehavior stepBehavior = StructureStepBehavior.IDLE;

    /**
     * How many patterns are pushed between checks of the clock. See {@link #drainPatterns}.
     *
     * <p>Replaces {@code PATTERN_PUSHES_PER_REFRESH = 8}, which was the whole bound rather than a
     * batch size: eight patterns per refresh, at one refresh a second, was eight patterns a second.
     * A structure holding a few thousand took hours to become craftable and was reported as taking
     * about seven.
     */
    private static final int CLOCK_CHECK_SLOTS = 64;

    /**
     * The pattern provider. Rebuilt when the structure's pattern capacity changes, because
     * {@link PatternProviderNetworkNode} fixes its slot count at construction.
     */
    private PatternProviderNetworkNode node = new PatternProviderNetworkNode(0L, 0);

    @Nullable
    private NetworkNodeContainerProvider containerProvider;

    /** What the current node was built for, so a rebuild happens only when it must. */
    private int builtCapacity;

    /**
     * Whether the current container has actually joined a network.
     *
     * <p>Not a convenience. {@code clearRemoved()} can run before the block entity has a level, in
     * which case the container is never initialised -- and asking RS to remove a container it never
     * received is a hard crash: {@code NetworkBuilderImpl.remove} validates that the container is
     * present and throws "The removed container should be present in the removed entries, but
     * isn't".
     *
     * <p><strong>It is not the truth, only a record of what this block entity did.</strong> Refined
     * Storage can put our container on a network without asking -- a neighbouring cable's
     * initialise discovers it through the capability and merges it in -- and nothing sets this flag
     * when that happens. Trusting it alone orphaned a container on the network and, in 0.11.4,
     * reported every restored task twice. So {@link #ensureCapacity} brings it up to date from
     * {@code node.getNetwork()}, and {@link #setRemoved} asks the node directly.
     */
    private boolean joinedNetwork;

    /** So a capacity change queues one rebuild, not one per refresh until it happens. */
    private boolean recreateRequested;

    /**
     * The structure's pattern slots as of the last refresh, or null while it is not formed.
     *
     * <p>Held because {@link #drainPatterns} runs <em>every tick</em> and building this view means a
     * {@link MultiblockShape#find} -- the expensive walk the refresh cadence exists to ration. So
     * the scan stays rare and the drain reads what the scan last found.
     *
     * <p>Nulled the moment the structure stops being formed, which is what stops the drain reading
     * block entities that have left the structure. Between refreshes it can be stale by exactly as
     * long as the refresh interval, which is a window this mod already accepts for every other
     * question it asks about the shape.
     */
    @Nullable
    private StructurePatterns patternView;

    public ControllerBlockEntity(final BlockPos pos, final BlockState state) {
        super(RsmcBlockEntities.CONTROLLER.get(), pos, state);
    }

    /**
     * Built lazily rather than in the constructor: block entities are constructed during chunk
     * load, before the level is set, and the container wants one that already knows where it is.
     */
    public NetworkNodeContainerProvider containerProvider() {
        if (this.containerProvider == null) {
            this.containerProvider = this.buildContainerProvider();
        }
        return this.containerProvider;
    }

    private NetworkNodeContainerProvider buildContainerProvider() {
        final NetworkNodeContainerProvider provider =
            RefinedStorageApi.INSTANCE.createNetworkNodeContainerProvider();
        final InWorldNetworkNodeContainer container = RefinedStorageApi.INSTANCE
            .createNetworkNodeContainer(this, this.node)
            .name("controller")
            .build();
        provider.addContainer(container);
        return provider;
    }

    /** What Refined Storage was last told this structure's speed is: the rating, before the budget. */
    public StructureStepBehavior stepBehavior() {
        return this.stepBehavior;
    }

    private void setStepBehavior(final StructureStepBehavior behavior) {
        this.stepBehavior = behavior;
        this.installStepBehavior();
    }

    /** The behaviour object Refined Storage holds, and the node it was handed to. */
    @Nullable
    private BudgetedStepBehavior installed;
    @Nullable
    private PatternProviderNetworkNode installedOn;

    /**
     * Hands RS the budgeted behaviour for the current rating, if it does not already hold it.
     *
     * <p>Checked every tick as well as on a rating change, because {@link #rebuildNode} replaces
     * the node and a new node starts with Refined Storage's default speed.
     */
    private void installStepBehavior() {
        if (this.installed != null && this.installed.rated() == this.stepBehavior
            && this.installedOn == this.node) {
            return;
        }
        this.installed = new BudgetedStepBehavior(this.stepBehavior, this.budget, this.outputs,
            Config::budgetNanos);
        this.installedOn = this.node;
        this.node.setStepBehavior(this.installed);
    }

    /**
     * What one visit could be granted right now if it were alone, for tools that print the old
     * "allowance". Per visit, not per structure; see {@link #budgetTelemetry} for what was spent.
     */
    public int currentAllowance() {
        return this.budget.currentAllowance(this.stepBehavior.stepsPerTick(), Config.budgetNanos());
    }

    /** What the last tick's crafting was granted and took, for {@code /rsmbac info} and tests. */
    public CraftingBudget.Telemetry budgetTelemetry() {
        return this.budget.telemetry();
    }

    public PatternProviderNetworkNode node() {
        return this.node;
    }

    /**
     * Performs crafting, inside a slice of the tick.
     *
     * <p><strong>This is what makes the structure craft at all.</strong> Refined Storage does not
     * drive a pattern provider from the network -- the provider's own block entity is ticked and
     * calls {@code doWork}, which steps its tasks; {@code NetworkNodeBlockEntityTicker} does exactly
     * this for an autocrafter. Without it the node joins the network, accepts patterns, reports its
     * speed, appears in the crafting preview, and then every craft stalls forever, because nothing
     * ever asks it to take a step.
     *
     * <p>Which is a memorable failure: everything looks correct except that nothing happens.
     */
    public void tickNode() {
        final Level currentLevel = this.level;
        if (currentLevel == null || currentLevel.isClientSide()) {
            return;
        }
        if (this.journalIdUnsaved) {
            this.journalIdUnsaved = false;
            this.setChanged();
        }
        this.installStepBehavior();
        this.outputs.bind(this.node.getNetwork());
        // The tick's deadline starts here, immediately before doWork, and every grant RS asks for
        // inside it is sized against what is left. nanoTime because this is an interval: a
        // monotonic clock cannot hand back a negative one if the wall clock moves.
        this.budget.open(System.nanoTime(), Config.budgetNanos());
        try {
            this.node.doWork();
        } finally {
            // In a finally so an exception out of Refined Storage cannot leave a tick open, which
            // would make every later grant answer as if it were still inside this one.
            this.budget.close(System.nanoTime(), this.outputs);
            this.outputs.unbind();
        }
        // Every tick, and deliberately not part of the refresh above.
        //
        // Handing patterns over used to happen only inside refreshStateOccasionally, so it inherited
        // that method's once-a-second cadence -- and with a budget of eight per visit, that is eight
        // patterns a second no matter how idle the server is. Draining and re-deriving the structure
        // are different jobs with different right answers: the shape scan is expensive and needs to
        // be rare, a push is ~0.2us and needs to be prompt. Conflating them is what made a few
        // thousand patterns take hours.
        this.drainPatterns(currentLevel);
    }

    /**
     * Keeps the structure's crafting inside a slice of the tick. See {@link CraftingBudget}.
     *
     * <p>Per structure rather than global on purpose: two structures each get their own slice, so a
     * second one does not silently halve the first. That is the wrong answer for a server with many
     * of them and the right one for the case this exists to fix, which is a single enormous crafter
     * flattening the tick on its own.
     */
    private final CraftingBudget budget = new CraftingBudget();

    /** Reads network storage for the budget, to see which grants actually landed outputs. */
    private final NetworkOutputs outputs = new NetworkOutputs();

    /**
     * How much of a pattern's main output the network holds, read before and after each visit.
     *
     * <p>That difference is the budget's only evidence that a grant did real work. Time alone
     * cannot tell an idle loop from cheap crafting; an unreleased fix that tried starved crafting
     * (2026-12-02). Outputs a task keeps, or that another task intercepts, are missed, so this
     * undercounts, which only makes the budget more cautious.
     */
    private static final class NetworkOutputs implements CraftingBudget.OutputGauge {
        @Nullable
        private RootStorage storage;

        void bind(@Nullable final Network network) {
            this.storage = network == null ? null : network.getComponent(StorageNetworkComponent.class);
        }

        void unbind() {
            this.storage = null;
        }

        @Nullable
        private static ResourceAmount primary(final Object key) {
            if (!(key instanceof Pattern pattern)) {
                return null;
            }
            final List<ResourceAmount> outputs = pattern.layout().outputs();
            return outputs.isEmpty() ? null : outputs.get(0);
        }

        @Override
        public long stored(final Object key) {
            final RootStorage current = this.storage;
            final ResourceAmount output = primary(key);
            return current == null || output == null ? -1L : current.get(output.resource());
        }

        @Override
        public long perIteration(final Object key) {
            final ResourceAmount output = primary(key);
            return output == null ? 0L : output.amount();
        }
    }

    /**
     * Keeps the node and the screen in step with the blocks that are actually there.
     *
     * <p>Once a second, not every tick: re-reading the structure walks up to 4,096 positions and
     * nothing here needs to be more current than that. RS drives the crafting itself, at the rate
     * {@link StructureStepBehavior} reports, so a slow refresh does not slow crafting down -- it
     * only delays noticing that the structure changed.
     *
     * <p>Polling at all is a placeholder; #3 replaces it with updates driven by the block changes
     * that can actually alter the answer.
     */
    public void refreshStateOccasionally() {
        final Level currentLevel = this.level;
        if (currentLevel == null || currentLevel.isClientSide()) {
            return;
        }
        if (!this.refresh.shouldScan(currentLevel.getGameTime(),
            StructureChanges.generation(), PatternChanges.generation())) {
            return;
        }
        final Result result = MultiblockShape.find(new LevelBlockSource(currentLevel),
            this.worldPosition.getX(), this.worldPosition.getY(), this.worldPosition.getZ(),
            Config.maxStructureEdge);
        this.syncNode(currentLevel, result);
        this.updateScreen(currentLevel, result);
    }

    /**
     * Points the node at what the structure currently is: its capacity, its patterns, its speed and
     * its energy draw.
     */
    private void syncNode(final Level currentLevel, final Result result) {
        if (!result.formed()) {
            // A broken structure crafts nothing, rather than crafting slowly or continuing to craft
            // whatever it was last told about.
            this.setStepBehavior(StructureStepBehavior.IDLE);
            this.node.setActive(false);
            // And it pushes nothing. Dropping the view is what stops the per-tick drain reading
            // block entities that are no longer part of any structure.
            this.patternView = null;
            // Only here, never on the formed path. A structure that is already formed joins below
            // at its real pattern capacity in one step; joining early at capacity zero would force
            // an immediate rebuild to resize, which delayed activation by a tick and was caught by
            // apoweredstructuregoesactive. See joinNetworkIfNeeded for why the unformed case has
            // to join at all.
            this.joinNetworkIfNeeded(currentLevel);
            return;
        }
        this.node.setEnergyUsage(StructurePower.energyUsage(result));
        final StructurePatterns patterns = StructurePatterns.of(currentLevel, result);
        this.ensureCapacity(currentLevel, patterns.getContainerSize());
        // Kept for the per-tick drain, which has no other way to reach the storage blocks: building
        // this view means a shape find, and that is the expensive thing the refresh cadence exists
        // to ration. Its staleness is therefore exactly the refresh's staleness -- a block broken
        // between scans is already something this mod tolerates for that window, so caching the view
        // adds no failure the refresh interval did not already have.
        this.patternView = patterns;
        // Drained here too, so a refresh is not a wasted opportunity: a structure that has just
        // formed should not wait a tick to start handing its patterns over.
        this.drainPatterns(currentLevel);
        final boolean active = this.hasEnergy();
        this.node.setActive(active);
        this.setStepBehavior(new StructureStepBehavior(result.stepsPerTick(), active));
    }

    /**
     * Rebuilds the node when the structure gains or loses pattern capacity.
     *
     * <p>{@link PatternProviderNetworkNode} takes its slot count in the constructor and never
     * changes it, so adding a Pattern Storage block means a new node -- and a new container, and
     * rejoining the network.
     *
     * <p><strong>Nothing is lost in the swap</strong>, which is the payoff for keeping patterns in
     * the blocks rather than on the node: they are still sitting in the Pattern Storage block
     * entities and get pushed into the new node immediately afterwards. Had they lived on the node,
     * this would be a migration, with somewhere for them to fall out.
     */
    /**
     * Joins the network even when the structure has not formed.
     *
     * <h2>The trap this closes</h2>
     *
     * <p>Until 0.1.12 the container was initialised in exactly one place -- {@link #ensureCapacity}
     * -- which {@link #syncNode} only reached <em>after</em> its "not formed" early exit. So an
     * unformed Controller never joined a network, and {@code node.getNetwork()} stayed null.
     *
     * <p>That is not harmless, because Refined Storage's security asks this block for permission.
     * {@code SecurityHelper.isAllowed} reads:
     *
     * <pre>{@code
     * Network network = node.getNetwork();
     * return network == null ? false : isAllowed(player, permission, network);
     * }</pre>
     *
     * <p><b>No network means denied</b>, unconditionally -- there is nothing to secure, no owner
     * and no team, and the answer is still no. RS then applies that answer in two places: a global
     * {@code BlockEvent.BreakEvent} handler, and {@code canPlaceNetworkNode}, which checks all six
     * neighbours of anything being placed.
     *
     * <p>The result was a deadlock. An unformed Controller could not be broken ("You are not
     * allowed to break the Crafter Controller"), and no network block could be placed next to it
     * -- so the structure could not be completed <em>or</em> removed without commands. Reported by
     * Wraith after the 0.1.11 CPU rename unformed an existing crafter.
     *
     * <p>Joining while unformed is also simply more correct. The Controller is the structure's
     * network face from the moment it is placed; whether the box around it is finished is a
     * question about crafting, not about connectivity. It joins with zero pattern capacity and an
     * IDLE step behaviour, so it contributes nothing until the box is real.
     */
    private void joinNetworkIfNeeded(final Level currentLevel) {
        if (this.joinedNetwork) {
            return;
        }
        // containerProvider(), NOT a fresh buildContainerProvider(). The capability accessor may
        // already have built one and handed it to Refined Storage, and replacing the field then
        // leaves RS holding a container from the old provider while removal offers the new one --
        // which is a hard crash on the way out: "The removed container should be present in the
        // removed entries, but isn't". The gametests caught exactly that. ShellBlockEntity has
        // always done it this way; this now matches.
        //
        // Before initialize, not after: a job restored into a structure that is not formed still
        // belongs on the node the network is about to receive. See installPendingTasks.
        this.installPendingTasks();
        this.containerProvider().initialize(currentLevel, null);
        this.joinedNetwork = true;
        // The starting node is built with zero capacity, so nothing is claimed that is not true.
        this.builtCapacity = 0;
    }

    private void ensureCapacity(final Level currentLevel, final int capacity) {
        if (capacity == this.builtCapacity && this.containerProvider != null) {
            return;
        }
        // Refined Storage may already have put our container on a network without asking us.
        // NetworkBuilderImpl.mergeNetworksOfNodes adds every container findConnections discovers,
        // and ConnectionProviderImpl discovers them through the capability -- so a cable next to
        // this block initialising on chunk load reaches in, calls containerProvider(), and joins
        // the starting node while joinedNetwork is still false.
        //
        // Trusting the flag then built a second container below and abandoned the first on the
        // network for good: nothing ever removes it, and breaking the block later trips RS's own
        // "The removed container should be present in the removed entries" validation. It also
        // put 0.11.4's restored tasks on the network twice. The node's own network is the truth.
        if (!this.joinedNetwork && this.containerProvider != null && this.node.getNetwork() != null) {
            this.joinedNetwork = true;
        }
        if (this.joinedNetwork) {
            // Already on the network at a different size. The node cannot be swapped in place, so
            // this is done by rebuilding the block entity on the next tick.
            this.requestRecreate(currentLevel);
            return;
        }
        this.rebuildNode(capacity);
        this.containerProvider = this.buildContainerProvider();
        this.containerProvider.initialize(currentLevel, null);
        this.joinedNetwork = true;
        this.builtCapacity = capacity;
        this.setChanged();
        // The new node holds nothing, so everything has to be pushed into it again.
        StructurePatterns.of(currentLevel, this.worldPosition).markAllDirty();
    }

    /**
     * Builds the node at a new size, carrying the running tasks across.
     *
     * <p>Patterns do not need carrying -- they live in the Pattern Storage blocks and are pushed in
     * again -- but <strong>tasks have no other home</strong>. Dropping the old node without moving
     * them is how a job planned in the multiblock disappears the moment the structure grows a block,
     * and it is the same hole, in a different place, as the one {@link TaskPersistence} closes for a
     * reload.
     *
     * <p><strong>Nothing is carried off the old node</strong>, and that is the whole point. See
     * {@link #pendingTasks}: a job waiting to start is held there, not parked on a node that is
     * about to be thrown away -- because a node this block entity has stopped using is not
     * necessarily a node Refined Storage has stopped listening to.
     */
    private void rebuildNode(final int capacity) {
        this.node = new PatternProviderNetworkNode(this.node.getEnergyUsage(), capacity);
        this.installPendingTasks();
    }

    /**
     * Jobs that belong to this structure but are not on its node yet.
     *
     * <h2>Why not simply {@code node.addTask} at the first opportunity</h2>
     *
     * <p>That is what 0.11.4 did, and it threw players out of their world. Refined Storage reaches
     * this block through a capability that hands out a container wrapping <em>whatever
     * {@code node} is at that moment</em> ({@code RsmcCapabilities}). On a chunk load a neighbouring
     * cable's network rebuild can take that container while the node is still the empty starting
     * one -- and {@code loadAdditional} had just put the restored task on exactly that node. The
     * first refresh then built the correctly-sized node and initialised a <em>second</em> container,
     * so the same task was on the network twice.
     *
     * <p>The autocrafting monitor does not tolerate that.
     * {@code AutocraftingNetworkComponentImpl.getStatuses} flat-maps {@code getTaskStatuses()} over
     * every provider, and {@code AbstractAutocraftingMonitorContainerMenu} collects the result into
     * a map keyed by task id. Two identical statuses is
     * {@code IllegalStateException: Duplicate key}, thrown while opening a screen -- which
     * disconnects the player. Reported by Wraith on 2026-09-16 against a 1000x lava lamp job that
     * had otherwise restored perfectly, at 57.2%.
     *
     * <p><b>None of this was visible before tasks were persisted.</b> The starting node held no
     * patterns and no tasks, so a spare provider contributed nothing to anything. So the rule is not
     * "avoid spare providers" -- it is <em>a task is only ever on the node that is actually joining
     * the network</em>, which is what makes a spare provider harmless again.
     * {@code aRestoredTaskIsReportedToTheNetworkOnce} is what holds it.
     */
    private final List<Task> pendingTasks = new ArrayList<>();

    /**
     * Moves the waiting jobs onto the node, at the moment that node is about to join a network.
     *
     * <p>Called from the two places a container is initialised and from nowhere else, so the node
     * that receives a task is always the node the network is about to be handed. Before the join
     * rather than after, so {@code addTask} runs while the node still has no parents and
     * {@code onAddedIntoContainer} makes the single notification, rather than both firing.
     */
    private void installPendingTasks() {
        if (this.pendingTasks.isEmpty()) {
            return;
        }
        this.pendingTasks.forEach(this.node::addTask);
        this.pendingTasks.clear();
    }

    /**
     * Takes over the jobs a previous block entity at this position was running.
     *
     * <p>Called by {@link #requestRecreate}, which throws this block entity away to resize the node
     * and builds a fresh one -- a path whose comment used to say, correctly at the time, that
     * nothing here is worth keeping. Tasks made that false.
     *
     * <p>They go to {@link #pendingTasks} rather than onto the node, for the reason recorded there.
     */
    void adoptTasks(final List<Task> tasks) {
        this.pendingTasks.addAll(tasks);
    }

    /** {@link #adoptTasks} for a rebuild: same journal entry, and the carried list is authoritative. */
    void adoptHandoff(final List<Task> tasks, final java.util.UUID id, @Nullable final ListTag legacy) {
        this.adoptTasks(tasks);
        this.journalId = id;
        this.legacyTasks = legacy == null ? null : legacy.copy();
        this.handedOff = true;
    }

    /**
     * Every job this structure is responsible for, running or waiting to start.
     *
     * <p>The two halves have to be read together or not at all. Asking the node alone misses a job
     * restored from disk that has not been installed yet -- and a save landing in that window would
     * write the structure's own jobs out of existence.
     */
    public List<Task> runningTasks() {
        if (this.pendingTasks.isEmpty()) {
            return this.node.getTasks();
        }
        final List<Task> all = new ArrayList<>(this.node.getTasks());
        all.addAll(this.pendingTasks);
        return all;
    }

    /**
     * Hands the changed patterns to the node, for as much of this tick as the budget allows.
     *
     * <p><strong>Only the slots that changed.</strong> {@code setPattern} is not a store -- it tells
     * the autocrafting component to remove the old pattern and add the new one, which invalidates
     * Refined Storage's crafting indexes. Re-pushing every slot because one changed redoes that for
     * the whole structure, which is what a multi-second freeze per shift-click turned out to be.
     *
     * <h2>A time budget, replacing eight per refresh</h2>
     *
     * <p>The old bound was a fixed count, justified by the listener storm: {@code add} ends with
     * {@code patternListeners.forEach(listener -> listener.onAdded(pattern))}, and RS keeps
     * calculator listeners on that path. The reasoning was sound and the number was not. Measured
     * against the real RS classes ({@code ./gradlew pushCheck}), a push costs about <b>0.2us</b>,
     * the repository behind it is O(1) per pattern rather than O(patterns), and going from zero to
     * sixteen listeners moves the cost by about three <em>nanoseconds</em> each. Eight per refresh,
     * at one refresh a second, was slower than necessary by roughly four orders of magnitude.
     *
     * <p>So the bound stays -- landing an unbounded backlog in one tick is still the thing being
     * prevented -- but it is now measured in time rather than in patterns. That matters because the
     * cost of a push is <em>not</em> constant: it grows mildly with how many patterns are already
     * registered, and it grows with how many screens are watching. A count tuned for one of those is
     * wrong for the other, and a time budget needs to know neither. It also absorbs the one thing
     * the headless measurement could not price -- what a real grid listener does inside
     * {@code onAdded} -- by simply fitting fewer pushes into the same slice.
     */
    private void drainPatterns(final Level currentLevel) {
        final StructurePatterns patterns = this.patternView;
        if (patterns == null || !patterns.hasDirtySlots()) {
            return;
        }
        // The node is still the old size until a capacity rebuild lands a tick later, and writing
        // past it is an ArrayIndexOutOfBounds inside RS. Waiting costs nothing: the rebuild marks
        // every slot dirty again.
        if (patterns.getContainerSize() != this.builtCapacity) {
            return;
        }
        final long budgetNanos = Config.patternPushNanos();
        final long deadline = System.nanoTime() + budgetNanos;
        // Boxed so the lambda can carry state; there is no early exit from an IntConsumer walk.
        final boolean[] spent = {false};
        final int[] sinceClockCheck = {0};
        patterns.drainDirtySlots(slot -> {
            if (spent[0]) {
                // Out of budget: hand it back, so the next tick picks it up.
                patterns.markDirty(slot);
                return;
            }
            final ItemStack stack = patterns.getItem(slot);
            final Pattern resolved = stack.isEmpty()
                ? null
                : RefinedStorageApi.INSTANCE.getPattern(stack, currentLevel).orElse(null);
            // A pattern the structure cannot run is pushed as null, so the network is never told
            // about it: not advertised as craftable, never planned into a task, so it can never be
            // the task that stalls. See PatternPolicy for why a processing pattern would.
            //
            // THIS IS THE BACKSTOP, NOT THE DOOR. The screen and the Port refuse these on the way
            // in, but a world built before that existed can already have one sitting in a slot, and
            // there is no version of this worth deleting a player's pattern over. So it stays where
            // it is, inert and visible, and /rsmbac info goes on naming it. Filtering here costs
            // nothing: the Pattern is resolved on this line either way, and the test is a field read.
            this.node.setPattern(slot, PatternPolicy.runsHere(resolved) ? resolved : null);
            // Checked in batches, because nanoTime is not free: it costs around a tenth of what the
            // push it is measuring costs, so asking every slot would spend a noticeable slice of the
            // budget on reading the clock. A batch overshoots by at most CLOCK_CHECK_SLOTS pushes,
            // which at the measured rate is a few microseconds.
            if (budgetNanos > 0 && ++sinceClockCheck[0] >= CLOCK_CHECK_SLOTS) {
                sinceClockCheck[0] = 0;
                spent[0] = System.nanoTime() >= deadline;
            }
        });
        // Anything handed back keeps the refresh cadence fast, which is what keeps the view above
        // fresh while a backlog is draining. See PatternChanges for why the latch needs re-arming.
        if (patterns.hasDirtySlots()) {
            PatternChanges.bump();
        }
        // After the drain, because a fluid-substitution pattern needs its helper patterns rebuilt
        // as a set: they are packed after the container and deduplicated across slots, so there is
        // no per-slot version of this. Only reached when something was actually dirty, and a no-op
        // unless Refined Fluid Substitution is installed.
        FluidSubstitution.refresh(currentLevel, this.node, patterns);
    }

    private void updateScreen(final Level currentLevel, final Result result) {
        final BlockState current = this.getBlockState();
        if (!current.hasProperty(ControllerBlock.STATE)) {
            return;
        }
        final ControllerState wanted;
        if (!result.formed()) {
            wanted = ControllerState.UNFORMED;
        } else {
            wanted = this.hasEnergy() ? ControllerState.ACTIVE : ControllerState.INACTIVE;
        }
        final ControllerState showing = current.getValue(ControllerBlock.STATE);
        if (this.stillJoining(currentLevel, showing, wanted)) {
            return;
        }
        if (showing != wanted) {
            // Logged on every transition, because this is the one moment the server can prove what
            // it decided and when. A stuck screen was reported once before and closed in 0.0.8 on a
            // gametest that only ever exercised the server path -- there is no client in a gametest,
            // so the half that can actually be stale was never observed, and the report came back.
            //
            // Reading it next time: a line ending "-> active" while the block still looks unpowered
            // in game means the value was right and the update did not reach the client. NO line at
            // all, across a whole session, means this method is not running -- and since the node's
            // active flag is set from the same hasEnergy() a few statements earlier, that would also
            // explain how a structure keeps crafting while its screen is frozen.
            RSMBAC.LOGGER.info("[rsmbac] controller screen {} -> {} at {} (tick {}, node active={},"
                    + " energy {}/{} FE)",
                showing.getSerializedName(), wanted.getSerializedName(), this.worldPosition,
                currentLevel.getGameTime(), this.node.isActive(),
                this.energyStored(), this.node.getEnergyUsage());
            currentLevel.setBlock(this.worldPosition,
                current.setValue(ControllerBlock.STATE, wanted), Block.UPDATE_ALL);
        }
    }


    /**
     * Rebuilds this block entity from scratch, on the next tick, so the node can change size.
     *
     * <p><strong>A container cannot be removed while its block still stands.</strong>
     * {@code NetworkBuilderImpl.remove} walks the network from a neighbouring container and requires
     * the removed one to be <em>absent</em> from that rescan -- but the capability at our position
     * keeps answering as long as the block entity is there, so RS finds it, fails its own validation
     * and throws. That is a hard server crash, and it took three wrong theories to find: it is not
     * about initialisation order, and not about RS's deferred task queue.
     *
     * <p>Dropping the block entity makes the capability answer nothing, which is exactly the state
     * RS expects during a removal -- so {@code setRemoved} takes the container out cleanly and the
     * fresh block entity builds a node at the new size.
     *
     * <p>Almost nothing is lost, because almost nothing here is worth keeping: capacity, patterns
     * and speed are all derived from the world, and the patterns themselves live in the Pattern
     * Storage blocks. The decision to keep them there pays for itself here.
     *
     * <p><strong>The exception is running tasks</strong>, which are derived from nothing and are
     * the player's materials. They are handed to the fresh block entity by {@link #adoptTasks}. Not
     * doing that meant adding one Pattern Storage block to a busy crafter silently cancelled every
     * job it was running -- the same loss as a reload, triggered by a build step instead.
     *
     * <p>Deferred to the server's task queue rather than done inline, because this runs from inside
     * the block entity tick and removing a block entity while the level is iterating them is how you
     * get a concurrent modification instead of a working crafter.
     */
    private void requestRecreate(final Level currentLevel) {
        if (this.recreateRequested || currentLevel.getServer() == null) {
            return;
        }
        this.recreateRequested = true;
        final BlockPos pos = this.worldPosition;
        currentLevel.getServer().execute(() -> {
            if (currentLevel.getBlockEntity(pos) != this) {
                return;
            }
            // Read before the removal, not after. Nothing in setRemoved() empties the task list --
            // leaving the network only detaches the tasks from storage -- but a list read off a
            // block entity that has already been torn down is the kind of thing that stays correct
            // right up until it does not.
            final List<Task> carried = List.copyOf(this.runningTasks());
            currentLevel.removeBlockEntity(pos);
            final BlockState state = currentLevel.getBlockState(pos);
            if (state.getBlock() instanceof ControllerBlock controllerBlock) {
                final BlockEntity fresh = controllerBlock.newBlockEntity(pos, state);
                if (fresh instanceof ControllerBlockEntity controller) {
                    // Before setBlockEntity, so the jobs are already aboard the first time anything
                    // ticks or looks at the new node.
                    controller.adoptHandoff(carried, this.journalId, this.legacyTasks);
                }
                if (fresh != null) {
                    currentLevel.setBlockEntity(fresh);
                }
            }
        });
    }
    /**
     * Whether the structure is actually running.
     *
     * <p><strong>"Has a network" is not a test of anything.</strong> RS's {@code NetworkBuilderImpl}
     * creates a network for a lone container when there is nothing to merge with, so
     * {@code getNetwork() != null} is true the moment this block initialises, cabled or not. An
     * earlier version used it and the screen lit up for every Controller ever placed.
     *
     * <p>So this asks RS's own question, the one {@code calculateActive} asks of every RS machine:
     * is energy required at all, and if so does the network hold at least what this structure draws.
     * A one-node network of our own making stores nothing, so it fails that on its own.
     */
    private boolean hasEnergy() {
        if (!RefinedStorageApi.INSTANCE.isEnergyRequired()) {
            return true;
        }
        final long stored = this.energyStored();
        // A missing network reads as -1 rather than 0, and is rejected here rather than being
        // allowed to satisfy a structure whose draw happens to be zero.
        return stored >= 0L && stored >= this.node.getEnergyUsage();
    }

    /**
     * Whether to leave the screen alone because the node has not finished joining a network yet.
     *
     * <p>The decision itself lives in {@link JoinGrace}, which carries the reasoning and is pinned
     * by {@code HeadlessJoinGraceCheck} — in particular that the grace <em>expires</em>, since a
     * screen that will not go dark would be a worse bug than the one this fixes.
     */
    private boolean stillJoining(final Level currentLevel, final ControllerState showing,
                                 final ControllerState wanted) {
        return this.joinGrace.suppressDarkening(
            currentLevel.getGameTime(),
            showing == ControllerState.ACTIVE && wanted == ControllerState.INACTIVE,
            this.energyStored() >= 0L);
    }

    /** Suppresses the load-time screen flicker; see {@link JoinGrace}. */
    private final JoinGrace joinGrace = new JoinGrace();

    /**
     * What the network is holding, or {@code -1} when there is no network to ask.
     *
     * <p>Extracted so {@link #hasEnergy} and the diagnostics read the <em>same</em> number. A
     * diagnostic that computes the answer a second way tells you about itself rather than about
     * the thing it is diagnosing, which is the rule the rest of the reporting here already follows.
     */
    private long energyStored() {
        final Network network = this.node.getNetwork();
        return network == null
            ? -1L
            : network.getComponent(EnergyNetworkComponent.class).getStored();
    }

    /**
     * What the node actually believes right now, for {@code /rsmbac info} to print beside the
     * screen.
     *
     * <p>These are the two halves that can disagree. Refined Storage's {@code doWork} returns
     * immediately unless {@code isActive()}, so a structure that is crafting <em>proves</em> the
     * node is active -- and if the screen says otherwise at the same moment, the screen is the
     * wrong half. Without printing both, telling them apart takes a round trip per guess.
     */
    public record Diagnostics(boolean nodeActive, boolean stepBehaviorActive, int stepsPerTick,
                              boolean energyRequired, long energyStored, long energyUsage) {
    }

    /** A snapshot of {@link Diagnostics}: reads state, changes none. */
    public Diagnostics diagnostics() {
        return new Diagnostics(this.node.isActive(), this.stepBehavior.active(),
            this.stepBehavior.stepsPerTick(), RefinedStorageApi.INSTANCE.isEnergyRequired(),
            this.energyStored(), this.node.getEnergyUsage());
    }

    /**
     * Where jobs were written up to 0.12.12, in this block's own NBT. Read once, to migrate a world;
     * written back unchanged until the {@link TaskJournal} has saved them, so a rolling chunk save
     * before the first full save cannot erase the only copy. See {@link TaskJournal} for why jobs no
     * longer live in the chunk.
     */
    private static final String TAG_TASKS = "tasks";

    /** This Controller's key into the {@link TaskJournal}; fixed for the life of the block. */
    private static final String TAG_JOURNAL_ID = "journal_id";

    private java.util.UUID journalId = java.util.UUID.randomUUID();

    /**
     * The id above is not in this block's saved NBT yet (a world from before 0.12.13). Nothing dirties
     * the chunk every tick any more, so without this the id would never be written, every load would
     * draw a new one, and no load would ever find its own journal entry. Marked on the first tick, not
     * while the chunk is still loading.
     */
    private boolean journalIdUnsaved;

    /** The pre-0.12.13 jobs this block loaded with, kept until the journal has saved them. */
    @Nullable
    private ListTag legacyTasks;

    /** Whether this block entity has taken its jobs from the journal (once, on joining the level). */
    private boolean journalRestored;

    /**
     * Set by {@link #requestRecreate}: the jobs were handed over by the block entity this one
     * replaces, and that hand-over is the answer even when it is empty.
     */
    private boolean handedOff;

    public java.util.UUID journalId() {
        return this.journalId;
    }

    /**
     * Takes this Controller's jobs from the {@link TaskJournal} and registers it there, before any
     * network join, so a restored job is aboard the node RS is about to be handed (see
     * {@link #pendingTasks}) and listening from the first tick (see {@link #savedCapacity}).
     */
    private void restoreFromJournal() {
        final Level currentLevel = this.level;
        if (this.journalRestored || currentLevel == null || currentLevel.isClientSide()
            || currentLevel.getServer() == null) {
            return;
        }
        this.journalRestored = true;
        final TaskJournal journal = TaskJournal.get(currentLevel.getServer());
        if (!this.handedOff) {
            final TaskJournal.Restored saved = journal.restore(this);
            if (saved != null) {
                // The journal's answer is the one that runs, even when empty. The chunk's pre-0.12.13
                // copy is only dropped once the journal FILE is known to hold this Controller: until
                // then it is the only copy a crash could recover.
                this.pendingTasks.addAll(saved.tasks());
                if (saved.onDisk()) {
                    if (this.legacyTasks != null) {
                        this.legacyTasks = null;
                        this.journalIdUnsaved = true; // marks the chunk on the first tick
                    }
                }
            } else if (this.legacyTasks != null) {
                this.pendingTasks.addAll(TaskPersistence.decodeAll(this.legacyTasks));
            }
        }
        journal.register(this);
    }

    /** Where the size the node was last built at is written. See {@link #savedCapacity}. */
    private static final String TAG_CAPACITY = "capacity";

    /**
     * The pattern capacity this structure had when it was saved, until {@link #clearRemoved} uses
     * it. Zero when there is none: a new block, a world saved before 0.11.6, or a structure that
     * never formed.
     *
     * <h2>Why a Controller that is otherwise stateless about its structure keeps this</h2>
     *
     * <p>Because being late onto the network loses the player's items. Refined Storage queues every
     * join ({@code initializeNetworkNodeContainer} → {@code ServerListener.queue}) and drains the
     * queue at {@code ServerTickEvent.Pre}, before any block entity ticks. RS's and Cable Tiers'
     * crafters queue theirs in {@code clearRemoved}, as they load, so they are on the network before
     * the first tick. Until 0.11.6 this block could not: its node's size is fixed at construction and
     * the size is not known until a scan, so it waited for its first tick and joined the tick after.
     *
     * <p>That one tick is precisely when a neighbouring crafter makes its first imports, and a job
     * only catches an output inserted while it is listening. Wraith's 1000x lava lamp job made every
     * lamp and then never finished, 2 glass short, with 2 glass loose in storage.
     * {@code aRestoredJobCatchesOutputOnTheFirstTickAfterLoad} reproduced it on 0.11.5.
     *
     * <h2>Why this does not make the Controller believe things about the world</h2>
     *
     * <p>It is a starting guess, not an answer. It sizes the node for the first join and nothing
     * else; the first scan still decides. If the scan agrees -- the structure was not changed while
     * it was unloaded, which is nearly always -- {@link #ensureCapacity} finds nothing to do. If it
     * disagrees, that is an ordinary capacity change and takes the ordinary resize path, carrying the
     * jobs across. A wrong guess costs exactly what every load cost before this existed.
     *
     * <p>And it is not the endless recreate loop that {@link #clearRemoved} used to warn about. That
     * came from joining at size <em>zero</em>, which always disagreed with the scan. A guess taken
     * from the structure's own last scan agrees with the next one unless the blocks moved.
     */
    private int savedCapacity;

    /**
     * Saves the jobs this structure is running, and the size its node was built at.
     *
     * <p>Speed, patterns and formed-ness are all read back out of the world, so writing them would
     * only create a second answer that can disagree with the blocks. Tasks are the one thing here
     * with no other home -- see {@link TaskPersistence}. The capacity is written only as a starting
     * guess for the next load; {@link #savedCapacity} explains why it is safe.
     */
    @Override
    protected void saveAdditional(final CompoundTag tag, final Provider registries) {
        super.saveAdditional(tag, registries);
        tag.putUUID(TAG_JOURNAL_ID, this.journalId);
        if (this.legacyTasks != null) {
            tag.put(TAG_TASKS, this.legacyTasks.copy());
        }
        // builtCapacity once a node has been built; otherwise whatever was loaded and not used yet,
        // so a block entity saved before it ever reaches a level does not forget its guess.
        final int capacity = this.builtCapacity > 0 ? this.builtCapacity : this.savedCapacity;
        if (capacity > 0) {
            tag.putInt(TAG_CAPACITY, capacity);
        }
    }

    /**
     * Restores the jobs -- into {@link #pendingTasks}, not onto the node.
     *
     * <p>The node that exists at this moment is the empty starting one: the structure has not been
     * read yet, so its real pattern capacity is unknown until the first refresh, and that node will
     * be replaced. <strong>Putting a task on it is what caused the Duplicate key disconnect in
     * 0.11.4</strong> -- Refined Storage can take a container around it first, and then the task is
     * on the network twice. {@link #pendingTasks} carries the reasoning.
     *
     * <p>A job therefore does not start until the structure has joined a network. That costs
     * nothing: {@code doWork} does nothing unless the node is active, and the node is not made
     * active until a formed, powered structure says so. A job waits out a broken or unpowered
     * crafter instead of dying with it, which is the behaviour either way.
     */
    @Override
    protected void loadAdditional(final CompoundTag tag, final Provider registries) {
        super.loadAdditional(tag, registries);
        if (this.journalRestored) {
            // NBT applied to a Controller already in the level and registered: /clone and /data merge
            // do this after placement. Its journal id stays the one it registered under (or a job
            // started here would not find its entry after a restart), and jobs in that NBT belong to
            // wherever it came from.
            this.savedCapacity = tag.getInt(TAG_CAPACITY);
            return;
        }
        if (tag.hasUUID(TAG_JOURNAL_ID)) {
            this.journalId = tag.getUUID(TAG_JOURNAL_ID);
            this.journalIdUnsaved = false;
        } else {
            this.journalIdUnsaved = true;
        }
        // Not decoded here: the journal, read when this block joins the level, is the answer, and
        // these are only used if it has no entry for this Controller (a world from before 0.12.13).
        this.legacyTasks = tag.contains(TAG_TASKS, Tag.TAG_LIST)
            ? tag.getList(TAG_TASKS, Tag.TAG_COMPOUND).copy() : null;
        // Read here, used in clearRemoved: a chunk load calls loadAdditional first and clearRemoved
        // once the block entity is being placed into the level, which is the earliest a join can be
        // queued.
        this.savedCapacity = tag.getInt(TAG_CAPACITY);
    }

    @Override
    public void setRemoved() {
        // Unload, rebuild or break: keep the jobs as they are this instant, for the next full save.
        // Before the network removal below, though that only detaches the jobs from storage.
        if (this.journalRestored && this.level != null && this.level.getServer() != null) {
            TaskJournal.get(this.level.getServer()).freeze(this);
        }
        super.setRemoved();
        // Not gated on joinedNetwork. The node having a network already proves RS holds our
        // container -- this.node and this.containerProvider are only ever replaced together -- and
        // that covers the case the flag cannot see: RS joining us through the capability before
        // the first refresh, then the chunk unloading before we notice. The flag's original job,
        // refusing to remove a container RS never received, is done by the network check alone.
        if (this.containerProvider != null && this.node.getNetwork() != null) {
            this.containerProvider.remove(this.level);
            this.joinedNetwork = false;
        }
    }

    @Override
    public void clearRemoved() {
        super.clearRemoved();
        // Joins here ONLY when the structure was saved with a size -- and otherwise, deliberately,
        // does not.
        //
        // Without a size, the node's pattern capacity is fixed at construction and the structure has
        // not been read yet, so joining now means joining at size zero, discovering the real size a
        // tick later, and rebuilding. Which rebuilds into another size-zero node, and so on: an
        // endless recreate loop that showed up as a structure that never powered on. The first
        // refresh joins instead, once the size is known.
        //
        // With a size, joining here is what puts restored jobs on the network as early as RS's and
        // Cable Tiers' own crafters, before any block entity ticks. See savedCapacity.
        this.restoreFromJournal();
        this.joinAtSavedCapacity();
    }

    /**
     * Joins the network at the size this structure was saved with, so its jobs are listening from
     * the first tick after load.
     *
     * <p>One shot: the guess is spent on the first join. A block entity built by
     * {@link #requestRecreate} has no guess and takes the ordinary first-refresh path, which is also
     * why a stale guess cannot loop -- after the one resize it causes, there is nothing left to
     * guess from.
     *
     * <p>Patterns are not re-queued here, and do not need to be. On a cache hit
     * {@link #ensureCapacity} returns early and skips its own {@code markAllDirty}; the patterns get
     * pushed anyway because loading a Pattern Storage block queues every stored pattern, <b>twice
     * over</b>. RS's {@code ContainerUtil.read} restores each slot through
     * {@code PatternInventory.setItem}, which fires the inventory listener, which marks the slot
     * dirty; and {@code PatternStorageBlockEntity.loadAdditional} then calls {@code markAllDirty}
     * as well, not trusting a bulk read to fire the listener. Either alone is enough -- switching
     * off only one left {@code aStructureLoadedAtItsSavedSizeStillPushesItsPatterns} passing, and it
     * fails only with both off. It holds this because "a crafter that silently has no patterns" is
     * the failure this would be.
     */
    private void joinAtSavedCapacity() {
        final Level currentLevel = this.level;
        if (this.savedCapacity <= 0 || this.joinedNetwork
            || currentLevel == null || currentLevel.isClientSide()) {
            return;
        }
        final int capacity = this.savedCapacity;
        this.savedCapacity = 0;
        // Installs the restored jobs onto the node being joined, which is the one invariant
        // pendingTasks exists to keep.
        this.rebuildNode(capacity);
        this.containerProvider = this.buildContainerProvider();
        // Queued by RS, not immediate: it drains at the next tick's Pre, alongside every other
        // crafter loaded in this tick, and before any of them ticks.
        this.containerProvider.initialize(currentLevel, null);
        this.joinedNetwork = true;
        // No setChanged: this is the size the chunk was saved with, and the chunk is still loading.
        this.builtCapacity = capacity;
    }
}
