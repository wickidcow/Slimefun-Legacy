package io.github.wickidcow.validation;

import io.github.thebusybiscuit.slimefun4.api.events.AsyncProfileLoadEvent;
import io.github.thebusybiscuit.slimefun4.api.events.PlayerRightClickEvent;
import io.github.thebusybiscuit.slimefun4.api.events.ResearchUnlockEvent;
import io.github.thebusybiscuit.slimefun4.api.items.SlimefunItem;
import io.github.thebusybiscuit.slimefun4.api.player.PlayerProfile;
import io.github.thebusybiscuit.slimefun4.api.researches.Research;
import io.github.thebusybiscuit.slimefun4.implementation.Slimefun;
import io.github.thebusybiscuit.slimefun4.implementation.items.magical.KnowledgeTome;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.format.NamedTextColor;
import org.bukkit.Bukkit;
import org.bukkit.GameMode;
import org.bukkit.NamespacedKey;
import org.bukkit.block.BlockFace;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.HandlerList;
import org.bukkit.event.Listener;
import org.bukkit.event.block.Action;
import org.bukkit.event.player.PlayerInteractEvent;
import org.bukkit.inventory.EquipmentSlot;
import org.bukkit.inventory.ItemStack;
import org.bukkit.persistence.PersistentDataType;
import org.bukkit.plugin.Plugin;

/** Isolated item-handler checks after the independent monitor and automatic-repair proofs. */
final class NativeKnowledgeTomeProbe implements Listener {
    private static final int SLOT = 6;
    private static final NamespacedKey PAYLOAD = new NamespacedKey("knowledgeprobe", "typed_payload");
    private static final NamespacedKey SERIAL = new NamespacedKey("knowledgeprobe", "typed_serial");
    private final Player player;
    private final Plugin plugin;
    private final Map<String, Object> receipt = new LinkedHashMap<>();
    private final AtomicReference<Throwable> eventFailure = new AtomicReference<>();
    private volatile Gate gate;
    private KnowledgeTome tome;
    private Research research;
    private PlayerProfile recipient;
    private byte[] templateBefore;
    private ItemStack originalSlot;
    private ItemStack originalOffhand;
    private int originalHeldSlot;
    private GameMode originalMode;
    private boolean originalResearch;
    private boolean initialized;
    private int unlockEvents;
    private int unlockCalls;

    private NativeKnowledgeTomeProbe(Plugin plugin, Player player) {
        this.plugin = plugin;
        this.player = player;
    }

    static CompletableFuture<Map<String, Object>> exercise(Plugin plugin, Player player) {
        var probe = new NativeKnowledgeTomeProbe(plugin, player);
        CompletableFuture<Map<String, Object>> result = new CompletableFuture<>();
        probe.run().whenComplete((receipt, failure) -> {
            Gate pending = probe.gate;
            if (pending != null) pending.release.countDown();
            probe.owned(() -> {
                HandlerList.unregisterAll(probe);
                if (probe.initialized) {
                    player.getInventory().setItem(SLOT, probe.originalSlot);
                    player.getInventory().setItemInOffHand(probe.originalOffhand);
                    player.getInventory().setHeldItemSlot(probe.originalHeldSlot);
                    player.setGameMode(probe.originalMode);
                    probe.recipient.setResearched(probe.research, probe.originalResearch);
                    probe.research.disable();
                }
                return null;
            }, 1).whenComplete((ignored, restoreFailure) -> {
                if (failure != null) result.completeExceptionally(failure);
                else if (restoreFailure != null) result.completeExceptionally(restoreFailure);
                else result.complete(receipt);
            });
        });
        return result;
    }

