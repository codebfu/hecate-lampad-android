// Copyright (C) 2026 Gaultier HUBERT
// SPDX-License-Identifier: GPL-3.0-or-later

package io.github.codebfu.hecate.lampad

import rikka.shizuku.Shizuku
import java.io.ByteArrayOutputStream
import java.io.InputStream
import java.util.concurrent.TimeUnit
import kotlin.concurrent.thread

/** Runs commands as root (`su -c`) or as the shell uid through Shizuku. */
object PrivilegedShell {
    class Result(val stdout: ByteArray, val stderr: String, val exitCode: Int, val timedOut: Boolean) {
        val stdoutText: String get() = String(stdout, Charsets.UTF_8)

        fun requireSuccess(what: String): Result {
            if (timedOut) throw BridgeException("timeout", "$what timed out")
            if (exitCode != 0) {
                val detail = stderr.ifBlank { stdoutText }.trim().take(500)
                throw BridgeException("remote", "$what failed (exit $exitCode): $detail")
            }
            return this
        }
    }

    enum class Mode { ROOT, SHIZUKU }

    fun mode(): Mode? = when {
        Privileges.root() -> Mode.ROOT
        Privileges.shizuku() -> Mode.SHIZUKU
        else -> null
    }

    fun available(): Boolean = mode() != null

    fun requireMode(feature: String): Mode = mode()
        ?: throw BridgeException("permission_denied", "$feature requires root (su) or Shizuku")

    fun exec(
        argv: List<String>,
        timeoutSecs: Long = 30,
        stdin: InputStream? = null,
        cwd: String? = null,
        env: Map<String, String> = emptyMap(),
    ): Result {
        require(argv.isNotEmpty()) { "argv must not be empty" }
        val process = when (requireMode(argv.first())) {
            Mode.ROOT -> {
                val su = Privileges.suPath() ?: "su"
                val builder = ProcessBuilder(su, "-c", ShellQuote.join(argv))
                if (cwd != null) builder.directory(java.io.File(cwd))
                builder.environment().putAll(env)
                builder.start()
            }
            Mode.SHIZUKU -> shizukuProcess(argv, cwd, env)
        }
        return collect(process, timeoutSecs, stdin)
    }

    /** Convenience for shell snippets (`a | b`), run through `sh -c`. */
    fun sh(script: String, timeoutSecs: Long = 30, stdin: InputStream? = null): Result =
        exec(listOf("sh", "-c", script), timeoutSecs, stdin)

    private fun shizukuProcess(argv: List<String>, cwd: String?, env: Map<String, String>): Process {
        // Shizuku.newProcess is hidden in API 13 but remains the simplest way to
        // run a one-off command as the shell uid; call it reflectively.
        val method = Shizuku::class.java.getDeclaredMethod(
            "newProcess",
            Array<String>::class.java,
            Array<String>::class.java,
            String::class.java,
        )
        method.isAccessible = true
        val envArray = if (env.isEmpty()) null else env.map { (k, v) -> "$k=$v" }.toTypedArray()
        return method.invoke(null, argv.toTypedArray(), envArray, cwd) as Process
    }

    private fun collect(process: Process, timeoutSecs: Long, stdin: InputStream?): Result {
        val stdout = ByteArrayOutputStream()
        val stderr = ByteArrayOutputStream()
        val outReader = thread(name = "priv-stdout") { process.inputStream.use { it.copyTo(stdout) } }
        val errReader = thread(name = "priv-stderr") { process.errorStream.use { it.copyTo(stderr) } }
        thread(name = "priv-stdin") {
            try {
                process.outputStream.use { out -> stdin?.use { it.copyTo(out) } }
            } catch (_: Exception) {
                // The child may exit before consuming stdin.
            }
        }
        val finished = process.waitFor(timeoutSecs.coerceIn(1, 3600), TimeUnit.SECONDS)
        if (!finished) process.destroy()
        outReader.join(2000)
        errReader.join(2000)
        return Result(
            stdout.toByteArray(),
            String(stderr.toByteArray(), Charsets.UTF_8),
            if (finished) process.exitValue() else 124,
            !finished,
        )
    }
}
