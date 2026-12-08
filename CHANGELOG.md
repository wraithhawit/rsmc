# Changelog

The version prints at startup (`[rsmc] vX.Y.Z loaded`), so a test result can always be tied to an
exact build.

`VERSIONS.txt` is the short form of this file — one or two lines per version. Both are maintained;
this one carries the reasoning, that one is the index.
## 0.12.15

**Packaging: `ATTRIBUTION.md` and `LICENSE` ship in the jar.**

Found by Astra's pre-upload check of the 0.12.14 jar. `ATTRIBUTION.md` holds the MIT notices for the
assets derived from Refined Storage and Cable Tiers, and says it ships in the jar, which is what
those licences require. Nothing in the build put it there, and no jar before this one had it. The
`jar` task now adds it and `LICENSE` at the jar root.

The fresh-profile test (MC 1.21.1, NeoForge 21.1.234, RS 2.0.9, nothing else but the test bot) showed
the jar's only two log ERRORs: `Invalid path in pack: rsmbac:textures/{block,item}/TEXTURES.md`.
Resource paths must be lower case, so Minecraft rejects the notes that sit beside the art. They stay
in the source tree and no longer go into the jar. No code, asset or data change from 0.12.14.

## 0.12.14

**The Wireless Autocrafting Card's texture is drawn art, by lavasurf.**

`textures/item/wireless_card.png` replaced in place (16×16 RGBA, same as the placeholder), so the
item model is unchanged. Nothing else changed: no code, recipe or data difference from 0.12.13.
`textures/item/TEXTURES.md` and `ATTRIBUTION.md` now credit it.

## 0.12.13

**Crash-safe job saving: jobs live in a `TaskJournal`, not the Controller's chunk.**

Found 2026-12-04 by the pre-publish abuse tests (atm10-gt, 16^3, glowstone 4 dust -> 1):
- kill -9 one tick after `save-all flush` lost exactly that tick's 10,974 crafts;
- the same kill with crafting stopped before the save was exact;
- a kill 40 s after a save lost 6.0M glowstone (24M dust) of the 8.0M crafted since.

Why:
- RS keeps its disks' contents in `refinedstorage_storages`, overworld `SavedData`, written only by full saves.
- Minecraft 1.21 also saves loaded chunks while running (`processUnloads` -> `saveChunkIfNeeded`, 10 s cooldown per chunk),
  and an autosave skips a chunk that path wrote under 10 s earlier.
- A job saved in the chunk therefore reached the disk at a different moment from its storage, in either direction (lost
  outputs, or replayed ones). Stock RS autocrafters share the mechanism; this structure's speed made it large.

Now (design reviewed by Astra, 20261204-043914):
- `block/TaskJournal` (`rsmbac_tasks`) is written only when the overworld's data is saved: the same call as RS's storage,
  no tick in between. Every live Controller's jobs are encoded at that instant.
- Unload, rebuild and break freeze a Controller's jobs in memory for the next save. Breaking the block removes the entry.
- Each entry is keyed by dimension + position and carries the Controller's `journal_id` (in its NBT, fixed for the life
  of the block). A Controller adopts only an entry with its own id, so one placed where another stood inherits nothing.
  An empty entry is authoritative over stale chunk jobs.
- Jobs are restored in the first server-side `clearRemoved`, before the network join, as before (0.11.6 first-tick join).
- A rebuild's hand-over is authoritative even when empty.
- The chunk keeps only the id and the saved capacity. It is dirtied when the capacity changes, no longer every tick.
- Migration: a world from before 0.12.13 restores from the chunk's old `tasks` and keeps writing that original copy back
  until a journal entry for that Controller has been *read from disk* (so after a restart that followed a journal save).
  The copy is carried through a rebuild (`adoptHandoff`) and through an unload/reload in the same session.

Code review (Astra, 20261204-064441), all fixed before release:
- A migrating Controller could drop its only on-disk job copy at a rebuild or a same-session reload, before the journal
  had ever been written. Now the legacy copy is kept as above.
- No disk acknowledgement: the journal's serializer runs before the file is queued, so "saved" was claimed too early.
  Removed; only an entry loaded from the file counts.
- A block entity replaced in place (newcomer's `clearRemoved` before the old one's `setRemoved`) left the old one's jobs
  unowned. `restore` now takes the previous live owner's current jobs over.
- `/clone` and `/data merge` apply NBT after placement; that could change a registered Controller's `journal_id` and orphan
  its entry. NBT loaded after registration no longer touches the id or the jobs.

Residual: a kill *during* a save, between the two files being replaced, can still mix generations.

Gametests (60):
- `aRunningTaskIsJournalledAndReadBack` replaces the NBT round trip;
- new `aWorldFromBeforeTheJournalKeepsItsJobs` (also through a same-session reload), `anEmptyJournalEntryBeatsStaleChunkJobs`,
  `aControllerPlacedWhereOneStoodDoesNotInheritItsJobs`, `aMigratingControllerKeepsItsChunkCopyThroughAResize`,
  `aControllerReplacedInPlaceHandsOverItsJobs`, `nbtAppliedAfterPlacementKeepsTheJournalId`.
- The in-place test runs the newcomer's `setLevel` + `clearRemoved` by hand rather than a real swap: RS itself throws
  ("The removed container should be present in the removed entries") when the old block entity leaves after the
  newcomer has arrived. Vanilla `setBlock`, `/clone` and structure placement remove the old one first.

**Wireless Autocrafting Card: Cable Tiers sided-input fragments are refused too.**

Found 2026-12-05 by the card's pre-release tests (atm10-gt, `testkit/tools/cardtests/ct_sided.py`, Astra
20261205-161813): with a sided-input pattern whose inputs go to the face touching the carded Cable Tiers autocrafter
(or have no side, which falls back to that face), Cable Tiers calls the sink once per entry with a one-element set.
The card only refused a step equal to a whole sided pattern, so each fragment passed; in round robin one step's clay
went to block 1 and its sand to block 2. (Pattern slot N refused already, fill in order was unaffected, one item per
block logged its refusal every tick.) `cableTiersWouldSplit` now also refuses a one-element step that equals one sided
entry; Cable Tiers ranks REJECTED first, so the whole step waits and is logged. Side effect, on the safe side: an
ordinary one-input pattern in the same autocrafter whose input equals a sided entry exactly is refused as well.
Design checked by Astra (20261205-162505).

Gametests (68): `WirelessCardReleaseGameTests` adds 8 card checks (same-tick steps against full links, fill-in-order
re-check, owed items dropped once after a minute, pattern slot with items that carry data, a card linked in another
dimension, lock-until-empty, GUI slot rules, linking as a player).

## 0.12.12

**Credit drain fixed: a deadline-bounded visit's batch counts in full towards later grants.** D5 trace
(2026-12-03, budget 5 ms, rstweaks batching + fix D):
- A 1,024-iteration batch landed in a visit granted 25 steps, and `finishVisit` confirmed only
  `min(landed, grant)` = 25.
- The 1,023 credits then drained over credit-only visits that landed nothing, so `confirmedSteps` decayed and
  grants sat at the cold 25-50.
- Result: one batch every ~34 ticks; batching gave 1.33x at 5 ms against 2x at 45 ms; the blocked 2M emerald
  craft took 359 s vs 363 s.

A loop owner that will end the visit at its deadline now says so **before** asking for the grant:
`BudgetedStepBehavior.armNextVisit()` (rstweaks 0.22.26+ calls it by name, under the same gates as its
deadline: batching, `batchedVisitDeadline`, resolved step results).
- Armed visits are sized from `max(confirmedSteps, armedConfirmedSteps)`. `armedConfirmedSteps` is fed only by
  armed visits' full landings and decays 1/32 a tick.
- Unarmed visits are sized and fed exactly as before (`min(landed, grant)`, plus a clamp to the unarmed cap,
  which is redundant now that arming is decided before the grant).
- So a loop owner that stops enforcing gets the clamped cap on its very next grant. Astra's option 1, with the
  signal moved before `getSteps()` per the review of the first draft, which armed after the grant and left one
  oversized unarmed visit after a switch-off.

`HeadlessBudgetCheck` (71):
- the Sim can arm visits;
- the old clamp reproduces the D5 trace's 34-visit credit-only streak;
- armed gives 3.17M vs 6.1k iterations over 200 ticks at 5 ms, streak 0, worst tick 5.1 ms;
- the first unarmed visit after an armed spell is cold;
- a promise after the grant arms nothing.

Pre-publish checks (2026-12-04):
- `aRestoredTaskIsReportedToTheNetworkOnce` was red since 0.12.6 because of its fixture, not the code: the planted task
  (4 cakes from 3 wheat) cannot step, so RS 2.0.9 throws in `calculateIterationInputs` and removes it before the test
  looks. It now restores `jobWaitingForGlass()` and also checks the Controller holds exactly that one task. Passes.
- New gametest `aLinkThatFillsBeforeExecuteIsOwedTheRest`: a linked chest fills between SIMULATE and EXECUTE; the 3 it
  cannot take are owed (not voided, not doubled), arrive once there is room even with the card gone, and a second
  retry changes nothing. `WirelessDeliveries.pendingCount(BlockPos)` added for it. 54/54 gametests pass.
- Mod description said "anywhere from 1x1x1"; the smallest structure is 3x3x4.

## 0.12.11

**The budget now says when each visit should end** (`BudgetedStepBehavior.visitDeadlineNanos()`, backed by
`CraftingBudget.visitDeadline()`): the visit's start plus its grant at the learned price per step, or
`Long.MAX_VALUE` when no deadline applies (budget off, outside a tick, visit denied). Refined Storage never
calls it. It is for rstweaks' batched stepping, which prices a grant at the batched cost: a 2026-12-03 trace of
the C45 burst replay showed the worst visit granted 124,649 steps at 361 ns, doing 65,536 iterations in 64
batches in 17 ms, then running 58,262 ordinary steps at ~6 us after rstweaks' per-tick batch allowance ran
out -- 346 ms of a 364 ms tick, 318 ms past the deadline. rstweaks now ends such a visit once this deadline
has passed. Grants and learning are unchanged; new headless check
`theVisitDeadlineIsTheGrantAtTheLearnedPrice`.

## 0.12.10

**Hidden sub-patterns no longer halve the budget.** 0.12.9 priced a step as all visit time over the
iterations that landed in storage. A sub-pattern whose output stays inside the task (planks on the way to
buttons) does real work that never lands, so its time was charged to the root's output: on a 2-level
chain (oak log -> planks -> 2M buttons, 2026-12-03) a step looked 2.2x dearer than it was and the
structure used about half its budget, 130k crafts/s at 5ms against 0.12.8's 220k. The price now comes
from the visits whose output landed, their time over their iterations; a visit nothing landed from is
left out either way (idle loops cannot make work look cheap, hidden sub-patterns cannot make it look
dear). Nothing landed at all: all time over steps granted, as before. Chain result: 203-242k crafts/s at
5ms, 1.9M at 45ms, exact, no long ticks. The many-job spiral fixed in 0.12.9 stays fixed. Not covered:
output another task grabs as it lands still looks like no output (counting the task's own iteration
counters would cover it). Tests: new headless check (hidden sub-pattern must use 85% of the budget;
0.12.9 used 70%), 57 checks pass.

## 0.12.9

**The budget prices the whole tick, not its worst visit.** 0.12.8 learned a step's cost from the tick's
dearest visit. Every visit's time also carries Refined Storage's own work around it, so with many small
grants one visit's bookkeeping made every step look dear, grants shrank, and the same bookkeeping looked
dearer still. Found in the 2026-12-02 night load test at 5ms (the default): with 12 or more burst jobs
queued it fell to 63 steps a tick in 2ms of the budget, at an estimated 197us a step (really ~11us), and
3 of every 4 bursts never finished. The estimate is now all visit time in the tick over the iterations
whose outputs landed (time over steps granted when nothing landed). An idle visit adds its time but not
its burnt steps, so idle loops still cannot make work look cheap, and the 2x growth cap and the
rise-at-once / fall-slowly rules are unchanged. With equal shares this is what the next tick's total
costs; it settles at (budget - visits x overhead) / step cost. Result at 5ms under the same load:
glowstone bursts in 164-257s against 0.12.6's 162-390s and 0.12.8's 346s-never, exact outputs. Tests: new
headless check (21 jobs, one slow visit, 5ms: 0.12.8 grants 25 of ~304 steps that fit), 53 checks pass.
Reviewed by Astra (keep it; watch work whose outputs are not visible in storage).

## 0.12.8

**No freeze when a big job starts.** Every 2 minutes a 3 x 2M burst on a 16^3 structure froze the server
for ~11 seconds (LuV/ZPM load test, 2026-12-01): the old budget let the allowance climb back to the full
rate on idle ticks, it was per pattern rather than per structure, and it only cut back after a tick had
already overrun. Now the Controller opens a deadline immediately before doWork and every grant Refined
Storage asks for is sized from the time left, shared over the visits still expected this tick, at a
learned cost per step; a cold grant is budget / 200us; grants grow at most twofold a tick from output
actually seen landing in storage; when the budget cannot serve every visit the first claim rotates. A
budget of 0 is exactly the old full-rate behaviour. RS is handed a BudgetedStepBehavior;
StructureStepBehavior stays the rating. /rsmbac info prints what was granted and what it took instead of
the misleading per-pattern allowance. Result at 45ms: no tick over 100ms within 10s of a burst (0.12.6:
3.4-5.7s every burst), restart under a backlog exact. Design from Astra's review of the hand-off.

## 0.12.6

**GT circuits through the card.** gttweaks sets a pattern's GregTech circuit on the block an autocrafter
faces; a carded autocrafter faces air, so a carded EBF got its dust but never its circuit and could not
run (found in game 2026-12-01: silicon dust in the bus, circuit slot empty). New
`WirelessCardApi.addDeliveryListener(BiConsumer<ServerLevel, BlockPos>)`: each delivery tells listeners
which linked blocks the push actually gave items (inside RS's push, after inserting; not for a simulate;
not for round-robin links that got nothing, so machines running another pattern keep their circuit).
gttweaks 0.30.4 listens and sets the circuit there. Also `WirelessCardApi.hasCard(BlockEntity)`, which
rsapg 0.2.1 uses to keep fluid-input patterns out of carded autocrafters (the card sends items only).
Tests: gametests for the listener (batch round robin reports A then B, a simulate reports nothing) and
hasCard.

## 0.12.5

**Link 1 is the machine.** The autocrafter is now named after the card's first link, and rsapg places
that machine's patterns in it (both through rstweaks 0.22.22, which reports link 1 as the autocrafter's
connected machine via the new `WirelessCardApi.machine(BlockEntity)`; rsmbac itself still has no
mixins). A block with no item inventory on any side, such as a GT or MI multiblock controller, can be
linked first and is then **name-only**: it names the machine and is never sent anything, so an EBF is
"controller, then its input buses, Fill in link order". The role is fixed when linking, so a fusion core
that later breaks still makes the craft wait rather than being skipped. A block without an inventory
anywhere but link 1 is refused when linking, and so is a block clicked on a side without an inventory
when another side has one. The list, tooltip and highlight mark the machine (name-only: magenta, no
face box, labelled "machine"). The API never reports another autocrafter, so RS's chaining is untouched.
Tests: 55 headless; gametests for a name-only link 1 (gets nothing, the chest after it gets the step,
the API reports it, the flag survives a save) and for no card = no machine.

## 0.12.4

**"Input N to block N" is now "Pattern slot N to block N".** It follows the encoded pattern: the Nth
filled slot goes, whole, to linked block N. So the dirt seed goes base, dirt, inferium, dirt,
inferium... to pedestals 1..9, and the chaotic injector's 4 diamonds, in 4 slots, go to 4 injectors.
RS hands a sink merged inputs and does not say which pattern a step is from, so the card finds the
pattern itself: every processing pattern in the carded autocrafter and the autocrafters chained into
it is tried, and the one whose filled slots the step exactly uses (encoded item first, then its allowed
alternatives, a slot may take a mix) gives the order. No match, or two patterns with the same inputs in
different orders: refused and logged, nothing sent. Same mode id, so existing cards switch over.
Headless: dirt seed, chaotic injector, alternatives, mixed slots, mismatches (52 checks). Gametests:
a real encoded pattern in a real autocrafter delivers diamond/iron/diamond/gold to four chests in slot
order; a step without its pattern is refused.

`StructureGameTests.aRestoredTaskIsReportedToTheNetworkOnce` is flaky (failed 3 of 4 runs today, also
with the new tests disabled): RS sometimes steps the test's synthetic cake task inside the 80-tick
window, `InternalTaskPattern` throws on it and the task is removed. Not caused by the card; the other
47 pass.

**The card says why a split mode refused a step.** Testing fusion in area D with the Chaotic Crafting
Injector recipe failed in both one-item-per-block and input-N-to-block-N with only RS's generic
"Machine doesn't accept resource": the recipe is 10 items for 9 links, and input-per-block got the 4
diamonds as ONE input of 4 for a one-item injector. Neither reached the log, because mode refusals
were silent on purpose (a full injector between crafts is normal). Now a refusal logs once when it
can never succeed as set up: more items (one per block) or distinct inputs (input per block) than
links, or every linked block empty and the step still does not fit. The line lists the step's inputs
as RS merges them. A refusal while a linked block still holds something stays silent.

## 0.12.3

**New split mode: One batch per block (round robin).** Each step goes whole into one linked block,
the next step into the next block, cycling round. A block that cannot take the whole step is skipped
for that step; the step waits only when no linked block can. Speed-upgraded multi-step ticks cycle
the same way. The position is kept in memory per autocrafter (restarts at link 1 after a reload).
Asked for by the user on 2026-11-29: what they had in mind for "one per block"; One item per block stays,
since fusion/infusion need one step spread across blocks. Tests: 9 more headless checks, 1 gametest.

## 0.12.2

