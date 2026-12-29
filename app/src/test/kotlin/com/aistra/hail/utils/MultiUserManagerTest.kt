package com.aistra.hail.utils

import com.aistra.hail.app.AppInfo
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Test

class MultiUserManagerTest {
    @Test fun homeSelectionsKeepTheSamePackageInSeparateSpaces() {
        val main = AppInfo("com.larus.nova")
        val clone = AppInfo("com.larus.nova", cloneUserId = 999)
        val another = AppInfo("com.larus.nova", cloneUserId = 998)
        val selections = mutableSetOf(main, clone, another)

        selections.remove(AppInfo("com.larus.nova", cloneUserId = 999))

        assertEquals(setOf(main, another), selections)
    }

    @Test fun includesColorOsAppClonesButKeepsSystemCloneSeparate() {
        val output = "UserInfo{0:Owner:4c13}\nUserInfo{13:system_clone:30}\n" +
            (996..999).joinToString("\n") { "UserInfo{$it:MultiApp:30}" }

        val appsPageUsers = MultiUserManager.parseUsers(output, 0).filter { it.isAppCloneSpace }

        assertEquals(listOf(996, 997, 998, 999), appsPageUsers.map { it.id })
    }

    @Test fun parsesOtherUsersWithoutAssumingCloneId() {
        val users = MultiUserManager.parseUsers("""
            Users:
              UserInfo{0:Owner:4c13} running
              UserInfo{999:MultiApp:30} running
              UserInfo{12:Work profile:20} running
              UserInfo{999:MultiApp:30} running
        """.trimIndent(), 0)
        assertEquals(listOf(MultiUserManager.User(999, "MultiApp"), MultiUserManager.User(12, "Work profile")), users)
    }

    @Test fun parsesOnlyWellFormedPackageNames() {
        assertEquals(setOf("com.tencent.mm", "com.example.app_2"), MultiUserManager.parsePackages(
            "package:com.tencent.mm\npackage:com.example.app_2\npackage:com.bad;rm -rf /\nError: denied\n"
        ))
    }

    @Test fun commandsAlwaysTargetSelectedUserAndRejectUnsafeInput() {
        assertEquals(listOf("disable-user", "--user", "999", "com.tencent.mm"), MultiUserManager.changeCommand(999, 0, "com.tencent.mm", "com.upwon.hailpro", true))
        assertEquals(listOf("enable", "--user", "999", "com.tencent.mm"), MultiUserManager.changeCommand(999, 0, "com.tencent.mm", "com.upwon.hailpro", false))
        assertThrows(IllegalArgumentException::class.java) { MultiUserManager.changeCommand(0, 0, "com.tencent.mm", "com.upwon.hailpro", true) }
        assertThrows(IllegalArgumentException::class.java) { MultiUserManager.changeCommand(999, 0, "com.upwon.hailpro", "com.upwon.hailpro", true) }
        assertThrows(IllegalArgumentException::class.java) { MultiUserManager.changeCommand(999, 0, "com.bad;rm", "com.upwon.hailpro", true) }
    }
}
