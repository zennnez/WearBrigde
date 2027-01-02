package com.alfred.wearbridge.watchhook

import android.app.Activity
import android.content.Intent
import android.os.Build
import android.os.Bundle
import de.robv.android.xposed.IXposedHookLoadPackage
import de.robv.android.xposed.XC_MethodHook
import de.robv.android.xposed.XposedBridge
import de.robv.android.xposed.XposedHelpers
import de.robv.android.xposed.callbacks.XC_LoadPackage
import java.io.File

/**
 * Watch-side Xposed/LSPosed module entry (`assets/xposed_init`).
 *
 * Scoped watch packages:
 * - `cn.com.nameidi.wearbridge.watchhook` (self-status hook)
 * - `com.samsung.android.watch.cameracontroller` (Camera Controller unlock)
 * - `com.samsung.android.wearable.sysui` (Long-press Pay button -> Google Wallet/custom app remap)
 * - `com.samsung.android.shealthmonitor` (Watch SHM bootloader/root/region bypass)
 * - `com.samsung.android.wear.shealth` (Watch SHealth CSC/bootloader spoof)
 * - `com.samsung.android.samsungpay.gear` (Bootloader/root spoof)
 * - `com.samsung.android.cidmanager` (Runtime CSC spoof)
 */
class WatchHookEntry : IXposedHookLoadPackage {

    override fun handleLoadPackage(lpparam: XC_LoadPackage.LoadPackageParam) {
        val pkg = lpparam.packageName ?: return

        if (pkg == SELF_PACKAGE) {
            hookSelfStatus(lpparam.classLoader)
            return
        }

        if (pkg !in TARGET_PACKAGES) return

        val config = WatchHookConfig.loadForHookProcess()
        log("loaded in $pkg (cam=${config.unlockCameraController}, lockedSpoof=${config.spoofLockedBootloader}, csc=${config.cscSpoofCode}, payRemap=${config.remapPayButtonPkg})")

        hookSystemProperties(lpparam.classLoader, pkg, config)

        if (config.spoofLockedBootloader) {
            spoofBuildReleaseKeys()
        }
        if (config.spoofManufacturerSamsung || (pkg == PKG_CAMERA_CTRL && config.unlockCameraController)) {
            spoofBuildSamsung()
        }

        when (pkg) {
            PKG_CAMERA_CTRL -> if (config.unlockCameraController) {
                hookWatchCameraController(lpparam.classLoader)
            }

            PKG_WATCH_SYSUI -> if (config.remapPayButtonPkg.isNotBlank()) {
                hookSysUiPayButtonRemap(lpparam.classLoader, config.remapPayButtonPkg)
            }

            PKG_WATCH_SHM -> if (config.unlockWatchShm || config.spoofLockedBootloader) {
                hookWatchShmRootHide(lpparam.classLoader)
            }
        }
    }

    private fun hookSelfStatus(cl: ClassLoader) {
        try {
            XposedHelpers.findAndHookMethod(
                "com.alfred.wearbridge.watchhook.WatchHookActivity",
                cl,
                "isModuleActive",
                object : XC_MethodHook() {
                    override fun beforeHookedMethod(param: MethodHookParam) {
                        param.result = true
                    }
                },
            )
        } catch (t: Throwable) {
            log("self-hook failed: ${t.message}")
        }
    }

    private fun hookSystemProperties(
        cl: ClassLoader,
        pkg: String,
        config: WatchHookConfig,
    ) {
        val sysProps = XposedHelpers.findClassIfExists("android.os.SystemProperties", cl) ?: return
        val effectiveCsc = when {
            config.cscSpoofCode.isNotBlank() -> config.cscSpoofCode
            pkg == PKG_WATCH_SHM && config.unlockWatchShm -> "KOO"
            else -> ""
        }
        val countryIso = if (effectiveCsc.isNotBlank()) WatchHookConfig.cscToCountryIso(effectiveCsc) else ""

        val stringHook = object : XC_MethodHook() {
            override fun afterHookedMethod(param: MethodHookParam) {
                val key = param.args.firstOrNull() as? String ?: return
                val override = resolvePropertyOverride(key, pkg, config, effectiveCsc, countryIso)
                if (override != null) {
                    param.result = override
                }
            }
        }

        runCatching {
            XposedHelpers.findAndHookMethod(sysProps, "get", String::class.java, stringHook)
            XposedHelpers.findAndHookMethod(sysProps, "get", String::class.java, String::class.java, stringHook)
        }
    }

    private fun resolvePropertyOverride(
        key: String,
        pkg: String,
        config: WatchHookConfig,
        effectiveCsc: String,
        countryIso: String,
    ): String? {
        if (config.spoofLockedBootloader) {
            when (key) {
                "ro.boot.flash.locked" -> return "1"
                "ro.boot.verifiedbootstate" -> return "green"
                "ro.boot.vbmeta.device_state" -> return "locked"
                "ro.boot.warranty_bit", "ro.warranty_bit" -> return "0"
                "ro.build.tags" -> return "release-keys"
                "ro.debuggable" -> return "0"
                "ro.secure" -> return "1"
            }
        }
        if (config.spoofManufacturerSamsung || (pkg == PKG_CAMERA_CTRL && config.unlockCameraController)) {
            when (key) {
                "ro.product.manufacturer", "ro.product.system.manufacturer", "ro.product.vendor.manufacturer" -> return "samsung"
                "ro.product.brand", "ro.product.system.brand", "ro.product.vendor.brand" -> return "samsung"
            }
        }
        if (effectiveCsc.isNotBlank()) {
            when (key) {
                "ro.csc.sales_code", "persist.sys.omc.sales_code", "mdc.matched_code" -> return effectiveCsc
                "ro.csc.countryiso_code", "ro.csc.country_code" -> return countryIso
            }
        }
        return null
    }

