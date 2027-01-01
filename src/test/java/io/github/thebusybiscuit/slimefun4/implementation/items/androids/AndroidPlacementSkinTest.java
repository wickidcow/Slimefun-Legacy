package io.github.thebusybiscuit.slimefun4.implementation.items.androids;

import static org.mockito.Mockito.*;

import com.xzavier0722.mc.plugin.slimefun4.storage.controller.SlimefunUniversalBlockData;
import com.xzavier0722.mc.plugin.slimefun4.storage.util.StorageCacheUtils;
import java.util.List;
import java.util.Set;
import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.NamespacedKey;
import org.bukkit.World;
import org.bukkit.block.Block;
import org.bukkit.block.Skull;
import org.bukkit.entity.Player;
import org.bukkit.event.block.BlockPlaceEvent;
import org.bukkit.persistence.PersistentDataContainer;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

class AndroidPlacementSkinTest {
    private final BlockPlaceEvent event = mock(BlockPlaceEvent.class);
    private final SlimefunUniversalBlockData placed = mock(SlimefunUniversalBlockData.class);
    private final Block block = mock(Block.class);
    private final World world = mock(World.class);
    private final Player placer = mock(Player.class);

    @BeforeEach
    void preparePlacement() {
        when(event.getBlock()).thenReturn(block);
        when(event.getPlayer()).thenReturn(placer);
        when(event.canBuild()).thenReturn(true);
        when(block.getWorld()).thenReturn(world);
        when(block.getX()).thenReturn(-17);
        when(block.getZ()).thenReturn(32);
        when(block.getType()).thenReturn(Material.PLAYER_HEAD);
        when(world.isChunkLoaded(-2, 2)).thenReturn(true);
        when(world.getPlayersSeeingChunk(-2, 2)).thenReturn(List.of(placer));
    }

    @Test
    void sendsTheCurrentSkullOnlyToThePlacerWithoutUpdatingTheWorld() {
        Player viewer = mock(Player.class);
        when(world.getPlayersSeeingChunk(-2, 2)).thenReturn(List.of(viewer, placer));
        Skull current = mock(Skull.class);
        var location = new Location(world, -17, 66, 32);
        when(block.getLocation()).thenReturn(location);
        when(block.getState(true)).thenReturn(current);
        when(current.isSnapshot()).thenReturn(true);
        var data = mock(PersistentDataContainer.class);
        var identity = new NamespacedKey("slimefun", "slimefun_unidata_uuid");
        var other = new NamespacedKey("addon", "private");
        when(current.getPersistentDataContainer()).thenReturn(data);
        when(data.getKeys()).thenReturn(Set.of(identity, other));
        try (var cache = mockStatic(StorageCacheUtils.class)) {
            cache.when(() -> StorageCacheUtils.getUniversalBlock(block)).thenReturn(placed);
            ProgrammableAndroid.refreshPlacedHead(event, placed);
        }

        var order = inOrder(data, placer);
        order.verify(data, times(2)).remove(any(NamespacedKey.class));
        order.verify(placer).sendBlockUpdate(location, current);
        verify(data).remove(identity);
        verify(data).remove(other);
        verify(current).isSnapshot();
        verify(current).getPersistentDataContainer();
        verifyNoMoreInteractions(placer, current);
        verifyNoInteractions(viewer);
    }

    @Test
    void neverStripsDataFromALiveBlockEntity() {
        Skull live = mock(Skull.class);
        when(block.getState(true)).thenReturn(live);
        when(live.isSnapshot()).thenReturn(false);
        try (var cache = mockStatic(StorageCacheUtils.class)) {
            cache.when(() -> StorageCacheUtils.getUniversalBlock(block)).thenReturn(placed);
            ProgrammableAndroid.refreshPlacedHead(event, placed);
        }
        verify(live).isSnapshot();
        verifyNoMoreInteractions(live);
        verifyNoInteractions(placer);
    }

    @Test
    void neverReadsAReplacementHeadOrAnUntrackedChunk() {
        try (var cache = mockStatic(StorageCacheUtils.class)) {
            cache.when(() -> StorageCacheUtils.getUniversalBlock(block))
                    .thenReturn(mock(SlimefunUniversalBlockData.class));
            ProgrammableAndroid.refreshPlacedHead(event, placed);
            cache.verify(() -> StorageCacheUtils.getUniversalBlock(block));

            when(block.getType()).thenReturn(Material.STONE);
            ProgrammableAndroid.refreshPlacedHead(event, placed);
            when(block.getType()).thenReturn(Material.PLAYER_HEAD);
            when(world.getPlayersSeeingChunk(-2, 2)).thenReturn(List.of());
            ProgrammableAndroid.refreshPlacedHead(event, placed);
            when(world.isChunkLoaded(-2, 2)).thenReturn(false);
            ProgrammableAndroid.refreshPlacedHead(event, placed);
            cache.verifyNoMoreInteractions();
        }

        verify(world, times(3)).getPlayersSeeingChunk(-2, 2);
        verify(block, never()).getState(anyBoolean());
        verifyNoInteractions(placer);
    }

    @Test
    void skipsCancelledDeniedAndRemovedPlacementsBeforeReadingTheWorld() {
        when(event.isCancelled()).thenReturn(true, false);
        ProgrammableAndroid.refreshPlacedHead(event, placed);
        when(event.canBuild()).thenReturn(false, true);
        ProgrammableAndroid.refreshPlacedHead(event, placed);
        when(placed.isPendingRemove()).thenReturn(true);
        ProgrammableAndroid.refreshPlacedHead(event, placed);
        verifyNoInteractions(world, placer, block);
    }
}
