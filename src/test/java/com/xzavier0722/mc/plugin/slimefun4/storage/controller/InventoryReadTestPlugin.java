package com.xzavier0722.mc.plugin.slimefun4.storage.controller;

import io.github.thebusybiscuit.slimefun4.api.MinecraftVersion;
import io.github.thebusybiscuit.slimefun4.implementation.Slimefun;
import java.lang.reflect.Field;
import org.bukkit.plugin.PluginDescriptionFile;
import org.mockbukkit.mockbukkit.ServerMock;

/** Use MockBukkit's plugin loader with the production no-arg constructor, without enabling gameplay services. */
public final class InventoryReadTestPlugin implements AutoCloseable {
    private final Field instance;
    private final Object previous;

    public InventoryReadTestPlugin(ServerMock server) {
        try {
            instance = Slimefun.class.getDeclaredField("instance");
            instance.setAccessible(true);
            previous = instance.get(null);
            var description = new PluginDescriptionFile("Slimefun", "4.1.62-test", Slimefun.class.getName());
            var plugin = (Slimefun) server.getPluginManager().loadPlugin(Slimefun.class, description, new Object[0]);
            Field version = Slimefun.class.getDeclaredField("minecraftVersion");
            version.setAccessible(true);
            version.set(plugin, MinecraftVersion.UNIT_TEST);
            instance.set(null, plugin);
        } catch (Exception failure) {
            throw new IllegalStateException("Could not initialize the inventory-read fixture", failure);
        }
    }

    @Override
    public void close() {
        try {
            instance.set(null, previous);
        } catch (IllegalAccessException failure) {
            throw new IllegalStateException("Could not restore the inventory-read fixture", failure);
        }
    }
}
