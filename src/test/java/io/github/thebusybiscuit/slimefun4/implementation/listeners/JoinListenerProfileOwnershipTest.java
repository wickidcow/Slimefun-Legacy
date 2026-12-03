package io.github.thebusybiscuit.slimefun4.implementation.listeners;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.mockConstruction;
import static org.mockito.Mockito.mockStatic;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import io.github.thebusybiscuit.slimefun4.api.items.HashedArmorpiece;
import io.github.thebusybiscuit.slimefun4.api.items.SlimefunItem;
import io.github.thebusybiscuit.slimefun4.api.player.PlayerProfile;
import io.github.thebusybiscuit.slimefun4.core.services.ExternalResourcePackService;
import io.github.thebusybiscuit.slimefun4.core.services.github.GitHubService;
import io.github.thebusybiscuit.slimefun4.core.services.scheduling.SlimefunScheduler;
import io.github.thebusybiscuit.slimefun4.core.services.scheduling.TaskHandle;
import io.github.thebusybiscuit.slimefun4.implementation.Slimefun;
import io.github.thebusybiscuit.slimefun4.implementation.items.armor.SlimefunArmorPiece;
import java.util.ArrayDeque;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;
import java.util.Queue;
import java.util.UUID;
import java.util.concurrent.RejectedExecutionException;
import java.util.function.Consumer;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.format.NamedTextColor;
import org.bukkit.Material;
import org.bukkit.NamespacedKey;
import org.bukkit.Server;
import org.bukkit.entity.Player;
import org.bukkit.event.player.PlayerJoinEvent;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.PlayerInventory;
import org.bukkit.inventory.meta.Damageable;
import org.bukkit.persistence.PersistentDataType;
import org.bukkit.plugin.PluginManager;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.mockbukkit.mockbukkit.MockBukkit;
import org.mockito.MockedConstruction;
import org.mockito.MockedStatic;

/** Exercises the actual join listener with controlled profile completion and guarded live player state. */
class JoinListenerProfileOwnershipTest {
    private final ItemStack[] armor = new ItemStack[4];
    private final HashedArmorpiece[] cachedArmor = {
        new HashedArmorpiece(), new HashedArmorpiece(), new HashedArmorpiece(), new HashedArmorpiece()
    };
    private final Map<ItemStack, SlimefunArmorPiece> registeredArmor = new IdentityHashMap<>();
    private final Queue<Runnable> profileCallbacks = new ArrayDeque<>();
    private final Queue<Runnable> playerTasks = new ArrayDeque<>();
    private MockedStatic<Slimefun> slimefun;
    private MockedStatic<PlayerProfile> profiles;
    private MockedStatic<SlimefunItem> items;
    private MockedConstruction<ExternalResourcePackService> packs;
    private SlimefunScheduler scheduler;
    private GitHubService github;
    private ExternalResourcePackService packService;
    private JoinListener listener;
    private Player player;
    private PlayerInventory inventory;
    private PlayerProfile profile;
    private PlayerJoinEvent event;
    private boolean owned = true;
    private boolean online = true;
    private boolean valid = true;
    private boolean profileCached = true;
    private boolean retired;
    private boolean rejectScheduling;
    private int inventoryReads;
    private int cacheReads;

    @BeforeEach
    void setup() {
        MockBukkit.mock();
        player = mock(Player.class);
        inventory = mock(PlayerInventory.class);
        profile = mock(PlayerProfile.class);
        when(player.getUniqueId()).thenReturn(UUID.randomUUID());
        when(player.getInventory()).thenAnswer(ignored -> {
            requireOwner();
            inventoryReads++;
            return inventory;
        });
        when(player.isValid()).thenAnswer(ignored -> {
            requireOwner();
            return valid;
        });
        when(player.isOnline()).thenAnswer(ignored -> {
            requireOwner();
            return online;
        });
        when(inventory.getArmorContents()).thenAnswer(ignored -> {
            requireOwner();
            return armor.clone();
        });
        when(profile.getArmor()).thenAnswer(ignored -> {
            requireOwner();
            cacheReads++;
            return cachedArmor;
        });
        scheduler = mock(SlimefunScheduler.class);
        when(scheduler.isOwnedByCurrentRegion(player)).thenAnswer(ignored -> owned);
        when(scheduler.runFor(eq(player), any(Runnable.class))).thenAnswer(invocation -> {
            if (rejectScheduling) throw new RejectedExecutionException("Controlled scheduler rejection");
            if (!retired) playerTasks.add(invocation.getArgument(1));
            return mock(TaskHandle.class);
        });
        github = mock(GitHubService.class);
        slimefun = mockStatic(Slimefun.class);
        slimefun.when(Slimefun::getSchedulerService).thenReturn(scheduler);
        slimefun.when(Slimefun::getGitHubService).thenReturn(github);
        profiles = mockStatic(PlayerProfile.class);
        profiles.when(() -> PlayerProfile.get(eq(player), any())).thenAnswer(invocation -> {
            Consumer<PlayerProfile> callback = invocation.getArgument(1);
            if (profileCached) callback.accept(profile);
            else profileCallbacks.add(() -> callback.accept(profile));
            return profileCached;
        });
        items = mockStatic(SlimefunItem.class);
        items.when(() -> SlimefunItem.getByItem(any())).thenAnswer(invocation -> {
            requireOwner();
            return registeredArmor.get(invocation.getArgument(0));
        });
        packs = mockConstruction(ExternalResourcePackService.class);
        Slimefun plugin = mock(Slimefun.class);
        Server server = mock(Server.class);
        PluginManager pluginManager = mock(PluginManager.class);
        when(plugin.getServer()).thenReturn(server);
        when(server.getPluginManager()).thenReturn(pluginManager);
        listener = new JoinListener(plugin);
        verify(pluginManager).registerEvents(listener, plugin);
        packService = packs.constructed().getFirst();
        event = mock(PlayerJoinEvent.class);
        when(event.getPlayer()).thenReturn(player);
    }

