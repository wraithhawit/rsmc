package com.wraithhawit.rsmbac.structure;

/**
 * Spends a structure's crafting time inside one tick, one Refined Storage visit at a time.
 *
 * <h2>What Refined Storage does with a grant</h2>
 *
 * <p>Every tick the Controller calls {@code doWork}, and RS walks every task on the node and every
 * pattern of each task. For each one ("a visit") it asks {@code canStep(pattern)}, then
 * {@code getSteps(pattern)} exactly once, then runs that many steps synchronously. COMPLETED ends
 * the loop early; IDLE does not, so an idle pattern burns its whole grant. RS cannot be interrupted
 * inside a grant, so the only control is how big each grant is when it is handed out.
 *
 * <h2>What went wrong before 0.12.8</h2>
 *
 * <p>The old budget handed every visit the same per-pattern allowance and only learned afterwards
 * whether the tick had fit. It could not see how many visits there were or what it had actually
 * handed out, and an idle tick counted as a tick that fit, so the allowance climbed back to the full
 * rate between jobs. The first tick of the next job then ran {@code 3 x 175,360} steps at ~22us each:
 * an eleven-second tick (2026-12-02, LuV/ZPM load test).
 *
 * <h2>What it does now</h2>
 *
 * <ul>
 *   <li><b>One deadline per tick, shared by every visit</b>, started just before {@code doWork}.
 *       Each grant is sized from the time still left, divided among the visits still expected this
 *       tick (last tick's count, denied visits included), using a learned cost per step. A visit
 *       after the deadline gets nothing. The deadline is soft: the worst tick is the budget plus
 *       one grant.</li>
 *   <li><b>The structure's rated speed stays the per-visit ceiling</b>, as before. There is no
 *       whole-structure step cap: with cheap steps the structure still does its full rate on every
 *       pattern.</li>
 *   <li><b>Grants grow at most twofold per tick, from confirmed work.</b> A grant may be at most
 *       twice the most iterations a single visit was recently <em>seen</em> to complete, which is
 *       read from the pattern's output landing in network storage. Idle loops, early completion
 *       and rstweaks' batch credits all make time-per-granted-step look cheap; none of them land
 *       outputs, so none of them can inflate this. It decays when nothing is confirmed, so after an
 *       idle spell, a restart, or a pattern blocked for a few seconds, the first grant is a cold one
 *       again.</li>
 *   <li><b>A cold grant is sized for the configured budget</b>: {@code budget / 200us}, so 25
 *       steps at 5ms and 225 at 45ms. A fixed seed of 1,000 steps would already cost 75ms at the
 *       75us a step measured on a busy network.</li>
 *   <li><b>The cost per step is learned from the whole tick</b>: the time of the visits whose output
 *       landed, added up, divided by the iterations that landed. A visit nothing landed from is
 *       left out: an idle loop would make work look cheap, and a sub-pattern whose output stays in
 *       the task would make it look dear (0.12.9 charged its time to the root's output and left half
 *       the budget unused on a two-level chain). A tick where nothing landed falls back to all time
 *       over steps granted, and then may only ease down slowly. With equal shares this is what the
 *       next tick's total will cost, whatever the mix of patterns. It is taken at once when higher and allowed to
 *       fall by at most half per tick, and an idle tick leaves it alone, so history survives the
 *       gaps between jobs. (0.12.8 took the tick's <em>worst</em> visit instead. A visit's time
 *       includes Refined Storage's own work around it, so with many small grants one visit's
 *       bookkeeping made every step look dear, grants shrank, and the same bookkeeping looked dearer
 *       still: on 2026-12-02 21 queued jobs at 5ms got 63 steps a tick in 2ms of the budget.)</li>
 *   <li><b>When the budget cannot afford one step for every visit</b>, the visits are served in
 *       a rotated order and the rotation moves on each tick, so a visit late in RS's order is not
 *       starved forever. At least one step is granted per tick, so a bad estimate can always be
 *       corrected.</li>
 * </ul>
 *
 * <p>A budget of zero or less disables all of it: every visit gets the full rate, exactly as
 * {@link StructureStepBehavior} always answered, and the learned state is forgotten.
 *
 * <p>Pure arithmetic with time and storage passed in, so it is testable without a game; see
 * {@code HeadlessBudgetCheck}.
 */
