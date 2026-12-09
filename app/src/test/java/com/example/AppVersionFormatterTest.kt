package com.example

import com.example.utils.AppVersionFormatter
import org.junit.Assert.assertEquals
import org.junit.Test

class AppVersionFormatterTest {

    @Test
    fun `plain version formats with single lowercase v prefix`() {
        assertEquals("v1.0.2", AppVersionFormatter.formattedAppVersion("1.0.2"))
        assertEquals("الإصدار: v1.0.2", AppVersionFormatter.formattedAppVersionLabel("1.0.2"))
    }

    @Test
    fun `lowercase v prefix does not duplicate v`() {
        assertEquals("v1.0.2", AppVersionFormatter.formattedAppVersion("v1.0.2"))
        assertEquals("الإصدار: v1.0.2", AppVersionFormatter.formattedAppVersionLabel("v1.0.2"))
    }

    @Test
    fun `uppercase V prefix and whitespace normalize cleanly`() {
        assertEquals("v1.0.2", AppVersionFormatter.formattedAppVersion("V1.0.2"))
        assertEquals("v1.0.2", AppVersionFormatter.formattedAppVersion("  v1.0.2  "))
        assertEquals("v1.0.2", AppVersionFormatter.formattedAppVersion("vv1.0.2"))
    }

    @Test
    fun `build config version matches version properties value`() {
        assertEquals("1.0.8", BuildConfig.VERSION_NAME)
        assertEquals("v1.0.8", AppVersionFormatter.formattedAppVersion())
        assertEquals("الإصدار: v1.0.8", AppVersionFormatter.formattedAppVersionLabel())
    }
}
