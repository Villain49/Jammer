package com.wifimanager.app

import android.app.Activity
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.graphics.Color
import android.graphics.Typeface
import android.net.Uri
import android.net.wifi.WifiManager
import android.os.Bundle
import android.view.View
import android.view.ViewGroup
import android.widget.Button
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import java.io.File
import java.net.InetAddress
import java.net.NetworkInterface
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

/**
 * WiFi Device Manager (Android)
 * Simple UI: WiFi pe connected devices scan karke dikhata hai (IP, MAC, vendor).
 * Kisi device pe tap karke uska MAC copy karo, phir "Open Router" se router
 * ke panel mein jaake MAC Filtering se block/unblock karo.
 *
 * Note: Android 10+ pe bina root ke doosre devices ke MAC hidden ho sakte hain —
 * un cases mein router ke panel mein poori list milti hai.
 */
class MainActivity : Activity() {

    private lateinit var scanBtn: Button
    private lateinit var routerBtn: Button
    private lateinit var status: TextView
    private lateinit var listContainer: LinearLayout
    private lateinit var progress: ProgressBar
    private val ui = Executors.newSingleThreadExecutor()
    @Volatile private var scanning = false

    private val oui = mapOf(
        "a4:2b:b0" to "TP-Link", "b0:be:76" to "TP-Link", "50:c7:bf" to "TP-Link",
        "c4:e9:84" to "TP-Link", "e8:de:27" to "TP-Link",
        "b8:27:eb" to "Raspberry Pi", "dc:a6:32" to "Raspberry Pi", "e4:5f:01" to "Raspberry Pi",
        "00:09:5b" to "Netgear", "a0:63:91" to "Netgear", "c0:3f:0e" to "Netgear",
        "1c:bd:b9" to "D-Link", "c8:be:19" to "D-Link", "00:26:5a" to "D-Link",
        "34:d2:70" to "Xiaomi", "64:09:80" to "Xiaomi", "f8:a4:5f" to "Xiaomi",
        "50:8f:4c" to "Xiaomi", "28:6c:07" to "Xiaomi",
        "00:08:22" to "Huawei", "48:7b:6b" to "Huawei", "f4:8e:38" to "Huawei",
        "5c:cf:7f" to "IoT (Espressif)", "24:0a:c4" to "IoT (Espressif)", "a0:20:a6" to "IoT (Espressif)",
        "ac:63:be" to "Amazon", "fc:65:de" to "Amazon", "68:37:e9" to "Amazon",
        "a4:83:e7" to "Apple", "f0:18:98" to "Apple", "ac:bc:32" to "Apple", "d0:03:4b" to "Apple",
        "34:23:ba" to "Samsung", "5c:0a:5b" to "Samsung", "78:1f:db" to "Samsung", "8c:77:12" to "Samsung",
        "e4:46:da" to "Realme/Oppo", "b4:cd:27" to "Oppo",
        "00:15:5d" to "Microsoft/Hyper-V", "50:46:5d" to "Asus", "2c:56:dc" to "Asus"
    )

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        val scroll = ScrollView(this)
        val col = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(16), dp(16), dp(16), dp(24))
        }
        scroll.addView(col)

        col.addView(TextView(this).apply {
            text = "WiFi Device Manager"
            textSize = 21f
            setTypeface(typeface, Typeface.BOLD)
            setTextColor(Color.parseColor("#1E293B"))
        })
        col.addView(TextView(this).apply {
            text = "WiFi ke connected devices dekho. Block/unblock router ke panel se — 'Open Router' dabao."
            textSize = 13f
            setTextColor(Color.GRAY)
            setPadding(0, dp(4), 0, dp(14))
        })

        val btnRow = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        scanBtn = Button(this).apply { text = "Scan Network" }
        routerBtn = Button(this).apply { text = "Open Router" }
        btnRow.addView(scanBtn, weight())
        btnRow.addView(routerBtn, weight())
        col.addView(btnRow)

        progress = ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal).apply {
            visibility = View.GONE
            max = 254
        }
        col.addView(progress)

        status = TextView(this).apply {
            text = "Ready. 'Scan Network' dabao."
            setPadding(0, dp(10), 0, dp(10))
            setTextColor(Color.parseColor("#334155"))
        }
        col.addView(status)

        listContainer = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        col.addView(listContainer)

        setContentView(scroll)

        scanBtn.setOnClickListener { startScan() }
        routerBtn.setOnClickListener { openRouter() }
    }

    private fun dp(v: Int) = (v * resources.displayMetrics.density).toInt()
    private fun weight() = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
        .apply { marginEnd = dp(6) }

    private fun setStatus(s: String) = runOnUiThread { status.text = s }

    private fun startScan() {
        if (scanning) return
        scanning = true
        scanBtn.isEnabled = false
        listContainer.removeAllViews()
        progress.visibility = View.VISIBLE
        progress.progress = 0
        ui.execute {
            try {
                doScan()
            } catch (e: Exception) {
                setStatus("Error: ${e.message}")
            } finally {
                scanning = false
                runOnUiThread {
                    scanBtn.isEnabled = true
                    progress.visibility = View.GONE
                }
            }
        }
    }

    private fun wifi() = applicationContext.getSystemService(Context.WIFI_SERVICE) as WifiManager

    private fun localIp(): String {
        val ipInt = try { wifi().dhcpInfo?.ipAddress ?: 0 } catch (e: Exception) { 0 }
        val ip = intToIp(ipInt)
        if (ip != "0.0.0.0") return ip
        return try {
            NetworkInterface.getNetworkInterfaces().toList()
                .flatMap { it.inetAddresses.toList() }
                .firstOrNull { !it.isLoopbackAddress && it.address.size == 4 && it.isSiteLocalAddress }
                ?.hostAddress ?: "192.168.1.1"
        } catch (e: Exception) { "192.168.1.1" }
    }

    private fun gateway(): String {
        val g = try { wifi().dhcpInfo?.gateway ?: 0 } catch (e: Exception) { 0 }
        val ip = intToIp(g)
        return if (ip == "0.0.0.0") localIp().substringBeforeLast(".") + ".1" else ip
    }

    private fun doScan() {
        val local = localIp()
        val base = local.substringBeforeLast(".") + "."
        setStatus("Ping sweep chal raha hai (${base}x)...")

        val pool = Executors.newFixedThreadPool(50)
        val tasks = (1..254).map { i ->
            pool.submit {
                try { InetAddress.getByName(base + i).isReachable(350) } catch (e: Exception) {}
                runOnUiThread { progress.progress += 1 }
            }
        }
        tasks.forEach { try { it.get(4, TimeUnit.SECONDS) } catch (e: Exception) {} }
        pool.shutdownNow()

        setStatus("ARP table padh rahe hain...")
        val devices = readArp(base).toMutableMap()

        val gw = gateway()
        if (!devices.containsKey(gw)) devices[gw] = ""
        if (!devices.containsKey(local)) devices[local] = ""

        val sorted = devices.entries.sortedBy {
            it.key.substringAfterLast(".").toIntOrNull() ?: 0
        }

        for ((ip, mac) in sorted) {
            val vendor = if (mac.length >= 8) oui[mac.substring(0, 8)] ?: "" else ""
            val label = when (ip) {
                gw -> "· Router"
                local -> "· Yeh phone"
                else -> ""
            }
            runOnUiThread { addRow(ip, mac, vendor, label) }
        }

        val withMac = sorted.count { it.value.isNotEmpty() }
        val extra = if (withMac < sorted.size)
            " Baaki ke MAC Android ne chhupaye — 'Open Router' se poori list dekho."
        else ""
        setStatus("Done · ${sorted.size} devices mile, ${withMac} ke MAC visible.$extra")
    }

    private fun readArp(base: String): Map<String, String> {
        val map = LinkedHashMap<String, String>()
        try {
            File("/proc/net/arp").readLines().drop(1).forEach { line ->
                val p = line.trim().split(Regex("\\s+"))
                if (p.size >= 4) {
                    val ip = p[0]
                    val flags = p[2]
                    val mac = p[3].lowercase()
                    if (ip.startsWith(base) && flags != "0x0" &&
                        mac != "00:00:00:00:00:00"
                    ) {
                        map[ip] = mac
                    }
                }
            }
        } catch (e: Exception) {
            // Android 10+ is file ko restrict karta hai - tab MAC blank rahega
        }
        return map
    }

    private fun addRow(ip: String, mac: String, vendor: String, label: String) {
        val special = label.isNotEmpty()
        val card = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(12), dp(11), dp(12), dp(11))
            setBackgroundColor(Color.parseColor(if (special) "#EAF4FF" else "#F4F6F9"))
        }
        card.addView(TextView(this).apply {
            text = "$ip  $label".trim()
            textSize = 15f
            setTypeface(typeface, Typeface.BOLD)
            setTextColor(Color.parseColor("#0F172A"))
        })
        card.addView(TextView(this).apply {
            text = "MAC: " + (if (mac.isEmpty()) "— hidden" else mac) +
                (if (vendor.isNotEmpty()) "   •   $vendor" else "")
            textSize = 13f
            setTextColor(Color.parseColor("#475569"))
        })
        card.setOnClickListener {
            if (mac.isNotEmpty()) {
                val cb = getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                cb.setPrimaryClip(ClipData.newPlainText("mac", mac))
                Toast.makeText(this, "MAC copy hua: $mac", Toast.LENGTH_SHORT).show()
            } else {
                Toast.makeText(
                    this,
                    "Is device ka MAC Android ne chhupaya. Router panel se dekho.",
                    Toast.LENGTH_LONG
                ).show()
            }
        }
        listContainer.addView(card)
        listContainer.addView(View(this).apply {
            layoutParams =
                LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(8))
        })
    }

    private fun openRouter() {
        val target = gateway()
        try {
            startActivity(Intent(Intent.ACTION_VIEW, Uri.parse("http://$target/")))
        } catch (e: Exception) {
            Toast.makeText(this, "Browser mein kholo: http://$target", Toast.LENGTH_LONG).show()
        }
    }

    private fun intToIp(i: Int) =
        "${i and 0xff}.${i shr 8 and 0xff}.${i shr 16 and 0xff}.${i shr 24 and 0xff}"
}
