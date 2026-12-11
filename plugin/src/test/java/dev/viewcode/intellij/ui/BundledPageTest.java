package dev.viewcode.intellij.ui;

import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class BundledPageTest {
    @Test
    void packagesBrowserCodeInlineForOfflineJcef() throws Exception {
        var method = ViewcodeToolWindowFactory.class.getDeclaredMethod("bundledPage");
        method.setAccessible(true);
        String page = (String) method.invoke(new ViewcodeToolWindowFactory());
        assertTrue(page.contains("<script type=\"module\">"));
        assertTrue(page.contains("<style>"));
        assertTrue(page.contains("viewcodeReceive"));
        assertTrue(page.length() > 100_000);
        assertFalse(page.matches("(?s).*<script[^>]+src=.*"));
        assertFalse(page.contains("href=\"./assets/"));
    }
}
