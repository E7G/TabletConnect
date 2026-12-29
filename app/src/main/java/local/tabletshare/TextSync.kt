// TabletConnect contributors, 2026: adapted for the standalone public edition. See NOTICE.md.
package local.tabletshare

import android.content.ClipData
import android.content.ClipDescription
import android.content.ClipboardManager
import android.content.Context
import android.os.SystemClock
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.LifecycleResumeEffect
import local.tabletshare.lyra.ContinuityText
import local.tabletshare.lyra.FileReminder
import local.tabletshare.lyra.LyraChannel
import local.tabletshare.lyra.PcTextWindow
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap

/** A grant belongs to one visible device sheet and one authenticated channel. */
internal object TextSync {
    class Grant(val id: String,val channel: LyraChannel,val test: Boolean,val context: Context,
                val files:Boolean,val slot:FileReminder) {
        // Reject a stale confirmation as soon as a replacement reaches the
        // link thread, even if the main thread has not redrawn the list yet.
        @Volatile var newest:ContinuityText.Item?=null
        var notice by mutableStateOf<ContinuityText.Item?>(null)
        val deadline = SystemClock.elapsedRealtime() + 300000L
        val incoming=PcTextWindow.Foreground(test)
        val flush=Runnable { writeLatest(this) }
        var note by mutableStateOf(if(files)"在对端选中 1–7 个文件并复制，然后在这里勾选要接收的文件。所选合计最多 512 MiB，5 分钟内有效。" else if(test) "仅处理测试文字 · 发送时会覆盖本机和对端剪贴板" else "已开启 · 等待对端复制短文本")
    }
    val channels = ConcurrentHashMap<String,LyraChannel>()
    private var state by mutableStateOf<Grant?>(null)
    @Volatile private var active: Grant? = null
    var current: Grant?
        get()=state
        private set(value){
            active?.let { old ->
                old.incoming.close()
                main.removeCallbacks(old.flush)
            }
            active=value;state=value
        }
    private val publications = ContinuityText.Publications()
    private val main = android.os.Handler(android.os.Looper.getMainLooper())

