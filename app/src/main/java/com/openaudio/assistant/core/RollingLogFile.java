package com.openaudio.assistant.core;

import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;

/** Three bounded segments; the active file and its two predecessors total at most 30 MiB. */
public final class RollingLogFile {
    private final File directory;
    private final long segmentBytes;

    public RollingLogFile(File directory, long segmentBytes) {
        if (segmentBytes <= 0) throw new IllegalArgumentException("segmentBytes must be positive");
        this.directory = directory;
        this.segmentBytes = segmentBytes;
    }

    private File file(int index) { return new File(directory, "app" + (index == 0 ? "" : "." + index) + ".log"); }

    public synchronized void append(String entry) throws IOException {
        if (!directory.isDirectory() && !directory.mkdirs() && !directory.isDirectory()) {
            throw new IOException("Cannot create log directory");
        }
        byte[] bytes = entry.getBytes(StandardCharsets.UTF_8);
        if (bytes.length > segmentBytes) throw new IOException("Log entry exceeds segment size");
        File active = file(0);
        if (active.length() + bytes.length > segmentBytes) {
            File oldest = file(2);
            if (oldest.exists() && !oldest.delete()) throw new IOException("Cannot remove oldest log");
            File previous = file(1);
            if (previous.exists() && !previous.renameTo(oldest)) throw new IOException("Cannot rotate previous log");
            if (active.exists() && !active.renameTo(previous)) throw new IOException("Cannot rotate active log");
        }
        try (FileOutputStream output = new FileOutputStream(active, true)) {
            output.write(bytes);
        }
    }
}
