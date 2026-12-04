package com.wraithhawit.rsmbac.test;

import com.wraithhawit.rsmbac.structure.CraftingBudget;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Random;

/**
 * Self-tests for {@link CraftingBudget}. Run with {@code ./gradlew budgetCheck}.
 *
 * <p>The budget decides how much of a tick a structure may spend crafting, so its failure modes are
 * a world that freezes (a grant far bigger than the time it is given) and a crafter that has stopped
 * (grants that never grow back). Neither throws, and neither shows up in any other test, so they are
 * pinned here against a model of Refined Storage's loop: per visit, one {@code getSteps}, then that
 * many steps run back to back, COMPLETED ending the loop early and IDLE not.
 *
 * <p>Time is a counter the model advances by each step's cost, so none of this needs a level, a
 * clock or a structure.
 */
public final class HeadlessBudgetCheck {
    private static final List<String> FAILURES = new ArrayList<>();
    private static int checks;

    private static final long MS = 1_000_000L;
    private static final long US = 1_000L;

    /** A maxed 16x16x16 of 64x CPUs, as on the 2026-12-02 load test. */
    private static final int MAXED = 175_360;

    private HeadlessBudgetCheck() {
    }

    public static void main(final String[] args) {
        aZeroBudgetAnswersTheFullRateEveryTime();
        switchingItOffForgetsAndBackOnStartsCold();
        theFirstTickOfAColdStructureIsBounded();
        aBurstAfterAnIdleSpellIsBounded();
        idleTicksKeepTheCostHistory();
        aSteadyExpensiveLoadUsesTheBudgetFairly();
        aCheapSinglePatternReachesItsFullRate();
        aCheapPatternAfterAnExpensiveOneRecovers();
        aBlockedPatternThatTurnsExpensiveIsBounded();
        aShortBlockIsBoundedByWhatWasConfirmed();
        aCostJumpDuringAShortBlockIsBounded();
        earlyCompletionDoesNotInflateTheNextGrant();
        whenTheBudgetCannotServeEveryoneItRotates();
        deniedVisitsCountTowardsTheExpectedVisits();
        twoTasksOnOnePatternBothProgress();
        batchCreditsDoNotStarveABatchedPattern();
        anEstimateAboveTheWholeBudgetStillRecovers();
        aCallOutsideATickIsBoundedAndChangesNothing();
        aRandomWalkOfCostsStaysBounded();
        manyJobsWithOneSlowVisitDoNotSpiral();
        aSubPatternWhoseOutputStaysInTheTaskDoesNotHalveTheBudget();
        theVisitDeadlineIsTheGrantAtTheLearnedPrice();
        aDeadlineBoundedBatchIsConfirmedInFull();
        enforcementSwitchedOffFallsBackToTheClampedEvidence();

        System.out.printf("budget checks: %d%n", checks);
        if (FAILURES.isEmpty()) {
            System.out.println("PASS");
            return;
        }
        FAILURES.forEach(f -> System.out.println("FAIL  " + f));
        System.out.printf("%d of %d checks failed%n", FAILURES.size(), checks);
        System.exit(1);
    }

    // ------------------------------------------------------------------ the model

    /** One task-pattern. Its steps cost {@code cost} while it has work and {@code idleCost} after. */
    private static final class Job {
        final Object key;
        final Object output;
        long remaining;
        long cost;
        long idleCost = 30L;
        boolean blocked;
        long per = 9L;
        /** Iterations one productive step does, as rstweaks' batching would; 1 = plain RS. */
        long batch = 1L;
        /** RS's own work on this visit beyond the Sim's usual overhead, e.g. a task's bookkeeping. */
        long extra;
        /** False for a sub-pattern whose output stays in the task: real work storage never sees. */
        boolean visible = true;
        long credits;
        long stepsGranted;
        long done;

        Job(final Object key, final long remaining, final long cost) {
            this.key = key;
            this.output = key;
            this.remaining = remaining;
            this.cost = cost;
        }
    }

