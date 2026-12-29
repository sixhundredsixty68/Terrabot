package com.terrabot.bridge

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import java.io.File

/** Shared access to the last Terraria scan screenshot and the builder's grid calibration. */
object LastScan {
    fun file(context: Context) = File(context.getExternalFilesDir(null), CaptureService.SCAN_FILE_NAME)

    fun bitmap(context: Context): Bitmap? = file(context).takeIf { it.exists() }?.let { BitmapFactory.decodeFile(it.absolutePath) }

    /** The builder overlay's calibration (centre of its bottom-left tile + tile size), or null if never calibrated. */
    fun calibration(context: Context): GridCalibration? {
        val prefs = context.getSharedPreferences("terrabot", Context.MODE_PRIVATE)
        if (!prefs.contains("tile")) return null
        return GridCalibration(prefs.getFloat("ax", 0f), prefs.getFloat("ay", 0f), prefs.getFloat("tile", 0f))
    }

    fun pixels(bmp: Bitmap): PixelImage {
        val px = IntArray(bmp.width * bmp.height)
        bmp.getPixels(px, 0, bmp.width, 0, 0, bmp.width, bmp.height)
        return PixelImage(bmp.width, bmp.height, px)
    }

    /** Runs the scanner on the last screenshot. Must be called off the main thread. */
    fun scan(context: Context, scanner: WorldScanner = WorldScanner()): ScanResult? {
        val bmp = bitmap(context) ?: return null
        val cal = calibration(context) ?: return null
        return scanner.scan(pixels(bmp), cal)
    }
}
