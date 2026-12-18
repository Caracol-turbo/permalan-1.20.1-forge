/*
 * Kotlin port of KCP - A Better ARQ Protocol Implementation
 *
 * Original C implementation (ikcp.h / ikcp.c):
 * Copyright (c) 2017 Lin Wei / skywind3000
 *
 * Permission is hereby granted, free of charge, to any person obtaining a copy
 * of this software and associated documentation files (the "Software"), to deal
 * in the Software without restriction, including without limitation the rights
 * to use, copy, modify, merge, publish, distribute, sublicense, and/or sell
 * copies of the Software, and to permit persons to whom the Software is
 * furnished to do so, subject to the following conditions:
 *
 * The above copyright notice and this permission notice shall be included in all
 * copies or substantial portions of the Software.
 *
 * THE SOFTWARE IS PROVIDED "AS IS", WITHOUT WARRANTY OF ANY KIND, EXPRESS OR
 * IMPLIED, INCLUDING BUT NOT LIMITED TO THE WARRANTIES OF MERCHANTABILITY,
 * FITNESS FOR A PARTICULAR PURPOSE AND NONINFRINGEMENT. IN NO EVENT SHALL THE
 * AUTHORS OR COPYRIGHT HOLDERS BE LIABLE FOR ANY CLAIM, DAMAGES OR OTHER
 * LIABILITY, WHETHER IN AN ACTION OF CONTRACT, TORT OR OTHERWISE, ARISING FROM,
 * OUT OF OR IN CONNECTION WITH THE SOFTWARE OR THE USE OR OTHER DEALINGS IN THE
 * SOFTWARE.
 */

package dev.permalan.p2p

import java.util.LinkedList
import kotlin.math.max
import kotlin.math.min

/**
 * Faithful Kotlin port of skywind3000's KCP reliable-UDP ARQ protocol (`ikcp.c` / `ikcp.h`).
 *
 * **Not thread-safe.** Callers must synchronize all access to a [Kcp] instance externally
 * (including [send], [recv], [input], [update], [check], [flush], and configuration methods).
 *
 * @param conv Conversation ID (unsigned 32-bit value, masked to `0xFFFFFFFFL`). Both peers must use the same `conv`.
 * @param output Callback invoked with each UDP-ready datagram `(bytes, length)` produced by [flush].
 */
