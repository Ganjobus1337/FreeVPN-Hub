package app.freevpnhub.client

import io.nekohasekai.libbox.NetworkInterface as LibboxNetworkInterface
import io.nekohasekai.libbox.NetworkInterfaceIterator as LibboxNetworkInterfaceIterator
import io.nekohasekai.libbox.RoutePrefix
import io.nekohasekai.libbox.RoutePrefixIterator
import io.nekohasekai.libbox.StringIterator

internal class StringArray(private val values: List<String>) : StringIterator {
    private var index = 0
    override fun hasNext(): Boolean = index < values.size
    override fun len(): Int = values.size
    override fun next(): String = values[index++]
    companion object { val EMPTY = StringArray(emptyList()) }
}

internal fun StringIterator?.drain(): List<String> {
    val iterator = this ?: return emptyList()
    val values = mutableListOf<String>()
    while (iterator.hasNext()) values += iterator.next()
    return values
}

internal data class Prefix(val address: String, val length: Int)

internal fun RoutePrefixIterator?.drain(): List<Prefix> {
    val iterator = this ?: return emptyList()
    val values = mutableListOf<Prefix>()
    while (iterator.hasNext()) {
        val route: RoutePrefix = iterator.next()
        values += Prefix(route.address(), route.prefix())
    }
    return values
}

internal class InterfaceArray(
    private val values: List<LibboxNetworkInterface>,
) : LibboxNetworkInterfaceIterator {
    private var index = 0
    override fun hasNext(): Boolean = index < values.size
    override fun next(): LibboxNetworkInterface = values[index++]
}