    @AfterEach
    void teardown() {
        try {
            if (packs != null) packs.close();
            if (items != null) items.close();
            if (profiles != null) profiles.close();
            if (slimefun != null) slimefun.close();
        } finally {
            MockBukkit.unmock();
        }
    }

    @Test
    void warmProfileRefreshesAllArmorSlotsInlineAndPreservesItems() {
        ItemStack[] before = new ItemStack[4];
        for (int slot = 0; slot < armor.length; slot++) {
            armor[slot] = registeredArmor(slot, "warm-" + slot);
            before[slot] = armor[slot].clone();
        }

        listener.onJoin(event);

        assertEquals(1, inventoryReads);
        assertEquals(1, cacheReads);
        assertTrue(playerTasks.isEmpty(), "An already-owned warm profile stays inline");
        verify(scheduler, never()).runFor(eq(player), any(Runnable.class));
        for (int slot = 0; slot < armor.length; slot++) {
            assertSame(
                    registeredArmor.get(armor[slot]),
                    cachedArmor[slot].getItem().orElseThrow());
            assertFalse(cachedArmor[slot].hasDiverged(armor[slot]));
            assertEquals(before[slot], armor[slot], "Armor refresh must preserve complete item metadata");
        }
        verifyNotifications();
    }

    @Test
    void coldProfileWaitsForThePlayerOwnerBeforeReadingInventoryOrCache() {
        armor[3] = registeredArmor(3, "cold");
        profileCached = false;
        listener.onJoin(event);
        assertNoArmorAccess();
        verifyNotifications();

        completeProfile(false);

        assertNoArmorAccess();
        assertEquals(1, playerTasks.size());
        runPlayerTasks(true);
        assertEquals(1, inventoryReads);
        assertEquals(1, cacheReads);
        assertSame(registeredArmor.get(armor[3]), cachedArmor[3].getItem().orElseThrow());
        verifyNotifications();
    }

    @Test
    void delayedProfileAlreadyOnOwnerRefreshesInline() {
        armor[0] = registeredArmor(0, "owned-completion");
        profileCached = false;
        listener.onJoin(event);

        completeProfile(true);

        assertEquals(1, inventoryReads);
        assertEquals(1, cacheReads);
        assertTrue(playerTasks.isEmpty());
        assertSame(registeredArmor.get(armor[0]), cachedArmor[0].getItem().orElseThrow());
        verifyNotifications();
    }

    @Test
    void ownerExecutionReadsCurrentArmorAfterBothLoadingAndSchedulingDelays() {
        ItemStack initiating = registeredArmor(3, "initiating");
        ItemStack whileLoading = registeredArmor(3, "while-loading");
        ItemStack current = registeredArmor(3, "current");
        ItemStack before = current.clone();
        assertFalse(current.isSimilar(initiating));
        assertFalse(current.isSimilar(whileLoading));
        armor[3] = initiating;
        profileCached = false;
        listener.onJoin(event);
        armor[3] = whileLoading;

        completeProfile(false);
        armor[3] = current;
        runPlayerTasks(true);

        assertSame(registeredArmor.get(current), cachedArmor[3].getItem().orElseThrow());
        assertFalse(cachedArmor[3].hasDiverged(current));
        assertTrue(cachedArmor[3].hasDiverged(initiating));
        assertTrue(cachedArmor[3].hasDiverged(whileLoading));
        assertEquals(before, current);
        assertEquals(1, inventoryReads);
    }