public final class CraftingBudget {
    /** What a step is assumed to cost before anything has been measured: 200us. */
    public static final long COLD_NANOS_PER_STEP = 200_000L;

    /** A grant may be at most this many times the largest recently confirmed visit. */
    static final long GROWTH = 2L;

    /** The confirmed size loses 1/32 a tick without fresh evidence: a half-life of ~1.1 seconds. */
    private static final int TRUST_DECAY_SHIFT = 5;

    /** Ticks of work time kept for telemetry, the same window as the server's own tick times. */
    public static final int WINDOW = 100;

    /** How much of a pattern's output is in network storage. Read before and after each visit. */
    public interface OutputGauge {
        /** The amount of the visit's primary output in network storage, or -1 when unknown. */
        long stored(Object key);

        /** How much of the primary output one iteration makes, or 0 when unknown. */
        long perIteration(Object key);

        /** For callers with no storage to read: every visit counts as unconfirmed. */
        OutputGauge NONE = new OutputGauge() {
            @Override
            public long stored(final Object key) {
                return -1L;
            }

            @Override
            public long perIteration(final Object key) {
                return 0L;
            }
        };
    }

    // ---------------------------------------------------------------- learned, kept across ticks

    /** Learned cost of a step, in nanoseconds. Survives idle ticks; only visits change it. */
    private long nanosPerStep = COLD_NANOS_PER_STEP;

    /** The most iterations one visit was recently seen to land. Bounds how big a grant may grow. */
    private long confirmedSteps;

    /**
     * The same, counted in full -- not clamped to the visit's grant -- for visits whose loop owner
     * enforced {@link #visitDeadline()} (rstweaks 0.22.24+ batching: it asks for the deadline right
     * after the grant). A batch lands up to 1,024 iterations from one step call and pays for them
     * with credits over the following calls; clamped to a 25-step grant, that evidence kept grants
     * at the cold size while the credits drained 25 a tick (D5 trace 2026-12-03: 34 credit-only
     * visits, 1.7 s per batch). Uncapped growth is safe only where the visit's time is bounded by
     * its deadline, so it is used only while the visits are seen to be (Astra, 2026-12-03).
     */
    private long armedConfirmedSteps;

    /** The next visit's loop owner has said it will end the visit at its deadline. */
    private boolean nextVisitArmed;

    /** Visits counted last tick, denied ones included: the expected number for this tick. */
    private int expectedVisits;

    /** The visit index that has first claim when the budget cannot serve every visit. */
    private int rotation;

    // ---------------------------------------------------------------- this tick

    private boolean open;
    private boolean enabled;
    private long budgetNanos;
    private long openedAt;
    private long deadline;
    private int visits;
    private int served;
    private int denied;
    private long granted;
    private int maxGrant;
    private long landed;
    private long tickWorstCost = -1L;
    private long tickMostArmedConfirmed;
    /** The visit granted last asked for its deadline: a loop owner is enforcing it. */
    private boolean visitArmed;
    /** The cap the visit granted last would have had from the clamped evidence alone. */
    private long visitUnarmedCap;
    /**
     * This tick's visits: their time added up, the time of the visits whose output landed, the
     * iterations that landed, and the steps granted.
     */
    private long tickVisitNanos;
    private long tickLandedNanos;
    private long tickLandedSteps;
    private long tickGrantedSteps;
    private long tickMostConfirmed;

    // ---------------------------------------------------------------- the visit in progress

    private Object visitKey;
    /**
     * When the visit just granted should be over: its start plus its grant at the learned price.
     * {@link Long#MAX_VALUE} when no deadline applies (budget off, or no tick open). Read by
     * rstweaks' batched stepping, which can do a grant's first steps far cheaper than the rest and
     * otherwise runs the dear remainder past the tick (see {@link #visitDeadline()}).
     */
    private long visitDeadline = Long.MAX_VALUE;
    private long visitStart;
    private long visitStored;
    private int visitGrant;

