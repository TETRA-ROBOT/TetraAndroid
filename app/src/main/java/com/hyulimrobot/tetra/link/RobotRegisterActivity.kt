package com.hyulimrobot.tetra.link

import android.Manifest
import android.annotation.SuppressLint
import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothDevice
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.content.res.Configuration
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import android.view.Gravity
import android.widget.LinearLayout
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import androidx.core.content.IntentCompat
import androidx.core.net.toUri
import androidx.core.view.ViewCompat
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.isVisible
import androidx.core.view.updatePadding
import androidx.lifecycle.lifecycleScope
import com.google.android.material.button.MaterialButton
import com.hyulimrobot.tetra.LogUtil
import com.hyulimrobot.tetra.R
import com.hyulimrobot.tetra.databinding.ActivityRobotRegisterBinding
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** 등록한 로봇 고르기와 블루투스로 새 로봇 등록하기 (검색 → 짝짓기 → 로봇인지 확인 → 저장) */
@SuppressLint("MissingPermission") // 검색·짝짓기 전에 ensureReady 로 확인한다
class RobotRegisterActivity : AppCompatActivity() {
    private lateinit var binding: ActivityRobotRegisterBinding
    private val found = LinkedHashMap<String, BluetoothDevice>()
    /** 짝짓는 중이거나 확인하는 중인 기기 */
    private var pending: BluetoothDevice? = null
    private var verifying = false

