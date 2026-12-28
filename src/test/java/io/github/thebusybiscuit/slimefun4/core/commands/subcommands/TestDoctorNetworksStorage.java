package io.github.thebusybiscuit.slimefun4.core.commands.subcommands;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;

import org.junit.jupiter.api.Test;

class TestDoctorNetworksStorage {
    @Test
    void forwardsOnlyNativeQuantumArgumentsWithoutReparsingOrChangingInput() {
        assertArrayEquals(
                new String[] {"doctor", "quantum", "lore", "Sky World", "8", "104", "7"},
                DoctorNetworksStorage.quantumArguments(
                        new String[] {"doctor", "update", "quantum", "lore", "Sky World", "8", "104", "7"}));
        assertArrayEquals(
                new String[] {"doctor", "quantum", "bulk-lore", "world"},
                DoctorNetworksStorage.quantumArguments(
                        new String[] {"doctor", "repair", "quantum", "bulk-lore", "world"}));
        String[] input = {"doctor", "update", "quantum", "bulk", "Sky World"};
        assertArrayEquals(
                new String[] {"doctor", "quantum", "bulk", "Sky World"}, DoctorNetworksStorage.quantumArguments(input));
        assertArrayEquals(new String[] {"doctor", "update", "quantum", "bulk", "Sky World"}, input);
        assertArrayEquals(
                new String[] {"doctor", "quantum", "confirm", "abc"},
                DoctorNetworksStorage.quantumArguments(new String[] {"doctor", "update", "quantum", "confirm", "abc"}));
    }
}
