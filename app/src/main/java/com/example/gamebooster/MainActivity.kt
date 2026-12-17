package com.example.gamebooster

import android.app.Activity
import android.app.ActivityManager
import android.app.NotificationManager
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.ServiceConnection
import android.content.pm.ApplicationInfo
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import android.os.IBinder
import android.provider.Settings
import android.view.View
import android.widget.ArrayAdapter
import android.widget.AutoCompleteTextView
import android.widget.Button
import android.widget.CheckBox
import android.widget.TextView
import rikka.shizuku.Shizuku

class MainActivity : Activity() {

    data class GameApp(val pkg: String, val label: String, val system: Boolean)

    private var service: IUserService? = null
    private var binding = false
    private var busy = false
    private var apps = listOf<GameApp>()

    private lateinit var tvStatus: TextView
    private lateinit var tvLog: TextView
    private lateinit var etGame: AutoCompleteTextView
    private lateinit var cbDnd: CheckBox
    private lateinit var btnPlay: Button
    private lateinit var btnRestore: Button
    private lateinit var btnPower: Button
    private lateinit var btnDndAccess: Button
    private lateinit var btnShizuku: Button

    private val userServiceArgs by lazy {
        Shizuku.UserServiceArgs(ComponentName(packageName, UserService::class.java.name))
            .daemon(false)
            .processNameSuffix("service")
            .debuggable(BuildConfig.DEBUG)
            .version(BuildConfig.VERSION_CODE)
    }

    private val conn = object : ServiceConnection {
        override fun onServiceConnected(name: ComponentName, binder: IBinder?) {
            binding = false
            if (binder != null && binder.pingBinder()) {
                service = IUserService.Stub.asInterface(binder)
            }
            refresh()
        }

        override fun onServiceDisconnected(name: ComponentName) {
            binding = false
            service = null
            refresh()
        }
    }

