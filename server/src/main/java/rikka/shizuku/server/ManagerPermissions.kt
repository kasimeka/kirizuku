package rikka.shizuku.server

import android.Manifest.permission.WRITE_SECURE_SETTINGS

private const val API_ANDROID_16 = 36
private const val API_ANDROID_17 = 37
private const val PERMISSION_NEARBY_WIFI_DEVICES = "android.permission.NEARBY_WIFI_DEVICES"
private const val PERMISSION_ACCESS_LOCAL_NETWORK = "android.permission.ACCESS_LOCAL_NETWORK"

/**
 * Runtime permissions auto-granted to the verified manager on attach so wireless-debugging
 * control and local-network mDNS discovery work without manual prompts across Android 11–17+.
 */
fun managerAttachPermissions(apiLevel: Int): List<String> = buildList {
    add(WRITE_SECURE_SETTINGS)
    if (apiLevel >= API_ANDROID_16) add(PERMISSION_NEARBY_WIFI_DEVICES)
    if (apiLevel >= API_ANDROID_17) add(PERMISSION_ACCESS_LOCAL_NETWORK)
}