**Fix: with Cable Tiers installed, the card refused every pattern** ("Machine doesn't accept
resource"; log: "holds Cable Tiers sided-input patterns"). Cable Tiers' pattern grid stamps an
EMPTY `cabletiers:sided_input_pattern_state` on every processing pattern, and 0.12.0 refused on the
component's mere presence. Cable Tiers only takes its split-into-single-inputs path when a pattern's
assigned sided resources add up to exactly the step's inputs, so the card now checks exactly that
(read reflectively, no compile dependency). Found on the test server 2026-11-29.

## 0.12.1

**Holding a Wireless Autocrafting Card shows what it links.** Every linked block gets an outline
(link 1 gold, the rest cyan), a small box on the face items go into, and its link number floating
above it; all drawn through walls, only in the card's dimension. Client-side, from the card's synced
data component, so no packets. Asked for while testing on the server 2026-11-29.

## 0.12.0

**New item: Wireless Autocrafting Card.** An autocrafter upgrade (one per autocrafter, RS's own and
Cable Tiers' tiered ones) that sends each processing step's item inputs to up to 16 linked blocks
instead of the block the autocrafter faces. Made for Draconic Evolution fusion crafting (core +
injectors) and Mystical Agriculture infusion (altar + pedestals). Like Modular Routers' distributor.

- Sneak + use a block: link it (the clicked face is where items go in), or unlink it. Sneak + use
  air: cycle the split mode. Use air: list the links. One dimension per card; range 16 blocks
  (`wirelessCardRange` in the common config).
- Split modes: **Fill in link order**, **One item per block** (item k to link k; the fusion and
  infusion mode: link the core/altar first, catalyst first in the pattern), **Input N to block N**.
  RS merges equal items from different pattern slots into one input before any sink sees them.
- **No mixin.** RS's public sink-factory API: the card's sink joins RS's composite sink for every
  autocrafter and stays inert unless that autocrafter holds a card.

How it avoids losing or duplicating items (from Astra's design review, consult 2026-11-29):

- Everything that can refuse is checked during RS's SIMULATE call: the autocrafter faces an
  inventory (both sinks would get the items), a non-item input (would vanish into the faced block),
  any link missing/out of range/unloaded/without an inventory, another autocrafter facing the same
  block (Cable Tiers asks for sinks on all six sides of the faced block, so the calls cannot be told
  apart), two cards in one autocrafter.
- EXECUTE never refuses (RS cannot refund a refused execute). It inserts exactly the plan the
  simulate made. Anything a block takes less of than simulated goes to a world-saved retry queue
  (`WirelessDeliveries`), pinned to that block and side, retried every second; after a minute with
  no inventory there it is dropped at the block, never voided.
- "Lock until connected machine is empty" counts every linked block plus owed deliveries.

After Astra's code review (same day):

- Cable Tiers splits a step into one call per input once ANY pattern in the autocrafter carries its
  sided-input component (even for a plain pattern with matching totals), which would restart "item k"
  / "input N" at link 1 for each input. The card now refuses while the autocrafter holds such a
  pattern (detected by component id `cabletiers:sided_input_pattern_state`, no compile dependency).
- EXECUTE delivers the plan its SIMULATE accepted even if the card or links changed in between.
- The plan records the exact slot per allocation; two links exposing the same handler share one
  slot ledger.
- Only autocrafters count as "another autocrafter facing the same block" (an importer did too).
- The card takes part for every resource type, so a fluid-only step is refused while a card is in.
- Recovery drops spawn their own item entity and keep owing whatever a cancelled spawn left.
- One link per block position, enforced in the data itself; sneak-use in another dimension can no
  longer unlink a same-coordinates block. Craft the card alone to clear it. Tooltip no longer shows
  the range (the config is per side).

Not supported with a card: Cable Tiers sided-input patterns, fluids/chemicals. Placeholder texture.
Known: the lock-until-empty check reads every slot of every link each tick (fine for 16 machines,
heavy for 16 chests); the one-minute give-up clock restarts on reload.

Tests: `wirelessCheck` (32 headless checks of the three modes, including a 64-limit injector) and 14
gametests through RS's real autocrafter and composite sink (no Cable Tiers in the test runtime, so
the sided-input refusal is untested).

## 0.11.7

**`maxCraftingMillisPerTick` defaults to 5, down from 45.**

The budget counts the structure's own crafting time, not whatever the tick has left over. The 45ms
default assumed the rest of the world needed about 5ms a tick. A loaded modpack server needs far
more, so a big structure running flat out added 45ms on top and pushed those ticks well past 50ms.

Measured 2026-10-09 on a dedicated server built from ATM10(1)'s 8.1 jars and configs, one job at a
time, a 16x16x16 of 2,743 64x CPUs and one Pattern Storage:

| budget | oak log -> planks | 9 iron -> block | tick time while crafting |
|---|---|---|---|
| 45ms | ~119,000 crafts/tick | ~69,000 | 44-46ms |
| 5ms | ~15,000 crafts/tick | ~8,100 | 6-8ms |

For scale, on the same server and jobs, a maxed AE2 setup (7x7x7 Quantum Computer + 7x7x7 ExtendedAE
Assembler Matrix) did 935 crafts/tick and a Cable Tiers Mega Autocrafter with four speed upgrades
did 320. 5ms is still about 16x the first and 47x the second.

**Existing worlds keep their value.** NeoForge writes the config file on first launch, so anyone
who already has `config/rsmbac-common.toml` keeps whatever is in it (45 for every install before
this one). Edit the file to move to 5.


## 0.11.6

**A restored job is listening from the first tick after load, like RS's and Cable Tiers' own
crafters.**

### What happened

Wraith, 2026-09-16, ATM10(3) on 0.11.5. A 1000x lava lamp job — root pattern in the multiblock, glass
from an Unobtainium Furnace behind a Cable Tiers Elite Autocrafter, lava buckets from a Mekanism
tank behind another — was saved and quit at 23:50:31 and reloaded at 23:52:40. 0.11.5 did what it
was for: the monitor opened, with the job in it once. The job then made **all 1000 lamps and never
finished**, sitting at 100% with 64 sand still "Processing".

The plan asked for 63 furnace batches of 64 glass, 4,032 in all. 4,000 went into lamps and the job
held 30, so it had received 4,030. RS only counts an external batch done when its whole output has
come back, so the last one sat at 62 of 64 forever. The 2 missing glass were loose in storage.

### Why

A job only catches an output that is inserted while it is listening — `TaskImpl.beforeInsert`, via
the storage listener `setNetwork` attaches. The rest is timing, all of it in RS's source:

- RS never joins a container straight away. `initializeNetworkNodeContainer` queues the join with
  `ServerListener.queue`, and the queue drains at `ServerTickEvent.Pre` — the start of the next tick,
  before any block entity ticks.
- RS's and Cable Tiers' crafters queue their join in `clearRemoved`, as they load, so they are on the
  network before the first block entity tick. (Cable Tiers' `TieredAutocrafterBlockEntity` extends
  RS's `AbstractBaseNetworkNodeContainerBlockEntity`; its node is fixed by tier, Mega at 54.)
- The Controller queued nothing on load. Its node's size is fixed at construction and not known
  until a scan, so it scanned on its first tick and joined the tick after.

That left **exactly one tick** in which a neighbouring crafter imports into storage and the job is
not listening — which is precisely the tick a Cable Tiers crafter makes its first imports.

### The fix: the size it was saved at

Suggested by Wraith. The Controller now writes the size its node was built at (`capacity`) beside
its jobs, and `clearRemoved` builds the node at that size, installs the restored jobs and queues the
join — alongside every other crafter loaded that tick. The first scan still decides: if it agrees
(the structure was not changed while unloaded, which is nearly always) `ensureCapacity` finds
nothing to do; if it disagrees, that is an ordinary resize and carries the jobs across.

It is a starting guess, not a belief about the world. It is also not the endless recreate loop
`clearRemoved` used to warn about: that came from joining at size *zero*, which always disagreed with
the scan. The guess is one-shot, so a block entity built by `requestRecreate` has none and takes the
ordinary path — a stale guess causes at most one resize, then there is nothing left to guess from.
Worlds saved before 0.11.6, and structures that never formed, load exactly as they did before.

Two other options were considered and set aside: scanning the structure in `clearRemoved` (neighbouring
chunks are not guaranteed loaded yet, and a structure can span them), and a Mega-style fixed-size node
at the largest possible capacity (removes the resize path entirely, but RS walks the whole pattern
array on every join and power change, up to 148,176 slots, and that was not measured). Not closed by
this: the brief gap when a structure is resized *mid-job*, where the old block entity leaves the
network before the new one joins.

### Tests, and a comment that was wrong

- **`aRestoredJobCatchesOutputOnTheFirstTickAfterLoad`** reloads a Controller holding a job that is
  waiting for 4 glass, and one tick later inserts 2 glass into the network. Written and run *before*
  the fix: on 0.11.5 it failed with *"the restored job caught 0. Its node had not joined a network
  yet"*. One tick is deterministic, not lucky: a Controller that queued its join as it loaded has been
  drained at that tick's `Pre`; one that waits for its first scan cannot have been, whatever order
  the block entity and test phases run in within the tick. With the fix it passes; with
  `joinAtSavedCapacity()` switched off it fails again with the same message.
- **`aStructureLoadedAtItsSavedSizeStillPushesItsPatterns`** guards the one new risk. On a cache hit
  `ensureCapacity` returns early and skips the Controller's own `markAllDirty`, so a reload could
  have produced a crafter that looks fine and holds no patterns. It reloads both the storage and the
  Controller, and checks the Controller was *not* rebuilt, since a rebuild re-queues everything and
  would make the test pass on a miss.

  The first comment written for it claimed patterns survive because Pattern Storage's
  `loadAdditional` calls `markAllDirty`. **Switching that call off left the test passing**, which is
  how the second route turned up: RS's `ContainerUtil.read` restores each slot through
  `PatternInventory.setItem`, and that fires the inventory listener, which marks the slot dirty.
  Either route alone is enough; with both off the test fails with *"holds no patterns"*. It was the
  only test that failed, so nothing else in the suite covers a runtime pattern insert being pushed
  through the listener — noted, not addressed here.
- `aRestoredTaskIsReportedToTheNetworkOnce` now strips `capacity` from its saved tag, so it keeps
  testing what happens to a Controller that loads *without* a size — the RS-joins-us-first path,
  which every pre-0.11.6 world still takes.

31 gametests, 46 shape cases, 25 refresh scenarios, 145 asset checks, 56 recipe scenarios, 12
join-grace scenarios, 14 budget checks, 6 task-persistence checks.

**Not yet confirmed in game.**

## 0.11.5

**A restored job no longer disconnects you when you open the autocrafting monitor.**

Found by Wraith on 2026-09-16 within an hour of 0.11.4 going in. A 1000x lava lamp job — root
pattern in the multiblock, glass from an Unobtainium Furnace and lava buckets from a Mekanism tank
behind two Cable Tiers Elite Autocrafters — was saved and quit at 16:42:52 and reloaded at 16:45:52.
It came back **correctly**: 57.2% done, 428 lamps crafted, 768 sand in the furnace, the whole tree
intact. That is 0.11.4 doing its job. Then opening the autocrafting monitor at 16:46:55 threw the
player out of the world:

```
Failed to open a screen with advanced data: IllegalStateException: Duplicate key 1335b406-...
```

### Why

`AbstractAutocraftingMonitorContainerMenu` collects task statuses into a map keyed by task id, and
`AutocraftingNetworkComponentImpl.getStatuses` builds that list by flat-mapping
`getTaskStatuses()` across **every provider**. Two providers holding the same task is two identical
statuses, and the menu throws while opening.

The second provider came from Refined Storage itself. `NetworkBuilderImpl.mergeNetworksOfNodes`
adds **every container `findConnections` discovers**, and `ConnectionProviderImpl` discovers them
through the capability — so when a cable next to the Controller initialises on chunk load, RS
reaches in, calls `containerProvider()`, and puts our container on the network without our code
running at all. That container wraps whatever node exists at that moment: the empty starting one,
onto which 0.11.4's `loadAdditional` had just put the restored task. The first refresh then built
the correctly sized node, carried the task onto it, and initialised a second container. Same task,
two nodes, both on the network.

### Two defects, not one

Chasing it turned up a second, older one underneath.

**The duplicate status** was new in 0.11.4. Restored and adopted tasks now go to `pendingTasks`
instead of onto the node, and `installPendingTasks` moves them onto the node only at the moment that
node joins — from `joinNetworkIfNeeded` and from `rebuildNode`, the two places a container is
initialised, and nowhere else. The rule is *a task is only ever on the node the network is actually
being handed*. `saveAdditional`, `markTaskProgress` and `requestRecreate` all read `runningTasks()`,
which is node and pending together, so a save landing between load and join cannot write the jobs
out of existence.

**The orphaned container** predates task persistence. `ensureCapacity` trusted its own
`joinedNetwork` flag, which nothing sets when RS joins us through the capability. So it built a
second container and abandoned the first on the network for good. That was harmless for statuses
while the abandoned node held nothing, but nothing ever removed it either, and tearing the block down
later trips RS's own validation: *"The removed container should be present in the removed entries,
but isn't"*. `ensureCapacity` now brings the flag up to date from `node.getNetwork()` first, which
routes an RS-joined structure through the existing `requestRecreate` path and removes the old
container cleanly. `setRemoved` asks the node directly instead of the flag, covering a chunk that
unloads before the first refresh ever runs.

### Getting the test right took three attempts, and two were wrong

Recorded because the wrong turns are the useful part.

1. `aRestoredTaskIsReportedToTheNetworkOnce` saves a Controller with a task, drops the block entity,
   loads a fresh one, and calls `containerProvider().initialize(...)` before the first refresh —
   standing in for RS's merge. Against 0.11.4 it failed with **"the network reports 2 statuses for 1
   restored job"**, which is the crash exactly.
2. With only the pending-tasks fix in, it passed — but the log showed a failed chunk save at
   shutdown, citing RS's removed-container error. **I blamed the test's `removeBlockEntity` call**,
   reasoning that dropping a block entity under a standing block was the trap `requestRecreate`
   documents, and rewrote the test to break and re-place the block instead. That was wrong twice
   over: `requestRecreate` does exactly that `removeBlockEntity` call itself, and the rewrite sent
   the test through an unform/reform cycle — a different load path from the report — where the
   orphan crashed the server before the assertion was ever reached.
3. Reading the actual stack (`ensureCapacity` → `requestRecreate` → `removeBlockEntity` →
   `setRemoved` → `NetworkBuilderImpl.remove`) showed the error was the orphan, not the test. The
   test went back to its original form, and the orphan got its own fix.

A first attempt to reinstate the bug also went wrong: the source is CRLF, two of four multi-line
reverts silently failed to match, and the run reported "0 statuses" — a lost task rather than a
duplicated one. It was not counted.

### The bug, reinstated

With all four changes reverted, faithfully to 0.11.4: **"the network reports 2 statuses for 1
restored job"**, plus the orphan's removed-container error at shutdown. With them in: all 29
gametests pass and neither appears.

29 gametests, 46 shape cases, 25 refresh scenarios, 145 asset checks, 56 recipe scenarios, 12
join-grace scenarios, 14 budget checks, 6 task-persistence checks.

**Not yet confirmed in game.** The world Wraith was testing in should load cleanly on this build — the
duplicate was only ever in memory, and `saveAdditional` wrote the Controller's own node, which held
the task once — but that is expected, not observed.

## 0.11.4

**Crafting jobs survive a reload. They did not before, and nothing said so.**

Reported by Wraith on 2026-09-15, in a test that was looking for something else. A 1000-cake job
whose root pattern lived in the multiblock was **lost across a clean save-and-quit**: no task in
the autocrafting monitor on rejoin, the two buckets that had been sitting in the task's internal
storage gone, one milk bucket left. The same job rooted in a Cable Tiers autocrafter, with the
multiblock only supplying patterns, came back fine — which is what pointed at this mod rather than
at Refined Storage or at rstweaks.

### Why it happened

Refined Storage persists running tasks in **exactly one place**: `AutocrafterBlockEntity.`
`saveAdditional` walks `PatternProviderNetworkNode.getTasks()` and encodes each one by hand. Nothing
on the node, on the network, or in the task itself saves anything — a task is a plain object owned
by whatever block entity holds the node, and RS's autocrafter is the only owner RS ships. Cable
Tiers carries its own copy of the same code, which is why its crafter survived.

`ControllerBlockEntity` owns such a node and, until now, **had no `saveAdditional` at all**. That
was a deliberate design point — the structure is recomputed from the world every refresh and
patterns live in the Pattern Storage blocks, so there was nothing to save. Tasks are the one thing
that is neither derived from the world nor stored in a block, and they arrived without anyone
noticing that the "nothing to save" claim had stopped being true.

### The second half, which needs no reboot to hit

`requestRecreate` throws the block entity away and builds a fresh one whenever pattern capacity
changes, because `PatternProviderNetworkNode` fixes its slot count at construction. Its comment
said, correctly at the time, that nothing there was worth keeping. So **adding one Pattern Storage
block to a busy crafter cancelled every job it was running**, silently, with no reload involved.
Fixing only the save would have left that, and it would have read as the same bug coming back.
Tasks now move to the new node in `rebuildNode`, and to the new block entity in `adoptTasks` — as
live objects, not a snapshot round trip.

### Reaching RS's encoder

`TaskSnapshotPersistence` is **package-private**. Cable Tiers solved that by vendoring all 438 lines
of it. `TaskPersistence` reaches it by name instead, for three reasons: this mod's whole
relationship with RS is "public API, no internals, no mixins, no bytecode-exact pin"; the NBT format
stays RS's, so what is written here is what RS itself would read; and the one advantage a copy has —
it cannot break quietly — is available to reflection too, as a build-time check.

That check is `./gradlew taskPersistenceCheck`, wired into `check`, so `build` runs it: it resolves
both methods against the Refined Storage jar in `libs/` and fails the build naming what it could not
find. A vendored copy would keep compiling happily while its idea of RS's format went stale.

Whether `setAccessible` crosses a NeoForge module was **observed, not reasoned** — the same way
0.7.2 settled it for `PatternImport`, which has reached a private field of RS's own
`AutocrafterBlockEntity` ever since. The gametests below do it in a real run. (There is a stale note
in `StructureGameTests` saying the opposite, about RS's `stepBehavior` field; it predates
`PatternImport` and was never retested.)

### Keeping the chunk dirty

`saveAdditional` is not enough on its own. Even the full flush at shutdown writes only chunks whose
unsaved flag is set — `ChunkMap.save` returns early on `!chunk.isUnsaved()` — so a block entity that
never says it changed keeps whatever the last write happened to contain. RS's autocrafter never says
it either and gets away with it, because pushing items around dirties its chunk for it; a Controller
crafting into somebody else's machine can go a whole job without touching its own.

So `markTaskProgress` marks the chunk every tick **while a job is running**, and not at all
otherwise. Every tick rather than on a change of task count, because the count is not what needs
saving — progress is: marking only at the start and end of a job means the disk holds whatever the
last autosave caught, and a quit twenty minutes later rolls the job back to there.

### The tests, and the bug reinstated to prove them

Two gametests, `aRunningTaskIsWrittenToNbtAndReadBack` and
`aRunningTaskSurvivesTheStructureGrowing`. The first plants a task, saves the block entity to NBT
and loads it into a *separate* block entity, asserting the id, the amount, the pattern, the state
and the internal storage **by name** — that last one because it is the half of the report that costs
a player materials. The second asserts the block entity really was rebuilt before asserting the task
survived, so it cannot pass against a build where the resize never happened.

Both were confirmed by putting the bug back. With the three lines neutered they fail with *"the
Controller saved no tasks tag with a task running"* and *"the structure grew by one Pattern Storage
block and the running job count went from 1 to 0"*. That is the step 0.9.x recorded as the one that
turns a test into evidence.

28 gametests, 46 shape cases, 25 refresh scenarios, 145 asset checks, 56 recipe scenarios, 12
join-grace scenarios, 14 budget checks, 6 task-persistence checks.

**Not yet confirmed in game.** The gametests cover the encode, the tag, the reload and the resize.
What they cannot cover is a real RS-planned task, with real patterns and a real network, across a
real save-and-quit — which is the test that found this, and the one that closes it.

## 0.11.3

**The running Controller screen glows with or without shaders.**

lavasurf's `controller_front_active_s.png` was correct — alpha 254 on the lit pixels is labPBR's
maximum — and had shipped since 0.11.0. It did nothing because **a `_s` map only reaches a shader
that is set to read one.** Complementary's defaults are `RP_MODE 1` (Integrated PBR+) and
`IPBR_EMISSIVE_MODE 1` (IPBR+ only), which ignore specular maps entirely; the test instance ran
Complementary r5.4 with no settings file at all. A mod cannot change that, and IPBR+'s own emissives
come from the shader pack's `block.properties`, which a mod cannot add to either.

So the screen now glows the way Refined Storage lights its own (`emissive_north_cutout.json` in
RS 2.0.9): a second, cutout element on the front face with
`neoforge_data: {block_light: 15, sky_light: 15}`. That is fullbright in vanilla and under every
shader, whatever its settings. Beyond RS's version it also turns off ambient occlusion and
directional shading for the overlay, so a screen facing east or west, or one with a block in front
of it, is not darkened.

- `models/block/orientable_screen.json` — vanilla `orientable`'s faces plus a `#screen` overlay.
  Only `controller_active` uses it; unformed and inactive stay unlit.
- `controller_front_active_glow.png` — the 8x8 screen cut out of the face, transparent elsewhere.
  Base and overlay are identical under the screen, so the coplanar pair cannot flicker visibly.
- `controller_front_active_glow_s.png` — Iris pairs a map by sprite name and the overlay is now
  the quad on top, so without its own map the labPBR route would have gone dark.
- The whole screen is now at labPBR 254. The dark gaps between cells were at 176; they emit their
  own dark teal, so the difference is small.

assetCheck pins the parent, the overlay texture, the light level and the cutout render type: losing
any of them still renders a normal, unlit screen.

## 0.11.2

**The largest structure is configurable: `maxStructureEdge`, 4 to 16, default 16.**

It can only lower the limit. 16 stays the ceiling, because everything else was sized for it: the
pattern screen already needs its 32,767-slot guard at 16³, and a shape scan is a walk of the whole
volume.

**4 is the floor for a reason, not a round number.** The smallest working structure is 3x3x4 (see
`MultiblockShape`'s javadoc for why that is derived), so a limit of 3 would make the mod unbuildable
and a limit of 4 is the lowest that still admits it. The headless check pins that: a 3x3x4 forms at
4.

**Lowering it on a live server takes effect immediately.** Changing the value bumps
`StructureChanges`, so every Controller rescans after the usual quarter-second debounce. Without the
bump the answer only changed at each Controller's ten-second safety scan, since no block moved. A
structure that no longer fits reads UNFORMED; its patterns stay in its Pattern Storage blocks,
exactly as when a CPU is broken out.

### No overload that forgets it

`MultiblockShape.find` now takes the limit as an argument and **the four-argument form is gone**,
rather than kept as a default-16 convenience. Six call sites ask the question; an overload would let
any one of them quietly ignore the server's setting and disagree with the Controller about whether
the box is formed. The shape class still has no Minecraft or config types in it, so `shapeCheck`
runs in a plain JVM as before. A limit outside 1..16 is refused with an exception rather than
clamped.

The "bigger than N blocks" message in `/rsmbac info` and on right-click names the configured limit.

### Tests

- `shapeCheck`: a 3x3x4 forms at limit 4; a 5x3x3, 3x5x3 and 3x3x5 each fail at 4 and form at 16;
  a 3x3x8 forms at 8 and fails at 7; 17 is refused.
- Gametest `loweringTheEdgeLimitUnformsATooLongStructure`: a formed 3x3x5 must read UNFORMED twenty
  ticks after the limit drops to 4, a tenth of the safety interval, so only the bump can pass it.
  It runs in its own batch, because the limit is global and would unform the structures of any test
  running beside it.

## 0.11.1

**The Controller and the Pattern Port keep their own border; the Casing drops its border against
them.** The artist's design, sent as a screenshot: framed panels set into a borderless brick wall.

It needs no new mechanism, only less of the old one. Athena's condition tests the neighbour and
never the block asking, so whether the Casing joins a block and whether that block draws joined
tiles are separate switches. The Controller and Port stay in `rsmbac:shell` (the Casing still joins
them) and lose everything that made them draw joined tiles:

- `athena/port.json` — deleted.
- The twelve per-facing Controller models on Athena's optional geometry loader — deleted. The
  Controller is back on three `minecraft:block/orientable` models rotated by the blockstate, exactly
  as before 0.10.0.
- `ctm/port/` and `ctm/controller_front_*/`, glow maps included — deleted. The flat
  `controller_front_active_s.png` stays and carries the glow.
- `tools/GenerateTextures.java` and its `tools/faces/` and `tools/overlays/` inputs — deleted. With
  no joined tiles to build, all it did was copy four drawn files into place, which is two copies of
  the same art waiting to drift. Every PNG in `textures/block/` is now drawn art.

The joined version is recoverable from commit `6632e5d` if it is ever wanted back.

`assetCheck` 369 -> 136, almost all of it the retired per-tile and per-facing checks. New ones pin
the design so it is not "fixed" back: Controller and Port stay in the shell tag; neither has an
Athena definition; no block model reaches Athena's loader; each of the twelve Controller variants
has its model and its rotation. Broken on purpose three ways before shipping — a dropped `"y"`, an
Athena loader on a Controller model, an `athena/port.json` — and each failed.

A wall simulated with Athena's quadrant rules matches the screenshot.

## 0.11.0

**The real textures, by lavasurf.** Every block texture in the mod is now original art; the last
Reborn Storage placeholders are gone.

Imported from lavasurf's `rsmbac-workbench.zip`: Frame and Casing with their five connected tiles
each, the four CPU tiers, Pattern Storage and its end texture, the three Controller screens, the
Pattern Port, and a labPBR glow map for the running screen. No `_n` normal maps were in it.
Deliberately left out: Krita sources (`.kra`) and `~` backups, the old `cpu.png` and the two
unused 32x32 `_formed` sheets, a stray copy of each face inside its `ctm/` folder, the test pack's
`athena/frame.json` (the mod ships the same definition), and an active-screen `vertical.png` that
was the 0.10.x generated placeholder, never redrawn.

### Drawn faces, not overlays

0.10.1 asked for panel overlays. The artist drew each screen and the Port as a whole face instead,
and copied it into all five of its tiles — which cannot join, because five identical tiles look the
same whatever their neighbours are. Asking for a redraw would have thrown away detail the overlay
format cannot hold: corner screws on the inactive and active screens, and a cracked frame on the
unformed one, all in the border band.

So `GenerateTextures` now takes a whole face from `tools/faces/<face>.png`. The flat texture and the
lone `particle` tile are that file byte for byte; the four joining tiles are the casing's tile with
the face's **shared interior** copied in — the pixels identical across all five casing tiles,
derived from the art on each run. With lavasurf's casing that is exactly the 10x10 at x/y 3–12,
which is where every panel is. Border detail shows on an unjoined face and yields to the wall on a
joined one.

Verified: all four faces and all six glow maps in the mod are byte-identical to lavasurf's files;
the joining tiles differ from the flat face only in the border band; and a wall simulated with
Athena's quadrant rules (frame ring, casing, all three screens and a Port) renders seamlessly. The
real thing is still to be seen in game.

### Pattern Storage

`pattern_storage_top.png` now covers the bottom as well — the artist's request — through
`minecraft:block/cube_column`.

### A stale mapping the deletion exposed

`BlockNames.textureOf` still mapped all four CPU tiers to `cpu.png`, a rule from before 0.9.1 gave
each tier its own file. The asset check had been confirming a texture nothing used; it failed the
moment the placeholder was deleted, and each block's check now points at its own texture.

### Attribution

`PLACEHOLDERS.md` is now `TEXTURES.md`, rewritten around what is drawn and what is generated.
`ATTRIBUTION.md` credits lavasurf, records that no Reborn Storage asset remains, and names the one
borrowed texture left: Refined Storage's `autocrafter_manager.png` as the pattern screen's GUI.

## 0.10.3

**The running Controller screen glows under shaders, through a labPBR map.**

`GenerateTextures` writes `controller_front_active_s.png` and one `_s` per connected tile — Iris
pairs a specular map with its texture by name, so the five Athena tiles each need a copy. labPBR
1.3's alpha channel is emission: 0–254 brightness, 255 none. Confirmed against the shader packs in
the test instance rather than the spec alone: Complementary r5.8.1's `GetCustomEmission` is
`a < 1.0 ? a : 0.0`, and it takes the minimum of the sampled and full-resolution emission, which is
why the glow covers the panel's whole inside uniformly instead of following the dot matrix — a
checkerboard would average down and fade with distance.

The panel is also given glass-like reflectance (F0 10/255) and moderate smoothness. The unformed and
inactive screens get no map; a switched-off screen does not glow.

An artist can take over any face's glow with `tools/overlays/<face>_s.png`, used whole rather than
composited. A face that loses its glow has its old maps deleted on the next run, so a stale map
cannot keep a dark screen lit.

**Opt-in for players.** Complementary's default Integrated PBR+ ignores these unless *RP Support* is
labPBR or *IPBR+ Emissive Mode* is "labPBR > IPBR+"; BSL needs *Advanced Materials*. Reaching
default-settings players would take an entry in Euphoria Patches' block list, which is theirs.

`assetCheck` 358 -> 370: every `_s` map has its texture (a renamed texture silently kills the glow
and only shader users would ever notice), and the active screen has a map on the flat face and all
five tiles. Both broken on purpose and failed. **Not yet seen in game under a shader pack.**

## 0.10.2

**Frames connect to each other.**

`athena/frame.json`, `"connect_to": { "type": "sameBlock" }`, with five tiles in `ctm/frame/`.
Wraith's call once the artist turned out to be drawing frame tiles. Each edge of the box now reads
as one continuous beam. The Frame is still in no tag, so Frame and Casing keep their borders where
they meet and the walls stay framed.

`sameBlock` rather than the shell tag on purpose: connecting Frame to Casing would dissolve the
outline that tells a player where the box's edges are.

The tiles are the placeholder-derived set the artist's test pack has used since the first zip, so
the effect is subtle until real ones land. `assetCheck` covers the new definition's five
references, and the definition parses through Athena 4.0.6's own factory.

## 0.10.1

**The interior does not connect, and a hand-drawn Controller or Port panel is one file.**

### `rsmbac:interior` is gone

The artist does not want the CPU tiers and Pattern Storage connecting. 0.9.2 had planned for every
interior block to connect to every other through that tag, but no Athena definition ever used it,
so removing `data/rsmbac/tags/block/interior.json` changes nothing anyone can see. It goes so the
tag cannot read as a decision still standing. `PLACEHOLDERS.md` records the reversal.

### Drawn overlays

`tools/GenerateTextures.java` insets a panel into the casing for the three Controller screens and
the Port, flat and into each of the five connected tiles — nineteen outputs per panel's worth of
edits. A hand-drawn screen would otherwise have had to be drawn five times per state. Each panel is
now an **overlay** (16x16, transparent where the casing shows): `tools/overlays/<face>.png` replaces
the procedural one when present, and `--export-overlays <dir>` writes the procedural ones out as a
starting point.

Proven three ways before shipping: with no overlays every PNG is byte-identical to 0.10.0; the
exported overlays fed back in change nothing; a different overlay dropped in as `port.png` changes
exactly the Port's six files and nothing else.

## 0.10.0

**The shell actually connects now — Casing, Pattern Port and the Controller — and Pattern Storage
gets a top texture of its own.**

Reported against 0.9.3: Casing, Port and Controller did not join. Nothing was broken; nothing had
been shipped. 0.9.3 added the `rsmbac:shell` tag and no Athena definitions, and the only definitions
anyone had were from the test pack sent to the artist, which gave Casing a `sameBlock` condition —
Casing joined Casing and nothing else, and the Port and Controller drew full borders.

### Casing and Port

`athena/casing.json` and `athena/port.json`, both connecting to `rsmbac:shell`. The per-block
definition is the right tool here and not for the Controller, for a reason besides the Controller's
variants: Athena's per-block route skips the `inventory` variant, so the items keep their vanilla
models. A connected model used as an item renders with flat GUI lighting.

### The Controller, through a door Athena does not document

0.9.3 put the Controller in the tag with no definition, on the reasoning that Athena's condition
only tests the neighbour, so Casing would flow into it. It did — up to the Controller's own border,
which it still drew on all four sides. A seamless wall with a framed block in it.

Athena 4.0.6 also registers a NeoForge geometry loader, `athena:athena`, usable inside a block model,
and its `ctm_textures` accepts a set per direction (`north` … `down`) plus a `default`. So each
Controller model now carries the screen's five tiles on its front face and the Casing's on the other
five. Two things had to be settled before that was safe to ship:

- **No dependency.** NeoForge 21.1's `ExtendedBlockModelDeserializer` accepts
  `"loader": { "id": ..., "optional": true }` and returns no geometry when that loader is missing,
  so the model builds from its `parent` and `textures` like any vanilla model. Read out of the
  21.1.234 bytecode; ATM10 runs 21.1.249.
- **No rotation.** `AthenaUnbakedModel.bake` never reads the `ModelState`, so a blockstate `"y": 90`
  is dropped and every Controller would face north. There are now twelve models,
  `controller_<state>_<facing>.json`, each with the screen written on its own face over
  `minecraft:block/cube`, and the blockstate has no rotation. `controller_inactive.json` and
  `controller_active.json` are gone; `controller.json` stays, orientable, as the item model.

All fourteen files were fed through Athena's own `ConnectedBlockModel.FACTORY` headlessly: all parse,
and each Controller model resolves its screen set on its facing and the casing set everywhere else.
**How the connection looks in game is not yet verified.**

### Tiles

`ctm/casing/` holds the five Casing tiles — derived from the placeholder `casing.png`, so the joined
look is subtle until real ones replace them. `tools/GenerateTextures.java` now insets the Port
opening and the three screens into each of those five, writing `ctm/port/` and
`ctm/controller_front_<state>/`. The panel never reaches the edge pixels, so the generated sets keep
the identical-interiors rule automatically. New casing art: replace five files, re-run the generator.

### Pattern Storage

`pattern_storage.json` is `cube_bottom_top`; the top is `pattern_storage_top.png`, a copy of the
side until the art lands.

### assetCheck, 79 -> 353

Every `rsmbac:block/...` named by a model or an Athena definition must be a real texture — the
check that makes it safe to ship connected textures, since a definition ahead of its tiles is a
missing-texture wall for everyone on ATM10. Plus, per Controller model: it is the blockstate's model
for its variant, its screen (flat and connected) is on its facing, and its loader is optional; the
blockstate has no `"y"`; `athena/controller.json` does not exist. Each was broken on purpose and
failed before this shipped: a deleted Port tile, a `"y": 90`, `"optional": false`, and a screen set
moved to the wrong face.

## 0.9.3

**`rsmbac:shell` — Casing, Controller and Pattern Port — so the outside connects the way the inside
does.**

`data/rsmbac/tags/block/shell.json` joins `interior.json` from 0.9.2. Between them every block in
the multiblock except the Frame now belongs to a connected-texture group.

### Tag membership and having a definition are not the same thing

Athena's `connect_to` condition **only ever tests the neighbour**. Verified against 4.0.6:
`lambda$parseTagCondition$8` and `lambda$parseStateCondition$7` both call `.is(...)` on the second
`BlockState` argument and never touch the first. The block asking the question is not part of the
answer.

That has a consequence worth writing down, because it is the reason this shipped as two tags rather
than as a `sameBlock` on each: **a block can be connected *to* without being connected *from*.** Tag
membership makes a neighbour drop its border; an `assets/rsmbac/athena/<block>.json` is what makes
the block itself draw connected tiles. Independent switches.

### Which is what saves the Controller

The Controller is `minecraft:block/orientable` with a front panel in three states across four
facings — twelve blockstate variants — and Athena's loader replaces the entire block model. A
`athena/controller.json` would throw the screen, the facing and the state away and leave a cube.

So the Controller is a member of `rsmbac:shell` with no definition of its own. Casing and Port flow
seamlessly into it and it keeps its panel. When the art lands that is seven definitions — `casing`,
`port` and the five interior blocks — not nine.

The Frame is in neither tag deliberately: it is the edge of the box, and a border around the shell
is what makes the structure read as a framed unit.

### Still not shipped

The definitions themselves, for the same reason as 0.9.2: Athena renders whatever they point at, and
the tiles do not exist yet.

## 0.9.2

**The interior gets a block tag, `rsmbac:interior`, so connected textures can span it.**

`data/rsmbac/tags/block/interior.json` holds the four CPU tiers and Pattern Storage — the same set
`MultiblockShape.Role.INTERIOR` already names, which is why the tag is named after it rather than
after the texture work that prompted it.

### Why a tag and not "same block"

Athena's `connect_to` accepts `sameBlock`, `sameState`, `state`, `tag` and the boolean combinators.
`sameBlock` would give each CPU tier its own connected surface and leave borders between a 1x and a
64x. The decision is the opposite: everything in the interior connects to everything else, so a
half-built core reads as one continuous machine surface instead of five kinds of bordered block.

`tag` is the only one of the five that expresses that in a single condition shared by all five
definitions — verified against Athena 4.0.6's `CtmUtils.parseTagCondition`, which reads the `tag`
key as a **block** tag key.

Connecting across blocks does not force them to look alike. Each block draws only its own five
tiles; a neighbour being a different block only decides whether a border is dropped at the shared
edge. The tiers stay as distinct as the art makes them.

### What is deliberately not here

The five `assets/rsmbac/athena/*.json` definitions. Athena renders whatever the JSON points at, so
shipping them before the tiles are drawn would give everyone with Athena installed — everyone on
ATM10 — a wall of missing-texture interior blocks. They land with the art. `PLACEHOLDERS.md` carries
the tile naming, the five-tile semantics and the exact JSON to use.

## 0.9.1

**Each CPU tier has its own texture slot.**

All four tier models — `cpu_1x`, `cpu_4x`, `cpu_16x`, `cpu_64x` — pointed at a single
`rsmbac:block/cpu`. A 1x and a 64x were the same pixels, so the tier layout of an assembled
structure was unreadable: you could not look at a wall and see where the fast blocks were, and the
only way to check was to break one.

The four `.png` files are still the same placeholder pixels copied four times. Nothing looks
different yet. What changed is that the slots exist and each model owns one, so per-tier art lands
as four files with no model, blockstate or item-model edit — item models parent to the block model
and follow for free.

`cpu.png` stays as the source the tier files were copied from and as the reference for the artwork.

## 0.9.0

**Processing patterns are refused at every door, not merely unsupported.**

The scope note has always said this mod accelerates *crafting* patterns — the ones Refined Storage
runs internally. Until now that was a sentence in a README rather than something the blocks
enforced, and `/rsmbac import` was the only thing acting on it.

### Why an unsupported pattern was worse than a refused one

A processing pattern pushes its ingredients into a machine and waits, so it needs a
`PatternProviderExternalPatternSink`. An autocrafter is one. The multiblock is not, and never calls
`setPattern`'s companion `setSink`.

Refined Storage does not treat that as an error. `PatternProviderNetworkNode.accept` opens with
`if (sink == null) return SKIPPED`, so a processing pattern sitting in a structure was **still
advertised as craftable, still planned into a task, and then stalled forever**. The recipe worked
before it was moved and silently did not after, and it read as the multiblock being broken rather
than the pattern being in the wrong machine.

### The rule now lives in one place

`PatternPolicy` holds it, and four callers ask it: the pattern screen, the Pattern Port, the push
into the network node, and the import that already had its own copy.

The test is the pattern's **layout type**, not the item's — `INTERNAL` is a recipe RS runs,
`EXTERNAL` is one it hands to a sink. That is what RS itself dispatches on, and it deliberately is
not "is this a crafting pattern": **stonecutter and smithing table patterns are internal, run here
today, and still do.**

### Existing worlds keep their patterns

A pattern placed before this version is still in its slot on load, and the doors do nothing about
it. So the Controller's push filters too, and that is the half that matters for a world that
already has one:

- The node is never told about it — not advertised, never planned, so it cannot be the task that
  hangs.
- **It is not deleted.** It stays where its owner left it, `/rsmbac info` goes on naming it, and it
  is simply inert.

Filtering there is free: `drainPatterns` resolves the `Pattern` on that line either way, so the
added test is a field read.

### The client predicts the refusal

`ClientPatternContainer` exists because resolving a pattern per frame was once 82.7% of the render
thread. It reads the stack's `PatternState` data component instead — a map lookup — so a player
dragging a processing pattern sees it refused rather than watching it drop in and jump back out.

### Tests

Three new gametests, 25 total: the Port refuses one and hands the whole stack back, the screen
refuses one while still taking a crafting pattern, and a processing pattern written directly into
storage is never pushed to the node and is still in its slot afterwards.

That last one was verified by **breaking the filter and watching it go red**, because a test that
passes either way proves nothing.

The shared helper `encodedPattern()` was itself a processing pattern — chosen because one resolves
without depending on any recipe in the pack. It could not stay one: a helper named "a pattern a slot
will take" that returns the single kind no slot takes is a suite that fails for the right reason and
reads like a bug.

## 0.8.2

**`/rsmbac import` is no longer op-gated.**

Reported as *"I can see /rsmbac info but no /rsmbac import"*.

A single-player world with cheats off puts the player at permission level 0, and Brigadier **strips
nodes you fail from the client command tree entirely** -- so the command was not refused, it was
*invisible*, sitting next to `info`, which has no requirement and worked fine. There is no way to tell
that apart from a command that was never registered.

The world in question was a copy of someone else's survival save, which is precisely the situation
this command exists for.

### Removed rather than lowered

The gate protected nothing. Right-clicking the multiblock opens its pattern screen and lets **any**
player take every pattern out by hand -- no permission check, and there never was one -- and an
autocrafter empties the same way through RS's own Autocrafter Manager.

So the command grants no access that was not already there. It only does the same thing in one step,
safely, and says what it did. Gating it made the reversible, reporting path harder than the tedious
error-prone one, which is backwards.

22 gametests.

## 0.8.1

**The import leaves processing patterns where they are.**

Caught as a side thought before the command was ever run for real: *"this pulls everything except
processing patterns right?"* It did not. It pulled those too, and that would have been considerably
worse than useless.

### Why moving one breaks it

A processing pattern pushes its ingredients into a machine and waits, so it needs a
`PatternProviderExternalPatternSink`. An autocrafter **is** one. The multiblock is **not**, and never
calls `setSink` — Refined Storage's `PatternProviderNetworkNode.accept` opens with:

```java
if (sink == null) return Result.SKIPPED;
```

So a processing pattern moved into the structure stays advertised as craftable, gets a task planned
and dispatched, and then stalls forever. The recipe worked before the import and silently does not
after — and it reads as the multiblock being broken rather than the migration being wrong. It also
quietly contradicted the mod's own scope note, which has said since the first version that you
cannot parallelise a furnace by building a bigger cube.

### The filter is the layout type, not the item's

This is the part worth keeping. Refined Storage builds **crafting, stonecutter and smithing** layouts
with `PatternLayout.internal`, and only processing with `external` — confirmed in the bytecode of all
four `PatternResolver.Resolved*Pattern` classes:

| pattern | built as | import |
|---|---|---|
| Crafting | `internal` | moves |
| Smithing Table | `internal` | moves |
| Stonecutter | `internal` | moves |
| Processing | `external` | stays |

`INTERNAL` means "RS runs this itself", which is exactly the set the multiblock accelerates. Testing
the item's pattern type instead would have produced a naive *crafting only* filter that silently
stranded stonecutter and smithing recipes in the old autocrafters — a smaller version of the same
bug, and one nobody would have noticed for a long time. Raised in review as "smithing and stonecutter
recipes should move too because the mbac can do those too", and now pinned by a gametest that seeds
one and fails if it is left behind.

Patterns that will not resolve are left alone as well: one that cannot be read is not one to move
somewhere it will be even less readable.

### Verified by breaking it, twice

Restoring the naive crafting-only filter fails the test by name — *"the stonecutter pattern was left
behind, so the filter is matching on the wrong thing"*. The processing half is asserted the same way:
the patterns must still be **in** the source autocrafter afterwards, not merely uncounted.

The dry run reports how many will be skipped before anything moves, so the number is visible either
way.

22 gametests, 36 shape cases, 25 refresh scenarios, 79 asset checks, 56 recipe scenarios, 14 budget
checks.

## 0.8.0

**`/rsmbac import` — moving patterns out of autocrafters, which nothing else can do.**

From the migration attempt: *"SFM can't pull from mega autocrafters, and if SFM can't I don't think
any mod can."* That is correct, and I checked both jars rather than taking it on faith.

Refined Storage registers `Capabilities.ItemHandler.BLOCK` for its **Disk Drive and Interface only**
— not the Autocrafter. Cable Tiers registers one for its Disk Interfaces and Interfaces, and gives
its tiered autocrafters only the network-node capability. So there is genuinely nothing for a hopper,
a pipe or SFM to pull from. It is not a Cable Tiers omission either: patterns in RS were always meant
to move through the Autocrafter Manager screen by hand.

Since nothing outside can reach in, the move is made from inside — and that turns out to be the
better tool regardless. No transport mod sits in the middle to void a stack, nothing becomes an item
entity, and the operation can say what it did.

### Duplication is the safe failure, deletion is not

Each pattern is written to the destination and **read back** before it is removed from the source. A
failure between those two steps leaves it in two places, which a player can see and fix; the other
order loses it silently. This points at someone's entire base, so the ordering is chosen for what
happens when it fails.

### Dry run by default

`/rsmbac import` reports what would move and changes nothing. `/rsmbac import confirm` does it.
Nothing here can undo it — that would mean moving thousands of patterns back by hand — so the numbers
come first, including a warning when the structure does not have room for everything. Op-gated,
unlike `info`: on a shared server this should not be something one player can do to another's base by
looking at it.

### Reaching a foreign mod's container

Both `AutocrafterBlockEntity` and Cable Tiers' `TieredAutocrafterBlockEntity` hold a **private**
`PatternInventory` called `patternContainer` — the latter having copied the former — and neither
exposes it. There is no interface to ask, so the field is found **by type rather than by name**. That
works for Refined Storage, for Cable Tiers, and for any addon built on the same class, with no
compile-time dependency on any of them — which matters, since Cable Tiers is a mod this one already
has to work around elsewhere. Our own Pattern Storage is skipped by type, since it holds one too.

### And the part that could not be reasoned about

Under NeoForge every mod is a named **module**, and `setAccessible` on another module's private field
is exactly the kind of thing that compiles cleanly and then throws at runtime. No amount of reading
the source settles it.

So a gametest seeds a real Refined Storage Autocrafter through the same reflection and imports from
it, failing with *"NeoForge's module system is blocking it, and the import cannot work"* if the field
cannot be reached. It passes — the module system does not block it. RS's Autocrafter stands in for
Cable Tiers' because both hold the same class and only one is present in a dev run; if reflection
reaches one it reaches the other.

22 gametests, 36 shape cases, 25 refresh scenarios, 79 asset checks, 56 recipe scenarios, 14 budget
checks.

## 0.7.1

**The Pattern Port verifies its write instead of assuming it.**

Asked directly, before trusting a Port with a base's worth of patterns: *can piping them in delete
any?*

The audit's answer is mostly reassuring. The main way a port destroys patterns is overwriting an
occupied slot, and that is structurally impossible here: `firstFreeSlot()` does not trust its hint,
it scans forward confirming `getItem(i).isEmpty()` and returns only a slot it has just proven empty.
The write reaches RS's `PatternInventory`, whose listener calls `setChanged()`, so it survives a
save. And an unformed structure produces an empty view with no free slot, so the insert is refused
and the stack stays in the pipe — which 0.5.0 verified by breaking it.

### The one smell, now closed

`StructurePatterns.setItem` silently does nothing if it cannot resolve the slot to a block:

```java
final PatternStorageBlockEntity storage = this.storageFor(slot);
if (storage != null) { ... }
```

And `insertItem` had already committed to returning `count - 1` — telling the pipe *"I took one"*.

Every path that reaches it today passes a slot the same view just produced, so it is in range by
construction. But that is a proof about the current call graph, not about the next one, and the
thing it guards is a silent pattern deletion in a mod whose entire reliability argument is that
patterns do not go missing.

So the Port now reads the slot back and **refuses** if the write did not land: the stack stays in
the pipe where a player can see it, and an error names the position. One extra read against ~0.2µs
of work.

### And a test for the question as asked

`aPortFillsAStorageWithoutLosingAPattern` fills a whole storage block one insert at a time, then
counts — 54 in, 54 present — and checks that the 55th is refused rather than swallowed. Verified by
breaking it: with every insert pointed at slot 0 it reports `the port accepted a pattern into a full
structure -- it was destroyed`.

21 gametests.

## 0.7.0

**The pattern push budget, set from a measurement instead of a guess.**

0.6.0 took the reported seven-hour load down to about six minutes. That was still the *bound* doing
it rather than the work: 2,800 patterns is roughly **0.6ms** of real work, and he was waiting six
minutes for it.

### Two things were wrong, and the second one is the interesting one

The budget was **eight per refresh**, and a refresh happens once a second — so the real rate was
eight patterns a second while nineteen of every twenty ticks did nothing at all about a backlog the
crafter knew it had.

And the drain lived *inside* `refreshStateOccasionally`, so it inherited a cadence meant for
something else. Re-deriving the structure and handing patterns over are different jobs with opposite
right answers: a shape scan walks up to 4,096 positions and needs to be **rare**, a push is
sub-microsecond and needs to be **prompt**. Conflating them is what set the rate.

### Measured, not guessed: `./gradlew pushCheck`

A new headless harness, and it works for a reason worth writing down: RS's entire push path —
`PatternProviderNetworkNode.setPattern`, the `ParentContainer.add` it calls, and the
`PatternRepositoryImpl` behind that — lives in the **api** module and contains **no `net.minecraft`
references at all**. `Pattern` is a record of a UUID and a layout and `ResourceKey` is an empty
marker interface, so the real classes can be driven at full scale in a plain JVM.

| patterns | total | per push |
|---|---|---|
| 1,000 | 0.14 ms | 0.139 µs |
| 20,000 | 4.33 ms | 0.216 µs |
| 100,000 | 43.37 ms | 0.434 µs |

- **A push costs about 0.2µs.** Eight a second was slow by roughly four orders of magnitude.
- **The repository is O(1) per pattern**, not O(patterns), and 100,000 patterns all sharing one
  output cost 39ms against 43ms for all-distinct — so the per-output `PriorityQueue` is not a
  problem either.
- **The listeners are not where the money is.** Zero to *sixteen* listeners moves the cost from
  0.217 to 0.261 µs/push: about three **nanoseconds** per notification. The old constant was chosen
  to avoid a listener storm, and for the notification mechanism itself that storm is not there.

The first run of this harness reported 14.6 µs/push falling to 0.75, and "more listeners is faster".
Both were JIT warmup. It now warms up first and reports the fastest of seven runs — the minimum
rather than the mean, because every source of noise here makes a run slower and none makes it faster.

### And one design the measurement killed

`setPattern` notifies `parents` twice and does nothing else, so before the node joins a network it is
a bare array store; `onAddedIntoContainer` then walks the array itself. Filling first and joining
once therefore looked strictly better, and I was going to build it.

Measured, it is a wash at LavaSurf's size (0.40ms either way) and **worse at maximum** — 4.38ms
join-then-fill against 6.14ms fill-then-join — because joining makes RS walk all 148,176 array slots
to find 20,000 patterns. Not built.

### A time budget rather than a count

The bound stays, because landing an unbounded backlog in one tick is still the thing being
prevented. But it is now measured in time, for a concrete reason: **the cost of a push is not
constant.** It grows mildly with how many patterns are already registered (0.14µs at 1,000, 0.43µs at
100,000) and with how many screens are watching. A count tuned for one of those is wrong for the
other; a time budget is right for both without knowing either.

It also absorbs the one thing the headless harness cannot price — what a *real* grid listener does
inside `onAdded`, since those are Minecraft-side — by simply fitting fewer pushes into the same
slice, rather than needing a new constant.

`maxPatternPushMicrosPerTick`, default 2000 (2ms), which is about nine thousand pushes a tick. The
unit is microseconds because the work is that small. The clock is read every 64 slots rather than
every slot, because `nanoTime` costs about a tenth of the push it is measuring.

The view the drain reads is cached from the last refresh, since building it means a shape find. Its
staleness is therefore exactly the refresh's staleness — a window the mod already accepts for every
other question it asks about the shape — and it is dropped the moment the structure stops being
formed, which is what stops the drain reading block entities that have left.

### Verified by breaking it

With the old eight-per-refresh bound restored, the new gametest reports `patterns are still waiting
to reach the network after 50 ticks`. 100 patterns is deliberately more than twelve times the old
budget, so it could not pass under the old code however long it waited.

36 shape cases, 25 refresh scenarios, 79 asset checks, 56 recipe scenarios, 14 budget checks,
20 gametests.

## 0.6.0

**Patterns took about seven hours to become craftable, and the pattern screen ran at four FPS.**

Both reported from a survival world running a 10x11x13 structure with a few thousand patterns in it.
Both turn out to be the same mistake in two places: **cost scaled with how big the box was built
rather than with how many recipes were in it.**

### The seven hours

The reporter got to the right answer before the code did — *"assuming its not power nor connections
like i thought before, instead its just hella slow at noticing the crafts"* — after a night spent
chasing it as a power bug, ending at about a hundred Energizers and five Creative Controllers. It was
never power. Two causes compounded.

**Empty slots spent the push budget.** `markAllDirty` marked every slot in a storage block whether or
not it held anything, and the Controller's budget of eight pushes per refresh is spent on an empty
slot exactly as it is on a real pattern — to push a `null` into a node slot that was already `null`.
A maxed structure holding a hundred patterns paid for 148,176 pushes to deliver a hundred.

It now marks only occupied slots. That is sound rather than a shortcut, and the argument is narrow:
the method means *the node was just rebuilt and holds nothing*, so pushing null into a slot that is
already null cannot change what the network believes. **Removals are unaffected** — taking a pattern
out fires the inventory listener, which dirties that one slot and pushes the null through the
ordinary path.

There is an ordering trap in doing this, and it is silent. Reading contents means the call has to
happen *after* there are contents, and the block entity constructor runs before `loadAdditional`. A
naive change leaves a loading block marking nothing, and the file already notes that whether a bulk
read fires listeners is Refined Storage's business — so nothing would ever be dirty, nothing would
ever be pushed, and the crafter would be dead in a way no test that inserts a pattern at runtime
would notice. `loadAdditional` now makes its own call at the end.

**And `PatternChanges` is a latch, not a level.** `RefreshSchedule` clears it on every scan, so the
single bump a world load produces bought exactly *one* one-second refresh. The backlog behind it then
drained at the ten-second safety scan — eight patterns per ten seconds. That is where seven hours
came from: it is what ~20,000 patterns costs at 0.8 a second.

The pusher now re-bumps while dirty slots remain, which is the "there is still work" level the
schedule has no way to see. Two new refresh scenarios pin both halves: that one bump is one fast
scan, and that a re-bumped backlog drains ten times faster than one that is not.

Together, for the reported structure: **about seven hours to about six minutes.**

### The four FPS

`renderRows` and `renderSlotContents` each walked every slot in the structure once per frame, and
`canDisplayOutput` — which RS calls while drawing each of the ~90 visible slots — walked it *again*
via `PatternMenu.containsPattern`. At 21,600 slots that is over two million container reads a frame.

`layout()` already knew which slots it placed; it now remembers them, and everything drawn per frame
iterates that list instead. `canDisplayOutput` answers from an identity set of the stacks placed this
frame, rebuilt per frame so a stack replaced by a sync packet is matched immediately rather than
being missed until the next layout. Identity is kept deliberately, exactly as RS uses it, so a
pattern in a structure slot draws as its output while the same pattern in the player's inventory
still draws as a pattern.

`containsPattern` is deleted rather than left around. RS gets away with the linear version because an
Autocrafter Manager has hundreds of slots; here it was most of a four-FPS screen.

### A structure too big for one window now says so

A container slot index is a `short` on the wire in both directions — `ClientboundContainerSetSlotPacket`
writes one and `ServerboundContainerClickPacket` reads one — so a menu with more than 32,767 slots
hands out indices that arrive negative, and a click lands on the wrong pattern. Worse, the content
packet for that many patterns exceeds Minecraft's 8 MiB ceiling, which disconnects the player and
reads as the world corrupting rather than as a limit being hit.

**This is Minecraft's limit, not Refined Storage's.** RS's `PatternProviderNetworkNode` is a plain
`Pattern[]` sized at construction with no bound, and there is no such constant anywhere in its
autocrafting package. RS's own Autocrafter Manager builds one slot per pattern exactly as we do and
never trips it, because an Autocrafter holds nine patterns and nobody owns 3,641 of them. We hold 54
per block and reach it at 607.

So it is applied to the **screen**, never to capacity. The node is happy at any size and a large
structure crafts perfectly well; it is only *looking at* the patterns that cannot be expressed.
Clamping capacity would cripple crafting to fix a window — and would in fact break pushing outright,
because `pushPatternsIfChanged` refuses to write while the view and the node disagree on size, so a
clamp on one of them means nothing is ever pushed again. Right-clicking too large a structure now
explains the number and says it still crafts.

This is temporary. The windowed menu — a fixed set of slots whose backing indices remap on scroll —
removes the reason for all three of these limits, and retires this guard with it.

### Verified by breaking it

The new gametest asserts that re-pushing two patterns held in 108 slots costs two pushes. With the
old `markAllDirty` restored it reports `re-pushing 2 patterns held in 108 slots cost 108 pushes`, so
the test detects the bug rather than agreeing with whatever the code happens to do.

36 shape cases, 25 refresh scenarios, 79 asset checks, 56 recipe scenarios, 14 budget checks,
19 gametests.

## 0.5.0

**The Pattern Port, and the pattern-push latency it exposed.**

Reported as "for convenience sake would it be possible to allow rsmbac to pipe patterns in?"

### Why a block was needed rather than a capability

Patterns live in Pattern Storage blocks, and those are *interior* by the shape rules — every one of
their six faces touches another structure block. No pipe, hopper, exporter or anything else can ever
be adjacent to one, so exposing an inventory on them would be exposing it where nothing can reach.
Insertion has to arrive at a wall block and be routed inward.

The Controller could have carried that and needed no new block. Rejected because its outward face is
a screen showing what the structure is doing, and a pipe stuck to it hides the one thing it is there
to show.

The **Pattern Port** is a wall block like the Controller, except that there may be any number of
them, including none. It relays a network connection like any other shell block, right-clicking it
opens the pattern screen, and it accepts patterns.

### Two virtual slots, taken from Reborn Storage

Their 1.12.2 `TileIoPort` is `getSlots() == 2` with `getSlotLimit() == 1`: slot 0 insert-only and
always reading empty, slot 1 extract-only and reading the single most recently filled pattern. That
is a better design than the obvious one in two separate ways.

**Nothing can drain the structure.** The obvious design exposes the pattern inventory as a handler
with one slot per pattern. Do that and a Refined Storage External Storage pointed at the Port lists
every pattern in the crafter as a network item — and either hands them out, or, with extraction
blocked, lists thousands of items it will not give you. A one-stack window has neither problem:
automation can take patterns back out, one at a time, and can never see more than one.

**Nothing walks the slots.** `ItemHandlerHelper.insertItem` tries every slot in turn until one
accepts. A maxed structure holds around 148,000 pattern slots, so a real handler would have every
hopper walking all of them on every failed push — the same shape as the `canPlaceItem` cost that was
once 16% of the server thread. Two slots cannot be walked. Finding the free one is answered from a
bound each storage block already keeps: `firstFreeHint` is a lower bound on the first empty slot and
`lastOccupiedHint` an upper bound on the last full one, both widened by one comparison in the
inventory listener and self-correcting when read.

The idea and the slot shape are Reborn Storage's. The art is not: `port.png` is generated from our
own Casing by `tools/GenerateTextures.java`, which is the Controller-face generator renamed now that
it has a second customer.

**An unformed structure refuses, it does not swallow.** `StructurePatterns.of` returns an empty view
for a box that is not a legal structure, an empty view has no free slot, and the stack goes back to
the pipe. That direction is the whole point — a Port that accepted patterns into a broken structure
would be destroying them — so it is verified by breaking it: with `insertItem` changed to swallow,
two gametests fail; with it restored, all 18 pass.

### The latency this exposed

**Patterns took up to ten seconds to reach the network, and had since 0.1.9.**

That release made the Controller's refresh change-driven, keyed on `StructureChanges` — which counts
blocks being placed and removed. A pattern arriving in a storage block is not a block change, so it
triggered nothing, and the only thing that ever pushed one was the ten-second safety scan. At eight
patterns per refresh that is eight patterns every ten seconds: **filling one 54-slot storage block
took over a minute**, during which the patterns sit in the world, visible in the screen, and are not
craftable. `PATTERN_PUSHES_PER_REFRESH` has said "eight a second" the whole time and had been wrong
for four minor versions.

By hand that reads as sluggish, which is presumably why it was never reported. Through a Port fed by
a pipe it reads as broken, which is why it is fixed here rather than left.

`PatternChanges` is the counter, and `RefreshSchedule` treats it **differently from geometry on
purpose**: rate-limited, not debounced. Debouncing is right for a construction stick, where every
further change restarts a quiet timer so a burst costs one scan. It is exactly wrong for a pipe,
which never stops — the window would restart forever and the only scan that ever happened would be
the ten-second safety one, which is the behaviour being fixed. So a pattern latches a pending flag
and scans at most once per second, and any scan clears the debt whatever triggered it.

### Also

- `ShellBlock` and `ShellBlockEntity` had contradictory class docs — one said the shell has no block
  entity, the next explained why Refined Storage forces one. The shell has carried one since the
  cabling work; the docs now say so. `ShellBlockEntity` also turned down "a dedicated port block" in
  its last paragraph, which was about *cable attachment* and not about this; reworded rather than
  left to read as a decision being reversed.
- `MultiblockShape` called the Controller "the only block that carries a network node", which stopped
  being true when the shell got its relays. It is the only block carrying the *pattern provider*.

### Verification

- 36 headless shape cases (was 30): a Port fills a wall slot, any number of them form, one on an
  edge or in the interior is `WRONG_BLOCK`, and a box of Ports with no Controller is still
  `NO_CONTROLLER`.
- 22 refresh scenarios (was 15), including that a continuous feed scans once a second rather than
  once per safety interval, and that a geometry scan settles the pattern debt too.
- 79 asset checks, 56 recipe scenarios.
- 18 gametests (was 13). The five new ones have to be gametests: the handler is reached through a
  NeoForge block capability, which is a registration in a live game and nothing a plain JVM can
  stand up. A shape check proving a Port fills a wall slot proves nothing about whether a hopper can
  find it.

**A note on the gametests, because they failed first.** They used
`new ItemStack(rsItem("pattern"))`, and RS's filter is `PatternProviderItem.isValid`, which resolves
the stack and asks whether a pattern came back — a *blank* pattern resolves to nothing and is
correctly refused. Three tests failed with "the port refused a pattern into a formed structure",
which was the Port being right and the test being wrong. `encodedPattern()` now builds a real
processing pattern; processing rather than crafting so that it resolves without depending on any
particular recipe existing.


## 0.4.0

**The crafting tick budget.**

A maxed structure asks Refined Storage for **175,552 steps per tick**, and RS performs them
synchronously before the tick can end. So a 150ms crafting tick *is* a 150ms tick: the server runs
at about 6 TPS, and every mob, machine and chunk in the world gets those same 6 ticks. Reported as
*"my world TPS is always under 10 while the crafter runs — is there no way around that?"*

There is, and it costs almost nothing. Ticks already run back to back and the crafter fills them, so
it gets ~100% of wall-clock time today. Under a 45ms budget it gets 45/50ths instead:

| | now | budgeted |
|---|---|---|
| tick length | ~200ms | 50ms |
| **TPS** | **5** | **20** |
| crafting share of wall clock | ~100% | 90% |

**About a tenth less crafting per second, for four times the tick rate.** A 100k craft goes from
~34s to ~37s and the world runs normally while it happens.

### Why the comparison to AE2 was right

ExtendedAE's Assembler Matrix gives each crafter block a fixed set of threads on a cooldown
(`TileAssemblerMatrixCrafter`: `CraftingThread[] threads`, `MAX_THREAD`, `COOL_TIME`). Its per-tick
cost is proportional to the **number of threads**, never to the number of crafts completed — so a big
job takes *more ticks*, never a longer one. Base AE2 does the same, bounding itself by
`getCoProcessors()`.

RS's engine is iterative (`for (i = 0; i < steps; i++) pattern.step(...)`), so we cannot adopt that
shape without replacing the engine. A budget applies the same idea to the engine we have.

### The control law is asymmetric on purpose

**Back off immediately and proportionally; recover an eighth at a time.** A long tick is the thing
being prevented, so one overshoot corrects on the very next tick rather than decaying towards a
correct value while the world stutters. Recovery is gentle because a structure hovering at the limit
would otherwise visibly pulse.

Proportional control needs no model of what a step costs — just as well, since a step that finds
nothing to do costs almost nothing and one that substitutes a worn tool costs a great deal.

### Nothing happens when nothing is wrong

While ticks fit inside the budget the allowance climbs back to the structure's full rate and stays
there. A small structure, an idle one, or a big one on a server with headroom is **completely
unaffected**. Only a structure that is *currently* overrunning is throttled, and only while it is.

`maxCraftingMillisPerTick`, default **45**, and **0 restores the old behaviour exactly**. First
config this mod has had. `/rsmbac info` gains a budget line, because a throttled structure and a
slow one look identical from in front of it.

### Tested, and break-tested

14 headless checks (`./gradlew budgetCheck`). Deleting the recovery fails exactly the three
assertions about recovering:

```
FAIL  recovers all the way to the full rate when ticks fit
FAIL  and stops there rather than overshooting
FAIL  and stops reporting itself throttled
```

That is the silent failure this needed pinning against — a crafter that backed off and never came
back, on a server that looks perfectly healthy.


## 0.3.0

**Fluid Substitution Patterns work in the multiblock now.**

Reported from in game as *"I can't craft 1000 cakes using RFS"*, and the planner said exactly why:

```
LP planner declined cake: no integer solution --
required with no pattern and none in storage: [minecraft:milk_bucket]
```

The pattern was reaching the node **unresolved**, still asking for a literal bucket.

### The cause is where RFS puts its hook

Refined Fluid Substitution resolves patterns in a mixin on Refined Storage's own
`AutocrafterBlockEntity`: `rfs$updateFluidSubstitutionPatterns` reads *that* block entity's pattern
container and pushes the resolved patterns into its `PatternProviderNetworkNode`.

Our Controller is not an `AutocrafterBlockEntity`. It keeps patterns in Pattern Storage blocks and
pushes them into its own node, so that mixin never runs for us. The two hooks RFS *does* put on
shared classes — `PatternProviderNetworkNodeMixin` and `AbstractNetworkNodeContainerBlockEntityMixin`
— only manage pattern capacity.

Nothing was broken on either side. The integration simply did not exist.

### Fixed by calling RFS's own resolver

No mixin needed — `FluidSubstitutionPatternResolver.resolve(ItemStack, Level)` is `public static`.

The slot layout is **read from the 2.0.0 bytecode rather than invented**: main pattern at its own
container slot, helper patterns packed sequentially from `containerSize` upward, the tail nulled,
and capacity grown to `containerSize * 10` (upstream's `MAX_HELPERS_PER_PATTERN` is 9, plus the
pattern itself). Matching it means a pattern behaves identically in the multiblock and in an
Autocrafter, and that a future RFS change is a diff against something rather than a redesign.

Helpers are deduplicated by id, because upstream derives those deterministically and two slots
substituting the same fluid produce the same helper — registering it twice would be two patterns
making one thing.

### Optional, and proven optional

Every RFS type in the mod is named in `FluidSubstitutionPatterns` and reached only through a
`ModList.isLoaded` gate in `FluidSubstitution`. The split is load-bearing: the JVM resolves a class
when a method referencing it first executes, so a single combined class would fail on its own
availability check.

All 13 gametests pass with RFS absent — the property that matters for everyone not running it.

### Unverified

**The with-RFS path has no automated coverage.** The gametest runtime has no RFS on its classpath,
so `available()` is false there and the integration never executes. This needs confirming in game.

## 0.2.4

**The 0.2.3 grace period gets a test suite, aimed at the bug it could introduce.**

Suppressing `ACTIVE -> INACTIVE` risks a screen that will **never** go dark — worse than the
flicker it replaces, because it lies in the direction that costs a player real time. Nothing pinned
the expiry.

The decision moved into `JoinGrace`: pure arithmetic with time passed in, the same shape as
`RefreshSchedule`, so it needs no level. `joinGraceCheck` adds 12 scenarios and is wired into
`check`.

Four are the expiry itself:

- suppressed one tick before the deadline
- **not** suppressed at the deadline
- never again after it
- an unplug an hour into a session is not a join

Two more pin that **the clock starts at the first call, not at tick zero**. A real save loads at an
arbitrary game time — 3,069,920 in the report that found the original bug — so a window measured
against the level clock would pass every test that starts at zero and never once fire in game.

### Break-tested, not just run green

With the expiry deleted, exactly those four fail and the other eight still pass:

```
FAIL  NOT suppressed at the deadline
FAIL  and never again after it
FAIL  and it still expires
FAIL  an unplug an hour into the session is not a join
4 of 12 scenarios failed
```

A suite that has never been shown to fail has not been shown to test anything.

No behaviour change from 0.2.3.

## 0.2.3

**The stuck screen, found and fixed.** 0.2.2's logging caught it on its first run:

```
active -> inactive (tick 3069920, node active=false, energy       -1/176795 FE)
inactive -> active (tick 3069926, node active=true,  energy MAX_VALUE/176795 FE)
```

`-1` is `energyStored()`'s "there is no network to ask". On world load the block entity ticks
before `joinNetworkIfNeeded` has a network to join, so `hasEnergy()` is false for a few ticks and
the screen is driven to `INACTIVE` and straight back.

Six ticks on the server — and **permanent on the client**. If a client's chunk snapshot lands
inside that window it is told `INACTIVE`; the server returns to `ACTIVE`, sees no further change,
and has nothing left to broadcast. The two never reconcile. That is the report exactly — looks
unpowered, crafts normally — and it is why relogging cleared it.

### The fix

A join grace period. `ACTIVE -> INACTIVE` is suppressed **only** while:

- there is genuinely no network (`energyStored() < 0`), **and**
- it is within 40 ticks of this block entity's first screen update

Bounded hard in both directions on purpose: a screen that will not go dark is the worse bug. A
structure whose cable was pulled while its chunk was unloaded still reports honestly two seconds
after load, and every other transition is untouched.

### The instrumentation stays

It cost one run to find a bug that had survived two reports and a passing gametest. Removing it
would be removing the thing that will settle the next one.


## 0.2.2

**The stuck screen gets instrumented, not guessed at a third time.**

Reported again from in game: the Controller looks unpowered while the structure keeps crafting
normally. That pair cannot happen legitimately, and the reasoning is worth writing down because it
is what narrows the search:

- `PatternProviderNetworkNode.doWork` returns immediately unless `isActive()` — verified against
  the 2.0.9 bytecode. So a structure that is **crafting proves `active=true`**.
- `syncNode` sets that flag from `hasEnergy()`, and `updateScreen` picks the block state from
  `hasEnergy()` a few statements later, in the same method, in the same tick.
- The assets were checked and are complete: all 12 blockstate variants, three models, three
  textures. The model path cannot produce this.

So one of the two server halves is lying, or the client is. Nothing on hand could tell which.

### What was added

`updateScreen` now logs **every** transition — old value, new value, position, game tick, the
node's active flag, and the energy numbers:

```
[rsmbac] controller screen inactive -> active at BlockPos{...} (tick 41203, node active=true, energy 4000/812 FE)
```

`/rsmbac info` gains two lines beside the existing `screen (server)`:

```
  screen (server) inactive
  node (server)   active=true  steps/tick=2048  <-- the node and the screen disagree; the screen is the stale half
  energy (server) 4000 stored / 812 needed
```

How to read the pair:

| screen | node | meaning |
|---|---|---|
| `active` | `active=true` | both server halves right — the **client** never got the update |
| `inactive` | `active=true` | the server is inconsistent; the block state is the stale half |
| no log line all session | — | `updateScreen` is not running, which would explain both symptoms at once |

### Why instrumentation and not a fix

This was reported once before and closed in **0.0.8** on a gametest that passed. A gametest has no
client, so it only ever exercised the half that was already correct — and the report came back.
Shipping a second theory on top of the first is how that repeats.

### One correctness tidy

`hasEnergy` and the new diagnostics read the network's stored energy through a single
`energyStored()` method, so the report cannot drift from the decision it reports on. Behaviour is
unchanged: a missing network reads `-1` and is rejected, exactly as the old `network == null`
branch did.


## 0.2.1

**Pattern search matched the wrong thing entirely.**

It filtered on `stack.getHoverName()` — which is **"Crafting Pattern" for every pattern ever
encoded**. So searching for the thing you wanted to craft found nothing, and searching "pattern"
found everything. Reported from in game: a crafter holding every recipe, and "allthemodium solar
sail package" matching none of them.

It now matches the pattern's **outputs** and its **inputs**, through
`RefinedStorageApi.getPattern(stack, level)` and
`RefinedStorageClientApi.getResourceRendering(...).getDisplayName(...)`. Those are the same two
things Refined Storage's own Autocrafter Manager offers as search modes — and RS never matches the
pattern item's own name in any mode either, which is the tell that it was never the right key.

Inputs come free with outputs and answer a real question: *what in here uses iron ingots?*

### The tooltip was already right

`gui.rsmbac.patterns.search_help` read **"Searches the patterns in this crafter by what they
make."** It had said that since the screen shipped. The help text described the intent and the
code did something else — the third time in this session that a comment promised behaviour the
code never had, after the see-through outline in 0.1.7 and `/rsmc info` in 0.1.13.

Now extended to mention inputs, so it is accurate rather than merely aspirational.

### Not covered by a test, and cannot be

The match needs `RefinedStorageClientApi` for display names, which does not exist on the dedicated
server a gametest runs on. Recorded rather than papered over with an assertion that would pass
whatever the code did.

### On resolving patterns while typing

`getPattern` resolves the recipe, and resolving patterns per frame is exactly what caused the
0.1.6 client hitch — 82.7% of the render thread. This is not that: `layout()` runs on a keystroke
or a scroll, never per frame, and RS caches resolved patterns by UUID so a repeat is a map lookup.
The comment in `patternMatches` says what to do if a very large structure ever feels sluggish
(cache the searchable text per slot) and what not to do (go back to matching the item name).

## 0.2.0

**Renamed: `rsmc` → `rsmbac`, "Refined Storage - Multiblock Autocrafter".**

Refined Storage rebranded crafters to *autocrafters* upstream, and this mod's name should follow.
The **blocks keep their names** — Crafter Controller, Crafter Frame, Crafter Casing — on Wraith's
call; only the mod identity moved.

The Java package went with it: `com.wraithhawit.rsmc` → `com.wraithhawit.rsmbac`, class `RSMC` →
`RSMBAC`, `mod_group_id` updated. Nothing anywhere still says the old name. Leaving the package
behind would have meant `RSMC.MODID = "rsmbac"` reading as a leftover forever, and every new file
inheriting it.

### Minor rather than patch, deviating from the usual rule

The standing rule is patch-per-testable-build, minor only for a milestone. This is neither a
feature nor a milestone, but **every block and item id changed namespace** — a hard break for any
existing world — and `0.1.15` would undersell that to the point of being misleading. Recorded as a
deliberate deviation rather than a slip.

### History is not rewritten

`CHANGELOG.md` and `VERSIONS.txt` entries below this one still say `rsmc`, on purpose. They record
what happened when the mod *was* called that. Renaming them would make the history false — a
0.1.12 entry describing a fix to "rsmbac" would be describing something that did not exist yet.
Living documents (`README.md`, `ATTRIBUTION.md`, `SETUP.md`) were updated; records were not.

### Existing worlds

Lose every block, as with the 0.1.11 CPU rename and for the same reason — a namespace no registry
knows is deleted on load. Accepted: there is no playthrough to protect. The mechanism if it ever
matters is in 0.1.11's entry (`DeferredRegister.addAlias`, blocks *and* items separately).

### One thing the mechanical rename nearly got wrong

The first pass used a careful pattern requiring a letter after `rsmc.`, which silently skipped
`"block.rsmc."` and `"itemGroup.rsmc"` — the quote is not a letter. `assetCheck` caught all eight
missing translation keys immediately.

The fix was to stop being clever: `rsmbac` does not contain the substring `rsmc`, so a blanket
replace is both correct and idempotent. Worth remembering — a rename where the new name contains
the old one is the case that needs care, and this was not it.

## 0.1.14

**Tests for #2 before closing it — and an honest account of what they cannot reach.**

Two new gametests, **13 total**:

- **`theStructureSpeedIsTheSumOfItsCpuTiers`** — a 1x + 4x + 16x interior reports **21**. Three
  tiers rather than one because the sum is the claim, and 21 is distinct from every plausible
  mistake: not the count (3), not the maximum (16), not the first (1).
- **`anUnpoweredStructureReportsZeroSteps`** — `getSteps` goes to zero and `canStep` is false,
  rather than `active` being flipped somewhere the task engine never reads.

`ControllerBlockEntity` now records the `StructureStepBehavior` it sets, since
`PatternProviderNetworkNode.stepBehavior` is private with only a setter.

### The limit, verified rather than assumed

**Deleting the `node.setStepBehavior(...)` call entirely leaves both tests green.** That was
checked, not guessed.

So they prove the *computation* — the sum, the active gating, `canStep`/`getSteps` agreeing — and
not the *handoff*. RS keeps the field private with no getter, and `setAccessible` is refused
across its module, so no test in this mod can read what RS actually holds. The first version of
this was called `theStructureTellsRefinedStorageItsSpeed`, which claimed exactly the thing it
could not show; the name now says what is true.

This is the same failure the project has hit before: a check that confirms our own bookkeeping
instead of the effect. Writing it down because it was caught only by reinstating the bug — the
step that turns a test into evidence.

What covers the handoff is the structure demonstrably crafting at speed in game. That is weaker
than a test and it is what exists.

### Two runs of geometry before it went green

The first attempt read `0 steps/tick` twice — both times because the box had not formed, which is
correctly IDLE. `buildShell` gives a **two-slot** interior, and the interior must be *filled*: a
gap is `NOT_SOLID`. The failure message now reports the shape's `failure()` when the speed is
wrong, so the next person gets told "your geometry is wrong, not the mod" instead of rediscovering
it.

## 0.1.13

**`/rsmc info` was lying about the mod's own state.**

On a formed structure it printed:

> It will not craft yet -- the pattern provider is not implemented (issue #2).

True when it was written. **#2 shipped in v0.0.24** — ninety versions ago — and the line stayed.
That is worse than printing nothing: a diagnostic command is the one place a player trusts, and
this one sent them looking for an unfinished feature when the real answer was a missing cable or
an unpowered network.

Replaced with what is actually knowable:

- the structure's **energy draw**, and
- its **real state**. `ACTIVE` says it is running; `INACTIVE` names the two things that stop it
  (no network, not enough energy); `UNFORMED` admits the Controller has not caught up yet.

That last case is deliberate rather than defensive. The command derives the shape here and now,
while the Controller updates on its refresh schedule and joins the network a tick later, so the
two genuinely can disagree for a moment. Saying "try again in a moment" is more honest than
pretending the block already agrees with a shape computed microseconds ago.

### Two more stale pointers, same class

The placeholder textures were said to be "tracked by issue #1" in both `PLACEHOLDERS.md` and the
README. **#1 closed at v0.0.1** when the blocks shipped; textures were split out to **#7** at the
time and neither file was updated.

Worth noting the pattern rather than just the fix: every one of these was a claim about the
project written in a file that has no reason to be re-read once it is correct. A comment that
describes code is checked whenever the code changes. A comment that describes *the roadmap* is
checked never.

## 0.1.12

**An unformed Crafter Controller could not be broken, and nothing could be placed beside it.**

Reported in game as a toast: *"No permission — You are not allowed to break the Crafter
Controller."* That is **Refined Storage's** message, not rsmc's and not vanilla's, which is what
made it worth tracing rather than guessing at.

### What was actually happening

RS registers a global `BlockEvent.BreakEvent` handler that runs over **any** position exposing a
network-node capability — which rsmc's Controller does. It asks the provider for permission, and
that lands in:

```java
Network network = node.getNetwork();
return network == null ? false : isAllowed(player, permission, network);
```

**No network means denied**, unconditionally. There is no owner, no team and nothing to protect,
and the answer is still no.

rsmc initialised its container in exactly one place — `ensureCapacity` — which `syncNode` only
reached *after* its `if (!result.formed()) return;` early exit. So an unformed Controller never
joined a network, and RS refused every build action on it.

`canPlaceNetworkNode` checks all six neighbours of anything being placed in the same way, so it
was a deadlock: the structure could be neither **finished** nor **removed**. Wraith hit it because
the 0.1.11 CPU rename unformed an existing crafter.

### The fix, and why not the other one

Wraith asked whether security could apply only once the structure is formed. It could — but the
**Frame and Casing blocks around it are already always-protected**: `ShellBlockEntity.clearRemoved`
initialises unconditionally, which is exactly why they were never affected and why the Controller
being different went unnoticed. Exempting only the Controller would have made it the odd one out
inside its own structure, and would not have lifted the deadlock for anyone who really did have a
Security Manager — the shell blocks would still refuse.

So the Controller now does what the blocks around it have always done: **joins on placement rather
than on forming**, at zero pattern capacity with an IDLE step behaviour. That is also just more
correct. The Controller is the structure's network face from the moment it is placed; whether the
box around it is finished is a question about crafting, not connectivity.

**Only on the unformed path.** Joining early on an already-formed structure made it join at
capacity zero and then immediately rebuild to resize, which delayed activation by a tick — caught
by `apoweredstructuregoesactive`. A formed structure still joins once, at its real capacity.

### Two things the gametests caught on the way

The first attempt built a *fresh* container provider instead of reusing the one the capability had
already handed to Refined Storage. RS then held a container from the old provider while removal
offered the new one, and crashed on the way out: *"The removed container should be present in the
removed entries, but isn't"* — the exact failure the `joinedNetwork` field was written to prevent.

The second attempt was the activation delay above. Neither would have been visible from a build or
a headless suite.

New gametest, `anUnformedControllerIsStillBreakable` — **11 total**. It asserts on the network,
which is the condition RS actually tests, rather than driving a fake player through a break, which
would be testing RS. Frame and Casing are checked alongside as the control, since they always
passed. Confirmed to fail with the fix removed.

## 0.1.11

**Four changes from playing with 0.1.10.**

### Casing and Frame no longer look alike in the recipe book

They were `ICI/CMC/ICI` and `CCC/CMC/CCC` — one ingredient apart, in a corner-vs-edge arrangement
nobody is going to hold in their head. The Casing now takes **basic processors** in the top and
bottom centre:

```
CPC        C = quartz enriched copper
CMC        P = refinedstorage:basic_processor
CPC        M = refinedstorage:machine_casing
```

Two distinct shapes, and the processors give the wall block a reason to be more than "the frame
without corners".

### The CPU tiers are 1x / 4x / 16x / 64x

`K` was borrowed from Refined Storage's storage ladder on the theory that a player already reads
it as a four-step ×4 progression. It also reads as **capacity**, because that is what K means on
every other block wearing it — and these do not store anything. A 64K CPU is not 64,000 of
something; it is 64 steps per tick. The `x` says the one true thing about it.

The rung ratio is unchanged and the recipes still ladder like RS's storage parts. Only the label
moved.

### Existing worlds do NOT survive the rename, deliberately

A renamed block id makes Minecraft delete the block: it finds something in the chunk no registry
knows and drops it. Every CPU in an existing crafter becomes air, and because the interior is
sealed, nobody watches it happen.

That is normally worth a registry alias, and one was written and working before Wraith pointed
out there is no playthrough to protect — the test world is disposable and cheating blocks back in
is a ten-second job. So it was removed rather than carried: seventy lines of machinery guarding a
failure nobody will experience is a cost with no matching benefit, in a codebase young enough
that every piece should still be earning its keep.

Recorded for whenever it *does* matter: `MissingMappingsEvent` is what a 1.20 mod would use and
**does not exist in NeoForge 1.21** — it was removed. `DeferredRegister.addAlias(old, new)` is
the replacement, and it must be applied to the **block and item registries separately**, since
aliasing only the block still loses every copy sitting in a chest or a Pattern Storage.

### CPU recipes: quartz enriched iron moved to the bottom, redstone became a crafter

```
PSP        P = basic → improved → advanced processor
SCS        S = 3× the tier below
PEP        C = minecraft:crafter,  E = quartz enriched iron
```

Every tier now consumes a vanilla crafter, which reads better than redstone dust for a block
whose whole job is crafting — and matches the 1x CPU, which already used one.

### One near-miss worth recording

The rename was done as `cpu_1k` → `cpu_1x`, never bare `1k` → `1x`. A blanket replace would have
rewritten `refinedstorage:1k_storage_part` in the Pattern Storage recipe into an item that does
not exist — and per 0.1.10, that failure is silent: the recipe is dropped at datapack load and the
block simply cannot be made. `recipeCheck` would have caught it, which is the second time in two
versions that test has earned its place.

## 0.1.10

**#5: every block is craftable.**

Frame and Casing as proposed — quartz enriched iron and copper around a machine casing, **yield
1**, which is the entry cost Wraith already confirmed is deliberate and which is not re-litigated
here. 1K CPU is Reborn Storage's recipe with `minecraft:crafting_table` swapped for
`minecraft:crafter`. Pattern Storage is Reborn's as-is.

### The CPU ladder mirrors RS exactly

Refined Storage's storage parts share one shape from 4k up, each consuming **three** of the tier
below plus four processors of the matching grade:

```
PEP     P = basic → improved → advanced processor
SRS     S = 3× the previous tier
PSP     E = quartz enriched iron,  R = redstone dust
```

The CPUs now use that shape and that ratio. The alternative was 4×, matching the 1/4/16/64 step
weights so material scaled exactly with throughput and tiering up bought only compactness. 3× was
chosen: it makes a 64K about 2.4× more material-efficient than building wide, so higher tiers are
a genuine reward, and anyone who has laddered 1k→64k storage parts already knows the recipe
without reading it.

### The Controller had to be invented

It was not in the proposal. It is a Casing — the block it replaces on a wall — with
`refinedstorage:network_card` set in its face, which is literally the item that carries a network
connection in RS, plus advanced processors behind it.

### What the entry machine actually costs

Worth stating, because it is higher than issue #5's table suggests. That table counted 34 machine
casings for the smallest 3×3×4 (24 frames + 10 casings), but **the CPU and Pattern Storage
recipes each consume 4 frames of their own**, so the real floor is ~42 machine casings — around
340 quartz enriched iron, or roughly 255 iron and 85 quartz before anything else. Still the
intended shape (entry cost dominated by frames, top end by casing and CPUs), just steeper at the
bottom than the issue's arithmetic implied.

### recipeCheck

New, **48 assertions**, wired into `build`. It verifies every ingredient id against the **real
Refined Storage jar** in `libs/`, because a typo'd item id does not crash and is not a compile
error: Minecraft logs one line at datapack load, drops the recipe, and the only symptom is a block
nobody can craft — found by a player, in a world, after shipping. Same class of silent failure
`assetCheck` exists for.

Confirmed to have teeth by typoing `network_card` into `netwrok_card`. It also rejects orphan
recipes for blocks that no longer exist, and any ingredient from a mod that is not Refined Storage
or vanilla, since rsmc depends on RS and nothing else.

The RS half is **skipped rather than failed** when `libs/` is empty, so a fresh clone still passes
`build`.

### Still open on #5

Whether the tier weights are right *now that costs exist* is a play-test question, not a
code one. The numbers to watch: a 3×3×4 with one 1K CPU is 1 step/tick against a bare
autocrafter's 0.1, and a 16³ packed with 64K CPUs is far past anything RS can reach.

## 0.1.9

**#3's mechanism half: the Controller stops recomputing a structure that has not changed.**

`refreshStateOccasionally` ran a full `MultiblockShape.find` — a flood fill and a box walk over up
to 4096 positions — **every 20 ticks, forever, whether or not anything had moved**. Measured in a
survival world at **0.19 ms/tick** for one block, which is the cost of a machine doing nothing.

Two pieces replace it:

- **`StructureChanges`** — one global counter, bumped from every structure block's `onPlace` and
  `onRemove`. Hooked there rather than on a player-facing event because those fire for *every*
  cause: pistons, commands, other mods, world edit. A box broken by a piston is exactly what a
  player-event hook would miss.
- **`RefreshSchedule`** — debounces five ticks after the last change. Placing a 16³ by hand is
  thousands of block updates and a construction stick does it in one gesture; the window restarts
  on every further change, so a burst costs one scan at the end of it rather than one per block.

**Idle cost drops tenfold, and ordinary changes are noticed *faster*** — a quarter second instead
of up to a full one.

### Why the safety scan is not optional

Change-driven alone is not sound. The counter only sees *rsmc* blocks, and a structure can be
broken by something it never hears about — another mod placing a block inside the box, a fill
command, anything exotic. Rare is not never, and a machine silently stuck in a wrong state is a
bug report nobody can reproduce.

So a scan still happens if none has for ten seconds. That is the trade: an order of magnitude less
idle work, in exchange for worst-case staleness on an exotic change going from one second to ten.

### This does not reintroduce the state machine

The design rule from #3 is that rsmc keeps **no belief about the structure**, because Reborn
Storage's remembered assembly state can drift from the world and it holds the patterns. Nothing
here remembers a structure. `StructureChanges` is a single number saying "something, somewhere,
moved" — an invalidation hint. Being wrong about it costs a redundant scan or a slightly late one,
never a wrong answer, because the answer still comes from `MultiblockShape.find` reading the world.

### The tests found a real bug immediately

New `refreshCheck` — **15 assertions**, wired into `build`. On its first run, five failed:
`lastScan` was seeded to `Long.MIN_VALUE`, and `now - Long.MIN_VALUE` **overflows** to a negative
number, so "overdue" was never true and a freshly loaded Controller would have sat there never
deriving its structure at all. It looked obviously correct. It is a boolean flag now.

Also confirmed to have teeth from the other direction: reinstating an always-scan poll fails 8 of
the 15.

## 0.1.8

**Two fixes to 0.1.7, both found by using it.**

### The outline was not see-through

0.1.7's class comment said the highlight was drawn "deliberately without depth testing, so the
outline is visible through the structure's own walls". It was not. `RenderType.lines()` is
depth-tested, and handing geometry to a `MultiBufferSource` means the render type re-applies its
own GL state at `endBatch` — so any `disableDepthTest()` beforehand is overwritten a moment later.

The comment described the intent and the code did the opposite, which is worse than either alone:
it reads as verified. The offending block is very often *inside* the box, which is exactly the
case the highlight exists for, and exactly the case that did not work.

Building a no-depth `RenderType` needs `RenderType.create` plus half of `RenderStateShard`, all
protected — a pile of access transformers for one outline. So the lines state is set up, depth
testing is disabled **after** that setup, and the box is drawn immediately rather than queued.

### The message ate the block placement

The unformed path returned `InteractionResult.CONSUME`, which consumes the whole interaction —
including the block placement that came with it. So right-clicking a structure block to place
another one against it silently did nothing, precisely when a player is placing the most blocks.

It returns `PASS` now. An unformed structure has no screen to open and nothing to protect, so the
interaction should carry on to whatever the held item wanted to do.

That makes one right-click both place a block and report the failure, and placing a wall by hand
is a right-click per block — so the message is rate-limited to **once a second per player**.
Right-clicking the **Controller** always speaks, because that is a deliberate question rather
than a side effect of building. The highlight is never rate-limited: it is aimed, and it replaces
itself rather than accumulating.

## 0.1.7

**#3's player-facing half: showing which block is wrong instead of describing it.**

Right-clicking the **Controller** of an unformed structure now draws a red outline around the
offending position for fifteen seconds. Every other block in the structure keeps explaining in
chat, as it already did.

The split is Wraith's, and it is better than what this was going to be. A coordinate is a poor
answer when you are standing inside a 16³ box — reading three numbers and then finding that
position by eye is exactly the friction the message was meant to remove. But a highlight on
*every* block would fire constantly while building, so: the Controller is the block you
deliberately placed to be the machine's face, and it is the one that answers "which block is
wrong?".

The outline is drawn at `AFTER_TRANSLUCENT_BLOCKS` and deliberately **without depth testing**, so
it is visible through the structure's own walls. Someone asking which block is wrong is usually
outside a box whose bad position is on the far side; an outline they cannot see through the
machine answers nothing.

### Nothing pops up while building

Surfacing is entirely **interaction-driven** — there is no message on placement at all. A
construction stick putting down hundreds of blocks stays silent, which is what Wraith asked for
and which sidesteps the debounce problem the issue anticipated rather than solving it.

### The chat message now says what the position needed

`WRONG_BLOCK` used to read "wrong block for that position", which names the problem and withholds
the answer. `Result.expected` has carried the required `Role` all along and nothing used it:

```
Not formed: wrong block for that position -- it needs a Casing, or the Controller
  at 144 175 142  (right-click the Controller to highlight it)
```

And the flush-neighbour case gets its own line, because it is the one that reads like a bug:

```
  If two crafters are touching, they count as one shape. Leave a gap between them.
```

That rule is deliberate — a box gives every failure a coordinate where a blob cannot — so the
thing that makes it survivable is saying it out loud at the moment it bites.

### First packet in the mod

`HighlightBlockPayload`, registered `optional()` so a client without rsmc can still connect;
everything real is server-authoritative and the highlight is a convenience.

Its handler is held in `ClientHighlightHandler` as a swappable field rather than named directly
from `RsmcPayloads`. A client class named inside the registration lambda — even inside a lambda —
lands in that class's constant pool and crashes a dedicated server at class load: a failure that
never appears in single-player and always appears for the first person to run a server.

## 0.1.6

**The client hitch was 82.7% of the render thread, and it was mine.**

0.0.19 backed the client menu with Refined Storage's `PatternInventory` so the client would refuse
a non-pattern exactly as the server does, instead of predicting a shift-clicked cobblestone into a
slot and having it bounce. Right instinct, wrong implementation: RS's filter is
`PatternProviderItem.isValid`, which resolves the pattern's **recipe** -- a full
`RecipeManager.getRecipeFor` scan across every recipe in the pack.

Something asks a menu's container whether an item fits on every frame, so that scan ran
continuously while the screen was open.

The client now asks the cheap half of the same question -- is it a pattern item at all -- which is
an `instanceof`, and rejects everything a player will realistically try. **The server still runs
the full check and is still the authority**, so nothing invalid can actually get in.

The one thing this predicts wrongly is an *unencoded* pattern: the client lets it move and the
server puts it back. A corrected prediction, not a lost item, and a fair price for not scanning
every recipe in the game twenty times a second.

### Four server profiles before anyone looked at the client

The hitch was reported as client-side from the start. It was chased through the Step Requester,
pattern plan copying, and two rstweaks changes first, because an early client profile showed the
render thread 65.6% parked -- genuinely blocked on an overloaded server at the time. Once the
server was fixed the parking stayed (it is ordinary frame pacing) and the real work underneath it
was visible.

**Read a parked render thread as "blocked" only when the server is actually busy.** Otherwise it is
just a client waiting for its next frame, and the interesting frames are the small ones.

## 0.1.5

**Patterns are handed to the network a few at a time**, instead of the whole backlog in one tick.

`setPattern` is far more than a store. It calls remove and then add on the network's autocrafting
component, and `add` ends with
`patternListeners.forEach(listener -> listener.onAdded(pattern))` -- Refined Storage keeps **four**
calculator listeners on that path, so one pattern means four notifications and whatever
recalculation each of them decides to do.

Draining every dirty slot in one refresh therefore landed the entire cost of a shift-click in a
single tick. Eight per refresh fills a storage block in under seven seconds -- faster than anyone
fills one by hand -- and never lands the listener storm at once.

### What the profiles say after rstweaks 0.2.109

| | worst | now |
|---|---|---|
| `CraftingTree.calculate` | 96.2% | 25.0% |
| `MutablePatternPlan.copy` (self) | 26.2% | absent from the top 12 |
| `MutableTaskPlan.copy` -> `MutablePatternPlan.copy` | -- | 0.70% |

**And the client lag was never client lag.** The render thread is 65.6% `Unsafe.park` -- blocked
waiting on the integrated server. Worth knowing before reaching for `/sparkc`: on a single-player
world a client freeze is usually a server freeze seen from the other side.

## 0.1.4

**Slot lookup is O(1).** `StructurePatterns.getItem` appeared at 2.90% of the server thread in a
profile taken with the pattern screen open -- up from 0.19% in one taken with it closed.

The menu calls `getItem` on every slot every tick while a screen is open, and each call did
**two** linear walks over the storage blocks to work out which one owned the slot. Fifty-four
slots per storage, twenty times a second.

The mapping is now built once, in the constructor, as two arrays. One pass to build, an array read
per lookup after that.

### What the three profiles have shown, in order

| | profile 1 | profile 2 | profile 3 |
|---|---|---|---|
| `canPlaceItem` | **16.3%** | 0.13% | -- |
| Step Requester | 22.8% | **96.2%** | 26.5% |
| `MutablePatternPlan.copy` self | 6.1% | 26.2% | 6.9% |
| `getItem` | 0.19% | -- | **2.90%** |

Each profile has found a different real cost, and only the first two were ours. The Step Requester
figure moving from 96% to 26% between profiles suggests a large part of that spike depends on what
is on the network rather than on Step Crafter alone -- a structure full of patterns is more
branches for RS's crafting calculator to explore on *every* craft, not only ours.

## 0.1.3

**`/rsmc info` now prints the mod version first**, on every path including the failures.

Asked for while chasing a lag spike, and it is the right instinct: a result that cannot be tied to
a build is not evidence. rstweaks learned this the expensive way, mistaking a report from a jar
three versions old for a confirmation.

It also prints **how many patterns the structure holds**, used of capacity. That number is not
trivia: every pattern on a network is another branch Refined Storage's crafting calculator may
explore, on any craft, not only ours. A structure full of patterns makes planning more expensive
for the whole network -- which is exactly the shape of the problem the profiles are showing.

## 0.1.2

**`StructurePatterns.canPlaceItem` was 16.3% of the server thread.** Found in Wraith's first spark
profile, and it is the largest single cost the mod has had.

`ItemHandlerHelper.insertItem` walks **every slot** looking for one that will take the item,
calling `canPlaceItem` on each. The filter behind ours is RS's `PatternProviderItem.isValid`,
which parses the pattern. So one shift-click into a 54-slot structure validated the same pattern
54 times, and more storage blocks multiplied it again.

The slot cannot change the answer -- `FilteredContainer.canPlaceItem` ignores it and tests the
stack alone -- so the result is now remembered for as long as the same stack keeps being offered,
which is exactly the length of one insert.

Compared **by identity**, deliberately: `ItemStack` has no meaningful `equals`, so a value
comparison is not on offer, and identity is what is wanted anyway. The guarantee being relied on
is that `insertItem` passes the same instance down its loop; any other instance re-checks.

### What else the profile said

Our per-second refresh -- the thing predicted to dominate -- is **0.18%**, and
`MultiblockShape.find` inside it is 0.15%. The prediction was wrong, and wrong in a useful
direction: the O(volume) scan #3 exists to remove is not currently worth removing.

The largest cost on that server is not this mod at all: **22.8% is Step Crafter's step requester**
starting tasks, through RS's crafting calculator, with `MutablePatternPlan.copy` alone at 6.1%
self time.

Worth recording as a method note: the guess was reasonable and measurement disagreed within one
profile. It would have been quicker to ask for one earlier.

## 0.1.1

**The multi-second freeze while shift-clicking patterns in.**

`PatternProviderNetworkNode.setPattern` is not a store. It tells the autocrafting component to
remove the old pattern and add the new one, which invalidates Refined Storage's crafting indexes
-- so re-pushing every slot because one changed redid that work for the entire structure. Once per
shift-click, and a shift-click can move a lot of patterns.

The old guard was a version *sum* across the storage blocks: enough to tell that something had
changed, useless for telling **what**. It now tracks dirty slots per block as a `BitSet`, and the
Controller pushes exactly those. Putting one pattern in costs one `setPattern`, not fifty-four.

The offsets live in `StructurePatterns` because that is the only thing that knows them -- a storage
block knows its own slot 0 but not that it is the structure's slot 54. Draining rather than
reading is deliberate too: a separate clear step is a step an early return can skip.

> **On the patterns that went missing:** the likely cause is the 78 -> 54 nerf in 0.0.25. Blocks
> saved at 78 slots keep patterns in slots 54-77 that the smaller inventory has nowhere to put, and
> they are dropped on load. That was flagged when the nerf shipped, and it only bites once, on a
> world that predates it. If patterns vanish again in a world created after 0.0.25, that is a
> different and much more serious bug -- worth saying so it is not written off as the same thing.

## 0.1.0 -- it crafts

**The minor digit, because the crafter crafts.** That was the milestone named for `0.1.0` when the
versioning rule was written, and it has been reached: patterns go in, appear in the Refined
Storage system, and craft.

**One optimisation before performance testing, so the numbers mean something.** The Controller
found the structure and then called `StructurePatterns.of`, which found it again -- so the
once-a-second refresh scanned the box **twice**, up to 4,096 positions each time, every one of
them a chunk lookup as well as a block read. It now hands the result it already has along.

### Where the remaining cost is, stated before measuring it

Per formed structure, per second: one `MultiblockShape.find` over the whole volume, plus one
`getBlockEntity` per interior position. For a 16x16x16 that is 4,096 block reads and 2,744 block
entity lookups. Every craft step itself is a normal RS pattern provider tick and costs what an
autocrafter costs.

That refresh is the poll #3 exists to remove, and it is O(volume) -- so it should show up in a
profile as `refreshStateOccasionally`, growing with structure size and with the number of
structures, not with how much crafting is happening. If a profile shows something else on top,
that is the more interesting result.

## 0.0.25

**Pattern Storage nerfed from 78 patterns to 54.** Wraith's call.

54 also happens to be the better number for the screen: it is six full rows of nine, so one
storage block's slots fill the grid exactly, where 78 left a ragged part-row at every block
boundary. Still six times a stock autocrafter's nine.

One constant, and everything follows from it -- the pattern inventory size, the menu, the screen,
the node's capacity and the tests all read `StructurePower.PATTERNS_PER_STORAGE` rather than
carrying their own copy.

## 0.0.24

**The stall was not expected -- nothing was ever asking the node to take a step.**

Refined Storage does not drive a pattern provider from the network. The provider's own block
entity is ticked and calls `doWork()`, which steps its tasks -- `NetworkNodeBlockEntityTicker`
does exactly this for an autocrafter, every tick. Our ticker only refreshed the screen, once a
second, and never called `doWork()` at all.

So the node joined the network, accepted patterns, reported its speed, showed up in the crafting
preview, and then every craft stalled forever. **Everything looked correct except that nothing
happened** -- which is exactly the failure that gets mistaken for "I must be missing ingredients".

`tickNode()` now runs every tick with no throttling, alongside the once-a-second structure
refresh. Two jobs at two rates, for two different reasons: stepping is the crafting itself and
must be immediate, while re-reading the structure is expensive and only decides which of three
pictures the screen shows.

## 0.0.23

**Copied the Autocrafter Manager properly instead of imitating it piece by piece** -- and the very
first thing that fell out was the shift-click bug.

**Patterns could not be put in because the server menu had no player inventory slots at all.**
`AutocrafterManagerContainerMenu` adds them in its **constructor** and again in
`initializeGroups`; mine only added them in `resized()`, which is called by the screen and
therefore **only ever runs on the client**. So the client had 36 more slots than the server, every
index a click sent referred to something else, and shift-click silently did nothing.

Slots are now built in the constructor and rebuilt on resize, exactly as RS does it. Nothing about
that is obvious from the outside -- it is only obvious from their constructor.

**The scrollbar had no background because the window was 17px too narrow.** RS uses
`imageWidth = 193`, not 176: the extra width *is* the scrollbar track, and the texture already
contains it. Since the texture is theirs unmodified, this was never a number to choose.

**The title is a `TextMarquee(title, 70)`**, which is why RS's own long titles scroll rather than
run under the search field. "MultiBlock Crafter" is wider than the gap, so it now scrolls.

Three symptoms, one cause: reimplementing what the manager already does. That is now five rounds
of it, and the wholesale copy found in one pass what piecemeal porting had missed each time.

> **No, you do not need to rebuild the structure.** Nothing about the shift-click failure was to do
> with the blocks -- the menu was wrong on the server, whatever the structure had been built with.

## 0.0.22

**The slots are RS's slot sprite now**, not two rectangles drawn by hand -- which is where the
hard black grid lines came from. A Minecraft slot is a bevelled sprite; a border drawn with
`graphics.fill` looks like a spreadsheet.

`graphics.blitSprite(Sprites.SLOT, x, y, 18, 18)` -- the same call
`AutocrafterManagerScreen.renderGroup` makes. Found by actually reading how the manager draws its
grid instead of assuming the row texture carried it: the rows are plain, and RS blits a slot
sprite per slot.

Which is the standing instruction again, and the fifth time it has been the answer: **look for the
RS class first.** Every hand-rolled piece of this screen has now been replaced by the RS one it
was imitating -- the base screen, the search field, the search icon, the inventory layout,
shift-click, the pattern output rendering, and now the slot.

## 0.0.21

**0.0.20 crashed the server.** It shipped with a failing gametest because the command that built and
installed it did not stop on the failure. That is fixed here, and the sequence is worth recording
because three separate theories were wrong before the real one.

**A container cannot be removed while its block still stands.** `NetworkBuilderImpl.remove` walks
the network from a neighbouring container and requires the removed one to be *absent* from that
rescan -- but the capability at our position keeps answering as long as the block entity is there.
RS finds it, fails its own validation, and throws. It is not about initialisation order, and not
about RS deferring network changes to its task queue; both were checked and neither was it.

So a node whose size must change is handled by **dropping and rebuilding the block entity** on the
next tick. With the block entity gone the capability answers nothing, which is exactly the state
RS expects during a removal. Deferred rather than inline because this runs from inside the block
entity tick.

**Nothing is lost in that rebuild**, and that is the design paying for itself: capacity, patterns
and speed are all derived from the world, and the patterns live in the Pattern Storage blocks.
There is nothing on the controller worth keeping.

Two further crashes fell out of the fix:

- **Writing patterns past the node's size.** The node is still the old size until the rebuild
  lands, so the push is now bounded by what the node actually has.
- **An endless rebuild loop.** The block entity joined the network before the structure had been
  read, so it joined at size zero, found the real size a tick later, rebuilt -- into another
  size-zero node. It showed up as a structure that never powered on. It now joins on the first
  refresh, once the size is known; an unformed structure is not on the network at all, which is
  the more honest answer anyway.

## 0.0.20

**The pattern provider node.** (#2, the last step.) The Controller now hosts a real
`PatternProviderNetworkNode`, fed the structure's patterns, its speed and its energy draw -- which
is everything Refined Storage needs to craft through it.

- **Speed** is `StructureStepBehavior`: N steps every tick, N being the summed CPU tier weight.
- **Capacity** rebuilds the node when it changes, because `PatternProviderNetworkNode` fixes its
  slot count at construction. Nothing is lost in the swap -- the patterns are in the Pattern
  Storage blocks, not on the node, and get pushed straight back into the new one. Had they lived
  on the node this would be a migration with somewhere to drop them.
- **Patterns** are pushed only when they change, guarded by a version sum across the storage
  blocks. Turning an item into a `Pattern` parses it, and doing that for hundreds of slots once a
  second to usually learn nothing is real work for no result.
- **A broken structure crafts nothing** rather than crafting slowly or continuing with whatever it
  was last told.

### And a probe, because reasoning was not converging

Shift-clicking real patterns in stopped working after 0.0.18 moved shift-click onto RS's
`TransferManager`. The difference is which question gets asked: the old hand-rolled path went
through `Slot.mayPlace`, which `PatternSlot` implements; `TransferManager` goes through
`Container.canPlaceItem` on our own `StructurePatterns`.

That is a testable predicate, except for one thing -- **an encoded pattern cannot be conjured in a
gametest**, and a blank pattern is refused by RS's filter anyway, so a test can only prove the
negative case. So `/rsmc info` now reports what the structure says about the item in your hand,
and distinguishes "not a pattern" from "a pattern item, but not an encoded one", which look
identical from the outside.

## 0.0.19

**Shift-clicking a non-pattern into the crafter looked like it worked.** It never actually did --
the server refused it every time -- but the client predicted it in and only a correction took it
back out.

The client menu was backed by a plain `SimpleContainer`, which accepts anything. It is now a
`PatternInventory` of the same size, so the client filters with RS's own
`PatternProviderItem.isValid` and the prediction matches the answer. More RS reuse, and it removes
a class of bug rather than one instance: any future slot restriction is now enforced identically
on both sides because it is literally the same container type.

**The test that found this was wrong in an interesting way.** It asserted a blank pattern item
would be accepted -- and it is not. RS's filter wants an *encoded* pattern, not merely the right
item, so an unstamped pattern is refused like any other junk. That is now asserted rather than
assumed: it is the difference between "only patterns fit" and "only patterns that actually make
something fit".

Cobblestone was correctly refused all along, including through the two-storage-block index
arithmetic, which is what narrowed this to the client in one step.

## 0.0.18

**Three more things RS already did, deleted from here.** Prompted by asking whether the Autocrafter
Manager could simply be copied wholesale -- the honest answer being that most of what I had written
by hand was already sitting in the base class.

| was | is |
|---|---|
| four rows of inventory positioned by hand, with a hotbar-gap constant | `addPlayerInventory(inventory, x, y)` |
| `quickMoveStack` hand-rolled with `moveItemStackTo` and index ranges | `transferManager.addBiTransfer(playerInventory, patterns)` |
| a `playerSlots` list kept only to reposition them | gone -- the helper owns them |

The shift-click case is the one worth noting. `AbstractBaseContainerMenu.quickMoveStack` already
delegates to a `TransferManager`; a menu just declares what moves where. One line replaces twenty,
and it is the same code path every other RS screen uses -- so shift-clicking a pattern behaves
exactly as it does in an Autocrafter.

### On copying the manager wholesale

It is ~550 lines of menu and screen plus ~200 of supporting types, and it is structured around
**groups**: `AutocrafterManagerData` is a list of named groups of slot counts, and
`initializeGroups` lays them out top to bottom.

That maps onto this mod almost exactly -- **one group per Pattern Storage block** instead of one
per autocrafter -- and would bring named headers per storage block for free. What would not carry
over is the network-wide machinery: view types, the visible-to-the-manager flag, and search modes
tied to autocrafter names.

Worth doing, but after the crafter actually crafts. Recorded on #4.

## 0.0.17

**Patterns render as what they make**, not as a pattern icon.

RS already had the answer and it is one interface. `PatternRendering` asks the open screen -- if it
is a `PatternOutputRenderingScreen` -- whether a given stack should draw as its output; the
Autocrafter Manager, the Autocrafter and the Pattern Grid all implement it. So does this now.

**`containsPattern` is copied from RS reference-equality and all**, which looks like a bug and is
not: it identifies the one stack instance being drawn, so a pattern in a structure slot renders as
its output while the very same pattern sitting in the player's inventory below still renders as a
pattern. Comparing by value would turn the inventory into outputs too.

Also lifted `renderSlotContents` and added RS's `SearchIconWidget`. The slot rendering matters
more than it looks: the base screen scissors the row area and draws slots outside it, so without
redrawing them the contents of a stretched, scrolled list land in the wrong place. The pose
translate is theirs too.

### The standing instruction

Wraith: use as many RS classes as possible. Reimplementing what RS already solves has now cost
four bugs across two versions -- the blank panel, the floating inventory, the dead scrollbar, and
pattern icons -- every one of them a behaviour their code already had. **Look for the RS class
first.** Copy it if it is not public. Only write something new when RS genuinely does not do it.

## 0.0.16

**Four bugs from the first look at the real screen**, all of them from inheriting RS's stretching
screen without inheriting the jobs that come with it.

**Player inventory floated in the middle of the pattern area.** 0.0.15 left `resized()` empty,
reasoning that the screen owns layout. That is true of the pattern slots -- the screen moves those
to scroll and filter -- and exactly wrong for the player's inventory. A stretching screen has no
fixed height, so slots positioned at construction land wherever the window happened to be that
size, and `resized()` is the only notification that it changed. It now places them properly, with
the hotbar in its gap.

**The pattern area was blank.** RS's row texture is plain -- the Autocrafter Manager's list really
is empty grey until it has autocrafters, and it paints a well per slot as it draws each group. So
inheriting their texture means inheriting the job of drawing slots. `renderRows` now draws a well
behind every visible slot, taken from the slots themselves rather than a fixed grid, so a filtered
half-row shows the wells it has and no more.

**The scrollbar moved and nothing happened.** Setup was in `init()`, which runs before
`AbstractStretchingScreen` has worked out the row count, sized the window or built the scrollbar.
Moved to `init(int rows)`, which is called with the row count once all of that exists.

**The title is "MultiBlock Crafter"** rather than "Crafter Patterns".

The common thread: `AbstractStretchingScreen` is not a base class you extend and fill in the
blanks of. It hands out responsibilities -- position the inventory, draw the slots, lay out after
init -- and quietly renders something plausible-looking when you decline them.

## 0.0.15

**The pattern screen is now Refined Storage's stretching screen, not an imitation of it.**

0.0.14 drew its own flat panels because coupling to RS's GUI internals looked like a risk worth
avoiding. Checking what other addons actually do settled that: **Step Crafter** -- same author as
Cable Tiers -- extends `AbstractBaseScreen`, `AbstractBaseContainerMenu`, `AbstractBaseBlock` and
`AbstractBaseNetworkNodeContainerBlockEntity`, and mixins into `AbstractGridScreen`. Deep coupling
is simply how RS addons are written, and breaking on an RS update is the accepted cost of looking
and behaving like part of the mod you are adding to.

So the menu extends `AbstractBaseContainerMenu` and implements `ScreenSizeListener`, and the screen
extends `AbstractStretchingScreen` with RS's `SearchFieldWidget`. That brings the window that
stretches to your screen height, the real scrollbar, and the same chrome as every other RS screen.

The texture is RS's `autocrafter_manager.png` unmodified, and the magic numbers around it are
theirs too -- row bands at v=19/37/55, bottom at v=73 for 99px. Those are not numbers to pick,
they are numbers to match, which is exactly why the texture is worth keeping unedited.

`resized` is deliberately empty: the screen owns layout, and re-laying out from the menu would be a
second thing moving slots. RS's own menus use it because their layout lives in the menu; ours
does not.

## 0.0.14

**Right-clicking any block in the structure opens the pattern screen.** Search field at the top,
every pattern slot the structure has, scrolling.

Frame, Casing, Controller, CPU and Pattern Storage all behave identically -- the whole box is one
machine, and asking which block is the "real" one is friction with no upside. Shared from one
place rather than repeated on five blocks, because five copies of an interaction is five chances
for one to drift.

**A block that is not part of a structure does not open an empty window.** An empty window is the
least informative thing it could do: it looks like a bug and hides the real answer. It reports the
failure and the exact position in chat instead, in the same words `/rsmc info` uses, from the same
`MultiblockShape.find` call.

### Scrolling and searching are one operation

Both move slots rather than rebuilding the menu. `layout()` decides which slots are visible --
filtered by the search text, then offset by the scroll row -- and puts them where they go;
everything else goes off-screen where it cannot be clicked or drawn. One method moves slots, so
there is one answer to "why is this slot here".

That works because **slot positions are client-side only**: a click travels as a slot index, never
a coordinate. The server never has to agree about layout, so filtering cannot desync and a search
that hides a slot cannot lose the pattern in it.

An empty query shows empty slots too -- an empty slot is where you put a pattern, and a screen
that only showed occupied ones would have nowhere to put the first.

### An access transformer, for a good reason

`Slot.x` and `Slot.y` are final in 1.21.1. RS hits this too and ships a `Platform.setSlotY`
helper -- but it only scrolls vertically, and a filtered list re-flows horizontally as well, so
there is no y-only version of this. `public-f` on both fields, justified in the file: safe
precisely because nothing the server believes depends on where a slot is drawn.

The two sides are backed by different things on purpose. On the server the slots read straight
through `StructurePatterns` into the real block entities; on the client they are backed by a plain
container of the same size that vanilla slot syncing fills. The client is told **only the slot
count**, because that is the one thing it could not work out for itself.

The chrome is plain for now -- flat panels and slot wells, not the Autocrafter Manager's exact
look. Matching that needs `AbstractStretchingScreen` and its sprite plumbing, which is real
coupling to RS's GUI internals and the part most likely to break on an RS update. Worth doing as a
second pass, after the thing can be opened and used.

## 0.0.13

**`StructurePatterns`: every pattern slot in one structure, as a single container.** The screen will
be a view over this, and the provider node will read patterns out of it.

It is a view, not an owner -- the patterns stay in the Pattern Storage blocks the whole time. What
lives here is the arithmetic mapping a screen slot onto "which block, which slot inside it", in
one place rather than scattered across the menu and the node.

**Ordered by position, not by discovery order.** A player's patterns must not move around in the
screen because a chunk reloaded, and "which slot is slot 79" has to mean the same thing on the
server and the client -- which agree on nothing except the world. Sorting by coordinates is the
only ordering both can compute.

It scans the **interior only**. A Pattern Storage cannot be anywhere else, and skipping the shell
avoids 1,352 positions on a 16x16x16 that can never contain one.

The test drives the two slots either side of a storage boundary -- the last of the first block and
the first of the second -- because that is where the arithmetic goes wrong if it is going to, and
an off-by-one there looks completely normal until someone breaks a block and the wrong patterns
fall out.

Also worth recording: two large multi-line `perl -0pi` edits corrupted a Java file this session.
Structured edits for Java from here.

## 0.0.12

**Pattern Storage blocks actually hold patterns now** -- 78 each, saved with the block and dropped
when it breaks. The first half of #4, and the half everything else reads from.

The inventory is Refined Storage's own `PatternInventory`, so a slot accepts what RS considers a
pattern and nothing else. No second idea of validity to drift from theirs.

**Breaking one takes its patterns with it**, dropped like any container's contents. Intended, not
a leak: the alternative is patterns outliving the block they were in, which is exactly the
ownership question this whole design exists to avoid having.

A loot table cannot do that -- it drops the block, not the contents -- and RS's own container
blocks handle it in `AbstractBaseBlock.onRemove` for the same reason. Copied rather than
inherited, because inheriting would drag in their menu, naming and configuration-card behaviour.
The block-changed guard in there matters: without it the patterns would be dropped every time the
structure merely changed block state.

Tested both ways an inventory loses things quietly -- a save/load round trip, and the drop list --
because neither shows up as an error. A pattern that failed to save is simply gone next session.

**The GUI design is settled and recorded on #4**: RS's Autocrafter Manager is built entirely from
classes rsmc already compiles against (`AbstractStretchingScreen`, `SearchFieldWidget`,
`SearchIconWidget`, `AbstractBaseContainerMenu`, and a ready-made `PatternSlot`), so the screen
can match it rather than approximate it. What is genuinely ours is where the slots come from:
the Pattern Storage blocks inside one structure, gathered at open time.

## 0.0.11

**The powered branch is now tested, rather than taken on trust.**

Every state had a test except the one that matters most: a structure cabled to a real, powered
Refined Storage network reading ACTIVE. The gametest world had no RS controller in it, so
"formed and unpowered" was provable and "formed and running" was not.

That gap is exactly where the last bug lived. When powered meant `getNetwork() != null`, every
Controller ever placed satisfied it -- so ACTIVE was reachable for entirely the wrong reason, and
a test asserting only "goes blue eventually" would have agreed with the bug. It also matters more
than the others going forward, because the pattern provider will only run when the structure
reads as powered: get this wrong and the crafter is silently dead while every other test passes.

So the test builds a real network -- RS's own Creative Controller and a cable, plugged into the
Controller's exposed face -- and asserts ACTIVE. Confirmed by removing the power source and
watching it fail with INACTIVE.

`buildShell` takes an x offset now, because the Controller lands on the -x face and a cable needs
that column free, and the template has no negative coordinates.

## 0.0.10

**The screen lit up whether or not the structure was connected to anything.**

The cause is an assumption that reads as obvious and is simply false: **"has a network" is not a
test of anything.** RS's `NetworkBuilderImpl` creates a network for a lone container when there
is nothing to merge with, so `node.getNetwork() != null` is true the moment the Controller
initialises -- cabled or not. Every Controller ever placed was, by that measure, connected.

Now it asks RS's own question, the one `calculateActive` asks of every RS machine: is energy
required at all, and if so does the network hold at least what this structure draws. A one-node
network of our own making stores nothing, so it fails that on its own -- there is no special case
for "not really connected", because a network with nothing in it cannot power anything.

**Which is why the node's energy draw had to become real in the same change.** With a draw of
zero, `stored >= usage` is true of an empty network too and the bug returns intact. So
`StructurePower.energyUsage` is now wired in: 8 for the Controller, 1 per shell block, 4 per
Pattern Storage, and **each CPU costs exactly its tier weight** -- the same number it contributes
to steps/tick. Energy tracks throughput rather than volume, and the tier ladder stays
energy-neutral: four 1K CPUs and one 4K cost the same and do the same.

The gametest that should have caught this only asserted "not UNFORMED", which the bug satisfied.
It now asserts **INACTIVE exactly** for a formed, unpowered structure, and was confirmed by
restoring the old check and watching it fail. A loose assertion is how a bug passes review twice.

## 0.0.9

**The Controller has its own face.** Three of them, generated from the Casing texture: a dead grey
panel when unformed, a dark screen when formed but unplugged, a light blue one when live.

The old placeholder was Refined Storage's literal `grid/front.png`, and it looked enough like a
Grid to be mistaken for one -- the stuck-screen report in 0.0.8 turned out to be a Grid behaving
perfectly. **Looking like our own block is a correctness property here, not decoration**, because
the failure mode is a player debugging the wrong machine.

Generated by `tools/GenerateControllerTextures.java` rather than drawn, because all three are the
same Casing texture with one inset screen and the only difference is what the screen is doing.
Three near-identical hand-edited 16x16 images is how they drift apart -- one gets a bezel tweak the
others do not and nobody notices for a month. Building on `casing.png` also means the bezel is
literally the same metal as the rest of the block.

The layered cutout model is gone with them: three plain `orientable` models, one per state, and
RS's grid textures are out of the repo entirely.

`assetCheck` now covers all three faces and all three models -- `textureOf()` only names the
unformed one, so without that the other two could be deleted and nothing would notice until a
structure formed in game and the face went missing. 71 checks.

## 0.0.8

**`/rsmc info` now prints the server's own view of the Controller screen**, and prints it even when
the structure does not form -- which is exactly when it is wanted.

Prompted by a report that breaking blocks out of a finished crafter left the screen lit while
breaking the cable correctly turned it off. A gametest was written to reproduce it -- build,
settle, break a CPU, a Pattern Storage, a Casing and a Frame at once, wait out the poll -- and it
**passed**, proving the server-side path correct for exactly those steps.

That test reads `helper.getBlockState`, which is the *server* level, so it is blind to a client
drawing a stale model. Rather than guess which half was wrong, the command now reports both: what
`MultiblockShape.find` says, and what the block state actually is. If they disagree the client is
stale; if they agree and the screen still looks wrong, the update never arrived.

The gametest is kept. It reproduces nothing today, but it pins the behaviour: if the refresh ever
regresses -- and #3 is going to rewrite it from a poll into change-driven updates -- this is the
case that catches it.

## 0.0.7

**The active screen is light blue**, the colour a Refined Storage Grid ships with, rather than the
saturated blue dye colour. One texture swap -- `grid/cutouts/light_blue.png` instead of
`blue.png`.

Filed #8 for the rest of RS's colour system, with the finding that decides it: **RS colours are
not cosmetic.** `ColoredConnectionStrategy.canAcceptIncomingConnection` refuses a connection
between differently-coloured blocks -- that is how players build isolated sub-networks with
coloured cable. So adopting it means choosing whether an rsmc Controller's colour is paint or
wiring, and that is a decision rather than a freebie.

We currently use the default connection strategy, so all six faces connect and colour is ignored.

## 0.0.6

**You can now tell why nothing is happening.** Two answers to the same complaint: a Controller
screen with three states, and a command.

### The screen

| state | look | means |
|---|---|---|
| unformed | bare grey panel | the box is not a valid structure |
| inactive | dark screen | valid structure, not attached to a network |
| active | blue screen | valid and attached |

Three because there are exactly three things worth telling apart, and until now they looked
identical -- "I built it and nothing happened" was indistinguishable from "I built it wrong".

Built as a layered model rather than composited art: the base cube plus a second element on the
front face carrying RS's grid cutout, `render_type: minecraft:cutout`. No image was edited.

This adds **the only ticker in the mod**, one per structure, running once a second rather than
every tick -- all it decides is which of three pictures to show, and re-reading the structure
walks up to 4,096 positions. The shell blocks still have none. Polling at all is a placeholder:
#3 replaces it with updates driven by the block changes that can actually change the answer.

### `/rsmc info`

Look at any rsmc block and it explains the structure that block is part of: size, corner,
controller position, CPU and pattern storage counts, and steps/tick against the 2.5 an RS
autocrafter tops out at. When it does not form, it names the failure, the exact position, and
what that position wanted instead.

It calls `MultiblockShape.find` -- the same call the mod uses, not a reimplementation. A
diagnostic that computes the answer a second way tells you about itself rather than about the
thing it is diagnosing. No permission level either: a tool that needs op to answer "why is my
machine not working" is not a tool most people will get to use.

It also says plainly that a formed structure **will not craft yet**, because that is the single
most confusing state this mod can currently be in.

## 0.0.5

**Cable to any face again.** 0.0.4 traded connect-anywhere for one block entity; it turns out that
trade was not necessary, because the cost it was avoiding does not exist.

The worry was per-tick lag from ~2,000 nodes. There is no per-tick path:

- RS ticks a node only through a `BlockEntityTicker` **the block itself opts into** (
  `AutocrafterBlock` declares one). `ShellBlock` declares none, so its block entities cost
  literally nothing per tick.
- RS's own server tick handler, `ServerListener.tick`, is a queued-action drain. It never
  iterates the network's nodes.
- Zero-energy nodes contribute nothing to the energy component.

What connect-anywhere actually costs is one small non-ticking object per shell block in memory,
and a network rebuild scan proportional to container count that runs **when blocks change**
rather than continuously -- and placing a 16x16x16 is already thousands of block updates.

So Frame and Casing carry a connection relay again: no ticker, no saved data, no energy, no
knowledge of the structure. A doorway and nothing else.

**The Controller stays**, and keeps everything that made it worth adding: it alone hosts the
pattern provider, the GUI and the energy draw, and it is still the structure's identity. What it
no longer has to be is the only place you can plug in.

A dedicated port block was offered as the compromise and is not needed -- it would have been a
ninth block and a ninth shape rule bought to save something that was never being spent.

The gametest now checks all three shell blocks resolve the capability, and was confirmed by
dropping the shell registration and watching it fail. The symptom in game would have been
"cabling only works at the Controller" -- exactly the thing this release removes.

## 0.0.4

**A Controller block, and the connectivity tax goes away.** Wraith's call: give the structure a
central block that does the talking, the way most multiblocks work.

It replaces one **Casing** on a wall -- never an edge, so the Frame outline stays unbroken -- and
there must be exactly one. Temporary texture is a Casing with Refined Storage's grid face on the
front, built as an `orientable` model with per-face textures rather than a composited image, so
no art was edited to get it.

**What it actually buys is not ticking.** Nothing here ticks -- RS drives the node -- and the host
position was already derived. What it removes is the cost of being reachable: because RS walks its
graph outgoing-only, a cable only finds the structure where a container physically lives, so
every shell block needed a block entity *and* a network node purely so any face could be cabled.

| structure | block entities before | after |
|---|---|---|
| 5x5x5 | 98 | 1 |
| 16x16x16 | 2,168 | 1 |

Frame and Casing are plain blocks again, as the CPUs already were. `ShellBlockEntity` is deleted.

**The trade is that a cable must touch the Controller specifically**, rather than any face. That
is the normal bargain for a multiblock with a controller, and the player picks where by choosing
which Casing to replace.

**It does not cost the click-anywhere GUI** (#4): a block can handle a right-click without a block
entity, derive the structure, and open the Controller's menu.

`Result.controllerPos` is now the structure's host -- found by looking for the block rather than
computed from a rule like "the minimum corner", so the host is something the player built. Two
new failures: `NO_CONTROLLER`, and `TOO_MANY_CONTROLLERS`, which reports the **second** one found
because the first is very likely the one they meant to keep. Six new shape cases, 30 total.

A note on the risk this takes on: a controller *block* is not the same mistake as a controller
*object that remembers*, but it is the thing that invites it. `ControllerBlockEntity` says so in
as many words.

## 0.0.3

**The structure connects to a Refined Storage network.** (Issue #2, step 1 of 4.) Shell block
entities now expose network node containers, so a cable touching any face of the box joins it.

**The design was settled by reading RS rather than guessing, and the obvious approach is wrong.**
The tempting one is a single node for the whole structure declaring every surface-adjacent
position as a connection point -- `ConnectionStrategy.addOutgoingConnections` is `@API STABLE`
and takes arbitrary positions, so it looks available.

But `ConnectionProviderImpl.findConnectionsAt` walks the graph **outgoing-only**: it asks a
container where it reaches, then looks for containers *at those positions*. A cable reaches its
six neighbours, so a cable against one of our wall blocks probes that wall position -- and if
nothing lives there, the walk never arrives. Our own outgoing connections cannot help, because
nothing ever gets to us to ask for them. One node at the corner would connect at the corner and
nowhere else.

So every shell block hosts a container with a trivial connectivity node, exactly as an RS cable
does: 98 for a 5x5x5, 2,168 for a 16x16x16. The interior hosts none -- a sealed box cannot be
probed from outside, which is the other half of why a CPU has no block entity.

**The lookup is a NeoForge capability**, not an interface on the block entity.
`PlatformImpl.getContainerProviderSafely` resolves
`RefinedStorageNeoForgeApi.getNetworkNodeContainerProviderCapability()`. Miss that registration
and the block entities exist, hold nodes, and are invisible to the network while every block
still places, renders and breaks perfectly with nothing logged.

Which is why the gametest asks the question *the way RS asks it* -- resolve the capability at the
position -- and was confirmed by disabling the registration and watching it fail. The energy
model is deliberately not split across these nodes: they draw zero, and the whole structure will
be charged once on the pattern provider node, because the interior blocks have no block entity
to charge and a per-node split would leave half the structure running free.

## 0.0.2

**The creative tab sits next to Refined Storage's now** instead of wherever registration order
dropped it. In a pack the size of ATM10 the creative menu runs to about 28 pages, and a tab
appended to the end is a tab nobody finds -- next to RS is where someone looking for an RS addon
actually looks.

`withTabsAfter`, with the id asked of `RefinedStorageApi` rather than written as a literal so it
cannot drift if they rename it. Safe at registry time because rsmc declares `ordering="AFTER"`
on refinedstorage, so RS's constructor has already installed the API delegate.

## 0.0.1

The whole of the first day, in the order it happened. Originally numbered 0.1.0 through
0.4.1 -- five versions in an afternoon, because the patch-per-build rule was borrowed from
rstweaks without the patch-digit half of it. Nothing had been published, so it was
renumbered to say what it is: a scaffold with blocks and no working crafter.

From here the patch digit moves per testable build, and the minor digit only for a milestone --
0.1.0 when the thing actually crafts.

### Project set up

**Project set up, and the design question answered before any of it was built.**

Issue #13 on rstweaks proposed a multiblock crafter and was honest that it might be too big: a
multiblock means blocks, block entities, models, a validation system, a GUI and network sync, and
rstweaks registers no content at all. It also asked the right question — *is the goal throughput,
or fewer blocks placed?* — and noted that if it is throughput, the cheaper answer might be
improving how tasks spread across existing autocrafters.

Reading RS's autocrafting settled it. `StepBehavior` is a two-method `@API STABLE` interface that
`PatternProvider` extends, and it is RS's *entire* throughput model:

| autocrafter | steps per action | tick gate | steps/tick |
|---|---|---|---|
| no upgrades | 1 | every 10 | 0.10 |
| 4 speed upgrades | 5 | every 2 | 2.50 |

So the ceiling on stock RS crafting speed is 2.5 steps/tick, and the whole speed-upgrade ladder is
two numbers a pattern provider reports about itself. A multiblock crafter therefore needs **no task
engine, no scheduler and no mixins** — it needs to be a network node that answers those two methods
with numbers derived from the structure's size. Planning, task execution and the autocrafting
monitor all stay RS's, untouched. That is also what makes this a separate mod rather than an
rstweaks feature: rstweaks is a pure mixin mod, and this one is blocks.

**The shape rule: a solid rectangular box, 1 to 16 per axis.** Built from CPU blocks (speed, four
tiers) and pattern storage blocks (capacity, one tier), mixed freely.

Solid box rather than any connected blob, because a shape rule has to answer two questions a
player will ask — did my structure form, and which block is wrong — and an arbitrary blob answers
neither. There is no such thing as a missing block in a shape with no expected form. A filled box
gives every failure a coordinate.

The consequence is deliberate and is pinned as a test so nobody quietly "fixes" it: **two boxes
placed flush against each other are one connected region, that region is not a box, and both stop
working.** Leave a gap.

**Speed is a plain sum**, in steps per tick: 1K = 1, 4K = 4, 16K = 16, 64K = 64 per block. Named
and weighted after RS's storage blocks because the blocks are retextured RS storage blocks — a
player already reads that ladder. A sum rather than anything cleverer so that counting blocks tells
you the answer and adding a block is never a downgrade. One 1K CPU is 1 step/tick: ten times a bare
autocrafter, still under a maxed one, which is where the smallest structure should sit.

**Detection is free of Minecraft types.** The level is reached through a one-method `BlockSource`,
so the whole of it runs in a plain JVM under `./gradlew shapeCheck` — 25 cases, wired into `build`.
This is rstweaks' `plannerCheck` pattern adopted from the start rather than after the fact: the
awkward cases here (the hole, the overhang, the flush neighbour, the 17-long box) are exactly the
ones that get checked once by hand in game and then never again.

Not built yet: blocks, block entities, models, textures, the network node, the pattern GUI,
recipes.
### Shell and core, following Reborn Storage

**The structure became a shell with a core**, following Reborn Storage's multiblock crafter rather
than the solid box the scaffold was built around.

The prompt was noticing that a solid cube of two block types is essentially AE2's crafting CPU.
Checking what Reborn Storage actually does — from the jar, not from a wiki — settled it: it is
**four** blocks, not two, and hollow, not solid.

- edges and corners: **Frame**
- flat wall panels: **Casing**
- interior: **CPU** or **Pattern Storage**, at least one of each

A position's role is decided by *how many of its coordinates sit at an extreme of the box* — three
for a corner, two for an edge, one for a wall, none for the interior. Counting extremes is the
whole rule, so "corners are frames too" needs no special case.

**The 3×3×4 minimum is derived, not declared.** Nothing in the code states a minimum size. A box
needs 3 on every axis before it has an interior at all, and the core needs a CPU *and* a pattern
storage, so an interior of one is not enough — the smallest legal structure is the smallest box
with an interior of two. `NO_CPU` and `NO_PATTERN_STORAGE` enforce it on their own, which means the
rule cannot drift out of step with a constant that claims to state it.

Confirmed against Reborn Storage 5.0.7: `getMinimumNumberOfBlocksForAssembledMachine()` returns 27
— a 3×3×3 floor — and its effective minimum is 3×3×4 for exactly this reason. Its min and max sizes
are configurable, and it charges energy per block by type (`FRAME_COST`, `HEAT_COST`, `CPU_COST`,
`STORAGE_COST`), which is worth copying when the node lands.

**One test stopped pinning its failure**, deliberately. An overhang widens the bounding box, which
moves *every* position's role — so the enlarged box is wrong in many places at once, and which
fault surfaces first is scan order. Asserting one would be asserting the order of three nested
loops. It now asserts only that nothing forms, with the reasoning written next to it.

**On AE2:** the resemblance is not a problem to design around. Reborn Storage was itself openly
inspired by AE2's crafting CPU and shipped alongside it for years. The genre looks like this.

Nothing in this release is code or assets from Reborn Storage — the shape only, which is an idea
rather than a work. See `ATTRIBUTION.md`, and note that Refined Storage, Cable Tiers and Reborn
Storage are all MIT.

### No controller state machine, and placeholder textures

**Reliability decided as an architecture, not as a to-do.** Plus the first placeholder textures, so
there is something to look at.

Wraith's brief: follow Reborn Storage's *concept* — clicking any block in the structure opens the
GUI, and so on — but **recode it completely**, because the original was buggy and unreliable even
before it was poorly ported forward.

Reading their jar shows where that came from, and it is structural rather than a collection of
mistakes. Reborn Storage's multiblock is a persistent controller object with an assembly state
machine (`AssemblyState { Disassembled, Assembled, Paused }`), a per-world controller registry,
controllers that merge with one another (`onAssimilate`), and the pattern inventories held **on the
controller** (`public Map<Integer, ItemStackHandler> invs`). It is the Big Reactors-derived
framework.

The failure mode is built into that shape: **the controller's belief about the structure can
disagree with the world.** Chunks load in an order nobody controls, parts attach before or after
their neighbours, two controllers meet and one swallows the other. When the object that can drift
is also the one holding your patterns, a desync is data loss rather than a visual glitch.

So rsmc has **no controller object, no assembly state, no registry and no merge**:

- **The structure is derived, never remembered.** `MultiblockShape.find` recomputes it from the
  blocks that are actually there. There is no stored belief that can be wrong because there is no
  stored belief. Bounded at 4096 positions, run on change rather than per tick.
- **Patterns live in the Pattern Storage block entities.** Break the structure and they are still
  in the blocks, because they never left. Nothing owns them that can fail to exist.

Written up on #3, which also gains the test that matters: build, save, reload the chunk, assert it
still works — the case the controller design makes hard and this one should make trivial.

**#4 settled:** clicking anywhere on the structure opens the GUI, which is a view over the pattern
storage blocks rather than a container that owns anything.

**#6 closed, not needed.** It existed to draw a border that wrapped the formed structure, because
under the old solid-box shape nothing in the world marked the outline. Under the shell shape the
Frame blocks *are* the outline. And if the formed/unformed distinction is ever wanted, Reborn
already shows the cheap way: `multiblock_frame_ctm.png` and `multiblock_heat_ctm.png` are
connected-texture tiles it swaps to on assembly — a texture and a blockstate boolean, not
`IDynamicBakedModel` with tint handlers and rotated UVs. Both are kept as placeholders with the
reasoning beside them.

**Placeholder textures added**, Reborn Storage's, copied unchanged and marked as such in
`assets/rsmc/textures/block/PLACEHOLDERS.md`. MIT permits it and `ATTRIBUTION.md` carries the
notice. No Reborn Storage code is used, and none will be.

### The blocks exist

**The blocks exist.** (Issue #1.) Seven of them — Frame, Casing, four CPU tiers, Pattern Storage —
with items, a creative tab, loot tables, models and block entities. The mod now boots into a real
level with the structure rules working against real blocks.

**Two blocks carry a block entity and five do not**, which is worth writing down because the
tempting version gives one to everything.

- **Frame and Casing share one type.** They differ in exactly one thing — which position of the box
  they may occupy — and that is a value, not behaviour. They also make up the shell, which is the
  part that touches the outside world: what reaches the RS network (#2) and what a player clicks
  (#4).
- **Pattern Storage has its own**, because it carries the patterns. Where those live is the whole
  reliability argument: a pattern is in a block, the block is in the world, and breaking the
  structure moves nothing.
- **The CPUs have none at all.** A CPU's only state is its tier, and its tier is which block it is.
  The interior of a formed structure is sealed, so it never needs to reach the network or be
  clicked. At the top end that is the difference between 2,168 block entities for a 16³ and 4,096.

The shell entity is documented as staying stateless about the structure, with a note saying that
caching the formed structure there is the mistake this design exists to avoid.

**`LevelBlockSource`**, the one place the level and the shape code meet. Two details:

- **A block counts only if it implements `StructureBlock`.** Not a tag, not a list held elsewhere —
  a block that is part of the structure knows which role it fills, and a lookup table kept in step
  with the block registry is a second source of truth waiting to disagree. There is a gametest for
  an iron block failing to complete a structure, because that `instanceof` is the single line
  between "reads the world correctly" and "any block finishes your multiblock".
- **An unloaded chunk reads as absent, and is never loaded to find out.** `getChunk(x, z, FULL,
  false)` — both convenience helpers for the question are deprecated, and the `false` is the point:
  a structure check must not be the thing that drags a chunk into memory. Without it a structure
  across a chunk border would find a hole in itself, form differently depending on load order, and
  change shape underneath itself later.

**A second headless suite: `assetCheck`, 50 checks.** A block missing its loot table looks fine
until someone breaks it and it drops nothing; a block missing its model is a purple cube nobody
sees until they open the creative tab. Neither is a compile error and neither shows up in any test
that does not launch the game and look — which is exactly the kind of bug that ships. It also
checks each loot table names *its own* block, the one failure that survives every "the file is
there" check and still drops the wrong thing.

`BlockNames` is Minecraft-free so the registry and the check read the same list, and the check
cannot be checking a different set of blocks than the one being registered.

**Three gametests**, deliberately not re-testing the geometry that `shapeCheck` already covers far
better. What only a real level proves: the blocks are registered and carry the role they claim,
`LevelBlockSource` reads them back, and the two halves agree. The 8×8×8 template is rstweaks'
1×1×1 with its size ints patched — the smallest legal structure is 3×3×4 and there was nowhere to
build one.

**Compiler deprecation warnings are now shown in full**, not summarised as "uses a deprecated API".
A deprecated call usually means Mojang moved a method rather than dropped the idea, and silently
keeping the old one is how a mod breaks on the next version bump. It caught the chunk check above
twice over.

### The blocks dropped nothing when mined

**All seven blocks dropped nothing when mined.** Written that way earlier the same day; found by asking what a
human would still have to test by hand.

They are all `requiresCorrectToolForDrops`, and the only thing that makes any tool the *correct*
one is membership of a `minecraft:mineable/*` tag. There was no tag. So no tool was correct, so
nothing dropped — with any tool, forever — while the loot tables stayed perfectly valid, nothing
logged an error, and `assetCheck` was satisfied that every file it knew about existed.

Fixed by adding `data/minecraft/tags/block/mineable/pickaxe.json`, and guarded twice:

- `assetCheck` now asserts every block appears in that tag (57 checks, up from 50)
- a gametest asks whether an iron pickaxe is actually the correct tool for each block

**The gametest was vacuous on its first attempt, and that is the more useful lesson.** It asked
`Block.getDrops` for the drops while passing a pickaxe — and passed happily with the tag file
emptied out. `getDrops` only runs the loot table, and the loot table has nothing to say about tool
correctness; the gate lives in `ServerPlayerGameMode`, which checks the tool and only then calls the
drop path at all. Asking the loot table about a tool requirement it never sees is a test that can
never fail.

It now asserts the two halves separately — `ItemStack.isCorrectToolForDrops` for the gate, and
`getDrops` for the loot table naming the right block — and was confirmed by emptying the tag and
watching it fail, then restoring it and watching it pass. A test nobody has seen fail is not
evidence.