    // ---------------------------------------------------------------- telemetry

    private final long[] workWindow = new long[WINDOW];
    private int windowPos;
    private int windowFilled;
    private Telemetry last = Telemetry.NONE;
    private long totalTicks;
    private long totalGranted;
    private long totalLanded;
    private long totalWorkNanos;

    /**
     * Starts a tick. Called immediately before {@code doWork}, with the deadline measured from
     * {@code now}.
     *
     * @param budgetNanos the configured budget; zero or less disables it
     */
    public void open(final long now, final long budgetNanos) {
        this.open = true;
        this.enabled = budgetNanos > 0L;
        this.budgetNanos = budgetNanos;
        this.openedAt = now;
        this.deadline = now + Math.max(0L, budgetNanos);
        this.visits = 0;
        this.served = 0;
        this.denied = 0;
        this.granted = 0L;
        this.maxGrant = 0;
        this.landed = 0L;
        this.tickWorstCost = -1L;
        this.tickVisitNanos = 0L;
        this.tickLandedNanos = 0L;
        this.tickLandedSteps = 0L;
        this.tickGrantedSteps = 0L;
        this.tickMostConfirmed = 0L;
        this.tickMostArmedConfirmed = 0L;
        this.visitArmed = false;
        this.nextVisitArmed = false;
        this.visitKey = null;
        if (!this.enabled) {
            // Switched off: forget everything, so turning it back on starts cold rather than from
            // numbers measured under different conditions.
            this.forget();
        }
    }

    /** Whether a tick is open, which is the only time Refined Storage is supposed to ask. */
    public boolean isOpen() {
        return this.open;
    }

    /**
     * The grant for one visit: how many steps RS may run for this task-pattern now.
     *
     * <p>Every call is one visit and is counted once, served or denied. Two tasks stepping the same
     * pattern are two visits; nothing here is keyed by the pattern except the storage reading.
     *
     * @param key  the pattern, which the gauge reads the output of
     * @param rate the structure's rated steps per tick, which is the ceiling for any one visit
     */
    public int grant(final Object key, final long now, final int rate, final OutputGauge gauge) {
        if (!this.open) {
            // Refined Storage only calls inside doWork. Anything else gets a bounded answer and
            // changes nothing, so it cannot spend or corrupt a tick that is not running.
            return outsideTick(rate, this.budgetNanos);
        }
        this.finishVisit(now, gauge);
        this.visitDeadline = Long.MAX_VALUE;
        // Armed only if the loop owner said so before this grant: the cap is chosen here, so a
        // signal that arrived after it could not make this grant safe (Astra, 2026-12-03).
        this.visitArmed = this.nextVisitArmed;
        this.nextVisitArmed = false;
        final int index = this.visits++;
        if (rate <= 0) {
            this.denied++;
            return 0;
        }
        if (!this.enabled) {
            this.beginVisit(key, now, rate, false, gauge);
            return rate;
        }
        final long left = this.deadline - now;
        if (left <= 0L) {
            this.denied++;
            return 0;
        }
        final long cost = Math.max(1L, this.nanosPerStep);
        final int future = Math.max(0, this.expectedVisits - 1 - index);
        long affordable = left / cost;
        if (affordable == 0L && this.served == 0) {
            // A tick always serves someone. Otherwise an estimate above the whole budget would
            // deny every visit, nothing would be measured, and it could never come back down.
            affordable = 1L;
        }
        long steps;
        if (affordable > future) {
            // Enough for every visit still expected: an equal share of the time left.
            steps = Math.max(1L, left / (future + 1L) / cost);
        } else {
            // Not enough for one step each. The visits from `rotation` on have first claim, even
            // though RS reaches the ones before it first; each senior still to come keeps a step.
            final int seniors = index < this.expectedVisits && index < this.rotation
                ? this.expectedVisits - this.rotation : 0;
            if (seniors >= affordable) {
                this.denied++;
                return 0;
            }
            steps = 1L;
        }
        steps = Math.min(steps, Math.min(rate, this.cap()));
        final int grant = (int) Math.max(1L, steps);
        this.visitUnarmedCap = Math.max(coldGrant(this.budgetNanos), GROWTH * this.confirmedSteps);
        this.visitDeadline = saturatingAdd(now, saturatingMultiply(grant, cost));
        this.beginVisit(key, now, grant, true, gauge);
        return grant;
    }