    private static final class Sim implements CraftingBudget.OutputGauge {
        final CraftingBudget budget = new CraftingBudget();
        final Map<Object, Long> storage = new HashMap<>();
        final Map<Object, Long> perIteration = new HashMap<>();
        final long budgetNanos;
        final int rate;
        long clock = 1_000_000_000L;
        long worst;
        /** RS's own work per visit, outside any grant: task bookkeeping, the next lookup. */
        long overhead = 2 * US;
        /** Act as rstweaks 0.22.24+ batching does: ask for the visit deadline and end the visit at it. */
        boolean armed;
        /** Credit-only visits in a row for the first job, and the longest such streak. */
        int creditStreak;
        int longestCreditStreak;

        Sim(final long budgetNanos, final int rate) {
            this.budgetNanos = budgetNanos;
            this.rate = rate;
        }

        @Override
        public long stored(final Object key) {
            return this.storage.getOrDefault(key, 0L);
        }

        @Override
        public long perIteration(final Object key) {
            return this.perIteration.getOrDefault(key, 9L);
        }

        /** One server tick of the Controller: open, every visit in order, close. Returns its time. */
        long tick(final List<Job> jobs) {
            final long start = this.clock;
            this.budget.open(this.clock, this.budgetNanos);
            for (final Job job : jobs) {
                if (job.remaining <= 0L && job.credits <= 0L) {
                    continue;
                }
                this.perIteration.put(job.output, job.per);
                if (this.armed) {
                    this.budget.armNextVisit();
                }
                final int grant = this.budget.grant(job.key, this.clock, this.rate, this);
                job.stepsGranted += grant;
                final long visitDeadline = this.armed ? this.budget.visitDeadline() : Long.MAX_VALUE;
                final long doneBefore = job.done;
                boolean credited = false;
                for (int i = 0; i < grant; i++) {
                    if (i > 0 && this.clock >= visitDeadline) {
                        break;
                    }
                    if (job.credits > 0L) {
                        credited = true;
                        job.credits--;
                        this.clock += 10L;
                        continue;
                    }
                    if (job.blocked || job.remaining <= 0L) {
                        this.clock += job.idleCost;
                        continue;
                    }
                    final long n = Math.min(job.batch, job.remaining);
                    this.clock += job.cost * (job.batch > 1L ? Math.max(1L, n / 20L) : n);
                    job.remaining -= n;
                    job.done += n;
                    job.credits = n - 1L;
                    if (job.visible) {
                        this.storage.merge(job.output, n * job.per, Long::sum);
                    }
                    if (job.remaining <= 0L && job.credits <= 0L) {
                        break;
                    }
                }
                this.clock += this.overhead + job.extra;
                if (job == jobs.get(0) && grant > 0) {
                    if (credited && job.done == doneBefore) {
                        this.longestCreditStreak = Math.max(this.longestCreditStreak, ++this.creditStreak);
                    } else {
                        this.creditStreak = 0;
                    }
                }
            }
            this.budget.close(this.clock, this);
            final long took = this.clock - start;
            this.worst = Math.max(this.worst, took);
            this.clock += 50 * MS - Math.min(took, 50 * MS);
            return took;
        }

        long ticks(final List<Job> jobs, final int n) {
            long worstHere = 0L;
            for (int i = 0; i < n; i++) {
                worstHere = Math.max(worstHere, this.tick(jobs));
            }
            return worstHere;
        }
    }

    private static List<Job> jobs(final int count, final long remaining, final long cost) {
        final List<Job> list = new ArrayList<>();
        for (int i = 0; i < count; i++) {
            list.add(new Job("pattern-" + i, remaining, cost));
        }
        return list;
    }

    private static String ms(final long nanos) {
        return String.format("%.1fms", nanos / 1e6);
    }

    // ------------------------------------------------------------------ the checks

    private static void aZeroBudgetAnswersTheFullRateEveryTime() {
        final Sim sim = new Sim(0L, MAXED);
        final List<Job> three = jobs(3, 10_000_000L, 1L);
        sim.tick(three);
        final CraftingBudget.Telemetry t = sim.budget.telemetry();
        expect("a zero budget grants every visit the full rate (got " + t.granted() + " for "
            + t.visits() + " visits)", t.granted() == 3L * MAXED && t.maxGrant() == MAXED);
        expect("a zero budget denies nothing", t.denied() == 0);
        expect("outside a tick a zero budget is still the full rate",
            CraftingBudget.outsideTick(MAXED, 0L) == MAXED);
    }

