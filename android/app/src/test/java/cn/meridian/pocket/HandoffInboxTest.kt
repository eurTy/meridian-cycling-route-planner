package cn.meridian.pocket

import org.junit.Assert.*
import org.junit.Test

class HandoffInboxTest {
    @Test fun exactDeviceAndTransferOnly() {
        val inbox=HandoffInbox()
        val ev=SyncHandoffEvent("one","Route",1,"a".repeat(64),1,transferId="attempt",targetDeviceId="phone")
        assertFalse(inbox.begin(ev,"other"))
        assertTrue(inbox.begin(ev,"phone"))
        assertFalse(inbox.begin(ev.copy(updatedAtMs=2),"phone"))
        assertTrue(inbox.begin(ev.copy(transferId="resend"),"phone"))
    }
}