    @ParameterizedTest
    @CsvSource({"false,true", "true,false", "false,false"})
    void unavailablePlayerAtProfileCompletionDoesNotReadInventory(boolean remainsOnline, boolean remainsValid) {
        armor[3] = registeredArmor(3, "disconnected");
        profileCached = false;
        listener.onJoin(event);
        online = remainsOnline;
        valid = remainsValid;

        completeProfile(true);

        assertNoArmorAccess();
        assertTrue(cachedArmor[3].getItem().isEmpty());
        verifyNotifications();
    }

    @ParameterizedTest
    @CsvSource({"false,true", "true,false", "false,false"})
    void playerBecomingUnavailableWhileQueuedDoesNotReadInventory(boolean remainsOnline, boolean remainsValid) {
        armor[3] = registeredArmor(3, "queued-disconnect");
        profileCached = false;
        listener.onJoin(event);
        completeProfile(false);
        online = remainsOnline;
        valid = remainsValid;

        runPlayerTasks(true);

        assertNoArmorAccess();
        assertTrue(cachedArmor[3].getItem().isEmpty());
    }

    @Test
    void misownedScheduledCallbackDoesNotReadEvenPlayerValidity() {
        profileCached = false;
        listener.onJoin(event);
        completeProfile(false);

        runPlayerTasks(false);

        assertNoArmorAccess();
        verify(player, never()).isValid();
        verify(player, never()).isOnline();
    }

    @Test
    void retiredEntityDoesNotAccessInventoryOrCache() {
        profileCached = false;
        listener.onJoin(event);
        retired = true;

        completeProfile(false);

        assertNoArmorAccess();
        assertTrue(playerTasks.isEmpty());
        verifyNotifications();
    }

    @Test
    void rejectedSchedulingDoesNotAccessInventoryOrCache() {
        profileCached = false;
        listener.onJoin(event);
        rejectScheduling = true;

        assertThrows(RejectedExecutionException.class, () -> completeProfile(false));

        assertNoArmorAccess();
        assertTrue(playerTasks.isEmpty());
        verifyNotifications();
    }

    @ParameterizedTest
    @ValueSource(strings = {"empty", "air", "vanilla"})
    void nonSlimefunArmorRetainsExistingJoinCacheBehavior(String kind) {
        armor[3] = switch (kind) {
            case "air" -> new ItemStack(Material.AIR);
            case "vanilla" -> new ItemStack(Material.DIAMOND_HELMET);
            default -> null;
        };

        listener.onJoin(event);

        assertEquals(1, inventoryReads);
        assertEquals(1, cacheReads);
        assertTrue(cachedArmor[3].getItem().isEmpty());
        verifyNotifications();
    }

    @Test
    void pendingProfileDoesNotDelayJoinNotifications() {
        profileCached = false;

        listener.onJoin(event);

        assertEquals(1, profileCallbacks.size());
        assertNoArmorAccess();
        verifyNotifications();
    }

    private void requireOwner() {
        assertTrue(owned, "Join profile completion accessed live armor outside the player owner");
    }

    private void completeProfile(boolean completionOwned) {
        owned = completionOwned;
        assertEquals(1, profileCallbacks.size());
        profileCallbacks.remove().run();
    }

    private void runPlayerTasks(boolean executionOwned) {
        owned = executionOwned;
        assertEquals(1, playerTasks.size());
        playerTasks.remove().run();
    }

    private void assertNoArmorAccess() {
        assertEquals(0, inventoryReads);
        assertEquals(0, cacheReads);
        verify(inventory, never()).getArmorContents();
    }

    private void verifyNotifications() {
        verify(packService, times(1)).sendIfEnabled(player);
        verify(github, times(1)).notifyUpdateIfAvailable(player);
    }

    private ItemStack registeredArmor(int slot, String marker) {
        Material material =
                switch (slot) {
                    case 0 -> Material.DIAMOND_BOOTS;
                    case 1 -> Material.DIAMOND_LEGGINGS;
                    case 2 -> Material.DIAMOND_CHESTPLATE;
                    default -> Material.DIAMOND_HELMET;
                };
        ItemStack stack = new ItemStack(material);
        stack.editMeta(meta -> {
            meta.displayName(Component.text(marker, NamedTextColor.GOLD));
            // MockBukkit's stack hash includes lore but omits names and PDC. Distinct lore also keeps the cache
            // replacement checks independent of that test-runtime hash collision.
            meta.lore(List.of(Component.text("Unchanged join fixture " + marker, NamedTextColor.AQUA)));
            meta.getPersistentDataContainer()
                    .set(new NamespacedKey("join_fixture", "owner"), PersistentDataType.STRING, marker);
            ((Damageable) meta).setDamage(13);
        });
        registeredArmor.put(stack, mock(SlimefunArmorPiece.class));
        return stack;
    }
}
