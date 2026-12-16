package com.example.gamebooster

import android.app.Activity
import android.app.ActivityManager
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.ServiceConnection
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import android.os.IBinder
import android.provider.Settings
import android.view.View
import android.widget.ArrayAdapter
import android.widget.Button
import android.widget.CheckBox
import android.widget.Spinner
import android.widget.TextView
import rikka.shizuku.Shizuku

class MainActivity : Activity() {

    data class GameApp(val pkg: String, val label: String) {
        override fun toString() = label
    }

    private var service: IUserService? = null
    private var binding = false
    private var busy = false

    private lateinit var tvStatus: TextView
    private lateinit var tvLog: TextView
    private lateinit var btnPerm: Button
    private lateinit var btnBoost: Button
    private lateinit var btnCompile: Button
    private lateinit var btnRestore: Button
    private lateinit var spGame: Spinner
    private lateinit var cbDnd: CheckBox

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
                Thread {
                    val (_, id) = sh("id")
                    log("Disambung. Dijalankan sebagai: $id")
                }.start()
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
        btnPerm = findViewById(R.id.btnPerm)
        btnBoost = findViewById(R.id.btnBoost)
        btnCompile = findViewById(R.id.btnCompile)
        btnRestore = findViewById(R.id.btnRestore)
        spGame = findViewById(R.id.spGame)
        cbDnd = findViewById(R.id.cbDnd)

        spGame.adapter = ArrayAdapter(this, android.R.layout.simple_spinner_dropdown_item, loadGames())

        btnPerm.setOnClickListener { Shizuku.requestPermission(1001) }
        btnBoost.setOnClickListener { boost() }
        btnCompile.setOnClickListener { compileGame() }
        btnRestore.setOnClickListener { restore() }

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

    private fun refresh() = runOnUiThread {
        val alive = try { Shizuku.pingBinder() } catch (_: Throwable) { false }
        var ready = false
        btnPerm.visibility = View.GONE

        if (!alive) {
            tvStatus.text = "❌ Shizuku tidak aktif.\nBuka app Shizuku dan tekan Start (Wireless debugging atau ADB)."
        } else if (Shizuku.checkSelfPermission() != PackageManager.PERMISSION_GRANTED) {
            if (Shizuku.shouldShowRequestPermissionRationale()) {
                tvStatus.text = "❌ Kebenaran ditolak.\nBuka app Shizuku > Authorized apps > benarkan Game Booster."
            } else {
                tvStatus.text = "⚠️ Belum diberi kebenaran Shizuku."
                btnPerm.visibility = View.VISIBLE
            }
        } else if (service == null) {
            tvStatus.text = "⏳ Menyambung ke Shizuku..."
            bindService()
        } else {
            tvStatus.text = "✅ Sedia. Arahan dijalankan dengan kuasa shell."
            ready = true
        }

        val enabled = ready && !busy && spGame.adapter.count > 0
        btnBoost.isEnabled = enabled
        btnCompile.isEnabled = enabled
        btnRestore.isEnabled = enabled
    }

    private fun bindService() {
        if (binding || service != null) return
        binding = true
        try {
            Shizuku.bindUserService(userServiceArgs, conn)
        } catch (e: Throwable) {
            binding = false
            log("Gagal bind service: ${e.message}")
        }
    }

    private fun loadGames(): List<GameApp> {
        val i = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER)
        @Suppress("DEPRECATION")
        return packageManager.queryIntentActivities(i, 0)
            .map { GameApp(it.activityInfo.packageName, it.loadLabel(packageManager).toString()) }
            .filter { it.pkg != packageName }
            .distinctBy { it.pkg }
            .sortedBy { it.label.lowercase() }
    }

    private fun selectedGame(): GameApp? = spGame.selectedItem as? GameApp

    private fun sh(cmd: String): Pair<Int, String> {
        val s = service ?: return -1 to "service belum bersambung"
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

    private fun boost() {
        val game = selectedGame() ?: return
        val dnd = cbDnd.isChecked
        tvLog.text = ""
        work {
            val before = availMemMb()
            log("RAM bebas sebelum: $before MB")

            val (_, listing) = sh("pm list packages -3")
            val keep = protectedPackages(game.pkg)
            val targets = listing.lines()
                .map { it.removePrefix("package:").trim() }
                .filter { it.isNotEmpty() && it !in keep }
            if (targets.isNotEmpty()) {
                val (code, out) = sh(targets.joinToString("; ") { "am force-stop $it" })
                log("Force-stop ${targets.size} app (exit=$code) ${if (out.isNotEmpty()) out else ""}")
            } else log("Tiada app untuk ditutup.")

            if (Build.VERSION.SDK_INT >= 31) {
                val (c, o) = sh("cmd game mode performance ${game.pkg} || cmd game set --mode 2 ${game.pkg}")
                log(if (c == 0) "Game Mode: Performance ✔" else "Game Mode gagal (exit=$c): $o")
            } else log("Game Mode dilangkau (perlu Android 12+).")

            val (ac, _) = sh(
                "settings put global window_animation_scale 0.5; " +
                "settings put global transition_animation_scale 0.5; " +
                "settings put global animator_duration_scale 0.5"
            )
            log(if (ac == 0) "Animasi 0.5x ✔" else "Animasi gagal (exit=$ac)")

            if (dnd) {
                val (dc, dout) = sh("cmd notification set_dnd priority")
                log(if (dc == 0) "DND hidup ✔" else "DND gagal (exit=$dc): $dout")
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

    private fun compileGame() {
        val game = selectedGame() ?: return
        tvLog.text = ""
        work {
            log("Compile ${game.label} (mode speed). Ini boleh ambil beberapa minit, jangan tutup app...")
            val (c, o) = sh("cmd package compile -m speed -f ${game.pkg}")
            log(if (c == 0) "Siap ✔ $o" else "Gagal (exit=$c): $o")
        }
    }

    private fun restore() {
        val game = selectedGame()
        tvLog.text = ""
        work {
            sh(
                "settings put global window_animation_scale 1.0; " +
                "settings put global transition_animation_scale 1.0; " +
                "settings put global animator_duration_scale 1.0"
            )
            log("Animasi 1.0x ✔")
            val (dc, _) = sh("cmd notification set_dnd off")
            log(if (dc == 0) "DND dimatikan ✔" else "DND gagal (exit=$dc)")
            if (game != null && Build.VERSION.SDK_INT >= 31) {
                sh("cmd game mode standard ${game.pkg} || cmd game set --mode 1 ${game.pkg}")
                log("Game Mode: Standard ✔")
            }
        }
    }
}
