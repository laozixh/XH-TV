package com.acplus.tv.owner

import android.app.admin.DeviceAdminReceiver

/**
 * The device-admin entry point used by the optional uninstall protection step.
 *
 * It has no policy logic of its own: Android only lets `dpm set-device-owner` pick a receiver
 * that is protected by BIND_DEVICE_ADMIN, and that same component is the handle the app later
 * uses to ask for uninstall protection. Keeping it separate from Home Guard avoids making the
 * accessibility service an admin by accident.
 */
class OwnerAdminReceiver : DeviceAdminReceiver()
