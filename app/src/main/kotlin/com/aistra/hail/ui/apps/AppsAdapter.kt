package com.aistra.hail.ui.apps

import android.content.pm.ApplicationInfo
import android.view.LayoutInflater
import android.view.ViewGroup
import android.widget.CompoundButton
import androidx.core.view.isVisible
import androidx.recyclerview.widget.DiffUtil
import androidx.recyclerview.widget.ListAdapter
import androidx.recyclerview.widget.RecyclerView
import com.aistra.hail.R
import com.aistra.hail.app.HailData
import com.aistra.hail.databinding.ItemAppsBinding
import com.aistra.hail.utils.AppIconCache
import com.aistra.hail.utils.HPackages
import com.google.android.material.color.MaterialColors
import kotlinx.coroutines.Job

class AppsAdapter : ListAdapter<AppsRow, AppsAdapter.ViewHolder>(DIFF) {

    companion object {
        val DIFF = object : DiffUtil.ItemCallback<AppsRow>() {
            override fun areItemsTheSame(
                oldItem: AppsRow, newItem: AppsRow
            ): Boolean = oldItem.packageName == newItem.packageName && oldItem.cloneUser?.id == newItem.cloneUser?.id

            override fun areContentsTheSame(oldItem: AppsRow, newItem: AppsRow): Boolean =
                oldItem.name == newItem.name && oldItem.cloneDisabled == newItem.cloneDisabled &&
                    oldItem.info?.flags?.and(ApplicationInfo.FLAG_INSTALLED) ==
                    newItem.info?.flags?.and(ApplicationInfo.FLAG_INSTALLED)
        }
    }

    lateinit var onItemClickListener: OnItemClickListener
    lateinit var onItemCheckedChangeListener: OnItemCheckedChangeListener

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): ViewHolder = ViewHolder(
        ItemAppsBinding.inflate(LayoutInflater.from(parent.context), parent, false)
    )

    override fun onBindViewHolder(holder: ViewHolder, position: Int) {
        val info = currentList[position]
        holder.bindInfo(info)
    }

    override fun onViewRecycled(holder: ViewHolder) {
        holder.cancelIconLoad()
        super.onViewRecycled(holder)
    }

    inner class ViewHolder(private val binding: ItemAppsBinding) : RecyclerView.ViewHolder(binding.root) {
        lateinit var row: AppsRow
            private set
        private var loadIconJob: Job? = null
        private val pkg get() = row.packageName

        /**
         * Flag that view data is being updated to avoid triggering the event.
         * */
        private var updating = false

        init {
            binding.root.apply {
                setOnClickListener { onItemClickListener.onItemClick(row) }
                isLongClickable = true
            }
            binding.appStar.setOnCheckedChangeListener { button, isChecked ->
                if (!updating && row.cloneUser == null) onItemCheckedChangeListener.onItemCheckedChange(button, isChecked, pkg)
            }
        }

        fun cancelIconLoad() {
            loadIconJob?.cancel()
        }

        fun bindInfo(row: AppsRow) {
            cancelIconLoad()
            updating = true
            this.row = row
            val frozen = row.isFrozen
            val clone = row.cloneUser
            binding.root.isLongClickable = clone == null

            binding.appIcon.apply {
                setImageResource(android.R.drawable.sym_def_app_icon)
                colorFilter = null
                row.info?.let {
                    loadIconJob = AppIconCache.loadIconBitmapAsync(
                        context, it, HPackages.myUserId, this, HailData.grayscaleIcon && frozen
                    )
                }
            }
            binding.appName.apply {
                val name = row.name
                text = if (!HailData.grayscaleIcon && frozen) "❄️$name" else name
                isEnabled = !HailData.grayscaleIcon || !frozen
                if (clone == null && HPackages.isAppUninstalled(pkg)) setTextColor(
                    MaterialColors.getColor(
                        this, androidx.appcompat.R.attr.colorError
                    )
                )
                else setTextAppearance(com.google.android.material.R.style.TextAppearance_Material3_BodyMedium)
            }
            binding.appDesc.apply {
                text = if (clone == null) pkg else
                    context.getString(R.string.clone_app_description, clone.id, pkg)
                isEnabled = !HailData.grayscaleIcon || !frozen
            }
            binding.appStar.isVisible = clone == null
            binding.appStar.isChecked = clone == null && HailData.isChecked(pkg)
            updating = false
        }
    }

    interface OnItemClickListener {
        fun onItemClick(row: AppsRow)
    }

    interface OnItemCheckedChangeListener {
        fun onItemCheckedChange(buttonView: CompoundButton, isChecked: Boolean, packageName: String)
    }
}