    private CompletableFuture<Map<String, Object>> run() {
        return owned(() -> {
            require(!Slimefun.getItemDoctorService().getLiveIdentityMonitor().snapshot().running(),
                    "Knowledge Tome phase requires the independent monitor to be stopped");
            SlimefunItem registered = SlimefunItem.getById("TOME_OF_KNOWLEDGE_SHARING");
            require(registered instanceof KnowledgeTome, "Registered Knowledge Tome is absent");
            tome = (KnowledgeTome) registered;
            templateBefore = tome.getItem().serializeAsBytes();
            recipient = Slimefun.getRegistry().getPlayerProfiles().get(player.getUniqueId());
            require(recipient != null && !recipient.isMarkedForDeletion(), "Recipient profile is not ready");
            research = new OwnerCheckedResearch();
            research.register();
            require(research.isEnabled(), "Native research fixture is disabled");
            originalSlot = player.getInventory().getItem(SLOT);
            if (originalSlot != null) originalSlot = originalSlot.clone();
            originalOffhand = player.getInventory().getItemInOffHand().clone();
            originalHeldSlot = player.getInventory().getHeldItemSlot();
            originalMode = player.getGameMode();
            originalResearch = recipient.hasUnlocked(research);
            initialized = true;
            Bukkit.getPluginManager().registerEvents(this, plugin);
            return null;
        }, 1).thenCompose(ignored -> coldCase("survival", GameMode.SURVIVAL, 37, 1, false))
                .thenCompose(ignored -> cachedCase())
                .thenCompose(ignored -> coldCase("replaced", GameMode.SURVIVAL, 37, 1, true))
                .thenCompose(ignored -> coldCase("creative", GameMode.CREATIVE, 37, 1, false))
                .thenCompose(ignored -> cachedCreativeOffhandCase())
                .thenCompose(ignored -> coldCase("competing", GameMode.SURVIVAL, 1, 2, false))
                .thenCompose(ignored -> owned(() -> {
                    assertEvents();
                    require(Arrays.equals(templateBefore, tome.getItem().serializeAsBytes()),
                            "Knowledge Tome mutated its registered template");
                    receipt.put("registered_template_bytes_preserved", true);
                    receipt.put("research_events_on_player_owner", true);
                    receipt.put("direct_tome_research_calls_on_player_owner", true);
                    return Map.copyOf(receipt);
                }, 1));
    }

    private CompletableFuture<Void> coldCase(String name, GameMode mode, int amount, int uses, boolean replace) {
        return owned(() -> {
            Gate next = new Gate(UUID.randomUUID());
            require(!Slimefun.getRegistry().getPlayerProfiles().containsKey(next.owner),
                    "Disposable owner unexpectedly cached");
            gate = next;
            prepare(mode, next.owner, amount);
            for (int index = 0; index < uses; index++) use();
            // The asynchronous load event is held below until owner-local case setup completes.
            require(!PlayerProfile.fromUUID(next.owner, profile -> {
                try {
                    require(!Slimefun.getSchedulerService().isOwnedByCurrentRegion(player),
                            "Cold profile completion did not run on the database callback thread");
                    require(profile.getResearches().contains(research), "Loaded source research fixture is absent");
                    next.completed.complete(null);
                } catch (Throwable failure) { next.completed.completeExceptionally(failure); }
            }), "The cold profile request was served from cache");
            return next;
        }, 1).thenCompose(next -> next.loaded.orTimeout(15, TimeUnit.SECONDS)
                .thenCompose(ignored -> owned(() -> {
                    require(!recipient.hasUnlocked(research), "Research granted before the source profile completed");
                    require(Arrays.equals(next.before, bytes(player.getInventory().getItem(SLOT))),
                            "Tome consumed before source load completion");
                    if (replace) {
                        ItemStack changed = player.getInventory().getItem(SLOT).clone();
                        changed.editMeta(meta -> meta.getPersistentDataContainer()
                                .set(SERIAL, PersistentDataType.LONG, 9007199254740987L));
                        player.getInventory().setItem(SLOT, changed);
                        next.replacement = bytes(changed);
                    }
                    next.release.countDown();
                    return null;
                }, 1)).thenCompose(ignored -> next.completed.orTimeout(15, TimeUnit.SECONDS))
                .thenCompose(ignored -> owned(() -> {
                    assertEvents();
                    ItemStack actual = player.getInventory().getItem(SLOT);
                    if (replace) {
                        require(Arrays.equals(next.replacement, bytes(actual)),
                                "A replacement tome with different typed data was consumed");
                        require(!recipient.hasUnlocked(research) && unlockEvents == 0 && unlockCalls == 0,
                                "Research granted without the initiating tome");
                        receipt.put("replacement_typed_bytes_preserved", true);
                        receipt.put("missing_initiating_tome_does_not_grant", true);
                    } else {
                        require(recipient.hasUnlocked(research) && unlockEvents == 1 && unlockCalls == 1,
                                "Native Tome did not grant exactly one owned research event: " + name);
                        int expectedAmount = mode == GameMode.CREATIVE ? amount : amount - 1;
                        ItemStack expected = ItemStack.deserializeBytes(next.before);
                        expected.setAmount(expectedAmount);
                        require(expectedAmount == 0 ? actual == null || actual.isEmpty()
                                        : Arrays.equals(bytes(expected), bytes(actual)),
                                "Native Tome quantity or typed metadata changed unexpectedly: " + name);
                        if (name.equals("survival")) {
                            receipt.put("uncached_database_callback_exercised", true);
                            receipt.put("survival_exact_one_item_and_metadata_preserved", true);
                        } else if (name.equals("creative")) {
                            receipt.put("creative_research_without_consumption", true);
                        } else {
                            receipt.put("competing_uses_single_tome_conserved", true);
                        }
                    }
                    return null;
                }, 6)));
    }