    private static void switchingItOffForgetsAndBackOnStartsCold() {
        final CraftingBudget budget = new CraftingBudget();
        final Sim on = new Sim(45 * MS, MAXED);
        on.ticks(jobs(1, 100_000_000L, 200L), 40);
        final long warm = on.budget.telemetry().maxGrant();
        // Same object, budget toggled: drive it by hand.
        budget.open(0L, 45 * MS);
        budget.close(1L, CraftingBudget.OutputGauge.NONE);
        budget.open(0L, 0L);
        final int off = budget.grant("p", 1L, MAXED, CraftingBudget.OutputGauge.NONE);
        budget.close(2L, CraftingBudget.OutputGauge.NONE);
        expect("switched off, a visit gets the full rate", off == MAXED);
        budget.open(10L, 45 * MS);
        final int back = budget.grant("p", 11L, MAXED, CraftingBudget.OutputGauge.NONE);
        budget.close(12L, CraftingBudget.OutputGauge.NONE);
        expect("switched back on, the first grant is a cold one (" + back + ")",
            back <= CraftingBudget.coldGrant(45 * MS));
        expect("the warmed-up structure did grow past a cold grant (" + warm + ")",
            warm > CraftingBudget.coldGrant(45 * MS));
    }

    private static void theFirstTickOfAColdStructureIsBounded() {
        for (final long budget : new long[] {5 * MS, 45 * MS}) {
            for (final long cost : new long[] {22 * US, 75 * US, 600 * US}) {
                final Sim sim = new Sim(budget, MAXED);
                final long first = sim.tick(jobs(3, 222_223L, cost));
                final long bound = budget + CraftingBudget.coldGrant(budget) * cost + 3 * sim.overhead;
                expect("cold first tick at " + ms(budget) + ", " + cost / US + "us/step took "
                    + ms(first) + ", bound " + ms(bound), first <= bound);
            }
        }
        // Restart under a backlog: 90 tasks restored at once, 75us a step, 5ms budget.
        final Sim restart = new Sim(5 * MS, MAXED);
        final long worst = restart.ticks(jobs(90, 1_000_000L, 75 * US), 200);
        expect("90 restored tasks at 75us never take a tick past 2x the budget (" + ms(worst) + ")",
            worst <= 2 * 5 * MS + CraftingBudget.coldGrant(5 * MS) * 75 * US);
    }

    private static void aBurstAfterAnIdleSpellIsBounded() {
        for (final long budget : new long[] {5 * MS, 45 * MS}) {
            final Sim sim = new Sim(budget, MAXED);
            // A previous burst that finished, then two minutes of nothing.
            sim.ticks(jobs(3, 50_000L, 22 * US), 600);
            sim.ticks(List.of(), 2400);
            sim.worst = 0L;
            // The next burst, on a network that has meanwhile got three times dearer.
            final List<Job> burst = jobs(3, 2_000_000L, 75 * US);
            final long worst = sim.ticks(burst, 200);
            expect("burst after idle at " + ms(budget) + ": worst tick " + ms(worst),
                worst <= budget + CraftingBudget.coldGrant(budget) * 75 * US + 4 * sim.overhead
                    + 2 * 75 * US * Math.max(1L, budget / (75 * US)));
            expect("and it crafts: " + burst.get(0).done + " iterations of the first job",
                burst.get(0).done > 0);
        }
    }

    private static void idleTicksKeepTheCostHistory() {
        final Sim sim = new Sim(45 * MS, MAXED);
        sim.ticks(jobs(2, 10_000_000L, 40 * US), 100);
        final long learned = sim.budget.telemetry().nanosPerStep();
        sim.ticks(List.of(), 5000);
        expect("idle ticks leave the learned cost alone (" + learned + " -> "
                + sim.budget.telemetry().nanosPerStep() + ")",
            sim.budget.telemetry().nanosPerStep() == learned);
        expect("and the learned cost is close to the real one (" + learned + "ns)",
            learned >= 40 * US && learned <= 50 * US);
    }

