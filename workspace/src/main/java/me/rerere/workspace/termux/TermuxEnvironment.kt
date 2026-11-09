package me.rerere.workspace.termux

import java.io.File

/**
 * Where Termux lives on the device. Plenum shares Termux's UID (android.uid.system), so
 * its bash, home and prefix are directly usable from the app process. Overridable so
 * unit tests can point at a scratch tree with the host's bash.
 */
data class TermuxEnvironment(
    val prefix: String = "/data/data/com.termux/files/usr",
    val home: String = "/data/data/com.termux/files/home",
) {
    val bash: String get() = "$prefix/bin/bash"

    fun isAvailable(): Boolean = File(bash).let { it.exists() && it.canExecute() }

    fun env(): Map<String, String> = linkedMapOf(
        "HOME" to home,
        "PREFIX" to prefix,
        "TMPDIR" to "$prefix/tmp",
        "PATH" to "$prefix/bin:$prefix/bin/applets:/system/bin:/system/xbin",
        "LANG" to "C.UTF-8",
        "TERM" to "xterm-256color",
    )
}
