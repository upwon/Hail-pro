package com.aistra.hail.ui.apps

import android.app.Application
import android.content.pm.ApplicationInfo
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.MutableLiveData
import androidx.lifecycle.viewModelScope
import com.aistra.hail.HailApp
import com.aistra.hail.app.AppManager
import com.aistra.hail.app.HailData
import com.aistra.hail.utils.*
import kotlinx.coroutines.*
import java.text.Collator

data class AppsRow(
    val packageName: String,
    val info: ApplicationInfo?,
    val name: String,
    val cloneUser: MultiUserManager.User? = null,
    val cloneDisabled: Boolean = false
) {
    val isSystemApp get() = cloneUser == null && info?.flags?.and(ApplicationInfo.FLAG_SYSTEM) == ApplicationInfo.FLAG_SYSTEM
    val isFrozen get() = if (cloneUser == null) AppManager.isAppFrozen(packageName) else cloneDisabled
}

class AppsViewModel(application: Application) : AndroidViewModel(application) {
    val apps = MutableLiveData<List<AppsRow>>()
    val isRefreshing = MutableLiveData(false)
    val query = MutableLiveData("")
    val displayApps = MutableLiveData<List<AppsRow>>()

    private var loadJob: Job? = null
    private var filterJob: Job? = null
    private var refreshJob: Job? = null
    private var refreshStateJob: Job? = null

    /**
     * Delaying changes to the refreshing state prevents the progress bar from flickering.
     * */
    private fun postRefreshState(state: Boolean, delayTime: Long = 200L) {
        if (!state) {
            refreshStateJob?.cancel()
            isRefreshing.postValue(false)
        } else if (refreshStateJob == null || refreshStateJob!!.isCompleted) {
            refreshStateJob = viewModelScope.launch {
                delay(delayTime)
                isRefreshing.postValue(true)
            }
        }
    }

    fun postQuery(text: String, delayTime: Long = 300L) {
        refreshJob?.cancel()
        if (delayTime == 0L)
            query.postValue(text)
        else {
            refreshJob = viewModelScope.launch {
                delay(delayTime)
                query.postValue(text)
            }
        }
    }

    /**
     * This method is only used to refresh all the applications that the user has installed
     * and has no filtering or sorting effect.
     * */
    fun updateAppList() {
        loadJob?.cancel()
        loadJob = viewModelScope.launch {
            postRefreshState(true)
            try {
                val pm = getApplication<HailApp>().packageManager
                val local = withContext(Dispatchers.IO) {
                    HPackages.getInstalledApplications().map {
                        AppsRow(it.packageName, it, it.loadLabel(pm).toString())
                    }
                }
                apps.value = local
                if (HailData.filterCloneApps && MultiUserManager.hasPermission()) {
                    val clones = withContext(Dispatchers.IO) {
                        val localByPackage = local.associateBy { it.packageName }
                        val users = runCatching { MultiUserManager.listUsers() }
                            .onFailure { HLog.e(it) }.getOrDefault(emptyList())
                        users.filter { it.isAppCloneSpace }.flatMap { user ->
                            ensureActive()
                            runCatching { MultiUserManager.listApps(user.id) }
                                .onFailure { HLog.e(it) }.getOrDefault(emptyList()).map { entry ->
                                    val original = localByPackage[entry.packageName]
                                    AppsRow(entry.packageName, original?.info, original?.name ?: entry.packageName,
                                        user, entry.disabled)
                                }
                        }
                    }
                    if (clones.isNotEmpty()) apps.value = local + clones
                }
            } finally {
                if (isActive) postRefreshState(false)
            }
        }
    }

    fun updateDisplayAppList() {
        val entries = apps.value ?: return
        val search = query.value
        filterJob?.cancel()
        filterJob = viewModelScope.launch {
            displayApps.value = filterList(entries, search)
        }
    }

    private suspend fun filterList(
        appList: List<AppsRow>,
        query: String?
    ): List<AppsRow> {
        return withContext(Dispatchers.Default) {
            return@withContext appList.filter {
                val matchesType = if (it.isSystemApp) HailData.filterSystemApps else HailData.filterUserApps
                val matchesState = if (it.isFrozen) HailData.filterFrozenApps else HailData.filterUnfrozenApps
                (it.cloneUser == null || HailData.filterCloneApps)
                        && matchesType && matchesState
                        // Search apps
                        && ((HailData.nineKeySearch
                        && (NineKeySearch.search(query, it.packageName, it.name)))
                        || FuzzySearch.search(it.packageName, query)
                        || FuzzySearch.search(it.name, query)
                        || PinyinSearch.searchPinyinAll(it.name, query))
            }.run {
                when (HailData.sortBy) {
                    HailData.SORT_INSTALL -> sortedBy {
                        HPackages.getUnhiddenPackageInfoOrNull(it.packageName)
                            ?.firstInstallTime ?: 0
                    }

                    HailData.SORT_UPDATE -> sortedByDescending {
                        HPackages.getUnhiddenPackageInfoOrNull(it.packageName)?.lastUpdateTime ?: 0
                    }

                    else -> {
                        val collator = Collator.getInstance()
                        sortedWith { a, b ->
                            val byName = collator.compare(a.name, b.name)
                            if (byName != 0) byName else
                                (a.cloneUser?.id ?: -1).compareTo(b.cloneUser?.id ?: -1)
                        }
                    }
                }
            }
        }
    }
}