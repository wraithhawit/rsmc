# Refined Storage - Multiblock Autocrafter

A crafting structure for [Refined Storage](https://github.com/refinedmods/refinedstorage) 2.
Build a hollow box of frame, casing, CPU and pattern storage blocks — up to 16×16×16 — and it
crafts as one machine. Faster than a wall of autocrafters, and it is one structure instead of a
hundred blocks.

It also adds the **Wireless Autocrafting Card**, an upgrade for ordinary RS autocrafters: one
autocrafter sends each processing step's items to up to 16 linked blocks — the injectors of a
fusion crafter, the pedestals of an infusion altar, the input buses of a multiblock machine. See
[The Wireless Autocrafting Card](#the-wireless-autocrafting-card).

## Download

**[Latest release →](https://github.com/wraithhawit/rsmc/releases/latest)**

Drop the `.jar` into your `mods` folder. **Delete any older `rsmbac-*.jar` first** — do not rely
on load order to pick the newest. Install it on the server; in singleplayer that means installing
it normally, since the structure and everything it crafts run on the integrated server.

Confirm it actually loaded before judging any result — the log line is `[rsmbac] vX.Y.Z loaded`,
and `/rsmbac info` prints the version on every path.

| | |
|---|---|
| Requires | Minecraft 1.21.1, NeoForge 21.1.234+, **Refined Storage 2.0.9+** |
| In game | Look at any block of the structure and run `/rsmbac info` — it describes the structure, or names the failure, its position and what that position wanted |
| Config | `config/rsmbac-common.toml`: `maxStructureEdge` (largest structure per axis, 4–16, default 16), `maxCraftingMillisPerTick` (crafting's share of a tick, default 5), `maxPatternPushMicrosPerTick` (default 2000), `wirelessCardRange` (how far a card's links may be from its autocrafter, 1–256, default 16). Each is explained in the file |
| Worlds | A world built with 0.1.x loses these blocks: the mod id changed `rsmc` → `rsmbac` in 0.2.0 and no registry knows the old namespace |

> **Status: it crafts, and it is young.** The structure, the network node, the pattern screen
> and the recipes all work in a real world, and the blocks have their own textures, by lavasurf.
> See [What works today](#what-works-today).

Bug reports and questions go in [Issues](https://github.com/wraithhawit/rsmc/issues) — the repo
is still named `rsmc`, from before the rename.

## Why this can exist without patching Refined Storage

RS already models crafting throughput as a public interface. `StepBehavior` — `canStep(pattern)`
and `getSteps(pattern)`, both `@API STABLE` — is what a pattern provider answers to say how fast
it works, and it is the *entirety* of RS's speed ladder:

| autocrafter | steps per action | tick gate | steps/tick |
|---|---|---|---|
| no upgrades | 1 | every 10 | 0.10 |
| 4 speed upgrades | 5 | every 2 | **2.50** |

2.5 steps/tick is the ceiling no amount of stock RS gear passes. So a multiblock crafter needs no
task engine of its own, no scheduler, and **no mixins** — it needs to be a network node that
answers those two methods with numbers derived from how big the structure is. Planning, task
execution and the autocrafting monitor stay RS's, unchanged.

That is also why this is a separate mod rather than a feature of
[rstweaks](https://github.com/wraithhawit/rstweaks): rstweaks registers no content at all and is a
pure mixin mod. This one is blocks.

## The structure

A **hollow rectangular box** with a working core, up to 16 blocks on each axis (a server can lower
that with `maxStructureEdge`), built from five
block types. Where a block goes is decided entirely by where it sits in the box:

| position | how many coordinates at an extreme | block |
|---|---|---|
| edges and corners | 2 or 3 | **Frame** |
| flat wall panels | 1 | **Casing**, the one **Controller**, or a **Pattern Port** |
| interior | 0 | **CPU** or **Pattern Storage** |

The interior needs at least one CPU and at least one Pattern Storage. Exactly one wall panel must be
a Controller; Pattern Ports are optional and there may be any number of them.

### Piping patterns in

A **Pattern Port** takes the place of a wall panel and accepts patterns from a hopper, an RS
Exporter, or any item pipe. It has to be its own block rather than an inventory on something that
already exists: Pattern Storage is *interior*, so all six of its faces touch other structure blocks
and nothing can ever be adjacent to one.

To automation it looks like two slots. Push patterns into **slot 0**, which always reads empty so a
pipe always sees room. **Slot 1** hands back the most recently added pattern, one at a time — so
patterns can be pulled out again, and nothing pointed at the Port can see or drain what the crafter
is holding.

An unformed structure **refuses** an insert rather than accepting it, and the item stays in the pipe.

### The 3×3×4 minimum is derived, not chosen

Nothing in the code states a minimum size. A box needs 3 on every axis before it has any interior
at all, and the core needs a CPU *and* a pattern storage — so an interior of one block is not
enough, and the smallest legal structure is the smallest box with an interior of two. That is
3×3×4, and it falls out of the interior requirement on its own.

(Reborn Storage's own floor is 27 blocks — 3×3×3 — and its effective minimum is 3×3×4 for exactly
this reason.)

### Speed

A structure's rate is the plain sum of its CPU blocks' tier weights, in steps per tick:

| CPU tier | steps/tick each |
|---|---|
| 1x | 1 |
| 4x | 4 |
| 16x | 16 |
| 64x | 64 |

A plain sum, deliberately: you can count blocks and know the answer, and adding a CPU is never a
downgrade. For scale — one 1x CPU is 1 step/tick, ten times a bare autocrafter and still under a
fully upgraded one; three of them pass it. A 5×5×5 with a 3×3×3 interior of 1x CPUs is 27
steps/tick, about eleven maxed autocrafters.

### One rule that surprises people

Two separate structures placed **flush against each other are one connected region**, that region
is not a box, and so *both* stop working. Leave a gap.

This falls out of the shape rule rather than being a special case, and it is kept on purpose. An
"any connected blob counts" rule cannot answer the two questions a player actually asks — did my
structure form, and which block is wrong — because there is no such thing as a missing block in a
shape with no expected form. A box gives every failure a coordinate *and* the role that position
needed to fill.

## The Wireless Autocrafting Card

An upgrade for a Refined Storage **Autocrafter** (Cable Tiers' tiered autocrafters take it too).
With a card in its upgrade slots, the autocrafter no longer pushes into the block it faces: it sends
each processing step's items to the blocks linked on the card. It does not need the multiblock
structure; it works on any RS network.

Built for machines whose inputs are spread over several blocks: Draconic Evolution fusion crafting
(core + injectors), Mystical Agriculture infusion (altar + pedestals), or a multiblock machine with
several input buses.

**Recipe:** a Range Upgrade above and below an Upgrade, with an Advanced Processor on each side.
Crafting the card on its own clears its links.

### Setting it up

1. **Sneak + use** a block to link it. The side you click is the side items go in. Sneak + use a
   linked block again to unlink it. Up to 16 links, same dimension, within `wirelessCardRange`
   (default 16) of the autocrafter.
2. **Sneak + use in the air** to change how items are split (below). **Use in the air** lists the
   links in chat.
3. Put the card in the autocrafter's upgrade slots, and point the autocrafter at a block **without**
   an inventory (air is fine).

**Link 1 is the machine.** A block without an item inventory, such as a multiblock controller, can
only be linked first. It gets no items; it says which machine the autocrafter serves. Every link
after it must have an inventory on the clicked side. With
[rstweaks](https://github.com/wraithhawit/rstweaks) installed, the autocrafter is also named after
link 1 in RS's autocrafting screens.

### Distribution modes

| mode | what each step does | good for |
|---|---|---|
| **Fill in link order** | fills link 1 (or the first link with an inventory), then the next | input buses of one machine |
| **One item per block** | one item into each link in turn | DE injectors, which can hold a single item |
| **Pattern slot N to block N** | the pattern's input slot N goes to link N | fusion and infusion: centre item first, then one per injector or pedestal |
| **One batch per block (round robin)** | the whole step into the next link that can take all of it | several identical machines |

A step is only sent when every item fits where its mode puts it. If it does not fit, the step waits
in Refined Storage's task with its items, nothing is sent, and the reason is logged. In
the rare case that a block takes less than it said it would, the rest is owed: saved with the world
and retried every second. If the block has had no inventory for a minute, the owed items are
dropped at it.

The card does not handle redstone. Use RS's own lock modes or a redstone setup as you would without
it. It uses 8 FE/t.

### Limits

- **Items only.** A step with a fluid input is refused.
- **One autocrafter per faced block.** If two carded autocrafters face the same block, the card
  refuses to work.
- **Cable Tiers sided input** patterns are refused with a card: the card decides which face each
  item goes to.
- Linked blocks must be in the same dimension as the autocrafter.

### For other mods

`WirelessCardApi` reports each delivery to listeners (`addDeliveryListener`), says whether a block
entity has a card (`hasCard`), and gives a carded autocrafter's machine (`machine`). gttweaks uses
the listener to set GregTech programmed circuits on the buses the card delivered to.

## Scope

rsmbac accelerates **crafting patterns** — the ones RS runs internally.

**Processing patterns** push ingredients into a machine and wait for it, so their speed is the
machine's, not the crafter's. Those still want an ordinary pattern provider next to the machine.
You cannot parallelise a furnace by building a bigger cube.

(For a machine whose inputs go into several blocks, see the
[Wireless Autocrafting Card](#the-wireless-autocrafting-card).)

Since 0.9.0 the structure **refuses them** rather than accepting them and doing nothing. The pattern
screen and the Pattern Port both say no, and one already sitting in a world is left in its slot but
never handed to the network. That is the removal of a trap rather than a restriction: with no machine
to push into, a task planned against a processing pattern here would hang forever. Stonecutter and
smithing table patterns are internal recipes and work normally.

## What works today

- [x] Structure detection and validation — flood fill, bounding box, per-position roles, size limits
- [x] Throughput model — CPU tiers, weight summing
- [x] **The nine blocks** — Frame, Casing, Controller, Pattern Port, four CPU tiers, Pattern
      Storage, with items, creative tab, loot tables and block entities where they are needed
- [x] The network node — `PatternProvider` answering with the structure's `StepBehavior` (#2)
- [x] Structure lifecycle: form, break, tell the player why (#3) — the offending block is
      outlined through the walls, not just named as a coordinate
- [x] Pattern GUI (#4), searchable by what a pattern makes or uses
- [x] Recipes for every block (#5), every ingredient id verified against the real RS jar
- [x] Patterns piped in through a **Pattern Port**, and pulled back out one at a time
- [x] Headless suites, run on every `build` — 36 shape cases, 79 asset checks, 56 recipe
      scenarios, 22 refresh scenarios
- [x] Gametests against a real level — 68, run by `runGameTestServer`
- [x] **Wireless Autocrafting Card** — one RS autocrafter feeding up to 16 linked blocks, four
      distribution modes; tested with Draconic Evolution fusion, Mystical Agriculture infusion,
      GregTech and Modern Industrialization multiblocks, AE2, Mekanism, Functional Storage and
      Sophisticated Storage
- [x] Crafting jobs saved with Refined Storage's own storage data, so a crash cannot restore jobs
      and storage from different moments
- [x] Real block textures (#7), by lavasurf — with Athena the walls and the frames join, the
      Controller and Port sit in the wall as framed panels, and the running screen glows under
      labPBR shaders
- [ ] Refined Storage's colouring system (#8), which is not cosmetic in RS: differently
      coloured blocks refuse to connect
- [ ] Pattern encoding built into the manager screen (#10)

## Building

```
./gradlew build              # compiles, and runs all four headless suites
./gradlew shapeCheck         # structure rules, no Minecraft launch
./gradlew assetCheck         # every block has its models, loot table and lang
./gradlew recipeCheck        # every recipe ingredient exists in the real RS jar
./gradlew refreshCheck       # the change-driven rescan schedule
./gradlew runGameTestServer  # structure rules against a real level
./gradlew runClient          # dev client, with Refined Storage staged into run/client/mods
```

## Prior art, stated plainly

The structure and much of the feel follow **[Reborn Storage](https://github.com/modmuss50/RebornStorage)**'s
multiblock crafter — the shell of frames and casing around a core of CPUs and pattern storage, and
behaviours like *clicking any block in the structure opens the GUI*. Reborn Storage was itself
openly inspired by **Applied Energistics'** crafting CPU, so the whole family looks alike. That is
the genre.

**This is a recode, not a port.** No Reborn Storage code is here and none will be. Until 0.11.0
the block textures were theirs, as temporary placeholders; the art is now original, by lavasurf.

### And the recode is the point

Reborn Storage's multiblock is a persistent controller object with an assembly state machine
(`Disassembled` / `Assembled` / `Paused`), a per-world controller registry, controllers that merge
with each other, and — the part that matters — **the pattern inventories stored on the controller**.

That shape has a failure mode built in: the controller's belief about the structure can disagree
with the world. Chunks load in an order nobody controls, parts attach out of order, two controllers
meet and one swallows the other. When the object that can drift is also the one holding your
patterns, a desync is data loss.

rsmbac has **no controller object, no assembly state, no registry and no merge**:

- the structure is **derived from the world** every time it is needed, never remembered, so there is
  no stored belief that can be wrong
- patterns live in the **Pattern Storage block entities**, so breaking the structure cannot lose
  them — they never left the blocks

The cost is recomputation, bounded at 4096 positions and run on change rather than per tick.

Refined Storage, Cable Tiers and Reborn Storage are all MIT. See
[ATTRIBUTION.md](ATTRIBUTION.md).

## Licence

All Rights Reserved. Issues are welcome; forks and PRs are not currently permitted.
