package io.github.thebusybiscuit.slimefun4.core.commands.subcommands;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;

import java.io.ByteArrayOutputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.util.Arrays;
import java.util.zip.GZIPOutputStream;
import org.junit.jupiter.api.Test;

/** Native redacted-category diagnostics; only synthetic private-data values are used. */
class TestDoctorNativeNbtRedactedGroups {

    @Test
    void reportsCustomDataAndModelCategoriesButNeverSensitiveValues() throws IOException {
        byte[] old = item(1, "Name", "owner-secret-value", 2200500, false);
        byte[] fresh = item(1, "Name", "another-secret-value", 2200501, false);
        byte[] original = old.clone();

        String groups = DoctorNativeNbtEvidence.redactedGroups(old, fresh);

        assertEquals("CUSTOM_DATA, MODEL_DATA", groups);
        assertFalse(groups.contains("owner"));
        assertFalse(groups.contains("secret"));
        assertFalse(groups.contains("220050"));
        assertArrayEquals(original, old);
    }

    @Test
    void ignoresOnlyRootCountAndCompoundOrder() throws IOException {
        byte[] old = item(1, "Same", "same", 2200500, false);
        byte[] fresh = item(64, "Same", "same", 2200500, true);

        assertEquals("MATCH", DoctorNativeNbtEvidence.redactedGroups(old, fresh));
    }

    @Test
    void reportsPresentationSeparatelyAndDoesNotAuthorizeRepair() throws IOException {
        byte[] old = item(1, "Historical", "same", 2200500, false);
        byte[] fresh = item(1, "Modern", "same", 2200500, false);

        assertEquals("DISPLAY_TEXT", DoctorNativeNbtEvidence.redactedGroups(old, fresh));
        // Labels are evidence only, never an item copy, replacement, or new matcher.
        assertEquals(
                DoctorNativeNbtEvidence.Verdict.DIFFERENT_TYPED_NBT,
                DoctorNativeNbtEvidence.compareNativeBytes(old, fresh));
    }

    @Test
    void exactCustomDataTypeOrValueDifferenceIsNotSilencedByMatchingKeys() throws IOException {
        byte[] old = item(1, "Same", "different-pdc-value", 2200500, false);
        byte[] fresh = item(1, "Same", "old-pdc-value", 2200500, false);

        assertEquals("CUSTOM_DATA", DoctorNativeNbtEvidence.redactedGroups(old, fresh));
    }

    @Test
    void nativeOwnerTypeDifferenceRemainsVisibleEvenWithSameNumericValue() throws IOException {
        byte[] integerOwner = typedOwnerItem(37, false);
        byte[] longOwner = typedOwnerItem(1, true);
        byte[] countOnly = typedOwnerItem(64, false);
        byte[] original = integerOwner.clone();

        assertEquals("CUSTOM_DATA", DoctorNativeNbtEvidence.redactedGroups(integerOwner, longOwner));
        assertEquals(
                DoctorNativeNbtEvidence.Verdict.DIFFERENT_TYPED_NBT,
                DoctorNativeNbtEvidence.compareNativeBytes(integerOwner, longOwner));
        assertEquals("MATCH", DoctorNativeNbtEvidence.redactedGroups(integerOwner, countOnly));
        assertEquals(
                DoctorNativeNbtEvidence.Verdict.SAME_TYPED_NBT,
                DoctorNativeNbtEvidence.compareNativeBytes(integerOwner, countOnly));
        assertArrayEquals(original, integerOwner);
    }

    private static byte[] typedOwnerItem(int count, boolean longOwner) throws IOException {
        var buffer = new ByteArrayOutputStream();
        try (var out = new DataOutputStream(new GZIPOutputStream(buffer))) {
            out.writeByte(10);
            out.writeUTF("");
            out.writeByte(8);
            out.writeUTF("id");
            out.writeUTF("minecraft:paper");
            out.writeByte(3);
            out.writeUTF("count");
            out.writeInt(count);
            out.writeByte(10);
            out.writeUTF("components");
            out.writeByte(10);
            out.writeUTF("minecraft:custom_data");
            out.writeByte(10);
            out.writeUTF("PublicBukkitValues");
            out.writeByte(longOwner ? 4 : 3);
            out.writeUTF("addon:stored_owner");
            if (longOwner) {
                out.writeLong(75123L);
            } else {
                out.writeInt(75123);
            }
            out.writeByte(0);
            out.writeByte(0);
            out.writeByte(0);
            out.writeByte(0);
        }
        return buffer.toByteArray();
    }

    @Test
    void invalidOrOverBudgetSnapshotsRefuseWithoutPrintingBytes() throws IOException {
        byte[] old = item(1, "Same", "secret", 2200500, false);

        assertEquals("UNAVAILABLE", DoctorNativeNbtEvidence.redactedGroups(old, new byte[] {1, 2, 3}));
        assertEquals("UNAVAILABLE", DoctorNativeNbtEvidence.redactedGroups(null, old));
        assertEquals("UNAVAILABLE", DoctorNativeNbtEvidence.redactedGroups(old, new byte[256 * 1024 + 1]));
    }

