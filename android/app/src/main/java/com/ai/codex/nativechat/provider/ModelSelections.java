package com.ai.codex.nativechat.provider;

/** The chat engine needs only selection operations, independent of Android preferences. */
public interface ModelSelections {
    default ProviderProfiles.Choice read(String channel, String provider, String thread) { return null; }
    default boolean write(String channel, String provider, String thread,
                          ProviderProfiles.Choice choice, boolean rememberLast) { return true; }
    default Boolean readFast(String channel, String provider, String thread) { return null; }
    default boolean writeFast(String channel, String provider, String thread,
                              boolean fast, boolean rememberLast) { return true; }
    default void deleteThread(String thread) { }
}