    private static void aSteadyExpensiveLoadUsesTheBudgetFairly() {
        for (final long budget : new long[] {5 * MS, 45 * MS}) {
            final Sim sim = new Sim(budget, MAXED);
            final List<Job> three = jobs(3, 100_000_000L, 22 * US);
            sim.ticks(three, 40);
            long sum = 0L;
            long max = 0L;
            final long[] before = new long[3];
            for (int i = 0; i < 3; i++) {
                before[i] = three.get(i).done;
            }
            for (int i = 0; i < 200; i++) {
                final long took = sim.tick(three);
                sum += took;
                max = Math.max(max, took);
            }
            final long mean = sum / 200;
            expect("steady 22us load at " + ms(budget) + ": mean tick " + ms(mean)
                + " is within 60%..115% of the budget", mean >= budget * 6 / 10
                && mean <= budget * 115 / 100);
            expect("steady 22us load at " + ms(budget) + ": worst tick " + ms(max),
                max <= budget + budget / 2 + 3 * sim.overhead);
            long lo = Long.MAX_VALUE;
            long hi = 0L;
            for (int i = 0; i < 3; i++) {
                final long d = three.get(i).done - before[i];
                lo = Math.min(lo, d);
                hi = Math.max(hi, d);
            }
            expect("three equal jobs share it within 2x (" + lo + ".." + hi + ")",
                lo > 0 && hi <= 2 * lo);
        }
    }

    private static void aCheapSinglePatternReachesItsFullRate() {
        // 0.2us a step: the full rate costs 35ms, so 45ms affords all of it.
        final Sim sim = new Sim(45 * MS, MAXED);
        final List<Job> one = jobs(1, 1_000_000_000L, 200L);
        int reached = -1;
        for (int i = 0; i < 40; i++) {
            sim.tick(one);
            if (reached < 0 && sim.budget.telemetry().maxGrant() == MAXED) {
                reached = i;
            }
        }
        expect("a cheap single pattern reaches the full rate within 15 ticks (tick " + reached + ")",
            reached >= 0 && reached <= 15);
        // At 5ms the same pattern is time-bound: ~25,000 a tick.
        final Sim tight = new Sim(5 * MS, MAXED);
        final List<Job> also = jobs(1, 1_000_000_000L, 200L);
        tight.ticks(also, 30);
        final long before = also.get(0).done;
        tight.ticks(also, 100);
        final long perTick = (also.get(0).done - before) / 100;
        expect("at 5ms it does what 5ms affords (" + perTick + "/tick, ideal 25,000)",
            perTick >= 15_000 && perTick <= 27_000);
    }

    private static void aCheapPatternAfterAnExpensiveOneRecovers() {
        final Sim sim = new Sim(45 * MS, MAXED);
        sim.ticks(jobs(3, 100_000L, 75 * US), 400);
        final List<Job> cheap = jobs(1, 1_000_000_000L, 200L);
        int reached = -1;
        for (int i = 0; i < 60; i++) {
            sim.tick(cheap);
            if (reached < 0 && sim.budget.telemetry().maxGrant() == MAXED) {
                reached = i;
            }
        }
        expect("after an expensive job, a cheap one is back at the full rate within 25 ticks"
            + " (tick " + reached + ")", reached >= 0 && reached <= 25);
    }

    private static void aBlockedPatternThatTurnsExpensiveIsBounded() {
        for (final long budget : new long[] {5 * MS, 45 * MS}) {
            final Sim sim = new Sim(budget, MAXED);
            // It ran expensive, then waited on a processing step for half a minute: thousands of
            // idle visits at 30ns a step, which would teach a time-only estimate that steps are
            // nearly free.
            final Job job = new Job("root", 5_000_000L, 22 * US);
            final List<Job> one = List.of(job);
            sim.ticks(one, 100);
            job.blocked = true;
            sim.ticks(one, 600);
            sim.worst = 0L;
            job.blocked = false;
            final long worst = sim.ticks(one, 100);
            final long bound = budget + CraftingBudget.coldGrant(budget) * 22 * US + 2 * sim.overhead;
            expect("blocked 30s then 22us/step at " + ms(budget) + ": worst tick " + ms(worst)
                + ", bound " + ms(bound), worst <= Math.max(bound, budget * 3 / 2));
        }
        // The same with no history at all: it is blocked from the first tick.
        final Sim fresh = new Sim(45 * MS, MAXED);
        final Job job = new Job("root", 5_000_000L, 75 * US);
        job.blocked = true;
        fresh.ticks(List.of(job), 400);
        fresh.worst = 0L;
        job.blocked = false;
        final long worst = fresh.ticks(List.of(job), 100);
        expect("blocked from the start then 75us/step: worst tick " + ms(worst),
            worst <= 45 * MS + CraftingBudget.coldGrant(45 * MS) * 75 * US + 2 * fresh.overhead);
    }

