package com.openaudio.assistant.core;

/** Standalone truth-table check for standby microphone ownership. */
public final class WakeListeningPolicyCheck {
    public static void main(String[] args) {
        for (boolean boot : new boolean[] { false, true }) {
            for (boolean appOpen : new boolean[] { false, true }) {
                for (boolean visible : new boolean[] { false, true }) {
                    for (boolean paused : new boolean[] { false, true }) {
                        boolean expected = !paused && (boot || (appOpen && visible));
                        if (WakeListeningPolicy.shouldListen(boot, appOpen, visible, paused) != expected) {
                            throw new AssertionError("Incorrect standby microphone policy");
                        }
                    }
                }
            }
        }
        System.out.println("Wake listening policy passed");
    }
}
