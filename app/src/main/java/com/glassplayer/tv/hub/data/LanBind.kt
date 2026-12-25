package com.glassplayer.tv.hub.data

import java.net.InetAddress
import java.net.InetSocketAddress

/** Set only by the unit-test task (app/build.gradle.kts), so no test opens a listener other machines can reach. */
internal const val LAN_LOOPBACK_PROPERTY = "glassplayer.lan.loopback"

/** Null, the shipped app's default, binds every interface: the phone needs that. */
internal fun defaultLanBindAddress(): InetAddress? =
    if (java.lang.Boolean.getBoolean(LAN_LOOPBACK_PROPERTY)) InetAddress.getLoopbackAddress() else null

/** Shipped app binds [shippedDefault] (8765); unit tests default to ephemeral port 0 so parallel workers never collide. */
internal fun defaultLanPort(shippedDefault: Int = LanConfigServer.DEFAULT_PORT): Int =
    if (java.lang.Boolean.getBoolean(LAN_LOOPBACK_PROPERTY)) 0 else shippedDefault

internal fun lanBindEndpoint(address: InetAddress?, port: Int): InetSocketAddress =
    if (address != null) InetSocketAddress(address, port) else InetSocketAddress(port)