    private static void aShortBlockIsBoundedByWhatWasConfirmed() {
        final Sim sim = new Sim(45 * MS, MAXED);
        final Job job = new Job("root", 50_000_000L, 22 * US);
        sim.ticks(List.of(job), 100);
        job.blocked = true;
        sim.ticks(List.of(job), 10);
        sim.worst = 0L;
        job.blocked = false;
        final long worst = sim.ticks(List.of(job), 20);
        expect("a half-second block then the same work: worst tick " + ms(worst)
            + " stays within 3x the budget", worst <= 3 * 45 * MS);
    }

    /**
     * The network got 3.4x dearer (47 -> 90 live tasks) while the structure's only pattern sat
     * blocked for half a second: the case where both the learned cost and the confirmed size are
     * stale. Documented bound: the confirmed grant, twice over, at the new price.
     */
    private static void aCostJumpDuringAShortBlockIsBounded() {
        for (final long budget : new long[] {5 * MS, 45 * MS}) {
            final Sim sim = new Sim(budget, MAXED);
            final Job job = new Job("root", 50_000_000L, 22 * US);
            sim.ticks(List.of(job), 200);
            job.blocked = true;
            sim.ticks(List.of(job), 10);
            job.blocked = false;
            job.cost = 75 * US;
            sim.worst = 0L;
            final long worst = sim.ticks(List.of(job), 40);
            expect("cost x3.4 during a 10-tick block at " + ms(budget) + ": worst tick " + ms(worst),
                worst <= budget * 2 * 75 / 22 + 2 * sim.overhead && worst <= 250 * MS);
        }
    }

    private static void earlyCompletionDoesNotInflateTheNextGrant() {
        final Sim sim = new Sim(45 * MS, MAXED);
        // A stream of one-iteration jobs: each completes on its first step of a big grant.
        for (int i = 0; i < 300; i++) {
            sim.tick(List.of(new Job("tiny-" + (i % 5), 1L, 22 * US)));
        }
        sim.worst = 0L;
        final long worst = sim.ticks(jobs(3, 2_000_000L, 22 * US), 50);
        expect("after 300 early completions, a real burst's worst tick is " + ms(worst),
            worst <= 45 * MS + CraftingBudget.coldGrant(45 * MS) * 22 * US * 2);
    }

    private static void whenTheBudgetCannotServeEveryoneItRotates() {
        // 50 visits at 2ms a step against 5ms: two or three steps a tick for fifty visits.
        final Sim sim = new Sim(5 * MS, MAXED);
        final List<Job> fifty = jobs(50, 1_000_000L, 2 * MS);
        // The cold first tick gives its first visit a cold grant; fairness is about what follows.
        final long first = sim.tick(fifty);
        expect("the cold first tick of a 2ms/step load is within budget + one cold grant ("
            + ms(first) + ")", first <= 5 * MS + CraftingBudget.coldGrant(5 * MS) * 2 * MS + 50 * sim.overhead);
        sim.ticks(fifty, 4);
        final long[] before = new long[50];
        for (int i = 0; i < 50; i++) {
            before[i] = fifty.get(i).done;
        }
        sim.worst = 0L;
        sim.ticks(fifty, 100);
        long lo = Long.MAX_VALUE;
        long hi = 0L;
        for (int i = 0; i < 50; i++) {
            final long d = fifty.get(i).done - before[i];
            lo = Math.min(lo, d);
            hi = Math.max(hi, d);
        }
        expect("fifty starved visits all get served (fewest " + lo + ")", lo > 0);
        expect("and evenly (" + lo + ".." + hi + ")", hi <= 2 * lo + 1);
        expect("starved ticks stay near the budget (worst " + ms(sim.worst) + ")",
            sim.worst <= 5 * MS + 2 * MS + 50 * sim.overhead);
    }

    private static void deniedVisitsCountTowardsTheExpectedVisits() {
        final Sim sim = new Sim(5 * MS, MAXED);
        sim.tick(jobs(50, 1_000_000L, 2 * MS));
        final CraftingBudget.Telemetry t = sim.budget.telemetry();
        expect("every visit is counted, served or not (" + t.visits() + " = " + t.served() + " + "
            + t.denied() + ")", t.visits() == 50 && t.served() + t.denied() == 50 && t.denied() > 0);
    }

