package com.wraithhawit.rsmbac;

import com.wraithhawit.rsmbac.structure.MultiblockShape;
import com.wraithhawit.rsmbac.structure.StructureChanges;

import net.neoforged.neoforge.common.ModConfigSpec;

/**
 * The mod's tunables, in COMMON config because crafting happens on the logical server.
 */
public final class Config {
    private static final ModConfigSpec.Builder BUILDER = new ModConfigSpec.Builder();

    public static final ModConfigSpec.IntValue MAX_CRAFTING_MILLIS_PER_TICK = BUILDER
        .comment(
            "How many milliseconds of a tick the structure may spend crafting. 0 disables the",
            "budget entirely and restores the original behaviour.",
            "",
            "WHAT THIS IS FOR. A maxed structure asks Refined Storage for 175,552 steps per tick and",
            "RS performs them synchronously before the tick can end. If that takes 150ms then the",
            "tick takes 150ms, the server runs at about 6 TPS, and every mob, machine and chunk in",
            "the world gets those same 6 ticks. The crafting is real work you asked for -- it is",
            "just all taken at once.",
            "",
            "WHY 5. The budget is the structure's own time, not whatever the tick has left. A busy",
            "server already spends tens of milliseconds a tick on everything else, so a 45ms budget",
            "(the default until 0.11.7) pushed those ticks well past 50ms. Measured 2026-10-09 on a",
            "16x16x16 of 64x CPUs: 45ms gave ~119,000 crafts/tick, 5ms gives ~15,000 (planks) or",
            "~8,000 (iron blocks, nine inputs) -- still about 16x a maxed AE2 Assembler Matrix and",
            "47x a Cable Tiers Mega Autocrafter, for a ninth of the tick.",
            "",
            "HOW IT IS SPENT (0.12.8). The time is shared by every pattern the structure steps in a",
            "tick, measured with a clock as the tick goes. Each pattern's turn gets a share of what",
            "is left, sized from what steps have been costing. A new job starts small (the budget",
            "at 200us a step) and grows at most twofold a tick as its output is seen arriving, so",
            "a big job starting after a quiet spell cannot freeze the server. Cheap crafting still",
            "reaches the structure's full speed within about half a second.",
            "",
            "Raise it to favour crafting speed, lower it to favour TPS. 50 is a whole tick and",
            "therefore no real limit."
        )
        .defineInRange("maxCraftingMillisPerTick", 5, 0, 50);

    public static final ModConfigSpec.IntValue MAX_PATTERN_PUSH_MICROS_PER_TICK = BUILDER
        .comment(
            "How many MICROseconds of a tick may be spent handing patterns to the network. 0",
            "disables the budget and pushes the whole backlog in one tick.",
            "",
            "WHAT THIS IS FOR. When a structure loads, or gains or loses Pattern Storage, every",
            "pattern it holds has to be handed to Refined Storage again. Until 0.7.0 that was a",
            "fixed eight per refresh and a refresh happened once a second -- eight patterns a",
            "second, so a few thousand patterns took hours to become craftable. It was reported as",
            "exactly that: about seven hours.",
            "",
            "WHY MICROSECONDS. A push was measured at about 0.2us against the real Refined Storage",
            "classes (./gradlew pushCheck), so this default is roughly nine thousand patterns a",
            "tick -- far more than any structure holds. The unit is small because the work is: the",
            "whole point is that this bound is never the thing you are waiting on.",
            "",
            "A TIME BUDGET RATHER THAN A COUNT, because the cost of a push is not constant. It grows",
            "mildly with the number of patterns already registered, and it grows with how many",
            "screens are watching the network. A count tuned for one of those is wrong for the",
            "other; a time budget is right for both without knowing either.",
            "",
            "Lower it if handing patterns over ever costs you a visible tick. It should not."
        )
        .defineInRange("maxPatternPushMicrosPerTick", 2000, 0, 50_000);

    public static final ModConfigSpec.IntValue MAX_STRUCTURE_EDGE = BUILDER
        .comment(
            "The largest a structure may be on any axis, in blocks. 16 allows up to 16x16x16,",
            "which is also the most the mod supports -- this can lower the limit, never raise it.",
            "",
            "4 is the floor because the smallest working structure is 3x3x4: a box needs an",
            "interior, and the interior needs room for one CPU and one Pattern Storage.",
            "",
            "Lowering it on a running server unforms any structure that is now too big. Its",
            "patterns stay where they are, in its Pattern Storage blocks; shrink the box, or put",
            "the limit back, and it forms again."
        )
        .defineInRange("maxStructureEdge", MultiblockShape.MAX_EDGE, 4, MultiblockShape.MAX_EDGE);

    public static final ModConfigSpec.IntValue WIRELESS_CARD_RANGE = BUILDER
        .comment(
            "How far, in blocks, a Wireless Autocrafting Card reaches from the autocrafter it is in.",
            "Measured as a straight line from the autocrafter to each linked block, same dimension",
            "only. A craft whose card links a block further away than this waits instead of",
            "pushing, and says why in the log."
        )
        .defineInRange("wirelessCardRange", 16, 1, 256);

    /** Cached: read every tick, on the only hot path in the mod. */
    public static volatile int maxCraftingMillisPerTick = 5;

    /** Cached for the same reason: the pattern drain is also attempted every tick. */
    public static volatile int maxPatternPushMicrosPerTick = 2000;

    /** Cached so every structure scan does not go through the config map. */
    public static volatile int maxStructureEdge = MultiblockShape.MAX_EDGE;

    /** Cached: read on every wireless card push. */
    public static volatile int wirelessCardRange = 16;

    public static final ModConfigSpec SPEC = BUILDER.build();

    private Config() {
    }

    /** The budget in nanoseconds, or 0 when disabled. */
    public static long budgetNanos() {
        return (long) maxCraftingMillisPerTick * 1_000_000L;
    }

    /** The pattern-push budget in nanoseconds, or 0 when disabled. */
    public static long patternPushNanos() {
        return (long) maxPatternPushMicrosPerTick * 1_000L;
    }

    public static void refresh() {
        maxCraftingMillisPerTick = MAX_CRAFTING_MILLIS_PER_TICK.get();
        maxPatternPushMicrosPerTick = MAX_PATTERN_PUSH_MICROS_PER_TICK.get();
        setMaxStructureEdge(MAX_STRUCTURE_EDGE.get());
        wirelessCardRange = WIRELESS_CARD_RANGE.get();
    }

    /** Public so a gametest can drive the same path a config edit takes. */
    public static void setMaxStructureEdge(final int edge) {
        if (edge != maxStructureEdge) {
            maxStructureEdge = edge;
            // Every structure's answer may have changed, and no block did. Without this a lowered
            // limit only lands at each Controller's ten-second safety scan.
            StructureChanges.bump();
        }
    }
}
