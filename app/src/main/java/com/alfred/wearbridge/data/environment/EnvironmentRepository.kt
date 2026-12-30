package com.alfred.wearbridge.data.environment

import android.content.Context
import com.alfred.wearbridge.core.ModuleStatus
import com.alfred.wearbridge.core.contract.PackageNames
import com.alfred.wearbridge.core.dnd.DndController
import com.alfred.wearbridge.core.dnd.DndPolicyEngine
import com.alfred.wearbridge.data.shell.SystemGateway

/** Readiness check items displayed on the Setup Wizard and System screen. */
enum class CheckItem(
    val title: String,
    val summary: String,
    val required: Boolean,
    val needsRoot: Boolean = false,
) {
    ROOT("Root Access", "Used to grant permissions, add to battery allowlist, and open watch firmware updates", true),
    MODULE("LSPosed Module", "Enable this module in LSPosed, select the watch plugin scope, and reboot the phone", true),
    PLUGIN("Galaxy Wearable Watch Plugin", "Requires Galaxy Wearable installed and paired with a watch", true),
    DND_PLUGIN("Watch Plugin · DND Access", "Primary path: toggles DND directly inside the plugin process, unaffected by background freezing", false, needsRoot = true),
    DND_APP("This App · DND Access", "Fallback path: toggles DND from this app when the plugin lacks permission", false),
    BATTERY_PLUGIN("Watch Plugin · Battery Allowlist", "Prevents the system from freezing the plugin in the background and delaying sync", false, needsRoot = true),
    BATTERY_APP("This App · Battery Optimization Allowlist", "Keeps fallback sync and event logging delivered promptly", false),
}

/** Snapshot of all 7 environment readiness checks plus detected runtime metadata. */
data class CheckReport(
    val results: Map<CheckItem, Boolean> = emptyMap(),
    val pluginPackage: String = PackageNames.PLUGIN,
    val pluginVersion: String? = null,
    val moduleApi: Int = 0,
    val dndFilter: Int = DndPolicyEngine.FILTER_UNKNOWN,
) {
    operator fun get(item: CheckItem): Boolean? = results[item]

    val isChecked: Boolean
        get() = results.isNotEmpty()

    /** At least one DND path (plugin primary or app fallback) is granted. */
    val dndOk: Boolean
        get() = results[CheckItem.DND_PLUGIN] == true || results[CheckItem.DND_APP] == true

    /** All required prerequisites plus at least one DND path pass. */
    val requiredOk: Boolean
        get() = CheckItem.entries.filter { it.required }.all { results[it] == true } && dndOk

    val allOk: Boolean
        get() = results.size == CheckItem.entries.size && results.values.all { it }

    val readyCount: Int
        get() = results.values.count { it }

    val totalCount: Int
        get() = CheckItem.entries.size
}

/** Collects environment readiness checks using a single batched Root query. */
class EnvironmentRepository(
    private val context: Context,
    private val gateway: SystemGateway,
) {
    /** Blocking; call from an IO dispatcher. */
    fun collect(): CheckReport {
        val pluginPkg = gateway.activePluginPackage()
        val rootChecks = gateway.collectBatchedRootChecks()
        val version = gateway.pluginVersion()
        val results = linkedMapOf(
            CheckItem.ROOT to rootChecks.rootGranted,
            CheckItem.MODULE to ModuleStatus.isActive(),
            CheckItem.PLUGIN to (version != null),
            CheckItem.DND_PLUGIN to rootChecks.pluginHasDndAccess,
            CheckItem.DND_APP to DndController.hasAccess(context),
            CheckItem.BATTERY_PLUGIN to rootChecks.pluginInDozeWhitelist,
            CheckItem.BATTERY_APP to gateway.isIgnoringBatteryOptimizations(),
        )
        return CheckReport(
            results = results,
            pluginPackage = pluginPkg,
            pluginVersion = version,
            moduleApi = ModuleStatus.apiVersion(),
            dndFilter = DndController.currentFilter(context),
        )
    }
}
