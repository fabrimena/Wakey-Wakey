package com.fabrimena.wakeywakey.relay.ui

import android.annotation.SuppressLint
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.graphics.Bitmap
import android.graphics.Color
import android.net.Uri
import android.os.BatteryManager
import android.os.PowerManager
import android.provider.Settings
import com.fabrimena.wakeywakey.relay.server.SystemLan
import com.google.zxing.BarcodeFormat
import com.google.zxing.EncodeHintType
import com.google.zxing.qrcode.QRCodeWriter

/** Lo que necesita el celular para funcionar como relay todo el tiempo. */
data class DeviceHealth(
    val charging: Boolean,
    val batteryOptimizationOff: Boolean,
    val wifiAddresses: List<String>,
) {
    companion object {
        fun read(context: Context): DeviceHealth {
            val battery = context.registerReceiver(null, IntentFilter(Intent.ACTION_BATTERY_CHANGED))
            val plugged = (battery?.getIntExtra(BatteryManager.EXTRA_PLUGGED, 0) ?: 0) != 0
            val power = context.getSystemService(PowerManager::class.java)
            return DeviceHealth(
                charging = plugged,
                batteryOptimizationOff = power?.isIgnoringBatteryOptimizations(context.packageName) == true,
                wifiAddresses = SystemLan.current().mapNotNull { it.address.hostAddress },
            )
        }

        /** Pide al sistema que no duerma la app. Es lo que recomienda Android para apps de este tipo. */
        @SuppressLint("BatteryLife")
        fun batteryOptimizationIntent(context: Context): Intent =
            Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS, Uri.parse("package:${context.packageName}"))
    }
}

/** Código QR en blanco y negro, con un margen mínimo para que la cámara lo lea bien. */
fun qrBitmap(text: String, size: Int = 600): Bitmap {
    val matrix = QRCodeWriter().encode(text, BarcodeFormat.QR_CODE, size, size, mapOf(EncodeHintType.MARGIN to 1))
    val pixels = IntArray(size * size) { i -> if (matrix[i % size, i / size]) Color.BLACK else Color.WHITE }
    return Bitmap.createBitmap(pixels, size, size, Bitmap.Config.ARGB_8888)
}
