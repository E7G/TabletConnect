// TabletConnect contributors, 2026: adapted for the standalone public edition. See NOTICE.md.
package local.tabletshare

import android.os.ParcelFileDescriptor
import android.system.Os
import android.system.OsConstants
import android.system.StructPollfd
import android.util.Log
import java.net.DatagramSocket
import local.tabletshare.lyra.LyraChannel

/** Aggregate timings only. Never receives key codes, buttons or coordinates. */
internal class MouseTiming {
    private var count=0
    private var last=0L
    private var first=0L
    private var burst=0
    private var late=0
    private var stall=0
    private var guard=0L
    private var write=0L
    fun record(at:Long,start:Long,end:Long) {
        if(count==0)first=at
        else when(val gap=at-last){
            in 0L..2_000_000L->burst++
            in 20_000_000L..250_000_000L->{late++;if(gap>45_000_000L)stall++}
        }
        last=at
        count++
        guard+=start-at
        write+=end-start
        if(last-first>=2_000_000_000L)flush()
    }
    fun flush(){
        if(count>=12)Log.i("TabletKeys","MOTION n=$count ms=${(last-first)/1000000} burst=$burst gap20=$late gap45=$stall guardUs=${guard/count/1000} writeUs=${write/count/1000}")
        count=0;burst=0;late=0;stall=0;guard=0;write=0
    }
}

/** Android poll on duplicates of just this verified session's UDP sockets.
 * The channel alone owns reads, writes, authentication and the original FDs. */
internal class KeyboardWait : LyraChannel.InputWait {
    private class Port(val socket: DatagramSocket) {
        val file = checkNotNull(ParcelFileDescriptor.fromDatagramSocket(socket))
        val state = StructPollfd().also {
            it.fd = file.fileDescriptor
            it.events = OsConstants.POLLIN.toShort()
        }
        val single = arrayOf(state)
    }
    private val ports = ArrayList<Port>(3)
    private var all = emptyArray<StructPollfd>()
    private var fallback = false
    private fun port(socket: DatagramSocket): Port {
        for (i in ports.indices) if (ports[i].socket === socket) return ports[i]
        check(ports.size < 3)
        val port = Port(socket)
        ports.add(port)
        all = Array(ports.size) { ports[it].state }
        if (all.size >= 2) Log.i("TabletKeys","INPUT_POLL lanes="+all.size)
        return port
    }
    private fun readable(socket: DatagramSocket, wait: Boolean): Boolean {
        if (fallback || socket.isClosed) return true
        return try {
            val p = port(socket)
            // The first pass after migration may still be registering the lanes.
            val fds = if (wait) all else p.single
            for (fd in fds) fd.revents = 0
            Os.poll(fds, if (wait && all.size > 1) 12 else 0)
            // Propagate POLLERR/HUP through the normal receive/close path too.
            p.state.revents.toInt() != 0
        } catch (_: Exception) {
            Log.w("TabletKeys","INPUT_POLL_FALLBACK")
            close()
            true
        }
    }
    override fun ready(socket: DatagramSocket) = readable(socket, false)
    override fun parentReady(parent: DatagramSocket) = readable(parent, true)
    override fun close() {
        fallback = true
        for (p in ports) runCatching { p.file.close() }
        ports.clear()
        all = emptyArray()
    }
}
