package dev.gravitypilot.platform

import java.io.File
import java.nio.charset.StandardCharsets
import java.util.concurrent.TimeUnit

enum class OsFamily {
    WINDOWS,
    MACOS,
    LINUX
}

/**
 * Cross-platform helper for spawning CLI subprocesses reliably across Windows, macOS, and Linux:
 * - Case-insensitive PATH merging for Windows (`Path` vs `PATH`).
 * - Extra default install locations (Homebrew, `~/.local/bin`, `%LOCALAPPDATA%\agy\bin`, npm, Git).
 * - Proper `.cmd` / `.bat` wrapping via `cmd.exe /d /c` on Windows.
 * - Full process-tree termination (`descendants()` + parent) so child shells don't leak.
 * - Login-shell / `where.exe` fallback detection for GUI-launched IDEs with trimmed PATH.
 */
object CrossPlatformProcess {

    fun currentOs(osName: String = System.getProperty("os.name").orEmpty()): OsFamily {
        val lower = osName.lowercase()
        return when {
            lower.contains("win") -> OsFamily.WINDOWS
            lower.contains("mac") || lower.contains("darwin") -> OsFamily.MACOS
            else -> OsFamily.LINUX
        }
    }

    fun isWindows(os: OsFamily = currentOs()): Boolean = os == OsFamily.WINDOWS

    fun defaultExtraBinaryDirs(
        os: OsFamily = currentOs(),
        env: Map<String, String> = System.getenv(),
        userHome: String? = System.getProperty("user.home")
    ): List<String> {
        val dirs = LinkedHashSet<String>()
        val home = userHome?.takeIf { it.isNotBlank() }

        when (os) {
            OsFamily.WINDOWS -> {
                val localAppData = envValueIgnoreCase(env, "LOCALAPPDATA")
                val appData = envValueIgnoreCase(env, "APPDATA")
                val programFiles = envValueIgnoreCase(env, "ProgramFiles") ?: "C:\\Program Files"
                val programFilesX86 = envValueIgnoreCase(env, "ProgramFiles(x86)") ?: "C:\\Program Files (x86)"

                if (!localAppData.isNullOrBlank()) {
                    dirs.add("$localAppData\\agy\\bin")
                    dirs.add("$localAppData\\Programs\\antigravity")
                    dirs.add("$localAppData\\Google\\Antigravity")
                }
                if (home != null) {
                    dirs.add("$home\\.local\\bin")
                    dirs.add("$home\\.gemini\\antigravity-cli\\bin")
                    dirs.add("$home\\bin")
                }
                if (!appData.isNullOrBlank()) {
                    dirs.add("$appData\\npm")
                }
                dirs.add("$programFiles\\Git\\cmd")
                dirs.add("$programFiles\\Git\\bin")
                dirs.add("$programFilesX86\\Git\\cmd")
            }

            OsFamily.MACOS -> {
                if (home != null) {
                    dirs.add("$home/.local/bin")
                    dirs.add("$home/.gemini/antigravity-cli/bin")
                    dirs.add("$home/bin")
                }
                dirs.add("/opt/homebrew/bin")
                dirs.add("/usr/local/bin")
                dirs.add("/usr/bin")
            }

            OsFamily.LINUX -> {
                if (home != null) {
                    dirs.add("$home/.local/bin")
                    dirs.add("$home/.gemini/antigravity-cli/bin")
                    dirs.add("$home/bin")
                }
                dirs.add("/usr/local/bin")
                dirs.add("/usr/bin")
                dirs.add("/snap/bin")
            }
        }

        return dirs.toList()
    }