    private static void twoTasksOnOnePatternBothProgress() {
        final Sim sim = new Sim(45 * MS, MAXED);
        final Job a = new Job("shared", 10_000_000L, 22 * US);
        final Job b = new Job("shared", 10_000_000L, 22 * US);
        sim.ticks(List.of(a, b), 200);
        expect("two tasks on one pattern both progress (" + a.done + ", " + b.done + ")",
            a.done > 0 && b.done > 0 && Math.max(a.done, b.done) <= 2 * Math.min(a.done, b.done));
    }

    private static void batchCreditsDoNotStarveABatchedPattern() {
        // rstweaks' batching: one step does up to 1000 iterations, then 999 credited steps do
        // nothing. A grant has to be able to reach past the credits or throughput collapses.
        final Sim plain = new Sim(45 * MS, MAXED);
        final List<Job> serial = jobs(1, 1_000_000_000L, 1 * US);
        plain.ticks(serial, 100);
        final Sim batched = new Sim(45 * MS, MAXED);
        final List<Job> batch = jobs(1, 1_000_000_000L, 1 * US);
        batch.get(0).batch = 1000L;
        batched.ticks(batch, 100);
        expect("batching is not slower than serial stepping (" + batch.get(0).done + " vs "
            + serial.get(0).done + ")", batch.get(0).done >= serial.get(0).done);
        expect("batched ticks stay bounded (" + ms(batched.worst) + ")",
            batched.worst <= 2 * 45 * MS);
    }

    private static void anEstimateAboveTheWholeBudgetStillRecovers() {
        final Sim sim = new Sim(5 * MS, MAXED);
        // One visit costs 20ms of RS's own work (a huge initial extraction, say) on a 1-step grant.
        sim.overhead = 20 * MS;
        sim.tick(jobs(1, 10L, 1 * US));
        sim.overhead = 2 * US;
        final List<Job> three = jobs(3, 10_000_000L, 1 * US);
        sim.tick(three);
        expect("an estimate above the whole budget still serves someone the next tick",
            sim.budget.telemetry().served() >= 1);
        sim.ticks(three, 60);
        final long before = three.get(0).done;
        sim.ticks(three, 20);
        final long perTick = (three.get(0).done - before) / 20;
        expect("and is back to using the budget within 60 ticks (" + perTick
            + "/tick per job, ideal ~1,600)", perTick >= 1000);
    }

    private static void aCallOutsideATickIsBoundedAndChangesNothing() {
        final CraftingBudget budget = new CraftingBudget();
        final int outside = budget.grant("p", 0L, MAXED, CraftingBudget.OutputGauge.NONE);
        expect("a grant outside a tick is bounded (" + outside + ")",
            outside <= Math.max(CraftingBudget.coldGrant(5 * MS), MAXED));
        expect("outside a tick with a budget, the answer is a cold grant",
            CraftingBudget.outsideTick(MAXED, 45 * MS) == CraftingBudget.coldGrant(45 * MS));
        expect("and nothing was recorded", budget.telemetry().totalTicks() == 0L);
    }

    private static void aRandomWalkOfCostsStaysBounded() {
        final Random random = new Random(20261202L);
        for (final long budget : new long[] {5 * MS, 45 * MS}) {
            final Sim sim = new Sim(budget, MAXED);
            final List<Job> pool = jobs(8, Long.MAX_VALUE / 4, 22 * US);
            long cost = 22 * US;
            long worst = 0L;
            for (int t = 0; t < 4000; t++) {
                // The network's cost per step drifts with the number of live tasks: at most 2x a
                // tick, between 0.3us and 75us.
                cost = Math.max(300L, Math.min(75 * US, cost * (50 + random.nextInt(151)) / 100));
                final List<Job> live = new ArrayList<>();
                for (final Job job : pool) {
                    job.cost = cost;
                    if (random.nextInt(200) == 0) {
                        job.blocked = !job.blocked;
                    }
                    if (random.nextInt(3) > 0) {
                        live.add(job);
                    }
                }
                if (random.nextInt(500) == 0) {
                    sim.ticks(List.of(), random.nextInt(2400));
                }
                worst = Math.max(worst, sim.tick(live));
            }
            final long bound = 3 * budget + CraftingBudget.coldGrant(budget) * 75 * US;
            expect("random walk of costs at " + ms(budget) + ": worst tick " + ms(worst)
                + ", bound " + ms(bound), worst <= bound);
        }
    }

