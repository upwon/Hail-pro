package com.aistra.hail.utils

import android.content.pm.PackageManager
import android.os.Bundle
import android.os.Parcel
import android.os.ParcelFileDescriptor
import android.os.ResultReceiver
import com.aistra.hail.BuildConfig
import java.io.File
import java.util.concurrent.CountDownLatch
import java.util.concurrent.FutureTask
import java.util.concurrent.TimeUnit
import rikka.shizuku.Shizuku
import rikka.shizuku.ShizukuBinderWrapper
import rikka.shizuku.SystemServiceHelper

/** Read and change one explicitly selected Android user through Shizuku's shell identity. */
object MultiUserManager {
    data class User(val id: Int, val name: String) {
        val isAppCloneSpace get() = name.trim().equals("MultiApp", ignoreCase = true)
    }

    fun hasPermission(): Boolean = runCatching {
        Shizuku.pingBinder() && Shizuku.checkSelfPermission() == PackageManager.PERMISSION_GRANTED
    }.getOrDefault(false)
    data class PackageState(val packageName: String, val disabled: Boolean)

    private val userPattern = Regex("UserInfo\\{(\\d+):([^:}]*):[^}]*\\}")
    private val packagePattern = Regex("[A-Za-z0-9_]+(?:\\.[A-Za-z0-9_]+)+")

    internal fun parseUsers(output: String, currentUserId: Int): List<User> =
        userPattern.findAll(output).mapNotNull { match ->
            match.groupValues[1].toIntOrNull()?.let { User(it, match.groupValues[2]) }
        }.distinctBy { it.id }.filter { it.id != currentUserId }.toList()

    internal fun parsePackages(output: String): Set<String> = output.lineSequence()
        .map { it.trim() }.filter { it.startsWith("package:") }
        .map { it.removePrefix("package:") }.filter { packagePattern.matches(it) }.toSet()

    internal fun changeCommand(userId: Int, currentUserId: Int, packageName: String, selfPackage: String, disabled: Boolean): List<String> {
        require(userId >= 0 && userId != currentUserId)
        require(packagePattern.matches(packageName) && packageName != selfPackage)
        return listOf(if (disabled) "disable-user" else "enable", "--user", userId.toString(), packageName)
    }

    private fun execute(vararg args: String): String {
        val service = checkNotNull(SystemServiceHelper.getSystemService("package")) {
            "Android package service is unavailable"
        }
        val (readEnd, writeEnd) = ParcelFileDescriptor.createPipe()
        val output = FutureTask {
            ParcelFileDescriptor.AutoCloseInputStream(readEnd).bufferedReader().use { it.readText() }
        }
        try {
            Thread(output, "hail-package-output").apply { isDaemon = true; start() }
            val completed = CountDownLatch(1)
            var exitCode = -1
            val receiver = object : ResultReceiver(null) {
                override fun onReceiveResult(resultCode: Int, resultData: Bundle?) {
                    exitCode = resultCode
                    completed.countDown()
                }
            }
            ParcelFileDescriptor.open(File("/dev/null"), ParcelFileDescriptor.MODE_READ_ONLY).use { input ->
                writeEnd.use { descriptor ->
                    val data = Parcel.obtain()
                    val reply = Parcel.obtain()
                    try {
                        data.writeFileDescriptor(input.fileDescriptor)
                        data.writeFileDescriptor(descriptor.fileDescriptor)
                        data.writeFileDescriptor(descriptor.fileDescriptor)
                        data.writeStringArray(args)
                        data.writeStrongBinder(null) // ShellCallback
                        receiver.writeToParcel(data, 0)
                        // Android's IBinder.SHELL_COMMAND_TRANSACTION is hidden from the SDK.
                        check(ShizukuBinderWrapper(service).transact(0x5f434d44, data, reply, 0)) {
                            "Package service rejected ${args.first()}"
                        }
                        reply.readException()
                    } finally {
                        reply.recycle()
                        data.recycle()
                    }
                }
            }
            check(completed.await(5, TimeUnit.SECONDS)) { "Package service did not return a result" }
            val result = output.get(5, TimeUnit.SECONDS)
            check(exitCode == 0) { result.trim().ifEmpty { "Package command failed ($exitCode)" } }
            return result
        } finally {
            output.cancel(true)
            runCatching { writeEnd.close() }
            runCatching { readEnd.close() }
        }
    }

    fun listUsers(): List<User> {
        val output = execute("list", "users")
        if (!userPattern.containsMatchIn(output)) error("Unable to read Android users: $output")
        return parseUsers(output, HPackages.myUserId)
    }

    private fun listPackages(userId: Int, vararg options: String): Set<String> {
        require(userId >= 0 && userId != HPackages.myUserId)
        return parsePackages(execute("list", "packages", *options, "--user", userId.toString()))
    }

    fun listApps(userId: Int): List<PackageState> {
        val installed = listPackages(userId, "-3")
        val disabled = listPackages(userId, "-3", "-d")
        return installed.filterNot { it == BuildConfig.APPLICATION_ID }.map { PackageState(it, it in disabled) }
    }

    fun setSavedCloneDisabled(userId: Int, packageName: String, disabled: Boolean) {
        check(listUsers().any { it.id == userId && it.isAppCloneSpace }) { "Clone user $userId is unavailable" }
        setDisabled(userId, packageName, disabled)
    }

    fun setDisabled(userId: Int, packageName: String, disabled: Boolean) {
        val command = changeCommand(userId, HPackages.myUserId, packageName, BuildConfig.APPLICATION_ID, disabled)
        val before = listApps(userId).firstOrNull { it.packageName == packageName }
            ?: error("Package is not installed for user $userId")
        if (before.disabled == disabled) return
        execute(*command.toTypedArray())
        val after = listApps(userId).firstOrNull { it.packageName == packageName }
            ?: error("Package state could not be verified for user $userId")
        check(after.disabled == disabled) { "Package state did not change for user $userId" }
    }
}