    /**
     * Merges [extraDirs] into PATH inside [env] without duplicating keys (important on Windows
     * where the map key may be `Path`, `PATH`, or `path`).
     */
    fun mergePathEnvironment(
        env: MutableMap<String, String>,
        extraDirs: List<String>,
        os: OsFamily = currentOs(),
        pathSeparator: String = if (os == OsFamily.WINDOWS) ";" else ":"
    ) {
        val existingKey = env.keys.firstOrNull { it.equals("PATH", ignoreCase = true) }
        val targetKey = existingKey ?: if (os == OsFamily.WINDOWS) "Path" else "PATH"
        val currentValue = existingKey?.let { env[it] }.orEmpty()

        val seen = LinkedHashSet<String>()
        val result = ArrayList<String>()

        fun addIfNew(entry: String) {
            val trimmed = entry.trim()
            if (trimmed.isEmpty()) return
            val normKey = if (os == OsFamily.WINDOWS) trimmed.lowercase().trimEnd('\\', '/') else trimmed.trimEnd('/')
            if (seen.add(normKey)) {
                result.add(trimmed)
            }
        }

        currentValue.split(pathSeparator).forEach(::addIfNew)
        extraDirs.forEach(::addIfNew)

        if (existingKey != null && existingKey != targetKey) {
            env.remove(existingKey)
        }
        env[targetKey] = result.joinToString(pathSeparator)
    }

    fun buildCommand(
        executable: String,
        args: List<String>,
        os: OsFamily = currentOs()
    ): List<String> {
        val lowerExe = executable.lowercase()
        return if (os == OsFamily.WINDOWS && (lowerExe.endsWith(".cmd") || lowerExe.endsWith(".bat"))) {
            listOf("cmd.exe", "/d", "/c", executable) + args
        } else {
            listOf(executable) + args
        }
    }

    fun configureProcessBuilder(
        command: List<String>,
        workDir: File? = null,
        os: OsFamily = currentOs()
    ): ProcessBuilder {
        val pb = ProcessBuilder(command)
        if (workDir != null && workDir.isDirectory) {
            pb.directory(workDir)
        }
        val env = pb.environment()
        mergePathEnvironment(env, defaultExtraBinaryDirs(os, env), os)
        return pb
    }

    /**
     * Terminates a process and all its descendant subprocesses so wrappers like `cmd.exe`
     * or shell scripts do not leave orphan `agy` processes behind.
     */
    fun killTree(process: Process?) {
        if (process == null) return
        try {
            val handle = process.toHandle()
            val descendants = runCatching { handle.descendants().toList() }.getOrDefault(emptyList())
            for (child in descendants) {
                runCatching { child.destroyForcibly() }
            }
            runCatching { handle.destroyForcibly() }
        } catch (_: Throwable) {
            runCatching { process.destroyForcibly() }
        }
    }

    /**
     * Fallback lookup for GUI-launched IDEs whose inherited PATH omits user shell profiles.
     */
    fun detectExecutableViaShellOrWhere(
        name: String,
        os: OsFamily = currentOs(),
        timeoutSec: Long = 5
    ): String? {
        return try {
            val cmd = if (os == OsFamily.WINDOWS) {
                listOf("where.exe", name)
            } else {
                val shell = System.getenv("SHELL")?.takeIf { it.isNotBlank() && File(it).canExecute() } ?: "/bin/sh"
                listOf(shell, "-lc", "command -v $name")
            }
            val pb = configureProcessBuilder(cmd, os = os).redirectErrorStream(false)
            val proc = pb.start()
            val out = proc.inputStream.bufferedReader(StandardCharsets.UTF_8).readText()
            val ok = proc.waitFor(timeoutSec, TimeUnit.SECONDS)
            if (!ok) {
                killTree(proc)
                return null
            }
            if (proc.exitValue() != 0) return null
            out.lineSequence()
                .map { it.trim() }
                .firstOrNull { it.isNotEmpty() && File(it).isFile }
        } catch (_: Exception) {
            null
        }
    }

    fun officialInstallCommand(os: OsFamily = currentOs()): String = when (os) {
        OsFamily.WINDOWS -> "irm https://antigravity.google/cli/install.ps1 | iex"
        OsFamily.MACOS, OsFamily.LINUX -> "curl -fsSL https://antigravity.google/cli/install.sh | bash"
    }

    private fun envValueIgnoreCase(env: Map<String, String>, key: String): String? =
        env.entries.firstOrNull { it.key.equals(key, ignoreCase = true) }?.value
}