    /**
     * Ends the tick. Called in a {@code finally} right after {@code doWork}, so an exception out of
     * Refined Storage still closes it.
     */
    public void close(final long now, final OutputGauge gauge) {
        if (!this.open) {
            return;
        }
        this.finishVisit(now, gauge);
        this.open = false;
        this.visitDeadline = Long.MAX_VALUE;
        this.visitArmed = false;
        this.nextVisitArmed = false;
        final long work = Math.max(0L, now - this.openedAt);
        if (this.enabled) {
            this.learn();
        }
        this.expectedVisits = this.visits;
        this.record(work);
    }

    /**
     * When the visit granted last should end: its start plus its grant at the learned price per step.
     *
     * <p>Refined Storage cannot be interrupted inside a grant, and normally does not need to be: the
     * grant was sized so the visit fits. rstweaks' batched stepping breaks that assumption. It runs
     * a grant's first steps in batches at a fraction of a step's cost, so the price learned here is
     * the batched one, and once its per-tick batch allowance is spent the rest of the grant runs
     * step by step at the full cost -- 2026-12-03 trace: 58,262 ordinary steps after the batches,
     * 346 ms of a 364 ms tick. A loop owner that can end the visit early checks this instead.
     *
     * @return the deadline in {@link System#nanoTime()} terms, or {@link Long#MAX_VALUE} when none
     *         applies (budget off, outside a tick, or no visit granted)
     */
    public long visitDeadline() {
        return this.open && this.enabled ? this.visitDeadline : Long.MAX_VALUE;
    }

    /**
     * Called by a loop owner right before it asks for the next grant, promising to end that visit
     * at {@link #visitDeadline()}. Such a visit may be sized from the full landings of earlier
     * bounded visits (see {@link #armedConfirmedSteps}); a visit without the promise never is, so a
     * loop owner that stops enforcing gets the clamped cap on its very next grant.
     */
    public void armNextVisit() {
        if (this.open && this.enabled) {
            this.nextVisitArmed = true;
        }
    }

    /** Whether the visit granted last was promised to end at its deadline (telemetry, traces). */
    public boolean visitArmed() {
        return this.visitArmed;
    }

    private static long saturatingAdd(final long a, final long b) {
        final long r = a + b;
        return ((a ^ r) & (b ^ r)) < 0L ? Long.MAX_VALUE : r;
    }

    private static long saturatingMultiply(final long a, final long b) {
        final long hi = Math.multiplyHigh(a, b);
        final long lo = a * b;
        return (hi == 0L && lo >= 0L) ? lo : Long.MAX_VALUE;
    }

    /** A grant for a caller outside any tick: bounded, and without side effects. */
    public static int outsideTick(final int rate, final long budgetNanos) {
        if (rate <= 0) {
            return 0;
        }
        return budgetNanos <= 0L ? rate : (int) Math.min(rate, coldGrant(budgetNanos));
    }

    /** The first grant with no confirmed work behind it: what the budget affords at 200us a step. */
    public static long coldGrant(final long budgetNanos) {
        return Math.max(1L, budgetNanos / COLD_NANOS_PER_STEP);
    }

    /** The largest grant one visit can get this tick, before the rated ceiling and the clock. */
    private long cap() {
        return Math.max(coldGrant(this.budgetNanos), GROWTH * this.confirmedFor(this.visitArmed));
    }

    /** The confirmed size a grant may grow from: in full while visits are deadline-bounded. */
    private long confirmedFor(final boolean armed) {
        return armed ? Math.max(this.confirmedSteps, this.armedConfirmedSteps) : this.confirmedSteps;
    }