    fun testing()=active?.test==true
    fun live(id: String, ch: LyraChannel?): Boolean {
        val g = active ?: return false
        return g.id == id && g.channel === ch && channels[id] === ch &&
            SystemClock.elapsedRealtime() < g.deadline
    }
    fun end(id: String) {
        val grant=current?.takeIf { it.id==id } ?: return
        synchronized(grant.slot) { if(current===grant)current=null }
    }
    // Capture at composition time, not when a possibly stale button is tapped.
    class FileChoice(val peer:local.tabletshare.lyra.LanDiscovery.Target) {
        private val route=PeerLinks.clipboardRoute(peer)
        private val channel=channels[peer.id]
        val hint=PeerLinks.reminders[peer.id]
        fun claim(context:Context):Grant? {
            if(PeerLinks.lanInbox!=null ||
                !local.tabletshare.lyra.FileReminder.matchesSelection(route,PeerLinks.clipboardRoute(peer),
                    channel,channels[peer.id],hint,PeerLinks.reminders[peer.id]))return null
            return start(context,peer.id,false,true,expectedHint=hint)
        }
    }
    fun start(context: Context,id: String,test: Boolean,files:Boolean=false,
              expectedHint:PeerLinks.Reminder?=null): Grant? {
        val ch = channels[id] ?: return null
        val target = PeerLinks.states[id]?.takeIf { it.online }?.target ?: return null
        if (test==files || current!=null || PeerLinks.pinned(target)==null) return null
        if (files && (PeerLinks.clipboardRoute(target)==null || ch.lanEndpoint()==null ||
                PeerLinks.receiving || PeerLinks.synergy!=null)) return null
        if(!context.transferUnlocked())return null
        val slot=PeerLinks.reminderSlot?.invoke(target,ch) ?: return null
        val grant=Grant(id,ch,test,context.applicationContext,files,slot)
        val hint=PeerLinks.reminders[id]?.takeIf { it.channel===ch }
        if(expectedHint!==(if(files)hint else null))return null
        // The worker owns the latest marker before the UI's next refresh. Transfer
        // ownership atomically, never silently claiming an unseen replacement.
        synchronized(slot){
            if(channels[id]!==ch || current!=null)return null
            if(files){
                val now=SystemClock.elapsedRealtime()
                if(hint==null){
                    if(slot.peek(now)!=null)return null
                }else{
                    if(hint.slot!==slot)return null
                    val entry=slot.take(hint.item,now) ?: return null
                    grant.newest=entry
                    grant.notice=entry
                    grant.note=if(entry.imageCode>=0)target.kind+"复制了图片 · 可复制到平板或保存原图"
                        else target.kind+"有 "+entry.files+" 个文件待确认 · 请先查看名称和大小"
                }
            }else slot.discard()
            current=grant
        }
        if(test)PcTextSync.stop()
        return grant
    }
    fun sameFileGrant(grant:Grant, notice:ContinuityText.Item) =
        active===grant && grant.files && grant.newest===notice && live(grant.id,grant.channel)
    // Serialize only the in-memory decision with start/end; never hold the
    // slot during Android service calls, network I/O or clipboard writes.
    fun dispatch(id:String,ch:LyraChannel?,slot:FileReminder,message:ByteArray,
                 unlocked:Boolean,watch:Boolean){
        synchronized(slot){
            if(!unlocked || ch==null || channels[id]!==ch){
                slot.enable(false)
                return
            }
            val g=active
            if(g!=null && g.slot===slot && live(id,ch))accept(g,message)
            else if(watch)slot.observe(message,SystemClock.elapsedRealtime())
            else slot.enable(false)
        }
    }
    private fun accept(g:Grant,message: ByteArray) {
        if(g.files){
            val next=ContinuityText.fileUpdate(message) ?: return
            g.newest=next
            main.post{
                if(current===g && g.newest===next && live(g.id,g.channel)){
                    g.notice=next
                    g.note=when(next.sequence){
                        -2 -> "对端只发布了文字，未收到文件通知"
                        -3 -> "请选择 1–7 个文件单独复制，不要混入文字"
                        -4 -> "文件提醒已失效，请在对端重新复制"
                        else -> if(next.imageCode>=0)"对端复制了图片 · 可复制到平板或保存原图"
                            else "对端复制了 "+next.files+" 个文件 · 可查看并选择接收"
                    }
                }
            }
            return
        }
        when(g.incoming.offer(message,SystemClock.elapsedRealtime())){
            PcTextWindow.Foreground.Offer.POST -> main.post(g.flush)
            PcTextWindow.Foreground.Offer.INVALID -> if(g.test) {
                val result = ContinuityText.testStatus(message)
                if(result.isNotEmpty())main.post {if(current===g)g.note=result}
            }
            else -> Unit
        }
    }
    private fun writeLatest(g:Grant){
        if(current!==g)return
        if(!live(g.id,g.channel)||!g.context.transferUnlocked()){
            end(g.id)
            return
        }
        // Do not let an offer replace a cancelled item between deciding
        // whether to reschedule and consuming the pending callback.
        val item=synchronized(g.incoming){
            val now=SystemClock.elapsedRealtime()
            val wait=g.incoming.delay(now)
            if(wait>0){
                main.postDelayed(g.flush,wait)
                return
            }
            g.incoming.take(now)
        }?:return
        val cm=g.context.getSystemService(ClipboardManager::class.java)
        g.note=runCatching {
            val incoming=ClipData.newPlainText("跨端智联",item.text)
            if(!g.test)incoming.description.extras=android.os.PersistableBundle().apply {
                putBoolean(ClipDescription.EXTRA_IS_SENSITIVE,true)
            }
            cm.setPrimaryClip(incoming)
            if(g.test) {
                val clip=cm.primaryClip
                if(clip?.description?.label=="跨端智联" && clip.getItemAt(0).text?.toString()==item.text)
                    "测试文字已写入并核对：" + item.text else "已写入，暂时无法核对"
            } else "已接收短文本，可在平板上粘贴"
        }.getOrDefault("写入失败，请让当前窗口保持前台")
    }
    // Outbound user-selected text is not a grant to listen for incoming clips.
    @Synchronized
    fun share(context: Context, id: String, channel: LyraChannel, text: String, sourceStamp:Long=0L): Boolean {
        if (!context.transferUnlocked() ||
            PeerLinks.states[id]?.online != true || channels[id] !== channel ||
            !ContinuityText.canShare(text)) return false
        return runCatching {
            // As on OS4, persist the sender counter before publishing. Never store the text or timestamp.
            val prefs=context.getSharedPreferences("clip_publication",Context.MODE_PRIVATE)
            val seq=publications.reserve(sourceStamp,SystemClock.elapsedRealtime(),prefs.getInt("last",-1)) {
                prefs.edit().putInt("last",it).apply()
            }
            if(seq<0 || !context.transferUnlocked() || channels[id]!==channel ||
                PeerLinks.states[id]?.online!=true)return false
            channel.send(ContinuityText.encode(seq,text))
        }.isSuccess
    }
    // A foreground tap only. No receive grant or timed session is required.
    fun sendOnce(context:Context,peer:local.tabletshare.lyra.LanDiscovery.Target,
                 route:local.tabletshare.lyra.PcSendRoute,channel:LyraChannel):String {
        if(current!=null || PeerLinks.clipboardRoute(peer)!==route || channels[peer.id]!==channel ||
            !context.transferUnlocked())return "请重新选择已连接设备"
        PcTextSync.discardPending()
        val clip=runCatching { context.getSystemService(ClipboardManager::class.java).primaryClip }.getOrNull()
        if(clip==null || clip.itemCount!=1 || !clip.description.hasMimeType("text/plain") ||
            clip.description.extras?.getBoolean(ClipDescription.EXTRA_IS_SENSITIVE)==true ||
            clip.getItemAt(0).uri!=null || clip.getItemAt(0).intent!=null)return "仅支持普通纯文字，不发送敏感内容和文件"
        val text=clip.getItemAt(0).text?.toString() ?: return "没有可发送的文字"
        if(!ContinuityText.canShare(text))return "需要 1–2047 字节的普通纯文字"
        return if(share(context,peer.id,channel,text))"已发送，请在对端粘贴" else "发送失败，请检查设备连接"
    }
    fun send(g: Grant) {
        if(g.files || g !== current || !live(g.id,g.channel))return
        if(!g.context.transferUnlocked())return
        // A local send supersedes any queued incoming copy.
        g.incoming.discard()
        val cm = g.context.getSystemService(ClipboardManager::class.java)
        val expected = if(g.test) "TC-OSS-CHECK-" + UUID.randomUUID().toString().take(8).uppercase() else null
        if(expected != null && runCatching {
                cm.setPrimaryClip(ClipData.newPlainText("跨端智联测试",expected))
            }.isFailure) {
            g.note="无法写入测试文字，未发送";return
        }
        val text = run {
            val clip = runCatching { cm.primaryClip }.getOrNull()
            if(clip == null || clip.itemCount != 1 || !clip.description.hasMimeType("text/plain") ||
                clip.description.extras?.getBoolean(ClipDescription.EXTRA_IS_SENSITIVE)==true ||
                clip.getItemAt(0).text.isNullOrEmpty()) {
                g.note="只支持普通纯文本，敏感内容与文件不会发送";return
            }
            clip.getItemAt(0).text.toString()
        }
        if(expected!=null && expected!=text) {
            g.note="测试文字核对失败，未发送";return
        }
        if(text.length>ContinuityText.LIMIT || text.toByteArray().size>ContinuityText.LIMIT) {
            g.note="文本超过 2047 字节，未发送";return
        }
        g.note = if(share(g.context,g.id,g.channel,text)) {
            if(expected!=null)"已发出：" + expected else "已发出，请在对端粘贴核对"
        } else "发送失败，请检查文字和设备连接"
    }
}

