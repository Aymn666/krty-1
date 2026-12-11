package com.example.session

import java.util.Locale

data class ClassifiedPortalError(
    val reason: LoginFailureReason,
    val userMessage: String,
    val sanitizedRawMessage: String
)

/**
 * Pure classifier for MikroTik / captive portal failure messages in Arabic and English.
 * Ensures any accidentally echoed card codes are redacted via [CardCodeRedactor] /
 * [SensitiveCardCode] before storing or surfacing diagnostics.
 */
object PortalErrorClassifier {

    fun classifyPortalError(
        rawMessage: String,
        cardCodeToRedact: SensitiveCardCode? = null,
        cardMasker: (String) -> String = CardCodeRedactor::mask
    ): ClassifiedPortalError {
        val sanitized = sanitizePortalMessage(rawMessage, cardCodeToRedact, cardMasker)
        val normalized = sanitized.lowercase(Locale.ROOT)
        val reason = detectReason(normalized)
        return ClassifiedPortalError(
            reason = reason,
            userMessage = defaultMessageFor(reason),
            sanitizedRawMessage = sanitized
        )
    }

    fun classifyFailure(
        explicitReason: LoginFailureReason,
        rawPortalMessage: String? = null,
        cardCodeToRedact: SensitiveCardCode? = null,
        cardMasker: (String) -> String = CardCodeRedactor::mask
    ): ClassifiedPortalError {
        val sanitized = rawPortalMessage
            ?.let { sanitizePortalMessage(it, cardCodeToRedact, cardMasker) }
            .orEmpty()
        val resolvedReason = if (explicitReason == LoginFailureReason.UNKNOWN && sanitized.isNotBlank()) {
            detectReason(sanitized.lowercase(Locale.ROOT))
        } else {
            explicitReason
        }
        return ClassifiedPortalError(
            reason = resolvedReason,
            userMessage = defaultMessageFor(resolvedReason),
            sanitizedRawMessage = sanitized
        )
    }

    fun defaultMessageFor(reason: LoginFailureReason): String = when (reason) {
        LoginFailureReason.INVALID_CARD ->
            "رقم الكرت غير صحيح أو غير مسجّل في هذه الشبكة."
        LoginFailureReason.EXPIRED_CARD ->
            "انتهت صلاحية هذا الكرت."
        LoginFailureReason.NO_BALANCE ->
            "انتهى رصيد هذا الكرت."
        LoginFailureReason.TIME_EXHAUSTED ->
            "انتهى الوقت المتاح لهذا الكرت."
        LoginFailureReason.ALREADY_IN_USE ->
            "هذا الكرت مستخدم حالياً على جهاز آخر أو وصل للحد الأقصى للجلسات."
        LoginFailureReason.FORM_NOT_FOUND ->
            "لم يتم العثور على حقل إدخال الكرت في صفحة البوابة."
        LoginFailureReason.SUBMIT_BUTTON_NOT_FOUND ->
            "لم يتم العثور على زر تسجيل الدخول في صفحة البوابة."
        LoginFailureReason.PORTAL_UNREACHABLE ->
            "تعذر الوصول إلى صفحة بوابة الشبكة."
        LoginFailureReason.TIMEOUT ->
            "انتهت مهلة انتظار استجابة البوابة."
        LoginFailureReason.UNVERIFIED_AFTER_SUBMIT ->
            "تم إرسال الكرت لكن لم يتم تأكيد تسجيل الدخول بعد."
        LoginFailureReason.CONNECTED_NO_INTERNET ->
            "تم قبول الكرت أو الاتصال بالشبكة ولكن لا يوجد إنترنت فعلي حالياً."
        LoginFailureReason.USER_CANCELLED ->
            "تم إلغاء محاولة تسجيل الدخول."
        LoginFailureReason.UNKNOWN ->
            "تعذر إتمام تسجيل الدخول. تأكد من الكرت أو حاول عبر المتصفح."
    }

    fun sanitizePortalMessage(
        rawMessage: String,
        cardCodeToRedact: SensitiveCardCode? = null,
        cardMasker: (String) -> String = CardCodeRedactor::mask
    ): String {
        val normalized = rawMessage
            .replace(Regex("\\s+"), " ")
            .trim()
        return cardCodeToRedact?.redactIn(normalized, cardMasker) ?: normalized
    }