class Kcp(
    conv: Long,
    private var output: (ByteArray, Int) -> Unit,
) {
    constructor(conv: Long) : this(conv, { _, _ -> })

    /** Unsigned 32-bit conversation identifier. */
    val conv: Long = conv and U32_MASK

    var mtu: Int = IKCP_MTU_DEF
        private set
    var mss: Int = mtu - IKCP_OVERHEAD
        private set

    /** Connection state: `0` when healthy, `-1` when dead-link threshold is exceeded. */
    var state: Int = 0
        private set

    /** Stream mode (`false` = message mode with fragmentation; `true` = byte-stream mode). */
    var stream: Boolean = false

    /** Number of packets allowed to be retransmitted before flagging dead link. */
    var deadLink: Int = IKCP_DEADLINK

    /** Smoothed round-trip time in milliseconds, or `0` before the first ACK sample. */
    val srtt: Int
        get() = rxSrtt

    private var sndUna: Long = 0L
    private var sndNxt: Long = 0L
    private var rcvNxt: Long = 0L

    private var tsProbe: Long = 0L
    private var probeWait: Int = 0

    private var sndWnd: Int = IKCP_WND_SND
    private var rcvWnd: Int = IKCP_WND_RCV
    private var rmtWnd: Int = IKCP_WND_RCV
    private var cwnd: Int = 0
    private var incr: Int = 0
    private var probe: Int = 0

    private var current: Long = 0L
    private var interval: Int = IKCP_INTERVAL
    private var tsFlush: Long = IKCP_INTERVAL.toLong()
    private var updated: Boolean = false

    private var xmit: Int = 0
    private var nodelay: Int = 0
    private var rxRttval: Int = 0
    private var rxSrtt: Int = 0
    private var rxRto: Int = IKCP_RTO_DEF
    private var rxMinrto: Int = IKCP_RTO_MIN

    private var ssthresh: Int = IKCP_THRESH_INIT
    private var fastresend: Int = 0
    private var fastlimit: Int = IKCP_FASTACK_LIMIT
    private var nocwnd: Int = 0

    private val sndQueue = ArrayDeque<Segment>()
    private val rcvQueue = ArrayDeque<Segment>()
    private val sndBuf = LinkedList<Segment>()
    private val rcvBuf = LinkedList<Segment>()

    private var ackSn = LongArray(16)
    private var ackTs = LongArray(16)
    private var ackCount: Int = 0

    private var buffer = ByteArray((mtu + IKCP_OVERHEAD) * 3)

    private class Segment(
        var conv: Long = 0L,
        var cmd: Int = 0,
        var frg: Int = 0,
        var wnd: Int = 0,
        var ts: Long = 0L,
        var sn: Long = 0L,
        var una: Long = 0L,
        var resendts: Long = 0L,
        var rto: Int = 0,
        var fastack: Int = 0,
        var xmit: Int = 0,
        var data: ByteArray = EMPTY_BYTES,
    )

    /** Sets the packet output callback taking `(bytes, length)`. */
    fun setOutput(output: (ByteArray, Int) -> Unit) {
        this.output = output
    }

    /** Sets the packet output callback taking a single exact-sized `ByteArray`. */
    fun setOutput(output: (ByteArray) -> Unit) {
        this.output = { bytes, _ -> output(bytes) }
    }

    /**
     * Checks the byte size of the next complete message in the receive queue.
     *
     * @return the message length in bytes, or `-1` if no complete message is ready.
     */
    fun peekSize(): Int {
        if (rcvQueue.isEmpty()) return -1
        val head = rcvQueue.first()
        if (head.frg == 0) return head.data.size
        if (rcvQueue.size < head.frg + 1) return -1

        var length = 0
        for (seg in rcvQueue) {
            length += seg.data.size
            if (seg.frg == 0) break
        }
        return length
    }

    /**
     * Receives the next complete message from the receive queue, or `null` if none is available.
     */
    fun recv(): ByteArray? {
        if (rcvQueue.isEmpty()) return null
        val peekSize = peekSize()
        if (peekSize < 0) return null

        val recover = rcvQueue.size >= rcvWnd
        val result = ByteArray(peekSize)
        var offset = 0

        while (rcvQueue.isNotEmpty()) {
            val seg = rcvQueue.removeFirst()
            if (seg.data.isNotEmpty()) {
                System.arraycopy(seg.data, 0, result, offset, seg.data.size)
                offset += seg.data.size
            }
            if (seg.frg == 0) break
        }

        drainRcvBufToQueue()

        // Tell remote peer our window opened up if we were previously full
        if (rcvQueue.size < rcvWnd && recover) {
            probe = probe or IKCP_ASK_TELL
        }

        return result
    }

    /**
     * Enqueues [data] for transmission.
     *
     * @return number of bytes queued (`>= 0`), or `< 0` on error (e.g. too many fragments for [rcvWnd]).
     */
    fun send(data: ByteArray): Int = send(data, 0, data.size)

    /**
     * Enqueues `length` bytes from [data] starting at [offset] for transmission.
     *
     * @return number of bytes queued (`>= 0`), or `< 0` on error.
     */
    fun send(data: ByteArray, offset: Int, length: Int): Int {
        if (length < 0 || offset < 0 || offset + length > data.size) return -1
        var pos = offset
        var remaining = length
        var sent = 0

        if (stream) {
            if (sndQueue.isNotEmpty()) {
                val old = sndQueue.last()
                if (old.data.size < mss) {
                    val capacity = mss - old.data.size
                    val extend = min(remaining, capacity)
                    if (extend > 0) {
                        val merged = ByteArray(old.data.size + extend)
                        System.arraycopy(old.data, 0, merged, 0, old.data.size)
                        System.arraycopy(data, pos, merged, old.data.size, extend)
                        old.data = merged
                        old.frg = 0
                        pos += extend
                        remaining -= extend
                        sent += extend
                    }
                    if (remaining <= 0) return sent
                }
            }
        }

        val count = if (remaining <= mss) 1 else (remaining + mss - 1) / mss
        if (count >= rcvWnd || (!stream && count > 256)) {
            if (stream && sent > 0) return sent
            return -1
        }

        val effectiveCount = if (count == 0) 1 else count
        for (i in 0 until effectiveCount) {
            val size = min(remaining, mss)
            val payload = if (size > 0) data.copyOfRange(pos, pos + size) else EMPTY_BYTES
            val seg = Segment(
                frg = if (stream) 0 else effectiveCount - i - 1,
                data = payload,
            )
            sndQueue.addLast(seg)
            pos += size
            remaining -= size
            sent += size
        }

        return sent
    }

    /**
     * Processes a lower-layer incoming packet.
     *
     * @return `0` on success, or `< 0` if malformed or `conv` mismatches.
     */
    fun input(data: ByteArray, size: Int = data.size): Int {
        if (size < IKCP_OVERHEAD || size > data.size) return -1

        val prevUna = sndUna
        var maxAck = 0L
        var latestTs = 0L
        var flag = 0
        var offset = 0

        while (size - offset >= IKCP_OVERHEAD) {
            val segConv = readU32LE(data, offset)
            if (segConv != conv) return -1

            val cmd = data[offset + 4].toInt() and 0xFF
            val frg = data[offset + 5].toInt() and 0xFF
            val wnd = readU16LE(data, offset + 6)
            val ts = readU32LE(data, offset + 8)
            val sn = readU32LE(data, offset + 12)
            val una = readU32LE(data, offset + 16)
            val len = readU32LE(data, offset + 20)
            offset += IKCP_OVERHEAD

            if (len > (size - offset).toLong()) return -2
            if (cmd != IKCP_CMD_PUSH && cmd != IKCP_CMD_ACK &&
                cmd != IKCP_CMD_WASK && cmd != IKCP_CMD_WINS
            ) {
                return -3
            }

            rmtWnd = wnd
            parseUna(una)
            shrinkBuf()

            when (cmd) {
                IKCP_CMD_ACK -> {
                    val rtt = timediff(current, ts)
                    if (rtt >= 0) {
                        updateAck(rtt)
                    }
                    parseAck(sn)
                    shrinkBuf()
                    if (flag == 0) {
                        flag = 1
                        maxAck = sn
                        latestTs = ts
                    } else if (timediff(sn, maxAck) > 0) {
                        maxAck = sn
                        latestTs = ts
                    }
                }

                IKCP_CMD_PUSH -> {
                    val dataLen = len.toInt()
                    if (timediff(sn, (rcvNxt + rcvWnd) and U32_MASK) < 0) {
                        ackPush(sn, ts)
                        if (timediff(sn, rcvNxt) >= 0) {
                            val payload = if (dataLen > 0) {
                                data.copyOfRange(offset, offset + dataLen)
                            } else {
                                EMPTY_BYTES
                            }
                            val seg = Segment(
                                conv = segConv,
                                cmd = cmd,
                                frg = frg,
                                wnd = wnd,
                                ts = ts,
                                sn = sn,
                                una = una,
                                data = payload,
                            )
                            parseData(seg)
                        }
                    }
                }

                IKCP_CMD_WASK -> {
                    probe = probe or IKCP_ASK_TELL
                }

                IKCP_CMD_WINS -> {
                    // Remote window already captured above.
                }
            }

            offset += len.toInt()
        }

        if (flag != 0) {
            parseFastack(maxAck, latestTs)
        }

        if (timediff(sndUna, prevUna) > 0) {
            if (cwnd < rmtWnd) {
                if (cwnd < ssthresh) {
                    cwnd++
                    incr += mss
                } else {
                    if (incr < mss) incr = mss
                    incr += (mss * mss) / incr + (mss / 16)
                    if ((cwnd + 1) * mss <= incr) {
                        val denom = if (mss > 0) mss else 1
                        cwnd = (incr + mss - 1) / denom
                    }
                }
                if (cwnd > rmtWnd) {
                    cwnd = rmtWnd
                    incr = rmtWnd * mss
                }
            }
        }

        return 0
    }

    /**
     * Advances KCP's internal clock to [currentMs] and flushes packets when due.
     */
    fun update(currentMs: Long) {
        current = currentMs and U32_MASK
        if (!updated) {
            updated = true
            tsFlush = current
        }

        var slap = timediff(current, tsFlush)
        if (slap >= 10000 || slap < -10000) {
            tsFlush = current
            slap = 0
        }

        if (slap >= 0) {
            tsFlush = (tsFlush + interval) and U32_MASK
            if (timediff(current, tsFlush) >= 0) {
                tsFlush = (current + interval) and U32_MASK
            }
            flush()
        }
    }

    /**
     * Returns the next timestamp (in the same clock unit as [currentMs]) when [update] should be called.
     */
    fun check(currentMs: Long): Long {
        if (!updated) return currentMs

        val cur = currentMs and U32_MASK
        var flushTs = tsFlush
        if (timediff(cur, flushTs) >= 10000 || timediff(cur, flushTs) < -10000) {
            flushTs = cur
        }
        if (timediff(cur, flushTs) >= 0) return currentMs

        val tmFlush = timediff(flushTs, cur)
        var tmPacket = Int.MAX_VALUE
        for (seg in sndBuf) {
            val diff = timediff(seg.resendts, cur)
            if (diff <= 0) return currentMs
            if (diff < tmPacket) tmPacket = diff
        }

        var minimal = min(tmPacket, tmFlush)
        if (minimal >= interval) minimal = interval
        if (minimal < 0) minimal = 0
        return currentMs + minimal
    }

    /**
     * Flushes pending ACKs, window probes, and data segments immediately.
     */
    fun flush() {
        if (!updated) return

        val cur = current
        val wnd = wndUnused()
        val template = Segment(
            conv = conv,
            cmd = IKCP_CMD_ACK,
            frg = 0,
            wnd = wnd,
            ts = 0L,
            sn = 0L,
            una = rcvNxt,
        )

        var ptr = 0

        fun flushBufferIfNeeded(needed: Int) {
            if (ptr + needed > mtu && ptr > 0) {
                output(buffer.copyOf(ptr), ptr)
                ptr = 0
            }
            if (ptr + needed > buffer.size) {
                buffer = buffer.copyOf(max(buffer.size * 2, ptr + needed))
            }
        }

        // 1. Flush pending ACKs
        for (i in 0 until ackCount) {
            flushBufferIfNeeded(IKCP_OVERHEAD)
            template.sn = ackSn[i]
            template.ts = ackTs[i]
            ptr = encodeSeg(buffer, ptr, template)
        }
        ackCount = 0

        // 2. Probe remote window if zero
        if (rmtWnd == 0) {
            if (probeWait == 0) {
                probeWait = IKCP_PROBE_INIT
                tsProbe = (cur + probeWait) and U32_MASK
            } else if (timediff(cur, tsProbe) >= 0) {
                if (probeWait < IKCP_PROBE_INIT) {
                    probeWait = IKCP_PROBE_INIT
                }
                probeWait += probeWait / 2
                if (probeWait > IKCP_PROBE_LIMIT) {
                    probeWait = IKCP_PROBE_LIMIT
                }
                tsProbe = (cur + probeWait) and U32_MASK
                probe = probe or IKCP_ASK_SEND
            }
        } else {
            tsProbe = 0L
            probeWait = 0
        }

        // 3. Flush window probe commands
        if ((probe and IKCP_ASK_SEND) != 0) {
            template.cmd = IKCP_CMD_WASK
            flushBufferIfNeeded(IKCP_OVERHEAD)
            ptr = encodeSeg(buffer, ptr, template)
        }
        if ((probe and IKCP_ASK_TELL) != 0) {
            template.cmd = IKCP_CMD_WINS
            flushBufferIfNeeded(IKCP_OVERHEAD)
            ptr = encodeSeg(buffer, ptr, template)
        }
        probe = 0

        // 4. Calculate effective send window and move from sndQueue to sndBuf
        var cwndLimit = min(sndWnd, rmtWnd)
        if (nocwnd == 0) {
            cwndLimit = min(cwnd, cwndLimit)
        }

        while (timediff(sndNxt, (sndUna + cwndLimit) and U32_MASK) < 0 && sndQueue.isNotEmpty()) {
            val newSeg = sndQueue.removeFirst()
            newSeg.conv = conv
            newSeg.cmd = IKCP_CMD_PUSH
            newSeg.wnd = wnd
            newSeg.ts = cur
            newSeg.sn = sndNxt
            sndNxt = (sndNxt + 1) and U32_MASK
            newSeg.una = rcvNxt
            newSeg.resendts = cur
            newSeg.rto = rxRto
            newSeg.fastack = 0
            newSeg.xmit = 0
            sndBuf.add(newSeg)
        }

        // 5. Flush data segments
        val resent = if (fastresend > 0) fastresend else Int.MAX_VALUE
        val rtomin = if (nodelay == 0) (rxRto shr 3) else 0
        var change = 0
        var lost = 0

        for (seg in sndBuf) {
            var needSend = false
            if (seg.xmit == 0) {
                needSend = true
                seg.xmit++
                seg.rto = rxRto
                seg.resendts = (cur + seg.rto + rtomin) and U32_MASK
            } else if (timediff(cur, seg.resendts) >= 0) {
                needSend = true
                seg.xmit++
                xmit++
                if (nodelay == 0) {
                    seg.rto += max(seg.rto, rxRto)
                } else {
                    val step = if (nodelay < 2) seg.rto else rxRto
                    seg.rto += step / 2
                }
                seg.resendts = (cur + seg.rto) and U32_MASK
                lost = 1
            } else if (seg.fastack >= resent) {
                if (seg.xmit <= fastlimit || fastlimit <= 0) {
                    needSend = true
                    seg.xmit++
                    seg.fastack = 0
                    seg.resendts = (cur + seg.rto) and U32_MASK
                    change++
                }
            }

            if (needSend) {
                seg.ts = cur
                seg.wnd = wnd
                seg.una = rcvNxt

                val need = IKCP_OVERHEAD + seg.data.size
                flushBufferIfNeeded(need)
                ptr = encodeSeg(buffer, ptr, seg)
                if (seg.data.isNotEmpty()) {
                    System.arraycopy(seg.data, 0, buffer, ptr, seg.data.size)
                    ptr += seg.data.size
                }
                if (seg.xmit >= deadLink) {
                    state = -1
                }
            }
        }

        // 6. Flush remaining bytes
        if (ptr > 0) {
            output(buffer.copyOf(ptr), ptr)
        }

        // 7. Update congestion window & slow-start threshold
        if (change != 0) {
            val inflight = timediff(sndNxt, sndUna)
            ssthresh = inflight / 2
            if (ssthresh < IKCP_THRESH_MIN) ssthresh = IKCP_THRESH_MIN
            cwnd = ssthresh + resent
            incr = cwnd * mss
        }

        if (lost != 0) {
            ssthresh = cwndLimit / 2
            if (ssthresh < IKCP_THRESH_MIN) ssthresh = IKCP_THRESH_MIN
            cwnd = 1
            incr = mss
        }

        if (cwnd < 1) {
            cwnd = 1
            incr = mss
        }
    }

    /**
     * Configures nodelay parameters.
     *
     * @param nodelay `0` = normal, `1` = nodelay (`minRto = 30`), `2` = faster RTO backoff.
     * @param interval internal update interval in ms (`10..5000`).
     * @param resend fast-resend trigger threshold (`0` = disabled).
     * @param nc `0` = normal congestion control, `1` = disable congestion window throttling.
     */
    fun nodelay(nodelay: Int = 0, interval: Int = 100, resend: Int = 0, nc: Int = 0): Int {
        if (nodelay >= 0) {
            this.nodelay = nodelay
            rxMinrto = if (nodelay != 0) IKCP_RTO_NDL else IKCP_RTO_MIN
        }
        if (interval >= 0) {
            this.interval = interval.coerceIn(10, 5000)
        }
        if (resend >= 0) {
            this.fastresend = resend
        }
        if (nc >= 0) {
            this.nocwnd = nc
        }
        return 0
    }

    /**
     * Sets maximum send and receive window sizes in segments.
     */
    fun wndsize(sndwnd: Int, rcvwnd: Int): Int {
        if (sndwnd > 0) sndWnd = sndwnd
        if (rcvwnd > 0) rcvWnd = max(rcvwnd, IKCP_WND_RCV)
        return 0
    }

    /**
     * Changes the Maximum Transmission Unit (default 1200).
     *
     * @return `0` on success, `-1` if [mtu] is invalid.
     */
    fun setMtu(mtu: Int): Int {
        if (mtu < 50 || mtu < IKCP_OVERHEAD) return -1
        this.mtu = mtu
        this.mss = mtu - IKCP_OVERHEAD
        this.buffer = ByteArray((mtu + IKCP_OVERHEAD) * 3)
        return 0
    }

    /**
     * Returns total number of packets waiting in send buffer and send queue.
     */
    fun waitSnd(): Int = sndBuf.size + sndQueue.size

    private fun wndUnused(): Int = if (rcvQueue.size < rcvWnd) rcvWnd - rcvQueue.size else 0

    private fun updateAck(rtt: Int) {
        if (rxSrtt == 0) {
            rxSrtt = rtt
            rxRttval = rtt / 2
        } else {
            var delta = rtt - rxSrtt
            if (delta < 0) delta = -delta
            rxRttval = (3 * rxRttval + delta) / 4
            rxSrtt = (7 * rxSrtt + rtt) / 8
            if (rxSrtt < 1) rxSrtt = 1
        }
        val rto = rxSrtt + max(interval, 4 * rxRttval)
        rxRto = rto.coerceIn(rxMinrto, IKCP_RTO_MAX)
    }

    private fun shrinkBuf() {
        sndUna = if (sndBuf.isNotEmpty()) sndBuf.first().sn else sndNxt
    }

    private fun parseAck(sn: Long) {
        if (timediff(sn, sndUna) < 0 || timediff(sn, sndNxt) >= 0) return
        val iter = sndBuf.iterator()
        while (iter.hasNext()) {
            val seg = iter.next()
            if (seg.sn == sn) {
                iter.remove()
                break
            }
            if (timediff(sn, seg.sn) < 0) break
        }
    }

    private fun parseUna(una: Long) {
        val iter = sndBuf.iterator()
        while (iter.hasNext()) {
            val seg = iter.next()
            if (timediff(seg.sn, una) < 0) {
                iter.remove()
            } else {
                break
            }
        }
    }

    private fun parseFastack(sn: Long, @Suppress("UNUSED_PARAMETER") ts: Long) {
        if (timediff(sn, sndUna) < 0 || timediff(sn, sndNxt) >= 0) return
        for (seg in sndBuf) {
            if (timediff(seg.sn, sn) < 0) {
                seg.fastack++
            } else {
                break
            }
        }
    }

    private fun ackPush(sn: Long, ts: Long) {
        if (ackCount >= ackSn.size) {
            val newCap = ackSn.size * 2
            ackSn = ackSn.copyOf(newCap)
            ackTs = ackTs.copyOf(newCap)
        }
        ackSn[ackCount] = sn
        ackTs[ackCount] = ts
        ackCount++
    }

    private fun parseData(newSeg: Segment) {
        val sn = newSeg.sn
        if (timediff(sn, (rcvNxt + rcvWnd) and U32_MASK) >= 0 || timediff(sn, rcvNxt) < 0) {
            return
        }

        var repeat = false
        val iter = rcvBuf.listIterator(rcvBuf.size)
        while (iter.hasPrevious()) {
            val existing = iter.previous()
            if (existing.sn == sn) {
                repeat = true
                break
            }
            if (timediff(sn, existing.sn) > 0) {
                iter.next()
                iter.add(newSeg)
                drainRcvBufToQueue()
                return
            }
        }
        if (!repeat) {
            rcvBuf.addFirst(newSeg)
        }
        drainRcvBufToQueue()
    }

    private fun drainRcvBufToQueue() {
        while (rcvBuf.isNotEmpty()) {
            val seg = rcvBuf.first()
            if (seg.sn == rcvNxt && rcvQueue.size < rcvWnd) {
                rcvBuf.removeFirst()
                rcvQueue.addLast(seg)
                rcvNxt = (rcvNxt + 1) and U32_MASK
            } else {
                break
            }
        }
    }

    companion object {
        const val IKCP_RTO_NDL = 30
        const val IKCP_RTO_MIN = 100
        const val IKCP_RTO_DEF = 200
        const val IKCP_RTO_MAX = 60000

        const val IKCP_CMD_PUSH = 81
        const val IKCP_CMD_ACK = 82
        const val IKCP_CMD_WASK = 83
        const val IKCP_CMD_WINS = 84

        const val IKCP_ASK_SEND = 1
        const val IKCP_ASK_TELL = 2

        const val IKCP_WND_SND = 32
        const val IKCP_WND_RCV = 128
        const val IKCP_MTU_DEF = 1200
        const val IKCP_INTERVAL = 100
        const val IKCP_OVERHEAD = 24
        const val IKCP_DEADLINK = 20
        const val IKCP_THRESH_INIT = 2
        const val IKCP_THRESH_MIN = 2
        const val IKCP_PROBE_INIT = 7000
        const val IKCP_PROBE_LIMIT = 120000
        const val IKCP_FASTACK_LIMIT = 5

        private const val U32_MASK = 0xFFFF_FFFFL
        private val EMPTY_BYTES = ByteArray(0)

        /**
         * Creates a [Kcp] instance preconfigured with the P2P game profile:
         * `nodelay(1, 10, 2, 1)`, `wndsize(256, 256)`, `mtu = 1200`.
         */
        fun gameProfile(conv: Long, output: (ByteArray, Int) -> Unit): Kcp =
            Kcp(conv, output).apply {
                nodelay(1, 10, 2, 1)
                wndsize(256, 256)
            }

        private fun timediff(later: Long, earlier: Long): Int = later.toInt() - earlier.toInt()

        private fun encodeSeg(buf: ByteArray, offset: Int, seg: Segment): Int {
            writeU32LE(buf, offset, seg.conv)
            buf[offset + 4] = seg.cmd.toByte()
            buf[offset + 5] = seg.frg.toByte()
            writeU16LE(buf, offset + 6, seg.wnd)
            writeU32LE(buf, offset + 8, seg.ts)
            writeU32LE(buf, offset + 12, seg.sn)
            writeU32LE(buf, offset + 16, seg.una)
            writeU32LE(buf, offset + 20, seg.data.size.toLong())
            return offset + IKCP_OVERHEAD
        }

        private fun writeU16LE(buf: ByteArray, offset: Int, value: Int) {
            buf[offset] = (value and 0xFF).toByte()
            buf[offset + 1] = ((value ushr 8) and 0xFF).toByte()
        }

        private fun writeU32LE(buf: ByteArray, offset: Int, value: Long) {
            buf[offset] = (value and 0xFF).toByte()
            buf[offset + 1] = ((value ushr 8) and 0xFF).toByte()
            buf[offset + 2] = ((value ushr 16) and 0xFF).toByte()
            buf[offset + 3] = ((value ushr 24) and 0xFF).toByte()
        }

        private fun readU16LE(buf: ByteArray, offset: Int): Int =
            (buf[offset].toInt() and 0xFF) or
                ((buf[offset + 1].toInt() and 0xFF) shl 8)

        private fun readU32LE(buf: ByteArray, offset: Int): Long =
            (buf[offset].toLong() and 0xFFL) or
                ((buf[offset + 1].toLong() and 0xFFL) shl 8) or
                ((buf[offset + 2].toLong() and 0xFFL) shl 16) or
                ((buf[offset + 3].toLong() and 0xFFL) shl 24)
    }
}
