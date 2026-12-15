package ir.arash.vpn

import android.net.VpnService
import java.io.FileDescriptor
import java.io.FileInputStream
import java.io.FileOutputStream
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.Socket
import java.nio.ByteBuffer
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger

private class TcpRelaySession(
    private val vpnService: VpnService,
    private val tunOut: FileOutputStream,
    private val srcIp: ByteArray,
    private val dstIp: ByteArray,
    private val srcPort: Int,
    private val dstPort: Int,
    private val upstreamHost: String,
    private val upstreamPort: Int,
    private val sessionKey: String,
    private val onClose: (String) -> Unit
) {
    private val active = AtomicBoolean(true)
    private var upstreamSocket: Socket? = null
    private var localSeq: Long = 1000L
    private var remoteSeq: Long = 50000L
    private var initialized = false

    fun openAndSend(initialPayload: ByteArray) {
        Thread({
            try {
                val sock = Socket()
                vpnService.protect(sock)
                sock.soTimeout = 3500
                sock.tcpNoDelay = true
                sock.connect(InetSocketAddress(upstreamHost, upstreamPort), 2500)
                upstreamSocket = sock

                sendSynAckToTun()

                if (initialPayload.isNotEmpty()) {
                    sock.getOutputStream().write(initialPayload)
                    sock.getOutputStream().flush()
                    localSeq += initialPayload.size
                }

                val buf = ByteArray(4096)
                val inStream = sock.getInputStream()
                while (active.get()) {
                    val read = try {
                        inStream.read(buf)
                    } catch (_: java.net.SocketTimeoutException) {
                        continue
                    } catch (_: Exception) {
                        -1
                    }
                    if (read <= 0) break
                    val dataCopy = buf.copyOfRange(0, read)
                    sendTcpDataToTun(dataCopy, psh = true)
                    remoteSeq += read
                }
            } catch (_: Exception) {
            } finally {
                close()
            }
        }, "ArashTcpRelay-$sessionKey").apply {
            isDaemon = true
            start()
        }
    }

    fun writePayload(payload: ByteArray) {
        if (!active.get() || payload.isEmpty()) return
        Thread({
            try {
                val sock = upstreamSocket ?: return@Thread
                sock.getOutputStream().write(payload)
                sock.getOutputStream().flush()
                localSeq += payload.size
            } catch (_: Exception) {
                close()
            }
        }, "ArashTcpWrite-$sessionKey").apply {
            isDaemon = true
            start()
        }
    }

    @Synchronized
    private fun sendSynAckToTun() {
        if (initialized) return
        initialized = true
        val pkt = PacketCodec.buildTcpPacket(
            srcIp = dstIp,
            dstIp = srcIp,
            srcPort = dstPort,
            dstPort = srcPort,
            seqNum = remoteSeq,
            ackNum = localSeq + 1,
            flags = 0x12,
            payload = ByteArray(0)
        )
        remoteSeq += 1L
        localSeq += 1L
        writeTunSafely(pkt)
    }

    @Synchronized
    private fun sendTcpDataToTun(payload: ByteArray, psh: Boolean) {
        if (!active.get()) return
        val flags = if (psh) 0x18 else 0x10
        val pkt = PacketCodec.buildTcpPacket(
            srcIp = dstIp,
            dstIp = srcIp,
            srcPort = dstPort,
            dstPort = srcPort,
            seqNum = remoteSeq,
            ackNum = localSeq,
            flags = flags,
            payload = payload
        )
        writeTunSafely(pkt)
    }

    private fun writeTunSafely(pkt: ByteArray) {
        try {
            synchronized(tunOut) {
                tunOut.write(pkt)
            }
        } catch (_: Exception) {
        }
    }

    fun close() {
        if (!active.getAndSet(false)) return
        try {
            upstreamSocket?.close()
        } catch (_: Exception) {
        }
        onClose(sessionKey)
    }
}

private object PacketCodec {

