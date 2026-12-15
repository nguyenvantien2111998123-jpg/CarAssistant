package com.carassistant.standalone.usb;

import android.hardware.usb.UsbAccessory;
import android.hardware.usb.UsbManager;
import android.os.ParcelFileDescriptor;
import net.prototux.aare.aap.Transport;
import java.io.BufferedOutputStream;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.io.OutputStream;
import java.io.IOException;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashSet;
import java.util.Set;
import java.util.concurrent.atomic.AtomicBoolean;

/** Explicit AOA byte transport, derived from AARE's GPL-3.0 transport implementation. */
public final class AareUsbAccessoryTransport implements Transport {
    private static final Set<String> MODELS = Collections.unmodifiableSet(
            new HashSet<>(Arrays.asList("Android Auto", "Android Open Automotive Protocol")));
    private final ParcelFileDescriptor descriptor;
    private final InputStream input;
    private final OutputStream output;
    private final AtomicBoolean closed = new AtomicBoolean(false);
    private final String name;

    public AareUsbAccessoryTransport(UsbManager usb, UsbAccessory accessory) throws IOException {
        descriptor = usb.openAccessory(accessory);
        if (descriptor == null) throw new IOException("Cannot open USB accessory (permission missing or detached)");
        name = "USB accessory " + safe(accessory.getManufacturer()) + " " + safe(accessory.getModel())
                + " " + safe(accessory.getVersion());
        input = new FileInputStream(descriptor.getFileDescriptor());
        output = new BufferedOutputStream(new FileOutputStream(descriptor.getFileDescriptor()), 64 * 1024);
    }
    @Override public String getName() { return name; }
    @Override public InputStream getInput() { return input; }
    @Override public OutputStream getOutput() { return output; }
    @Override public void close() {
        if (!closed.compareAndSet(false, true)) return;
        try { descriptor.close(); } catch (Exception ignored) {}
        try { input.close(); } catch (Exception ignored) {}
        try { output.close(); } catch (Exception ignored) {}
    }
    public static boolean isSupportedAccessory(UsbAccessory accessory) {
        return accessory != null && MODELS.contains(accessory.getModel());
    }
    public static boolean isSupportedModel(String model) { return MODELS.contains(model); }
    private static String safe(String value) { return value == null ? "" : value; }
}
