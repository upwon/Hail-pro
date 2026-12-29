package com.aistra.hail.ui.apps

import android.text.Editable
import android.text.TextWatcher
import android.view.ViewGroup
import android.widget.ArrayAdapter
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ListView
import android.widget.TextView
import androidx.fragment.app.Fragment
import androidx.lifecycle.lifecycleScope
import com.aistra.hail.BuildConfig
import com.aistra.hail.R
import com.aistra.hail.utils.HLog
import com.aistra.hail.utils.HPackages
import com.aistra.hail.utils.MultiUserManager
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** A separate, explicitly user-scoped manager; it does not feed Hail's package-only automation. */
class MultiUserDialog(private val fragment: Fragment) {
    private data class Row(val packageName: String, val name: String, val disabled: Boolean)

    fun show() {
        val context = fragment.requireContext()
        if (!MultiUserManager.hasPermission()) {
            MaterialAlertDialogBuilder(context).setMessage(R.string.multiuser_permission)
                .setPositiveButton(android.R.string.ok, null).show()
            return
        }
        val loading = MaterialAlertDialogBuilder(context).setMessage(R.string.multiuser_loading)
            .setCancelable(false).show()
        fragment.lifecycleScope.launch {
            val result = withContext(Dispatchers.IO) { runCatching { MultiUserManager.listUsers() } }
            loading.dismiss()
            if (!fragment.isAdded) return@launch
            result.onFailure { error(it) }.onSuccess { users ->
                if (users.isEmpty()) {
                    MaterialAlertDialogBuilder(context).setMessage(R.string.multiuser_no_users)
                        .setPositiveButton(android.R.string.ok, null).show()
                } else {
                    val labels = users.map { "${it.name} (ID ${it.id})" }.toTypedArray()
                    MaterialAlertDialogBuilder(context).setTitle(R.string.multiuser_select_user)
                        .setItems(labels) { _, index -> showApps(users[index]) }
                        .setNegativeButton(android.R.string.cancel, null).show()
                }
            }
        }
    }

    private fun showApps(user: MultiUserManager.User) {
        val context = fragment.requireContext()
        val density = context.resources.displayMetrics.density
        val padding = (16 * density).toInt()
        val layout = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(padding, 0, padding, 0)
        }
        val search = EditText(context).apply { setSingleLine(); setHint(R.string.multiuser_search) }
        val status = TextView(context).apply { setText(R.string.multiuser_loading) }
        val list = ListView(context)
        layout.addView(search)
        layout.addView(status)
        layout.addView(list, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, (420 * density).toInt()))
        val adapter = ArrayAdapter<String>(context, android.R.layout.simple_list_item_1)
        list.adapter = adapter
        val dialog = MaterialAlertDialogBuilder(context)
            .setTitle(context.getString(R.string.multiuser_user_title, user.name, user.id))
            .setView(layout).setNegativeButton(android.R.string.cancel, null).create()
        var rows = emptyList<Row>()
        var visible = emptyList<Row>()
        fun filter() {
            val q = search.text.toString().trim()
            visible = rows.filter { it.name.contains(q, true) || it.packageName.contains(q, true) }
            adapter.clear()
            adapter.addAll(visible.map {
                "${it.name}  [${context.getString(if (it.disabled) R.string.multiuser_disabled else R.string.multiuser_enabled)}]\n${it.packageName} · user ${user.id}"
            })
            adapter.notifyDataSetChanged()
            if (status.tag != "loading") status.text = context.getString(R.string.multiuser_count, visible.size)
        }
        fun reload() {
            status.tag = "loading"
            status.setText(R.string.multiuser_loading)
            list.isEnabled = false
            fragment.lifecycleScope.launch {
                val result = withContext(Dispatchers.IO) {
                    runCatching {
                        MultiUserManager.listApps(user.id).map { entry ->
                            val label = runCatching {
                                val ai = HPackages.getApplicationInfoOrNull(entry.packageName)
                                    ?: error("Package label unavailable")
                                ai.loadLabel(context.packageManager).toString()
                            }.getOrDefault(entry.packageName)
                            Row(entry.packageName, label, entry.disabled)
                        }.sortedBy { it.name.lowercase() }
                    }
                }
                if (!dialog.isShowing || !fragment.isAdded) return@launch
                status.tag = null
                list.isEnabled = true
                result.onSuccess { rows = it; filter() }.onFailure {
                    status.text = context.getString(R.string.multiuser_error, describeFailure(it))
                }
            }
        }
        search.addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) = Unit
            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) = filter()
            override fun afterTextChanged(s: Editable?) = Unit
        })
        list.setOnItemClickListener { _, _, position, _ ->
            val row = visible.getOrNull(position) ?: return@setOnItemClickListener
            if (row.packageName == BuildConfig.APPLICATION_ID) return@setOnItemClickListener
            confirmChange(user.id, row.packageName, row.name, row.disabled) {
                if (dialog.isShowing) reload()
            }
        }
        dialog.show()
        reload()
    }

    fun confirmChange(
        userId: Int, packageName: String, name: String, disabled: Boolean,
        savedClone: Boolean = false, refresh: () -> Unit
    ) {
        val context = fragment.requireContext()
        val action = if (disabled) R.string.multiuser_enable else R.string.multiuser_disable
        MaterialAlertDialogBuilder(context).setTitle(action)
            .setMessage(context.getString(R.string.multiuser_confirm, name, packageName, userId))
            .setPositiveButton(android.R.string.ok) { _, _ ->
                val progress = MaterialAlertDialogBuilder(context)
                    .setMessage(R.string.multiuser_loading).setCancelable(false).show()
                fragment.viewLifecycleOwner.lifecycleScope.launch {
                    try {
                        val result = withContext(Dispatchers.IO) {
                            runCatching {
                                if (savedClone) MultiUserManager.setSavedCloneDisabled(userId, packageName, !disabled)
                                else MultiUserManager.setDisabled(userId, packageName, !disabled)
                            }
                        }
                        progress.dismiss()
                        result.onFailure { error(it) }
                        refresh()
                    } finally {
                        progress.dismiss()
                    }
                }
            }.setNegativeButton(android.R.string.cancel, null).show()
    }

    private fun describeFailure(failure: Throwable): String {
        HLog.e(failure)
        return generateSequence(failure) { it.cause }.take(5).joinToString("\n") { cause ->
            listOfNotNull(cause.javaClass.simpleName, cause.message?.take(300)).joinToString(": ")
        }
    }

    private fun error(exception: Throwable) {
        if (!fragment.isAdded) return
        MaterialAlertDialogBuilder(fragment.requireContext())
            .setMessage(fragment.getString(R.string.multiuser_error, describeFailure(exception)))
            .setPositiveButton(android.R.string.ok, null).show()
    }
}
