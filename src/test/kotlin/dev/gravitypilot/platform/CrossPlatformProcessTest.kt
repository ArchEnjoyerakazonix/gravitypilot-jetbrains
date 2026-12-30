package dev.gravitypilot.platform

import dev.gravitypilot.backend.AgentBackend
import dev.gravitypilot.backend.AgentBackendEvents
import dev.gravitypilot.backend.AgentSessionConfig
import dev.gravitypilot.protocol.AgyStreamEvent
import dev.gravitypilot.service.CliHealth
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.util.concurrent.TimeUnit

class CrossPlatformProcessTest {

    @Test
    fun `detects os family accurately`() {
        assertEquals(OsFamily.WINDOWS, CrossPlatformProcess.currentOs("Windows 11"))
        assertEquals(OsFamily.MACOS, CrossPlatformProcess.currentOs("Mac OS X"))
        assertEquals(OsFamily.LINUX, CrossPlatformProcess.currentOs("Linux"))
    }

    @Test
    fun `merges windows Path case-insensitively without duplicate keys`() {
        val env = linkedMapOf("Path" to "C:\\Windows\\System32;C:\\Users\\dev\\.local\\bin")
        CrossPlatformProcess.mergePathEnvironment(
            env = env,
            extraDirs = listOf(
                "C:\\users\\dev\\.local\\bin\\",
                "C:\\Users\\dev\\AppData\\Local\\agy\\bin"
            ),
            os = OsFamily.WINDOWS
        )

        assertEquals(1, env.keys.count { it.equals("PATH", ignoreCase = true) })
        val merged = env["Path"]!!
        val parts = merged.split(';')
        assertEquals(3, parts.size)
        assertTrue(parts.contains("C:\\Users\\dev\\AppData\\Local\\agy\\bin"))
    }

    @Test
    fun `wraps cmd and bat launchers on windows only`() {
        val winCmd = CrossPlatformProcess.buildCommand(
            "C:\\Users\\dev\\AppData\\Roaming\\npm\\agy.cmd",
            listOf("--version"),
            os = OsFamily.WINDOWS
        )
        assertEquals(
            listOf("cmd.exe", "/d", "/c", "C:\\Users\\dev\\AppData\\Roaming\\npm\\agy.cmd", "--version"),
            winCmd
        )

        val winExe = CrossPlatformProcess.buildCommand(
            "C:\\Users\\dev\\agy.exe",
            listOf("--version"),
            os = OsFamily.WINDOWS
        )
        assertEquals(listOf("C:\\Users\\dev\\agy.exe", "--version"), winExe)

        val linuxCmd = CrossPlatformProcess.buildCommand(
            "/home/dev/.local/bin/agy.cmd",
            listOf("--version"),
            os = OsFamily.LINUX
        )
        assertEquals(listOf("/home/dev/.local/bin/agy.cmd", "--version"), linuxCmd)
    }

    @Test
    fun `killTree terminates parent and grandchild subprocess`() {
        if (CrossPlatformProcess.isWindows()) return

        val parent = ProcessBuilder("/bin/sh", "-c", "sleep 30 & echo \$!; wait")
            .redirectErrorStream(true)
            .start()

        val childPidLine = parent.inputStream.bufferedReader().readLine()?.trim()
        val childPid = childPidLine?.toLongOrNull()
        assertTrue(childPid != null && childPid > 0, "Expected valid child PID, got: $childPidLine")

        CrossPlatformProcess.killTree(parent)
        val exited = parent.waitFor(3, TimeUnit.SECONDS)
        assertTrue(exited, "Parent process should exit promptly after killTree")

        val childAlive = ProcessHandle.of(childPid!!).map { it.isAlive }.orElse(false)
        assertFalse(childAlive, "Grandchild sleep process ($childPid) should have been terminated")
    }

    @Test
    fun `AgentBackend abstraction supports mock decoupling`() {
        val fakeBackend = object : AgentBackend {
            var lastPrompt: String? = null
            override fun checkHealth(): CliHealth =
                CliHealth(true, "/fake/agy", "1.0.0", true, "Ready")

            override fun sendPrompt(prompt: String, config: AgentSessionConfig, events: AgentBackendEvents) {
                lastPrompt = prompt
                events.onInit("conv-123")
                events.onTextDelta("Hello ")
                events.onResult(
                    AgyStreamEvent.Result(
                        conversationId = "conv-123",
                        status = "SUCCESS",
                        response = "Hello world",
                        error = null,
                        durationSeconds = 0.5,
                        numTurns = 1,
                        usage = null
                    ),
                    "Hello world"
                )
            }

            override fun runOneShotPrompt(prompt: String, timeoutSec: Long): Result<String> =
                Result.success("feat: add cross-platform support")

            override fun cancelActiveTurn() {}
            override fun resetSession() {}
            override fun dispose() {}
        }

        val collected = StringBuilder()
        var initId = ""
        fakeBackend.sendPrompt(
            "hi",
            AgentSessionConfig(mode = "plan"),
            object : AgentBackendEvents {
                override fun onInit(conversationId: String) { initId = conversationId }
                override fun onTextDelta(delta: String) { collected.append(delta) }
            }
        )

        assertEquals("hi", fakeBackend.lastPrompt)
        assertEquals("conv-123", initId)
        assertEquals("Hello ", collected.toString())
        assertTrue(fakeBackend.checkHealth().authenticated)
        assertEquals("feat: add cross-platform support", fakeBackend.runOneShotPrompt("diff").getOrNull())
    }
}
