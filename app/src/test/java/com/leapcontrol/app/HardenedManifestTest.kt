package com.leapcontrol.app

import java.io.File
import javax.xml.parsers.DocumentBuilderFactory
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Test
import org.w3c.dom.Element

class HardenedManifestTest {
    private val manifestFile = generateSequence(File(System.getProperty("user.dir"))) { it.parentFile }
        .map { File(it, "app/src/main/AndroidManifest.xml") }.first { it.isFile }
    private val manifest = DocumentBuilderFactory.newInstance().apply { isNamespaceAware = true }
        .newDocumentBuilder().parse(manifestFile)

    private fun elements(tag: String): List<Element> = manifest.getElementsByTagName(tag).let { nodes ->
        (0 until nodes.length).map { nodes.item(it) as Element }
    }

    private fun Element.androidAttribute(name: String) =
        getAttributeNS("http://schemas.android.com/apk/res/android", name)

    @Test fun sensitiveBroadcastReceiversArePrivate() {
        listOf(".widget.VehicleWidgetProvider", ".widget.VehicleWidgetProviderWide", ".bluetooth.BleKeyBootReceiver")
            .forEach { name ->
                val receiver = elements("receiver").singleOrNull { it.androidAttribute("name") == name }
                assertNotNull(name, receiver)
                assertEquals(name, "false", receiver?.androidAttribute("exported"))
            }
    }

    @Test fun noCleartextOrAppInstallerOrPublicWallpaper() {
        assertEquals("false", elements("application").single().androidAttribute("usesCleartextTraffic"))
        assertFalse(elements("uses-permission").any {
            it.androidAttribute("name") == "android.permission.REQUEST_INSTALL_PACKAGES"
        })
        assertFalse(elements("provider").any { it.androidAttribute("authorities").endsWith(".widgetwall") })
    }
}