    /**
     * The 2026-12-02 night F5 run: 21 burst tasks queued on one structure at ~11us a step, budget
     * 5ms. Some visit in each tick also carried ~0.6ms of Refined Storage's own work. Priced by the
     * tick's worst visit, a step looked ~200us, so grants shrank, so that visit's overhead looked
     * bigger still: 63 steps a tick in 2ms of a 5ms budget, a seventh of what fits.
     */
    private static void manyJobsWithOneSlowVisitDoNotSpiral() {
        final Sim sim = new Sim(5 * MS, MAXED);
        sim.overhead = 50 * US;
        final List<Job> many = jobs(21, 100_000_000L, 11 * US);
        many.get(0).extra = 600 * US;
        sim.ticks(many, 200);
        long sum = 0L;
        long max = 0L;
        long granted = 0L;
        for (int i = 0; i < 200; i++) {
            final long took = sim.tick(many);
            sum += took;
            max = Math.max(max, took);
            granted += sim.budget.telemetry().granted();
        }
        final long mean = sum / 200;
        final long perTick = granted / 200;
        final long fits = (5 * MS - 21 * 50 * US - 600 * US) / (11 * US);
        expect("21 jobs with one slow visit at 5ms: mean tick " + ms(mean)
            + " uses at least 70% of the budget", mean >= 5 * MS * 7 / 10);
        expect("21 jobs with one slow visit at 5ms: " + perTick + " steps a tick, at least half of the ~"
            + fits + " that fit", perTick >= fits / 2);
        expect("21 jobs with one slow visit at 5ms: worst tick " + ms(max),
            max <= 5 * MS * 3 / 2 + 600 * US + 21 * 50 * US);
    }

    /**
     * The 2026-12-03 chain test: oak log -> planks (a sub-pattern; its planks stay in the task) ->
     * buttons (the root, whose output lands). 0.12.9 charged the planks visit's time to the buttons
     * that landed, so a step looked ~2.2x dearer than it was and the structure used about half its
     * budget: 130k crafts/s at 5ms against 0.12.8's 220k. Two levels deep here; deeper trees would
     * have been worse.
     */
    private static void aSubPatternWhoseOutputStaysInTheTaskDoesNotHalveTheBudget() {
        for (final long budget : new long[] {5 * MS, 45 * MS}) {
            final Sim sim = new Sim(budget, MAXED);
            final Job planks = new Job("planks", 100_000_000L, 400L);
            planks.visible = false;
            final Job buttons = new Job("buttons", 100_000_000L, 400L);
            final List<Job> chain = List.of(planks, buttons);
            sim.ticks(chain, 100);
            long sum = 0L;
            long max = 0L;
            for (int i = 0; i < 200; i++) {
                final long took = sim.tick(chain);
                sum += took;
                max = Math.max(max, took);
            }
            final long mean = sum / 200;
            expect("a hidden sub-pattern at " + ms(budget) + ": mean tick " + ms(mean)
                + " uses at least 85% of the budget", mean >= budget * 85 / 100);
            expect("a hidden sub-pattern at " + ms(budget) + ": worst tick " + ms(max),
                max <= budget + budget / 2 + 2 * sim.overhead);
        }
    }

    /**
     * The D5 credit drain (2026-12-03): at 5 ms a 1,024-iteration batch confirmed only its 25-step
     * grant, credits drained 25 a tick, and batching ran barely faster than plain stepping. With the
     * visit bounded by its deadline the landing counts in full.
     */
    private static void aDeadlineBoundedBatchIsConfirmedInFull() {
        final long[] done = new long[2];
        final long[] worst = new long[2];
        final int[] streak = new int[2];
        for (int armed = 0; armed < 2; armed++) {
            final Sim sim = new Sim(5 * MS, MAXED);
            sim.armed = armed == 1;
            final List<Job> one = jobs(1, 1_000_000_000L, 6 * US);   // an ordinary step: ~6us
            one.get(0).batch = 1024L;                                 // a batch: ~51 steps' time
            sim.ticks(one, 20);                                       // warm up
            final long before = one.get(0).done;
            sim.longestCreditStreak = 0;
            sim.worst = 0L;
            sim.ticks(one, 200);
            done[armed] = one.get(0).done - before;
            worst[armed] = sim.worst;
            streak[armed] = sim.longestCreditStreak;
        }
        expect("unbounded (old clamp): the credit drain is reproduced -- long credit-only streaks ("
            + streak[0] + " visits)", streak[0] >= 10);
        expect("deadline-bounded: at least 5x the iterations at 5 ms (" + done[1] + " vs " + done[0] + ")",
            done[1] >= 5 * done[0]);
        expect("deadline-bounded: credit-only streaks stay short (" + streak[1] + ")", streak[1] <= 2);
        expect("deadline-bounded: the worst tick stays near the budget (" + ms(worst[1]) + ")",
            worst[1] <= 5 * MS + 2 * MS);
    }

