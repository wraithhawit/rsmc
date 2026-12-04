package com.wraithhawit.rsmbac.structure;

import java.util.function.LongSupplier;

import com.refinedmods.refinedstorage.api.autocrafting.Pattern;
import com.refinedmods.refinedstorage.api.autocrafting.task.StepBehavior;

/**
 * What Refined Storage is actually handed: the structure's rated speed, spent through the tick's
 * {@link CraftingBudget}.
 *
 * <p>{@link StructureStepBehavior} remains the rate itself -- a pure description of the structure
 * that {@code /rsmbac info} and the gametests read. This is the part with state, and it keeps the
 * two calls RS makes apart on purpose:
 *
 * <ul>
 *   <li>{@link #canStep} is side-effect free: formed, powered and rated, or not. It never says no
 *       because the tick is out of time, because RS would then skip {@code getSteps} and the visit
 *       would go uncounted.</li>
 *   <li>{@link #getSteps} is where each visit is counted and its grant accounted, once. Zero means
 *       "not this tick", which RS treats exactly like an idle step.</li>
 * </ul>
 */
public final class BudgetedStepBehavior implements StepBehavior {
    private final StructureStepBehavior rated;
    private final CraftingBudget budget;
    private final CraftingBudget.OutputGauge gauge;
    private final LongSupplier configuredBudgetNanos;

    public BudgetedStepBehavior(final StructureStepBehavior rated, final CraftingBudget budget,
                                final CraftingBudget.OutputGauge gauge,
                                final LongSupplier configuredBudgetNanos) {
        this.rated = rated;
        this.budget = budget;
        this.gauge = gauge;
        this.configuredBudgetNanos = configuredBudgetNanos;
    }

    public StructureStepBehavior rated() {
        return this.rated;
    }

    /**
     * When the visit {@link #getSteps} last granted should be over, in {@link System#nanoTime()}
     * terms; {@link Long#MAX_VALUE} when no deadline applies. Optional: Refined Storage never calls
     * it. rstweaks' batched stepping looks it up by name and ends a visit early once it has passed,
     * because a batched grant is priced at the batched cost but can finish at the full one (see
     * {@link CraftingBudget#visitDeadline()}). Public and dependency-free on purpose.
     *
     */
    public long visitDeadlineNanos() {
        return this.budget.visitDeadline();
    }

    /**
     * A loop owner's promise, made right before {@link #getSteps}, to end the coming visit at
     * {@link #visitDeadlineNanos()}. That lets the visit be sized from the full landings of earlier
     * bounded visits instead of the grant-clamped ones (0.12.12, the credit-drain fix). Optional and
     * dependency-free like the deadline itself; rstweaks 0.22.26+ calls it by name.
     */
    public void armNextVisit() {
        this.budget.armNextVisit();
    }

    @Override
    public boolean canStep(final Pattern pattern) {
        return this.rated.canStep(pattern);
    }

    @Override
    public int getSteps(final Pattern pattern) {
        if (!this.rated.active()) {
            return 0;
        }
        final int rate = this.rated.stepsPerTick();
        if (!this.budget.isOpen()) {
            // Not inside the Controller's doWork. Refined Storage 2.0.9 never calls from anywhere
            // else; if something does, it gets a cold-sized grant and the tick's books are not
            // touched.
            return CraftingBudget.outsideTick(rate, this.configuredBudgetNanos.getAsLong());
        }
        return this.budget.grant(pattern, System.nanoTime(), rate, this.gauge);
    }
}
