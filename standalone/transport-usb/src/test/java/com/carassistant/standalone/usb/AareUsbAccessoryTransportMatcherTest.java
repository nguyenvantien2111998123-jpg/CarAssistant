package com.carassistant.standalone.usb;

import org.junit.Test;
import static org.junit.Assert.*;

public class AareUsbAccessoryTransportMatcherTest {
    @Test public void acceptsAndroidAutoAccessoryModel() {
        assertTrue(AareUsbAccessoryTransport.isSupportedModel("Android Auto"));
    }
    @Test public void acceptsOpenAutomotiveProtocolAccessoryModel() {
        assertTrue(AareUsbAccessoryTransport.isSupportedModel("Android Open Automotive Protocol"));
    }
    @Test public void rejectsUnrelatedAndMissingModels() {
        assertFalse(AareUsbAccessoryTransport.isSupportedModel("Android"));
        assertFalse(AareUsbAccessoryTransport.isSupportedModel(null));
        assertFalse(AareUsbAccessoryTransport.isSupportedModel("CarPlay"));
    }
}
