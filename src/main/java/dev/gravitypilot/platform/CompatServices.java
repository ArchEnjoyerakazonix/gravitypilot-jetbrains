package dev.gravitypilot.platform;

import com.intellij.history.LocalHistory;
import com.intellij.openapi.fileEditor.FileEditorManager;
import com.intellij.openapi.project.Project;
import com.intellij.openapi.wm.ToolWindowManager;

/**
 * Direct Java static bridges for IntelliJ Platform services that added Kotlin Companion objects
 * in newer SDKs (2025+/2026+). Calling them from Java emits {@code invokestatic} instead of
 * {@code getstatic ...$Companion}, keeping binary compatibility back to 2024.3 (build 243).
 */
public final class CompatServices {

    private CompatServices() {
    }

    public static FileEditorManager fileEditorManager(Project project) {
        return FileEditorManager.getInstance(project);
    }

    public static ToolWindowManager toolWindowManager(Project project) {
        return ToolWindowManager.getInstance(project);
    }

    public static LocalHistory localHistory() {
        return LocalHistory.getInstance();
    }
}
