package net.peaxy.gata.intake.embedding;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

class QuerySpecTest {

    static final String QWEN = "Instruct: {instruction}\nQuery:{query}";

    @Test
    void buildsQwen3QueryFormat() {
        QuerySpec spec = new QuerySpec(QWEN, "Given a question, retrieve passages that answer it");
        assertEquals("Instruct: Given a question, retrieve passages that answer it\nQuery:torque for PME hinge bolts",
                spec.apply("torque for PME hinge bolts"));
    }

    @Test
    void queryTextIsNeverScannedForPlaceholders() {
        QuerySpec spec = new QuerySpec(QWEN, "Find passages");
        assertEquals("Instruct: Find passages\nQuery:what does {instruction} mean",
                spec.apply("what does {instruction} mean"));
    }

    @Test
    void templateWithoutInstructionIgnoresIt() {
        QuerySpec spec = new QuerySpec("query: {query}", "anything");
        assertEquals("query: hinge", spec.apply("hinge"));
    }

    @Test
    void hashCoversTemplateAndInstruction() {
        QuerySpec a = new QuerySpec(QWEN, "Find passages");
        assertEquals(a.sha256(), new QuerySpec(QWEN, "  Find passages ").sha256());
        assertNotEquals(a.sha256(), new QuerySpec(QWEN, "Find manual passages").sha256());
        assertNotEquals(a.sha256(), new QuerySpec("Instruct: {instruction}\nQuery: {query}", "Find passages").sha256());
    }

    @Test
    void rejectsBadTemplatesAndInstructions() {
        assertThrows(IllegalArgumentException.class, () -> new QuerySpec("Instruct: {instruction}", "x"));
        assertThrows(IllegalArgumentException.class, () -> new QuerySpec("{query} {query}", "x"));
        assertThrows(IllegalArgumentException.class, () -> new QuerySpec("{instruction}{instruction}{query}", "x"));
        assertThrows(IllegalArgumentException.class, () -> new QuerySpec(QWEN, "use {query} here"));
        assertThrows(IllegalArgumentException.class, () -> new QuerySpec(QWEN, " "));
        assertThrows(IllegalArgumentException.class, () -> new QuerySpec(QWEN, "x").apply(" "));
    }
}
