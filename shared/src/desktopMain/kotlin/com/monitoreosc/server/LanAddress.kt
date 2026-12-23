package com.monitoreosc.server

import com.google.zxing.BarcodeFormat
import com.google.zxing.EncodeHintType
import com.google.zxing.common.BitMatrix
import com.google.zxing.qrcode.QRCodeWriter
import com.google.zxing.qrcode.decoder.ErrorCorrectionLevel
import java.net.Inet4Address
import java.net.NetworkInterface

data class LanAddress(val ip: String, val label: String)

object LanAddresses {
    private val virtual = Regex("vpn|virtual|vmware|vbox|hyper-v|vethernet|wsl|tap-|tunnel|tailscale|zerotier|wireguard|mcafee|bluetooth", RegexOption.IGNORE_CASE)

    /** Direcciones donde un teléfono puede encontrar esta PC, la más probable primero. */
    fun list(): List<LanAddress> = runCatching {
        NetworkInterface.getNetworkInterfaces().asSequence()
            .filter { it.isUp && !it.isLoopback && !it.isPointToPoint }
            .flatMap { nic ->
                nic.inetAddresses.asSequence().filterIsInstance<Inet4Address>()
                    .filter { !it.isLinkLocalAddress && !it.isLoopbackAddress }
                    .map { Triple(LanAddress(it.hostAddress, nic.displayName.orEmpty()), score(nic, it), nic.index) }
            }
            .sortedWith(compareBy({ -it.second }, { it.third }))
            .map { it.first }.toList()
    }.getOrDefault(emptyList())

    private fun score(nic: NetworkInterface, address: Inet4Address): Int =
        (if (address.isSiteLocalAddress) 2 else 0) + (if (virtual.containsMatchIn(nic.displayName.orEmpty())) 0 else 3)
}

object JoinCode {
    /** El PIN va después de `#`: el navegador no lo manda por la red al abrir la página. */
    fun url(ip: String, port: Int, pin: String): String =
        "http://$ip:$port/" + if (pin.isEmpty()) "" else "#pin=$pin"

    fun matrix(text: String): BitMatrix = QRCodeWriter().encode(
        text, BarcodeFormat.QR_CODE, 0, 0,
        mapOf(EncodeHintType.MARGIN to 2, EncodeHintType.ERROR_CORRECTION to ErrorCorrectionLevel.M),
    )
}
