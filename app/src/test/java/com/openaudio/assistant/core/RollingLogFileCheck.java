package com.openaudio.assistant.core;

import java.io.File;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;

/** Standalone check; compile with RollingLogFile.java and run with a temporary directory. */
public final class RollingLogFileCheck {
    public static void main(String[] args) throws Exception {
        File dir = Files.createTempDirectory(new File(args[0]).toPath(), "rolling-").toFile();
        RollingLogFile log = new RollingLogFile(dir, 8);
        for (String line : new String[] { "aa\n", "bb\n", "cc\n", "dd\n", "ee\n", "ff\n", "gg\n" }) {
            log.append(line);
        }
        assertFile(dir, "app.log", "gg\n");
        assertFile(dir, "app.1.log", "ee\nff\n");
        assertFile(dir, "app.2.log", "cc\ndd\n");
        long total = 0;
        for (File file : dir.listFiles()) {
            if (file.length() > 8) throw new AssertionError("Segment exceeds limit");
            total += file.length();
        }
        if (total > 24) throw new AssertionError("Total exceeds limit");
        try {
            log.append("123456789");
            throw new AssertionError("Oversized entry accepted");
        } catch (java.io.IOException expected) {
            assertFile(dir, "app.log", "gg\n");
        }
        System.out.println("Rolling log rotation and limits passed");
    }

    private static void assertFile(File dir, String name, String expected) throws Exception {
        String actual = new String(Files.readAllBytes(new File(dir, name).toPath()), StandardCharsets.UTF_8);
        if (!expected.equals(actual)) throw new AssertionError(name + ": " + actual);
    }
}
