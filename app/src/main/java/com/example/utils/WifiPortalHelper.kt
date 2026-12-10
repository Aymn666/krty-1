package com.example.utils

import android.annotation.SuppressLint
import android.content.Context
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.os.Build
import android.webkit.CookieManager
import android.webkit.WebSettings
import android.webkit.WebView
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.net.HttpURLConnection
import java.net.URL
import java.util.Locale
import kotlin.math.abs
import kotlin.math.roundToLong

object WifiPortalHelper {

    const val CAPTIVE_PROBE_URL = "http://connectivitycheck.gstatic.com/generate_204"
    const val DEFAULT_GATEWAY_URL = "http://10.0.0.1"

    data class WifiInternetCheckResult(
        val probePassed: Boolean = false,
        val isValidatedSameWifi: Boolean = false,
        val networkHandle: Long = -1L,
        val matchedExpectedHandle: Boolean = false
    )

    fun findWifiNetwork(
        context: Context,
        expectedNetworkHandle: Long = -1L
    ): Network? {
        val cm = context.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager
            ?: return null
        @Suppress("DEPRECATION")
        val allNetworks = cm.allNetworks
        if (expectedNetworkHandle >= 0L) {
            for (network in allNetworks) {
                if (network.networkHandle != expectedNetworkHandle) continue
                val caps = cm.getNetworkCapabilities(network) ?: continue
                if (caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI)) {
                    return network
                }
            }
            return null
        }