    private fun detectReason(normalized: String): LoginFailureReason {
        if (normalized.isBlank()) return LoginFailureReason.UNKNOWN

        return when {
            containsAny(
                normalized,
                "no more sessions are allowed",
                "simultaneous session",
                "already logged in",
                "already in use",
                "session limit",
                "مستخدم حاليا",
                "مستخدَم",
                "مستخدم في جهاز",
                "جهاز آخر",
                "جهاز اخر",
                "تجاوز عدد الجلسات",
                "الحد الأقصى للجلسات",
                "الحد الاقصى للجلسات",
                "متصل بالفعل"
            ) -> LoginFailureReason.ALREADY_IN_USE

            containsAny(
                normalized,
                "expired",
                "validity ended",
                "account has expired",
                "انتهت صلاحية",
                "انتهاء الصلاحية",
                "منتهي الصلاحية",
                "صلاحية الكرت"
            ) -> LoginFailureReason.EXPIRED_CARD

            containsAny(
                normalized,
                "uptime limit",
                "session time",
                "no time left",
                "time limit reached",
                "out of time",
                "انتهى الوقت",
                "نفاد الوقت",
                "نفد الوقت",
                "انتهت مدة",
                "رصيد الوقت"
            ) -> LoginFailureReason.TIME_EXHAUSTED

            containsAny(
                normalized,
                "traffic limit",
                "download limit",
                "transfer limit",
                "quota exceeded",
                "no balance",
                "out of credit",
                "no more credit",
                "انتهى الرصيد",
                "نفد الرصيد",
                "نفاد الرصيد",
                "لا يوجد رصيد",
                "الرصيد صفر",
                "استهلاك الباقة",
                "انتهت الحصة",
                "انتهت الجيجا"
            ) -> LoginFailureReason.NO_BALANCE

            containsAny(
                normalized,
                "invalid username",
                "invalid password",
                "invalid user",
                "user not found",
                "unknown user",
                "wrong password",
                "wrong code",
                "invalid voucher",
                "invalid pin",
                "authentication failed",
                "الكرت غير صحيح",
                "الكرت غير موجود",
                "المستخدم غير موجود",
                "رقم الكرت خطأ",
                "رقم الكرت غير صحيح",
                "الرمز غير صحيح",
                "الكود غير صحيح",
                "غير مسجل",
                "غير صالح",
                "بيانات الدخول غير صحيحة",
                "خطأ في اسم المستخدم",
                "كلمة المرور غير صحيحة"
            ) -> LoginFailureReason.INVALID_CARD

            containsAny(
                normalized,
                "submit button not found",
                "login button not found",
                "زر الدخول غير موجود",
                "لم يتم العثور على زر"
            ) -> LoginFailureReason.SUBMIT_BUTTON_NOT_FOUND

            containsAny(
                normalized,
                "form not found",
                "input not found",
                "field not found",
                "لم يتم العثور على حقل",
                "حقل الإدخال"
            ) -> LoginFailureReason.FORM_NOT_FOUND

            containsAny(
                normalized,
                "timed out",
                "timeout",
                "انتهت المهلة",
                "انتهت مهلة"
            ) -> LoginFailureReason.TIMEOUT

            containsAny(
                normalized,
                "err_connection",
                "err_name_not_resolved",
                "err_address_unreachable",
                "connection refused",
                "unable to reach",
                "unreachable",
                "تعذر الاتصال",
                "تعذر الوصول",
                "البوابة غير متاحة"
            ) -> LoginFailureReason.PORTAL_UNREACHABLE

            containsAny(
                normalized,
                "connected without internet",
                "no internet",
                "لا يوجد إنترنت",
                "لا يوجد انترنت"
            ) -> LoginFailureReason.CONNECTED_NO_INTERNET

            containsAny(
                normalized,
                "unverified",
                "لم يتم التحقق",
                "لم يتم تأكيد"
            ) -> LoginFailureReason.UNVERIFIED_AFTER_SUBMIT

            else -> LoginFailureReason.UNKNOWN
        }
    }

    private fun containsAny(text: String, vararg needles: String): Boolean =
        needles.any { text.contains(it) }
}