    /**
     * What one visit could be granted at the start of a tick if it were the only one: the old
     * "allowance" figure, kept for tools that print it. It is per visit, not per structure.
     */
    public int currentAllowance(final int rate, final long budgetNanos) {
        if (budgetNanos <= 0L || rate <= 0) {
            return Math.max(0, rate);
        }
        final long byTime = Math.max(1L, budgetNanos / Math.max(1L, this.nanosPerStep));
        final long cap = Math.max(coldGrant(budgetNanos), GROWTH * this.confirmedFor(false));
        return (int) Math.min(rate, Math.min(byTime, cap));
    }

    public Telemetry telemetry() {
        return this.last;
    }

    // ---------------------------------------------------------------- internals

    private void beginVisit(final Object key, final long now, final int grant, final boolean measure,
                            final OutputGauge gauge) {
        this.served++;
        this.granted += grant;
        this.maxGrant = Math.max(this.maxGrant, grant);
        if (!measure || key == null) {
            return;
        }
        this.visitKey = key;
        this.visitStart = now;
        this.visitGrant = grant;
        this.visitStored = gauge.stored(key);
    }

    /** Prices the visit that just ended, from the time it took and the outputs that landed. */
    private void finishVisit(final long now, final OutputGauge gauge) {
        final Object key = this.visitKey;
        if (key == null) {
            return;
        }
        this.visitKey = null;
        final long took = Math.max(0L, now - this.visitStart);
        long confirmed = 0L;
        if (this.visitStored >= 0L) {
            final long after = gauge.stored(key);
            final long per = gauge.perIteration(key);
            if (after > this.visitStored && per > 0L) {
                confirmed = (after - this.visitStored) / per;
            }
        }
        this.landed += confirmed;
        // Per landed iteration when outputs landed: idle steps then only make it look dearer,
        // which is the safe direction. Per granted step otherwise, which an idle loop makes look
        // cheap -- harmless, because the cap, not this, is what stops a grant from growing on the
        // strength of work nobody saw.
        final long cost = confirmed > 0L ? took / confirmed : took / Math.max(1, this.visitGrant);
        // Kept for telemetry only; the estimate is the tick's own average (see learn()).
        this.tickWorstCost = Math.max(this.tickWorstCost, cost);
        this.tickVisitNanos += took;
        if (confirmed > 0L) {
            this.tickLandedNanos += took;
        }
        this.tickLandedSteps += confirmed;
        this.tickGrantedSteps += Math.max(1, this.visitGrant);
        // A batch can land more than its one step; the cap is in steps -- unless the visit was bounded
        // by its deadline, where a batch's full landing is the evidence (see armedConfirmedSteps).
        // Bounded visits feed only their own evidence: what they earned must not outlive the bound. If
        // enforcement stops, the clamped evidence has only decayed meanwhile, so grants restart cold
        // -- 0.12.11's behaviour -- after at most one visit sized while the bound was still seen.
        if (this.visitArmed) {
            this.tickMostArmedConfirmed = Math.max(this.tickMostArmedConfirmed, confirmed);
        } else {
            // Clamped to the visit's grant as always, and to what the clamped evidence alone would
            // have granted: the first unbounded visit after a bounded spell may have been sized by
            // the bounded evidence, and must not hand that size on.
            this.tickMostConfirmed = Math.max(this.tickMostConfirmed,
                Math.min(confirmed, Math.min((long) this.visitGrant, this.visitUnarmedCap)));
        }
    }