    private CompletableFuture<Void> cachedCase() {
        return owned(() -> {
            Gate previous = gate;
            require(previous != null && previous.completed.isDone(), "Cached source fixture is absent");
            prepare(GameMode.SURVIVAL, previous.owner, 37);
            byte[] before = bytes(player.getInventory().getItem(SLOT));
            require(PlayerProfile.fromUUID(previous.owner, profile ->
                    require(profile.getResearches().contains(research), "Cached source research is absent")),
                    "Expected warm profile was not cached");
            use();
            return before;
        }, 1).thenCompose(before -> owned(() -> {
            ItemStack expected = ItemStack.deserializeBytes(before);
            expected.setAmount(36);
            require(Arrays.equals(bytes(expected), bytes(player.getInventory().getItem(SLOT)))
                            && recipient.hasUnlocked(research) && unlockEvents == 1 && unlockCalls == 1,
                    "Cached Knowledge Tome transfer failed its quantity, metadata or research contract");
            receipt.put("cached_owner_transfer_preserved", true);
            return null;
        }, 6));
    }

    private CompletableFuture<Void> cachedCreativeOffhandCase() {
        return owned(() -> {
            prepare(GameMode.CREATIVE, gate.owner, 37);
            ItemStack item = player.getInventory().getItem(SLOT).clone();
            player.getInventory().setItem(SLOT, null);
            player.getInventory().setItemInOffHand(item);
            require(!player.getInventory().containsAtLeast(item, 1),
                    "Creative off-hand fixture has an unintended storage copy");
            require(PlayerProfile.fromUUID(gate.owner, profile ->
                    require(profile.getResearches().contains(research), "Cached creative research is absent")),
                    "Creative off-hand fixture unexpectedly loaded its owner");
            PlayerInteractEvent original = new PlayerInteractEvent(player, Action.RIGHT_CLICK_AIR,
                    player.getInventory().getItemInOffHand(), null, BlockFace.SELF, EquipmentSlot.OFF_HAND);
            tome.getItemHandler().onRightClick(new PlayerRightClickEvent(original));
            return bytes(item);
        }, 1).thenCompose(before -> owned(() -> {
            require(Arrays.equals(before, bytes(player.getInventory().getItemInOffHand()))
                            && recipient.hasUnlocked(research) && unlockEvents == 1 && unlockCalls == 1,
                    "Creative off-hand Tome failed its existing no-cost transfer contract");
            player.getInventory().setItemInOffHand(originalOffhand);
            receipt.put("creative_offhand_transfer_preserved", true);
            return null;
        }, 6));
    }

    private void prepare(GameMode mode, UUID owner, int amount) {
        assertEvents();
        recipient.setResearched(research, false);
        require(!recipient.hasUnlocked(research), "Native research reset did not take effect");
        unlockEvents = 0;
        unlockCalls = 0;
        player.setGameMode(mode);
        ItemStack item = ItemStack.deserializeBytes(templateBefore);
        item.setAmount(amount);
        item.editMeta(meta -> {
            List<Component> original = meta.lore();
            require(original != null && original.size() >= 2, "Native Tome owner lore is absent");
            List<Component> lore = new ArrayList<>(original);
            lore.set(0, Component.text("Owner: Native fixture", NamedTextColor.GRAY));
            lore.set(1, Component.text(owner.toString(), NamedTextColor.BLACK));
            lore.add(Component.text("Keep this native component", NamedTextColor.AQUA).insertion("native-tome-lore"));
            meta.lore(lore);
            meta.getPersistentDataContainer().set(PAYLOAD, PersistentDataType.BYTE_ARRAY, new byte[] {4, -1, 0, 71});
            meta.getPersistentDataContainer().set(SERIAL, PersistentDataType.LONG, 9007199254740989L);
        });
        player.getInventory().setItem(SLOT, item);
        player.getInventory().setHeldItemSlot(SLOT);
        gate.before = bytes(item);
    }

