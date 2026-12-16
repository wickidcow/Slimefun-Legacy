package io.github.thebusybiscuit.slimefun4.core.services.stability;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.meta.ItemMeta;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.mockito.Mockito;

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

    @ParameterizedTest
    @ValueSource(strings = {"exact", "ignored", "different-model", "quantity", "private-data", "refused"})
    void serverAndDrawerRepairsRequireTheReviewedResult(String outcome) {
        var item = Mockito.mock(ItemStack.class);
        var check = Mockito.mock(ItemStack.class);
        var fresh = Mockito.mock(ItemStack.class);
        var meta = Mockito.mock(ItemMeta.class);
        Mockito.when(check.getItemMeta()).thenReturn(meta);
        Mockito.when(item.getAmount()).thenReturn(17);
        Mockito.when(item.setItemMeta(meta)).thenAnswer(call -> {
            if (outcome.equals("quantity")) Mockito.when(item.getAmount()).thenReturn(1);
            return !outcome.equals("refused");
        });
        Mockito.when(item.isSimilar(fresh)).thenReturn(!outcome.equals("ignored"));
        Mockito.when(fresh.isSimilar(item)).thenReturn(!outcome.equals("different-model"));
        Mockito.when(fresh.serializeAsBytes()).thenReturn(new byte[] {17, 42});
        Mockito.when(item.serializeAsBytes())
                .thenReturn(new byte[] {17, (byte) (outcome.equals("private-data") ? 43 : 42)});
        var report = new ItemDoctorReport(true);
        boolean accepted = outcome.equals("exact");
        assertEquals(accepted, ServerItemUpdate.applyPresentation(item, check, fresh, report));
        Mockito.verify(fresh).setAmount(17);
        assertEquals(accepted ? 1 : 0, report.getItemModelRepairs());
        assertEquals(accepted ? 0 : 1, report.getFailures());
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
    void conflictingReviewDecisionsCannotApproveAnItem() throws IOException {
        var plan = preview();
        String token = plan.publish();
        Path file = plan.review();
        String original = Files.readString(file);
        String refusal = "NO " + STYLE + " STEEL_INGOT model\n";
        Files.writeString(file, original + refusal);
        assertFalse(plan.authorize(token));
        Files.writeString(file, refusal + original);
        assertFalse(plan.authorize(token));
        Files.writeString(file, original + original);
        assertFalse(plan.authorize(token));
        Files.writeString(file, original.replace("old -> new", "edited refusal"));
        assertFalse(plan.authorize(token));
        Files.writeString(file, original);
        assertTrue(plan.authorize(token));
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

    @Test
    void automaticUsesOnlyKnownTextAndExactBufferChanges() throws IOException {
        var policy = ServerItemUpdate.automatic(dir);
        var old = List.of("\"金粉\"", "=", "=");
        var fresh = List.of("\"Gold Dust\"", "=", "=");
        assertTrue(policy.eligible("GOLD_DUST", old, fresh));
        assertTrue(policy.eligible("GOLD_DUST", fresh, fresh));
        assertFalse(policy.eligible("GOLD_DUST", List.of("\"My dust\"", "=", "="), fresh));
        assertFalse(policy.eligible("GOLD_DUST", old, List.of("\"Changed\"", "=", "=")));
        assertFalse(policy.eligible("IRON_DUST", old, fresh));
        var chinese = List.of("=", "=", "\"⇨ ⚡ 384 J 可存储\"");
        var english = List.of("=", "=", "\"⇨ ⚡ 384 J Buffer\"");
        assertTrue(policy.eligible("AUTO_ARMOR_FORGE", chinese, english));
        assertFalse(policy.eligible("GOLD_DUST", chinese, english));
        assertFalse(policy.eligible("AUTO_ARMOR_FORGE", chinese, List.of("=", "=", "\"⇨ ⚡ 385 J Buffer\"")));
        assertFalse(policy.eligible("AUTO_ARMOR_FORGE", english, chinese));
        assertFalse(Files.exists(policy.review()));
    }

    @Test
    void automaticPreservesMenuControlsAndPlayerState() throws IOException {
        var policy = ServerItemUpdate.automatic(dir);
        for (String id : List.of("URANIUM", "NUCLEAR_REACTOR", "REACTOR_COLLANT_CELL", "BRONZE_INGOT")) {
            assertFalse(policy.eligible(id, List.of("control", "=", "menu"), List.of("item", "=", "=")));
        }
        for (String id : List.of("TOME_OF_KNOWLEDGE_SHARING", "DYNATECH_ANGEL_GEM")) {
            assertFalse(policy.eligible(id, List.of("state"), List.of("state")));
            assertFalse(policy.eligible(id, List.of("bound"), List.of("empty")));
        }
    }
}