    private void learn() {
        if (this.tickGrantedSteps > 0L) {
            // The visits whose output landed: their time over their iterations (all visits' time
            // over the grants if none landed). Each visit's time carries Refined Storage's own work
            // around it, so this is a little dearer than a bare step, which is the safe direction --
            // but unlike the worst single visit it cannot run away when many small grants share the
            // tick. A visit nothing landed from is left out either way: an idle loop would make work
            // look cheap, and a sub-pattern whose output stays in the task (0.12.9 counted its time
            // but not its work) would make it look dear -- half the budget unused on a 2-level chain.
            final long seen = Math.max(1L, this.tickLandedSteps > 0L
                ? this.tickLandedNanos / this.tickLandedSteps : this.tickVisitNanos / this.tickGrantedSteps);
            if (seen >= this.nanosPerStep) {
                this.nanosPerStep = seen;
            } else if (this.landed > 0L) {
                // Outputs landed, so the cheaper price was paid for real work: halve towards it.
                this.nanosPerStep = Math.max(seen, this.nanosPerStep / 2L);
            } else {
                // Nothing landed: the cheap price may be an idle loop or a credited batch. Ease
                // towards it, so work whose outputs never reach storage is not held back forever,
                // but a pattern that sat blocked for a few ticks does not erase what real work
                // costs.
                this.nanosPerStep = Math.max(seen, this.nanosPerStep - this.nanosPerStep / 8L);
            }
        }
        final long decay = this.confirmedSteps == 0L
            ? 0L : Math.max(1L, this.confirmedSteps >> TRUST_DECAY_SHIFT);
        this.confirmedSteps = Math.max(this.tickMostConfirmed, this.confirmedSteps - decay);
        final long armedDecay = this.armedConfirmedSteps == 0L
            ? 0L : Math.max(1L, this.armedConfirmedSteps >> TRUST_DECAY_SHIFT);
        this.armedConfirmedSteps =
            Math.max(this.tickMostArmedConfirmed, this.armedConfirmedSteps - armedDecay);
        if (this.denied > 0 && this.visits > 0) {
            this.rotation = (int) ((this.rotation + (long) this.served) % this.visits);
        } else {
            this.rotation = 0;
        }
    }

    private void forget() {
        this.nanosPerStep = COLD_NANOS_PER_STEP;
        this.confirmedSteps = 0L;
        this.armedConfirmedSteps = 0L;
        this.nextVisitArmed = false;
        this.rotation = 0;
    }

    private void record(final long work) {
        this.workWindow[this.windowPos] = work;
        this.windowPos = (this.windowPos + 1) % WINDOW;
        this.windowFilled = Math.min(WINDOW, this.windowFilled + 1);
        long max = 0L;
        long sum = 0L;
        for (int i = 0; i < this.windowFilled; i++) {
            max = Math.max(max, this.workWindow[i]);
            sum += this.workWindow[i];
        }
        this.totalTicks++;
        this.totalGranted += this.granted;
        this.totalLanded += this.landed;
        this.totalWorkNanos += work;
        this.last = new Telemetry(this.enabled, this.budgetNanos, this.visits, this.served,
            this.denied, this.granted, this.maxGrant, this.landed, work, max,
            sum / this.windowFilled,
            this.enabled ? this.nanosPerStep : 0L, this.enabled ? this.confirmedSteps : 0L,
            this.enabled ? this.cap() : 0L,
            this.totalTicks, this.totalGranted, this.totalLanded, this.totalWorkNanos);
    }

    /**
     * What the last tick did, and running totals. Grants are what was handed out, not what was
     * done: an idle pattern burns a grant doing nothing. {@code landed} counts outputs that reached
     * network storage, which is closer to real throughput but misses outputs a task kept or another
     * task intercepted. Measure throughput from item counts.
     *
     * @param workNanos       how long {@code doWork} took on the last tick
     * @param windowMaxNanos  the longest {@code doWork} of the last {@link #WINDOW} ticks
     * @param windowMeanNanos the mean over the same window
     * @param nanosPerStep    the learned cost of a step (0 while disabled)
     * @param confirmedSteps  the largest recently confirmed visit (0 while disabled)
     * @param cap             the largest grant a visit can get now, before the rated ceiling
     */
    public record Telemetry(boolean enabled, long budgetNanos, int visits, int served, int denied,
                            long granted, int maxGrant, long landed, long workNanos,
                            long windowMaxNanos, long windowMeanNanos, long nanosPerStep,
                            long confirmedSteps, long cap, long totalTicks, long totalGranted,
                            long totalLanded, long totalWorkNanos) {
        public static final Telemetry NONE =
            new Telemetry(false, 0L, 0, 0, 0, 0L, 0, 0L, 0L, 0L, 0L, 0L, 0L, 0L, 0L, 0L, 0L, 0L);
    }
}