    private void use() {
        PlayerInteractEvent original = new PlayerInteractEvent(player, Action.RIGHT_CLICK_AIR,
                player.getInventory().getItem(SLOT), null, BlockFace.SELF, EquipmentSlot.HAND);
        tome.getItemHandler().onRightClick(new PlayerRightClickEvent(original));
    }

    @EventHandler
    public void onLoad(AsyncProfileLoadEvent event) {
        Gate current = gate;
        if (current == null || !event.getPlayerUUID().equals(current.owner)) return;
        try {
            require(!Slimefun.getSchedulerService().isOwnedByCurrentRegion(player),
                    "Native cold profile load did not leave the player owner");
            // This documented event hook supplies a controlled source research set; the actual
            // database load, callback dispatch, recipient inventory and unlock path remain native.
            event.setProfile(new PlayerProfile(event.getProfile().getOwner(), 0, new HashSet<>(Set.of(research))));
            current.loaded.complete(null);
            require(current.release.await(15, TimeUnit.SECONDS), "Native profile-load gate was not released");
        } catch (Throwable failure) {
            eventFailure.compareAndSet(null, failure);
            current.loaded.completeExceptionally(failure);
            current.completed.completeExceptionally(failure);
        }
    }

    @EventHandler
    public void onResearch(ResearchUnlockEvent event) {
        if (!event.getPlayer().getUniqueId().equals(player.getUniqueId()) || event.getResearch() != research) return;
        try {
            require(Slimefun.getSchedulerService().isOwnedByCurrentRegion(player),
                    "Native research event ran outside the recipient owner");
            unlockEvents++;
        } catch (Throwable failure) { eventFailure.compareAndSet(null, failure); }
    }

    private void assertEvents() {
        Throwable failure = eventFailure.get();
        if (failure != null) throw new IllegalStateException("Native Knowledge Tome event failed", failure);
    }

    private <T> CompletableFuture<T> owned(Callable<T> action, long delay) {
        CompletableFuture<T> result = new CompletableFuture<>();
        try {
            var task = Slimefun.getSchedulerService().runForLater(player, () -> {
                try {
                    require(Slimefun.getSchedulerService().isOwnedByCurrentRegion(player)
                                    && player.isOnline() && player.isValid(),
                            "Native Knowledge Tome lost the recipient owner");
                    result.complete(action.call());
                } catch (Throwable failure) { result.completeExceptionally(failure); }
            }, () -> result.completeExceptionally(new IllegalStateException("Native Tome recipient retired")), delay);
            if (task.isCancelled()) result.completeExceptionally(new IllegalStateException("Native Tome task rejected"));
        } catch (Throwable failure) { result.completeExceptionally(failure); }
        return result;
    }

    private static byte[] bytes(ItemStack item) {
        return item == null || item.isEmpty() ? new byte[0] : item.serializeAsBytes();
    }

    private static void require(boolean condition, String message) {
        if (!condition) throw new IllegalStateException(message);
    }

    private static final class Gate {
        final UUID owner;
        final CountDownLatch release = new CountDownLatch(1);
        final CompletableFuture<Void> loaded = new CompletableFuture<>();
        final CompletableFuture<Void> completed = new CompletableFuture<>();
        byte[] before;
        byte[] replacement;
        Gate(UUID owner) { this.owner = owner; }
    }

    /** Observe the direct Tome continuation before the ordinary research task reschedules itself. */
    private final class OwnerCheckedResearch extends Research {
        OwnerCheckedResearch() {
            super(new NamespacedKey(plugin, "native_tome_ownership"), 910001, "Native Tome ownership", 0);
        }

        @Override
        public void unlock(Player recipientPlayer, boolean instant) {
            if (!Slimefun.getSchedulerService().isOwnedByCurrentRegion(recipientPlayer)) {
                IllegalStateException failure = new IllegalStateException(
                        "Native Knowledge Tome continuation called Research.unlock outside the player owner");
                eventFailure.compareAndSet(null, failure);
                throw failure;
            }
            unlockCalls++;
            super.unlock(recipientPlayer, instant);
        }
    }
}
