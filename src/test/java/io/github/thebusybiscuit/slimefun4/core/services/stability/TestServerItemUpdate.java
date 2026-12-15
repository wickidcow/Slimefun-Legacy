package io.github.thebusybiscuit.slimefun4.core.services.stability;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class TestServerItemUpdate {
    private static final String STYLE = "1".repeat(64);
    private static final String TEXT = "2".repeat(64);

    @TempDir
    Path dir;

    private ServerItemUpdate preview() {
        var plan = new ServerItemUpdate(dir);
        assertTrue(plan.observe(STYLE, "YESSTEEL_INGOT model"));
        assertTrue(plan.observe(TEXT, "NO STEEL_INGOT old -> new"));
        return plan;
    }

    @Test
    void previewCannotAuthorizeUnknownVariantsOrBeReplayed() throws IOException {
        var plan = preview();
        String token = plan.publish();
        assertFalse(plan.authorize("wrong"));
        assertTrue(plan.authorize(token));
        assertFalse(plan.authorize(token));
        assertTrue(plan.observe(STYLE, "YESSTEEL_INGOT model"));
        assertFalse(plan.observe(TEXT, "NO STEEL_INGOT old -> new"));
        assertFalse(plan.observe("3".repeat(64), "YESSTEEL_INGOT model"));
    }

    @Test
    void onlyExactReviewedWordingCanBeApproved() throws IOException {
        var plan = preview();
        String token = plan.publish();
        Path file = plan.review();
        String lines =
                Files.readString(file).replace("YES " + STYLE, "NO " + STYLE).replace("NO " + TEXT, "YES " + TEXT);
        Files.writeString(file, lines.replace("old -> new", "edited"));
        assertFalse(plan.authorize(token));
        Files.writeString(file, lines.replace(TEXT, "3".repeat(64)));
        assertFalse(plan.authorize(token));
        Files.writeString(file, lines);
        assertTrue(plan.authorize(token));
        assertFalse(plan.observe(STYLE, "YESSTEEL_INGOT model"));
        assertTrue(plan.observe(TEXT, "NO STEEL_INGOT old -> new"));
    }

    @Test
    void exactMenuIdsOnly() {
        assertTrue(ServerItemUpdate.menuPlaceholder("_UI_BACKGROUND"));
        assertTrue(ServerItemUpdate.menuPlaceholder("_UI_OUTPUT_SLOT"));
        assertTrue(ServerItemUpdate.menuPlaceholder("_UI_INPUT_SLOT"));
        assertFalse(ServerItemUpdate.menuPlaceholder("_UI_OUTPUT_SLOT_2"));
        assertFalse(ServerItemUpdate.menuPlaceholder("IE__UI_EXPERIENCE"));
        assertFalse(ServerItemUpdate.menuPlaceholder("IE_MOB_DATA_CARD"));
    }

    @Test
    void separateMenuObservationsAndCombineLoadedAndSavedReasons() {
        var live = new ItemDoctorReport(true);
        var staged = new ItemDoctorReport(true);
        var saved = new ItemDoctorReport(true);
        for (int i = 0; i < 11309; i++) staged.menuPlaceholderSkipped();
        String reason = "IE_MOB_DATA_CARD (identity or private)";
        for (int i = 0; i < 147; i++) staged.itemModelConflictFound(reason);
        for (int i = 0; i < 66; i++) saved.itemModelConflictFound(reason);
        live.mergeItemModels(staged, false);
        assertEquals(11309, live.menuPlaceholders());
        assertEquals(147, live.getItemModelConflicts());
        assertEquals(java.util.Map.of(reason, 213L), ServerItemUpdate.protectedCounts(live, saved));
        assertEquals(0, live.getItemModelRepairs());
    }
}
