package net.prototux.aare.aap.channels

import aap_protobuf.service.ServiceOuterClass.Service
import aap_protobuf.service.wifiprojection.WifiProjectionServiceOuterClass.WifiProjectionService
import aap_protobuf.service.wifiprojection.message.AccessPointTypeOuterClass.AccessPointType
import aap_protobuf.service.wifiprojection.message.WifiCredentialsResponseOuterClass.WifiCredentialsResponse
import aap_protobuf.service.wifiprojection.message.WifiSecurityModeOuterClass.WifiSecurityMode
import net.prototux.aare.aap.wireless.WifiSecurity
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Test

/** The car's Wi-Fi as it tells it over the session (the cable too), turned into what the phone joins. */
class WifiProjectionChannelTest {
    private fun channel(bssid: String) = WifiProjectionChannel(
        Service.newBuilder().setId(19).setWifiProjectionService(WifiProjectionService.newBuilder().setCarWifiBssid(bssid)).build())

    private fun response(mode: WifiSecurityMode?, password: String = "secret-pass") = WifiCredentialsResponse.newBuilder()
        .setCarWifiSsid("Car").setCarWifiPassword(password).setAccessPointType(AccessPointType.STATIC)
        .also { if (mode != null) it.carWifiSecurityMode = mode }.build()

    @Test
    fun theBssidComesFromTheServiceUpperCaseOrNotAtAll() {
        assertEquals("AA:BB:CC:DD:EE:0F", channel(" aa:bb:cc:dd:ee:0f ").carBssid)
        assertNull("an empty one is none", channel("").carBssid)
        assertNull("junk would make the network request throw", channel("not-a-bssid").carBssid)
    }

    @Test
    fun theInSessionSecurityModesMapToWhatThePhoneConfigures() {
        fun security(mode: WifiSecurityMode?, password: String = "secret-pass") =
            WifiProjectionChannel.credentials(response(mode, password), null).security
        assertEquals(WifiSecurity.WPA2_PERSONAL, security(WifiSecurityMode.WPA2_PERSONAL))
        assertEquals(WifiSecurity.WPA2_PERSONAL, security(WifiSecurityMode.WPA_WPA2_PERSONAL))
        assertEquals(WifiSecurity.WPA3_PERSONAL, security(WifiSecurityMode.WPA3_PERSONAL))
        assertEquals(WifiSecurity.WPA2_WPA3_PERSONAL, security(WifiSecurityMode.WPA2_WPA3_PERSONAL))
        assertEquals(WifiSecurity.OPEN, security(WifiSecurityMode.OPEN))
        assertEquals(WifiSecurity.UNSUPPORTED, security(WifiSecurityMode.WPA2_ENTERPRISE))
        assertEquals("no mode with a passphrase is a PSK network", WifiSecurity.WPA2_PERSONAL, security(null))
        assertEquals(WifiSecurity.OPEN, security(null, ""))
    }

    @Test
    fun theCredentialsCarryTheNameThePassphraseAndTheBssidAndNeverPrintThePassphrase() {
        val c = WifiProjectionChannel.credentials(response(WifiSecurityMode.WPA2_PERSONAL), "AA:BB:CC:DD:EE:FF")
        assertEquals("Car", c.ssid)
        assertEquals("secret-pass", c.password)
        assertEquals("AA:BB:CC:DD:EE:FF", c.bssid)
        assertEquals(0, c.accessPointType)
        assertFalse(c.toString().contains("secret-pass"))
    }

    @Test
    fun aChannelThatIsNotOpenAsksNothing() {
        assertFalse(channel("AA:BB:CC:DD:EE:FF").requestCredentials())
    }
}
