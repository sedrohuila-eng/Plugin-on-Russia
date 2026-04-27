package com.plugin.russia.terminal

import android.content.Context
import android.os.Build
import android.util.Log
import java.io.BufferedReader
import java.io.File
import java.io.FileOutputStream
import java.io.InputStreamReader
import java.io.OutputStreamWriter
import java.io.PrintWriter
import kotlin.concurrent.thread

/**
 * Wraps a /system/bin/sh subprocess. Bundled busybox is extracted on first run
 * and prepended to PATH so users get common UNIX utilities (ls, cat, grep, vi,
 * wget, awk, sed, ...).
 *
 * NOTE: This is a line-mode terminal (no PTY). Full-screen TUI programs that
 * need raw terminal control (htop, nano) will not render correctly. Most
 * pipeline / scripting / inspection commands work normally.
 */
class TerminalSession(
    private val context: Context,
    private val onOutput: (String) -> Unit,
    private val onError: (String) -> Unit,
    private val onExit: (Int) -> Unit,
) {
    private var process: Process? = null
    private var writer: PrintWriter? = null

    fun start() {
        val home = File(context.filesDir, "home").apply { mkdirs() }
        val binDir = File(context.filesDir, "bin").apply { mkdirs() }
        val busybox = ensureBusybox(binDir)
        installBusyboxApplets(busybox, binDir)

        val pb = ProcessBuilder("/system/bin/sh")
            .redirectErrorStream(false)
            .directory(home)

        val env = pb.environment()
        env["HOME"] = home.absolutePath
        env["TMPDIR"] = File(context.cacheDir, "tmp").apply { mkdirs() }.absolutePath
        env["PREFIX"] = context.filesDir.absolutePath
        env["PATH"] = "${binDir.absolutePath}:/system/bin:/system/xbin:/vendor/bin:${env["PATH"] ?: ""}"
        env["PS1"] = "$ "
        env["TERM"] = "dumb"
        env["LANG"] = "C.UTF-8"

        val proc = pb.start()
        process = proc
        writer = PrintWriter(OutputStreamWriter(proc.outputStream, Charsets.UTF_8), false)

        thread(name = "term-stdout", isDaemon = true) {
            BufferedReader(InputStreamReader(proc.inputStream, Charsets.UTF_8)).use { r ->
                val buf = CharArray(1024)
                while (true) {
                    val n = try {
                        r.read(buf)
                    } catch (e: Exception) {
                        -1
                    }
                    if (n <= 0) break
                    onOutput(String(buf, 0, n))
                }
            }
        }
        thread(name = "term-stderr", isDaemon = true) {
            BufferedReader(InputStreamReader(proc.errorStream, Charsets.UTF_8)).use { r ->
                val buf = CharArray(1024)
                while (true) {
                    val n = try {
                        r.read(buf)
                    } catch (e: Exception) {
                        -1
                    }
                    if (n <= 0) break
                    onError(String(buf, 0, n))
                }
            }
        }
        thread(name = "term-wait", isDaemon = true) {
            val code = try {
                proc.waitFor()
            } catch (e: InterruptedException) {
                -1
            }
            onExit(code)
        }

        // Drop a tiny help builtin for users
        sendLine("alias help='echo \"Plugin on Russia · команды: ls cat grep awk sed vi wget ping tar gzip find ... · все апплеты: busybox --list · смена директории: cd · выход: exit\"'")
    }

    fun sendLine(command: String) {
        val w = writer ?: return
        try {
            w.write(command)
            w.write("\n")
            w.flush()
        } catch (e: Exception) {
            Log.w(TAG, "sendLine failed", e)
        }
    }

    fun stop() {
        try { writer?.close() } catch (_: Exception) {}
        try { process?.destroy() } catch (_: Exception) {}
    }

    private fun ensureBusybox(binDir: File): File {
        val busybox = File(binDir, "busybox")
        val abi = pickAbi()
        val assetName = "busybox-$abi"
        val needsExtract = !busybox.exists() ||
                busybox.length() == 0L ||
                getInstalledAbi(binDir) != abi
        if (needsExtract) {
            context.assets.open(assetName).use { input ->
                FileOutputStream(busybox).use { output ->
                    input.copyTo(output)
                }
            }
            busybox.setExecutable(true, false)
            File(binDir, ".abi").writeText(abi)
        }
        return busybox
    }

    private fun getInstalledAbi(binDir: File): String? {
        val f = File(binDir, ".abi")
        return if (f.exists()) f.readText().trim() else null
    }

    private fun pickAbi(): String {
        val supported = Build.SUPPORTED_ABIS.toList()
        return when {
            supported.contains("arm64-v8a") -> "arm64-v8a"
            supported.contains("armeabi-v7a") -> "armeabi-v7a"
            supported.contains("x86_64") -> "x86_64"
            else -> supported.firstOrNull() ?: "arm64-v8a"
        }
    }

    /**
     * Symlink (or shim) common busybox applets so users can type `ls` instead of
     * `busybox ls`. Symlinks may fail on some filesystems — fall back to shell
     * shim scripts.
     */
    private fun installBusyboxApplets(busybox: File, binDir: File) {
        val applets = listOf(
            "ls", "cat", "echo", "pwd", "grep", "awk", "sed", "find", "head", "tail",
            "wc", "sort", "uniq", "tr", "cut", "tee", "tar", "gzip", "gunzip", "bzip2",
            "wget", "ping", "nslookup", "ifconfig", "netstat", "vi", "less", "more",
            "df", "du", "free", "top", "ps", "kill", "killall", "uptime", "uname",
            "whoami", "id", "date", "sleep", "true", "false", "test", "expr",
            "basename", "dirname", "mkdir", "rmdir", "rm", "cp", "mv", "ln", "touch",
            "chmod", "chown", "stat", "readlink", "realpath", "which", "env",
            "xargs", "yes", "seq", "md5sum", "sha1sum", "sha256sum", "base64",
            "hostname", "tty", "printf", "clear", "reset", "ash"
        )
        for (name in applets) {
            val link = File(binDir, name)
            if (link.exists()) continue
            val ok = try {
                Os.symlink(busybox.absolutePath, link.absolutePath)
                true
            } catch (e: Throwable) {
                false
            }
            if (!ok) {
                // Fallback: write a tiny shell shim that execs busybox <name>
                link.writeText("#!/system/bin/sh\nexec ${busybox.absolutePath} $name \"$@\"\n")
                link.setExecutable(true, false)
            }
        }
    }

    /** Reflective wrapper to avoid pulling in android.system.Os imports for older APIs. */
    private object Os {
        fun symlink(target: String, linkPath: String) {
            val cls = Class.forName("android.system.Os")
            val m = cls.getMethod("symlink", String::class.java, String::class.java)
            m.invoke(null, target, linkPath)
        }
    }

    companion object {
        private const val TAG = "TerminalSession"
    }
}
