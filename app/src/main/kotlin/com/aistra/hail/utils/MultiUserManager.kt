package com.aistra.hail.utils

import android.os.ParcelFileDescriptor
import com.aistra.hail.BuildConfig
import moe.shizuku.server.IShizukuService
import rikka.shizuku.Shizuku

/** Read and change one explicitly selected Android user through Shizuku's shell identity. */
object MultiUserManager {
    data class User(val id: Int, val name: String)
    data class PackageState(val packageName: String, val disabled: Boolean)

    private val userPattern = Regex("UserInfo\\{(\\d+):([^:}]*):[^}]*}")
    private val packagePattern = Regex("[A-Za-z0-9_]+(?:\\.[A-Za-z0-9_]+)+")

    internal fun parseUsers(output: String, currentUserId: Int): List<User> =
        userPattern.findAll(output).mapNotNull { match ->
            match.groupValues[1].toIntOrNull()?.let { User(it, match.groupValues[2]) }
        }.distinctBy { it.id }.filter { it.id != currentUserId }.toList()

    internal fun parsePackages(output: String): Set<String> = output.lineSequence()
        .map { it.trim() }.filter { it.startsWith("package:") }
        .map { it.removePrefix("package:") }.filter { packagePattern.matches(it) }.toSet()

    internal fun changeCommand(userId: Int, currentUserId: Int, packageName: String, selfPackage: String, disabled: Boolean): String {
        require(userId >= 0 && userId != currentUserId)
        require(packagePattern.matches(packageName) && packageName != selfPackage)
        return "pm ${if (disabled) "disable-user" else "enable"} --user $userId $packageName"
    }

    private fun execute(command: String): String {
        val process = IShizukuService.Stub.asInterface(Shizuku.getBinder())
            .newProcess(arrayOf("sh", "-c", "exec 2>&1\n$command"), null, null)
        // Drain the pipe before waiting: a long package list can otherwise fill the pipe.
        val output = ParcelFileDescriptor.AutoCloseInputStream(process.inputStream).bufferedReader().use { it.readText() }
        ParcelFileDescriptor.AutoCloseInputStream(process.errorStream).close()
        val exit = process.waitFor()
        process.destroy()
        if (exit != 0) error(output.trim().ifEmpty { "Command failed ($exit)" })
        return output
    }

    fun listUsers(): List<User> {
        val output = execute("pm list users")
        if (!userPattern.containsMatchIn(output)) error("Unable to read Android users: $output")
        return parseUsers(output, HPackages.myUserId)
    }

    private fun listPackages(userId: Int, options: String): Set<String> {
        require(userId >= 0 && userId != HPackages.myUserId)
        return parsePackages(execute("pm list packages $options --user $userId"))
    }

    fun listApps(userId: Int): List<PackageState> {
        val installed = listPackages(userId, "-3")
        val disabled = listPackages(userId, "-3 -d")
        return installed.filterNot { it == BuildConfig.APPLICATION_ID }.map { PackageState(it, it in disabled) }
    }

    fun setDisabled(userId: Int, packageName: String, disabled: Boolean) {
        val command = changeCommand(userId, HPackages.myUserId, packageName, BuildConfig.APPLICATION_ID, disabled)
        val before = listApps(userId).firstOrNull { it.packageName == packageName }
            ?: error("Package is not installed for user $userId")
        if (before.disabled == disabled) return
        execute(command)
        val after = listApps(userId).firstOrNull { it.packageName == packageName }
            ?: error("Package state could not be verified for user $userId")
        check(after.disabled == disabled) { "Package state did not change for user $userId" }
    }
}
