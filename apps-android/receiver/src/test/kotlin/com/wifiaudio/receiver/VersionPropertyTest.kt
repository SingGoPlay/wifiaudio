package com.wifiaudio.receiver

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** 属性测试：版本号比较（更新横幅依赖） */
class VersionPropertyTest {
    @Test
    fun compare_versionNumbers() {
        assertTrue(isNewer("v4.27", "4.26"))
        assertTrue(isNewer("v4.28", "4.27"))
        assertFalse(isNewer("v4.27", "4.27"))
        assertFalse(isNewer("v4.26", "4.27"))
        assertTrue(isNewer("5.0", "4.99"))
        assertFalse(isNewer("v4.2", "4.20"))
        assertFalse(isNewer("", "4.27"))
    }
}