    @Test
    void identicalCorruptSnapshotsMustNotBeCalledExactNativeBytes() throws IOException {
        byte[] bad = {1, 2, 3};
        assertEquals(
                DoctorNativeNbtEvidence.Verdict.UNAVAILABLE,
                DoctorNativeNbtEvidence.compareNativeBytes(bad, bad.clone()));

        byte[] valid = item(1, "Same", "same", 2200500, false);
        assertEquals(
                DoctorNativeNbtEvidence.Verdict.EXACT_NATIVE_BYTES,
                DoctorNativeNbtEvidence.compareNativeBytes(valid, valid.clone()));

        byte[] truncated = Arrays.copyOf(valid, valid.length - 2);
        assertEquals(
                DoctorNativeNbtEvidence.Verdict.UNAVAILABLE,
                DoctorNativeNbtEvidence.compareNativeBytes(truncated, truncated.clone()));
    }

    @Test
    void rejectsTrailingGarbageAndAdditionalGzipMembers() throws IOException {
        byte[] valid = item(1, "Same", "same", 2200500, false);
        byte[] garbage = Arrays.copyOf(valid, valid.length + 3);
        garbage[valid.length] = 1;
        garbage[valid.length + 1] = 2;
        garbage[valid.length + 2] = 3;
        var emptyMember = new ByteArrayOutputStream();
        try (var gzip = new GZIPOutputStream(emptyMember)) {
            gzip.finish();
        }
        byte[] additional = Arrays.copyOf(valid, valid.length + emptyMember.size());
        System.arraycopy(emptyMember.toByteArray(), 0, additional, valid.length, emptyMember.size());

        for (byte[] invalid : new byte[][] {garbage, additional}) {
            assertEquals(
                    DoctorNativeNbtEvidence.Verdict.UNAVAILABLE,
                    DoctorNativeNbtEvidence.compareNativeBytes(invalid, invalid.clone()));
            assertEquals(
                    DoctorNativeNbtEvidence.Verdict.UNAVAILABLE,
                    DoctorNativeNbtEvidence.compareNativeBytes(valid, invalid));
            assertEquals("UNAVAILABLE", DoctorNativeNbtEvidence.redactedGroups(valid, invalid));
        }
    }

    @Test
    void rejectsInvalidGzipChecksumOrUncompressedSize() throws IOException {
        byte[] valid = item(1, "Same", "same", 2200500, false);
        for (int offset : new int[] {8, 4}) {
            byte[] invalid = valid.clone();
            invalid[invalid.length - offset] ^= 1;
            assertEquals(
                    DoctorNativeNbtEvidence.Verdict.UNAVAILABLE,
                    DoctorNativeNbtEvidence.compareNativeBytes(invalid, invalid.clone()));
            assertEquals("UNAVAILABLE", DoctorNativeNbtEvidence.redactedGroups(valid, invalid));
        }
    }

    @Test
    void differentRootNamesCannotProduceFalseMatch() throws IOException {
        byte[] old = rootWithComponents("synthetic-private-root", true);
        byte[] fresh = rootWithComponents("different-root", true);
        assertEquals("OTHER_ROOT_METADATA", DoctorNativeNbtEvidence.redactedGroups(old, fresh));
        assertEquals(
                DoctorNativeNbtEvidence.Verdict.DIFFERENT_TYPED_NBT,
                DoctorNativeNbtEvidence.compareNativeBytes(old, fresh));
    }

    @Test
    void absentAndExplicitlyEmptyComponentCompoundsAreNotIdentical() throws IOException {
        byte[] old = rootWithComponents("", false);
        byte[] fresh = rootWithComponents("", true);
        assertEquals("OTHER_COMPONENT", DoctorNativeNbtEvidence.redactedGroups(old, fresh));
        assertEquals("OTHER_COMPONENT", DoctorNativeNbtEvidence.redactedGroups(fresh, old));
    }

    private static byte[] rootWithComponents(String name, boolean includeComponents) throws IOException {
        var buffer = new ByteArrayOutputStream();
        try (var out = new DataOutputStream(new GZIPOutputStream(buffer))) {
            out.writeByte(10);
            out.writeUTF(name);
            out.writeByte(8);
            out.writeUTF("id");
            out.writeUTF("minecraft:gilded_blackstone");
            out.writeByte(3);
            out.writeUTF("count");
            out.writeInt(1);
            if (includeComponents) {
                out.writeByte(10);
                out.writeUTF("components");
                out.writeByte(0);
            }
            out.writeByte(0);
        }
        return buffer.toByteArray();
    }

    private static byte[] item(int amount, String name, String secret, int model, boolean reversed) throws IOException {
        var buffer = new ByteArrayOutputStream();
        try (var gzip = new GZIPOutputStream(buffer);
                var out = new DataOutputStream(gzip)) {
            out.writeByte(10);
            out.writeUTF("");
            out.writeByte(8);
            out.writeUTF("id");
            out.writeUTF("minecraft:gilded_blackstone");
            out.writeByte(3);
            out.writeUTF("count");
            out.writeInt(amount);
            out.writeByte(10);
            out.writeUTF("components");
            if (reversed) {
                model(out, model);
            }
            out.writeByte(8);
            out.writeUTF("minecraft:custom_name");
            out.writeUTF(name);
            out.writeByte(10);
            out.writeUTF("minecraft:custom_data");
            out.writeByte(8);
            out.writeUTF("private-owner-value");
            out.writeUTF(secret);
            out.writeByte(0);
            if (!reversed) {
                model(out, model);
            }
            out.writeByte(0);
            out.writeByte(0);
        }
        return buffer.toByteArray();
    }

    private static void model(DataOutputStream out, int number) throws IOException {
        out.writeByte(3);
        out.writeUTF("minecraft:custom_model_data");
        out.writeInt(number);
    }
}