    private val binderReceived = Shizuku.OnBinderReceivedListener { refresh() }
    private val binderDead = Shizuku.OnBinderDeadListener { service = null; binding = false; refresh() }
    private val permResult = Shizuku.OnRequestPermissionResultListener { _, _ -> refresh() }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_main)

        tvStatus = findViewById(R.id.tvStatus)
        tvLog = findViewById(R.id.tvLog)
        etGame = findViewById(R.id.etGame)
        cbDnd = findViewById(R.id.cbDnd)
        btnPlay = findViewById(R.id.btnPlay)
        btnRestore = findViewById(R.id.btnRestore)
        btnPower = findViewById(R.id.btnPower)
        btnDndAccess = findViewById(R.id.btnDndAccess)
        btnShizuku = findViewById(R.id.btnShizuku)

        apps = loadApps()
        etGame.setAdapter(
            ArrayAdapter(this, android.R.layout.simple_dropdown_item_1line, apps.map { it.label })
        )
        etGame.threshold = 1
        etGame.setText(getSharedPreferences("gb", MODE_PRIVATE).getString("last", "") ?: "")

        btnPlay.setOnClickListener { play() }
        btnRestore.setOnClickListener { restore() }
        btnPower.setOnClickListener { grantPower() }
        btnDndAccess.setOnClickListener {
            startActivity(Intent(Settings.ACTION_NOTIFICATION_POLICY_ACCESS_SETTINGS))
        }
        btnShizuku.setOnClickListener { Shizuku.requestPermission(1001) }

        Shizuku.addBinderReceivedListenerSticky(binderReceived)
        Shizuku.addBinderDeadListener(binderDead)
        Shizuku.addRequestPermissionResultListener(permResult)
        refresh()
    }

    override fun onResume() {
        super.onResume()
        refresh()
    }

    override fun onDestroy() {
        Shizuku.removeBinderReceivedListener(binderReceived)
        Shizuku.removeBinderDeadListener(binderDead)
        Shizuku.removeRequestPermissionResultListener(permResult)
        try { Shizuku.unbindUserService(userServiceArgs, conn, true) } catch (_: Throwable) {}
        super.onDestroy()
    }

    // ------------------------------------------------------------ status

    private fun hasSecure(): Boolean =
        checkSelfPermission("android.permission.WRITE_SECURE_SETTINGS") == PackageManager.PERMISSION_GRANTED

    private fun dndGranted(): Boolean =
        getSystemService(NotificationManager::class.java).isNotificationPolicyAccessGranted

    private fun refresh() = runOnUiThread {
        val alive = try { Shizuku.pingBinder() } catch (_: Throwable) { false }
        var perm = false
        if (alive) {
            perm = try {
                Shizuku.checkSelfPermission() == PackageManager.PERMISSION_GRANTED
            } catch (_: Throwable) { false }
            if (perm && service == null) bindService()
        }
        val full = service != null
        val secure = hasSecure()
        val dnd = dndGranted()

        tvStatus.text = buildString {
            append(if (full) "Mod: PENUH (Shizuku aktif)\n" else "Mod: RINGAN (tanpa Shizuku)\n")
            append("Ubah animasi: ").append(if (secure || full) "✅\n" else "❌ (perlu kuasa kekal)\n")
            append("DND: ").append(if (dnd || full) "✅" else "❌ (perlu akses DND)")
        }

        val rationale = try { Shizuku.shouldShowRequestPermissionRationale() } catch (_: Throwable) { true }
        btnShizuku.visibility = if (alive && !perm && !rationale) View.VISIBLE else View.GONE
        btnPower.visibility = if (full && (!secure || !dnd)) View.VISIBLE else View.GONE
        btnDndAccess.visibility = if (!dnd && !full) View.VISIBLE else View.GONE
        btnPlay.isEnabled = !busy
        btnRestore.isEnabled = !busy
        btnPower.isEnabled = !busy
    }

    private fun bindService() {
        if (binding || service != null) return
        binding = true
        try {
            Shizuku.bindUserService(userServiceArgs, conn)
        } catch (e: Throwable) {
            binding = false
        }
    }

    // ------------------------------------------------------------ helpers

    private fun loadApps(): List<GameApp> {
        val i = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER)
        @Suppress("DEPRECATION")
        return packageManager.queryIntentActivities(i, 0)
            .map {
                GameApp(
                    it.activityInfo.packageName,
                    it.loadLabel(packageManager).toString(),
                    (it.activityInfo.applicationInfo.flags and ApplicationInfo.FLAG_SYSTEM) != 0
                )
            }
            .filter { it.pkg != packageName }
            .distinctBy { it.pkg }
            .sortedBy { it.label.lowercase() }
    }

    private fun norm(s: String) = s.lowercase().replace(" ", "")

    private fun findGame(query: String): GameApp? {
        val q = norm(query)
        if (q.isEmpty()) return null
        return apps.firstOrNull { norm(it.label) == q }
            ?: apps.firstOrNull { norm(it.label).startsWith(q) }
            ?: apps.firstOrNull { norm(it.label).contains(q) }
    }

    private fun sh(cmd: String): Pair<Int, String> {
        val s = service ?: return -1 to "Shizuku tidak aktif"
        return try {
            val r = s.exec(cmd)
            val nl = r.indexOf('\n')
            val code = r.substring(0, nl).toIntOrNull() ?: -1
            code to r.substring(nl + 1).trim()
        } catch (e: Exception) {
            -1 to (e.message ?: "ralat")
        }
    }

    private fun availMemMb(): Long {
        val am = getSystemService(Context.ACTIVITY_SERVICE) as ActivityManager
        val mi = ActivityManager.MemoryInfo()
        am.getMemoryInfo(mi)
        return mi.availMem / (1024 * 1024)
    }

    private fun log(msg: String) = runOnUiThread { tvLog.append(msg + "\n") }

    private fun work(block: () -> Unit) {
        if (busy) return
        busy = true
        refresh()
        Thread {
            try { block() } catch (e: Exception) { log("Ralat: ${e.message}") }
            busy = false
            refresh()
        }.start()
    }

    private fun protectedPackages(game: String): Set<String> {
        val set = mutableSetOf(game, packageName, "moe.shizuku.privileged.api")
        val home = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_HOME)
        packageManager.resolveActivity(home, PackageManager.MATCH_DEFAULT_ONLY)
            ?.activityInfo?.packageName?.let { set.add(it) }
        Settings.Secure.getString(contentResolver, Settings.Secure.DEFAULT_INPUT_METHOD)
            ?.substringBefore('/')?.let { set.add(it) }
        return set
    }

    // ------------------------------------------------------------ enjin

    private fun killOthers(game: String): Int {
        val keep = protectedPackages(game)
        if (service != null) {
            val (_, listing) = sh("pm list packages -3")
            val targets = listing.lines()
                .map { it.removePrefix("package:").trim() }
                .filter { it.isNotEmpty() && it !in keep }
            if (targets.isNotEmpty()) sh(targets.joinToString("; ") { "am force-stop $it" })
            return targets.size
        }
        val am = getSystemService(Context.ACTIVITY_SERVICE) as ActivityManager
        var n = 0
        for (a in apps) {
            if (!a.system && a.pkg !in keep) {
                am.killBackgroundProcesses(a.pkg)
                n++
            }
        }
        return n
    }

    private fun setAnimations(scale: Float): Boolean {
        if (hasSecure()) {
            return try {
                Settings.Global.putFloat(contentResolver, Settings.Global.WINDOW_ANIMATION_SCALE, scale)
                Settings.Global.putFloat(contentResolver, Settings.Global.TRANSITION_ANIMATION_SCALE, scale)
                Settings.Global.putFloat(contentResolver, Settings.Global.ANIMATOR_DURATION_SCALE, scale)
                true
            } catch (e: SecurityException) { false }
        }
        if (service != null) {
            val (c, _) = sh(
                "settings put global window_animation_scale $scale; " +
                "settings put global transition_animation_scale $scale; " +
                "settings put global animator_duration_scale $scale"
            )
            return c == 0
        }
        return false
    }

    /** Pulang: "ok", "perlu" (tiada kebenaran) atau "gagal". */
    private fun setDnd(on: Boolean): String {
        if (dndGranted()) {
            getSystemService(NotificationManager::class.java).setInterruptionFilter(
                if (on) NotificationManager.INTERRUPTION_FILTER_PRIORITY
                else NotificationManager.INTERRUPTION_FILTER_ALL
            )
            return "ok"
        }
        if (service != null) {
            val (c, _) = sh("cmd notification set_dnd ${if (on) "priority" else "off"}")
            return if (c == 0) "ok" else "gagal"
        }
        return "perlu"
    }

    // ------------------------------------------------------------ tindakan

    private fun play() {
        val query = etGame.text.toString().trim()
        tvLog.text = ""
        if (query.isEmpty()) { log("Taip nama game dulu."); return }
        val game = findGame(query)
        if (game == null) { log("Tiada app bernama \"$query\" dalam telefon."); return }
        getSharedPreferences("gb", MODE_PRIVATE).edit().putString("last", game.label).apply()
        val dnd = cbDnd.isChecked

        work {
            log("Game: ${game.label}")
            val before = availMemMb()
            log("RAM bebas sebelum: $before MB")

            val n = killOthers(game.pkg)
            log(if (service != null) "Force-stop $n app ✔" else "Tutup proses latar $n app (mod ringan, terhad)")

            if (service != null && Build.VERSION.SDK_INT >= 31) {
                val (c, o) = sh("cmd game mode performance ${game.pkg} || cmd game set --mode 2 ${game.pkg}")
                log(if (c == 0) "Game Mode: Performance ✔" else "Game Mode gagal: $o")
            }

            log(if (setAnimations(0.5f)) "Animasi 0.5x ✔" else "Animasi: tiada kebenaran (tekan 'kuasa kekal')")

            if (dnd) {
                when (setDnd(true)) {
                    "ok" -> log("DND hidup ✔")
                    "perlu" -> log("DND: belum dibenarkan (tekan 'Benarkan akses DND')")
                    else -> log("DND gagal")
                }
            }

            Thread.sleep(1500)
            val after = availMemMb()
            log("RAM bebas selepas: $after MB (${if (after >= before) "+" else ""}${after - before} MB)")

            val launch = packageManager.getLaunchIntentForPackage(game.pkg)
            if (launch != null) {
                runOnUiThread { startActivity(launch) }
                log("Melancarkan ${game.label}...")
            }
        }
    }

    private fun grantPower() {
        tvLog.text = ""
        work {
            val (c1, o1) = sh("pm grant $packageName android.permission.WRITE_SECURE_SETTINGS")
            log(if (c1 == 0) "Kuasa ubah animasi ✔" else "Gagal (exit=$c1): $o1")
            val (c2, o2) = sh("cmd notification allow_dnd $packageName")
            log(if (c2 == 0) "Kebenaran DND ✔" else "DND gagal (exit=$c2): $o2")
            log("Selesai. Kuasa ini kekal walaupun Shizuku dibuang, selagi app tidak dinyahpasang.")
        }
    }

    private fun restore() {
        tvLog.text = ""
        val game = findGame(etGame.text.toString())
        work {
            log(if (setAnimations(1.0f)) "Animasi 1.0x ✔" else "Animasi: tiada kebenaran")
            when (setDnd(false)) {
                "ok" -> log("DND dimatikan ✔")
                "perlu" -> log("DND: tiada kebenaran")
                else -> log("DND gagal")
            }
            if (service != null && game != null && Build.VERSION.SDK_INT >= 31) {
                sh("cmd game mode standard ${game.pkg} || cmd game set --mode 1 ${game.pkg}")
                log("Game Mode: Standard ✔")
            }
        }
    }
}
