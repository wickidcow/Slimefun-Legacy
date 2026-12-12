package io.github.thebusybiscuit.slimefun4.implementation.items.tools;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import org.bukkit.block.Block;
import org.bukkit.event.block.BlockBreakEvent;
import org.bukkit.inventory.ItemStack;
import org.junit.jupiter.api.Test;

class ExplosiveToolDropsTest {

    @Test
    void mutableEventCandidatesAreDeduplicatedAndRechecked() {
        Block center = mock(Block.class);
        Block first = mock(Block.class);
        Block second = mock(Block.class);
        Block denied = mock(Block.class);
        List<Block> candidates = new ArrayList<>(Arrays.asList(null, center, first, first, denied, second));
        Set<Block> permitted = new HashSet<>(List.of(first, second));
        List<Block> checked = new ArrayList<>();

        List<Block> selected = ExplosiveTool.selectAdditionalBlocks(center, candidates, block -> {
            checked.add(block);
            return permitted.contains(block);
        });
        assertEquals(List.of(first, second), selected);
        assertEquals(List.of(first, denied, second), checked);
        assertEquals(6, candidates.size());

        permitted.remove(first);
        permitted.add(denied);
        assertEquals(
                List.of(denied, second),
                ExplosiveTool.selectAdditionalBlocks(center, candidates, permitted::contains));
        candidates.clear();
        assertEquals(List.of(first, second), selected);
    }

    @Test
    void centerAndEmptyListsNeverInvokeAdmission() {
        Block center = mock(Block.class);
        assertEquals(List.of(), ExplosiveTool.selectAdditionalBlocks(center, List.of(center), block -> {
            throw new AssertionError("Center was admitted");
        }));
        assertEquals(List.of(), ExplosiveTool.selectAdditionalBlocks(center, List.of(), block -> {
            throw new AssertionError("Empty list invoked admission");
        }));
    }

    @Test
    void supportedBlockVisitUsesASnapshotAndChecksEligibilityBeforeEachVisit() {
        Block center = mock(Block.class);
        Block first = mock(Block.class);
        Block second = mock(Block.class);
        Block unlisted = mock(Block.class);
        List<Block> candidates = new ArrayList<>(Arrays.asList(null, center, first, first, second));
        Set<Block> permitted = new HashSet<>(List.of(first, second, unlisted));
        List<Block> visited = new ArrayList<>();

        ExplosiveTool.visitAdditionalBlocks(center, candidates, permitted::contains, block -> {
            visited.add(block);
            permitted.remove(second);
            candidates.clear();
            candidates.add(unlisted);
        });

        assertEquals(List.of(first), visited);
        assertEquals(List.of(unlisted), candidates);
    }

    @Test
    void cancelledHandlerCannotPublishTentativeDropsOrRemoveBlock() {
        BlockBreakEvent event = mock(BlockBreakEvent.class);
        ItemStack previous = mock(ItemStack.class);
        ItemStack tentative = mock(ItemStack.class);
        List<ItemStack> drops = new ArrayList<>(List.of(previous));
        when(event.isCancelled()).thenReturn(true);

        ExplosiveTool.collectAcceptedBlockDrops(
                event,
                drops,
                staged -> staged.add(tentative),
                staged -> {
                    throw new AssertionError("Cancelled block was committed");
                });

        assertEquals(List.of(previous), drops);
    }

    @Test
    void acceptedBlockPublishesHandlerAndDefaultDropsExactlyOnce() {
        BlockBreakEvent event = mock(BlockBreakEvent.class);
        ItemStack previous = mock(ItemStack.class);
        ItemStack tentative = mock(ItemStack.class);
        ItemStack defaultDrop = mock(ItemStack.class);
        List<ItemStack> drops = new ArrayList<>(List.of(previous));

        ExplosiveTool.collectAcceptedBlockDrops(
                event,
                drops,
                staged -> staged.add(tentative),
                staged -> {
                    assertEquals(List.of(previous), drops);
                    staged.add(defaultDrop);
                });

        assertEquals(List.of(previous, tentative, defaultDrop), drops);
    }

    @Test
    void inventoryBlockedDuringDropCollectionDoesNotPublish() {
        BlockBreakEvent event = mock(BlockBreakEvent.class);
        when(event.isCancelled()).thenReturn(false, true);
        ItemStack previous = mock(ItemStack.class);
        ItemStack extra = mock(ItemStack.class);
        List<ItemStack> drops = new ArrayList<>(List.of(previous));

        ExplosiveTool.collectAcceptedBlockDrops(event, drops, staged -> staged.add(extra), staged -> {
            staged.add(extra);
            event.setCancelled(true);
        });

        assertEquals(List.of(previous), drops);
    }

    @Test
    void customBlockRemovalFailureDoesNotPublishLoot() {
        ItemStack previous = mock(ItemStack.class);
        ItemStack custom = mock(ItemStack.class);
        List<ItemStack> drops = new ArrayList<>(List.of(previous));

        assertThrows(
                IllegalStateException.class,
                () -> ExplosiveTool.collectRemovedCustomBlockDrops(drops, List.of(custom), () -> {
                    throw new IllegalStateException("Custom block removal failed");
                }));

        assertEquals(List.of(previous), drops);
    }

    @Test
    void customBlockRemovalRefusalPreservesExistingDrops() {
        ItemStack previous = mock(ItemStack.class);
        ItemStack custom = mock(ItemStack.class);
        List<ItemStack> drops = new ArrayList<>(List.of(previous));

        assertFalse(ExplosiveTool.collectRemovedCustomBlockDrops(drops, List.of(custom), () -> false));
        assertEquals(List.of(previous), drops);
    }

    @Test
    void customBlockLootIsCapturedBeforeRemovalAndPublishedAfterwards() {
        ItemStack previous = mock(ItemStack.class);
        ItemStack custom = mock(ItemStack.class);
        List<ItemStack> drops = new ArrayList<>(List.of(previous));
        List<ItemStack> loot = new ArrayList<>(List.of(custom));

        assertTrue(ExplosiveTool.collectRemovedCustomBlockDrops(drops, loot, () -> {
            assertEquals(List.of(previous), drops);
            loot.clear();
            return true;
        }));

        assertEquals(List.of(previous, custom), drops);
    }

    @Test
    void failedCommitDoesNotPublishTentativeDrops() {
        BlockBreakEvent event = mock(BlockBreakEvent.class);
        ItemStack previous = mock(ItemStack.class);
        ItemStack tentative = mock(ItemStack.class);
        List<ItemStack> drops = new ArrayList<>(List.of(previous));

        assertThrows(
                IllegalStateException.class,
                () -> ExplosiveTool.collectAcceptedBlockDrops(
                        event,
                        drops,
                        staged -> staged.add(tentative),
                        staged -> {
                            throw new IllegalStateException("Storage removal failed");
                        }));

        assertEquals(List.of(previous), drops);
    }
}
