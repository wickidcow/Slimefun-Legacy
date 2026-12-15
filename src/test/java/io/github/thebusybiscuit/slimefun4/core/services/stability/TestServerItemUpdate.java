package io.github.thebusybiscuit.slimefun4.core.services.stability;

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
}