    /** Growth earned under enforced deadlines must not outlive the enforcement (Astra, 2026-12-03). */
    private static void enforcementSwitchedOffFallsBackToTheClampedEvidence() {
        final Sim sim = new Sim(5 * MS, MAXED);
        sim.armed = true;
        final List<Job> one = jobs(1, 1_000_000_000L, 6 * US);
        one.get(0).batch = 1024L;
        sim.ticks(one, 60);
        final long armedGrant = sim.budget.telemetry().maxGrant();
        sim.armed = false;
        sim.tick(one);
        final long firstOff = sim.budget.telemetry().maxGrant();
        final long cold = CraftingBudget.coldGrant(5 * MS);
        expect("with deadlines enforced the grant grew (" + armedGrant + ")", armedGrant > 100L * cold);
        expect("the very first visit without the promise is sized cold, like 0.12.11 (" + firstOff
            + ", cold " + cold + ")", firstOff <= cold);
        // A promise after the grant (the 0.12.11 / rstweaks 0.22.24 order) arms nothing.
        final CraftingBudget late = new CraftingBudget();
        late.open(0L, 5 * MS);
        late.grant("p", 1L, MAXED, CraftingBudget.OutputGauge.NONE);
        late.armNextVisit();
        expect("a promise made after the grant does not arm the visit already granted", !late.visitArmed());
        late.close(2L, CraftingBudget.OutputGauge.NONE);
        expect("and a closed tick forgets an unused promise", !late.visitArmed());
    }

    private static void theVisitDeadlineIsTheGrantAtTheLearnedPrice() {
        final CraftingBudget budget = new CraftingBudget();
        expect("no tick open: no visit deadline", budget.visitDeadline() == Long.MAX_VALUE);
        budget.open(1_000L, 45 * MS);
        final int grant = budget.grant("p", 2_000L, MAXED, CraftingBudget.OutputGauge.NONE);
        final long expected = 2_000L + grant * CraftingBudget.COLD_NANOS_PER_STEP;
        expect("a granted visit's deadline is its start plus the grant at the learned price ("
            + budget.visitDeadline() + " vs " + expected + ")", budget.visitDeadline() == expected);
        expect("the cold visit deadline fits inside the tick budget",
            budget.visitDeadline() <= 1_000L + 45 * MS + CraftingBudget.COLD_NANOS_PER_STEP);
        budget.close(3_000L, CraftingBudget.OutputGauge.NONE);
        expect("a closed tick has no visit deadline", budget.visitDeadline() == Long.MAX_VALUE);
        budget.open(10_000L, 45 * MS);
        final int late = budget.grant("p", 10_000L + 46 * MS, MAXED, CraftingBudget.OutputGauge.NONE);
        expect("a visit denied after the tick deadline has no visit deadline (grant " + late + ")",
            late == 0 && budget.visitDeadline() == Long.MAX_VALUE);
        budget.close(10_000L + 47 * MS, CraftingBudget.OutputGauge.NONE);
        budget.open(0L, 0L);
        budget.grant("p", 1L, MAXED, CraftingBudget.OutputGauge.NONE);
        expect("a disabled budget sets no visit deadline", budget.visitDeadline() == Long.MAX_VALUE);
        budget.close(2L, CraftingBudget.OutputGauge.NONE);
    }

    private static void expect(final String what, final boolean ok) {
        checks++;
        if (!ok) {
            FAILURES.add(what);
        } else {
            System.out.println("ok    " + what);
        }
    }
}