    private fun spoofBuildReleaseKeys() {
        runCatching {
            val tagsField = Build::class.java.getDeclaredField("TAGS")
            tagsField.isAccessible = true
            tagsField.set(null, "release-keys")
        }
    }

    private fun spoofBuildSamsung() {
        runCatching {
            val manField = Build::class.java.getDeclaredField("MANUFACTURER")
            manField.isAccessible = true
            manField.set(null, "samsung")
        }
        runCatching {
            val brandField = Build::class.java.getDeclaredField("BRAND")
            brandField.isAccessible = true
            brandField.set(null, "samsung")
        }
    }

    private fun hookWatchCameraController(cl: ClassLoader) {
        val candidateClasses = listOf(
            "com.samsung.android.watch.cameracontroller.util.FeatureUtils",
            "com.samsung.android.watch.cameracontroller.util.CommonUtils",
            "com.samsung.android.watch.cameracontroller.common.FeatureManager",
            "com.samsung.android.watch.cameracontroller.common.SupportChecker",
        )
        val trueMethods = listOf(
            "isSamsungDevice",
            "isSupportedDevice",
            "isSupportCameraController",
            "isSupportPreview",
            "isSupportVideoMode",
            "isSupportZoom",
            "isSupportLensSwitch",
            "isSupportRecording",
            "isSupportCapture",
            "isSupportFlash",
            "isSupportTimer",
        )
        for (clsName in candidateClasses) {
            val cls = XposedHelpers.findClassIfExists(clsName, cl) ?: continue
            for (methodName in trueMethods) {
                runCatching {
                    XposedBridge.hookAllMethods(
                        cls,
                        methodName,
                        object : XC_MethodHook() {
                            override fun beforeHookedMethod(param: MethodHookParam) {
                                param.result = true
                            }
                        },
                    )
                }
            }
        }
    }

    private fun hookSysUiPayButtonRemap(cl: ClassLoader, targetPkg: String) {
        val redirectHook = object : XC_MethodHook() {
            override fun beforeHookedMethod(param: MethodHookParam) {
                val intent = param.args.firstOrNull { it is Intent } as? Intent ?: return
                val pkg = intent.`package` ?: intent.component?.packageName
                val action = intent.action.orEmpty()
                val isSamsungPayLaunch = pkg == PKG_SAMSUNG_PAY_GEAR ||
                    action.contains("samsungpay", ignoreCase = true)
                if (!isSamsungPayLaunch) return

                val ctx = param.thisObject as? android.content.Context ?: return
                val launch = ctx.packageManager.getLaunchIntentForPackage(targetPkg) ?: return
                launch.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                val idx = param.args.indexOfFirst { it is Intent }
                if (idx >= 0) {
                    param.args[idx] = launch
                    log("redirected Samsung Pay button -> $targetPkg")
                }
            }
        }

        runCatching {
            val ctxImpl = XposedHelpers.findClassIfExists("android.app.ContextImpl", cl)
            if (ctxImpl != null) {
                XposedBridge.hookAllMethods(ctxImpl, "startActivity", redirectHook)
            }
            XposedBridge.hookAllMethods(Activity::class.java, "startActivity", redirectHook)
            XposedBridge.hookAllMethods(Activity::class.java, "startActivityForResult", redirectHook)
        }
    }

    private fun hookWatchShmRootHide(cl: ClassLoader) {
        runCatching {
            XposedBridge.hookAllMethods(
                File::class.java,
                "exists",
                object : XC_MethodHook() {
                    override fun beforeHookedMethod(param: MethodHookParam) {
                        val path = (param.thisObject as? File)?.path ?: return
                        if (path in HIDDEN_ROOT_PATHS) {
                            param.result = false
                        }
                    }
                },
            )
        }
    }

    private fun log(msg: String) {
        XposedBridge.log("WearBridge-WatchHook: $msg")
    }

    companion object {
        private const val SELF_PACKAGE = "cn.com.nameidi.wearbridge"
        private const val PKG_CAMERA_CTRL = "com.samsung.android.watch.cameracontroller"
        private const val PKG_WATCH_SYSUI = "com.samsung.android.wearable.sysui"
        private const val PKG_WATCH_SHM = "com.samsung.android.shealthmonitor"
        private const val PKG_WATCH_SHEALTH = "com.samsung.android.wear.shealth"
        private const val PKG_SAMSUNG_PAY_GEAR = "com.samsung.android.samsungpay.gear"
        private const val PKG_CID_MANAGER = "com.samsung.android.cidmanager"

        private val TARGET_PACKAGES = setOf(
            PKG_CAMERA_CTRL,
            PKG_WATCH_SYSUI,
            PKG_WATCH_SHM,
            PKG_WATCH_SHEALTH,
            PKG_SAMSUNG_PAY_GEAR,
            PKG_CID_MANAGER,
        )

        private val HIDDEN_ROOT_PATHS = setOf(
            "/system/bin/su",
            "/system/xbin/su",
            "/sbin/su",
            "/vendor/bin/su",
            "/data/adb/magisk",
            "/data/adb/ksu",
            "/data/adb/lspd",
            "/data/adb/modules",
            "/debug_ramdisk/.magisk",
        )
    }
}
