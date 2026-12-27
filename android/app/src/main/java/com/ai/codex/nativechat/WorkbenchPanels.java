package com.ai.codex.nativechat;

import android.os.Bundle;
import android.view.View;
import android.widget.FrameLayout;
import java.util.function.Consumer;

/** Owns panel lifetimes. Workbench itself handles only sheet gestures, insets and navigation. */
final class WorkbenchPanels {
    static final int SHELL = 0, AGENTS = 1, WEB = 2, FILES = 3, COUNT = 4;
    private final FrameLayout body;
    private final NativeChatActivity host;
    private final ChatStyle ui;
    private final Consumer<String> quote;
    private final View[] views = new View[COUNT];
    private ChatSession.State state;
    private TerminalPanel terminal;
    private AgentPanel agents;
    private BrowserPanel browser;
    private FilePanel files;

    WorkbenchPanels(FrameLayout body, NativeChatActivity host, ChatStyle ui, Consumer<String> quote) {
        this.body = body;
        this.host = host;
        this.ui = ui;
        this.quote = quote;
    }

    void changed(ChatSession.State next) {
        state = next;
        if (agents != null) agents.changed(next);
        if (terminal != null) terminal.changed(next);
        if (files != null) files.changed(next);
    }

    /** Materialize only the panel being opened or dragged into view. Never start a hidden session. */
    void prepare(int tab) {
        if (views[tab] == null) {
            View created;
            switch (tab) {
                case SHELL -> {
                    terminal = new TerminalPanel(host, ui);
                    terminal.changed(state);
                    created = terminal.view();
                }
                case AGENTS -> {
                    agents = new AgentPanel(host, ui, quote);
                    agents.changed(state);
                    created = agents.view();
                }
                case WEB -> {
                    browser = new BrowserPanel(host, ui);
                    created = browser.view();
                }
                case FILES -> {
                    files = new FilePanel(host, ui);
                    files.changed(state);
                    created = files.view();
                }
                default -> throw new IllegalArgumentException("Unknown panel");
            }
            views[tab] = created;
            body.addView(created, -1, -1);
        }
        for (int i = 0; i < COUNT; i++)
            if (views[i] != null) views[i].setVisibility(i == tab ? View.VISIBLE : View.GONE);
    }

    AgentPanel agents() { prepare(AGENTS); return agents; }
    BrowserPanel browser() { prepare(WEB); return browser; }
    FilePanel files() { prepare(FILES); return files; }

    void activate(int tab, boolean shown) {
        if (shown) prepare(tab);
        if (terminal != null) terminal.active(shown && tab == SHELL);
        if (agents != null) agents.active(shown && tab == AGENTS);
        if (browser != null) browser.active(shown && tab == WEB);
        if (files != null) files.active(shown && tab == FILES);
    }

    boolean back(int tab) {
        return switch (tab) {
            case AGENTS -> agents != null && agents.back();
            case WEB -> browser != null && browser.back();
            case FILES -> files != null && files.back();
            default -> false;
        };
    }

    void save(Bundle out) {
        if (agents != null) agents.save(out);
        if (browser != null) browser.save(out);
        if (files != null) files.save(out);
    }

    void restore(Bundle saved) {
        if (!saved.getString("agents-selection", "").isEmpty()) agents().restore(saved);
        if (!saved.getString("workbench-page", "").isEmpty()) browser().restore(saved);
        if (saved.containsKey("browser-dir") || saved.getBoolean("files-wrap")
                || !saved.getString("files-path", "").isEmpty()) files().restore(saved);
    }

    void release() {
        if (agents != null) agents.release();
        if (browser != null) browser.release();
        if (files != null) files.release();
        if (terminal != null) terminal.release();
    }
}