    fun buildUdpPacket(
        srcIp: ByteArray,
        dstIp: ByteArray,
        srcPort: Int,
        dstPort: Int,
        payload: ByteArray,
        payloadLen: Int
    ): ByteArray {
        val udpLen = 8 + payloadLen
        val totalLen = 20 + udpLen
        val pkt = ByteArray(totalLen)

        pkt[0] = 0x45.toByte()
        pkt[1] = 0x00.toByte()
        pkt[2] = ((totalLen ushr 8) and 0xFF).toByte()
        pkt[3] = (totalLen and 0xFF).toByte()
        pkt[4] = 0x21.toByte()
        pkt[5] = 0x43.toByte()
        pkt[6] = 0x40.toByte()
        pkt[7] = 0x00.toByte()
        pkt[8] = 64.toByte()
        pkt[9] = 17.toByte()
        System.arraycopy(srcIp, 0, pkt, 12, 4)
        System.arraycopy(dstIp, 0, pkt, 16, 4)
        writeIpChecksum(pkt)

        val uOff = 20
        pkt[uOff] = ((srcPort ushr 8) and 0xFF).toByte()
        pkt[uOff + 1] = (srcPort and 0xFF).toByte()
        pkt[uOff + 2] = ((dstPort ushr 8) and 0xFF).toByte()
        pkt[uOff + 3] = (dstPort and 0xFF).toByte()
        pkt[uOff + 4] = ((udpLen ushr 8) and 0xFF).toByte()
        pkt[uOff + 5] = (udpLen and 0xFF).toByte()
        pkt[uOff + 6] = 0x00.toByte()
        pkt[uOff + 7] = 0x00.toByte()

        System.arraycopy(payload, 0, pkt, 28, payloadLen)
        return pkt
    }

    fun buildTcpPacket(
        srcIp: ByteArray,
        dstIp: ByteArray,
        srcPort: Int,
        dstPort: Int,
        seqNum: Long,
        ackNum: Long,
        flags: Int,
        payload: ByteArray
    ): ByteArray {
        val tcpHeaderLen = 20
        val totalLen = 20 + tcpHeaderLen + payload.size
        val pkt = ByteArray(totalLen)

        pkt[0] = 0x45.toByte()
        pkt[1] = 0x00.toByte()
        pkt[2] = ((totalLen ushr 8) and 0xFF).toByte()
        pkt[3] = (totalLen and 0xFF).toByte()
        pkt[4] = 0x34.toByte()
        pkt[5] = 0x56.toByte()
        pkt[6] = 0x40.toByte()
        pkt[7] = 0x00.toByte()
        pkt[8] = 64.toByte()
        pkt[9] = 6.toByte()
        System.arraycopy(srcIp, 0, pkt, 12, 4)
        System.arraycopy(dstIp, 0, pkt, 16, 4)
        writeIpChecksum(pkt)

        val tOff = 20
        pkt[tOff] = ((srcPort ushr 8) and 0xFF).toByte()
        pkt[tOff + 1] = (srcPort and 0xFF).toByte()
        pkt[tOff + 2] = ((dstPort ushr 8) and 0xFF).toByte()
        pkt[tOff + 3] = (dstPort and 0xFF).toByte()

        val seqBuf = ByteBuffer.allocate(4).putInt(seqNum.toInt()).array()
        val ackBuf = ByteBuffer.allocate(4).putInt(ackNum.toInt()).array()
        System.arraycopy(seqBuf, 0, pkt, tOff + 4, 4)
        System.arraycopy(ackBuf, 0, pkt, tOff + 8, 4)

        pkt[tOff + 12] = 0x50.toByte()
        pkt[tOff + 13] = (flags and 0xFF).toByte()
        pkt[tOff + 14] = 0xFF.toByte()
        pkt[tOff + 15] = 0xFF.toByte()
        pkt[tOff + 16] = 0x00.toByte()
        pkt[tOff + 17] = 0x00.toByte()
        pkt[tOff + 18] = 0x00.toByte()
        pkt[tOff + 19] = 0x00.toByte()

        if (payload.isNotEmpty()) {
            System.arraycopy(payload, 0, pkt, 40, payload.size)
        }

        val tcpSum = computeTcpChecksum(srcIp, dstIp, pkt, tOff, tcpHeaderLen + payload.size)
        pkt[tOff + 16] = ((tcpSum ushr 8) and 0xFF).toByte()
        pkt[tOff + 17] = (tcpSum and 0xFF).toByte()
        return pkt
    }

    private fun writeIpChecksum(pkt: ByteArray) {
        pkt[10] = 0x00
        pkt[11] = 0x00
        val sum = checksumWords(pkt, 0, 20)
        pkt[10] = ((sum ushr 8) and 0xFF).toByte()
        pkt[11] = (sum and 0xFF).toByte()
    }

