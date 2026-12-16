package io.github.thebusybiscuit.slimefun4.core.commands.subcommands;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.format.NamedTextColor;
import net.kyori.adventure.text.format.TextDecoration;
import org.bukkit.Material;
import org.bukkit.NamespacedKey;
import org.bukkit.inventory.ItemStack;
import org.bukkit.persistence.PersistentDataType;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockbukkit.mockbukkit.MockBukkit;

class TestGiveCommandTemplateParity {

    private static final NamespacedKey ID = new NamespacedKey("slimefun", "slimefun_item");
    private static final NamespacedKey OWNER = new NamespacedKey("addon", "owner");

    @BeforeEach
    void setup() {
        MockBukkit.mock();
    }

    @AfterEach
    void cleanup() {
        MockBukkit.unmock();
    }

    private static ItemStack registered(String id) {
        ItemStack item = new ItemStack(Material.GILDED_BLACKSTONE);
        item.editMeta(meta -> {
            meta.displayName(Component.text("Mob Simulation Chamber", NamedTextColor.GOLD)
                    .decoration(TextDecoration.ITALIC, false));
            meta.lore(List.of(
                    Component.text("Simulates mobs using mob data card."),
                    Component.text("Generates mob drops and experience.")));
            meta.getPersistentDataContainer().set(ID, PersistentDataType.STRING, id);
            meta.getPersistentDataContainer().set(OWNER, PersistentDataType.LONG, 12345L);
        });
        return item;
    }

    @Test
    void commandAndGuideCloneAreIdenticalForRegisteredTypedMetadata() {
        ItemStack template = registered("IE_MOB_SIMULATION_CHAMBER");
        byte[] before = template.serializeAsBytes();
        ItemStack guide = template.clone();
        ItemStack given = GiveCommand.cloneRegisteredItemForGrant(template, 1);

        assertTrue(guide.isSimilar(given));
        assertArrayEquals(guide.serializeAsBytes(), given.serializeAsBytes());
        assertArrayEquals(before, template.serializeAsBytes());
        assertEquals(
                "IE_MOB_SIMULATION_CHAMBER",
                given.getItemMeta().getPersistentDataContainer().get(ID, PersistentDataType.STRING));
        assertEquals(
                12345L,
                given.getItemMeta()
                        .getPersistentDataContainer()
                        .get(OWNER, PersistentDataType.LONG)
                        .longValue());
    }

    @Test
    void quantityChangesOnlyTheGrantAndNotAnyRegisteredOrFunctionalMetadata() {
        ItemStack template = registered("IE_MOB_DATA_CARD_EMPTY");
        byte[] before = template.serializeAsBytes();
        ItemStack guide = template.clone();
        ItemStack given = GiveCommand.cloneRegisteredItemForGrant(template, 37);

        assertEquals(1, template.getAmount());
        assertEquals(37, given.getAmount());
        assertTrue(given.isSimilar(guide));
        given.setAmount(1);
        assertArrayEquals(guide.serializeAsBytes(), given.serializeAsBytes());
        assertArrayEquals(before, template.serializeAsBytes());
    }

    @Test
    void customCloneHookIsUsedInsteadOfWrappingUnclonedTemplate() {
        AtomicInteger cloneCalls = new AtomicInteger();
        ItemStack template = new ItemStack(Material.PAPER) {
            @Override
            public ItemStack clone() {
                cloneCalls.incrementAndGet();
                ItemStack copy = super.clone();
                copy.editMeta(meta -> meta.getPersistentDataContainer()
                        .set(new NamespacedKey("addon", "clone_hook"), PersistentDataType.LONG, 9876L));
                return copy;
            }
        };
        template.editMeta(
                meta -> meta.getPersistentDataContainer().set(ID, PersistentDataType.STRING, "IE_MOB_DATA_CARD_EMPTY"));

        ItemStack guide = template.clone();
        ItemStack given = GiveCommand.cloneRegisteredItemForGrant(template, 12);

        assertEquals(2, cloneCalls.get());
        assertTrue(guide.isSimilar(given));
        assertEquals(12, given.getAmount());
        assertEquals(
                9876L,
                given.getItemMeta()
                        .getPersistentDataContainer()
                        .get(new NamespacedKey("addon", "clone_hook"), PersistentDataType.LONG)
                        .longValue());
        assertFalse(template.getItemMeta().getPersistentDataContainer().has(new NamespacedKey("addon", "clone_hook")));
        assertEquals(1, template.getAmount());
    }

    @Test
    void distinctIdsAndTypedPdcValuesRemainDifferentEvenForSameMaterial() {
        ItemStack first = registered("IE_MOB_DATA_CARD_EMPTY");
        ItemStack other = registered("IE_MOB_SIMULATION_CHAMBER");
        ItemStack firstGrant = GiveCommand.cloneRegisteredItemForGrant(first, 1);
        ItemStack otherGrant = GiveCommand.cloneRegisteredItemForGrant(other, 1);
        assertNotEquals(
                firstGrant.getItemMeta().getPersistentDataContainer().get(ID, PersistentDataType.STRING),
                otherGrant.getItemMeta().getPersistentDataContainer().get(ID, PersistentDataType.STRING));
        assertFalse(firstGrant.isSimilar(otherGrant));

        other.editMeta(meta -> {
            meta.getPersistentDataContainer().set(ID, PersistentDataType.STRING, "IE_MOB_DATA_CARD_EMPTY");
            meta.getPersistentDataContainer().set(OWNER, PersistentDataType.INTEGER, 12345);
        });
        ItemStack typedGrant = GiveCommand.cloneRegisteredItemForGrant(other, 1);
        assertFalse(firstGrant.isSimilar(typedGrant));
        assertTrue(typedGrant.getItemMeta().getPersistentDataContainer().has(OWNER, PersistentDataType.INTEGER));
        assertFalse(typedGrant.getItemMeta().getPersistentDataContainer().has(OWNER, PersistentDataType.LONG));
    }

    @Test
    void invalidAmountsAreRefusedBeforeCallingAnyCloneHook() {
        AtomicInteger clones = new AtomicInteger();
        ItemStack template = new ItemStack(Material.PAPER) {
            @Override
            public ItemStack clone() {
                clones.incrementAndGet();
                return super.clone();
            }
        };
        assertThrows(IllegalArgumentException.class, () -> GiveCommand.cloneRegisteredItemForGrant(template, 0));
        assertThrows(IllegalArgumentException.class, () -> GiveCommand.cloneRegisteredItemForGrant(template, -1));
        assertEquals(0, clones.get());
        assertEquals(1, template.getAmount());
    }
}