        var fallbackWifi: Network? = null
        for (network in allNetworks) {
            val caps = cm.getNetworkCapabilities(network) ?: continue
            if (caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI)) {
                val isCaptiveOrUnvalidated = caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_CAPTIVE_PORTAL) ||
                    !caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED)
                if (isCaptiveOrUnvalidated) {
                    return network
                }
                if (fallbackWifi == null) {
                    fallbackWifi = network
                }
            }
        }
        return fallbackWifi
    }

    fun bindToWifiNetwork(context: Context): Network? {
        val cm = context.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager
            ?: return null
        val wifiNetwork = findWifiNetwork(context) ?: return null
        runCatching {
            cm.bindProcessToNetwork(wifiNetwork)
        }
        return wifiNetwork
    }

    fun unbindProcessNetwork(context: Context) {
        val cm = context.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager
            ?: return
        runCatching {
            cm.bindProcessToNetwork(null)
        }
    }

    fun resolvePortalStartUrl(context: Context): String {
        val cm = context.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager
            ?: return DEFAULT_GATEWAY_URL
        val targetNetwork = findWifiNetwork(context) ?: return DEFAULT_GATEWAY_URL
        val linkProps = cm.getLinkProperties(targetNetwork) ?: return DEFAULT_GATEWAY_URL

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            val dhcpHost = linkProps.dhcpServerAddress?.hostAddress
            if (!dhcpHost.isNullOrBlank() && !dhcpHost.contains(':')) {
                return "http://$dhcpHost"
            }
        }

        for (route in linkProps.routes) {
            val gateway = route.gateway
            if (route.isDefaultRoute && gateway != null && !gateway.isLoopbackAddress) {
                val host = gateway.hostAddress
                if (!host.isNullOrBlank() && !host.contains(':')) {
                    return "http://$host"
                }
            }
        }

        return DEFAULT_GATEWAY_URL
    }

    fun isBalanceOrStatusUrl(url: String): Boolean {
        val lower = url.lowercase()
        if (lower.isBlank()) return false
        if (lower.contains("/login")) return false
        return lower.contains("/status") ||
            lower.contains("status.html") ||
            lower.contains("/alogin") ||
            lower.contains("alogin.html") ||
            lower.contains("/balance") ||
            lower.contains("/success")
    }

    /**
     * Unified WebView engine configuration shared by Preview Login (PortalBrowserActivity)
     * and Silent Login (SilentPortalLoginService) so cookies, JS, DOM storage, and viewport
     * behavior are 100% identical.
     */
    @SuppressLint("SetJavaScriptEnabled")
    fun configurePortalWebView(webView: WebView) {
        runCatching {
            CookieManager.getInstance().apply {
                setAcceptCookie(true)
                setAcceptThirdPartyCookies(webView, true)
            }
        }
        webView.settings.apply {
            javaScriptEnabled = true
            domStorageEnabled = true
            loadsImagesAutomatically = true
            useWideViewPort = true
            loadWithOverviewMode = true
            builtInZoomControls = true
            displayZoomControls = false
            setSupportMultipleWindows(false)
            mixedContentMode = WebSettings.MIXED_CONTENT_COMPATIBILITY_MODE
            cacheMode = WebSettings.LOAD_DEFAULT
        }
    }

    fun escapeJsString(value: String): String {
        val sb = StringBuilder(value.length + 8)
        for (ch in value) {
            when (ch) {
                '\\' -> sb.append("\\\\")
                '\'' -> sb.append("\\'")
                '"' -> sb.append("\\\"")
                '\n' -> sb.append("\\n")
                '\r' -> sb.append("\\r")
                '\t' -> sb.append("\\t")
                else -> sb.append(ch)
            }
        }
        return sb.toString()
    }

    /**
     * Generates a safe, self-contained JS snippet that locates the MikroTik voucher input field
     * (without popping up the soft keyboard), injects the card code, dispatches DOM input/change
     * events, and clicks the matching login/submit button.
     */
    fun buildAutoFillAndSubmitScript(code: String, autoClick: Boolean): String {
        val escapedCode = escapeJsString(code)
        val clickFlag = if (autoClick) "true" else "false"
        return """
            (function() {
                try {
                    var cardCode = '$escapedCode';
                    var shouldAutoClick = $clickFlag;
                    var inputKeywords = [
                        'رقم الكرت', 'ادخل رقم الكرت', 'أدخل رقم الكرت', 'ادخل رمز الدخول',
                        'رمز الدخول', 'الكرت', 'كود', 'اسم المستخدم',
                        'card number', 'card', 'voucher', 'pin', 'code', 'username', 'user', 'login'
                    ];
                    var buttonKeywords = [
                        'تسجيل الدخول', 'دخول للإنترنت', 'دخول الإنترنت', 'دخول الانترنت',
                        'تسجيل', 'دخول', 'اتصال', 'موافق',
                        'log in', 'login', 'sign in', 'connect', 'submit', 'ok'
                    ];
                    var ignoredButtonKeywords = [
                        'الأسعار', 'الاسعار', 'أماكن البيع', 'اماكن البيع', 'معلومات',
                        'إدارة', 'ادارة', 'محو الكل', 'تحديثات', 'سرعة', 'إلغاء', 'الغاء',
                        'إغلاق', 'اغلاق', 'نسخ', 'whatsapp', 'واتساب', 'استفسار'
                    ];

                    function isVisible(el) {
                        if (!el) return false;
                        var style = window.getComputedStyle(el);
                        if (style.display === 'none' || style.visibility === 'hidden' || style.opacity === '0') return false;
                        var rect = el.getBoundingClientRect();
                        return rect.width > 0 && rect.height > 0;
                    }

                    function collectInputs(doc) {
                        var list = [];
                        try {
                            var nodes = doc.querySelectorAll('input');
                            for (var i = 0; i < nodes.length; i++) {
                                list.push({ el: nodes[i], doc: doc });
                            }
                            var frames = doc.querySelectorAll('iframe');
                            for (var f = 0; f < frames.length; f++) {
                                try {
                                    var fDoc = frames[f].contentDocument || frames[f].contentWindow.document;
                                    if (fDoc) {
                                        list = list.concat(collectInputs(fDoc));
                                    }
                                } catch (e) {}
                            }
                        } catch (e) {}
                        return list;
                    }

                    var allInputs = collectInputs(document);
                    var bestInputEntry = null;
                    var bestInputScore = -9999;

                    for (var i = 0; i < allInputs.length; i++) {
                        var entry = allInputs[i];
                        var el = entry.el;
                        var t = (el.type || 'text').toLowerCase();
                        if (t === 'hidden' || t === 'submit' || t === 'button' || t === 'checkbox' || t === 'radio' || t === 'reset' || t === 'file') {
                            continue;
                        }
                        if (el.disabled || el.readOnly || !isVisible(el)) continue;

                        var meta = [
                            el.placeholder || '',
                            el.name || '',
                            el.id || '',
                            el.getAttribute('aria-label') || '',
                            el.className || ''
                        ].join(' ').toLowerCase();

                        var score = 10;
                        if (meta.indexOf('search') !== -1 || meta.indexOf('بحث') !== -1) score -= 50;
                        for (var k = 0; k < inputKeywords.length; k++) {
                            if (meta.indexOf(inputKeywords[k]) !== -1) {
                                score += 100;
                                break;
                            }
                        }
                        if (t === 'text' || t === 'tel' || t === 'number') score += 15;
                        if (score > bestInputScore) {
                            bestInputScore = score;
                            bestInputEntry = entry;
                        }
                    }

                    if (!bestInputEntry || bestInputScore < 0) {
                        return JSON.stringify({ filled: false, submitted: false, reason: 'no_input' });
                    }

                    var targetInput = bestInputEntry.el;
                    var targetDoc = bestInputEntry.doc;

                    var nativeSetter = Object.getOwnPropertyDescriptor(window.HTMLInputElement.prototype, 'value');
                    if (nativeSetter && nativeSetter.set) {
                        nativeSetter.set.call(targetInput, cardCode);
                    } else {
                        targetInput.value = cardCode;
                    }
                    targetInput.setAttribute('value', cardCode);
                    targetInput.dispatchEvent(new Event('input', { bubbles: true }));
                    targetInput.dispatchEvent(new Event('change', { bubbles: true }));
                    targetInput.dispatchEvent(new KeyboardEvent('keyup', { bubbles: true, key: 'Enter' }));

                    if (!shouldAutoClick) {
                        return JSON.stringify({ filled: true, submitted: false, reason: 'auto_click_disabled' });
                    }

                    var candidates = targetDoc.querySelectorAll('button, input[type="submit"], input[type="button"], a, [role="button"], [onclick]');
                    var bestBtn = null;
                    var bestBtnScore = -9999;
                    var inputForm = targetInput.form;

                    for (var b = 0; b < candidates.length; b++) {
                        var btn = candidates[b];
                        if (btn.disabled || !isVisible(btn)) continue;

                        var rawText = (
                            (btn.innerText || '') + ' ' +
                            (btn.textContent || '') + ' ' +
                            (btn.value || '') + ' ' +
                            (btn.getAttribute('aria-label') || '') + ' ' +
                            (btn.title || '')
                        ).trim().toLowerCase();

                        var skip = false;
                        for (var ig = 0; ig < ignoredButtonKeywords.length; ig++) {
                            if (rawText.indexOf(ignoredButtonKeywords[ig]) !== -1) {
                                skip = true;
                                break;
                            }
                        }
                        if (skip) continue;

                        var btnScore = 0;
                        var matched = false;
                        for (var bk = 0; bk < buttonKeywords.length; bk++) {
                            if (rawText.indexOf(buttonKeywords[bk]) !== -1) {
                                btnScore += 100 + Math.min(buttonKeywords[bk].length * 3, 40);
                                matched = true;
                                break;
                            }
                        }

                        var btnType = (btn.type || '').toLowerCase();
                        if (btnType === 'submit') {
                            btnScore += 50;
                            matched = true;
                        }
                        if (inputForm && btn.form === inputForm) {
                            btnScore += 45;
                            matched = true;
                        }
                        if (!matched) continue;

                        if (btn.tagName === 'BUTTON' || btn.tagName === 'INPUT') btnScore += 20;
                        if (btnScore > bestBtnScore) {
                            bestBtnScore = btnScore;
                            bestBtn = btn;
                        }
                    }

                    var submitted = false;
                    if (bestBtn) {
                        setTimeout(function() {
                            try { bestBtn.click(); } catch (e) {
                                if (inputForm) {
                                    if (typeof inputForm.requestSubmit === 'function') inputForm.requestSubmit();
                                    else inputForm.submit();
                                }
                            }
                        }, 160);
                        submitted = true;
                    } else if (inputForm) {
                        setTimeout(function() {
                            try {
                                if (typeof inputForm.requestSubmit === 'function') inputForm.requestSubmit();
                                else inputForm.submit();
                            } catch (e) {}
                        }, 160);
                        submitted = true;
                    }

                    return JSON.stringify({ filled: true, submitted: submitted, reason: submitted ? 'ok' : 'no_button' });
                } catch (err) {
                    return JSON.stringify({ filled: false, submitted: false, reason: String(err) });
                }
            })();
        """.trimIndent()
    }

    fun buildBalancePageCheckScript(): String {
        return """
            (function() {
                try {
                    var bodyText = (document.body && document.body.innerText ? document.body.innerText : '').toLowerCase();
                    var url = (window.location.href || '').toLowerCase();
                    var inputs = document.querySelectorAll('input');
                    var hasLoginInput = false;
                    for (var i = 0; i < inputs.length; i++) {
                        var el = inputs[i];
                        var t = (el.type || 'text').toLowerCase();
                        if (t === 'hidden' || t === 'submit' || t === 'button' || t === 'checkbox' || t === 'radio') continue;
                        var style = window.getComputedStyle(el);
                        var rect = el.getBoundingClientRect();
                        if (style.display !== 'none' && style.visibility !== 'hidden' && rect.width > 0 && rect.height > 0) {
                            hasLoginInput = true;
                            break;
                        }
                    }

                    var balanceWords = [
                        'الرصيد', 'الوقت المتبقي', 'المتبقي', 'الصلاحية', 'البيانات',
                        'التحميل', 'التنزيل', 'تسجيل الخروج', 'قطع الاتصال', 'تم تسجيل الدخول',
                        'status', 'uptime', 'time left', 'bytes', 'remaining', 'logout', 'welcome'
                    ];
                    var errorWords = [
                        'غير صحيح', 'خاطئ', 'خطأ', 'منتهي', 'انتهى', 'انتهت', 'نفاد', 'نفذ',
                        'لا يوجد رصيد', 'مستنفد', 'مستخدم', 'تم استخدام', 'محظور', 'موقوف', 'معطل',
                        'invalid', 'expired', 'wrong', 'failed', 'no more', 'limit', 'credit',
                        'already', 'disabled', 'not found', 'simultaneous'
                    ];
                    var hasBalanceKeywords = balanceWords.some(function(w) { return bodyText.indexOf(w) !== -1; });
                    var hasErrorKeywords = errorWords.some(function(w) { return bodyText.indexOf(w) !== -1; });
                    var errorMessage = '';
                    if (hasErrorKeywords) {
                        var errSelectors = [
                            '.error', '.alert-danger', '.alert-error', '.alert', '#error', '#err',
                            '[class*="error"]', '[class*="err"]', 'font[color="red"]', 'p', 'div', 'span'
                        ];
                        for (var s = 0; s < errSelectors.length && !errorMessage; s++) {
                            var nodes = document.querySelectorAll(errSelectors[s]);
                            for (var n = 0; n < nodes.length; n++) {
                                var txt = (nodes[n].innerText || '').replace(/\s+/g, ' ').trim();
                                if (txt.length >= 4 && txt.length <= 120) {
                                    var low = txt.toLowerCase();
                                    if (errorWords.some(function(w) { return low.indexOf(w) !== -1; })) {
                                        errorMessage = txt;
                                        break;
                                    }
                                }
                            }
                        }
                        if (!errorMessage && document.body && document.body.innerText) {
                            var lines = document.body.innerText.split(/\n+/);
                            for (var l = 0; l < lines.length; l++) {
                                var ln = lines[l].replace(/\s+/g, ' ').trim();
                                if (ln.length >= 4 && ln.length <= 120) {
                                    var lowLn = ln.toLowerCase();
                                    if (errorWords.some(function(w) { return lowLn.indexOf(w) !== -1; })) {
                                        errorMessage = ln;
                                        break;
                                    }
                                }
                            }
                        }
                    }

                    return JSON.stringify({
                        hasLoginInput: hasLoginInput,
                        hasBalanceKeywords: hasBalanceKeywords,
                        hasErrorKeywords: hasErrorKeywords,
                        errorMessage: errorMessage,
                        url: url
                    });
                } catch (e) {
                    return JSON.stringify({
                        hasLoginInput: true,
                        hasBalanceKeywords: false,
                        hasErrorKeywords: false,
                        errorMessage: '',
                        url: ''
                    });
                }
            })();
        """.trimIndent()
    }

    /**
     * Installs a non-blocking window.alert interceptor and snapshots visible page lines
     * prior to submitting the voucher code so post-submit DOM changes can be identified cleanly.
     */
    fun buildPrepareSilentSessionScript(): String {
        return """
            (function() {
                try {
                    if (!window.__kartiAlertHooked) {
                        window.__kartiAlertHooked = true;
                        window.__kartiLastAlert = '';
                        var originalAlert = window.alert;
                        window.alert = function(message) {
                            try {
                                window.__kartiLastAlert = String(message == null ? '' : message).replace(/\s+/g, ' ').trim();
                            } catch (e) {}
                            if (typeof originalAlert === 'function') {
                                try {
                                    return originalAlert.call(window, message);
                                } catch (e) {}
                            }
                        };
                    }
                    var snap = {};
                    var rawText = (document.body && document.body.innerText) ? document.body.innerText : '';
                    var lines = rawText.split(/\n+/);
                    for (var i = 0; i < lines.length; i++) {
                        var ln = lines[i].replace(/\s+/g, ' ').trim();
                        if (ln.length >= 3 && ln.length <= 220) {
                            snap[ln] = true;
                        }
                    }
                    window.__kartiPreSubmitLines = snap;
                    window.__kartiSessionPrepared = true;
                    return 'ok';
                } catch (e) {
                    return 'err';
                }
            })();
        """.trimIndent()
    }

    /**
     * Real DOM & Response Inspector used during silent portal login and after the 10-second reload check.
     * Detects window.alert captures, literal DOM error messages (error/alert/msg/notice classes,
     * red-styled text, form-adjacent errors), logout controls, balance/status tables, and extracted
     * remaining balance or time details.
     */
    fun buildSilentInspectorScript(): String {
        return """
            (function() {
                try {
                    var url = (window.location.href || '').toLowerCase();
                    var bodyText = (document.body && document.body.innerText ? document.body.innerText : '');
                    var bodyLower = bodyText.toLowerCase();
                    var preSnap = window.__kartiPreSubmitLines || null;
                    var alertMessage = (window.__kartiLastAlert || '').replace(/\s+/g, ' ').trim();

                    function isVisible(el) {
                        if (!el) return false;
                        try {
                            if (el.hasAttribute && el.hasAttribute('hidden')) return false;
                            if (el.closest && el.closest('marquee, [hidden]')) return false;
                            var style = window.getComputedStyle(el);
                            if (style.display === 'none' || style.visibility === 'hidden' || style.visibility === 'collapse' || style.opacity === '0') return false;
                            var rect = el.getBoundingClientRect();
                            return rect.width > 0 && rect.height > 0;
                        } catch (e) {
                            return false;
                        }
                    }

                    function isReddishColor(el) {
                        try {
                            var color = window.getComputedStyle(el).color || '';
                            var match = color.match(/rgba?\((\d+),\s*(\d+),\s*(\d+)/);
                            if (!match) return false;
                            var r = parseInt(match[1], 10);
                            var g = parseInt(match[2], 10);
                            var b = parseInt(match[3], 10);
                            return r >= 165 && g <= 105 && b <= 105;
                        } catch (e) {
                            return false;
                        }
                    }

                    var inputs = document.querySelectorAll('input');
                    var hasLoginInput = false;
                    var firstLoginInput = null;
                    for (var i = 0; i < inputs.length; i++) {
                        var el = inputs[i];
                        var t = (el.type || 'text').toLowerCase();
                        if (t === 'hidden' || t === 'submit' || t === 'button' || t === 'checkbox' || t === 'radio' || t === 'reset' || t === 'file') continue;
                        if (el.disabled || !isVisible(el)) continue;
                        var meta = ((el.placeholder || '') + ' ' + (el.name || '') + ' ' + (el.id || '')).toLowerCase();
                        if (meta.indexOf('search') !== -1 || meta.indexOf('بحث') !== -1) continue;
                        hasLoginInput = true;
                        if (!firstLoginInput) firstLoginInput = el;
                    }

                    var logoutWords = [
                        'تسجيل الخروج', 'تسجيل خروج', 'خروج', 'قطع الاتصال', 'إنهاء الجلسة', 'انهاء الجلسة',
                        'logout', 'log out', 'logoff', 'sign out', 'disconnect'
                    ];
                    var loginButtonKeywords = [
                        'تسجيل الدخول', 'دخول للإنترنت', 'دخول الإنترنت', 'دخول الانترنت',
                        'log in', 'login', 'sign in', 'connect', 'submit'
                    ];
                    var ignoredLoginBtnWords = [
                        'الأسعار', 'الاسعار', 'أماكن البيع', 'اماكن البيع', 'معلومات',
                        'whatsapp', 'واتساب', 'استفسار', 'إلغاء', 'الغاء', 'إغلاق', 'اغلاق'
                    ];
                    var hasLogoutButton = false;
                    var hasLoginButton = false;
                    var actionNodes = document.querySelectorAll('a, button, input[type="submit"], input[type="button"], [role="button"]');
                    for (var a = 0; a < actionNodes.length; a++) {
                        var act = actionNodes[a];
                        if (act.disabled || !isVisible(act)) continue;
                        var actText = ((act.innerText || '') + ' ' + (act.textContent || '') + ' ' + (act.value || '') + ' ' + (act.getAttribute('aria-label') || '')).trim().toLowerCase();
                        if (logoutWords.some(function(w) { return actText.indexOf(w) !== -1; })) {
                            hasLogoutButton = true;
                            continue;
                        }
                        if (ignoredLoginBtnWords.some(function(w) { return actText.indexOf(w) !== -1; })) {
                            continue;
                        }
                        var actType = (act.type || '').toLowerCase();
                        var matchesLoginWord = actText && loginButtonKeywords.some(function(w) { return actText.indexOf(w) !== -1; });
                        if (matchesLoginWord || (actType === 'submit' && (hasLoginInput || !hasLogoutButton))) {
                            hasLoginButton = true;
                        }
                    }

                    var loginPromptWords = [
                        'أدخل رقم الكرت', 'ادخل رقم الكرت', 'أدخل رمز الدخول', 'ادخل رمز الدخول',
                        'enter card number', 'enter voucher', 'voucher code'
                    ];
                    var hasLoginPrompt = false;
                    if (!hasLogoutButton) {
                        var promptNodes = document.querySelectorAll('p, span, label, div, td, th, h1, h2, h3, h4, b, strong');
                        for (var pn = 0; pn < promptNodes.length; pn++) {
                            var pNode = promptNodes[pn];
                            if (!isVisible(pNode)) continue;
                            var pTxt = (pNode.innerText || '').replace(/\s+/g, ' ').trim().toLowerCase();
                            if (!pTxt || pTxt.length > 140) continue;
                            if (loginPromptWords.some(function(w) { return pTxt.indexOf(w) !== -1; })) {
                                hasLoginPrompt = true;
                                break;
                            }
                        }
                    }

                    var hasVisibleFormTag = false;
                    var forms = document.querySelectorAll('form');
                    for (var fm = 0; fm < forms.length; fm++) {
                        var formEl = forms[fm];
                        if (!isVisible(formEl)) continue;
                        var formMeta = ((formEl.action || '') + ' ' + (formEl.name || '') + ' ' + (formEl.id || '')).toLowerCase();
                        if (formMeta.indexOf('logout') !== -1 || formMeta.indexOf('status') !== -1) continue;
                        var formText = (formEl.innerText || '').toLowerCase();
                        if (logoutWords.some(function(w) { return formText.indexOf(w) !== -1; })) continue;
                        if (hasLoginInput || formMeta.indexOf('login') !== -1 || hasLoginButton || hasLoginPrompt) {
                            hasVisibleFormTag = true;
                            break;
                        }
                    }
                    var hasVisibleLoginForm = hasLoginInput || hasLoginButton || hasLoginPrompt || hasVisibleFormTag;

                    var balanceWords = [
                        'الرصيد', 'الوقت المتبقي', 'المتبقي', 'الصلاحية', 'البيانات', 'الحجم المتبقي',
                        'التحميل', 'التنزيل', 'تسجيل الخروج', 'قطع الاتصال', 'تم تسجيل الدخول', 'مرحباً بك',
                        'status', 'uptime', 'time left', 'bytes', 'remaining', 'logout', 'welcome', 'logged in'
                    ];
                    var hasBalanceKeywords = balanceWords.some(function(w) { return bodyLower.indexOf(w) !== -1; });

                    var errorWords = [
                        'غير صحيح', 'خاطئ', 'خطأ', 'منتهي', 'منتهية', 'انتهى', 'انتهت', 'نفاد', 'نفذ', 'نفذت',
                        'لا يوجد رصيد', 'مستنفد', 'استنفذ', 'مستخدم في', 'مستخدم حاليا', 'مستخدم حالياً', 'تم استخدام',
                        'جهاز آخر', 'جهاز اخر', 'محظور', 'موقوف', 'معطل', 'غير صالح', 'غير موجود', 'فشل',
                        'مرفوض', 'تجاوزت', 'الحد الأقصى', 'الحد الاقصى', 'انتهت صلاحية',
                        'رصيدك نفذ', 'رصيدك غير كافي', 'رصيدك لا يكفي', 'رصيدك منتهي',
                        'عذرا', 'عذراً', 'لا يمكنك',
                        'invalid', 'expired', 'wrong', 'failed', 'error', 'no more', 'limit reached',
                        'uptime limit', 'traffic limit', 'session limit',
                        'no credit', 'out of credit', 'insufficient credit',
                        'already in use', 'already logged', 'already connected',
                        'another device', 'simultaneous', 'disabled', 'not found', 'denied', 'blocked',
                        'incorrect', 'cannot'
                    ];

                    var isConfirmedStatusDom = (hasLogoutButton && !hasLoginInput);
                    var errorMessage = '';
                    if (alertMessage) {
                        errorMessage = alertMessage;
                    }

                    function isCleanErrorCandidate(txt) {
                        if (!txt || txt.length < 3 || txt.length > 220) return false;
                        var low = txt.toLowerCase();
                        if (low === 'error' || low === 'خطأ' || low === 'تنبيه') return false;
                        if (low.indexOf('أدخل رقم الكرت') === 0 || low.indexOf('ادخل رقم الكرت') === 0) return false;
                        if (low.indexOf('الرصيد المتبقي') === 0 || low.indexOf('التحميل المتبقي') === 0) return false;
                        if (low.indexOf('الوقت المتبقي') === 0 || low.indexOf('الصلاحية المتبقية') === 0) return false;
                        return true;
                    }

                    var prioritySelectors = [
                        '.error', '.err', '.alert-danger', '.alert-error', '#error', '#err',
                        '[class*="error"]', '[class*="err"]', '[id*="error"]', '[id*="err"]',
                        '.alert', '.msg', '.message', '.notice', '.warning', '.fail', '.failed',
                        '#msg', '#message', '#notice', '#alert',
                        '[class*="alert"]', '[class*="msg"]', '[class*="notice"]', '[class*="warn"]', '[class*="fail"]',
                        '[id*="msg"]', '[id*="notice"]', '[id*="alert"]',
                        'font[color="red"]', 'font[color="#ff0000"]', '[style*="color:red"]', '[style*="color: red"]'
                    ];

                    if (!errorMessage && !isConfirmedStatusDom) {
                        for (var s = 0; s < prioritySelectors.length && !errorMessage; s++) {
                            var nodes = document.querySelectorAll(prioritySelectors[s]);
                            var bestCandidate = '';
                            for (var n = 0; n < nodes.length; n++) {
                                var node = nodes[n];
                                if (!isVisible(node)) continue;
                                var tag = (node.tagName || '').toUpperCase();
                                if (tag === 'INPUT' || tag === 'BUTTON' || tag === 'SCRIPT' || tag === 'STYLE') continue;
                                var txt = (node.innerText || '').replace(/\s+/g, ' ').trim();
                                if (!isCleanErrorCandidate(txt)) continue;
                                var low = txt.toLowerCase();
                                var matchesErrorWord = errorWords.some(function(w) { return low.indexOf(w) !== -1; });
                                var isNewSinceSubmit = preSnap ? !preSnap[txt] : false;
                                var isExplicitRedOrError = isReddishColor(node) || s <= 9;
                                if (matchesErrorWord || (isNewSinceSubmit && isExplicitRedOrError)) {
                                    if (!bestCandidate || txt.length < bestCandidate.length) {
                                        bestCandidate = txt;
                                    }
                                }
                            }
                            if (bestCandidate) {
                                errorMessage = bestCandidate;
                            }
                        }
                    }

                    // Check elements near the login input (above/below inside parent/form) or reddish DOM text
                    if (!errorMessage && !isConfirmedStatusDom) {
                        var extraContainers = [];
                        if (firstLoginInput) {
                            var scopeRoot = firstLoginInput.form || firstLoginInput.parentElement;
                            if (scopeRoot && scopeRoot.parentElement) {
                                scopeRoot = scopeRoot.parentElement;
                            }
                            if (scopeRoot) {
                                extraContainers = scopeRoot.querySelectorAll('p, div, span, font, b, strong, label, small, li');
                            }
                        }
                        var checkLists = [extraContainers, document.querySelectorAll('p, span, font, b, strong, h1, h2, h3, h4, div, td, li')];
                        for (var cl = 0; cl < checkLists.length && !errorMessage; cl++) {
                            var list = checkLists[cl];
                            for (var k = 0; k < list.length; k++) {
                                var elNode = list[k];
                                if (!isVisible(elNode)) continue;
                                var tName = (elNode.tagName || '').toUpperCase();
                                if (tName === 'INPUT' || tName === 'BUTTON' || tName === 'A') continue;
                                var txtVal = (elNode.innerText || '').replace(/\s+/g, ' ').trim();
                                if (!isCleanErrorCandidate(txtVal)) continue;
                                var lowVal = txtVal.toLowerCase();
                                var hasErrKw = errorWords.some(function(w) { return lowVal.indexOf(w) !== -1; });
                                var isRed = isReddishColor(elNode);
                                var isNewText = preSnap ? !preSnap[txtVal] : false;
                                if ((hasErrKw && (isNewText || !preSnap || isRed)) || (isRed && isNewText && txtVal.length >= 6)) {
                                    if (!errorMessage || txtVal.length < errorMessage.length) {
                                        errorMessage = txtVal;
                                    }
                                }
                            }
                        }
                    }

                    // Final line-by-line scan fallback
                    if (!errorMessage && !isConfirmedStatusDom && bodyText) {
                        var lines = bodyText.split(/\n+/);
                        for (var l = 0; l < lines.length; l++) {
                            var ln = lines[l].replace(/\s+/g, ' ').trim();
                            if (!isCleanErrorCandidate(ln)) continue;
                            if (preSnap && preSnap[ln]) continue;
                            var lowLn = ln.toLowerCase();
                            if (errorWords.some(function(w) { return lowLn.indexOf(w) !== -1; })) {
                                errorMessage = ln;
                                break;
                            }
                        }
                    }

                    var hasErrorKeywords = !isConfirmedStatusDom && (!!errorMessage || errorWords.some(function(w) { return bodyLower.indexOf(w) !== -1; }));

                    // Smart Balance & Remaining Time Extractor
                    var remainingBalanceRaw = '';
                    var remainingTimeRaw = '';
                    var unitPattern = /([\d\u0660-\u0669]+(?:[.,\u066B\u066C][\d\u0660-\u0669]+)*)\s*(جيجابايت|جيجا|غيغا|ج\.ب|ميجابايت|ميجا|م\.ب|كيلوبايت|ك\.ب|بايت|تيرابايت|تيرا|gib|mib|kib|tib|gb|mb|kb|tb|bytes?|b)(?![a-z\u0600-\u06FF])/i;
                    var timePattern = /(\d+\s*[wdhms](?:\s*\d+\s*[wdhms])*|\d+\s*(?:يوم|أيام|ايام|ساعة|ساعات|دقيقة|دقائق|أسبوع|اسبوع|اسابيع|شهر)(?:\s*(?:و)?\s*\d+\s*(?:ساعة|ساعات|دقيقة|دقائق|يوم|أيام))?|\d{1,3}:\d{2}(?::\d{2})?)/i;

                    var remainBalancePriorityLabels = [
                        'الرصيد المتبقي', 'التحميل المتبقي', 'الباقي من التحميل', 'البيانات المتبقية',
                        'الحجم المتبقي', 'تنزيل متبقي', 'المتبقي من الباقة', 'الرصيد الحالي',
                        'bytes left', 'bytes-in-left', 'bytes-out-left', 'remain-bytes',
                        'quota left', 'data left', 'traffic left', 'remaining data', 'remaining'
                    ];
                    var remainBalanceFallbackLabels = [
                        'الرصيد', 'المتبقي', 'remain', 'balance', 'credit'
                    ];
                    var usedOnlyLabels = [
                        'المستهلك', 'المستخدم', 'تم استهلاك', 'الرفع', 'التنزيل المستخدم',
                        'bytes-in', 'bytes-out', 'upload', 'downloaded', 'used'
                    ];
                    var timeLeftLabels = [
                        'الوقت المتبقي', 'الصلاحية المتبقية', 'المدة المتبقية', 'الوقت الباقي',
                        'صلاحية الكرت', 'مدة الصلاحية', 'الصلاحية', 'ينتهي بعد',
                        'session-time-left', 'time-left', 'time left', 'remaining time', 'uptime left', 'validity', 'expires'
                    ];

                    function hasAnyWord(text, words) {
                        var low = (text || '').toLowerCase();
                        return words.some(function(w) { return low.indexOf(w) !== -1; });
                    }

                    function isUsedLabel(text) {
                        var low = (text || '').toLowerCase();
                        if (hasAnyWord(low, remainBalancePriorityLabels) || low.indexOf('متبق') !== -1 || low.indexOf('left') !== -1 || low.indexOf('remain') !== -1) {
                            return false;
                        }
                        return hasAnyWord(low, usedOnlyLabels);
                    }

                    function extractUnitToken(text) {
                        if (!text) return '';
                        var m = text.match(unitPattern);
                        return m ? m[0].replace(/\s+/g, ' ').trim() : '';
                    }

                    function extractTimeToken(text) {
                        if (!text) return '';
                        var low = text.toLowerCase().trim();
                        if (!low || low === '-' || low === '--' || low === 'unlimited' || low.indexOf('غير محدود') !== -1) return '';
                        var m = text.match(timePattern);
                        return m ? m[0].replace(/\s+/g, ' ').trim() : '';
                    }

                    var candidatePriorityBalance = '';
                    var candidateFallbackBalance = '';

                    // Pass 1: Structured table rows <tr>
                    var rows = document.querySelectorAll('tr');
                    for (var rIdx = 0; rIdx < rows.length; rIdx++) {
                        if (!isVisible(rows[rIdx])) continue;
                        var cells = rows[rIdx].querySelectorAll('td, th');
                        if (cells.length >= 2) {
                            var c0 = (cells[0].innerText || '').replace(/\s+/g, ' ').trim();
                            var c1 = (cells[1].innerText || '').replace(/\s+/g, ' ').trim();
                            if (!c0 || !c1 || c0.length > 60 || c1.length > 60) continue;

                            // Try both directions (RTL/LTR)
                            var pairs = [[c0, c1], [c1, c0]];
                            for (var p = 0; p < pairs.length; p++) {
                                var lbl = pairs[p][0];
                                var val = pairs[p][1];
                                if (!isUsedLabel(lbl)) {
                                    var unitTok = extractUnitToken(val);
                                    if (unitTok) {
                                        if (!candidatePriorityBalance && hasAnyWord(lbl, remainBalancePriorityLabels)) {
                                            candidatePriorityBalance = unitTok;
                                        } else if (!candidateFallbackBalance && hasAnyWord(lbl, remainBalanceFallbackLabels)) {
                                            candidateFallbackBalance = unitTok;
                                        }
                                    }
                                }
                                if (!remainingTimeRaw && hasAnyWord(lbl, timeLeftLabels)) {
                                    var timeTok = extractTimeToken(val);
                                    if (timeTok) remainingTimeRaw = timeTok;
                                }
                            }
                        }
                    }

                    // Pass 2: Key:Value lines and adjacent card lines in document.body.innerText
                    if (bodyText) {
                        var bodyLines = bodyText.split(/\n+/);
                        for (var bl = 0; bl < bodyLines.length; bl++) {
                            var curLine = bodyLines[bl].replace(/\s+/g, ' ').trim();
                            if (!curLine || curLine.length > 140) continue;
                            var nextLine = (bl + 1 < bodyLines.length) ? bodyLines[bl + 1].replace(/\s+/g, ' ').trim() : '';

                            if (!isUsedLabel(curLine)) {
                                var inlineUnit = extractUnitToken(curLine);
                                var nextUnit = (!inlineUnit && nextLine && nextLine.length <= 45) ? extractUnitToken(nextLine) : '';
                                var chosenUnit = inlineUnit || nextUnit;
                                if (chosenUnit) {
                                    if (!candidatePriorityBalance && hasAnyWord(curLine, remainBalancePriorityLabels)) {
                                        candidatePriorityBalance = chosenUnit;
                                    } else if (!candidateFallbackBalance && hasAnyWord(curLine, remainBalanceFallbackLabels)) {
                                        candidateFallbackBalance = chosenUnit;
                                    }
                                }
                            }

                            if (!remainingTimeRaw && hasAnyWord(curLine, timeLeftLabels)) {
                                var inlineTime = extractTimeToken(curLine);
                                var nextTime = (!inlineTime && nextLine && nextLine.length <= 45) ? extractTimeToken(nextLine) : '';
                                var chosenTime = inlineTime || nextTime;
                                if (chosenTime) remainingTimeRaw = chosenTime;
                            }
                        }

                        // Pass 3: Auto-scan for unit-bearing values when portal lacks standard label phrasing
                        if (!candidatePriorityBalance && !candidateFallbackBalance) {
                            for (var ul = 0; ul < bodyLines.length; ul++) {
                                var uLine = bodyLines[ul].replace(/\s+/g, ' ').trim();
                                if (!uLine || uLine.length > 90 || isUsedLabel(uLine)) continue;
                                var autoTok = extractUnitToken(uLine);
                                if (autoTok) {
                                    candidateFallbackBalance = autoTok;
                                    break;
                                }
                            }
                        }
                    }

                    remainingBalanceRaw = candidatePriorityBalance || candidateFallbackBalance;

                    var statusParts = [];
                    if (remainingBalanceRaw) statusParts.push('الرصيد: ' + remainingBalanceRaw);
                    if (remainingTimeRaw) statusParts.push('الوقت المتبقي: ' + remainingTimeRaw);
                    var statusDetails = statusParts.join(' • ');

                    return JSON.stringify({
                        hasLoginInput: hasLoginInput,
                        hasLoginButton: hasLoginButton,
                        hasLoginPrompt: hasLoginPrompt,
                        hasVisibleLoginForm: hasVisibleLoginForm,
                        hasLogoutButton: hasLogoutButton,
                        hasBalanceKeywords: hasBalanceKeywords,
                        hasErrorKeywords: hasErrorKeywords,
                        errorMessage: errorMessage,
                        alertMessage: alertMessage,
                        remainingBalanceRaw: remainingBalanceRaw,
                        remainingTimeRaw: remainingTimeRaw,
                        statusDetails: statusDetails,
                        url: url,
                        jsError: false
                    });
                } catch (e) {
                    return JSON.stringify({
                        hasLoginInput: false,
                        hasLoginButton: false,
                        hasLoginPrompt: false,
                        hasVisibleLoginForm: false,
                        hasLogoutButton: false,
                        hasBalanceKeywords: false,
                        hasErrorKeywords: false,
                        errorMessage: '',
                        alertMessage: '',
                        remainingBalanceRaw: '',
                        remainingTimeRaw: '',
                        statusDetails: '',
                        url: '',
                        jsError: true
                    });
                }
            })();
        """.trimIndent()
    }

    /**
     * Converts Arabic-Indic / Eastern Arabic digits to ASCII digits and standardizes decimal punctuation.
     */
    fun normalizeDigits(input: String): String {
        val sb = StringBuilder(input.length)
        for (ch in input) {
            when (ch) {
                in '٠'..'٩' -> sb.append(('0'.code + (ch.code - '٠'.code)).toChar())
                in '۰'..'۹' -> sb.append(('0'.code + (ch.code - '۰'.code)).toChar())
                '٫' -> sb.append('.')
                '،' -> sb.append(',')
                else -> sb.append(ch)
            }
        }
        return sb.toString()
    }

    /**
     * Parses raw quota/balance strings (Bytes, KB, MB, GB, KiB, MiB, GiB, ميجا, جيجا...)
     * and formats them cleanly into user-friendly Arabic units such as "2040 ميجا" or "4.5 جيجا".
     */
    fun formatExtractedBalance(raw: String): String {
        val normalized = normalizeDigits(raw).trim()
        if (normalized.isBlank()) return ""

        val regex = Regex(
            """(\d[\d,.]*)\s*(تيرابايت|تيرا|tib|tb|جيجابايت|جيجا|غيغا|ج\.ب|gib|gb|ميجابايت|ميجا|م\.ب|mib|mb|كيلوبايت|ك\.ب|kib|kb|بايت|bytes?|b)(?![a-z\u0600-\u06FF])""",
            RegexOption.IGNORE_CASE
        )
        val match = regex.find(normalized) ?: return ""
        val numToken = match.groupValues[1].replace(",", "").trim()
        val unitToken = match.groupValues[2].lowercase(Locale.ROOT)
        val numericValue = numToken.toDoubleOrNull() ?: return ""
        if (numericValue < 0.0) return ""

        val (megabytes, originalTier) = when {
            unitToken in setOf("تيرابايت", "تيرا", "tib", "tb") -> (numericValue * 1024.0 * 1024.0) to "GB"
            unitToken in setOf("جيجابايت", "جيجا", "غيغا", "ج.ب", "gib", "gb") -> (numericValue * 1024.0) to "GB"
            unitToken in setOf("ميجابايت", "ميجا", "م.ب", "mib", "mb") -> numericValue to "MB"
            unitToken in setOf("كيلوبايت", "ك.ب", "kib", "kb") -> (numericValue / 1024.0) to "KB"
            else -> (numericValue / (1024.0 * 1024.0)) to "B"
        }

        val gb = megabytes / 1024.0
        val isCleanQuarterGb = abs(gb * 4.0 - (gb * 4.0).roundToLong()) < 0.02

        return when {
            originalTier == "GB" && megabytes >= 1024.0 -> {
                "${formatCleanNumber(gb, maxDecimals = 2)} جيجا"
            }
            originalTier == "GB" && megabytes >= 1.0 -> {
                "${formatCleanNumber(megabytes, maxDecimals = 1)} ميجا"
            }
            megabytes >= 3072.0 || (megabytes >= 1024.0 && isCleanQuarterGb) -> {
                "${formatCleanNumber(gb, maxDecimals = 2)} جيجا"
            }
            megabytes >= 1.0 -> {
                val decimals = if (megabytes >= 100.0) 0 else 1
                "${formatCleanNumber(megabytes, maxDecimals = decimals)} ميجا"
            }
            else -> {
                val kb = (megabytes * 1024.0).coerceAtLeast(1.0)
                "${formatCleanNumber(kb, maxDecimals = 0)} كيلوبايت"
            }
        }
    }

    /**
     * Normalizes extracted remaining validity/time strings (e.g., "10d 5h", "12 يوم", "40 ساعة", "05:30:00").
     */
    fun formatExtractedTimeLeft(raw: String): String {
        val normalized = normalizeDigits(raw).replace(Regex("\\s+"), " ").trim()
        if (normalized.isBlank()) return ""

        val compactMatcher = Regex("""^(\d+\s*[wdhms]\s*)+$""", RegexOption.IGNORE_CASE)
        if (compactMatcher.matches(normalized)) {
            val partRegex = Regex("""(\d+)\s*([wdhms])""", RegexOption.IGNORE_CASE)
            val parts = mutableListOf<String>()
            for (m in partRegex.findAll(normalized)) {
                val amount = m.groupValues[1]
                val unit = when (m.groupValues[2].lowercase(Locale.ROOT)) {
                    "w" -> "أسبوع"
                    "d" -> "يوم"
                    "h" -> "ساعة"
                    "m" -> "دقيقة"
                    "s" -> "ثانية"
                    else -> ""
                }
                if (unit.isNotEmpty() && parts.size < 2) {
                    parts.add("$amount $unit")
                }
            }
            if (parts.isNotEmpty()) {
                return parts.joinToString(" و ")
            }
        }
        return normalized
    }

    private fun formatCleanNumber(value: Double, maxDecimals: Int): String {
        if (maxDecimals <= 0) {
            return value.roundToLong().toString()
        }
        val formatted = String.format(Locale.US, "%.${maxDecimals}f", value)
        val trimmed = formatted.trimEnd('0').trimEnd('.')
        return if (abs(trimmed.toDoubleOrNull() ?: 0.0) == 0.0) "0" else trimmed
    }

    /**
     * Verifies actual end-to-end internet connectivity strictly over the active session's Wi-Fi
     * [Network] object (matching [expectedNetworkHandle] when provided) using OS NetworkCapabilities
     * (`VALIDATED && !CAPTIVE_PORTAL`) and `wifiNetwork.openConnection(probeUrl)`.
     * Never falls back to default routing (`probeUrl.openConnection()`), preventing false positives
     * over cellular mobile data. Never calls `bindProcessToNetwork`.
     */
    suspend fun inspectWifiInternetAccess(
        context: Context,
        expectedNetworkHandle: Long = -1L,
        probeExecutor: ((Network, URL) -> Boolean)? = null
    ): WifiInternetCheckResult = withContext(Dispatchers.IO) {
        val cm = context.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager
            ?: return@withContext WifiInternetCheckResult()
        val wifiNetwork = findWifiNetwork(context, expectedNetworkHandle = expectedNetworkHandle)
            ?: return@withContext WifiInternetCheckResult()

        val actualHandle = runCatching { wifiNetwork.networkHandle }.getOrDefault(-1L)
        if (expectedNetworkHandle >= 0L && actualHandle != expectedNetworkHandle) {
            return@withContext WifiInternetCheckResult()
        }

        val caps = cm.getNetworkCapabilities(wifiNetwork)
            ?: return@withContext WifiInternetCheckResult()
        if (!caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI)) {
            return@withContext WifiInternetCheckResult()
        }

        val isValidatedSameWifi = caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED) &&
            !caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_CAPTIVE_PORTAL)

        if (isValidatedSameWifi && probeExecutor == null) {
            return@withContext WifiInternetCheckResult(
                probePassed = true,
                isValidatedSameWifi = true,
                networkHandle = actualHandle,
                matchedExpectedHandle = true
            )
        }

        val probePassed = runCatching {
            val probeUrl = URL(CAPTIVE_PROBE_URL)
            if (probeExecutor != null) {
                probeExecutor(wifiNetwork, probeUrl)
            } else {
                val connection = wifiNetwork.openConnection(probeUrl) as HttpURLConnection
                connection.apply {
                    instanceFollowRedirects = false
                    useCaches = false
                    connectTimeout = 3000
                    readTimeout = 3000
                    requestMethod = "GET"
                }
                try {
                    connection.responseCode == HttpURLConnection.HTTP_NO_CONTENT
                } finally {
                    connection.disconnect()
                }
            }
        }.getOrDefault(false)

        return@withContext WifiInternetCheckResult(
            probePassed = probePassed,
            isValidatedSameWifi = isValidatedSameWifi,
            networkHandle = actualHandle,
            matchedExpectedHandle = true
        )
    }

    suspend fun checkRealInternetAccess(
        context: Context,
        expectedNetworkHandle: Long = -1L
    ): Boolean {
        val result = inspectWifiInternetAccess(
            context = context,
            expectedNetworkHandle = expectedNetworkHandle
        )
        return result.matchedExpectedHandle && (result.isValidatedSameWifi || result.probePassed)
    }
}
