package io.github.thebusybiscuit.slimefun4.core.commands.subcommands;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;

import org.junit.jupiter.api.Test;

class TestDoctorNetworksStorage {
    @Test
    void forwardsOnlyNativeQuantumArgumentsWithoutReparsingOrChangingInput() {
        String[] input = {"doctor", "update", "quantum", "bulk", "Sky World"};
        assertArrayEquals(
                new String[] {"doctor", "quantum", "bulk", "Sky World"}, DoctorNetworksStorage.quantumArguments(input));
        assertArrayEquals(new String[] {"doctor", "update", "quantum", "bulk", "Sky World"}, input);
        assertArrayEquals(
                new String[] {"doctor", "quantum", "confirm", "abc"},
                DoctorNetworksStorage.quantumArguments(new String[] {"doctor", "update", "quantum", "confirm", "abc"}));
    }
}
