package com.plugin.russia.terminal

import android.content.Context
import android.util.Log
import java.io.BufferedReader
import java.io.File
import java.io.InputStreamReader
import java.io.OutputStreamWriter
import java.io.PrintWriter
import kotlin.concurrent.thread

/**
 * Wraps a /system/bin/sh subprocess.
 *
 * busybox is shipped inside the APK as `jniLibs/<abi>/libbusybox.so`, which the
 * installer places at `applicationInfo.nativeLibraryDir/libbusybox.so` with the
 * executable bit and an exec-allowed SELinux context (`app_lib_file`). Binaries
 * under `/data/data/<pkg>/files/` would be denied exec on Android 10+, so we do
 * NOT copy busybox there. Instead we create symlinks in `filesDir/bin/<applet>`
 * → `nativeLibraryDir/libbusybox.so`; exec follows the symlink and the kernel
 * checks the final file, which is allowed.
 *
 * Line-mode terminal (no PTY): TUI programs needing raw terminal control will
 * not render correctly. Pipelines, scripting, `vi`-basic, and inspection work.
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
        val tmpDir = File(context.cacheDir, "tmp").apply { mkdirs() }

        val busyboxLib = File(context.applicationInfo.nativeLibraryDir, "libbusybox.so")
        if (!busyboxLib.exists()) {
            onError("FATAL: libbusybox.so не найден в ${busyboxLib.parent}\n")
            return
        }

        installBusyboxApplets(busyboxLib, binDir)

        val pb = ProcessBuilder("/system/bin/sh")
            .redirectErrorStream(false)
            .directory(home)

        val env = pb.environment()
        env["HOME"] = home.absolutePath
        env["TMPDIR"] = tmpDir.absolutePath
        env["PREFIX"] = context.filesDir.absolutePath
        env["PATH"] = "${binDir.absolutePath}:${context.applicationInfo.nativeLibraryDir}:/system/bin:/system/xbin:/vendor/bin:${env["PATH"] ?: ""}"
        env["PS1"] = "$ "
        env["TERM"] = "dumb"
        env["LANG"] = "C.UTF-8"
        env["BUSYBOX"] = busyboxLib.absolutePath

        val proc = pb.start()
        process = proc
        writer = PrintWriter(OutputStreamWriter(proc.outputStream, Charsets.UTF_8), false)

        thread(name = "term-stdout", isDaemon = true) {
            BufferedReader(InputStreamReader(proc.inputStream, Charsets.UTF_8)).use { r ->
                val buf = CharArray(1024)
                while (true) {
                    val n = try { r.read(buf) } catch (_: Exception) { -1 }
                    if (n <= 0) break
                    onOutput(String(buf, 0, n))
                }
            }
        }
        thread(name = "term-stderr", isDaemon = true) {
            BufferedReader(InputStreamReader(proc.errorStream, Charsets.UTF_8)).use { r ->
                val buf = CharArray(1024)
                while (true) {
                    val n = try { r.read(buf) } catch (_: Exception) { -1 }
                    if (n <= 0) break
                    onError(String(buf, 0, n))
                }
            }
        }
        thread(name = "term-wait", isDaemon = true) {
            val code = try { proc.waitFor() } catch (_: InterruptedException) { -1 }
            onExit(code)
        }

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

    /**
     * Create symlinks filesDir/bin/<applet> → nativeLibraryDir/libbusybox.so.
     * busybox is a multi-call binary that inspects argv[0] to pick the applet.
     *
     * On first run we query `libbusybox.so --list` directly to get every applet
     * the bundled build supports (≈300), so users don't have to type the
     * `busybox` prefix for anything.
     */
    private fun installBusyboxApplets(busyboxLib: File, binDir: File) {
        val markerVersion = 2 // bump to force re-symlink on upgrade
        val marker = File(binDir, ".installed-v$markerVersion")
        if (marker.exists()) return

        // Clear stale links from any previous install
        binDir.listFiles()?.forEach { runCatching { it.delete() } }

        val applets = queryApplets(busyboxLib).ifEmpty { DEFAULT_APPLETS }

        // Always ensure `busybox` itself is linked
        val allNames = (applets + listOf("busybox")).distinct()

        var created = 0
        for (name in allNames) {
            if (name.isBlank()) continue
            val link = File(binDir, name)
            if (link.exists()) continue
            val ok = runCatching {
                Os.symlink(busyboxLib.absolutePath, link.absolutePath)
            }.isSuccess
            if (!ok) {
                // Fallback: wrapper script (still needs the applet name, use BUSYBOX env)
                link.writeText("#!/system/bin/sh\nexec \"\$BUSYBOX\" $name \"\$@\"\n")
                link.setExecutable(true, false)
            }
            created++
        }
        marker.writeText("ok $created")
    }

    private fun queryApplets(busyboxLib: File): List<String> {
        return try {
            val p = ProcessBuilder(busyboxLib.absolutePath, "--list")
                .redirectErrorStream(true)
                .start()
            val out = p.inputStream.bufferedReader(Charsets.UTF_8).readText()
            p.waitFor()
            out.lineSequence()
                .map { it.trim() }
                .filter { it.isNotEmpty() && it.matches(Regex("[A-Za-z0-9._-]+")) }
                .toList()
        } catch (e: Exception) {
            Log.w(TAG, "busybox --list failed", e)
            emptyList()
        }
    }

    private object Os {
        fun symlink(target: String, linkPath: String) {
            val cls = Class.forName("android.system.Os")
            val m = cls.getMethod("symlink", String::class.java, String::class.java)
            m.invoke(null, target, linkPath)
        }
    }

    companion object {
        private const val TAG = "TerminalSession"
        private val DEFAULT_APPLETS = listOf(
            "ls", "cat", "echo", "pwd", "grep", "awk", "sed", "find", "head", "tail",
            "wc", "sort", "uniq", "tr", "cut", "tee", "tar", "gzip", "gunzip", "bzip2",
            "wget", "ping", "nslookup", "ifconfig", "netstat", "vi", "less", "more",
            "df", "du", "free", "top", "ps", "kill", "killall", "uptime", "uname",
            "whoami", "id", "date", "sleep", "true", "false", "test", "expr",
            "basename", "dirname", "mkdir", "rmdir", "rm", "cp", "mv", "ln", "touch",
            "chmod", "chown", "stat", "readlink", "realpath", "which", "env",
            "xargs", "yes", "seq", "md5sum", "sha1sum", "sha256sum", "base64",
            "hostname", "tty", "printf", "clear", "reset", "ash", "sh", "nc", "telnet",
            "traceroute", "route", "arp", "dd", "sync", "mount", "umount",
            "cpio", "ar", "zip", "unzip", "hexdump", "od", "strings", "diff", "patch"
        )
    }
}
