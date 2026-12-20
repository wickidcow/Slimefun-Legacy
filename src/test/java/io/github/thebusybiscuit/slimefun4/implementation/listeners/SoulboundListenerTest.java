package io.github.thebusybiscuit.slimefun4.implementation.listeners;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotSame;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.mockStatic;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import io.github.thebusybiscuit.slimefun4.implementation.Slimefun;
import io.github.thebusybiscuit.slimefun4.utils.SlimefunUtils;
import java.util.ArrayList;
import java.util.List;
import org.bukkit.Material;
import org.bukkit.NamespacedKey;
import org.bukkit.Server;
import org.bukkit.World;
import org.bukkit.enchantments.Enchantment;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.entity.PlayerDeathEvent;
import org.bukkit.event.player.PlayerRespawnEvent;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.PlayerInventory;
import org.bukkit.persistence.PersistentDataType;
import org.bukkit.plugin.PluginManager;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockbukkit.mockbukkit.MockBukkit;
import org.mockito.MockedStatic;

class SoulboundListenerTest {
    private final List<ItemStack> drops = new ArrayList<>();
    private final List<ItemStack> retained = new ArrayList<>();
    private final ItemStack[] slots = new ItemStack[41];
    private PlayerDeathEvent death;
    private SoulboundListener listener;
    private World world;
    private MockedStatic<SlimefunUtils> utils;

    @BeforeEach
    void setup() {
        MockBukkit.mock();
        Slimefun plugin = mock(Slimefun.class);
        Server server = mock(Server.class);
        when(plugin.getServer()).thenReturn(server);
        when(server.getPluginManager()).thenReturn(mock(PluginManager.class));
        listener = new SoulboundListener(plugin);
        world = mock(World.class);
        Player player = mock(Player.class);
        PlayerInventory inventory = mock(PlayerInventory.class);
        when(inventory.getContents()).thenReturn(slots);
        when(player.getInventory()).thenReturn(inventory);
        when(player.getWorld()).thenReturn(world);
        death = mock(PlayerDeathEvent.class);
        when(death.getEntity()).thenReturn(player);
        when(death.getDrops()).thenReturn(drops);
        when(death.getItemsToKeep()).thenReturn(retained);
        utils = mockStatic(SlimefunUtils.class);
    }

    @AfterEach
    void cleanup() {
        if (utils != null) utils.close();
        MockBukkit.unmock();
    }

    private void soulbound(int slot, ItemStack item) {
        slots[slot] = item;
        utils.when(() -> SlimefunUtils.isSoulbound(item, world)).thenReturn(true);
    }

    @Test
    void keepsArmorAndOffhandBackpackWithExactIdentityDuringDeath() {
        ItemStack pack = backpack("held");
        ItemStack other = backpack("other");
        ItemStack boots = new ItemStack(Material.DIAMOND_BOOTS);
        soulbound(40, pack);
        soulbound(36, boots);
        drops.addAll(List.of(other, pack.clone(), boots.clone()));
        listener.onDamage(death);
        assertEquals(List.of(other), drops);
        assertEquals(List.of(boots, pack), retained);
        assertNotSame(pack, retained.get(1));
        pack.setAmount(2);
        assertEquals(1, retained.get(1).getAmount());
    }

    private ItemStack backpack(String id) {
        ItemStack item = new ItemStack(Material.PLAYER_HEAD);
        item.editMeta(meta -> meta.getPersistentDataContainer()
                .set(new NamespacedKey("slimefun", "backpack_uuid"), PersistentDataType.STRING, id));
        return item;
    }

    @Test
    void accountsForEachIdenticalStackAlreadyRetainedByAnotherPluginOnce() {
        ItemStack stack = new ItemStack(Material.DIAMOND, 5);
        ItemStack unrelated = new ItemStack(Material.BOOK);
        soulbound(0, stack);
        soulbound(2, stack.clone());
        retained.addAll(List.of(unrelated, stack.clone()));
        drops.add(stack.clone());
        listener.onDamage(death);
        listener.onDamage(death);
        assertEquals(List.of(unrelated, stack, stack), retained);
        assertTrue(drops.isEmpty());
    }

    @Test
    void consumesOnlyMatchingCopiesWhenEarlierListenerLeftADrop() {
        ItemStack sword = new ItemStack(Material.DIAMOND_SWORD);
        soulbound(2, sword);
        retained.add(sword.clone());
        drops.add(sword.clone());
        listener.onDamage(death);
        assertEquals(List.of(sword), retained);
        assertTrue(drops.isEmpty());
    }

    @Test
    void neverRecreatesMissingOrChangedDropsOrClaimsBonusLoot() {
        ItemStack pack = backpack("grave");
        ItemStack replacement = backpack("bonus");
        ItemStack split = new ItemStack(Material.DIAMOND, 3);
        soulbound(0, pack);
        soulbound(1, new ItemStack(Material.DIAMOND, 4));
        drops.addAll(List.of(replacement, split));
        listener.onDamage(death);
        assertEquals(List.of(replacement, split), drops);
        assertTrue(retained.isEmpty());
    }

    @Test
    void preservesLegacyPrecedenceForVanishingSoulboundGear() {
        ItemStack boots = new ItemStack(Material.DIAMOND_BOOTS);
        boots.addUnsafeEnchantment(Enchantment.VANISHING_CURSE, 1);
        soulbound(36, boots);
        listener.onDamage(death);
        assertEquals(List.of(boots), retained);
        assertTrue(drops.isEmpty());
    }

    @Test
    void respectsWorldRestrictionsAndKeepInventory() {
        ItemStack sword = new ItemStack(Material.DIAMOND_SWORD);
        slots[0] = sword;
        drops.add(sword.clone());
        listener.onDamage(death);
        assertEquals(List.of(sword), drops);
        assertTrue(retained.isEmpty());
        soulbound(0, sword);
        when(death.getKeepInventory()).thenReturn(true);
        listener.onDamage(death);
        assertEquals(List.of(sword), drops);
        assertTrue(retained.isEmpty());
    }

    @Test
    void ignoresCancelledDeathsAndNeverWritesOnRespawn() throws ReflectiveOperationException {
        EventHandler handler = SoulboundListener.class
                .getMethod("onDamage", PlayerDeathEvent.class)
                .getAnnotation(EventHandler.class);
        assertTrue(handler.ignoreCancelled());
        assertEquals(EventPriority.HIGHEST, handler.priority());
        assertFalse(SoulboundListener.class
                .getMethod("onRespawn", PlayerRespawnEvent.class)
                .isAnnotationPresent(EventHandler.class));
        when(death.getKeepInventory()).thenReturn(true);
        listener.onDamage(death);
        verify(death, never()).getEntity();
    }
}
