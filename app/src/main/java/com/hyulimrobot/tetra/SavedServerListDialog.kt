package com.hyulimrobot.tetra

import android.view.View
import android.view.ViewGroup
import android.widget.ArrayAdapter
import android.widget.EditText
import android.widget.ImageButton
import android.widget.ListView
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.appcompat.widget.SwitchCompat

/**
 * 저장된 IP 목록 창 (이름 + 주소, 수정·삭제). 목록이 바뀌면 다시 그린다.
 * @param onSelect 줄을 누르면 그 주소를 입력란에 넣는다
 * @param onEmptied 마지막 항목을 지워 목록이 비었을 때 (목록 버튼 끄기)
 */
class SavedServerListDialog(
    private val activity: AppCompatActivity,
    private val store: SavedServerStore,
    private val backgroundColor: Int,
    private val onSelect: (String) -> Unit,
    private val onEmptied: () -> Unit,
) {
    private var dialog: AlertDialog? = null
    private val servers = ArrayList<SavedServer>()
    private lateinit var adapter: ArrayAdapter<SavedServer>

    fun show() {
        servers.clear()
        servers.addAll(store.load())
        adapter = object : ArrayAdapter<SavedServer>(activity, R.layout.list_item_saved_ip, servers) {
            override fun getView(position: Int, convertView: View?, parent: ViewGroup): View {
                val view = convertView ?: activity.layoutInflater.inflate(R.layout.list_item_saved_ip, parent, false)
                getItem(position)?.let { bindRow(view, it) }
                return view
            }
        }
        val listView = ListView(activity).apply {
            setBackgroundColor(backgroundColor)
            divider = null
            adapter = this@SavedServerListDialog.adapter
        }
        dialog = AlertDialog.Builder(activity)
            .setTitle(activity.getString(R.string.saved_ip_list_title))
            .setView(listView)
            .setNegativeButton(activity.getString(R.string.close)) { d, _ -> d.dismiss() }
            .create()
            .also { it.show() }
    }

    fun dismiss() {
        dialog?.dismiss()
    }

    private fun bindRow(view: View, server: SavedServer) {
        val tvName = view.findViewById<TextView>(R.id.tv_saved_name)
        val tvAddress = view.findViewById<TextView>(R.id.tv_saved_ip)
        val addressText = displayAddress(server.address)
        // 이름이 없는 예전 항목은 주소를 제목으로 보여 준다
        if (server.name.isBlank()) {
            tvName.text = addressText
            tvAddress.visibility = View.GONE
        } else {
            tvName.text = server.name
            tvAddress.text = addressText
            tvAddress.visibility = View.VISIBLE
        }
        view.setOnClickListener {
            onSelect(server.address)
            dismiss()
        }
        view.findViewById<ImageButton>(R.id.btn_edit_ip).setOnClickListener { showEditDialog(server) }
        view.findViewById<ImageButton>(R.id.btn_delete_ip).setOnClickListener { confirmDelete(server) }
    }

    private fun refresh() {
        servers.clear()
        servers.addAll(store.load())
        adapter.notifyDataSetChanged()
        if (servers.isEmpty()) {
            dismiss()
            onEmptied()
        }
    }

    private fun confirmDelete(server: SavedServer) {
        val label = server.name.ifBlank { displayAddress(server.address) }
        AlertDialog.Builder(activity)
            .setTitle(activity.getString(R.string.delete_ip_title))
            .setMessage(activity.getString(R.string.delete_ip_message, label))
            .setPositiveButton(activity.getString(R.string.delete)) { _, _ ->
                store.remove(server.address)
                refresh()
                Toast.makeText(activity, activity.getString(R.string.deleted_message), Toast.LENGTH_SHORT).show()
            }
            .setNegativeButton(activity.getString(R.string.cancel), null)
            .show()
    }

    private fun showEditDialog(server: SavedServer) {
        val content = activity.layoutInflater.inflate(R.layout.dialog_edit_saved_ip, null)
        val etName = content.findViewById<EditText>(R.id.et_saved_name)
        val etIp = content.findViewById<EditText>(R.id.et_saved_ip)
        val etPort = content.findViewById<EditText>(R.id.et_saved_port)
        val swHttps = content.findViewById<SwitchCompat>(R.id.switch_saved_https)

        val parsed = RecentIpList.parseAddress(server.address)
        etName.setText(server.name)
        etIp.setText(parsed?.host ?: server.address.substringAfter("://").substringBefore(':'))
        etPort.setText((parsed?.port ?: RecentIpList.defaultPort("http")).toString())
        swHttps.isChecked = parsed?.protocol == "https"

        val editDialog = AlertDialog.Builder(activity)
            .setTitle(activity.getString(R.string.edit_ip_title))
            .setView(content)
            .setPositiveButton(activity.getString(R.string.save), null)
            .setNegativeButton(activity.getString(R.string.cancel), null)
            .create()
        editDialog.show()
        // 입력이 틀리면 창을 닫지 않고 그 칸에 알린다
        editDialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener {
            val newAddress = readAddress(etIp, etPort, swHttps) ?: return@setOnClickListener
            if (!store.update(server.address, newAddress.toString(), etName.text.toString())) {
                etIp.error = activity.getString(R.string.error_duplicate_address)
                etIp.requestFocus()
                return@setOnClickListener
            }
            editDialog.dismiss()
            refresh()
            Toast.makeText(activity, activity.getString(R.string.saved_message), Toast.LENGTH_SHORT).show()
        }
    }

    private fun readAddress(etIp: EditText, etPort: EditText, swHttps: SwitchCompat): ServerAddress? {
        val host = etIp.text.toString().trim()
        if (!RecentIpList.isValidIpv4(host)) {
            etIp.error = activity.getString(R.string.error_invalid_ip)
            etIp.requestFocus()
            return null
        }
        val protocol = if (swHttps.isChecked) "https" else "http"
        val portText = etPort.text.toString().trim()
        val port = if (portText.isEmpty()) RecentIpList.defaultPort(protocol) else portText.toIntOrNull()
        if (port == null || port !in 1..65535) {
            etPort.error = activity.getString(R.string.error_invalid_port)
            etPort.requestFocus()
            return null
        }
        return ServerAddress(protocol, host, port)
    }

    companion object {
        /** 화면용 주소: http 는 "192.168.1.10 : 80", https 는 앞에 https:// 를 남긴다 */
        fun displayAddress(address: String): String {
            val parsed = RecentIpList.parseAddress(address) ?: return address
            val prefix = if (parsed.protocol == "https") "https://" else ""
            return "$prefix${parsed.host} : ${parsed.port}"
        }
    }
}
