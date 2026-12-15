package com.carassistant.standalone.usb

import android.hardware.usb.UsbAccessory
import android.hardware.usb.UsbManager
import android.os.ParcelFileDescriptor
import net.prototux.aare.aap.AapException
import net.prototux.aare.aap.Transport
import java.io.BufferedOutputStream
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.InputStream
import java.io.OutputStream
import java.util.concurrent.atomic.AtomicBoolean

/**
 * AAP byte transport over Android Open Accessory mode.
 *
 * Construction is deliberately explicit: callers must first verify that the selected accessory
 * matches the Android Auto model and that UsbManager.hasPermission(accessory) is true. This class
 * opens exactly one descriptor and owns it until close().
 *
 * Based on AARE's GPL-3.0-or-later UsbAccessoryTransport
 * (https://github.com/prototux/AARE, pinned in ../aare).
 */
class AareUsbAccessoryTransport(
    usbManager: UsbManager,
    val accessory: UsbAccessory,
) : Transport {
    private val descriptor: ParcelFileDescriptor =
        usbManager.openAccessory(accessory)
            ?: throw AapException("Unable to open USB accessory: permission missing or accessory disconnected")

    override val name: String =
        "USB accessory ${accessory.manufacturer.orEmpty()} ${accessory.model.orEmpty()} ${accessory.version.orEmpty()}"

    // Keep reads large enough for USB bulk transfers; AAP FrameReader buffers 64 KiB.
    override val input: InputStream = FileInputStream(descriptor.fileDescriptor)

    // AAP FrameWriter flushes each frame. Buffering coalesces header/body into one USB transfer.
    override val output: OutputStream =
        BufferedOutputStream(FileOutputStream(descriptor.fileDescriptor), 64 * 1024)

    private val closed = AtomicBoolean(false)

    override fun close() {
        if (!closed.compareAndSet(false, true)) return
        // Closing the descriptor first unblocks a thread blocked in input.read().
        runCatching { descriptor.close() }
        runCatching { input.close() }
        runCatching { output.close() }
    }

    companion object {
        private val supportedModels = setOf(
            "Android Auto",
            "Android Open Automotive Protocol",
        )

        @JvmStatic fun isSupportedAccessory(accessory: UsbAccessory): Boolean =
            isSupportedModel(accessory.model)

        @JvmStatic fun isSupportedModel(model: String?): Boolean =
            model in supportedModels
    }
}