    private fun computeTcpChecksum(
        srcIp: ByteArray,
        dstIp: ByteArray,
        pkt: ByteArray,
        tcpOffset: Int,
        tcpLength: Int
    ): Int {
        var sum = 0L
        for (i in 0 until 4 step 2) {
            sum += (((srcIp[i].toInt() and 0xFF) shl 8) or (srcIp[i + 1].toInt() and 0xFF)).toLong()
            sum += (((dstIp[i].toInt() and 0xFF) shl 8) or (dstIp[i + 1].toInt() and 0xFF)).toLong()
        }
        sum += 6L
        sum += tcpLength.toLong()

        var i = tcpOffset
        val end = tcpOffset + tcpLength
        while (i + 1 < end) {
            sum += (((pkt[i].toInt() and 0xFF) shl 8) or (pkt[i + 1].toInt() and 0xFF)).toLong()
            i += 2
        }
        if (i < end) {
            sum += ((pkt[i].toInt() and 0xFF) shl 8).toLong()
        }
        while ((sum ushr 16) != 0L) {
            sum = (sum and 0xFFFFL) + (sum ushr 16)
        }
        return (sum.inv() and 0xFFFFL).toInt()
    }

    private fun checksumWords(data: ByteArray, offset: Int, len: Int): Int {
        var sum = 0L
        var i = offset
        val end = offset + len
        while (i + 1 < end) {
            sum += (((data[i].toInt() and 0xFF) shl 8) or (data[i + 1].toInt() and 0xFF)).toLong()
            i += 2
        }
        if (i < end) {
            sum += ((data[i].toInt() and 0xFF) shl 8).toLong()
        }
        while ((sum ushr 16) != 0L) {
            sum = (sum and 0xFFFFL) + (sum ushr 16)
        }
        return (sum.inv() and 0xFFFFL).toInt()
    }
}