@Composable internal fun TextPanel(id:String) {
    val context=LocalContext.current
    val grant=TextSync.current?.takeIf { it.id==id }
    LifecycleResumeEffect(id) { onPauseOrDispose { TextSync.end(id) } }
    LaunchedEffect(grant) {
        if(grant!=null){
            while(TextSync.live(grant.id,grant.channel)) kotlinx.coroutines.delay(500)
            if(TextSync.current===grant)TextSync.end(id)
        }
    }
    HorizontalDivider(Modifier.padding(vertical=12.dp))
    Text("小米剪贴板",style=MaterialTheme.typography.titleMedium)
    val source=PeerLinks.states[id]?.target?.takeIf { PeerLinks.clipboardRoute(it)!=null }
    if(source!=null&&grant==null){
        key(source){
            PcTextSetting(source)
            FileReminderSetting(source)
        }
    }
    if(grant==null){
        val route=source?.let {PeerLinks.clipboardRoute(it)}
        val channel=TextSync.channels[id]
        if(source!=null && route!=null && channel!=null){
            val choice=TextSync.FileChoice(source)
            HorizontalDivider(Modifier.padding(vertical=8.dp))
            Text("从平板发送",style=MaterialTheme.typography.titleSmall)
            Text("可在支持的应用选中文字，点「发到设备」或使用系统分享，无需先复制。这里也能单次发送当前剪贴板文字。仅当你另外授权双向同步时，系统才会从选定应用自动发送新复制的文字。",
                style=MaterialTheme.typography.bodySmall)
            OutlinedButton(onClick={
                val result=TextSync.sendOnce(context,source,route,channel)
                android.widget.Toast.makeText(context,result,android.widget.Toast.LENGTH_SHORT).show()
            },modifier=Modifier.fillMaxWidth()){Text("发送剪贴板文字到"+source.kind)}
            TextButton(onClick={
                if(choice.claim(context)==null)
                    android.widget.Toast.makeText(context,"连接或提醒已变化，请重新选择",android.widget.Toast.LENGTH_SHORT).show()
            }) { Text(if(choice.hint!=null)"查看文件提醒" else "接收"+source.kind+"复制的文件") }
            TextButton(onClick={TextSync.start(context,id,true)}) { Text("测试文字收发") }
        } else Text("请先连接已验证设备")
    }else if(grant.files){
        ClipboardFilesPanel(grant)
    }else{
        Text(grant.note,style=MaterialTheme.typography.bodyMedium)
        Row {
            TextButton(onClick={TextSync.send(grant)}) { Text(if(grant.test)"发送测试文字" else "发送剪贴板") }
            TextButton(onClick={TextSync.end(id)}) { Text("停止同步") }
        }
    }
}
