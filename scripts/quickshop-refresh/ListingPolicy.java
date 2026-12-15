package local.refresh;

import static io.papermc.paper.datacomponent.DataComponentTypes.CUSTOM_MODEL_DATA;
import static io.papermc.paper.datacomponent.DataComponentTypes.CUSTOM_NAME;
import static io.papermc.paper.datacomponent.DataComponentTypes.LORE;

import io.github.thebusybiscuit.slimefun4.api.items.SlimefunItem;
import io.github.thebusybiscuit.slimefun4.implementation.Slimefun;
import io.papermc.paper.datacomponent.item.CustomModelData;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.*;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.TextComponent;
import net.kyori.adventure.text.serializer.plain.PlainTextComponentSerializer;
import org.bukkit.NamespacedKey;
import org.bukkit.inventory.ItemStack;
import org.bukkit.persistence.PersistentDataType;

/** Detached native comparison. Only copy the approved components onto a clone of the historical stack. */
final class ListingPolicy {
    private static final NamespacedKey KEY = new NamespacedKey("slimefun", "slimefun_item");
    private static final Properties ALIASES = aliases();

    private static final Map<String, Integer> TARGETS = targets();

    private static Map<String, Integer> targets() {
        try (var stream = Slimefun.class.getResourceAsStream("/item-models.yml")) {
            var bytes = Objects.requireNonNull(stream).readAllBytes();
            if (!hash(bytes).equals("b7f8a5c3fc7ff2d1f377c84c4d7792301fbc0dde313dc28da0a93abcdf01972c"))
                throw new IllegalStateException("Unrecognized v84 item map");
            Map<String, Integer> map = new HashMap<>();
            for (String line : new String(bytes, java.nio.charset.StandardCharsets.UTF_8)
                    .lines()
                    .toList()) {
                if (line.matches("[A-Z0-9_]+: [1-9][0-9]*")) {
                    String[] fields = line.split(": ");
                    map.put(fields[0], Integer.valueOf(fields[1]));
                }
            }
            return Map.copyOf(map);
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    record Result(String status, String id, ItemStack replacement) {}

    private static Properties aliases() {
        try (var stream = Slimefun.class.getResourceAsStream("/item-model-refresh-aliases.properties")) {
            var data = Objects.requireNonNull(stream).readAllBytes();
            if (!hash(data).equals("4ded13d775a897eb892b1191e872d393afff0bf432d2bed4b63d4540651fac8b")) {
                throw new IllegalStateException("Unrecognized v84 model table");
            }
            Properties properties = new Properties();
            properties.load(new java.io.ByteArrayInputStream(data));
            return properties;
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    static String hash(byte[] bytes) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(bytes));
        } catch (NoSuchAlgorithmException impossible) {
            throw new IllegalStateException(impossible);
        }
    }

    static String id(ItemStack stack) {
        if (stack == null || stack.getType().isAir()) return null;
        var data = stack.getItemMeta().getPersistentDataContainer();
        return data.has(KEY) && !data.has(KEY, PersistentDataType.STRING)
                ? "?"
                : data.get(KEY, PersistentDataType.STRING);
    }

    static byte[] bytes(ItemStack stack) {
        var data = stack.serializeAsBytes();
        if (data.length > 262144 || stack.getAmount() < 1) throw new IllegalArgumentException("Unsafe item");
        return data;
    }

    static ItemStack detached(ItemStack stack) {
        var data = bytes(stack);
        var clean = ItemStack.deserializeBytes(data);
        if (!Arrays.equals(data, bytes(clean))
                || stack.getType() != clean.getType()
                || stack.getAmount() != clean.getAmount()) throw new IllegalArgumentException("Unstable native item");
        return clean;
    }

    static boolean same(ItemStack a, ItemStack b) {
        return a.getAmount() == b.getAmount() && a.isSimilar(b) && b.isSimilar(a) && Arrays.equals(bytes(a), bytes(b));
    }

    static Result inspect(ItemStack input) {
        String id = id(input);
        if (id == null) return new Result("OTHER", "-", null);
        if (!id.matches("[A-Z0-9_]{1,120}")) return new Result("INVALID_ID", "-", null);
        var registered = SlimefunItem.getById(id);
        if (registered == null || registered.isDisabled()) return new Result("UNAVAILABLE", id, null);
        var old = detached(input);
        var fresh = detached(registered.getItem().clone());
        if (!id.equals(registered.getId()) || !id.equals(id(fresh)) || old.getType() != fresh.getType()) {
            return new Result("IDENTITY", id, null);
        }
        if (old.getAmount() > old.getMaxStackSize()) return new Result("OVERSTACK", id, null);
        fresh.setAmount(old.getAmount());
        var recipe = detached(registered.getRecipeOutput().clone());
        recipe.setAmount(old.getAmount());
        if (!same(fresh, recipe)) return new Result("RECIPE_DIFFERS", id, null);
        if (same(old, fresh)) return new Result("CURRENT", id, null);
        if (id.startsWith("DK2_")
                || id.startsWith("IE_MOB_DATA_CARD")
                || id.contains("BACKPACK")
                || id.startsWith("NTW_REMOTE")
                || id.contains("QUANTUM_STORAGE")) return new Result("PRIVATE_STORAGE_OR_VARIANT", id, null);
        if (!plain(old).equals(plain(fresh))) return new Result("WORDING", id, null);
        boolean model = !Objects.equals(old.getData(CUSTOM_MODEL_DATA), fresh.getData(CUSTOM_MODEL_DATA));
        if (model && old.isDataOverridden(CUSTOM_MODEL_DATA) && !old.hasData(CUSTOM_MODEL_DATA))
            return new Result("MODEL", id, null);
        if (model && !approved(id, old.getData(CUSTOM_MODEL_DATA), fresh.getData(CUSTOM_MODEL_DATA))) {
            return new Result("MODEL", id, null);
        }
        var projected = old.clone();
        projected.copyDataFrom(
                fresh, key -> key.equals(CUSTOM_NAME) || key.equals(LORE) || model && key.equals(CUSTOM_MODEL_DATA));
        if (!same(projected, fresh) || !same(detached(projected), fresh)) {
            return new Result("OTHER_DATA", id, null);
        }
        return new Result(
                model ? (old.hasData(CUSTOM_MODEL_DATA) ? "ALIAS" : "MISSING_MODEL") : "STYLE", id, projected);
    }

    private static boolean approved(String id, CustomModelData previous, CustomModelData target) {
        if (target == null
                || target.floats().size() != 1
                || !TARGETS.containsKey(id)
                || target.floats().getFirst() != (float) TARGETS.get(id)) return false;
        if (previous == null)
            return target.colors().isEmpty()
                    && target.strings().isEmpty()
                    && target.flags().isEmpty();
        String pair = ALIASES.getProperty(id);
        if (pair == null
                || previous == null
                || target == null
                || previous.floats().size() != 1
                || target.floats().size() != 1
                || !previous.colors().equals(target.colors())
                || !previous.strings().equals(target.strings())
                || !previous.flags().equals(target.flags())) return false;
        var parts = pair.split(",");
        return previous.floats().getFirst() == (float) Integer.parseInt(parts[0])
                && target.floats().getFirst() == (float) Integer.parseInt(parts[1]);
    }

    private static List<String> plain(ItemStack stack) {
        var rows = new ArrayList<String>();
        rows.add(stack.hasData(CUSTOM_NAME) ? text(stack.getData(CUSTOM_NAME)) : null);
        if (stack.hasData(LORE)) for (var line : stack.getData(LORE).lines()) rows.add(text(line));
        return rows;
    }

    private static String text(Component component) {
        for (var part : component.iterable(net.kyori.adventure.text.ComponentIteratorType.DEPTH_FIRST)) {
            if (!(part instanceof TextComponent)
                    || part.clickEvent() != null
                    || part.hoverEvent() != null
                    || part.insertion() != null
                    || part.font() != null) throw new IllegalArgumentException("Rich item text");
        }
        return PlainTextComponentSerializer.plainText().serialize(component);
    }
}