class ActivePacketEngine(
    private val vpnService: VpnService,
    private val upstreamHost: String,
    private val upstreamPort: Int,
    private val dnsServer: String = VpnConfig.DNS_PRIMARY
) {
    private val running = AtomicBoolean(false)
    private val tcpSessions = ConcurrentHashMap<String, TcpRelaySession>()
    private val activeStreamCount = AtomicInteger(0)

    @Volatile
    private var readerThread: Thread? = null
    @Volatile
    private var inputStream: FileInputStream? = null
    @Volatile
    private var outputStream: FileOutputStream? = null

    fun activeStreams(): Int = activeStreamCount.get()

    fun start(fd: FileDescriptor) {
        if (running.getAndSet(true)) return
        val inStream = FileInputStream(fd)
        val outStream = FileOutputStream(fd)
        inputStream = inStream
        outputStream = outStream

        readerThread = Thread({
            val buf = ByteArray(VpnConfig.TUN_MTU + 128)
            while (running.get()) {
                try {
                    val len = inStream.read(buf)
                    if (len <= 0) {
                        Thread.sleep(10)
                        continue
                    }
                    dispatchIpPacket(buf, len, outStream)
                } catch (_: InterruptedException) {
                    break
                } catch (_: Exception) {
                    if (!running.get()) break
                }
            }
        }, "ArashVpnPacketLoop").apply {
            isDaemon = true
            start()
        }
    }

    private fun dispatchIpPacket(buf: ByteArray, length: Int, tunOut: FileOutputStream) {
        if (length < 20) return
        val version = (buf[0].toInt() ushr 4) and 0x0F
        if (version != 4) return

        val ihl = (buf[0].toInt() and 0x0F) * 4
        if (length < ihl) return

        val protocol = buf[9].toInt() and 0xFF
        val srcIp = ByteArray(4).apply { System.arraycopy(buf, 12, this, 0, 4) }
        val dstIp = ByteArray(4).apply { System.arraycopy(buf, 16, this, 0, 4) }
        val dstHost = InetAddress.getByAddress(dstIp).hostAddress ?: return

        when (protocol) {
            17 -> handleUdp(buf, ihl, length, srcIp, dstIp, dstHost, tunOut)
            6 -> handleTcp(buf, ihl, length, srcIp, dstIp, tunOut)
        }
    }

    private fun handleUdp(
        buf: ByteArray,
        ihl: Int,
        length: Int,
        srcIp: ByteArray,
        dstIp: ByteArray,
        dstHost: String,
        tunOut: FileOutputStream
    ) {
        if (length < ihl + 8) return
        val srcPort = ((buf[ihl].toInt() and 0xFF) shl 8) or (buf[ihl + 1].toInt() and 0xFF)
        val dstPort = ((buf[ihl + 2].toInt() and 0xFF) shl 8) or (buf[ihl + 3].toInt() and 0xFF)
        val udpLen = ((buf[ihl + 4].toInt() and 0xFF) shl 8) or (buf[ihl + 5].toInt() and 0xFF)
        val payloadOffset = ihl + 8
        val payloadLen = minOf(udpLen - 8, length - payloadOffset)
        if (payloadLen <= 0 || payloadOffset + payloadLen > length) return

        Thread({
            var socket: DatagramSocket? = null
            try {
                socket = DatagramSocket()
                vpnService.protect(socket)
                socket.soTimeout = 2500
                val targetAddr = if (dstPort == 53) {
                    InetAddress.getByName(dnsServer)
                } else {
                    InetAddress.getByName(dstHost)
                }
                socket.send(DatagramPacket(buf, payloadOffset, payloadLen, targetAddr, dstPort))

                val recvBuf = ByteArray(1500)
                val resp = DatagramPacket(recvBuf, recvBuf.size)
                socket.receive(resp)
                if (resp.length > 0 && running.get()) {
                    val reply = PacketCodec.buildUdpPacket(
                        srcIp = dstIp,
                        dstIp = srcIp,
                        srcPort = dstPort,
                        dstPort = srcPort,
                        payload = recvBuf,
                        payloadLen = resp.length
                    )
                    synchronized(tunOut) {
                        tunOut.write(reply)
                    }
                }
            } catch (_: Exception) {
            } finally {
                try {
                    socket?.close()
                } catch (_: Exception) {
                }
            }
        }, "ArashUdpRelay").apply {
            isDaemon = true
            start()
        }
    }

    private fun handleTcp(
        buf: ByteArray,
        ihl: Int,
        length: Int,
        srcIp: ByteArray,
        dstIp: ByteArray,
        tunOut: FileOutputStream
    ) {
        if (length < ihl + 20) return
        val srcPort = ((buf[ihl].toInt() and 0xFF) shl 8) or (buf[ihl + 1].toInt() and 0xFF)
        val dstPort = ((buf[ihl + 2].toInt() and 0xFF) shl 8) or (buf[ihl + 3].toInt() and 0xFF)
        val tcpHeaderLen = ((buf[ihl + 12].toInt() ushr 4) and 0x0F) * 4
        val flags = buf[ihl + 13].toInt() and 0xFF
        val syn = (flags and 0x02) != 0
        val finOrRst = (flags and 0x05) != 0

        val payloadOffset = ihl + tcpHeaderLen
        val payloadLen = length - payloadOffset
        val payload = if (payloadLen > 0 && payloadOffset + payloadLen <= length) {
            buf.copyOfRange(payloadOffset, payloadOffset + payloadLen)
        } else {
            ByteArray(0)
        }

        val key = "${srcIp.joinToString(".")}:$srcPort->${dstIp.joinToString(".")}:$dstPort"

        if (finOrRst) {
            tcpSessions.remove(key)?.close()
            return
        }

        val existing = tcpSessions[key]
        if (existing != null) {
            if (payload.isNotEmpty()) {
                existing.writePayload(payload)
            }
            return
        }

        if (syn || payload.isNotEmpty()) {
            activeStreamCount.incrementAndGet()
            val session = TcpRelaySession(
                vpnService = vpnService,
                tunOut = tunOut,
                srcIp = srcIp,
                dstIp = dstIp,
                srcPort = srcPort,
                dstPort = dstPort,
                upstreamHost = upstreamHost,
                upstreamPort = upstreamPort,
                sessionKey = key
            ) { removedKey ->
                tcpSessions.remove(removedKey)
                activeStreamCount.decrementAndGet()
            }
            tcpSessions[key] = session
            session.openAndSend(payload)
        }
    }

    fun stop() {
        running.set(false)
        readerThread?.interrupt()
        readerThread = null
        val sessions = tcpSessions.values.toList()
        tcpSessions.clear()
        sessions.forEach { it.close() }
        activeStreamCount.set(0)
        try {
            inputStream?.close()
        } catch (_: Exception) {
        }
        try {
            outputStream?.close()
        } catch (_: Exception) {
        }
        inputStream = null
        outputStream = null
    }
}
