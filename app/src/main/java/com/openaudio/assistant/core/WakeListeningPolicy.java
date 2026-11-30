package com.openaudio.assistant.core;

/** Decides when standby wake listening may own the microphone. */
public final class WakeListeningPolicy {
    private WakeListeningPolicy() {}

    public static boolean allows(boolean bootListening, boolean appOpen, boolean appVisible) {
        return bootListening || (appOpen && appVisible);
    }

    public static boolean shouldListen(boolean bootListening, boolean appOpen,
                                       boolean appVisible, boolean paused) {
        return !paused && allows(bootListening, appOpen, appVisible);
    }
}
