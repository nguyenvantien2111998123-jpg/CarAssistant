package com.carassistant.standalone.usb

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class AareUsbAccessoryTransportMatcherTest {
    @Test fun acceptsAndroidAutoAccessoryModel() {
        assertTrue(AareUsbAccessoryTransport.isSupportedModel("Android Auto"))
    }

    @Test fun acceptsOpenAutomotiveProtocolAccessoryModel() {
        assertTrue(AareUsbAccessoryTransport.isSupportedModel("Android Open Automotive Protocol"))
    }

    @Test fun rejectsUnrelatedAndMissingModels() {
        assertFalse(AareUsbAccessoryTransport.isSupportedModel("Android"))
        assertFalse(AareUsbAccessoryTransport.isSupportedModel(null))
        assertFalse(AareUsbAccessoryTransport.isSupportedModel("CarPlay"))
    }
}
