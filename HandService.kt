package com.example.sakibul

import android.accessibilityservice.AccessibilityService
import android.content.Intent
import android.os.Bundle
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo
import org.json.JSONObject
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import kotlin.concurrent.thread

/** ফোনের "হাত": ওয়েবসাইট থেকে আসা কমান্ড (শুধু 127.0.0.1 এ) স্ক্রিনে চালায়। */
class HandService : AccessibilityService() {

    companion object {
        const val TOKEN = "CHANGE_ME_123"   // ⚠️ নিজের গোপন টোকেন দিন, ওয়েবসাইটের সেটিংসেও একই দিন
        const val PORT = 8765
    }

    private var server: ServerSocket? = null

    override fun onServiceConnected() {
        thread {
            try {
                server = ServerSocket(PORT, 8, InetAddress.getByName("127.0.0.1"))
                while (true) { val s = server!!.accept(); thread { handle(s) } }
            } catch (_: Exception) {}
        }
    }

    override fun onAccessibilityEvent(e: AccessibilityEvent?) {}
    override fun onInterrupt() {}
    override fun onDestroy() { server?.close(); super.onDestroy() }

    private fun handle(s: Socket) {
        s.use {
            val inp = s.getInputStream().bufferedReader()
            val first = inp.readLine() ?: return@use
            var len = 0; var token = ""
            while (true) {
                val l = inp.readLine() ?: break
                if (l.isEmpty()) break
                val low = l.lowercase()
                if (low.startsWith("content-length:")) len = l.substringAfter(":").trim().toInt()
                if (low.startsWith("x-token:")) token = l.substringAfter(":").trim()
            }
            val out = s.getOutputStream()
            fun send(code: String, body: String) {
                val b = body.toByteArray()
                out.write(("HTTP/1.1 $code\r\nAccess-Control-Allow-Origin: *\r\n" +
                    "Access-Control-Allow-Headers: content-type, x-token\r\n" +
                    "Access-Control-Allow-Private-Network: true\r\n" +
                    "Content-Type: application/json; charset=utf-8\r\nContent-Length: ${b.size}\r\nConnection: close\r\n\r\n").toByteArray())
                out.write(b); out.flush()
            }
            if (first.startsWith("OPTIONS")) return@use send("204 No Content", "")
            if (token != TOKEN) return@use send("401 Unauthorized", "{\"result\":\"টোকেন ভুল\"}")
            // ওয়েবসাইট JSON-এ সব অ-ASCII অক্ষর \u দিয়ে পাঠায়, তাই বাইট ও অক্ষর সমান
            val buf = CharArray(len); var r = 0
            while (r < len) { val n = inp.read(buf, r, len - r); if (n < 0) break; r += n }
            val res = try { run(JSONObject(String(buf, 0, r))) } catch (e: Exception) { "ত্রুটি: ${e.message}" }
            send("200 OK", JSONObject().put("result", res).toString())
        }
    }

    private fun run(j: JSONObject): String = when (j.getString("cmd")) {
        "screen" -> dump()
        "tap" -> j.getString("text").let { if (tap(it)) "ট্যাপ হয়েছে" else "'$it' পাওয়া যায়নি" }
        "type" -> typeText(j.getString("text"))
        "scroll" -> scroll(j.optString("dir", "down"))
        "back" -> { performGlobalAction(GLOBAL_ACTION_BACK); "পেছনে গেছি" }
        "home" -> { performGlobalAction(GLOBAL_ACTION_HOME); "হোমে গেছি" }
        "open_app" -> openApp(j.getString("name"))
        else -> "অজানা কমান্ড"
    }

    private fun dump(): String {
        val root = rootInActiveWindow ?: return "স্ক্রিন পড়া যাচ্ছে না"
        val sb = StringBuilder("অ্যাপ: ${root.packageName}\n")
        var count = 0
        fun walk(n: AccessibilityNodeInfo?) {
            if (n == null || count > 120) return
            val t = (n.text ?: n.contentDescription)?.toString()
            if (!t.isNullOrBlank() || n.isEditable) {
                val tag = (if (n.isEditable) "[ঘর]" else "") + (if (n.isClickable) "[বোতাম]" else "")
                sb.append("- $tag ${t ?: ""}\n"); count++
            }
            for (i in 0 until n.childCount) walk(n.getChild(i))
        }
        walk(root)
        return sb.toString()
    }

    private fun tap(text: String): Boolean {
        val root = rootInActiveWindow ?: return false
        var n: AccessibilityNodeInfo? = root.findAccessibilityNodeInfosByText(text).firstOrNull() ?: return false
        while (n != null && !n.isClickable) n = n.parent
        return n?.performAction(AccessibilityNodeInfo.ACTION_CLICK) ?: false
    }

    private fun typeText(text: String): String {
        val root = rootInActiveWindow ?: return "স্ক্রিন পড়া যাচ্ছে না"
        var target = root.findFocus(AccessibilityNodeInfo.FOCUS_INPUT)
        if (target == null) {
            fun find(n: AccessibilityNodeInfo?): AccessibilityNodeInfo? {
                if (n == null) return null
                if (n.isEditable) return n
                for (i in 0 until n.childCount) find(n.getChild(i))?.let { return it }
                return null
            }
            target = find(root)
        }
        val args = Bundle().apply { putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, text) }
        return if (target?.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, args) == true) "লেখা হয়েছে" else "লেখার ঘর পাওয়া যায়নি"
    }

    private fun scroll(dir: String): String {
        val root = rootInActiveWindow ?: return "স্ক্রিন পড়া যাচ্ছে না"
        fun find(n: AccessibilityNodeInfo?): AccessibilityNodeInfo? {
            if (n == null) return null
            if (n.isScrollable) return n
            for (i in 0 until n.childCount) find(n.getChild(i))?.let { return it }
            return null
        }
        val a = if (dir == "up") AccessibilityNodeInfo.ACTION_SCROLL_BACKWARD else AccessibilityNodeInfo.ACTION_SCROLL_FORWARD
        return if (find(root)?.performAction(a) == true) "স্ক্রল হয়েছে" else "স্ক্রল করার জায়গা নেই"
    }

    private fun openApp(name: String): String {
        val pm = packageManager
        val m = pm.queryIntentActivities(Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER), 0)
            .firstOrNull { it.loadLabel(pm).toString().contains(name, true) } ?: return "$name অ্যাপ পাওয়া যায়নি"
        startActivity(pm.getLaunchIntentForPackage(m.activityInfo.packageName)!!.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        return "$name খোলা হয়েছে"
    }
}
