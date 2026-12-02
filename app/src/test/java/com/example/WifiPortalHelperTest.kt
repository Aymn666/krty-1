package com.example

import com.example.utils.WifiPortalHelper
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class WifiPortalHelperTest {

    @Test
    fun detectsStatusAndBalanceUrlsAccurately() {
        assertTrue(WifiPortalHelper.isBalanceOrStatusUrl("http://10.0.0.1/status"))
        assertTrue(WifiPortalHelper.isBalanceOrStatusUrl("http://ataq.net/status.html"))
        assertTrue(WifiPortalHelper.isBalanceOrStatusUrl("http://c.net/alogin"))
        assertTrue(WifiPortalHelper.isBalanceOrStatusUrl("http://192.168.88.1/balance?user=123"))

        assertFalse(WifiPortalHelper.isBalanceOrStatusUrl("http://10.0.0.1/login"))
        assertFalse(WifiPortalHelper.isBalanceOrStatusUrl("http://ataq.net/login.html"))
        assertFalse(WifiPortalHelper.isBalanceOrStatusUrl(""))
    }

    @Test
    fun escapesJsStringsSafely() {
        assertEquals("6891077607", WifiPortalHelper.escapeJsString("6891077607"))
        assertEquals("ab\\'cd\\\\ef", WifiPortalHelper.escapeJsString("ab'cd\\ef"))
    }

    @Test
    fun buildsAutoFillScriptWithCodeAndKeywords() {
        val script = WifiPortalHelper.buildAutoFillAndSubmitScript("6l6gns7w", autoClick = true)
        assertTrue(script.contains("var cardCode = '6l6gns7w';"))
        assertTrue(script.contains("var shouldAutoClick = true;"))
        assertTrue(script.contains("رقم الكرت"))
        assertTrue(script.contains("دخول للإنترنت"))
        assertTrue(script.contains("تسجيل الدخول"))
    }

    @Test
    fun buildsBalanceCheckScriptWithErrorMessageExtraction() {
        val script = WifiPortalHelper.buildBalancePageCheckScript()
        assertTrue(script.contains("hasLoginInput"))
        assertTrue(script.contains("hasBalanceKeywords"))
        assertTrue(script.contains("hasErrorKeywords"))
        assertTrue(script.contains("errorMessage"))
        assertTrue(script.contains("لا يوجد رصيد"))
        assertTrue(script.contains("نفاد"))
        assertTrue(script.contains("credit"))
    }

    @Test
    fun buildsPrepareSilentSessionScriptWithAlertHookAndSnapshot() {
        val script = WifiPortalHelper.buildPrepareSilentSessionScript()
        assertTrue(script.contains("__kartiAlertHooked"))
        assertTrue(script.contains("__kartiLastAlert"))
        assertTrue(script.contains("window.alert"))
        assertTrue(script.contains("__kartiPreSubmitLines"))
    }

    @Test
    fun buildsRealDomSilentInspectorScriptWithAlertsErrorsLogoutAndStatusDetails() {
        val script = WifiPortalHelper.buildSilentInspectorScript()
        assertTrue(script.contains("alertMessage"))
        assertTrue(script.contains("hasLogoutButton"))
        assertTrue(script.contains("statusDetails"))
        assertTrue(script.contains("remainingBalanceRaw"))
        assertTrue(script.contains("remainingTimeRaw"))
        assertTrue(script.contains("التحميل المتبقي"))
        assertTrue(script.contains("الباقي من التحميل"))
        assertTrue(script.contains("bytes left"))
        assertTrue(script.contains("ميجابايت"))
        assertTrue(script.contains("جيجابايت"))
        assertTrue(script.contains(".notice"))
        assertTrue(script.contains(".msg"))
        assertTrue(script.contains("isReddishColor"))
        assertTrue(script.contains("isConfirmedStatusDom"))
        assertTrue(script.contains("مستخدم في"))
        assertTrue(script.contains("جهاز آخر"))
        assertTrue(script.contains("limit reached"))
        assertTrue(script.contains("uptime limit"))
        assertTrue(script.contains("out of credit"))
        assertFalse(script.contains("'اسم المستخدم'"))
        assertFalse(script.contains("'رصيدك'"))
    }

    @Test
    fun formatsExtractedBalanceUnitsCleanlyInArabic() {
        assertEquals("2040 ميجا", WifiPortalHelper.formatExtractedBalance("2040 MB"))
        assertEquals("4.5 جيجا", WifiPortalHelper.formatExtractedBalance("4.50 GB"))
        assertEquals("4.5 جيجا", WifiPortalHelper.formatExtractedBalance("4608 MiB"))
        assertEquals("2040 ميجا", WifiPortalHelper.formatExtractedBalance("2088960 KB"))
        assertEquals("500 ميجا", WifiPortalHelper.formatExtractedBalance("524288000 B"))
        assertEquals("4.5 جيجا", WifiPortalHelper.formatExtractedBalance("4831838208 B"))
        assertEquals("2040 ميجا", WifiPortalHelper.formatExtractedBalance("٢٠٤٠ ميجابايت"))
        assertEquals("", WifiPortalHelper.formatExtractedBalance(""))
    }

    @Test
    fun formatsExtractedRemainingTimeCleanly() {
        assertEquals("10 يوم و 5 ساعة", WifiPortalHelper.formatExtractedTimeLeft("10d 5h"))
        assertEquals("12 يوم", WifiPortalHelper.formatExtractedTimeLeft("١٢ يوم"))
        assertEquals("40 ساعة", WifiPortalHelper.formatExtractedTimeLeft("40 ساعة"))
        assertEquals("05:30:00", WifiPortalHelper.formatExtractedTimeLeft("05:30:00"))
        assertEquals("", WifiPortalHelper.formatExtractedTimeLeft(""))
    }
}
