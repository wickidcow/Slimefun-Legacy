package io.github.thebusybiscuit.slimefun4.implementation.items.tools;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import java.util.ArrayList;
import java.util.List;
import org.bukkit.event.block.BlockBreakEvent;
import org.bukkit.inventory.ItemStack;
import org.junit.jupiter.api.Test;

class ExplosiveToolDropsTest {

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