    private val permissions = registerForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) {
        if (hasPermissions()) search() else showPermissionDenied()
    }
    private val enableBluetooth = registerForActivityResult(ActivityResultContracts.StartActivityForResult()) {
        if (LinkController.adapter(this)?.isEnabled == true) search()
    }

    private val receiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            val device = IntentCompat.getParcelableExtra(intent, BluetoothDevice.EXTRA_DEVICE, BluetoothDevice::class.java)
            when (intent.action) {
                BluetoothDevice.ACTION_FOUND, BluetoothDevice.ACTION_NAME_CHANGED -> if (device != null) {
                    found[device.address] = device
                    renderFound()
                }
                BluetoothAdapter.ACTION_DISCOVERY_FINISHED -> if (pending == null) {
                    setBusy(false)
                    showStatus(getString(R.string.register_search_done))
                }
                BluetoothDevice.ACTION_BOND_STATE_CHANGED -> if (device != null && device.address == pending?.address) {
                    when (intent.getIntExtra(BluetoothDevice.EXTRA_BOND_STATE, BluetoothDevice.ERROR)) {
                        BluetoothDevice.BOND_BONDED -> verify(device)
                        BluetoothDevice.BOND_NONE -> if (!verifying) fail(getString(R.string.register_pair_failed))
                    }
                }
            }
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        LinkController.start(this)
        binding = ActivityRobotRegisterBinding.inflate(layoutInflater)
        setContentView(binding.root)
        applyInsets()
        binding.btnBack.setOnClickListener { finish() }
        binding.btnSearch.setOnClickListener { startSearch() }
        binding.btnSettings.setOnClickListener {
            startActivity(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, "package:$packageName".toUri()))
        }
        val filter = IntentFilter().apply {
            addAction(BluetoothDevice.ACTION_FOUND)
            addAction(BluetoothDevice.ACTION_NAME_CHANGED)
            addAction(BluetoothDevice.ACTION_BOND_STATE_CHANGED)
            addAction(BluetoothAdapter.ACTION_DISCOVERY_FINISHED)
        }
        // 시스템만 보낼 수 있는 방송이다. 블루투스는 시스템과 다른 UID 라 NOT_EXPORTED 로는 받지 못한다
        ContextCompat.registerReceiver(this, receiver, filter, ContextCompat.RECEIVER_EXPORTED)
        renderRegistered()
    }

    override fun onStart() {
        super.onStart()
        LinkController.setVisible(true)
    }

    override fun onStop() {
        if (pending == null) stopSearch()
        LinkController.setVisible(false)
        super.onStop()
    }

    override fun onDestroy() {
        unregisterReceiver(receiver)
        stopSearch()
        LinkController.pauseBluetooth(false)
        super.onDestroy()
    }

    private fun applyInsets() {
        ViewCompat.setOnApplyWindowInsetsListener(binding.root) { v, insets ->
            val bars = insets.getInsets(WindowInsetsCompat.Type.systemBars() or WindowInsetsCompat.Type.displayCutout())
            v.updatePadding(left = bars.left, top = bars.top, right = bars.right, bottom = bars.bottom)
            WindowInsetsCompat.CONSUMED
        }
        val isNight = (resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK) == Configuration.UI_MODE_NIGHT_YES
        WindowCompat.getInsetsController(window, binding.root).apply {
            isAppearanceLightStatusBars = !isNight
            isAppearanceLightNavigationBars = !isNight
        }
    }

    // ---------- 등록한 로봇 ----------

    private fun renderRegistered() {
        binding.listRegistered.removeAllViews()
        val robots = LinkController.robots.load()
        if (robots.isEmpty()) binding.listRegistered.addView(rowButton(getString(R.string.register_none)) {}.apply { isEnabled = false })
        for (robot in robots) {
            val row = LinearLayout(this).apply { gravity = Gravity.CENTER_VERTICAL }
            row.addView(
                rowButton("${robot.name}\n${robot.address}") {
                    LinkController.useRobot(robot)
                    finish()
                },
                LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f),
            )
            row.addView(rowButton(getString(R.string.register_delete)) { confirmDelete(robot) },
                LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT))
            binding.listRegistered.addView(row)
        }
    }

    private fun confirmDelete(robot: LinkRobot) {
        AlertDialog.Builder(this)
            .setMessage(getString(R.string.register_delete_message, robot.name))
            .setPositiveButton(R.string.register_delete) { _, _ ->
                LinkController.forgetRobot(robot.address)
                renderRegistered()
            }
            .setNegativeButton(R.string.cancel, null)
            .show()
    }

    private fun rowButton(label: String, onClick: () -> Unit) =
        MaterialButton(this, null, com.google.android.material.R.attr.materialButtonOutlinedStyle).apply {
            text = label
            isAllCaps = false
            gravity = Gravity.START or Gravity.CENTER_VERTICAL
            layoutParams = LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT)
            setOnClickListener { onClick() }
        }

    // ---------- 검색 ----------

    private fun requiredPermissions(): Array<String> =
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            arrayOf(Manifest.permission.BLUETOOTH_CONNECT, Manifest.permission.BLUETOOTH_SCAN)
        } else {
            arrayOf(Manifest.permission.ACCESS_FINE_LOCATION)
        }

    private fun hasPermissions() = requiredPermissions().all { checkSelfPermission(it) == PackageManager.PERMISSION_GRANTED }

    private fun showPermissionDenied() {
        showStatus(
            getString(
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) R.string.register_permission_denied
                else R.string.register_permission_denied_location
            )
        )
        binding.btnSettings.isVisible = true
    }

    private fun startSearch() {
        if (pending != null) return
        if (!hasPermissions()) permissions.launch(requiredPermissions()) else search()
    }

    private fun search() {
        binding.btnSettings.isVisible = false
        val adapter = LinkController.adapter(this) ?: return showStatus(getString(R.string.register_no_bluetooth))
        if (!adapter.isEnabled) {
            enableBluetooth.launch(Intent(BluetoothAdapter.ACTION_REQUEST_ENABLE))
            return
        }
        LinkController.pauseBluetooth(true)
        found.clear()
        // 이미 짝지었지만 앱에는 등록하지 않은 로봇도 고를 수 있게 한다
        val registered = LinkController.robots.load().map { it.address }
        adapter.bondedDevices.orEmpty().filter { it.address !in registered }.forEach { found[it.address] = it }
        renderFound()
        adapter.cancelDiscovery()
        if (adapter.startDiscovery()) {
            setBusy(true)
            showStatus(getString(R.string.register_searching))
        } else {
            showStatus(getString(R.string.register_search_failed))
        }
    }

    private fun stopSearch() {
        if (hasPermissions()) runCatching { LinkController.adapter(this)?.cancelDiscovery() }
    }

    private fun nameOf(device: BluetoothDevice) = device.name?.takeIf { it.isNotBlank() } ?: device.address

    private fun renderFound() {
        binding.listFound.removeAllViews()
        for (device in found.values) {
            val paired = if (device.bondState == BluetoothDevice.BOND_BONDED) " · ${getString(R.string.register_paired)}" else ""
            binding.listFound.addView(rowButton("${nameOf(device)}\n${device.address}$paired") { choose(device) })
        }
    }

    // ---------- 짝짓기와 확인 ----------

    private fun choose(device: BluetoothDevice) {
        if (pending != null) return
        pending = device
        stopSearch()
        LinkController.pauseBluetooth(true)
        setBusy(true)
        if (device.bondState == BluetoothDevice.BOND_BONDED) {
            verify(device)
            return
        }
        // 숫자 확인 창은 안드로이드가 띄우고 사람이 누른다
        showStatus(getString(R.string.register_pairing, nameOf(device)))
        if (!device.createBond()) fail(getString(R.string.register_pair_failed))
    }

    /** 실제로 서비스에 접속해 로봇인지 확인한다 (connect 가 SDP 로 서비스를 찾는다) */
    private fun verify(device: BluetoothDevice) {
        if (verifying) return
        verifying = true
        val name = nameOf(device)
        showStatus(getString(R.string.register_verifying, name))
        lifecycleScope.launch {
            var ok = false
            for (attempt in 0 until VERIFY_ATTEMPTS) {
                // 짝지은 직후에는 접속이 한두 번 실패하는 기기가 있다
                if (attempt > 0) delay(VERIFY_RETRY_MS)
                ok = withContext(Dispatchers.IO) { canConnect(device) }
                if (ok) break
            }
            verifying = false
            if (!ok) {
                fail(getString(R.string.register_not_robot, name))
                return@launch
            }
            pending = null
            Toast.makeText(this@RobotRegisterActivity, getString(R.string.register_done, name), Toast.LENGTH_LONG).show()
            LinkController.pauseBluetooth(false)
            LinkController.useRobot(LinkRobot(name, device.address))
            finish()
        }
    }

    private fun canConnect(device: BluetoothDevice): Boolean = try {
        device.createRfcommSocketToServiceRecord(LinkController.SERVICE_UUID).use { it.connect() }
        true
    } catch (e: Exception) {
        LogUtil.w("robot check failed: $e")
        false
    }

    private fun fail(message: String) {
        pending = null
        setBusy(false)
        showStatus(message)
        renderFound()
    }

    private fun setBusy(busy: Boolean) {
        binding.progress.isVisible = busy
        binding.btnSearch.isEnabled = !busy
    }

    private fun showStatus(text: String) {
        binding.tvStatus.isVisible = true
        binding.tvStatus.text = text
    }

    companion object {
        private const val VERIFY_ATTEMPTS = 3
        private const val VERIFY_RETRY_MS = 1_500L

        fun start(context: Context) = context.startActivity(Intent(context, RobotRegisterActivity::class.java))
    }
}
